## 1. Storage

- [x] 1.1 Flyway migration extending `flow` with `config` (JSONB) and `config_version`, leaving `lock_key` and its sequence untouched (§8.3, D120)
- [x] 1.2 Document in the migration comments which columns of §8.3's `flow` description are still unclaimed (`state`, and `master` as a registered section rather than a column), so the next capability to touch the table knows what is deliberately absent
- [x] 1.3 Regenerate jOOQ sources (`./gradlew :core:generateJooq`) and confirm the new columns are visible to `core`
- [x] 1.4 Repository for reading and writing a flow's configuration document, taking the `DSLContext` it is handed rather than opening its own connection

## 2. Envelope

- [x] 2.1 Model the envelope: flow level, exactly two sides (`A`, `B`) each naming its connector, one designated as the own system, and an entity-type level beneath it (D78, D79)
- [x] 2.2 JSON Schema for the envelope alone — the levels and the side declarations, with every section key left to the registry (task 3)
- [x] 2.3 Resolve a direction (`toOwn`/`toExternal`, D106) to a concrete side from the own-system designation, as the single entry point every direction-sensitive capability calls — no other code derives direction from a side label
- [x] 2.4 Reject a configuration declaring other than exactly two sides, or other than exactly one own system (D6, F13)
- [x] 2.5 Unit tests for the envelope schema: valid two-sided document; one side; three sides; no own designation; two own designations

## 3. Section-schema registry

- [x] 3.1 Define the section descriptor a capability registers: the reserved key, the level it attaches to (flow or entity type), and the JSON Schema its subtree is validated against
- [x] 3.2 Registry assembling every registered descriptor at startup, failing fast on two capabilities claiming the same key
- [x] 3.3 Validate each section against its own registered schema only; a violation names the section it came from (design.md: the cost of not having one readable schema file is that errors must carry that context)
- [x] 3.4 Reject a key at a section position that matches no registered descriptor, naming the unrecognized key — not ignore it
- [x] 3.5 Unit test: two independently registered sections on one document validate against their own schemas, and neither schema mentions the other
- [x] 3.6 Unit test: an unrecognized section key is rejected with the key named in the error
- [x] 3.7 Document the registration contract for section owners, with a worked example, so `mapping-config` and the four other waiting capabilities register rather than extend a shared file

## 4. Validating save path

- [x] 4.1 Save path running envelope validation, every registered section's schema, and the discovered-schema check in one transaction, before the row is written (D11)
- [x] 4.2 Wire the discovered-schema half to `connector-contract`'s `MappedFieldValidation` over the `ConnectorSchema` from `SchemaCache`, per side — do not reimplement "the external system has this field"
- [x] 4.3 Aggregate every violation from every validator into one result rather than returning the first, so a document is corrected in one pass
- [x] 4.4 Optimistic concurrency: a save carries the `config_version` it was read at and is rejected if that version has moved (design.md — deliberately not the flow advisory lock)
- [x] 4.5 Advance `config_version` on every accepted save; leave it untouched on a rejected one
- [x] 4.6 Confirm and document that the save path deliberately does not take the flow's advisory lock, with the reason (it mutates no `entity_pair` row, and the lock is held for the duration of a job — D34), so the exception to AGENTS.md's lock rule is visible to a reviewer rather than looking like an oversight
- [x] 4.7 Integration test: a document failing one section's schema is rejected and leaves the previously stored document and its version unchanged
- [x] 4.8 Integration test: a document naming a native field absent from a side's discovered schema is rejected, with the field named
- [x] 4.9 Integration test: two concurrent saves from the same read version — one succeeds, the other is rejected and sees the new version

## 5. Startup validation

- [x] 5.1 Validate every active flow's stored configuration at startup through the same code path as the save (D11)
- [x] 5.2 Report violations per flow and continue, so one invalid flow does not prevent the others from being processed
- [x] 5.3 Treat a flow with no configuration document as not active — no work scheduled for it
- [x] 5.4 Integration test: a stored configuration invalidated by schema drift is surfaced at startup, not deferred to that flow's next poll
- [x] 5.5 Integration test: one flow invalid, two valid — the two valid flows are still processed
- [x] 5.6 Wire the save path and the startup pass into the deployable service (`app/.../FlowConfigConfiguration.java`), running the startup pass on `ApplicationReadyEvent` and logging an invalid document without stopping the service
- [x] 5.7 Integration test: a capability's registered section reaches the registry the running service validates against, and a document invalidated by that capability no longer being deployed is reported at startup
- [x] 5.8 A flow whose document vanished between listing and reading contributes no report, so the report count is the number of documents actually checked

## 6. Secret prohibition

- [x] 6.1 Confirm the configuration document has no place for a credential: a side names its connector and nothing else that a connector authenticates with (N10, D90, D91)
- [x] 6.2 Test that a document carrying a credential-shaped value in a side declaration is rejected, mirroring `connector-contract`'s `SecretFieldGuard` boundary rather than duplicating its logic

## 7. Hand-off

- [x] 7.1 Record in AGENTS.md that flow configuration is one document owned by this capability with sections registered by others, and that the envelope is not to be extended by editing a shared schema file
- [x] 7.2 Note explicitly — here and in AGENTS.md — that runtime reload of a live flow's configuration (F12, D81) is NOT delivered by this capability and is carried to a later change, so `multi-scope` does not read D81 as satisfied
