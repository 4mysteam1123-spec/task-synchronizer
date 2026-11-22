# Writing a connector

Guidance for implementing [`Connector`](../core/src/main/java/org/tasksyncronizer/core/connector/Connector.java)
(D8). The authoritative rules are in
[`sync-platform-requirements-v2.0.md`](./sync-platform-requirements-v2.0.md) §7.3;
this file explains how they land in code and why they are shaped the way they are.

A connector is a **pure structural adapter**. It speaks its external system's
native representation, and holds no semantics of its own.

| The connector owns | The core owns |
|---|---|
| Which endpoint, HTTP method, and body position a **native field name** maps to | Which fields changed, to what, and under which native name (D99, D104) |
| Applying `scope` as a filter (D98) | Producing `scope` from flow config, and never reading inside it |
| Nothing about `selection` — it is the flow's own label | Naming selections, and deciding what each one covers (`flow-selection`) |
| Its own credentials (D90, N10) | Nothing about credentials — it has nowhere to put one |
| Pagination mechanics against its API | Driving pagination, and storing the cursor opaquely (D119) |
| Rate limits, retries, circuit breaking against its API (D19) | Rescheduling work that outlives the process (D35) |
| — | Canonization, enum mapping, user resolution, cross-flow lookup (D100, D104) |

## Reading: return native JSON, not canonical entities

`get` and `listChanged` return [`ExternalEntity`](../core/src/main/java/org/tasksyncronizer/core/connector/ExternalEntity.java),
whose payload is the external system's own JSON. The core's mapping layer turns
that into a canonical entity by evaluating the flow's `read` expressions
(D100) — mapping is part of the sync engine, not part of the connector.

The names those expressions point at are your system's **native** field names,
written by hand in the flow's configuration. The platform reads no schema of
your system and compares them with nothing (D9 and D10 are withdrawn), so a
name your system does not have reaches you on the first write that uses it —
see *Address by `nativeField`* below for what that obliges you to do with it.

## `selection` is the flow's label, not your system's

The `selection` you are handed — as `EntityDraft.selection` — is a **label
belonging to the flow**, not a type,
table or category your external system recognizes. Which records that selection
covers is declared per side in the flow's own configuration and reaches you as
`scope`; one selection may span several of your system's types, or correspond
to none of them.

So: do not route a request by it, do not require it to resolve against a native
type, and do not derive a native default from it. Where your system requires a
type on the entities it creates, that value arrives among the draft's mapped
values like any other field — a connector that substituted the label would file
every record the flow synchronizes under one type, succeed, and leave no error
anywhere. It is the same prohibition as guessing a native field name, one level
up.

You *may* use the label to tell one selection from another — as a key into your
own configuration, or in a message — since it is stable per flow and selection.

This is the mirror of `scope`'s rule: the core passes `scope` down without
reading inside it, and you pass `selection` no further. Both are checked by
`ConnectorContractTestSuite`.

Three fields do come out of the payload and into the contract, because the
engine needs them before any mapping has run: `id`, `updatedAt` (the watermark
is driven off it, so it must be the external system's clock, never the
connector's), and `deleted`.

## Writing: `update` gets a patch, `create` gets the whole entity

`update(id, patch)` receives only the fields that changed since the last
snapshot (D99). **A full-resource overwrite is forbidden.** Handed the whole
desired entity, a connector cannot tell "a field this flow does not map" from
"a field this flow deliberately cleared", so it would silently wipe every
external field outside the mapping on every sync cycle.

Every value in the patch is already resolved (D104) — enum mapped, user
resolved, lookup evaluated. Do not implement `$mapEnum()` or `$resolveUser()`
in a connector: duplicated per connector, they drift, and two connectors
resolving the same canonical value differently breaks the star topology's
guarantee that all semantics live in the core and flow config (D6, 6.2).

`create(draft)` receives the complete entity, since there is no snapshot to
diff against yet.

### Address by `nativeField`, never by `canonField`

Every change and every draft value carries **the native field it is written
under**, taken from the flow's configuration — the one place it is written by
hand and can be corrected (CONN-10.3). Write under that name. Do not translate a
canonical name into a native one — not with a table of your own, and above all
not by assuming the two coincide: a connector that writes canonical `title` into
a system whose field is `summary` succeeds, leaves `summary` at its old value,
and rewrites the same entity on every cycle with no error anywhere.

**Nothing checked that name before it reached you.** The platform reads no
schema of your system, so a name it does not have arrives here like any other.
If your system refuses a write to an unknown field, pass that refusal on —
that refusal is now the only way such a typo is ever found. If your system
accepts one silently, say so in your module's README: that is the case schema
discovery existed for, and finding one is the stated condition for bringing it
back.

`canonField` stays in the change and stays useful — it is how you tell fields
apart, a link from a scalar, say. It is simply not an address.

One canonical field may arrive under **different** native names on different
records: a flow may legitimately address one canonical concept to different
fields for different categories of record (`mapping-config`, MAP-19). So
"the native name of this canonical field" is not a fact to cache between calls.

Two change shapes exist, and the compiler makes you handle both:

- `CanonFieldChange.ResolvedValue` — `{canonField, nativeField, kind, nativeValue}`,
  for scalars and `cardinality: one` links.
- `CanonFieldChange.LinkSetChange` — `{canonField, nativeField, added[], removed[]}`, for
  `cardinality: many` links (D117). Not a merged array, because most systems
  offer only per-element add/remove for links (Jira issue links being the
  standard case); given the final array, a connector would have to read the
  current link state to compute the delta, which is the read-modify-write D99
  exists to forbid. If your API *does* support bulk replace, reconstruct the
  target set from `added`/`removed` plus the state you already know.

On `create`, a many-cardinality link arrives as its full resolved list — the
`added`/`removed` shape describes a transition, and there is no prior state.

### Which write path to use

| Your external API | Declare | Extend |
|---|---|---|
| Supports PATCH / partial PUT / targeted calls | `PartialUpdateSupport.supported()` | [`PartialUpdateApplier`](../core/src/main/java/org/tasksyncronizer/core/connector/PartialUpdateApplier.java) |
| Whole-resource writes only, with ETag or a version number | `PartialUpdateSupport.unsupported(ETAG \| VERSION_NUMBER)` | [`ReadModifyWriteUpdater`](../core/src/main/java/org/tasksyncronizer/core/connector/ReadModifyWriteUpdater.java) |
| Whole-resource writes only, no concurrency primitive | `PartialUpdateSupport.unsupported(NONE)` | `ReadModifyWriteUpdater`, and see the limitation below |

`ReadModifyWriteUpdater` sends the version it read as the write's precondition
and raises `ConcurrentModificationIncident` (D70 classifier
`CONCURRENT_MODIFICATION`) when the external system rejects it. **Do not add a
retry loop around a conflict.** Re-reading and rewriting re-applies your patch
on top of a change nobody has looked at, which is exactly the silent overwrite
the precondition just prevented.

It assembles a *native* payload for you, and it needs no naming table from you
to do it: each change already carries the native field it is written under
(see **Address by `nativeField`** above).

## Declaring what your system cannot do (F9, §12)

Two shortfalls are declared through `capabilities()` rather than discovered by
the platform failing against you, and both change what the contract suite
expects of you:

| Declaration | Default | What it means |
|---|---|---|
| `supportsRevisions(true)` | `false` | your system keeps a per-entity history, and you implement the two conditional methods below |
| `supportsDeletion(false)` | `true` | your system offers no deletion at all, and your `delete` raises a `ConnectorException` naming the limitation |

`supportsDeletion` is the one flag whose default is the permissive answer, and
deliberately: `delete` is a *required* method of the surface, so the flag records
an exception to the contract rather than an optional extra. Defaulting it to
`false` would silently exempt every connector from D4's idempotent delete.

Declaring `false` and then succeeding quietly is the failure mode to avoid: it
tells the platform an entity is gone that is still there, which the next
reconciliation reads as a deletion on the other side. `ConnectorLimitations.describe(...)`
generates the §12 paragraph from the declaration, so a connector that later
moves to an API with deletion stops claiming the limitation on the same commit
it stops having it.

The same reasoning covers attachments, and they have **no flag at all** — a flag
nobody would read goes stale before its first reader arrives, and every connector
in this repository carries bytes. The surface is two methods (`CONN-24`):
download one attachment by the identifier the upload returned, and upload one
onto an entity. Neither has a default that raises, because there is no declared
capability gating them the way `supportsRevisions` gates the revision pair.

If your system carries no attachment bytes, **raise from both** and name the
limitation. Never answer emptily: an empty download reads at the core as content
that was carried, and the transfer records a reference for bytes that never
moved. A permanent refusal costs one incident per pair (`LINK-30.3`), not a
refusal every tick — and the declaration that would let the platform know in
advance is owed to the change that first connects such a system, which will have
a reader for it.

Two things the surface deliberately does not have. **Listing attachments**: the
core learns which attachments a record has from a `kind: attachmentRef` field in
the ordinary paged read it performs anyway (`LINK-27`), so a listing method
would be a second way to ask a question already answered. **Removing one**:
nothing calls it while the transfer takes nothing out of the collection
(`LINK-19`), and a method with no caller is the same defect as a flag with no
reader. If your system needs something beyond the attachment id to serve a
download — TFS wants a file name for a query parameter — fetch it privately;
that is your module's business, not the contract's (`CONN-24.4`).

And report `sizeBytes` in **bytes or `-1`**. A system reporting kilobytes, or a
rounded figure, gets `-1`: sferaTasks answers `0` for a 25-byte file, and a
converted number would be a measurement it never made (`CONN-24.2`).

## Comments: three methods, and a write that is never repeated (CONN-25)

The surface carries three comment methods, each with a caller in
`comment-transfer` (D147), and — like attachments — no capability flag and no
default that raises:

| Method | Caller | What it must do |
|---|---|---|
| `commentPresence(entity)` | the poll tick, for every record it delivered | answer out of the payload you already returned, **with no request at all**: `NONE`, `PRESENT`, or `UNKNOWN` when the payload does not say |
| `listComments(entityId)` | the comment job, once per pair-side it looks at | every comment on the record, **oldest first**, as `ExternalComment(id, text, textFormat, authorLabel, createdAt)` |
| `addComment(entityId, draft)` | the comment job, once per comment it carries | write one comment and return it under the `id` `listComments` will serve it by — that id is the comment's whole identity to the platform (CMT-2) |

- **`commentPresence` does no I/O, and when in doubt it says `UNKNOWN`, never
  `NONE`.** It is asked about every record of every poll cycle, so a request
  there is a request per record per cycle spent finding out whether a request is
  worth making. `NONE` is the one answer that stops the job looking, so a payload
  carrying neither comments nor a count — sferaTasks' paged listing — answers
  `UNKNOWN`. A count equal to last time is not `NONE` either: a count of live
  comments stays put when one is added and another deleted.
- **`listComments` walks your API's pages itself.** The core has nowhere to keep
  a cursor between them, and no text is stored between ticks. If one call costs
  extra requests on the wire — TFS reads the work item's team project first —
  say so in your README.
- **`addComment` goes through `ExternalApiGuard.callOnce`, never `call`.** No
  system here gives a comment an identity by content, so a retry after an answer
  that never came is a second comment, written before the platform's reservation
  check (CMT-9) can look. `callOnce` keeps the throttle and the breaker of the
  **same** guard instance — a second guard with one attempt would have a breaker
  that never sees the first one's failures — and lets the failure out as it is.
  Keep the transport's exception as the cause: that is how
  `ExternalApiGuard.neverLeftThisProcess` tells a connection that was never
  made from a request that went out. A retry your client library makes on its
  own and cannot switch off is not forbidden, but name it in your README (`azd`
  repeats a `429`/`503` carrying `Retry-After`).
- **Declare `commentTextFormat`** — `PLAIN` or `HTML`, the markup your system
  stores the text in — and translate nothing yourself: the core does (CMT-6),
  and it needs the *receiving* side's format before it has read anything from
  that side. The default is `HTML` because it fails loudly: escaped markup in a
  system that stores text verbatim shows its tags and loses nothing, while raw
  text in a system that reads it as HTML loses everything from the first `<`,
  silently, with `200` (measured on TFS). Declare what your system does, backed by
  a recorded response — the suite selects no branch by this declaration, so a
  wrong one shows only in the receiving system.
- **A system without comments refuses from both `listComments` and
  `addComment`** and names the limitation. Never an empty list: a connector that
  writes and reads back nothing has the platform record a copy it can never find
  again and write it anew on every tick. The refusal costs one incident per pair
  (CMT-10).
- **A record your system does not hold is `TargetMissingException`** from both,
  naming the record rather than whatever your path ends in. It is a signal that
  sets the pair-side aside until a poll delivers the record again, never an
  incident (CONN-23).
- **A refused credential is not an absence of comments** (CONN-21): an empty
  list behind a revoked token reads as a flow whose comments have all arrived.

`ConnectorContractTestSuite` checks this on a record it makes itself —
`create`, then `addComment` — so no declaration point is added for it: that
`commentPresence` issues no request; that it does not answer `NONE` for a record
that has a comment; that a written comment is listed under the id the write
returned; that the comment's text leaves the process in exactly one request
(counted over requests carrying the text, so reading an address first is
allowed); and that a system refusing the write refuses the read too. Where you
stage a refused credential (`connectorRefusingAnUnauthenticatedRequest()`,
CONN-21), the suite also checks that `listComments` behind it is not an empty
list. **The answer that never comes is checked only if your module stages
it**: override `connectorWhoseCommentWriteNeverAnswers()` to return your
connector pointed at a fixture that takes the write and never answers, built with
a guard that **would** retry — under a one-attempt guard the check passes on a
connector writing through `call`. Without the subject the check neither passes
nor fails for you, and nothing counts it as passed.

## Proving access: `checkAccess` (CONN-22, D124)

`checkAccess()` takes no arguments, returns nothing, and must make **one
authenticated round trip** to your external system — under the very credentials
your connector works with — returning normally only when the system answered
and accepted them. There is no default implementation, and there must not be:
a method that can be left unimplemented will be, and the caller would hold a
check whose success means nothing.

What it proves is **access**, not reachability. A request that never passes
authentication would satisfy "the system answered" while leaving uncaught the
one wrong answer this contract admits that reaches the platform as a coherent
"there is no data" (CONN-21).

Pick the cheapest endpoint that says something about *the caller* — an
account-of-the-current-token endpoint, a connection-data endpoint. Do not pick:

- a **listing**, which depends on a scope this method is not given;
- a **particular record**, which can be deleted, so its absence would read as an
  absence of access;
- anything **cached in your own process**, which would succeed against a system
  that is down.

It takes no `selection` and no `scope`, and must not: access belongs to the
external system and its credentials, not to a flow's label (D78), and a scope
is written in your query language and opaque to the core (D98), so it cannot be
checked before the first enumeration.

The one caller is flow activation, once per side, before it writes anything
(FA-9). There is no periodic probe. Classify a failure exactly as you classify
every other request's: transient for what a retry mends, non-transient for a
refused credential.

## Revision history: optional, and the only optional part (D83)

Two methods on the contract are conditional — the only ones. A connector whose
external system keeps a per-entity revision history declares
`supportsRevisions(true)` in its `capabilities()` and implements them:

```java
List<RevisionRef> listRevisions(String id, Optional<String> sinceRevision);
ExternalEntity   getAtRevision(String id, String revision);
```

Everything else on the contract is required of every connector; a system that
cannot serve one of those methods says so through `capabilities()`, never by
leaving it unimplemented. Declare nothing and you inherit two defaults that
throw — the core consults the flag before it ever reaches for history, and a
default returning an empty list would read as "this entity has no history" if a
call site ever forgot.

Four rules the core relies on and cannot check for itself:

- **Oldest first.** The order of the returned list *is* the contract. Creation
  replays it in that order (D84), so a system that hands back
  newest-first must reverse it here.
- **The identifier is opaque, and stable.** The core passes `revision` back to
  `getAtRevision` and persists it as the resume point; it never parses it or
  compares two of them. Numbers, hashes and UUIDs are equally fine — what is
  not fine is a value that differs between two calls for the same revision.
- **`sinceRevision` is a hint, an unknown anchor is an error.** Filter
  server-side if your API can; return the full history if it cannot — both
  conform, and the core narrows what it gets. But if the anchor names a
  revision your system does not hold (pruned history, or another entity's
  revision), throw `ConnectorException`. Returning full history instead reads
  at the core as "this connector does not filter" and replays history already
  applied; returning an empty list reads as "nothing new since".
- **A revision is a state, not a diff.** `getAtRevision` returns the entity as
  it stood, in the same shape `get` returns, and carries that revision's own
  author and change date **as ordinary native fields** in the payload. Do not
  resolve the author to anything — the analyst maps it like any other field
  (D85, D104). A revision your system no longer holds is a `ConnectorException`,
  never the nearest surviving one and never current state.

Declaring the capability also opts you into the contract suite's revision
block, which needs your fixture entity to carry at least two revisions.

### A worked example (`ms-tfs`)

The first connector to declare it. TFS keeps a full ordered history of every
work item, so the shape of the implementation is worth copying:

```java
// listRevisions: page to the *end*, then narrow in the connector.
for (int skip = 0; ; skip += PAGE) {
    JsonNode page = get(url("/_apis/wit/workitems/" + id + "/revisions",
                            "$top", PAGE, "$skip", skip));
    page.path("value").forEach(revision -> history.add(new RevisionRef(
            revision.path("rev").asText(),                      // opaque, stable
            changeTimeOf(revision.path("fields")))));           // TFS's clock
    if (page.path("value").size() < PAGE) break;
}
```

Three things it gets right that are easy to get wrong:

- **the whole history, not its first page.** The endpoint pages, and an
  enumeration that stopped at the first page looks to the core like a complete
  history and loses its tail in silence;
- **`sinceRevision` is narrowed here**, because that endpoint takes no such
  filter — and an anchor the work item does not carry raises rather than
  returning everything or nothing;
- **`getAtRevision` asks for the relations too.** A revision is the whole state
  as it stood; read without them it would reach the core as an entity that had
  lost every link it had.

## Building on somebody else's client library

`ms-tfs` is the first connector that does not construct its own HTTP calls. Most
of the contract is unaffected — but four things change, and none of them
announce themselves.

**Everything stays observable at the HTTP boundary, and must.** The compliance
suite reads `WriteRequest(method, path, body)` from a WireMock journal, so a
library that speaks HTTP to a URL you give it keeps every prohibition checkable
on the real bytes. What that rules out is a library you can only drive through
an in-memory fake: D99 ("a patch, never a rewrite"), D117 ("a removal is named,
not echoed") and D90 ("no credential on the wire") would then be checked against
your own account of your intentions.

**The library brings behaviour you did not write**, and you own its
consequences:

- *API-version and route negotiation.* `azd`'s typed area builders resolve the
  server's resource areas and route templates over `OPTIONS` before their first
  call, cache that per process, and build their paths out of what came back. So
  `ms-tfs` uses the library's **generic request** with explicit URLs instead:
  against a fixture, a path composed from a hand-written locations document is
  not evidence about the connector, and a process-wide negotiation cache is
  shared state between calls.
- *A retry layer you cannot switch off.* It retries 429 and 503 carrying
  `Retry-After`, up to six attempts. One attempt as `ExternalApiGuard` counts
  them is therefore several requests on the wire, and your rate window, timeouts
  and breaker threshold have to be set with that multiplier in mind — `ms-tfs`
  halves its attempt budget for exactly this reason.
- *Process-wide transport settings.* Proxy, redirects, HTTP version and connect
  timeout live in one singleton, not per client, so two connector beans against
  two collections share them. There is no request timeout among them, which is
  why bounding a call's duration stays the guard's job.
- *An exception hierarchy with no HTTP status.* `AzDException`'s constructors
  take strings only, so classification is built on the error type the server
  named and on the transport exception's own type — never on `404`/`429`/`503`.
  That makes it the code in the module that breaks quietly, so: a test per
  branch driven by a real error body, and **unrecognized means non-transient**.

**Do not let a library type cross your module's boundary.** `azd`'s typed work
item model spreads `System.*` fields across typed properties — some primitive,
where an absent value is indistinguishable from zero — and collects the rest in
a map. Reassembling that into native JSON is a translation, which is what D104
forbids: read paths take the raw response body and hand it on.

### When the addressable name is not a field

`ms-tfs` is also the first connector whose mappings address something that is
not a field. A `kind: link` field's `nativeField` is a **work item link type**
(`System.LinkTypes.Related`), so your write path has to tell one from the other
by the change's `canonField` — that is what it is for — and address the write by
the name that arrived.

Nothing checks such a name before it reaches you: the platform reads no schema,
so a mapping declaring a write to a link type your write path cannot write —
TFS's `AttachedFile` and `Hyperlink` are the concrete cases — is accepted at
save time and refused by your system on every cycle. Raise; do not swallow it.

## Documented limitation: the unguarded write race (D108, §12)

A connector declaring `unsupported(NONE)` has a read-to-write window nothing
can detect a third-party write in. Per requirements doc §11/§12 this is
**accepted and documented**, not solved:

> A third-party write landing between the connector's read and its write is
> overwritten without a `CONCURRENT_MODIFICATION` incident, because there is
> nothing to detect it with. Mitigate with more frequent reconciliation (D3)
> for flows using this connector.

That sentence is generated from the declared capabilities by
[`ConnectorLimitations`](../core/src/main/java/org/tasksyncronizer/core/connector/ConnectorLimitations.java) —
derived rather than hand-written, so a connector that later moves to an
ETag-supporting API stops claiming the limitation on the same commit it stops
having it. A connector's README should include `ConnectorLimitations.describe(...)`
output where it is non-empty.

**Where it is empty and a limitation still exists, write it by hand.** The
derived text knows exactly two shortfalls — an unguarded read-modify-write
window, and no deletion at all. `ms-tfs` has neither and still has a race:
partial update **without a version precondition**. The API offers the primitive
(a `test` against the revision), and there is nothing to fill it with, since
`EntityPatch` carries no version and obtaining one means the read that
`supportsPartialUpdate: true` forbids. So a third-party edit between two cycles
is overwritten on the fields the patch names, no incident is raised, and
`ConnectorLimitations.describe(...)` says nothing. Do not bend the declaration to
make the text appear: declare what is true, write the caveat in the README, and
leave the gap as an obligation on `connector-contract`.

## Resilience: what you own, and what the scheduler owns (D19, D35)

Wrap your HTTP client in
[`ExternalApiGuard`](../core/src/main/java/org/tasksyncronizer/core/connector/ExternalApiGuard.java) —
one instance per external API, not per call, or the rate limit is per-caller
and therefore not a limit. It provides all three protections D19 requires:
throttling, exponential backoff **with jitter**, and a circuit breaker.

Classify failures honestly, because the retry tiers key on it:

- `TransientConnectorException` — timeout, 5xx, 429, dropped connection.
  Retried in process. Where your system says so, name a `429`
  `RateLimitedException` (a subclass, retried the same way) and a `401`
  `CredentialRefusedException` (not transient). Both say the request was **not
  taken**, and on a comment write that is the difference between a comment
  simply written on a later tick and a `COMMENT_UNCONFIRMED` for an operator: an
  unnamed throttle counts as sent (CMT-9).
- `ConnectorException` — 400, 404, 422, revoked token. Not retried; it will
  fail identically next time, and retrying burns the rate budget.
- `ConcurrentModificationIncident` — a version conflict. Never retried.
- `CircuitOpenException` — the breaker refused the call. Transient, but
  deliberately *not* retried in process.

**The two retry tiers (D35), and why the split matters.** In-process retry
(Resilience4j, inside `ExternalApiGuard`) covers what resolves in seconds,
without giving the scheduled tick back. Everything longer belongs to
db-scheduler: the work is a durable row, so it survives a node dying or a
restart, which an in-process backoff timer cannot. This is also why an open
circuit is not waited out in process — a tick sleeping through the breaker's
open window would hold the flow's advisory lock (D34) doing nothing, blocking
every other node from that flow. It throws instead, and the next scheduled tick
tries again. Nothing extra needs building for the outer tier: registering a
`FlowJobHandler` with `FlowJobScheduler` is what provides it.

## Credentials: yours alone (D90, D91, N10)

The core does not receive, store, transport, or know how you obtain a
credential. There is no field, parameter, or method anywhere in the contract
that could carry one — enforced by
[`CoreCarriesNoCredentialsTest`](../core/src/test/java/org/tasksyncronizer/core/connector/CoreCarriesNoCredentialsTest.java),
so an obliging `withToken(...)` overload cannot be added without a test failing.

Acquire credentials in the connector process and hand them straight to your own
client. Any of these is acceptable — the choice belongs to the team deploying
the connector:

1. **Secret manager** — HashiCorp Vault is the *recommended*, not required,
   option (§8.1). It is not a platform dependency, and the core has no
   integration with it.
2. **Environment variable** — fine for a container platform that injects
   secrets as env vars.
3. **File with restricted permissions** — a mounted secret, readable only by
   the service user.

Never: hardcoded in source, in flow configuration JSON (F3), in a commit, or in
a log line. And never map a credential-bearing external field into a canonical
field (D91) — canonical values reach the snapshot, `discarded_value` and
`sync_incident`, all of which N8 exposes to operators as plain SQL with no
access control of its own. [`SecretFieldGuard`](../core/src/main/java/org/tasksyncronizer/core/connector/SecretFieldGuard.java)
catches the obvious cases by name; it reads names, never values, so it cannot
catch a token mapped into a field called `notes`. A clean result means "no
obvious mistake", not "no secrets".

## REST only (N2)

Reach the external product through its REST API. No JDBC connection into
someone else's database — it bypasses their permissions, validation and audit
trail, and couples this platform to a schema nobody promised to keep stable.
`./gradlew :connectors:<name>:check` fails a module that declares a database
driver or opens a JDBC URL.

## Before submitting

1. Extend [`ConnectorContractTestSuite`](../core/src/testFixtures/java/org/tasksyncronizer/core/connector/ConnectorContractTestSuite.java):
   ```groovy
   testImplementation testFixtures(project(':core'))
   ```
   You will implement two methods: `connectorUnderTest()`, which also resets
   whatever you record requests into, and `writeRequestsIssued()`, which reports
   them. Most of the suite's checks are about requests your connector issued,
   not about what it returned, so a connector that cannot report them cannot be
   checked for the D99 prohibition at all.
   It checks the contract's prohibitions — no full overwrite, no read before
   write when you claim partial-update support, no credential-shaped field in
   what you return, and a `checkAccess` that really reaches your system —
   against your implementation, over your real transport. The comment checks
   run for every connector (see *Comments* above). Declaring
   `supportsRevisions` adds the revision block (D83).
2. Add your own tests for the things the suite deliberately does not know
   about: your API's semantics, your pagination, your error mapping.
3. Register the connector in `app/` wiring and add the module to
   `settings.gradle`.
4. Update the architecture section of [AGENTS.md](../AGENTS.md).

[`connectors/sfera-tasks`](../connectors/sfera-tasks/) is the worked example —
a real module, wired into the deployed jar, passing the suite. Read its
[README](../connectors/sfera-tasks/README.md) alongside the code: it records why
its page cursor names a value — and carries the identities already handed out at
that value, because its API offers no tiebreak to compare against (D119) — what
sferaTasks does and does not offer, and how each of those was established
against a running instance rather than read off the published schema. Its
`src/test/resources/recorded/` is the pattern to copy for that last part.

[`RestStubConnector`](../core/src/test/java/org/tasksyncronizer/core/connector/RestStubConnector.java)
remains a smaller sketch of the same shape, inside `core`'s own tests.
