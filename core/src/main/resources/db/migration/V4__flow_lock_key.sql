-- `flow`, introduced here for the single column orchestration owns: the
-- advisory-lock key (D120). Flow configuration, version, master role and
-- state (requirements §8.3) belong to the capabilities that define them
-- (mapping-config and friends), which extend this table once they land.
--
-- D120: the key is a dedicated sequence-backed BIGINT rather than a hash of
-- `flow_id`. Hashing into the 64-bit advisory-lock keyspace leaves a nonzero
-- chance that two unrelated flows share a key, and a lock-exclusivity
-- violation surfaces as rare, non-reproducible discrepancies (D34) — the
-- collision is therefore removed by construction, not made unlikely.
create sequence flow_lock_key_seq as bigint;

-- The default is on the column, not only in application code, so that the
-- operator-facing path — raw SQL against the tables, since v1 ships no UI
-- (N8) — cannot create a flow that has no lock key.
create table flow
(
    id       uuid   primary key,
    lock_key bigint not null unique default nextval('flow_lock_key_seq')
);
