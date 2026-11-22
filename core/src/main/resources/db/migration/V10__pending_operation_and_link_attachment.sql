-- The two tables the deferred-link half of a backfill needs: the dependency
-- rows a pair waits on (F11, D28), and the links a created entity is still
-- missing (D29, D31).
--
-- Both belong to links-attachments, which owns link resolution and the
-- `pending_operation` mechanism; they land here because initial load is the
-- first caller that cannot do without them. entity-pair-lifecycle shipped its
-- `DeferredOperations` interface against a store that did not exist and threw
-- on every call, precisely so this table could be added under it rather than
-- forked beside it.

-- What a pair is waiting for (F11, D28, D93, D101). One row per dependency,
-- never one per pair: a pair can wait on a parent and a cross-flow lookup at
-- once, and it leaves DEFERRED only when the last of them is gone.
create table pending_operation
(
    id           uuid primary key,
    -- The flow whose advisory lock covers both this row and the pair it
    -- defers (D34). Carried on the row rather than reached through
    -- entity_pair, because the one query the load runs — "which waits does
    -- this newly created record end" — is a lookup by (flow, dependency) and
    -- would otherwise join every pair of the flow to answer it.
    flow_id      uuid        not null references flow (id),
    pair_id      uuid        not null references entity_pair (id) on delete cascade,
    -- What is being waited for, as the key the resolver publishes when it
    -- arrives. Opaque here on purpose: the kinds are the dependency owner's
    -- (an unfinished link today, a cross-flow lookup and a recompute later),
    -- and a column enumerating them would have to be migrated for each.
    dependency   text        not null,
    recorded_at  timestamptz not null,
    -- The two ways a wait ends, and they are not the same fact. Resolved
    -- means the dependency appeared, which is what lets the pair resume;
    -- abandoned means its TTL ran out (D30), which is what moves the pair to
    -- ERROR. A single nullable `closed_at` would have expiry read as
    -- resumption on the very next tick.
    resolved_at  timestamptz,
    abandoned_at timestamptz,
    constraint pending_operation_ends_once
        check (resolved_at is null or abandoned_at is null)
);

-- "Has this pair anything left to wait for" — asked per DEFERRED pair by both
-- the resumption and the expiry sweep, ordered oldest first because expiry
-- compares the oldest wait against the TTL.
create index pending_operation_unresolved
    on pending_operation (pair_id, recorded_at)
    where resolved_at is null and abandoned_at is null;

-- "Whose wait does this record end" — asked once per record a load creates.
create index pending_operation_dependency
    on pending_operation (flow_id, dependency)
    where resolved_at is null and abandoned_at is null;

-- The links a created entity does not have yet (D29): an entity is created
-- without its links and they are attached by a later phase (D31), so the
-- values the load read have to outlive the batch that read them.
--
-- Written from the state the load actually applied, not re-read from the
-- source later: a second read would see whatever the record looks like by
-- then, and attach a link the creation never had.
create table link_attachment
(
    pair_id     uuid primary key references entity_pair (id) on delete cascade,
    flow_id     uuid        not null references flow (id),
    entity_type text        not null,
    -- The side the ids in `links` belong to — the side the load read. They are
    -- that system's ids, and resolving them to the counterpart's is what the
    -- attachment phase does; storing them resolved would mean storing an
    -- answer that did not exist yet for the links whose target was unloaded.
    source_side text        not null
        constraint link_attachment_side_is_a_or_b check (source_side in ('A', 'B')),
    -- canonical link field -> array of target ids on `source_side`.
    links       jsonb       not null,
    attached_at timestamptz
);

-- The one scan the attachment phase runs: this entity type's unattached rows,
-- oldest pair first, at most a batch's worth. pair_id is in the index for that
-- ordering and not only for the predicate — without it Postgres has to fetch
-- every outstanding row of the entity type and sort it to keep the first n,
-- which early in a large backfill is a sort of nearly everything loaded so far,
-- on every tick.
create index link_attachment_outstanding
    on link_attachment (flow_id, entity_type, pair_id)
    where attached_at is null;
