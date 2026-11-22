-- The user identity registry (§8.3, F10, D25): which identifier of which
-- system belongs to which person, as the platform knows that person.
--
-- The identity is the platform's own key, not either system's identifier
-- (UM-7). Taking one system's login as the canonical identity would be cheaper
-- by a column and better reading in an incident, but it binds the canon to one
-- system's identifier scheme — a rename would devalue history, and a third
-- system would force a recalculation of what is already recorded. The star
-- topology says the opposite (D6): a connector maps to the canon, never to
-- another system.
create table user_mapping
(
    id                    uuid primary key,
    -- What the canon holds for a `kind: user` field. Shared across flows on
    -- purpose: a person has one key everywhere, so a cross-flow lookup (D92)
    -- reading a user field out of another flow's snapshot sees the same value.
    identity              uuid        not null,
    -- The system, named as a flow's side names it (`sides.*.connector`), not
    -- the flow (UM-7.2). A user directory belongs to a system: two flows
    -- declaring a side served by the same connector have to see one mapping,
    -- or an operator confirms the same person once per flow that touches them
    -- and the confirmations drift apart.
    connector             text        not null,
    match_type            text        not null
        constraint user_mapping_match_type_is_known check (match_type in ('email', 'login')),
    -- The value as the system spells it. Kept beside the normalized form
    -- because the write channel has to hand the system back something it
    -- accepts, and a lower-cased login is not that for a case-sensitive one.
    identifier            text        not null,
    -- The same value after normalization (F10) — lower case, surrounding
    -- whitespace gone. Every lookup goes through this column; `identifier` is
    -- never searched by.
    identifier_normalized text        not null
        constraint user_mapping_identifier_is_normalized
            check (identifier_normalized <> '' and identifier_normalized = lower(btrim(identifier_normalized))),
    -- The whole of D25 stands on this column: a manually confirmed mapping
    -- outranks an inferred one and survives every later inference run.
    source                text        not null
        constraint user_mapping_source_is_known check (source in ('AUTO', 'MANUAL')),
    created_at            timestamptz not null,
    updated_at            timestamptz not null
);

-- Forward resolve — a native identifier to the identity the canon holds. Unique
-- because an identifier belonging to two identities would make the answer a
-- choice, and there is nothing to choose by.
create unique index user_mapping_by_identifier
    on user_mapping (connector, match_type, identifier_normalized);

-- Reverse resolve — the identity back to the identifier that system knows the
-- person by, which is what a user field's write channel needs (D105). Unique
-- for the mirror reason: two identifiers of one kind in one system for one
-- person and the write channel would not know which to send.
create unique index user_mapping_by_identity
    on user_mapping (identity, connector, match_type);
