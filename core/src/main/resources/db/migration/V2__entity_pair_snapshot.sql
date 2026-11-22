-- entity_pair, introduced here for the columns canon-model owns: the
-- persisted snapshot (per-field values and per-field hashes) and the canon
-- version it was produced under (D47). Pair identity (flow_id, entity_type,
-- external_id_a/b — D79), lifecycle state, and per-side versions belong to
-- the entity-pair-lifecycle capability, which extends this table with those
-- columns and their uniqueness constraints once it lands.
create table entity_pair
(
    id            uuid primary key,
    fields        jsonb   not null default '{}'::jsonb,
    field_hashes  jsonb   not null default '{}'::jsonb,
    canon_version integer not null
);
