# connectors/

Module group for connector implementations — one Gradle module per external
system, each implementing the core connector contract (D8: `checkAccess`,
`listChanged`, `get`, `create`, `update`, `delete`, `listIds`, attachments,
`capabilities`).

| Module | External system | Status |
| --- | --- | --- |
| [`sfera-tasks`](sfera-tasks/) | sferaTasks, the organization's own task system | the worked example — read it before writing a second one |
| [`ms-tfs`](ms-tfs/) | Microsoft TFS work items (Azure DevOps Server 2019+) | the first external tracker, and the first connector built on somebody else's client library |

Adding one is a per-system change: create the module directory, add it to the
root `settings.gradle`'s `include`, add its `build.gradle`, and add it to
`app/build.gradle` plus a bean method in `app/` naming it. `core/` never needs
to change for a connector to be added (star topology, D6) — see
`core/build.gradle` for the enforced constraint.

Start from [docs/connector-authoring.md](../docs/connector-authoring.md), which
covers what a connector may and may not do, and from `sfera-tasks`, which is the
first module that actually does it. Four things it demonstrates that are easy to
get wrong:

- **The bean name is the connector's name.** A flow's side declaration carries
  that name and nothing else — no credential, no client, no URL (N10, D90).
- **The page cursor names a value, never an offset**, or a record updated during
  a load is silently skipped (D119).
- **A limitation is declared, not faked.** An external system with no deletion
  or no attachments says so through `capabilities()` and raises from the
  methods, rather than returning an empty list the core reads as "there are
  none" (F9, §12).
- **`ConnectorContractTestSuite` runs unmodified.** Extending it is what turns
  the contract's prohibitions into a build failure instead of a review
  conversation.

`ms-tfs` is the one to read for three things `sfera-tasks` cannot show, because
its system is the first that offers them:

- **revision history as a declared capability.** It is the only connector
  answering `supportsRevisions(true)`, so it is the only place the D83–D89
  replay path runs against a system that really keeps history.
- **a real JSON Patch write path.** Its API updates a work item with an
  `application/json-patch+json` document, so it declares partial update and
  never reads before writing a field.
- **links addressed by link type from the flow's configuration.** A
  `kind: link` field's native name is a work item link type
  (`System.LinkTypes.Related`), discovered alongside the fields and checked when
  the document is saved — never a table inside the connector.

It is also where to look for what a client library costs: an API-version
negotiation you did not ask for, a retry layer under your own, process-wide
transport settings, and an exception hierarchy carrying no HTTP status. Its
README says which of those it accepted and which it routed around.
