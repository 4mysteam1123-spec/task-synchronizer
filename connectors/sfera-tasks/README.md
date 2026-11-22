# connectors/sfera-tasks

sferaTasks — the organization's own task system — as a flow side, implementing
the core connector contract (D8). See
[docs/connector-authoring.md](../../docs/connector-authoring.md) for what a
connector is and is not allowed to do; this file covers what is specific to
sferaTasks.

A flow declares it by name:

```json
"sides": {"A": {"connector": "sferaTasks", "own": true}, "B": {"connector": "..."}}
```

The declaration carries the name and nothing else. Credentials never travel
through flow configuration or through the core (N10, D90, D91).

## Configuration

Two environment variables, read by the connector module at construction. A
missing one fails immediately, naming the variable, rather than failing every
batch of every flow tick after tick:

| Variable | Meaning |
| --- | --- |
| `SFERA_TASKS_BASE_URL` | REST root, e.g. `https://sfera.example.org` |
| `SFERA_TASKS_TOKEN` | bearer token, sent as `Authorization: Bearer …` |

Supply them however the deployment supplies secrets — a secret manager, an
injected container variable, or a mounted file read into the environment. Never
in code, in a commit, in flow configuration, or in a log line.

## What this connector declares, and why

Every declaration below was established against a **running instance**, not read
off the published schema — and six of them came out the opposite of what the
schema implied. The responses behind each are in
[`src/test/resources/recorded/`](src/test/resources/recorded/README.md), with the
request, status and capture date of each.

- **Deletion is served** (`supportsDeletion: true`) — but it **cannot be
  detected**. See [Deletion](#deletion-two-steps-one-direction) below.
- **No id-cursor ordering guarantee** (`supportsIdCursorPagination: false`).
  sferaTasks offers no tiebreak that can be requested at all: a second sort key
  is silently ignored, `number` refuses ordering comparisons (`400 Unsupported
  condition 'GREATER'`), and an `id` filter is accepted, answers `200` and
  **matches nothing**. See [Reading](#reading-keyset-paging-with-a-seen-set).
- **No revision replay** (`supportsRevisions: false`) — and *not* because the
  system keeps no history. It does, and lists it correctly. What it cannot do is
  return a past state: `GET /api/v1/entities/{n}/history-versions/{v}` answers
  with the entity's **current** state for any version asked for, verified
  byte-for-byte on three entities (`recorded/history/PPTS-1-version-1.json` is
  identical to `recorded/entity/PPTS-1.json`). A replay built on it would fetch
  the same state once per revision, compute empty patches between them, and
  report a completed migration having moved nothing — a failure that reports
  success, which is worse than a method that throws. So the contract's two
  conditional methods keep their throwing defaults (D83, D84), and a later
  change that wants revision replay against sferaTasks needs the **upstream
  endpoint fixed first**.
Attachments used to be listed here as a third declared absence. **They are
not one**, and how the claim arose matters more than the claim — see the
section below.

`ConnectorLimitations.describe(...)` derives the platform-facing limitation text
from the declaration, so it cannot go stale.

## Attachments: the channel that was here all along

This module said, from 2026-08-26 to 2026-09-15, that «there is no upload,
download, list or delete endpoint in the published API — only
`GET /api/v1/attachments/{objectType}/file-max-count`», and raised from all four
attachment methods on that basis. **The claim was wrong**, and the way it arose
is the part worth keeping: the operations are in the *same* published document,
under the tag `attachments-controller` (lower case), while the tag `Attachments`
really does hold `file-max-count` and nothing else. A search that found the
second concluded there was no channel. Both instances answer `version: 0.1.0`,
so this was never a difference between deployments — and the `openapi/` fragment
recorded in this module could not have caught it either, being trimmed to the
eight operations the connector uses.

The mechanism is two steps, structurally what `ms-tfs` does:

| operation | how |
| --- | --- |
| download (contract) | `GET /api/v1/attachments/{storageId}` — the `storageId` alone addresses it; no entity is needed |
| upload (contract) | `POST /api/v1/attachments/upload` (multipart) → `{name, fileType, size, storageId}`, then `GET /api/v1/entities/{n}` and `PATCH /api/v1/entities/{n}` with `{"attachments":[…the set the entity holds…, {name, fileType, size, storageId}]}` |
| references (not the contract) | the entity's own `attachments` field, which arrives in an ordinary read; an element carries `id`, `name`, `fileType`, `size`, `storageId`, `createDate` and a `createdBy` **object** |
| detach (not the contract) | `DELETE /api/v1/entities/{n}/attributes/attachments/{id}` — by the **integer attachment id**, not by `storageId` |

Four measured properties, none of which follows from the shape of the API:

1. **A fresh random `storageId` per upload.** The same bytes uploaded three
   times gave three identifiers. Deduplication by external id is impossible in
   principle here, which is exactly what D17 rests on.
2. **The metadata `size` is in kilobytes**, and reads `0` for a 25-byte file.
   `AttachmentRef.sizeBytes` is therefore `-1` (CONN-24.2) — a converted number
   would be a measurement the system never made. The real length arrives as
   `Content-Length`, and only together with the body: there is no request that
   answers "how big is this".
3. **An attach is not reliably appended, and it needs the upload's metadata.**
   This is where the account of 2026-09-15 was wrong twice, and the recordings
   of 2026-09-16 are what corrected it. A patch naming a `storageId` alone is
   refused with `400` — `name` and `size` are `NOT NULL` in the instance's own
   table. And the list a patch carries is appended only onto an entity holding
   exactly one attachment: onto one holding two, a single element **replaces
   them**, and an empty list clears the collection. The full set — what the
   entity holds plus the new element — is the one form recorded to leave
   exactly what was sent, so that is what the connector sends, read from the
   entity straight after the upload. Repeating an element adds no second row.
4. **Attaching moves `updateDate`; detaching does not** (checked twice, seconds
   apart, and recorded: `host-with-attachments.json` against
   `host-after-detach.json`). A removal made through the attach patch — a set
   sent without an element — does move it. So an attachment added to an entity is visible to polling and one
   removed from it is not visible at all — which is why the platform carries
   attachments as a collection nothing is taken out of (`LINK-19`), and says so
   rather than leaving it to be discovered.

And one more, which the connector must **not** work around: a `storageId` this
instance does not hold is accepted by the attach with `200`, and the `404`
arrives only on the download. Checking existence before attaching would be a
second round trip per upload against a case the connector's own order cannot
produce; a dangling reference somebody else created is found by the transfer and
raised as an incident (`LINK-30.2`).

**What cannot be undone: an uploaded blob cannot be deleted.** There is no
endpoint for it — the detach removes the *attachment*, not the bytes — so an
upload interrupted after the blob was stored and before it was attached leaks
those bytes permanently. The platform can do nothing about this and does not
pretend otherwise.

### Two contract methods, not four

`listAttachments` and `deleteAttachment` left the D8 surface (`CONN-24`), so
this connector does not implement them. Listing left because the core gets the
same answer from the entity's own `attachments` field through the flow's mapping
(`LINK-27`) — a method whose answer the caller already has is a second way to
ask the same question — and removal left because nothing calls it and nothing
will while `LINK-19` stands. The detach endpoint is documented above so that
whoever brings the method back does not have to measure it again.

### What is recorded, and what is not

The attachment operations are recorded in
[`src/test/resources/recorded/attachments/`](src/test/resources/recorded/README.md)
(2026-09-16, `record.sh --attachments-only`): the upload twice over the same
bytes, the refused `storageId`-only attach, the add onto one, the replacement of
two, the full set, the unknown `storageId` on both the attach and the download,
the detach the platform does not use, and the empty list. `SferaTasksStub`
models those recordings, and `SferaTasksFixtureFidelityTest` replays the attach
sequence against it.

### The window the attach cannot close

Sending the full set makes the attach a **read-modify-write**. An attachment
someone adds to the entity between the connector's read and its patch is
**detached** by that patch — its bytes stay in the store, the entity no longer
names it, and nothing reports it. sferaTasks offers no precondition to guard the
write with, so the window cannot be closed from this side; it is kept as short
as the API allows by reading *after* the upload, which makes it two requests
long rather than an upload long. The alternative — sending the new element
alone — is not narrower but worse: it detaches every other attachment of any
entity that already holds two, every time.

## Comments

The archived design of `sfera-tasks-real-api` (D-SF8) says there is «no comment
endpoint». **That is as wrong as its attachment half was**: the published
document has no operation *named* for comments, but the generic attribute
operations `…/attributes/{attribute}` and `…/attributes/{attribute}/{identifier}`
serve `comments` in full. This connector carries them (`comment-transfer`,
CMT-6); what follows was measured on 2026-09-16 and is recorded in
[`src/test/resources/recorded/comments/`](src/test/resources/recorded/README.md).

What the connector does with it:

| method | how |
| --- | --- |
| `capabilities().commentTextFormat()` | `PLAIN` — the API stores text verbatim and says nothing about its markup |
| `commentPresence` | off the payload, no call: `NONE`/`PRESENT` by the `comments` array a single `get` carries, and `UNKNOWN` for a record from the paged listing, which carries no `comments` key at all |
| `listComments` | `GET …/attributes/comments`; a `404` is `TargetMissingException` naming the **entity** — the path's last segment is the attribute, and a signal about a record called `comments` could be reconciled by nothing (CONN-23.5) — never an empty list |
| `addComment` | `PATCH` of the entity with **one** element `{"text": …}` — never the set, never an empty list, never `author` or `createDate`. The new comment is the element of the answer with the greatest `id` **carrying the text that was sent**; an answer carrying no such element is a refusal, never an invented comment, and the reservation settles it on the next tick. One request only: the write goes through `ExternalApiGuard.callOnce`, because a retry after a lost answer is a second comment (CMT-9). A `429` comes out as `RateLimitedException` and a `401` as `CredentialRefusedException`, as on every request here — and on this write both say the request was not taken, so the platform drops the reservation instead of checking it |

| operation | how |
| --- | --- |
| read | `GET /api/v1/entities/{n}/attributes/comments` → `{"comments":[…]}`; the single `GET /api/v1/entities/{n}` carries the same array |
| add | `PATCH /api/v1/entities/{n}` with `{"comments":[{"text":…}]}` → the entity, the new comment as the element with the greatest `id` |
| edit (not used) | `PATCH /api/v1/entities/{n}/attributes/comments/{id}` with `{"comments":[{"id":…,"text":…}]}`; a bare `{"text":…}` is refused with `400` |
| delete (not used) | `DELETE /api/v1/entities/{n}/attributes/comments/{id}` → `204` |

An element is `{id, text, createDate, author}`, `author` being a **login
string** (an attachment's `createdBy` is an object); `updateDate` and
`updatedBy` appear only once a comment has been edited.

What the recordings establish, none of which follows from the shape of the API:

1. **Adding is always appending** — onto an entity holding none, two or five
   (`add-onto-two-appends-200.json`), unlike `attachments`, where a single
   element onto two replaces them. An empty list clears nothing, and neither
   does the attribute-level `PATCH …/attributes/comments`, whose published
   description says it replaces the value: it appends.
2. **There is no identity by content.** The same text twice is two comments
   (`add-same-text-again-200.json`), and an element naming an existing `id`
   through the entity patch is a *new* comment, not an edit
   (`add-with-existing-id-creates-200.json`).
3. **`author` and `createDate` in a request are ignored**: the integration
   account and "now" are stamped instead (`add-author-and-date-ignored-200.json`).
4. **Adding and editing move the entity's `updateDate`; deleting does not**
   (`host-before.json` → `host-after-add.json`, `host-before-edit.json` →
   `host-after-edit.json`, and `host-after-delete.json` unchanged a second and
   more after the delete). So an added comment is always visible to polling,
   and a deleted one never is — the same asymmetry as attachments. An empty
   `comments` list also moves `updateDate`, so a connector never sends one.
5. **The ordinary listing carries no `comments` key at all**
   (`listing-projection-without-comments.json`), while it does carry
   `attachments`: comments cost a read per record.
6. **`text` is stored verbatim** — markup sent (`<b>`, `**`, `&amp;`) comes back
   byte for byte, and 70 000 characters were accepted. The API says nothing
   about how the web client renders it; that is not measured here.

**The cost that follows from declaring `PLAIN` and cannot be removed here.** If
the web client renders markdown or HTML, a comment written in sferaTasks with
`**bold**` arrives in TFS as the literal asterisks — the core translates only
between the two formats the contract knows, and a markdown format is a change
of its own that extends that closed set. Text arriving *from* TFS is plain text
by the time it is written here, which reads correctly whatever the client does.

## Selection: one `query` key, in sferaTasks' own language

A selection reaches a connector as a JSON **object** — the section schema allows
nothing else — so this connector reads its predicate from a named key:

```json
"scope": {"A": {"query": "type in (\"task\",\"defect\") and area = \"PPTS\""}}
```

- **`query`** is a `sfera-dsl` predicate. It composes with this connector's own
  state and watermark predicates through `and`, which the grammar does support.
- **An empty object means the whole side** and must be accepted: it is what a
  side declaring no selection is handed, and what every flow handed this
  connector before selections could be written. It adds no conjunct; the state
  and watermark predicates still apply.
- **Any other key is rejected by name**, never ignored. An ignored key is a
  selection whose author believes it is in force while the whole side is read.
- **A wrong field name inside `query` fails loudly**, on the first request:
  sferaTasks answers `400 Unsupported identifier 'garbageField'`. Nothing can
  check it when the document is saved — a selection is opaque to the core by
  construction (D98) — so the first `INITIAL_LOAD` tick is where a bad selection
  surfaces, and re-saving the document recovers the flow.

Editing a side's `query` restarts that side's backfill: `load_progress` records
which selection each cursor was paged under (V11). Pairs already created are
untouched.

## Deletion: two steps, one direction

`delete` walks the lifecycle sferaTasks requires — `PATCH {"state":"Archived"}`,
then `PATCH {"state":"Deleted"}`. A direct `Normal → Deleted` patch is refused
(`400 "cannot be deleted unless it is archived"`), and the *order* had to be
established against the running system: a list of permitted values says nothing
about the transitions permitted between them.

**Idempotence (D4) comes from the order of the steps, not from reading the
refusals.** Both steps refuse a repeat, and differently — archiving something
already archived answers `400`, deleting something already deleted answers
`404`. So a `404` on either step ends the deletion successfully and skips the
rest, while a `400` on the archive step is an uncertainty the *next* step
resolves: the delete is attempted anyway, its success means the entity was
already archived, and its failure means the transition really is not permitted
— which fails, naming both refusals. Matching on the refusal *text* would
separate the two cases as well, and is exactly what must not be done: those are
another system's strings, changing with its version and locale, while their
status codes are identical.

This is what makes an **interrupted deletion recoverable**: a crash between the
steps leaves the entity archived — alive and visible to listings — and a retried
`delete` carries it the rest of the way.

**A deletion can be performed and not detected.** A deleted entity is absent
from `get` (`404`) *and* from every listing, including one naming `Deleted`
explicitly. So `ExternalEntity.deleted` is never `true` here, and no capability
may assume that polling this connector reveals a deletion. Detecting one against
this system needs a reconciliation pass over `listIds`, which belongs to
`deletions` (D14) and is not built here.

**An archived entity is alive**, reported not-deleted, and its `state` is
available as an ordinary mapped field — to *read*, never to write into (see
"Fields a flow must not map"). Since an unfiltered listing omits
archived entities, every listing this connector issues names the states it wants
— `state in ("Normal","Archived","Draft")`. Without that, archiving silently
removes an entity from `listChanged`, which is indistinguishable from a deletion
and reported as neither.

## Checking access: one authenticated request

`checkAccess` (SFERA-19, CONN-22) issues one `GET /api/v1/users/current-user`
under the same bearer token this connector works with, and returns normally only
when sferaTasks answered and took it. That endpoint answers with the owner of
the very token sent, which is what makes it both always available and worthless
to a caller sferaTasks did not authenticate — a listing would depend on a
selection the method is not given, and a particular task can be deleted, so its
absence would read as an absence of access.

The refusal is classified exactly as every other request's is (SFERA-11):
transient for `429` and `5xx`, non-transient for everything else, so a rejected
token reaches flow activation as a refusal rather than being retried forever.
No message carries the token (D90, D91).

Flow activation is the only caller, once per side, before it writes anything.
Nothing polls it.

## The key it writes comes from the change

Every `CanonFieldChange` carries the native field the flow's configuration
declared for it (CONN-10.3). This connector writes under that name and derives
nothing: a flow mapping canonical `title` onto sferaTasks' `name` writes `name`.

**Nothing compares that name with sferaTasks first** — the platform reads no
field catalogue (D9 is withdrawn) — and nothing needs to: sferaTasks refuses a
write to a field it does not have, naming it (`400`, *"Пользовательское поле с
кодом '…' не привязано к сущности"*), and this connector passes that refusal on
rather than swallowing it (SFERA-7.4). That refusal is now how a typo in a
`nativeField` is found: on the first write that uses it, not when the document
was saved. It is not transient, so it repeats every cycle until the document is
corrected — a debt recorded against `operator-console` in AGENTS.md.

**A creation sferaTasks refuses is named as such** (SFERA-23, CONN-26): a
`400` on `POST /api/v1/entities` comes out as `CreateRefusedException`, because
after every recorded one of them — `recorded/write/create-without-area-400.json`,
`create-without-priority-400.json`, `create-without-type-400.json`,
`create-name-and-type-only-400.json`, `create-unknown-field-400.json` — no record
appeared, and only this connector saw that. The core then parks the pair in
`ERROR` and creates it again once the cause is fixed (IL-21), where an unnamed
refusal would have left it reserved for ever. The unknown-field case is a
creation refusal and not a field refusal, since sferaTasks names the field only
in its text. And a `2xx` that carries no `number` stays a plain refusal: the
record may well be there, so it must not be created a second time.

There is no canonical-to-native table here, and there is no reason to add one.
The identity shortcut this section used to describe — and the trap that came
with it, where a mapping of `title` onto `name` wrote a `title` key
successfully, left `name` untouched, and rewrote the same task on every cycle —
is gone with the addressing that produced it.

## Reading: keyset paging with a seen set

`listChanged` and `listIds` page by a cursor naming a **value** — the change time
it is anchored on — and never by sferaTasks' own `page` index. The reason is a
skipped record, which is the failure D119 exists to prevent (a duplicate is
harmless under D4; a skip is not): under a page-number cursor an entity updated
while the load runs moves to the end of an ascending `updateDate` ordering,
every entity after it shifts one position toward the front, and the next page
starts one record too late.

The query pushed down is

```
(<selection.query>) and state in ("Normal","Archived","Draft") and updateDate >= "<T>"
```

sorted by `updateDate,asc` and nothing else, always at `page=0`. The declared
selection is **parenthesized**, because `or` is a real `sfera-dsl` operator and
binds looser than `and`: written raw, a selection of `type = "task" or type =
"defect"` would emit a query meaning `task OR (defect AND state IN (…) AND
updateDate >= T)`, dropping the watermark bound for the whole `task` branch and
re-reading every task in the system on every poll. Grouping is evidenced rather
than assumed — `watermark/naive-keyset-or-branch-adds-nothing.json` issues a
parenthesized disjunction and is answered `200`.

Three observations shape the rest, and each of them reverses what the published
metadata implies:

- **There is no tiebreak, and none can be requested.** A second sort key is
  accepted and ignored (`sorting/updateDate-then-id-asc.json` matches
  `sorting/updateDate-asc-only.json` record for record); `number` refuses
  ordering comparisons; and `id` — for which `/api/v1/ql/metadata` publishes
  `> >= < <=` — is accepted, answers `200`, and **matches nothing** (`id >= 127`
  against ids `127`–`144` returns zero rows). A connector paginating on it would
  issue a syntactically correct predicate, get an empty page, and report the
  side exhausted after **zero** records. So nothing here filters or orders on
  `id`, and the cursor carries the set of identities already handed out at its
  anchor, discarding by **membership** rather than by comparison.
- **`updateDate` on the wire is truncated to the second.** The instance stores a
  fraction and serializes without it, so `updateDate = <a value this API served>`
  matches nothing at all, and `>` behaves like `>=`
  (`watermark/eq-tie-instant-finds-nothing.json`,
  `watermark/gt-tie-instant-is-not-strict.json`). Every equality branch of a
  classic keyset walk is therefore dead here — quietly, since the request is
  accepted and answers `200`. The anchor stays inclusive (`>=`), which is
  correct whether or not a stored value happens to carry a fraction.
- **Exhaustion needs two signals, not one.** The page envelope is
  `{content, number, size, totalElements, totalPages}` — there is **no `last`** —
  and an empty result omits `content` entirely. A page shorter than the size
  asked for is the obvious signal and it is *not sufficient on its own*: no
  recording ever asked the instance for more than `size=30`, while a deployment
  runs at `DEFAULT_PAGE_SIZE = 100`, so "sferaTasks serves as many as it is
  asked for" is an assumption. A deployment capping the parameter (a Spring
  `max-page-size` is one line of configuration) would answer every request
  short, and reading that as the end reports each side fully read after one
  capped page — the same silent one-page-and-stop the missing `last` flag
  caused. So a listing is exhausted only when the page is short **and**
  `totalElements` — sferaTasks' own count of what matches the query it just
  answered — is no larger than what came back. Where the two disagree the walk
  continues, which errs toward a duplicate rather than a lost record. Neither
  `totalPages` nor the envelope's `size` is navigated by: `totalPages` is
  recomputed per request and answers `1` past the end, and `size` means
  different things on different endpoints — the entity listing echoes the size
  asked for, while the two field catalogues, back when this connector read them,
  disagreed with each other about it.

### A change-time group is read whole, never paged through

`page` is always `0`, and that is load-bearing rather than incidental. An offset
addresses a *stable* order, and no order inside one change time can be requested
here — so a group straddling a page boundary can come back differently between
the two requests that read those pages, and a record present in neither slice is
lost silently, locked out for good once the anchor moves past its second. The
side is then reported exhausted. The fixture models exactly that
(`SferaTasksStub.rotateTiesEachListing`), and the loss depends on how the
group's width, the page size and the reordering line up: four records at two per
page survive an offset walk, six at three per page do not, which is why the
tests cover eight shapes rather than one.

So each request asks for one record more than a page, plus room for the
identities the cursor already names, and:

- records **below** the response's last change time are complete — no record
  with a smaller change time can exist outside a prefix of an ascending listing
  — and are what gets handed out;
- the group **at** that last change time may be truncated, so none of it is
  handed out; it is read again from the next anchor;
- when the whole response *is* one such group, the request is widened and
  reissued until the group arrives whole.

Two limits are stated rather than discovered. A group wider than
`MAX_PAGE_SIZE_ASKED_FOR` (10 000) is **refused**, naming the second and the
count: the seen set carrying it would be a ~100 KB cursor rewritten into
`load_progress.page_cursor` on every page, and 50 000 would be ~700 KB. And a
deployment whose page-size cap sits *below* a group's width makes that group
unreadable in principle — widening cannot help — so that too is refused rather
than partly handed out, since the records outside the capped slice could never
be found again.

Crossing a group spanning *k* pages still re-reads the group per page, so it
costs O(k²/pageSize) fetches, and the seen set grows to the width of the whole
group — not "one page of re-reads". Second precision makes such groups wider
than milliseconds would; the connector logs a warning each time it widens a
request, so the situation is visible rather than merely slow.

**The page cursor changed shape in this change**, and the previous shape still
decodes: `load_progress.page_cursor` stores it opaquely (V7) and a side is only
restarted when its selection changes (V11), so a cursor written as
`(updateDate, id)` outlives the deploy. It degrades to its anchor with an empty
seen set — that one second is re-read, and a re-read record is idempotent (D4),
whereas refusing it would leave the flow standing until the progress row was
cleaned out by hand. A value in neither shape still raises.

## Writing: partial, and preceded by a read in two named places

sferaTasks serves `PATCH`, so the connector declares
`PartialUpdateSupport.supported()` and extends `PartialUpdateApplier`. One PATCH
per changed field, carrying that field alone; no request ever carries a field
the patch did not name (D99), and no read of the task precedes a write (D108).
`ReadModifyWriteUpdater` and its unguarded-write-race limitation do not apply
here — worth stating explicitly, because the first connector is the one the
second one gets copied from.

**Two writes are exceptions, and both are the system's doing rather than this
module's choice**: an attachment (see above — an element sent alone onto an
entity holding two *replaces* them) and a `kind: link` field (below). Everything
else — every scalar field, every creation, every comment — reads nothing.

## Links: a list, a type inside each element, and a removal of its own

Measured against a running instance on **2026-09-23** and re-taken with
recordings on **2026-09-24** (`record.sh --with-relations`, everything under
`recorded/relations/`), on both `kind: link` fields the flows declare —
`relations` (process links) and `children` (hierarchy).

| Body | Answer |
| --- | --- |
| `{"relations": {"add": ["MONOREPO-6"], "remove": []}}` | `400` |
| `{"relations": {"add": [{"type": …, "entity": …}], "remove": []}}` | `400` |
| `{"relations": [{"type": "relatedTo", "entity": …}]}` | `200`, read back with a `relationId` |
| the same without `type` | `400` |
| `{"type": "noSuchType", …}` | `400` «Тип связи 'noSuchType' не существует» |
| a repeat of one existing relation, alone in the list | `400` «Такая связь уже существует» |
| a list of one existing and one new relation | `400` — **the new one is not written either** |
| `DELETE /entities/{n}/attributes/relations/{relationId}` | `204`, and the link goes from both sides |
| the same `DELETE` again, the link already gone | `400` — **not** an absence, and not the postcondition reached |
| `GET /entities/{n}/attributes/{a name this type has not}` | `400`, naming the attribute code |

The wrapper is the one refusal here answered in **Spring's own** envelope
(`{"type", "title", "status", "detail"}`, no `message`), because that body never
parses into the request type at all. The connector reads a refusal out of
`message` and falls back to the whole body, so it survives it; `VmApiError`
declares nothing required, so schema validation cannot tell the two envelopes
apart, which is why `SferaTasksFixtureFidelityTest` names this one by hand.

**A removal that finds nothing is refused, not taken as already done.** The
connector never sends one — it removes only what its own read showed — so this
is a race away rather than a path, and the `404` it does treat as its
postcondition reached (D4) belongs to a record that is gone, not to a link.

### What a removal does to `updateDate`, and the two fields differ

| | adding | removing |
| --- | --- | --- |
| `relations` | moves it | **does not move it** |
| `children` | moves it | moves it |

So a process link removed in sferaTasks is **invisible to polling** — the same
shape `LINK-19` already rests on for a detached attachment — while a child
removed there is visible. Measured from two entity reads either side of the
request (`relations/host-before-detach.json` → `host-after-detach.json`, and
`parent-before-detach.json` → `parent-after-detach.json`), spaced by more than
the second `updateDate` resolves to.

**The inverse the system writes for itself moves no change time on the entity it
is written to** (`relations/target-before-add.json` → `target-after-add.json`):
the counterpart ends up holding a link, and its own poll is not woken by it.

So the `{add, remove}` shape the D117 delta falls into naturally is taken by
nothing here, and this connector sends **a top-level list** of the elements to
add. The list is *appended* to what the entity holds; an empty one clears
nothing and only moves `updateDate`, so one is never sent.

**The type rides inside the element.** It is what the flow's write expression
produced — `{"type": "relatedTo", "entity": $}` — and the connector neither
supplies one, nor derives one from the field's name, nor checks it against the
system's relation-type catalogue (D104). An unknown type is refused by
sferaTasks, and that refusal is a message about the flow's configuration. One
canonical field therefore carries **one** type of link: the canon has no notion
of a link type, and two types in one field are indistinguishable in it.

**A repeat is refused together with the whole patch**, so before writing, the
connector reads the field's own subresource — `GET …/attributes/{field}` — and
sends only what is missing. That is not a filter on the mirrored write: the
system writes the inverse link onto the target itself (below), so on an initial
load the *second* entity of a pair already carries the link before its turn
comes, and one such element would take every other link of the same change down
with it. What is read is compared on the **pair** of type and target, because one
target is legitimately linked under several types at once. The read narrows the
request and nothing else — what this connector reports about an entity is still
everything the system holds.

**That comparison is on the keys the change declared, not on "everything apart
from `relationId`".** The schema this system publishes for `relations`
(`recorded/catalogs/entity-type-task-attributes.json`) declares four keys —
`relationId`, `type`, `entity` and `properties` — and `properties` is omitted
only while it is empty. So a held element legitimately carries keys no write
expression ever produces, and a comparison written against a *closed* set of the
system's own keys fails on the first link that has properties. It fails in both
directions at once, and one of them silently: the repeat is offered and refused
with the whole patch on every cycle, and the removal finds no element, issues no
request and returns normally, so the core records a link as taken off that is
still on the record.

**The read is made once per native field, and kept current by this update's own
writes.** Two canonical fields legitimately address one native field —
`duplicateTasks` and `relatedTasks` both write to `relations` in
`config/flows/sfera-tfs-monorepo` — and the core hands those over as two
changes (D117); read per change they would cost two requests where one answers,
under the flow's advisory lock and on every record of a backfill.

**The append is made once, never retried.** The body is appended rather than
merged, so a repeat of the request is a second link: a second child where
`children` tolerates one, and «Такая связь уже существует» where `relations`
does not — a permanent failure over a write that in fact went through. It
therefore goes through the single-attempt call (`CMT-9`'s shape), and what
settles a lost answer is the read above: the next tick finds the element on the
record and does not offer it again. The `{add, remove}` body this replaced had
set semantics and survived a blind repeat; this one does not.

**A removal is a call of its own, addressed the way the system addresses it.**
Neither an empty list nor a list without the element removes anything. The
address comes out of that same read and never out of a table of field names: an
element that came back as an object carrying an identifier of its own is
addressed by it (`relationId`), and one that came back as a bare identifier is
addressed by itself (a child's number). A link the read does not show counts as
already removed (D4). Removals go before additions, so a change that moves one
target from one type to another never offers a link the entity still holds.

`children` behaves identically in everything that matters, with two differences:
it tolerates a repeat, and it is addressed for removal by the target's number.
The connector depends on neither — it filters and addresses the same way for
both, because two fields of one kind behaving differently would be a rule with
nobody to check it.

### What the filter recognises, and what it cannot

The element compared against what is held is the one **this record's** write
expression produced, never the one written to the other end of the pair. So a
mirrored link is recognised wherever the flow maps the direction it arrives
under: for a *symmetric* type the inverse the system writes carries the same
type (`relatedTo`, which the monorepo flow declares), and for a *directional*
one it carries the inverse type — which is either mapped by the canonical field
that reads that type, and then matches, or not mapped at all, and then nothing
is written to that record in the first place.

**`duplicates` is the *first* case, measured 2026-09-24, and this module said
the second until then.** The instance's own catalogue
(`relations/relation-type-catalogue.json`) declares each type's inverse, and
`duplicates` is its own: the link sferaTasks writes onto the counterpart carries
`duplicates` too (`relations/duplicates-symmetric-inverse-200.json`), where a
directional type such as `blocks` leaves `isBlockedBy` there
(`relations/directed-inverse-is-another-type-200.json`). So the monorepo flow,
which reads `relations[type = 'duplicates']`, reads the inverse back — the
counterpart's canonical set is **not** empty. The filter handles that, because
the element it compares is the one the counterpart's own write expression
produces, and for a symmetric type that is the same element. What it leaves is
not this connector's to settle: see below.

What no filter here could do is recognise a mirror **across** types: matching
`duplicates` to whatever sferaTasks calls its inverse is a table of link
semantics, which a structural adapter does not hold (D104). A flow that mapped
one canonical field to one fixed type on both records of a directional pair is
two sides disagreeing about the link, and that is the open mirrored-links
question in `AGENTS.md`, not something this connector decides.

**And it is, so the divergence that reasoning predicted is real.** The
counterpart record reads `duplicateTasks = [the first record]` out of sferaTasks
while its TFS work item holds `System.LinkTypes.Duplicate-Reverse`, which the
monorepo flow maps to nothing — so TFS's canonical set for that field is empty
and sferaTasks' is not. That is a **flow document's** question, not this
module's: the connector is asked for a type and writes it, and matching
`duplicates` to whatever another system calls its inverse is a table of link
semantics a structural adapter does not hold (D104). Booked in `AGENTS.md`
beside the mirrored-links obligation.

Known gap: between the read and the write, a link somebody else adds gives `400`
on the whole patch. It travels up as a failure naming the field, the tick
repeats, and the next read sees it. There is no optimistic-concurrency mechanism
in this API to close the window with — the same caveat as for attachments.

**A `404` on that read means one of two things, and the record is asked which.**
The path carries a field name out of the flow's document — the one value on it
written by hand — so a `404` there says as much about the name as about the
record. Read as «the record is gone» it is a signal the core turns into an
addressed reconciliation of that pair (`CONN-23`, `DEL-8`), on every tick and
for ever, with nothing able to close it: the record is there and the
reconciliation says so. The connector therefore reads the record itself — one
extra request, on a path that has already failed — and if the record answers,
the record is not missing: what is left is reported as a refusal of the
**field**, which is what an operator corrects, and is classified so the core
files it against the pair rather than against the flow. What this system
actually answers for an attribute name it does not have is **not measured**; the
reading above needs no assumption about it.

## The wire format, as observed

| Purpose | Request |
| --- | --- |
| Access check | `GET /api/v1/users/current-user` → the account the sent token belongs to; the one request `checkAccess` makes |
| List | `GET /api/v1/entities?query=<sfera-dsl>&sort=updateDate,asc&page=0&size=<n>` → `{"content": [...], "number", "size", "totalElements", "totalPages"}` — **no `last`**, and `content` absent when empty |
| One entity | `GET /api/v1/entities/{number}` → the entity, `404` when it is gone or deleted |
| Create | `POST /api/v1/entities` with the resolved draft → the created entity, carrying its `number` |
| Partial update | `PATCH /api/v1/entities/{number}` with the changed field alone |

| Read one link field | `GET /api/v1/entities/{number}/attributes/{field}` → `{"<field>": [...]}` | `relations/attribute-read-empty-200.json`, `relations/children-attribute-read-empty-200.json` |
| Remove one link | `DELETE /api/v1/entities/{number}/attributes/{field}/{address}` → `204` | `relations/detach-204.json`, `relations/children-detach-204.json` |

Those last two were carried over from a neighbouring attribute until
**2026-09-24**, when the link paths were recorded against a running instance
(`record.sh --with-relations`). The first was the one with teeth: `currentLinks`
reads `body.path(nativeField)`, so had a link subresource answered a **bare
array**, the held list would have come back empty — nothing ever filtered and
nothing ever removed, without a single refusal, and neither the fixture nor the
contract suite would have caught it, the fixture being written to the same
assumption. It does wrap, for both fields.
Task 5.1 lists both, and three more, by name.

**Identity is `number`** (`PPTS-1`), at most twenty characters. The payload also
carries a numeric `id` as a string — it is not what this API addresses an entity
by, and filtering on it finds nothing.

**`updateDate` is sferaTasks' own clock**, and the watermark is driven off it,
never off the connector's — served truncated to the second.

**An entity is a flat JSON object**, and custom fields are flat too. `VmEntity`
declares a property literally named `additionalProperties`, and **no payload
carries it**: `status` — a custom field — appears at the top level beside `type`
and `state`. So a `nativeField` is written identically for a system field and a
custom one, and this connector needs no routing table. (The write path is more
lenient than the read path — the instance accepts a custom field nested under
`additionalProperties` too — and this connector writes flat regardless, because
flat is the shape reads use.)

**A field a payload omits means *unset*, not null.** `recorded/entity/PPTS-1.json`
carries no `description`, `assignee`, `owner`, `dueDate`, `estimation`, `spent`
or `remainder` at all. A canonical reading has to treat absent and null alike,
or every unset field reads as a change the first time it is filled in.

### Creation needs four fields, and this connector supplies none of them

`POST /api/v1/entities` requires **`name`, `type`, `area` and `priority`**.
`VmCreateEntity` declares only the first two required; the other two are
demanded by the running system and by nothing in the schema. All four arrive as
mapped fields, and a creation whose mapping resolves none of them is refused by
sferaTasks, naming what is missing — a refusal this connector passes on
unchanged.

Nothing is substituted, `type` least of all. The selection a flow hands the
connector is that flow's own label for a *selection*, not a sferaTasks type code;
filing every synchronized record under it would succeed and leave no error
anywhere.

A field sferaTasks does not know is refused by sferaTasks itself
(`400 "Пользовательское поле с кодом 'garbageField' не привязано к сущности"`),
and that refusal reaches the caller too: a write reported as successful would
leave the field unsynchronized forever.

### Fields a flow must not map

**`state` is the deletion channel, not a status field.** It holds
`Draft`/`Normal`/`Archived`/`Deleted`, and those are the values `delete` walks
two steps at a time (above) — so a mapping that writes a work status into it is
either refused or *archives the entity*, and an archived entity is absent from
an unfiltered listing, which is indistinguishable from a deletion and reported
as neither. The working status a tracker's state model belongs in is `status`
(`"status": "created"` on every recorded entity), and that is where a flow maps
it. Reading `state` as an ordinary field stays legitimate — that is how an
archived entity is told from a live one — but nothing may declare it a write
target.

Every payload carries five **interface affordances** — `cloneEntityAction`,
`exportEntityAction`, `createChildEntityAction`, `createRelatedEntityAction` and
`isAllChecklistsCompleted`. Each is a constant-shaped object describing what a
user interface may offer, not anything about the entity; all are computed and
read-only.

They stay in `nativePayload` untouched, as D104 requires — deciding what the
core may look at is not a connector's business. But a flow must **not** map
them: a mapped affordance is canonized, hashed and diffed like any other value,
and `isAllChecklistsCompleted` in particular changes by itself as checklist
items are ticked, producing a canonical change with no counterpart anywhere.

**`comments` is a channel, and a mapping that writes it writes comments.** An
entity patch carrying `comments` appends what it carries as a new comment
(measured, see [Comments](#comments)), so a flow declaring a `write` for that
name adds a comment on every write that carries the field — and nothing refuses
such a mapping at save time, because the platform checks no native name
(CMT-4). What sferaTasks does with a **string** under that key, where it keeps
an array, is not measured. Comments travel by a flow's `comments` section, never
by a mapped field; the `KAVKIS` document currently does the opposite, and it is
booked as that flow's defect in
[its CLAUDE.md](../../config/flows/sfera-tfs-kavkis/CLAUDE.md).

### Relations are mirrored by the system

Process links are kept as inverse pairs on **both** entities: `PPTS-16` carries
`{"relationId": 1, "type": "blocks", "entity": "PPTS-2"}` while `PPTS-2`
independently carries `{"relationId": 2, "type": "isBlockedBy", "entity":
"PPTS-16"}`. Writing one direction makes the system write its inverse onto the
*other* entity — and move that entity's change time, so the next poll sees it
changed, carrying a link the platform never wrote for it.

This connector neither suppresses nor compensates for that: it writes what it is
asked to write and reports what it reads. Deciding which direction of a pair a
flow maps belongs to link merge strategy (`links-attachments`), and not reading
the echo back as a competing change belongs to change detection.

Not sending a link the entity already carries (above) is **not** a case of
suppressing the mirror. The line runs through what this module judges: it does
not decide which direction of a pair to carry or what counts as derived — it
only declines to tell the system something it already holds, because saying so
is refused together with the whole patch. What it reports about an entity is
unchanged: the mirrored link comes back in the payload, unmarked.

Note also that `relations` omits `properties` when empty, and `relationId` is
assigned by the system — a link's on-the-wire identity is not the platform's to
choose.

## Tests, and what proves what

- **`src/test/resources/recorded/`** holds 72 responses captured from a running
  instance on 2026-08-26, with a manifest (method, URL, status, SHA-256) and a
  `record.sh` that re-takes them. No credential is in there and none can be: the
  token is read from the environment and the host is written as `{baseUrl}`.
  Read [its README](src/test/resources/recorded/README.md) for what each
  directory proves.
- **`SferaTasksFixtureFidelityTest`** validates both the recordings *and* every
  body `SferaTasksStub` serves against the schema sferaTasks publishes for that
  operation (`recorded/openapi/`), so a fixture drifting from the contract is a
  failing test rather than a production discovery. The two known divergences —
  the declared-but-absent `additionalProperties`, and the nineteen fields every
  payload carries that `VmEntity` does not declare — are pinned **by name**
  rather than walked past by relaxing the check.
- **`SferaTasksConnectorContractTest`** runs `ConnectorContractTestSuite`
  unmodified — no check overridden, skipped or weakened. Its deletion branch now
  exercises a real deletion rather than the declared-limitation path; the
  revision block is still skipped by its own assumption.
- The rest of the module's tests cover what the suite deliberately does not know
  about: this API's paging, its state machine, its query refusals, its error
  mapping and its credential boundary.

Run them with `./gradlew :connectors:sfera-tasks:test`.
