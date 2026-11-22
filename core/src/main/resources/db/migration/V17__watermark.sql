-- Where steady-state polling of one side has got to (D37, D41, D78).
--
-- The sibling of `load_progress`, and keyed identically on purpose — V7 said
-- so when it wrote that table's key down: "the same key `watermark` will carry
-- for steady-state polling". The two answer different questions about the same
-- pass. `load_progress` says how far a *backfill* has paged, and is finished:
-- its cursor drains and the row stops moving. This one has no terminal state
-- (CD-15) — an active flow polls for as long as it is active, and this row is
-- where the next cycle starts.
--
-- Why the side is in the key. A flow reads *both* of its systems, and two
-- passes sharing one cursor row means the second resumes at the first's
-- position and silently skips everything between them (D78). Nothing raises,
-- no test fails, and the discrepancy surfaces as a volume difference months
-- later. `load_progress` learned this in V8; this table is born with it.
--
-- Why `scope` and `scope_descriptor` are both here, and are not the same
-- thing. `scope` is the scope's *name* (F16) — what the core keys progress by.
-- `scope_descriptor` is what that name resolved to: the RFC 8785 canonical
-- form of the ScopeDescriptor this side was polled under, compared and never
-- parsed (D98), exactly as `load_progress` has carried it since V15. A stored
-- watermark belongs to the enumeration that produced it; carried into a
-- differently filtered listing it is a lower bound over records that were
-- never in that listing, and everything newly covered that changed before it
-- is skipped for good. A side whose declared scope no longer matches is
-- re-read from the beginning instead (CD-2.3), which is safe: a record whose
-- pair already exists is recognized, not created twice.
create table watermark
(
    flow_id          uuid        not null references flow (id),
    selection        text        not null,
    side             text        not null,
    scope            text        not null,
    scope_descriptor text        not null,

    -- The high-water mark itself: the greatest `updated_at` this side has been
    -- *observed* to carry (D37), and never a reading of any local clock. A
    -- clock-derived watermark assumes the node's clock and the source system's
    -- record visibility move together, which replication lag, search-index lag
    -- and transaction-visibility lag all make false — and it is precisely that
    -- gap the overlap window exists to absorb, a gap a clock watermark cannot
    -- represent.
    --
    -- `timestamptz`, because the value comes from the external system's clock
    -- and travels through `ExternalEntity.updatedAt` as an instant. A
    -- `timestamp` column would silently reinterpret it in the session's zone.
    watermark        timestamptz not null,

    -- When this row last moved, for the operator reading it. Distinct from the
    -- value above and not a substitute for it: this one *is* clock-derived, and
    -- exists so that "the source has produced nothing for an hour" can be told
    -- from "this flow has not polled for an hour" while looking at one row.
    -- The staleness alert (CD-12.2) is computed against `watermark`, not this.
    advanced_at      timestamptz not null,

    primary key (flow_id, selection, side, scope)
);
