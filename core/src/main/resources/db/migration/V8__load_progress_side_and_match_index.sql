-- Two corrections to what V7 assumed, both discovered while implementing the
-- matching D20 and §7.7 presuppose.
--
-- 1. A pass belongs to a *side*, not just to a flow's entity type. A
--    bidirectional flow reads both of its systems: the source side is paged to
--    be loaded, and the counterpart side is paged to be indexed for matching
--    (and, in steady state, both sides are polled). D78 states the key as
--    `(flow_id, entity_type, scope)`; that is the key of a pass over *one*
--    system, and with two systems per flow the side is part of it. Recorded
--    here rather than worked around with a scope naming convention: a load that
--    resumed the counterpart pass at the source pass's cursor would skip
--    records silently.
alter table load_progress
    drop constraint load_progress_pkey,
    add column side text not null default 'B'
        constraint load_progress_side_is_a_or_b check (side in ('A', 'B')),
    add primary key (flow_id, entity_type, side, scope);

-- The default exists only so the ALTER can add a NOT NULL column to a table
-- that, in a deployment old enough to have rows, was written when every pass
-- was the source pass. New rows always state their side.
alter table load_progress
    alter column side drop default;

-- 2. Matching needs an index, because the connector contract has no
--    query-by-value: `get` addresses one record by id, `listChanged` and
--    `listIds` enumerate. The counterpart side is therefore enumerated once
--    into this table and matched against, rather than re-scanned per source
--    record — 1,000,000 records against a million-record counterpart side is
--    not a nested loop anyone can run (F8, N3).
--
-- Derived data with a defined end of life: it is discarded when the entity
-- type's load finishes, because from then on identity lives in `entity_pair`
-- and a second, unmaintained copy of it would drift.
create table load_match_index
(
    flow_id     uuid not null references flow (id),
    entity_type text not null,
    side        text not null
        constraint load_match_index_side_is_a_or_b check (side in ('A', 'B')),
    -- Which of the entity type's declared match keys this entry is for. Keys
    -- are alternatives tried in order, and two of them can produce the same
    -- string from different data — matching by external reference and, failing
    -- that, by title. Without the ordinal, a candidate found under one key
    -- would answer for the other, which is a wrong pairing that looks exactly
    -- like a right one.
    key_ordinal integer not null,
    -- The match key's value, as the key's expression produced it on that side.
    key_value   text not null,
    external_id text not null,

    -- The record is part of the key, not a payload: two records legitimately
    -- carrying one key value are what makes a match ambiguous (§7.7), and a
    -- table that kept only one of them would resolve the ambiguity by
    -- overwriting it — the exact silent wrong-pairing the incident exists to
    -- prevent. It also makes re-indexing a page after a restart idempotent.
    primary key (flow_id, entity_type, side, key_ordinal, key_value, external_id)
);
