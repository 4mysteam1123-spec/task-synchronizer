# connectors/ms-tfs

Microsoft TFS **work items** as a flow side (D8) — Azure DevOps Server 2019 and
later, reached over the Work Item Tracking REST API.

It is the platform's second connector, and the first that is not the
organization's own system. Three properties of the contract had never been
exercised before it, and it exists to exercise them:

- **it is the first connector to be the *source* of an initial load.** The
  backfill reads `flow.externalSide()` and creates on `flow.ownSide()`, and the
  only connector that existed served the own system — the writing end. Nothing
  real had ever been read, paginated or resumed through the contract.
- **it is the first connector to declare `supportsRevisions(true)`.** The whole
  of D83–D89 — `listRevisions`, `getAtRevision`, `revision_replay_progress`, the
  resume pass — had only ever run against fixtures.
- **it is the first connector reaching its system through a ready-made client
  library** rather than hand-built HTTP calls.

---

## The client library

[`io.github.hkarthik7:azd`](https://github.com/hkarthik7/azure-devops-java-sdk)
**7.1.0** — MIT, Maven Central, compiled for Java 11. Pinned to the latest
version *published to Central*: the library's repository carries a higher tag
that Central does not, and building that from source would mean vendoring the
artifact.

It contributes no transitive dependency this repository did not already have
(Jackson, resolved up to the catalog's version), and it is a thin wrapper over
the same REST API a hand-written connector would call — so N2 ("external
products are reached over REST only") is satisfied by the letter as well as the
sense, and `checkNoExternalDatabaseDriver` proves the mechanical half of that.

### Why not the vendor's own Java SDK

Team Explorer Everywhere's `com.microsoft.tfs.*` is the obvious alternative and
was rejected, for five reasons rather than one:

1. it reaches work items through the **SOAP client object model**, which
   Microsoft has deprecated in favour of the very REST API `azd` wraps;
2. its redistributable jar contains **unrepackaged third-party classes in their
   original packages** — Jackson and Guava, far older than Spring Boot 3's — so
   putting it on the application classpath changes which `ObjectMapper`
   everything else gets;
3. it is distributed as a zip under Microsoft's own licence terms rather than
   from Maven Central under an OSI licence, and those terms restrict
   redistribution (N4);
4. it is no longer developed;
5. its work item model is **mutable, with accumulated edits and an explicit
   `save()`**, which contradicts the contract's requirement that a connector be
   safe for concurrent use.

The one thing it offers and `azd` does not is integrated Windows authentication
(NTLM/Kerberos). A deployment with no way to authenticate other than a domain
account is the single scenario in which this decision is reopened; with a
personal access token there is none.

### Where this module departs from the change's design

The design (D-T15) expected the library's **typed area builders** to be used
wherever the result does not reach the core, and expected the fixture to answer
one API-version negotiation. Measured against the library, this module uses
`azd`'s **generic `ClientRequest`** for every call instead, and the reason is the
compliance suite's own:

- a typed builder does not build its URL. It resolves the collection's resource
  areas (`OPTIONS /_apis/location`) and then the work item tracking area's
  **route templates** (`OPTIONS /_apis/wit`), and composes the path from what
  the server answered. Against a fixture, every path the suite observes would
  then be a function of a hand-written locations document rather than of this
  connector — and TFS-1.2 asks for the real bytes, "not the connector's account
  of its own intentions";
- both negotiations are cached **process-wide**, keyed by collection URL and
  token — state shared between calls, which D-T14 rules out;
- the typed builders target the current api-version and downgrade through that
  negotiation, whereas this module's declared range starts at Azure DevOps
  Server 2019. Pinning `api-version=5.0` per call is what makes "one read shape,
  no branching by server version" true rather than hoped for. Two resources are
  named exceptions, each pinned to a version of its own rather than negotiated:
  `connectionData` and the comment resource (see
  [Comments](#comments) — the second narrows the range for that capability).

The rule D-T15 actually states is kept strictly and more simply: **no library
type crosses this module's boundary.** Reads hand the core the raw JSON TFS
served.

---

## Credentials

Two environment variables, read in this module and nowhere else (N10, D90, D91):

| Variable | Meaning |
|---|---|
| `MS_TFS_COLLECTION_URL` | the whole URL up to and including the collection, e.g. `https://tfs.example.org/DefaultCollection` |
| `MS_TFS_PAT` | a personal access token, sent as an `Authorization` header and never in a path, a body, a log line or an exception |

A missing variable fails the connector **at construction**, naming the variable
and never its value. The core has nowhere to put a credential — a flow's side
declaration is closed to `connector` and `own` — so a token reaching this module
from anywhere else would mean the boundary had been crossed upstream.

**The library's transport settings are per process, not per client.** Proxy,
redirect policy, HTTP version and *connect* timeout live in one configuration
singleton, so a deployment serving two collections through two beans shares
them. There is no request timeout among them, which is why bounding a call's
duration belongs to `ExternalApiGuard` and to nothing else.

This module pins the HTTP version to **1.1**. Not a preference: the library
defaults to HTTP/2, and over cleartext that means an upgrade handshake the JDK
client cannot replay a *streaming* request body across — so an attachment
upload, the one request whose body is a stream because D16 forbids buffering it,
dies on a cancelled stream. Over TLS the same negotiation succeeds through ALPN,
which is exactly what makes it the kind of defect that passes every test and
then appears at one deployment behind a plain-HTTP gateway.

---

## The scope a flow must declare

This connector **requires** a `scope` and has no lawful default: a TFS
collection spans every team project in the organization, so reading one whole is
never what a flow meant to ask for. The empty descriptor a side without a scope
produces is refused.

Nothing catches that when the flow's document is saved — a selection is opaque
to the core by construction (D98) — so the refusal is a runtime failure on every
`INITIAL_LOAD` tick until the document is fixed, and self-healing once it is.

```json
"scope": {
  "B": {
    "teamProject": "Contoso",
    "workItemTypes": ["Bug", "Task"],
    "areaPath": "Contoso\\Payments",
    "iterationPath": "Contoso\\2026\\Q3",
    "filter": "[System.State] <> 'Removed'"
  }
}
```

Only `teamProject` is required. A key this connector does not serve is
**rejected by name, never ignored** — an ignored key is a selection whose author
believes it is in force while the whole collection is read. The `filter` is a
filter and only a filter: a fragment naming `SELECT`, `FROM`, `ORDER`, `ASOF` or
`UNION`, or opening a comment, is refused, because the ordering is this
connector's guarantee to the core (D119) rather than something a flow may
weaken.

---

## What it does, in one paragraph each

**Reading.** A WIQL query returns **references only** — `{id, url}`, whatever
its `SELECT` names — ordered by `(System.ChangedDate, System.Id)`, and one page
of those ids is then hydrated by a batch read that brings the relations with it.
The cursor names a **value**, never an offset: a work item edited during a load
moves to the end of the ordering, everything after it shifts one position
forward, and an offset-paged next page would start one record too late — a skip
nothing afterwards can detect. Where the collection accepts the exact keyset
predicate that is one request and no discarding; where it refuses it, or where
it evaluates change times at coarser precision than the cursor records, the
connector falls back to an **inclusive** bound plus a client-side discard. Both
forms have the one property D119 asks for: a work item is never skipped, and may
be returned twice (harmless under D4).

**Access check.** One `GET /_apis/connectionData` under the working credentials
(TFS-22): what the collection says about itself and about the caller it
authenticated. Nothing else would do — a work item can be deleted, and its team
project can be deleted with it (TFS-21), so an absence would read as an absence
of access; and anything keyed by a selection is out of reach, since the method
is given none. Classified exactly as every other request is (TFS-15), which
matters most here: TFS answers an unauthenticated request under whatever status
it likes, `404` included, and a check that read one of those as success would
not merely miss a refusal — it would confirm access that does not exist.

**The collection's field catalogue is not read at all.** `discoverSchema` left
the contract (CONN-3, removed), and with it this module's two catalogue reads —
`/_apis/wit/fields` and `/_apis/wit/workitemrelationtypes` — and the writability
flag it reported. What that flag bought was a save-time refusal of a mapping
that writes to a field TFS computes, or to `AttachedFile`/`Hyperlink`; that
mapping is now accepted at save time and refused by TFS on every cycle. It is
recorded as a debt in AGENTS.md, discharged if and when schema discovery
returns.

**Writing.** One `application/json-patch+json` document per patch, addressed by
the **native name the change carried** — which the flow's configuration declared
and which nothing compared with the collection beforehand. This module holds no
table of canonical-to-reference names and remembers none: in TFS one canonical
concept routinely lives in different fields on different work item types, so
"the reference name of this canonical field" is not a fact that stays true
between two records (MAP-19, CONN-10.4). Where a change lands is decided by its
`kind`, never by parsing the name and never by reading the schema in the write
path. A patch whose every operation is already true of the work item — the one
way that happens is a removal of a relation that is no longer there — sends
nothing at all, because TFS refuses an empty document and a retry whose
postcondition already holds would then fail for good (D4).

**Creation** takes the work item type and the team project from the draft's own
resolved values, under TFS's names for them (`System.WorkItemType`,
`System.TeamProject`), and addresses both in the **path** rather than emitting
them as field operations — TFS computes them from the URL and refuses a write to
either. `EntityDraft.type()` is the flow's opaque label for a selection and is
never substituted; a draft resolving neither raises, naming the field, because a
default would file every synchronized record under one value, succeed, and leave
no error anywhere. A `kind: link` or `kind: attachmentRef` value in the draft is
**left out** of the creation, decided by kind rather than assumed absent: the
core creates without links and a later phase attaches them (D29, D31), and TFS
has no `/fields/<link type>` for one to be laid out under — a single such
operation is refused, and the refusal takes the whole creation with it.

**Deletion** moves the work item to the recycle bin, quietly when it is already
gone (D4) — and **only** "no such work item" is swallowed, since a blanket catch
would report a deletion that never happened and the next reconciliation would
read that as a deletion on the other side.

**Revisions**, oldest first, each carrying its own `System.ChangedBy` and
`System.ChangedDate` as ordinary native fields for the flow to map. `getAtRevision`
returns the **full state as it stood**, never a diff and never a substitute.
History longer than one page is read whole: an enumeration stopping at the first
page looks to the core like a complete history and loses its tail in silence.

**Attachments**, both methods of the D8 surface — download and upload
(`CONN-24`) — because TFS serves them. Download is addressed by the attachment's
GUID alone. In TFS an attachment **is a relation** (`AttachedFile`) rather than a
sub-resource of its own, which is why upload is two steps: the bytes go to the
collection's attachment store, and the reference is added to the work item as a
relation. Listing and removal left the surface; the references arrive through
the mapping (`LINK-27`) under the native key **`AttachedFile`** — relations are
folded one key per relation type, exactly as a `kind: link` field's
`System.LinkTypes.Related` is, and the payload carries no `relations` key for a
mapping to address — and whoever brings removal back should know it removes a
relation — the API offers no "delete this entity's attachment" operation to look
for — and that its recorded responses are still in this module.

---

## Limitations, accepted rather than engineered around

Each of these is something a reader will take for a defect if they do not find
it written down.

**Writes carry no version precondition, so a concurrent edit is overwritten.**
The API offers the primitive — a `test` against `/rev` — and there is nothing to
fill it with: `EntityPatch` carries no version, and obtaining one means the read
that `supportsPartialUpdate: true` forbids. An edit made in TFS by a third party
between two sync cycles is therefore overwritten **on the fields the patch
names**, and `ConcurrentModificationIncident` is never raised by this connector.
The window is narrower than a read-modify-write's — the server applies the
document atomically and leaves fields outside it alone, so a value is lost
rather than the whole unmapped record — but it is not zero.

This caveat is **written by hand and has to be**: `ConnectorLimitations.describe()`
derives its text from `hasUnguardedWriteRaceWindow()`, which is true only for
read-modify-write with no concurrency primitive. "Partial update without a
version precondition" is a shape it cannot express, so the derived description
for this connector is empty. That is an obligation on `connector-contract`, not
something this module works around by misdeclaring its capabilities.

**Removing a link reads first, which contradicts what partial update promises.**
The API removes a relation by its **position**, not by its target, so the
position has to come from somewhere. This covers both shapes a removal arrives
in: a `removed` entry of a `cardinality: many` link change, and a
`cardinality: one` link field **cleared** — a JSON null is a cleared field, and
a cleared relation field is the relations of that type going away, not a
relation added to a target called `"null"`. The removal is therefore a *pair* of
operations — a `test` on `/relations/{index}/url` carrying the target being
removed, then the `remove` — and the `test` does double duty: it makes the
removal safe against the index shifting between the read and the write (the
server refuses the whole document), and it puts the removed target's URL in the
request body, which is what D117 asks of a partial-update connector.

The current relations are read **once per `update` call**, only when that patch
carries a link removal or a cleared link field, and never cached beyond the call:
a removal at a stale position drops the wrong link. A field patch, and a link
being added, still read nothing. The discrepancy is the second obligation on
`connector-contract` — either D117 gains a third form ("positional removal,
derived from a read") or the promise's wording gains a caveat. This module does
not override the check or bend its declaration to fit.

**Hyperlinks are not written.** A `Hyperlink` relation's target is a URL rather
than a work item, so it is not a link in D121's sense: it cannot be resolved
through `entity_pair`, it does not arrive as an `added`/`removed` pair, and it
has no position to be removed by. Discovery reports it — and `AttachedFile` —
as **read-only**, so a flow declaring a write to either is refused when its
document is saved, naming the type, rather than failing on every cycle.

**A deletion made in TFS cannot be detected by polling.** A work item moved to
the recycle bin stops appearing in query results rather than appearing with a
deletion flag, so `listChanged` never reports one and the only signal on the
ordinary read path is a later `get` answering empty. Reconciling through the
recycle bin is `deletions`' work, not this connector's.

**A blocked revision replay is expected behaviour, not a connector bug.** TFS
work item types commonly forbid a direct state transition, so replaying a
revision from the middle of a history can be refused. That is what D111 and D114
describe: the replay stops with a partly migrated entity, the progress it made
is kept, and the failure is reported rather than retried past. Until
`operator-console` lands, "reported" means a log line — so it will be the first
incident anyone sees from this connector, and it should not be debugged as a
defect here.

---

## Comments

This connector carries comments (`comment-transfer`, CMT-6). What follows was
read against the measured collection on 2026-09-16 and is recorded in
[`src/testFixtures/resources/recorded/comments/`](src/testFixtures/resources/recorded/README.md).

What the connector does with it:

| method | how |
| --- | --- |
| `capabilities().commentTextFormat()` | `HTML` — and the dangerous half is the write: unescaped text loses everything from its first `<` (measured), which is why escaping is the core's translation and not optional |
| `commentPresence` | `System.CommentCount` off the payload, no call: `0` is `NONE`, anything else `PRESENT`, and a payload without the field `UNKNOWN`. The field arrives in the `workitemsbatch` read the poll tick makes anyway. **Not measured**: whether a work item with no comments serves the field as `0` or omits it — the recording's item has nine. Either way nothing is lost, because an absent field costs a look rather than a silence |
| `listComments` | `GET {collection}/{project}/_apis/wit/workItems/{id}/comments?api-version=6.0-preview.3&order=asc`, walking `continuationToken` to the end |
| `addComment` | `POST` of `{"text": …}` to the same resource, through `ExternalApiGuard.callOnce` — one request only, because a retry after a lost answer is a second comment (CMT-9). What `callOnce` cannot switch off is `azd`'s own retry on a `429`/`503` carrying `Retry-After`, which is a refusal made *before* anything was written |

**Two prices stated rather than hidden.** The resource wants the **team project
in its path**, and the D8 surface addresses a comment by the record's id alone —
so every `listComments` and `addComment` first reads the work item with
`fields=System.TeamProject`: one extra light request per pair-side look. And
the resource is pinned to **its own api-version** (`COMMENTS_API_VERSION`,
`6.0-preview.3`), not `MsTfsWire.API_VERSION`: the plain `5.0` is refused. That
narrows the declared range for this one capability, and by how much is **not
measured**: a collection whose ceiling does not admit `6.0-preview.3` refuses
every comment call and costs one `COMMENT_READ_REFUSED` per pair, but the only
installation measured has a ceiling of `6.0`. That a `5.0` ceiling (Azure DevOps
Server 2019 without update 1) serves no comment resource with an identifier at
all is inferred from the resource's versions below; whether a `5.1` ceiling
refuses `6.0-preview.3` was not checked. Nothing checks this at activation —
`checkAccess` answers for credentials, not for the composition of the API.

**A throttle that outlives `azd`'s own retries reaches the core as an ordinary
transient failure**, not as `RateLimitedException`. On a comment write that
counts as sent, so if TFS wrote nothing it costs a `COMMENT_UNCONFIRMED` rather
than a quiet retry on the next tick (CMT-9). Renaming it here would raise a
flow-level `RATE_LIMITED` for every job reading TFS, which a declared threshold
stops a flow on — a decision of its own, not this module's.

| fact | recording |
| --- | --- |
| comments are **not** in a work item's fields or relations; `System.CommentCount` is, and so is `System.History` holding the newest comment's text | `comments/work-item.json` |
| **a comment is a revision**: `System.CommentCount`, `System.History`, `System.Rev` and `System.ChangedDate` move together in one update, so an added comment is always visible to polling | `comments/updates.json` |
| the resource is `{collection}/{project}/_apis/wit/workItems/{id}/comments`; **the team project is required** — the same path without it is `404 Page not found.` | `comments/list-without-project-404.txt` |
| it exists **only as a preview**: `api-version=5.0` is refused with `400` ("under preview"), so this resource cannot share `MsTfsWire.API_VERSION` | `comments/list-api-version-5.0-400.json` |
| `6.0-preview.3` (and `5.1-preview.3`) answer an element `{workItemId, id, version, text, createdBy, createdDate, modifiedBy, modifiedDate, url}` — a stable integer `id`, HTML `text`, `createdBy` an identity object whose `displayName`/`uniqueName` are the author | `comments/list-6.0-preview.3.json` |
| **newest first by default**; `order=asc` reverses it | `comments/list-order-asc.json` |
| paged by `$top` and a `continuationToken`, which is the next element's `createdDate`; the last page carries none | `comments/list-page-1.json`, `comments/list-page-2.json` |
| `5.0-preview.1`/`.2` is a **different, older resource**: elements addressed by `revision`, with `revisedBy`/`revisedDate` and no comment id — unusable as an identity | `comments/list-revision-based-5.0-preview.2.json` |

Writes, recorded on the same item with its owner's consent (`--comment-writes`,
`comments/write/`):

| fact | recording |
| --- | --- |
| add is `POST …/comments?api-version=6.0-preview.3` with `{"text":…}`, answering the new element; revision, `System.CommentCount` and `System.ChangedDate` move | `add-200.json`, `item-before.json` → `item-after-add.json` |
| **the same text twice is two comments** — no identity by content | `add-same-text-again-200.json` |
| **`text` is read as HTML**: `line1\nline2 a<b & c` is stored as `line1\nline2 a` — everything from an unescaped `<` on is gone, silently, with `200` | `add-plain-text-read-as-html-200.json` |
| `createdBy` and `createdDate` in a request are ignored: the caller and now | `add-author-and-date-ignored-200.json` |
| edit is `PATCH …/comments/{id}` → `version: 2`; revision and `ChangedDate` move, the count does not | `edit-200.json`, `item-before-edit.json` → `item-after-edit.json` |
| **delete is `DELETE …/comments/{id}` → `204`, and it is visible**: revision and `ChangedDate` move and `System.CommentCount` goes **down** — unlike sferaTasks, where a deleted comment moves nothing | `delete-204.json`, `item-after-delete.json` |
| a deleted comment disappears from the listing and stays under `includeDeleted=true` with `isDeleted: true` | `list-include-deleted.json` |
| the revision-addressed `5.0-preview.2` resource takes no writes (`405`) | `add-revision-based-405.json` |

So a count that stayed the same between two reads does **not** mean nothing
was added: one comment added and another deleted leave it where it was.

The ceiling of this installation is `6.0`, so `6.0-preview.3` is the version to
pin; `azd`'s typed comments client is bound to `7.2-preview.4` and cannot be
used as is. Probed and not recorded: `$expand=renderedText` returned no
`renderedText` on this version.

## What is observed and what is transcribed

**The live run has happened.** On 2026-08-28 this connector was run against a
real Azure DevOps Server collection (`onPremises`, four team projects, 1701 work
items), and the responses are recorded in this module under
[`src/testFixtures/resources/recorded/`](src/testFixtures/resources/recorded/)
with a manifest and the script that re-takes them. The fixtures are built from
them (TFS-19).

"Observed" here means **"the server answered this, up to a named replacement"**
and not "byte for byte": the collection carries real people, so identities,
logon names and SIDs are replaced by values of the same shape. What is replaced
and what is not is stated in [the set's own README](src/testFixtures/resources/recorded/README.md).

### The split, part by part

| Part of the wire shape | Column | What it rests on |
| --- | --- | --- |
| Response envelope `{id, rev, fields, relations}` | **observed** | `recorded/entity/work-item-expand-relations.json` |
| WIQL returns references only; `$top`; `timePrecision` | **observed** | `recorded/listing/wiql-*.json` |
| The request path does **not** narrow a WIQL query — the predicate does | **observed** | `recorded/listing/batch-team-projects-*.json` |
| Batch read: `$expand=relations`, `errorPolicy: omit`, at `api-version=5.0` | **observed** | `recorded/entity/batch-expand-relations.json` |
| Relation target URL carries a **project GUID segment** | **observed** | `recorded/entity/work-item-expand-relations.json` |
| Revision history: ascending, full states, own change time; absent revision is a `404` | **observed** | `recorded/history/*.json` |
| Error body: JSON with `typeKey` and a human-readable `message` | **observed** | every `recorded/errors/*.json` |
| Two different `404`s — no such work item vs no such project | **observed** | `recorded/errors/work-item-not-found-404.json`, `recorded/errors/project-not-found-404.json` |
| The refusal to an unauthenticated request, in both its bodies | **observed** | `recorded/errors/unauthenticated-401*.{json,html}` — taken from `/_apis/wit/fields`, the endpoint schema discovery used, and reused for `checkAccess` (below) |
| A rejected credential of the right shape answers **empty** | **observed** | `recorded/errors/rejected-credential-401.json` (0 bytes), from the same endpoint |
| `api-version` ceiling, and the refusal above it | **observed** | `recorded/errors/api-version-above-ceiling-400.json` |
| Authentication scheme (see below) | **observed** | the live run; not a recorded artifact |
| The `connectionData` response `checkAccess` asks for, and **the envelope it answers with** | **observed** | a live `MsTfsLiveTest.checksAccessAgainstTheRealCollection` run (2026-09-03, an onPremises collection): `authenticatedUser.id` and `instanceId` are present as expected |
| **The api-version `connectionData` is asked under** | **observed — and the transcribed assumption was wrong** | the same run: the collection refuses the module's pinned `5.0` outright (`VssInvalidPreviewVersionException`), and requires `5.0-preview`. `MsTfsWire.connectionDataUrl()` now asks for it under `5.0-preview` specifically — one of two exceptions to the plain pinned version, the other being the comment resource at its own `6.0-preview.3` (see [Comments](#comments)) — while every other request still pins `5.0` exactly (D-T2; see "What is still unproven" below) |
| **The refusal to an unauthenticated request to `connectionData`** | **transcribed** | still taken from the field catalogue (`/_apis/wit/fields`), not from `connectionData` itself — the live run above only exercised the accepted-credential path. `record.sh` takes it from `/_apis/connectionData` and has not been re-run against a live collection to capture it there |
| **The whole work item write path** — create, update, delete, JSON Patch, positional link removal | **transcribed** | the REST API documentation; proved on the bytes this connector sends |
| The comment resource, read: path with the team project, `6.0-preview.3`, element shape, `order=asc`, paging by `continuationToken`, the refusals of `5.0` and of a path without a project | **observed** | `recorded/comments/*` (2026-09-16, read only) — see [Comments](#comments) |
| **The comment resource, written** — add, edit, delete, and what each does to the item's revision, `System.CommentCount` and `System.ChangedDate` | **observed** | `recorded/comments/write/*`, on one item its owner gave for the probe. A different resource, version and body from a work item write, so it proves nothing about the row above |
| **Which refusals of a creation mean "TFS did not take it"** (TFS-24) | **transcribed** | the REST API documentation: `RuleValidationException` / `TF401320` for a required field left empty, and the `…Validation…` / `…Invalid…` family for a value it will not take. `MsTfsFailures.isCreationRefusal` reads the error type TFS named and never a failure without one, since that may have come after the work item was written. Recording a real refusal is owed — it needs a creation sent to a collection on purpose |
| Attachment upload and download | **transcribed** | same |
| Whether `$expand=relations` on a *revision* returns the relations as they stood then | **transcribed** | the fixture serves the current set and says so |
| Behaviour of Azure DevOps Server versions other than the one measured | **transcribed** | the declared range is 2019+; one 2020 installation was measured |

**The work item write path is in the second column on purpose, and it stays
there.** `MsTfsLiveTest` only reads: creating and updating work items in somebody
else's collection leaves them there. So a green live run is *not* evidence that
writing works — it is evidence that the shapes this connector reads are the
shapes a real collection serves (TFS-17.3). The comment write is the one named
exception, and it rests on the recordings rather than on the live test: they
were taken on one item its owner gave for the probe.

### Authentication, as measured

The collection offers `Bearer`, `Basic` and `NTLM`. A personal access token
passes **only** through `Basic` with an **empty user name**; `Bearer` does not
take one, and `NTLM` is beyond both the client library and the JDK client under
it. The single scheme that works is the single scheme the library implements —
a coincidence worth writing down, because it could easily stop being true.

### What the live run changed

It confirmed the load-bearing assumptions and found seven places where the
transcribed shape was wrong. Six are recorded above; the seventh was a defect:

- **`TF400813` is not an absence.** It is what the server answers a request it
  read as *unauthenticated*, and it was among this connector's "no such work
  item" markers. Behind such a refusal `get` returned empty, `getAtRevision`
  returned empty, and `delete` **finished quietly** — reporting a deletion of a
  record still sitting in the collection, which this platform carries to the
  other side of the flow. No exception, no retry spent, nothing in any report.
- **The path in is narrower than it looks, and the tests stand on it.** On a
  `401` the client library builds its own exception and discards the server's
  body, so the code inside never reaches classification at all. It reaches it
  under any *other* error status — which is what a gateway or SSO proxy in front
  of TFS answers, and `404` is the exact collision: the status that means "no
  such work item" carrying a body that means "you are not signed in". The
  regression tests use `404` for that reason; on `401` they would have passed
  before the fix too.
- **One response carries a byte-order mark.** The collection's JSON refusal to
  an anonymous request — and no other response it serves — begins with U+FEFF,
  and the library's parser stops there. Recorded because it explains why the
  code inside that particular body never reaches classification.

### Redirects, as measured

The client follows redirects, and the credential's fate was measured rather than
assumed (D-T24): `Authorization` **does not survive** a redirect to another
origin and **does survive** one within the same. No redirect policy is pinned as
a result — losing the header is the safe direction and is the JDK's default
rather than a choice this module made, while refusing redirects outright would
break a collection that legitimately redirects within itself. The only
consequence is a request arriving unauthenticated, which is the case the
classification above now handles. Both halves are pinned by tests, so a client
that started forwarding credentials across origins would be a red build.

### Re-running it

```sh
MS_TFS_COLLECTION_URL=https://tfs.example.org/DefaultCollection \
MS_TFS_PAT=… \
MS_TFS_LIVE_TEAM_PROJECT=Contoso \
MS_TFS_LIVE_OTHER_TEAM_PROJECT=Fabrikam \
MS_TFS_LIVE_ORPHANED_WORK_ITEM=1 \
  ./gradlew :connectors:ms-tfs:test -PliveTfs --tests '*MsTfsLiveTest*'
```

The last two are optional and skip their own scenario when unset — a clean
collection has no work item whose team project was deleted, and that scenario
cannot be manufactured. **Read the test report rather than the build output**:
a run in which every scenario was skipped also says `BUILD SUCCESSFUL`.

To re-record the responses, see
[`recorded/README.md`](src/testFixtures/resources/recorded/README.md).

### What is still unproven

- **The work item write path**, for the reason above. The comment write is
  observed (see [Comments](#comments)).
- **What a refused creation looks like on the wire** (TFS-24). The core now
  *acts* on the answer: a creation named refused puts its pair in `ERROR` and
  is issued again on an operator's decision (IL-21), so a `400` that TFS
  answered while writing the work item after all would become a duplicate.
  That is possible only for a server breaking what `400` means, but it is the
  one classification in this module whose mistake costs a record rather than a
  retry — which is why it is listed here and not just in the table above.
  Refusals **before** the wire (no type, no project, nothing to send) do not
  depend on TFS at all and are proved without a server.
- **`checkAccess`'s refusal shape.** `/_apis/connectionData`'s success envelope
  and its required api-version are now settled (above, 2026-09-03) — but the
  refusal it gives an *unauthenticated* request is still transcribed: the three
  recorded `401` bodies are taken from the field catalogue, on the reasonable
  but unmeasured expectation that TFS's refusal does not depend on which
  endpoint it was aimed at. `record.sh` takes it from `/_apis/connectionData`
  directly; a re-run against a live collection settles this the same way the
  api-version was settled.

  **The api-version, resolved.** `MsTfsWire.url` used to pin one version
  (`5.0`) for every request without exception, `connectionData` included, on
  the REST reference's word that the route was documented under a released
  version. A live run found that false for at least one installation: the
  collection answers `connectionData?api-version=5.0` with `400
  VssInvalidPreviewVersionException` and requires `5.0-preview`. Left
  unfixed this was exactly the failure mode this section used to warn
  about — a `400` the classifier calls non-transient, `FlowActivation`
  returning `SystemUnavailable`, and **no TFS flow ever activating** — and
  the stub never would have caught it, since it strips the query string and
  so agrees with any version at all. `MsTfsWire.connectionDataUrl()` now
  requests this one endpoint under `5.0-preview` specifically; every other
  call except the comment resource, pinned to its own `6.0-preview.3`, still
  pins `5.0` exactly, so both stay named exceptions rather than becoming
  per-call version branching (D-T2). **Unconfirmed:** whether this is
  true of every installation in the declared range, or a property of the one
  measured (see below).

  **The envelope, confirmed.** `checkAccess` reads `authenticatedUser.id` and
  refuses an absent or anonymous one, which is what makes it a check of access
  rather than of reachability (CONN-22). The live run confirmed the field is
  present and populated on an accepted credential; the anonymous/absent case
  (a stripped `Authorization` header, or an unset credential) remains
  transcribed, since producing it against a real collection means sending an
  unauthenticated request on purpose.
- **Every version other than the one measured.** The observation is one
  installation of Azure DevOps Server 2020. The declared range — 2019 and later
  — is not narrowed by it and not confirmed by it either; it stays a declaration
  propped up by the pinned `api-version`. A collection whose ceiling is below
  `5.0` would fail every call, and nothing here has met one. The comment
  resource narrows the range further for that one capability, by an amount
  nobody has measured: a ceiling that does not admit `6.0-preview.3` refuses
  every comment call, and whether that is only `5.0` or `5.1` as well was not
  checked (see [Comments](#comments)).
- **Values.** No requirement rests on a state's spelling, a work item type's
  name or the shape of a login string, and the recorded payloads are stored as
  illustrations of shape (D-T16). This collection's process template is
  temporary; a test pinned to today's values would report a data change as a
  broken connector.
