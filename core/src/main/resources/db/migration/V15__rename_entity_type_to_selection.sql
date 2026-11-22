-- The addressable level is named for what it is: a selection, never a type.
--
-- A key under the flow document's level names a set of records this flow
-- addresses on each side — a label belonging to the flow, which may span
-- several of an external system's own types or none of them (D78). Called
-- `entity_type`, the column promised a catalogue entry of the external system,
-- and the systems that have one made the promise plausible: an analyst reading
-- it enumerates «Сфера»'s six task types, while the full TFS flow folds fifteen
-- work item types into a single row here. The requirement had to spend a
-- paragraph refuting the name; the column now states it.
--
-- Renamed rather than added-and-backfilled: the values are already selection
-- labels, and a copy would leave two columns that must not disagree.

-- `load_progress` first, because it already has a `selection` column and the
-- name has to be freed before it can be taken. V11 added it to record which
-- selection a cursor was minted under; under this change's vocabulary what it
-- holds is the *scope* — the RFC 8785 canonical form of the ScopeDescriptor
-- that side's pass was paged under, compared and never parsed (D98). The two
-- scope columns are different things and stay both: `scope` is the scope's
-- name (F16), `scope_descriptor` is what that name resolved to.
alter table load_progress
    rename column selection to scope_descriptor;

alter table load_progress
    rename column entity_type to selection;

alter table entity_pair
    rename column entity_type to selection;

alter table revision_replay_progress
    rename column entity_type to selection;

alter table link_attachment
    rename column entity_type to selection;

-- No index or constraint is renamed, and none needs to be: not one of their
-- names contains the word. Postgres carries an index across a column rename
-- with its own name untouched, and the four tables' names were chosen for what
-- the index is for rather than for the columns in it — `entity_pair_identity_a`
-- and `entity_pair_identity_b` (V6), `revision_replay_progress_unfinished`
-- (V9), `link_attachment_outstanding` (V10). `load_progress`'s primary key
-- carries Postgres's default name, `load_progress_pkey`. Checked one by one
-- rather than assumed: a rename that left an index called `..._entity_type_idx`
-- behind would be exactly the half-done rename this change exists to end.
