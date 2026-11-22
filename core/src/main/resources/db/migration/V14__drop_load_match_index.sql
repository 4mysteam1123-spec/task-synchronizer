-- The key index V8 introduced, dropped with the matching it existed for.
--
-- A source record's counterpart is the one its `entity_pair` row names, and
-- nothing else (IL-18, D123): the flow's document no longer declares a match
-- key, so there is no value to look a candidate up by and no candidate to look
-- up. What the table held was derived data with a defined end of life — built
-- by enumerating the counterpart side once per load and discarded when the
-- entity type's load drained (the removed IL-4.3) — so nothing is lost by
-- dropping it rather than leaving it empty. Left standing, a table nobody
-- writes to reads to the next person as a mechanism that works.
drop table load_match_index;

-- `load_progress.side` stays, though the load now enumerates one side only.
--
-- V8 gave the column two reasons and this removes the first: the counterpart
-- side is no longer paged to be indexed. The second stands unchanged — steady
-- state polls BOTH of a flow's systems (F17), and two passes sharing one cursor
-- row means the second resumes at the first's position and silently skips what
-- lies between. Dropping it now to re-add it with `change-detection` would pay
-- for the same migration twice, and `watermark` is owed the same key.
