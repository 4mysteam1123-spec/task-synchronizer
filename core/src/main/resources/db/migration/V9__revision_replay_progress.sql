-- How far an entity's per-revision creation has got (D86).
--
-- Per entity rather than per pair, and keyed by the *source* record's external
-- id, because the row exists before the pair names a counterpart: the first
-- revision is what creates that counterpart, and an interruption before it
-- returns must still find this row.
--
-- The record deliberately outlives creation. revision-replay-steady-state
-- reuses `last_applied_revision` as the base for every later cycle (D109,
-- D112) rather than defining a second record of the same fact, so nothing here
-- deletes it when creation finishes.
create table revision_replay_progress
(
    flow_id               uuid not null references flow (id),
    entity_type           text not null,
    -- The record on the side the history is read from.
    external_id           text not null,
    -- The connector's own revision identifier, held opaquely and compared to
    -- nothing (D83): it is passed back to getAtRevision and to listRevisions'
    -- sinceRevision, never parsed or ordered.
    last_applied_revision text not null,
    -- Whether the history that existed when creation ran has been applied in
    -- full. Without it, finding the replays an interruption left half-done
    -- would cost one listRevisions call per pair, against the external system,
    -- on every batch.
    creation_complete     boolean not null default false,

    primary key (flow_id, entity_type, external_id)
);

-- The one scan the resume pass runs: this flow's unfinished replays.
create index revision_replay_progress_unfinished
    on revision_replay_progress (flow_id, entity_type)
    where not creation_complete;
