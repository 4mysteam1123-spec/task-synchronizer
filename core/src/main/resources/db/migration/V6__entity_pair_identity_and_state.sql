-- Pair identity and lifecycle state (F13, D12), added to the `entity_pair`
-- table canon-model created in V2 for the snapshot columns it owns. An ALTER
-- rather than a CREATE, and additive: V2 may already have rows.
--
-- Identity and state go onto the same row as `fields`/`field_hashes`/
-- `canon_version` rather than into a second table. A pair is one thing — the
-- 1:1 link between two records — and splitting its state from its snapshot
-- would put the two halves of one unit of work in two rows that a failing
-- handler could leave disagreeing.
--
-- No per-transition history table here. The audit trail of what happened to a
-- pair is `operation_log`/`sync_incident`, owned by operator-console;
-- `state_entered_at` below answers only "how long has it been here".
--
-- Coexistence with canon-model's write path (task 1.4, decided here rather
-- than left to whichever code runs first): the identity and state columns are
-- NOT NULL, and `EntityPairSnapshotRepository.save()` is narrowed to updating
-- an existing pair. The alternatives — a defaulted `state` or nullable
-- identity — both admit a row that no flow owns and no state machine governs,
-- which is exactly the pair F13 and D12 say cannot exist. A snapshot is a
-- property of a pair; a pair is created by this capability, in PENDING.
--
-- The consequence for an existing table is deliberate. A row V2's insert-based
-- save() brought into existence carries no flow and no identity, so there is
-- nothing to backfill these NOT NULL columns from — no flow can be invented for
-- it, and inventing one would produce exactly the unowned pair the columns
-- exist to forbid. This migration therefore fails loudly on such a row rather
-- than guessing.
--
-- Loudly, and in the operator's own terms: left to the ALTER, the failure is
-- Postgres's generic `column "flow_id" of relation "entity_pair" contains null
-- values`, which names neither the rows at fault nor what to do about them.
do $$
    declare
        orphans bigint;
    begin
        select count(*) into orphans from entity_pair;
        if orphans > 0 then
            raise exception using
                message = format('entity_pair holds %s row(s) predating this migration', orphans),
                detail = 'They were inserted by canon-model''s V2-era snapshot save(), so they '
                         'name no flow, no entity type and no lifecycle state, and nothing can be '
                         'inferred for the NOT NULL columns this migration adds.',
                hint = 'These rows are snapshots of pairs that never existed: delete them '
                       '(delete from entity_pair) and let the flows recreate their pairs, which '
                       'entity-pair-lifecycle now does in PENDING.';
        end if;
    end
$$;

alter table entity_pair
    -- The flow that owns this row. A foreign key rather than a bare uuid: the
    -- flow's advisory lock (D34) is what makes exactly one node the writer of
    -- these rows, and a pair naming a flow that does not exist could never be
    -- written under any lock.
    add column flow_id uuid not null references flow (id),
    add column entity_type text not null,
    -- The two sides of D79. Nullable, because a pair whose counterpart has not
    -- been created yet names no record on that side — see the indexes below.
    add column external_id_a text,
    add column external_id_b text,
    -- Per-side versions (§8.3), populated by change-detection. Declared here
    -- because V2's own comment routed them to this capability; nothing in this
    -- change reads or writes them yet.
    add column version_a text,
    add column version_b text,
    -- Exactly the seven states of D12 and nothing else. A check constraint
    -- rather than a Postgres enum type: the closed set is stated once in
    -- Java (`PairState`), and an enum type would have jOOQ generate a second
    -- Java enum for the same seven values.
    add column state text not null
        constraint entity_pair_state_is_one_of_d12
            check (state in ('PENDING', 'SYNCED', 'NEEDS_ATTENTION', 'DEFERRED',
                             'DELETED', 'ERROR', 'SKIPPED')),
    -- Where a deferred pair returns to. Recorded rather than derived: a pair
    -- created by matching two already-existing records has both side ids and
    -- has still never synchronized, so deriving the return state from the ids
    -- would silently promote it to SYNCED (D12, requirements v2.11).
    add column deferred_from text
        constraint entity_pair_deferred_from_only_while_deferred
            check ((state = 'DEFERRED') = (deferred_from is not null)
                and (deferred_from is null or deferred_from in ('PENDING', 'SYNCED'))),
    -- Operator-facing "how long has this pair been here", rewritten on every
    -- transition. Deliberately NOT the deferral clock: the TTL of D30 is
    -- reckoned from the oldest unresolved deferred operation, because a pair
    -- accumulates and sheds dependencies without transitioning.
    add column state_entered_at timestamptz not null default now(),
    -- The flow's configuration version at the moment the pair was suppressed.
    -- What a later tick compares against to re-evaluate a SKIPPED pair whose
    -- record never changed (D69).
    add column skip_config_version bigint
        constraint entity_pair_skip_config_version_only_while_skipped
            check ((state = 'SKIPPED') = (skip_config_version is not null));

-- F13, structurally: within one flow and entity type, at most one pair names
-- a given record on a side, each side guarded independently.
--
-- Postgres treats nulls as distinct in a unique index, which is exactly the
-- semantics wanted here: any number of pairs whose counterpart does not exist
-- yet coexist, while two pairs naming the same existing record do not.
create unique index entity_pair_identity_a
    on entity_pair (flow_id, entity_type, external_id_a);
create unique index entity_pair_identity_b
    on entity_pair (flow_id, entity_type, external_id_b);

-- The two scans this capability's jobs run for a flow.
--
-- Resuming deferred pairs and expiring them both read one flow's pairs in one
-- state, ordered by how long they have been in it; carrying state_entered_at
-- and id in the index keeps that scan index-ordered instead of sorting the
-- matched rows.
create index entity_pair_flow_state
    on entity_pair (flow_id, state, state_entered_at, id);

-- Re-evaluating suppressed pairs after a rule edit (D69) reads one flow's
-- SKIPPED pairs whose recorded configuration version is not the running one.
-- Partial, because SKIPPED is the only state the column is non-null in (see
-- the check constraint above) and, in a healthy flow, a small minority of rows.
create index entity_pair_flow_skip_config_version
    on entity_pair (flow_id, skip_config_version)
    where state = 'SKIPPED';
