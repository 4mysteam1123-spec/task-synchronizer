-- `untyped-link-targets`: a link target is now looked up by the flow, the side
-- it was read from and its identifier — without the entity type, because the
-- link field that names it no longer declares one.
--
-- V6's per-side indexes are `(flow_id, entity_type, external_id_a)` and
-- `(flow_id, entity_type, external_id_b)`. The entity type stands in the middle,
-- so `(flow_id, external_id_x)` is a prefix of neither and the lookup would fall
-- back to scanning every pair of the flow — once per entity with links, while
-- that flow's advisory lock is held (D34).
--
-- Not unique, deliberately. A unique `(flow_id, external_id_a)` would turn the
-- platform's assumption — that a synchronized system numbers its records
-- uniquely — into a database invariant, which sounds stricter and is worse: a
-- system where the assumption does not hold would fail the *insert of a pair*
-- in the middle of a backfill, breaking the load instead of reporting the one
-- link it cannot resolve. Detection stays where it can name the identifier and
-- the entity types it found: link resolution (D-U3).
create index entity_pair_target_a
    on entity_pair (flow_id, external_id_a);
create index entity_pair_target_b
    on entity_pair (flow_id, external_id_b);

-- The keys already recorded are rewritten in place, because the shape of
-- `pending_operation.dependency` changed with them: it was
-- `link:<entityType>:<side>:<id>` and is now `link:<side>:<id>`.
--
-- A wait ends by string comparison, and the two sides that build the key --
-- link resolution recording the wait, and the load ending it -- were changed
-- together for exactly that reason (D-U4). A row written under the old shape is
-- the same failure by another route: nothing will ever produce that string
-- again, so the pair sits until the deferred-work TTL moves it to ERROR with a
-- D30 alert naming a dependency that has in fact arrived. There is no partial
-- state to reason about: this migration ships in the same commit as the code
-- that changed the shape, so every `link:` key standing when it runs was
-- written under the old one. No guard distinguishes the two shapes on purpose
-- -- the only one available is "does a side label stand where the entity type
-- would", which an entity type named `A` or `B` defeats.
--
-- The entity type was escaped when it was written (`\` and `:` both), so the
-- part is matched as "an escaped character, or one that is neither" rather than
-- as "everything up to the next colon": an entity type carrying a colon would
-- otherwise be cut in the middle and leave the remainder in the key.
update pending_operation
   set dependency = regexp_replace(dependency, '^link:(([^:\\]|\\.)*):', 'link:')
 where dependency like 'link:%';
