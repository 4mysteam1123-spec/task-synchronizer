# Flow configuration

One JSON document per flow, stored on that flow's row (`flow.config`, with
`flow.config_version`), is the single source of truth for how the flow
synchronizes (F3, §8.3). This page is for two audiences: whoever authors such a
document, and whoever is adding a capability that needs to configure something
per flow.

Owned by the `flow-config` capability
(`core/src/main/java/org/tasksyncronizer/core/flowconfig/`).

## The envelope

The envelope is the only structure the core itself interprets:

```json
{
  "sides": {
    "A": {"connector": "own-system", "own": true},
    "B": {"connector": "jira"}
  },
  "selections": {
    "task": {}
  }
}
```

- **`sides`** — exactly two, labelled `A` and `B`. These are the labels
  `entity_pair` already identifies sides by (`external_id_a` / `external_id_b`,
  D79), so a pair row and its flow's configuration agree without a translation
  step. Each side names the connector that serves it, and exactly one declares
  `"own": true` — the organization's own system. F14's master choice, D106's
  `toOwn`/`toExternal` and D104's write side all resolve through that
  designation, and code resolves it in exactly one place:
  `FlowConfigEnvelope.sideFor(Direction)`.
- **`selections`** — the selections this flow synchronizes, each an
  addressable object. Not a flat field: watermark and load progress are keyed by
  `(flow_id, selection, side, scope)` (D78). A key here is a **label belonging
  to the flow**. It is *not* required to name anything an external system
  recognizes as a type, and the core never sends it to one; which records the
  selection covers is declared per side by [`scope`](#scope). One selection may
  span several of a system's own types, which is why a field mapping under a
  selection describes how a *field* resolves to canon and back, never how an
  external *type* does. Where a system requires a type on creation, that value
  arrives as a mapped field like any other.
- **`polled`** — optional, default `true`: whether the flow polls this side
  for changes (FC-10, D139). See below.
- A side declaration is closed to `connector`, `own` and `polled`. It carries
  **no credential of any kind** (N10, D90, D91) — a credential-shaped key is
  rejected by name, with the same guard connector-contract uses at the mapping
  boundary.

### `polled` — the direction out of a side

A direction S→R is **open** exactly when S is polled and R declares at least one
`write` entry — one rule for the whole platform, read through one predicate
(`SelectionMapping.carriesFrom`), never assembled at a call site.

`"polled": false` closes the direction out of the side, not one call. The side
is never enumerated for changes, and nothing found on it travels: a change seen
by reading it as the counterpart, its links, attachments, comments and
deletions all stay outstanding and travel once the flag is back. It is **not**
"the side is not read": the flow still writes to it, reads back what it applied
(so its `read` section still matters), reads it as the counterpart in a
comparison, reconciles it for deletions, and checks access to it at activation.
Nor does it declare a master — a divergence of both sides is still presented
while any direction of the pair is open.

The save path holds the three shapes together:

- only the **own** side may be declared unpolled — the external side is the
  initial load's only source, so a flow with it unpolled would load nothing
  (FC-11);
- a **polled** side must declare a `read` section (MAP-21), and the side
  opposite it must declare a `write` (MAP-22) — otherwise the flow would read a
  side it can do nothing with. An empty section counts as absent; an entry with
  `when` counts as declared;
- an **unpolled** side may keep its `read`, its `scope`, and the side opposite
  it may keep its `write`: all of it is dormant configuration and starts working
  the moment the flag comes back, which is what the flag exists to preserve.

Everything else in the document is a *section*, owned and validated by the
capability that registered it. A key at a section position that matches no
registered section is **rejected, naming the key** — never accepted and ignored.
A typo'd section that is ignored means a flow runs with a rule its author
believes is in force, and nothing reports it.

## Registering a section (for capability authors)

Do **not** add your capability's settings to
`core/src/main/resources/flowconfig/envelope-schema.json`. That file describes
the envelope only, and its *structure* does not change as capabilities land —
what a key means may be corrected, as `flow-selection` corrected the reading of
the level `selections` names, but no capability adds a key of its own to it.
Ship your section's schema next to the code that reads it, and register a
descriptor:

```java
public static final SectionDescriptor MASTER = SectionDescriptor.of(
        "master",                    // the key you reserve, globally unique
        SectionLevel.FLOW,           // FLOW (next to `sides`) or SELECTION
        """
        {"type": "string", "enum": ["A", "B"]}
        """);                        // your subtree's JSON Schema, as text
```

which configures like this:

```json
{
  "sides": {"A": {"connector": "own-system", "own": true}, "B": {"connector": "jira"}},
  "selections": {"task": {"scopes": [{"name": "project-x"}]}},
  "master": "A"
}
```

Pass every descriptor to `SectionSchemaRegistry.of(...)` once, at startup. Two
capabilities claiming the same key fails there — before any document is saved.

**Native field names are not checked by anything.** If your section points at
fields of an external system (as mapping-config's `mappings` does), the platform
stores the name as written: it reads no schema of that system, so a name the
system does not have is accepted here and refused by that system on the first
write that uses it (FC-5.2). Validation reaches no external system at all, which
is what makes the save-time and startup halves give the same answer on the same
document (FC-6.5).

**If your section has a rule its schema cannot state** — a set of
correspondences that must be reversible (D44), a directional entry naming a
canonical field the same section declares — register a `SectionCheck` alongside
the schema:

```java
public static final SectionDescriptor DEFERRED_WORK = SectionDescriptor.of(
        "deferredWork",
        SectionLevel.FLOW,
        DEFERRED_WORK_SCHEMA,
        PairLifecycleSections::check);     // what JSON Schema cannot say
```

(The check itself lives in its own class next to the section — nothing requires
that, but a section's rules grow.) It runs in the same save path, immediately
after your subtree satisfies your schema, and its violations are attributed and
located exactly as a schema violation is. Registering it here rather than
validating from your own entry point is what keeps one rule from passing at
save time and failing at startup. A subtree your schema rejected is not handed
to it: your check is written against the shape your schema guarantees.

**A check is handed three things: your subtree, its JSON pointer, and the whole
document.** The third exists because one rule needed the envelope — which
connectors a flow's two sides name decides which enum dictionary an `enum` field
addresses (MAP-3.9) — and it is not in the `mappings` subtree. Read it with
`FlowConfigEnvelope.connectorOf(document, side)`; do not derive a second answer
of your own. Most checks ignore it.

**If your rule needs something outside the document altogether**, declare a
**port** beside your section and let the deployment supply it — the way
mapping-config declares `EnumDictionaryFields` next to `UserIdentityResolver`
and `CrossFlowValueSource`. A check does not take a `DSLContext` and does not
know which capability stores the answer. Give the port a total default that
states the truth for a deployment without that capability (for the dictionary:
"this pair records nothing"), never one that quietly skips the rule.

If your section is built rather than declared as a constant — because it takes
such a port — expose a factory (`MappingSections.mappings(port)`) instead of a
public static field, so no call site can register the version with no port by
accident.

One thing follows from *when* it runs. A check that throws, or answers `null`,
becomes a violation of your own section rather than an exception out of `save` —
so a bug in your check cannot turn a rejection into a failure the caller cannot
interpret, nor abort startup validation for every remaining flow.

Rules worth knowing before you design your section:

- Section keys are claimed **globally**, not per level, so one word cannot mean
  two things in one document.
- Your schema is validated **only** against your subtree, and violations name
  your section — no other capability's schema mentions yours.
- A schema that is not a schema fails at registration, not on whichever document
  happens to exercise it first.
- A violation's `path` is a JSON pointer into the whole document, exact down to
  the array element (`/selections/task/scopes/1/name`) — it is read next to the
  document it describes.

## Sections registered today

| Key | Level | Owner | What it configures |
|---|---|---|---|
| `mappings` | selection | mapping-config | per-side field mappings and short inline enum correspondences (D100, D45) |
| `skipRules` | selection | mapping-config | conditional, directional record skipping (D106) |
| `deferredWork` | flow | entity-pair-lifecycle | the deferred-work TTL and its sweep interval (D30) |
| `scope` | selection | flow-selection | which records of each side a selection covers (F16, D78, D98) |
| `changeDetection` | selection | change-detection | the overlap window Δ each poll reaches back by (D38, CD-3) |
| `propagationLag` | flow | change-detection | the propagation target the flow's actual lag is compared against — a measure, not a lever (N7, CD-17) |
| `revisionReplay` | selection | revision-replay-steady-state | whether revisions accumulated between two polls are carried one at a time (F20, D109, RR-1) |
| `incidentThreshold` | flow | operator-console | how many distinct pairs one cause may hold before the flow stops itself (D131, OPS-11) |
| `recordUrls` | flow | operator-console | where a record of each side can be opened (D67, OPS-2) |
| `deletions` | flow | deletions | whether this flow carries deletions; declaring it schedules the reconciliation pass (DEL-13) |
| `attachments` | flow | links-attachments | whether this flow carries attachment bytes; declaring it schedules the attachment job (LINK-31) |
| `comments` | flow | comment-transfer | whether this flow carries comments, and what becomes of their authorship; declaring it schedules the comment job (CMT-4, D147) |
| `master` | flow | conflict-resolution | which side wins where **both** moved away from the snapshot — a tie-break, never a direction (F14, D51, D53, D65, CR-10) |

### `scope`

```json
"selections": {
  "escalations": {
    "scope": {
      "A": {"filter": "queue = 'escalations' and state != 'archived'"},
      "B": {"jql": "project = OPS AND labels = escalated"}
    }
  }
}
```

Which records of each side this selection covers. The subtree under a side is
handed to that side's connector as the `ScopeDescriptor` of
`listChanged(scope, since, cursor?)` and `listIds(scope, cursor?)` — the
parameter the contract has carried since it shipped. No new method, parameter or
side channel exists to carry a scope, and none should be added.

- **Written in the side's own query language, and the core reads nothing inside
  it** (D98). What you put there is whatever that connector documents; only it
  can parse it. The document is stored and delivered verbatim.
- **Keyed by the flow's own side labels** (`A`, `B` — D79). A subtree under any
  other key is refused at save time, naming the key. It is not ignored: a
  scope silently attached to no side is a flow that reads everything while
  its author believes it reads one project, and the pair count is the first
  place that shows.
- **A side that declares no scope means that side in full**, which is what
  every flow did before this section existed. Omitting the section entirely is
  therefore always valid and always backward-compatible.
- **A connector refuses a scope it cannot honour, rather than widening it.**
  A pass that fell back to enumerating everything would synchronize records the
  flow never selected, and report nothing. Nothing catches this at save time,
  and nothing can: a scope is opaque to the core by construction (D98), so
  there is no equivalent of the mapped-field check to run against it. **The
  sferaTasks connector serves one setting, `query`** — a `sfera-dsl` predicate,
  composed with its own state and watermark predicates through `and` — and
  rejects any other key by name. A field name the system does not know fails on
  the first request (`400 Unsupported identifier '…'`) rather than quietly
  finding nothing, so a bad scope there surfaces at the first
  `INITIAL_LOAD` tick. It also self-heals: each tick re-reads the document, so
  correcting it through the save path recovers the flow without a restart.
- **A connector may *require* a scope, and one does.** "A side that declares
  no scope means that side in full" is a rule about the core, not a promise
  every system can keep: **the `msTfs` connector rejects an empty scope**,
  because a TFS collection spans every team project in the organization and
  reading one whole is never what a flow meant to ask for. Its settings are
  `teamProject` (**required**), and optionally `workItemTypes` (a list — one
  selection may legitimately span several of TFS's own types and still have one
  set of field mappings), `areaPath`, `iterationPath` and `filter` (an
  additional WIQL predicate). Any other key is rejected by name.

  ```json
  "scope": {"B": {"teamProject": "Contoso", "workItemTypes": ["Bug", "Task"]}}
  ```

  The `filter` is a filter and only a filter: a fragment naming `SELECT`,
  `FROM`, `ORDER`, `ASOF` or `UNION`, or opening a comment, is refused, because
  the page ordering is that connector's guarantee to the core (D119) rather than
  something a flow may weaken. As with every scope, nothing catches a
  missing one at save time — so an omitted `teamProject` fails every
  `INITIAL_LOAD` tick until the document is corrected, and self-heals when it is.
  This is written here because an analyst meets it before a flow does.
- **Editing a scope restarts that side's backfill.** A cursor is only
  meaningful against the listing that produced it, so the pass records which
  scope it was paged under and starts that side over — rebuilding its match
  index with it — when the two no longer agree. Pairs already created are left
  alone; this decides what is read next, not what has already been synchronized.
- **This is the level the duplicate-pair defect lives at.** A flow declaring two
  selections against one system, with no scope, enumerates the same full listing
  twice and creates an `entity_pair` row for every record under *each*
  selection — nothing raises, because from the load's point of view both passes
  did their job. Declaring a scope per selection is what separates them.
- **Keep a flow's selections disjoint, or its links stop resolving.** The same
  applies to selections that merely overlap in part. A link names its target by
  the side and the identifier alone — it declares no target selection (D121) —
  so a record covered by two of this flow's selections is claimed by two pairs,
  and every link to it is reported as `MATCH_AMBIGUOUS` and left unwritten, with
  the linking pair parked in `NEEDS_ATTENTION`. Nothing rejects overlapping
  selections at save time and nothing can: a scope is opaque to the core (D98),
  so no check can tell whether two of them describe the same records.

Not here yet: several *named* scopes per selection, per-scope progress keying,
and re-scoping a live flow. Those stay with `multi-scope`, the last of them
blocked on runtime configuration reload (F12, D81).

### `comments`

```json
"comments": {"transferComments": true, "attribution": "header"}
```

- **Off unless declared, and `attribution` has no default.** A document turning
  the transfer on without `header` or `none` is refused at save time, naming the
  place: both outcomes lose something — the text's purity or the authorship —
  and the platform does not choose for a flow (CMT-5). Any other key is refused
  by name; the job's interval, its budget and the time zone of the header are
  deployment properties (`tasksyncronizer.comments.*`), not the document's.
- **Comments are a section, not a seventh `kind`, and that is not a ban on a
  native name** (CMT-4). The platform checks no native field name, so a mapping
  that writes a scalar into the attribute a system keeps comments in is saved
  like any other — and in «Сфера.Задачи» such a write **appends a comment**
  (measured). That is a defect of the document, which this section neither
  fixes nor detects; `config/flows/sfera-tfs-kavkis/` carries one.
- What turning it on costs, and what is not carried (edits, deletions), is in
  [deployment.md](deployment.md#comments-and-why-a-copy-is-recognized-by-a-row-rather-than-by-its-text).

### `master`

```json
"master": {"side": "B"}
```

- **Optional, and its absence is a declaration.** A flow without the section
  declares no master, and a divergence of both sides behaves exactly as it did
  before `conflict-resolution` shipped: nothing is written, the pair goes to
  `NEEDS_ATTENTION` and one incident per diverged field is raised (`CR-10.3`,
  `APL-5`). Made required, the section would declare every stored document
  invalid at once — and the platform migrates no stored document anywhere.
- **It breaks a tie; it does not choose a direction.** A change exactly one side
  made travels as it always did, in either direction, including on a record
  whose *other* field is contested (D53, `CR-9`). A master that applied its own
  whole state every tick would silently destroy uncontested work of the other
  side, and that is the design this section deliberately is not.
- **Two refusals at save time.** Moving master to the other side is refused by
  name once the flow has a single `entity_pair` row — a pair's snapshot is the
  state agreed under the master in force when it was written, and moving master
  over existing pairs requires rebasing them (D65, D48), for which no operator
  action exists today. Dropping the section on such a flow is refused for the
  same reason, because `A` → none → `B` in two saves is that same move. And a
  master declared on a side out of which some selection opens **no direction**
  — the side is not polled, or the opposite side declares no `write` — is
  refused naming the section, the selection and both sides: it would name a
  winner whose value cannot be written, changing nothing and saying so to
  nobody. It is the same argument and the same form as `MAP-22`.
- **Declaring one for the first time is always accepted**, however many pairs
  the flow has. That is the ordinary case, and refusing it would leave the
  section with no flow it could ever be turned on for.
- **No threshold key here yet.** How often a master resolution may fire before
  it is an alert (N9, D73) arrives with the change that reads it, together with
  its `v_flow_health` column; a key nobody reads goes stale before its first
  reader. Any other key is refused by name.
- What declaring one does *not* do — resolve what has already accumulated — and
  the query that reads how often it has fired are in
  [deployment.md](deployment.md#declaring-a-master-and-what-it-does-not-do).

### There is no matching section

A flow does **not** declare how a backfill finds a record's counterpart, and no
key in the document says anything about it. A source record's counterpart is the
record its `entity_pair` row names, and nothing else (D123); one with no row is
unmatched, and a counterpart is created for it unless a skip rule suppresses the
creation.

The `initialLoad` section this page used to describe — `matchBy` in its two
forms, and `matchOnly` — is gone, along with the key index a match by field
value needed. A document still carrying that key is **rejected by name** on
save, like any key no capability claims; it is not ignored.

Two consequences worth knowing before pointing a flow at a system:

- The identifier a pair is found by is the one the connector returns
  (`ExternalEntity.id`) — `number` in «Сфера.Задачи», `System.Id` in Microsoft
  TFS. Nothing in the document repeats it, so nothing in the document can name
  the wrong field.
- `entity_pair` is therefore the only record of what is paired with what, and it
  cannot be reconstructed from the two systems. A flow pointed at a receiving
  system that **already holds** the matching records will create second copies,
  and will not report anything: from the platform's point of view that is a
  first load. Seeding `entity_pair` beforehand is an operator's action, it goes
  through the pair lifecycle rather than an `INSERT` (D57, D71), and it belongs
  to `operator-console` — `flow-admin-api` manages flows and never writes a
  pair.

## A worked document: a flow at full size

`config/flows/sfera-tfs-products/flow.json` is the repository's first flow
document between two real connectors — «Сфера.Задачи» on side `A` (the
organization's own system) and Microsoft TFS on side `B` — covering one TFS team
project, `Products`, and its seven work item types in a single selection. It is
worth reading before writing a second one, because it shows the shapes this page
describes at the size they actually reach: **460 canonical fields** on the TFS
side and 441 on «Сфера»'s, a scope on both sides, **one** reversible translation
table inline — the work item type — with the other 138 `enum` fields resolving
through the connector pair's dictionary instead, two link fields, three skip
rules, and a side that declares **no write section at all**. Whole, it goes
through the validating save path in about a quarter of a second.

Nine things about it that a reader will want the reason for:

- **It lives under `config/`, not in test resources, and a test reads it from
  there.** Nothing reads a document off disk — not at startup, not ever
  (D125): an operator carries the file and submits it over the flow-admin
  surface. A copy under `src/test/resources` would go on passing while the file
  that ships rotted.
- **Its composition is checked against a document, not maintained by hand
  alone.** `ProductsFieldCoverageTest` parses
  [the work item field registry](tfs-workitem-field-registry.md) and compares
  in both directions — a registry row applicable to the selection with no entry
  in the document, an entry the registry does not name, a mismatched kind or
  native field name. What is deliberately left out is a named list with a
  reason, so "we decided not to" cannot be confused with "we forgot".
- **A required field of the receiver that the sender has no source for is filled
  by a constant** in the read entry of the sender's side, never by `onUnmapped`
  — see [mapping-configuration.md](mapping-configuration.md#scalar). The
  policy fires when a value fails to resolve; a value the sender's type has no
  field for never reaches the canon at all, so there is nothing for a policy to
  act on and the receiver refuses just the same.
- **One canonical field may be answered by different native fields in different
  record types**, and that is what a conditional entry is for: `estimation`
  comes from `Effort` in three of the seven types and from `OriginalEstimate` in
  two others, and each entry names the types it applies to.
- **A field that is read but written nowhere is expressed by its absence from
  every write section** — nineteen of them here, the dates and authors the
  receiving system stamps itself. There is no `direction` key to say so, and a
  document carrying one is refused by that key's name.
- **A translation table's key may be composite.** Work item status is keyed
  `Тип/Статус`, because one and the same status string means different things in
  different types and a simple key would collapse two native values onto one
  canonical — which is exactly the irreversibility D44 refuses.
- **All but one `enum` field declare no inline correspondences, and that absence
  is the declaration.** 138 of the 139 — area path, iteration path, tags and
  every other translated value — are carried by the connector pair's enum
  dictionary instead: a thousand-odd values inline would make the document
  unreadable, and every value newly created in the external system would mean
  stopping the flow to add it. The one that stays inline is the work item type,
  and it is inline because a miss there is an *uncreated* record rather than a
  lost field. See [mapping-configuration.md](mapping-configuration.md#enum).
- **A direction a document does not carry is closed by the side's `polled`
  flag, not by the missing write section and not by a rule.** Once a
  selection's backfill has drained, a poll cycle reads every side the flow
  polls, and a record with no pair goes to the same creation path whichever side
  it came from — so the TFS side's absent write section alone would produce an
  empty draft and a refusal from the receiving connector, leaving a permanent
  `PENDING` pair per own-side record. An unconditional skip rule used to stand
  in for this and was not enough: it suppressed the creation while the side was
  still enumerated every cycle. The own side therefore declares
  `"polled": false` (D139): it is not enumerated at all, and the direction out
  of it is closed as a whole — see [`polled`](#polled--the-direction-out-of-a-side).
- **A selection covering several of the external system's types carries the type
  as a field value**, not as the selection label: the label belongs to the flow
  and is sent to no external system (D78).

Its own README states what the flow deliberately does not carry, every fixture
value that has to be replaced before it is pointed at a live collection, and the
preconditions for enabling it that no green test speaks to.

## Saving and validating

`FlowConfigService.save(flowId, document, expectedVersion)` validates the
envelope, every registered section, and every mapped native field **inside the
save transaction, before the row is written** (D11). Outcomes:

| Result | Meaning |
| --- | --- |
| `Saved(version)` | Persisted; `config_version` advanced |
| `Rejected(violations)` | Nothing written; **every** violation reported, so the document is corrected in one pass |
| `VersionConflict(currentVersion)` | Another editor saved in between; re-read at `currentVersion` and retry |
| `UnknownFlow(flowId)` | No such `flow` row |

Concurrency is a compare-and-set on `config_version`, **not** the flow's
advisory lock. Saving a configuration mutates no `entity_pair` row, and the lock
is held for a whole job's duration — a save that took it would queue behind that
flow's running poll cycle. This is a deliberate exception to AGENTS.md's lock
rule, guarded by `SavePathTakesNoFlowLockTest`.

`FlowConfigStartupValidation.validateActiveFlows()` runs the identical validator
over every stored document at startup, reporting per flow and continuing — a
document stored by an older version of the service can stop satisfying a rule a
newer one registers, and the flow's next poll is too late to find out. "The
identical validator" is now literally true of the outcome as well: no part of
validation asks an external system anything, so the same document validated at
startup and at save gives the same answer (FC-6.5). The two used to differ.

A flow whose `config` is null is **not active**: it is not invalid, and no work
is scheduled for it. It contributes no report either — the report count is the
number of documents actually checked, so "everything is fine" stays
distinguishable from "nothing ran".

Both halves are wired into the deployable service by `FlowConfigConfiguration`
in `app/`: the startup pass runs on `ApplicationReadyEvent`, and an invalid
document is logged at ERROR without stopping the service — one flow whose
document is out of date is not a reason to leave every other flow
unsynchronized. A capability contributes its `SectionDescriptor` as a bean; the
wiring module never names it.

### Connector names

A side's `connector` must name a connector the deployment actually runs
(FC-5.4). A side no connector answers for can be neither read nor written, so
the flow would never begin working — and the name is one the author wrote, so
it is rejected by name rather than left to fail later. The set the validator
checks against is supplied by the deployment as `DeployedConnectors`; a
deployment that has been told of no connector at all accepts every name, since
it cannot tell a typo from a name it has not heard of, and reporting every side
of every document would be noise.

This is the **only** thing validation knows about the outside world. It reaches
no external system, and there is nothing else about one it could check: the
platform reads no schema, so it does not know which fields a connector's system
has, whether they are writable, or whether they still exist. Every one of those
is answered by that system on the first request that touches the field.

## Submitting a document

A document reaches a flow over the flow-admin surface (D125) and by no other
path — `PUT /api/admin/flows/{id}/configuration`, with the document itself as
the request body. See [deployment.md](deployment.md#operating-flows) for the
whole of it. Two consequences belong on this page:

- **Only a stopped flow accepts one** (D127), so an edit is stop → replace →
  start. Stopping forgets nothing: the document, the load progress and the
  `entity_pair` rows all stay, and starting resumes rather than restarts. A tick
  that was already running when the flow stopped plays out on the document it
  read at its start.
- **Every accepted save is kept**, so an overwritten document can be read back
  by its version and submitted again.

## Not delivered yet

**Re-scoping a flow without stopping it (F12, D81).** The rest of "runtime
reload" is delivered — an edit reaches a running deployment as stop → replace →
start, because both live handlers re-read the document each tick. What is not
delivered is changing a flow's declared scope while it keeps running; no
capability may assume it.

**An operator-facing UI (N8).** The surface above is HTTP and machine-readable;
v1 ships no page to drive it from, and incident triage stays
`operator-console`'s.
