-- `flow-selection`: a load cursor now belongs to a selection, and says which.
--
-- Until a flow could declare what each side's pass covers, the scope handed to
-- every connector was a compile-time constant, so a persisted cursor was always
-- replayed under the scope that produced it — consistent by construction. Now
-- the scope comes from an editable section of the flow's document, and the two
-- can drift: a backfill drains halfway under one selection, an operator edits
-- it and restarts (the only way a configuration edit reaches a running flow
-- until F12/D81 land), and the resumed pass hands the connector the new
-- selection with a cursor computed over the old listing. An offset then indexes
-- a differently filtered list; a keyset anchor skips every newly covered record
-- sorting before it. Silently, and for good — nothing re-reads a drained side.
--
-- So the row records the selection it was minted under, and a pass whose
-- selection no longer matches starts that side again from the beginning.
-- Restarting is safe (a record already loaded finds its pair and is not created
-- twice) where resuming is not.
--
-- Stored as the scope's RFC 8785 canonical form: compared, never parsed. The
-- core still reads nothing inside a scope (D98) — it only has to tell one from
-- another, and canonical text makes that insensitive to key order.
--
-- The default is the canonical form of the empty descriptor, which is exactly
-- what every existing row was paged under. It exists only so the ALTER can add
-- a NOT NULL column to a table that may already have rows; new rows always
-- state their own selection.
alter table load_progress
    add column selection text not null default '{}';

alter table load_progress
    alter column selection drop default;
