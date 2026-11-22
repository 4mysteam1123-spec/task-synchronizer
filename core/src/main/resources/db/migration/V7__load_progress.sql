-- Where a flow's initial load has got to (D36).
--
-- One row per (flow, entity type, scope) — the same key `watermark` will carry
-- for steady-state polling (D78). `scope` is populated with a single default
-- value until multi-scope makes scopes configurable; keying for it now costs a
-- column and saves re-keying a table that, by then, holds a row per entity type
-- of every flow ever loaded.
--
-- Why a row rather than a column on `flow`: a flow loads its entity types
-- independently and can be mid-cursor on one while another has finished, and a
-- per-flow column could not express that without becoming a document.
--
-- The row's *existence* is what says a load has started, which is why
-- `page_cursor` is nullable rather than the row being deleted when a load
-- drains its last page: "never started" and "finished" are different answers,
-- and initial load must not restart a flow it has already backfilled.
create table load_progress
(
    flow_id     uuid not null references flow (id),
    entity_type text not null,
    -- The scope's *name* (F16), not the connector's opaque scope descriptor:
    -- what the core keys progress by is the flow's own name for that filter,
    -- and what the filter means stays inside the connector (D98).
    scope       text not null,
    -- The connector's own pagination token, stored exactly as returned and
    -- never parsed (D119). Not named `cursor`: that is a reserved word in
    -- Postgres.
    page_cursor text,

    primary key (flow_id, entity_type, scope)
);
