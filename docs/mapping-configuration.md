# Mapping configuration

How a flow translates one system's field into the canonical model and back —
authored as JSON by an analyst, never as code (F3). This page is the reference
for the two sections mapping-config owns; the document they sit in is described
in [flow-configuration.md](flow-configuration.md), and every value's end-to-end
path is worked through in
[sync-platform-mapping-examples.md](sync-platform-mapping-examples.md).

Owned by the `mapping-config` capability
(`core/src/main/java/org/tasksyncronizer/core/mapping/`).

## Where the sections sit

Both attach per selection: a mapping is written for the records one selection
covers, and a skip rule reads the record it decides about.

```json
{
  "sides": {"A": {"connector": "own-system", "own": true}, "B": {"connector": "jira"}},
  "selections": {
    "task": {
      "mappings": {
        "A": {
          "enumMap": {"status": {"10": "backlog", "40": "done"}},
          "canonFields": { ... },
          "read":  { ... },
          "write": { ... }
        },
        "B": {"canonFields": { ... }, "read": { ... }}
      },
      "skipRules": [{"condition": "fields.status = 'draft'", "appliesTo": "toExternal"}]
    }
  }
}
```

Each side is mapped independently against the canon and never against the other
side (star topology, D6). The two meet only in the canonical model, which keeps
its own vocabulary — deliberately not either system's spelling (6.2).

## A side is three parts

A side declares **what** its canonical fields are, and then, separately, where
each of them is **read from** and **written to**:

```json
"A": {
  "enumMap": { ... },
  "canonFields": {
    "title":    {"kind": "scalar"},
    "due_date": {"kind": "scalar"}
  },
  "read": {
    "title": "System.Title",
    "due_date": [
      {"when": "`System.WorkItemType` = 'Bug'", "nativeField": "Microsoft.VSTS.Scheduling.FinishDate"},
      {"nativeField": "DueDate"}
    ]
  },
  "write": {
    "title": "System.Title",
    "due_date": [
      {"when": "type = 'Bug'", "nativeField": "Microsoft.VSTS.Scheduling.FinishDate"},
      {"nativeField": "DueDate"}
    ]
  }
}
```

Three parts rather than one entry per field, because the two directions are not
symmetric and one entry has to lie to one of them:

- **They branch on different things.** Reading, the value that tells one
  category of record from another comes out of the native record; writing, there
  *is* no native record — fetching one is what D99 and D108 forbid — so it comes
  out of the canonical one.
- **They address a different number of fields.** A composite status key is read
  from two native fields and written to one. So is a display name glued from a
  first and a last name.
- **A field with no write channel is one the write section does not name.** The
  old `direction: readOnly` key is gone; a document still carrying it is
  rejected by that key's name.

### `canonFields` — what the field is

Keyed by canonical field name. Carries everything that does not depend on
direction:

| Key | Meaning |
| --- | --- |
| `kind` | one of `scalar`, `enum`, `user`, `crossFlowLookup`, `attachmentRef`, `link` (D100) |
| `cardinality` | `one` or `many`, for `kind: link` only (D107) |
| `mergeStrategy` | `elementwise` (default) or `strict`, for `kind: link, cardinality: many` only (D107) |
| `onUnmapped` | the field's unresolved-value policy, as its default; a directional entry may override it |
| the `crossFlowLookup` tail | `sourceFlow`, `sourceSelection`, `sourcePath`, `joinBy`, `recalcInterval`, `onSourceMissing` |

`kind` is a property of the **side**, not of the flow: side A may resolve
`state` through correspondences of its own while side B keeps the same canonical
value as a plain string, and that is a correct pair (see *Agreement between the
sides*).

A declared field that no entry of either section names is rejected when the
document is saved — it reads nothing and writes nothing, and is almost always a
misspelled canonical field name. The one exception is `crossFlowLookup`, which
reads from the source flow's snapshot through the join its own declaration
carries.

### `read` and `write` — where the value comes from and goes

Each is keyed by canonical field name too, and a name here that `canonFields`
does not declare is rejected: an entry with no declaration knows neither the
field's kind nor its resolve settings.

| Key | Section | Meaning |
| --- | --- | --- |
| `nativeField` | both | the native field this entry addresses, spelled as the external API spells it. **Checked against nothing** — the platform reads no schema of that system, so the name is what the author wrote and it reaches the system as written |
| `nativeFields` | `read` only | several native fields the entry draws on; requires an `expression` |
| `when` | both | whether this entry applies to the record at hand; absent means the unconditional default |
| `expression` | both | JSONata; on `read` it sees the native record, on `write` the canonical value as `$` and the whole canonical record as `$record` |
| `onUnmapped` | both | overrides the declaration's, for this direction only |

**A write has exactly one address**, so there is no `nativeFields` key in the
write section; naming several is refused by the key's own name.

#### Several entries for one field

One canonical concept can live in different native fields for different
categories of record — a work item's due date is
`Microsoft.VSTS.Scheduling.FinishDate` on one type, `TargetDate` on another,
`DueDate` on the rest. Declare one entry per address, distinguished by `when`:

```json
"due_date": [
  {"when": "`System.WorkItemType` = 'Bug'",  "nativeField": "Microsoft.VSTS.Scheduling.FinishDate"},
  {"when": "`System.WorkItemType` = 'Epic'", "nativeField": "TargetDate"},
  {"nativeField": "DueDate"}
]
```

- **First match by declaration order wins.** Mutual exclusivity of arbitrary
  expressions cannot be checked, and reporting an ambiguity at runtime would
  mean a configuration defect surfacing on one particular record an arbitrary
  time later.
- **The unconditional entry is allowed once and must come last.** Anything after
  it is unreachable, and ignoring it quietly would hide the author's mistake.
  Both are checked when the document is saved.
- **If no entry applies, the field is absent** — the same outcome as an
  expression that produced nothing (MAP-12). It does not enter the canon, and
  nothing about it is sent to either system. Applicability on read does not
  imply applicability on write.
- **A conditional entry's `nativeField` is riskier than an unconditional one's,
  and this is the reason.** No name is checked when the document is saved, so a
  typo waits for the first record its branch fires on — later, and on fewer
  records, than a typo in an unconditional entry.

The platform **assumes and does not enforce** that the value a `when` branches
on is stable over a record's life. If it changes, the value stays at the old
native address, the new one stays empty, and the next read sees no value there.
Choose the discriminating value deliberately.

#### The string shortcut

For a `kind: scalar` field read or written with no transformation, a string
stands for one unconditional entry:

```json
"read":  {"title": "System.Title"},
"write": {"title": "System.Title"}
```

The string is a **native field name, not an expression**, and is never compiled:
`System.Title` as JSONata would be a path into an object, and `external-ref`
would be a subtraction of two paths — both evaluate to nothing rather than to
the field's value. Reading, the value is taken from the record under that key;
writing, the canonical value is sent under it.

The same holds for an object entry with no `expression` — it is the same direct
access, just with a `when` attached. Both are refused for `kind: enum`, `user`
and `crossFlowLookup`, where the resolve is mandatory (D100): direct access
would carry the raw native value straight into the canon.

#### A write expression can see the whole record

`$` is the field's own canonical value, as it always was. `$record` is the
canonical record it belongs to:

```json
"write": {"title": [{"nativeField": "summary", "expression": "$record.key & ': ' & $"}]}
```

Nothing written before this existed changes meaning, which is why the record is
passed *alongside* `$` rather than instead of it.

## Agreement between the sides

Two sides declaring the same canonical field must agree on its **canonical
form** — where the value lands in the canonical model — and a mismatch is
rejected when the document is saved.

| Form | Kinds |
| --- | --- |
| a value in the entity's `fields` | `scalar`, `enum`, `user`, `crossFlowLookup` |
| a single link, or a set of links, in the entity's `links` | `link`, by `cardinality` |
| an attachment reference, on its own channel (D16, D17) | `attachmentRef` |

So `enum` on one side against `scalar` on the other is **accepted**: both put a
value in the same place, and the table belongs to the side that needs it. `link`
against `scalar` is not — the two sides would write one field into two different
stores, and every three-way comparison of it would compare emptiness with
emptiness. `cardinality` must match for the same reason: a value and a
collection are two canonical forms of one field. So must a `many` link's
`mergeStrategy`, with an undeclared one comparing as `elementwise`: the merge is
a property of the pair's field, and one field cannot be merged two ways.

What the check deliberately does not catch is `user` on one side against
`scalar` on the other. It is formally coherent and almost certainly a mistake —
one side puts a canonical identity where the other puts a raw string — but
nothing distinguishes it from a merely wrong `read` expression, so a check here
would be an imitation of one.

## Reading versus clearing

An expression that produces nothing and an expression that produces `null` are
two different answers, and **this is the one place the difference is defined**
(MAP-12). Nothing means the field is not in this record: it does not enter the
canon, nothing is sent to either system for it, and the rest of the record
synchronizes as usual — a field that vanished from a record does not fail a
flow. `null` means the external system cleared the field, which is a value like
any other and is synchronized onward. Write the `read` so the distinction
survives: a path (`fields.summary`) already keeps it.

The platform cannot tell a field that vanished from the *system* from one this
particular record does not carry, and does not try: only a schema could, and it
reads none.

## Per kind

### `scalar`

A direct value: no table, no entity resolution.

```json
"canonFields": {"title": {"kind": "scalar"}},
"read":  {"title": [{"nativeField": "summary", "expression": "fields.summary"}]},
"write": {"title": [{"nativeField": "summary", "expression": "$"}]}
```

A transform belongs here too — a `read` entry may combine several native fields,
and then it names all of them. If the result has no inverse, simply do not name
the field in the write section; there is no honest `write` to declare:

```json
"canonFields": {"display_name": {"kind": "scalar"}},
"read": {"display_name": [{"nativeFields": ["first_name", "last_name"],
                           "expression": "fields.first_name & ' ' & fields.last_name"}]}
```

A field the write section never names enters the canon and is written to **no**
side, on any cycle, including `create` (MAP-10, D118). It stays available to
skip rules and to other fields' expressions. A manual edit of the corresponding
field in an external system is invisible to the engine — not overwritten, not
reported as a conflict.

#### A required field of the receiver that the sender has no source for

A system can demand a field on creation that the other side simply does not
have — sferaTasks refuses a `POST` without `area` and `priority`, and a TFS work
item of some types carries neither. Fill it with a **constant, in the read entry
of the side that has no source**:

```json
"canonFields": {"priority": {"kind": "scalar"}},
"read":  {"priority": [{"nativeField": "System.Id", "expression": "'normal'"}]}
```

`onUnmapped` is **not** the tool for this, and reaching for it is the mistake
worth naming: that policy fires when a value was read and its *resolve* failed
(D26) — an enum value nothing corresponds to, a user outside the registry. With no source
at all there is no value to resolve, nothing enters the canon, and the policy
never runs. The creation is then refused by the receiving system on every
record.

Two things about the anchor. A read entry must name a native field — the
mapping schema requires `nativeField` or `nativeFields` — so a constant is
anchored to a field the record *always* carries, an id rather than an optional
attribute. And the anchor is only an anchor: an entry with an `expression`
evaluates it and never reads the named field, so the name says what the entry is
about rather than where the value comes from. Pick it deliberately and it stays
honest; pick a field that some records lack and the entry still fires, which is
why the choice is about readability rather
than correctness.

The constant then behaves like any other canonical value — canonized, hashed and
compared each cycle, and written wherever the other side names a write entry for
it. Do not declare a write entry back to the side the constant was invented on:
there is no address there, and the field is one the write section never names
(above).

### `enum`

Values translate through **correspondences addressed by the canonical field's
own code** — the one name MAP-20 already requires both sides to agree on. There
is no table to name, and `$mapEnum()` takes one argument:

```json
"enumMap": {"status": {"10": "backlog", "20": "in_progress", "40": "done"}},
"canonFields": {
  "status": {"kind": "enum",
             "onUnmapped": {"policy": "incident", "code": "VALUE_NOT_MAPPED"}}
},
"read":  {"status": [{"nativeField": "status_code",
                      "expression": "$mapEnum(fields.status_code)"}]},
"write": {"status": [{"nativeField": "status_code",
                      "expression": "$mapEnum($)"}]}
```

Which correspondences to resolve through is the canonical field being evaluated;
which way round is the section the expression sits in — `read` translates the
native value into the canonical one, `write` reads the same correspondences
backwards. Neither is written into the call, because a repeated fact is a fact
that can disagree with itself.

#### The two places, and why never both

Correspondences live in **exactly one** of two places:

| | Where | For |
| --- | --- | --- |
| inline | the side's `enumMap`, keyed by canonical field code | short lists — three values are cheaper here than as an object of their own |
| the pair dictionary | the `enum_dictionary` table, one row per value, keyed by the two connectors and the field code (D136) | long lists, and anything an operator has to add to while the flow is running |

A field code declared in both is a configuration fault, reported **from both
sides**: saving a document is refused if the pair's dictionary already carries
that code, and recording a value is refused if a stored document of that pair
declares it inline. One half alone would let the collision arise right after a
save, with nothing to report it.

A field declaring nothing inline is accepted: its values come from the pair
dictionary, which is legitimately empty when the document is saved and filled by
an operator afterwards.

#### The rules

- Correspondences are **reversible**: two native values may not map to one
  canonical value, because they are read backwards on write (D44). An inline
  section that collapses them is rejected when the configuration is saved; the
  dictionary holds the same invariant with three unique indexes, because
  hundreds of values realistically arrive there through a script rather than
  through any check written in Java.
- An inline section whose key names no `kind: enum` field of that side is
  rejected: the key is an address, and an address nothing resolves through is a
  misspelt field name.
- `enumTable` is **gone** and a document carrying it is refused by that key.
  `$mapEnum()` called with more than one argument is refused too, and refused at
  **save time** — the old `$mapEnum(x, 'status')` is still a legal call, and its
  second argument would now read as "resolve backwards": a document that
  validates and puts the wrong canonical value into every record.
- `$mapEnum()` in a **skip rule** is refused for the same reason turned inside
  out: a rule belongs to no canonical field and to no direction of one, so the
  call has no address. Test the native value the external system holds — a rule
  decides about the record as that system holds it (D106).
- `$mapEnum()` in a `crossFlowLookup`'s **`joinBy`** is refused on the same
  ground. A join produces the key the value is looked up by in another flow's
  snapshot, not a value of the field declaring it, so the declaring field's
  correspondences are the wrong ones — and a one-argument call has no way to
  name another field's. At evaluation the address is cleared before `joinBy`
  runs, so such a call raises rather than quietly resolving through whichever
  field was evaluated just before it.
- `onUnmapped` may be **overridden per direction**, and the reason is not
  cosmetic. An unresolved value means different things each way: reading, a
  substituted default becomes a *canonical* value and travels to both systems;
  writing, it is a *native* value that goes no further than the system being
  written to. Different categories of record no longer translate through
  different tables — that difference goes into the native value as a separating
  prefix (D137), because a canonical field has one address for its
  correspondences.

#### Editing the dictionary while a flow runs

`EnumDictionaryService` is the entry point, and the three edits are not equal:

| Edit | While a flow of the pair is active |
| --- | --- |
| add a value | **allowed** — this is what the dictionary is for; the next tick of that flow resolves through it, with no restart of anything |
| change a value | refused, naming the flows to stop |
| remove a value | refused, naming the flows to stop |

Adding puts a value into the canon for the first time and touches no existing
pair. Changing the canonical half rewrites the canonical value of every pair
that ever resolved through the row; removing sends every record holding that
native value to its `onUnmapped` policy. Both are latent today — a change to a
paired record is detected and passed over — so they would surface on the day
applying changes ships, months from the edit and unattributable to it.

The cost of owning a dictionary per pair is stated with it: stopping is no
longer one flow's business. Four team projects over one pair of systems are four
flows, and all four stop.

See [deployment.md](deployment.md#filling-the-enum-dictionary) for how a
dictionary is filled in a running deployment, and for what the path around the
service does not protect.

### `user`

```json
"canonFields": {
  "assignee": {"kind": "user", "onUnmapped": {"policy": "defaultValue", "value": "unassigned"}}
},
"read":  {"assignee": [{"nativeField": "assigneeEmail",
                        "expression": "$resolveUser(fields.assigneeEmail, 'email')"}]},
"write": {"assignee": [{"nativeField": "assigneeEmail",
                        "expression": "$resolveUser($, 'email')"}]}
```

Matching is the platform's, not the flow's: the expression names *what* to match
on, `$resolveUser()` decides *how* (F10). Values are compared lower-cased and
stripped of surrounding whitespace, so the two systems' spellings of one address
need not agree; a value that is blank after that identifies nobody and never
matches, including another blank one.

The canonical value a `user` field holds is a **platform identity key**, not
either system's identifier — so a third system is added by recording it, not by
recanonizing what is already synchronized. What the write channel sends is that
identity translated back into the identifier the system being written knows the
person by.

The registry behind it is filled two ways, both through
`UserMappingService` (`core/.../usermapping/`) — a bean called from inside the
process, until the operator console (N8) stands in front of it:

- `importDirectory(snapshot)` — one system's user directory as of one export,
  merged in: it adds and updates, and **never deletes**, so a record missing
  from a later snapshot keeps resolving. There is no connector method that lists
  users (D8 has none), so the platform knows exactly what it was handed.
- `infer(connectorA, connectorB)` — links the two catalogues a flow connects,
  where a normalized value of one kind matches. Two catalogues, never a chain
  through a third.
- `confirm(...)` / `revoke(...)` — what an operator asserts by hand. A confirmed
  mapping outranks an inferred one and no later inference run or re-import
  touches it (D25), which is what makes a correction worth making once. It
  outranks a *merge*, too: joining two identities never discards a confirmed row
  in favour of an inferred one, and where both sides of a slot were confirmed
  the confirmation is refused whole rather than one of them chosen. `revoke`
  withdraws the whole confirmation — both rows `confirm` wrote — because the bar
  a confirmation raises is read off the identity, so half a withdrawal would
  take the assertion off one identifier and leave the person barred from every
  later run with nothing to say a second withdrawal was owed.

**A deployment that has imported nothing behaves exactly as it did before this
capability existed**: every identifier is unmapped and the field's `onUnmapped`
policy fires (D26) — the specified behavior, not a stub. The same is true for a
person one system has no record of: nothing is guessed, and the policy declared
*on that field* decides what happens, so two user fields of one flow may legally
answer differently about the same unmapped person.

Two things the registry deliberately does not do yet, and no flow may assume
otherwise: it does not refresh on a schedule (D27), so importing before loading
entities is the operator's ordering to keep; and an edit becomes visible to a
running pass no earlier than that pass's successor.

**The direction is derived, exactly as `$mapEnum`'s is, and there is no flag to
write.** The write channel starts from the canonical value, so `write` hands the
function an internal identity and needs the native identifier back — and the
section the expression sits in is what says so. `$resolveUser()` therefore takes
two arguments and a call carrying a third is refused when the document is saved.

It used to carry one, and the cost is why it no longer does: a write expression
that omitted the flag asked the registry to match an internal identity as if it
were an email, and every outgoing user field reported `USER_NOT_MAPPED` the
moment the registry stopped being empty — a document nobody rejected, failing on
live data. A flag an author restates is a flag an author can restate wrongly.

### `link`

```json
"canonFields": {
  "related_tasks": {"kind": "link", "cardinality": "many", "mergeStrategy": "elementwise"}
},
"read":  {"related_tasks": [{"nativeField": "related", "expression": "links.related.id"}]},
"write": {"related_tasks": [{"nativeField": "related"}]}
```

`cardinality` is required (`one` or `many`) and is a property of the field, not
of entity-pair identity (F13). A `many` field always resolves to a set, even
with one element.

`mergeStrategy` says what happens when **both** sides changed a `many` field's
set, and it defaults to `elementwise` (D107, LINK-15): each target is compared
with the pair's baseline on its own, so what either side removed is removed and
what either side added is added — baseline `{X, Y}`, one side drops `X`, the
other adds `Z`, and both end with `{Y, Z}`. No element can conflict, nothing is
journalled and no incident is raised. It is not a union of additions (the
retired `unionMerge`, now rejected by its name): a union would bring `X` back
exactly when the other side also edited the set. `strict` makes the whole set
one value instead, and a set both sides moved goes to the declared master like
a scalar does (LINK-17) — or is presented, if the flow declares none.

A strategy is declared only on `cardinality: many`, and a document declaring
one on `cardinality: one` is rejected at that field: a single link is always
compared as one value, and master settles it (LINK-14). Both sides declare the
same strategy (see *Agreement between the sides*).

**A link field does not name the selection of its targets, and there is no key
for saying so** — a document that declares one is rejected by that key's name,
like any key the section does not recognize. A link's value is another record's
id *in the system it was read from*, and the platform writes the id the other
system knows that record by: it looks the target up among this flow's pairs by
the side the link was read from and the identifier itself. That is enough
because the systems the platform synchronizes number their records uniquely —
TFS runs one sequence over every work item, Sfera.Tasks gives each task its own
id — so an identifier selects one record without a type to go with it.

Which is what lets one field name records of several types: a task's `parent`
may be a user story today and a defect tomorrow, and the field does not change.
Requiring a type would have meant one link field per type a parent could turn
out to be, and a document edit whenever a new one appeared.

Three consequences worth knowing when you write one:

- **The uniqueness assumption is stated, not enforced.** Nothing checks it when
  you save, and there is nothing to check: the field declares no type any more,
  and reading every pair to confirm the assumption would still say nothing about
  records the flow has not seen. If an identifier does turn out to name two of
  this flow's pairs, the link is *reported* (`MATCH_AMBIGUOUS`, naming the
  identifier and the selections found) and not written, and the pair is parked
  in `NEEDS_ATTENTION` — a fault no amount of loading resolves, so leaving it in
  the batch's way would re-issue the same incident on every tick. The fix is a
  flow that does not carry both, not a setting.

  The same report has a second cause, which the incident text names because the
  pairs cannot tell them apart: **two selections of one flow covering the same
  record**. `entity_pair` is unique per flow, selection and side, so a record
  in two selections is legitimately two pairs, and a link to it then names both.
  That one *is* fixable by narrowing a selection — see
  [flow-configuration.md](flow-configuration.md#scope).
- **A target the flow does not load never resolves.** Its entity waits, exactly
  as for a record that has not been loaded yet, until the deferral TTL expires.
- **Links are written after the entity, not with it, and after the flow's whole
  source has been read.** An entity is created without its links and a later
  phase attaches them, so that two records linking to each other can both be
  created (D29, D31). During a backfill that phase waits for *every* selection
  of the flow, not merely the one being loaded: with no target type declared,
  finding one pair for an identifier only means "one record" once every type has
  pairs, so attaching earlier could write the link to a record of whichever type
  happened to drain first. A target that is still missing once everything has
  been read makes the whole entity wait — including the link targets that *did*
  resolve, since half an attached set would later read as a member the other
  side deleted.

### `attachmentRef`

Read by both sides and **written by neither**. A `write` section for such a
field is refused when the document is saved, naming the place (`MAP-23`):
written as an ordinary value, an attachment reference carries the *other*
system's identifier, and both connected systems accept that without a word —
sferaTasks answers `200` to a `storageId` it does not hold, TFS records an
`AttachedFile` relation on a URL it has no blob for. The breakage surfaces only
when somebody tries to download it, so the save path is the only place it can be
caught. The bytes are written by the attachment channel (D16), not by the field
mapping.

**The expression must project the native element down to flat values.** Taken
whole it raises `ATTACHMENT_CONTENT_INLINE` on *every* record that has an
attachment, and a flow that looks configured carries nothing. Both live elements
carry nested structure:

| system | the native element |
|---|---|
| sferaTasks, field `attachments` | `{"id": 41, "name": "log.txt", "fileType": "txt", "size": 0, "storageId": "3f7c…", "createDate": "…", "createdBy": {"id": 12, "login": "ipetrov", …}}` — `createdBy` is an **object**, and `size` is in kilobytes |
| TFS, relation `AttachedFile` | `{"rel": "AttachedFile", "url": "…/attachments/6f0d…", "attributes": {"name": "log.txt", "resourceSize": 9182, …}}` — `attributes` is an **object** |

**Address the native key the connector serves, not the one its API does.** The
TFS connector folds a work item's `relations` array into **one key per relation
type**, so the references live under `AttachedFile` and the record carries no
`relations` key at all — the same folding a `kind: link` field relies on when it
names `System.LinkTypes.Related`. An expression written against `relations`
evaluates to nothing, the field canonizes to `[]`, and the flow raises no
incident of any kind: no reference is recorded, no byte is transferred, and
nothing anywhere says so.

```json
// sferaTasks
"canonFields": {"attachments": {"kind": "attachmentRef"}},
"read": {"attachments": [{"nativeField": "attachments",
  "expression": "attachments.{'id': storageId, 'fileName': name, 'contentType': fileType}"}]}

// TFS
"canonFields": {"attachments": {"kind": "attachmentRef"}},
"read": {"attachments": [{"nativeField": "AttachedFile",
  "expression": "AttachedFile.{'id': $substringAfter(url, 'attachments/'), 'fileName': attributes.name}"}]}
```

Of the flat values the reference needs an **`id`** — what the download is
addressed by, and nothing else addresses it (`CONN-24`). `fileName` and
`contentType` are what the counterpart will be created under, and their absence
is covered by a default rather than by a refusal: a system that does not report
a content type is an ordinary case, not a broken mapping (`LINK-34.2`).

The bytes are deduplicated by the SHA-256 of the **content** (D17) — sferaTasks
issues a fresh `storageId` on every upload, so no shared identifier exists even
in principle — and they travel only where the flow declares the transfer
(`attachments.transferAttachments`, `LINK-31`), which is off unless declared.
Nothing is ever taken out of the collection (D18): an attachment detached on one
side stays on the other for ever, and the platform does not report it.

### `crossFlowLookup`

```json
"canonFields": {
  "customer_tier": {"kind": "crossFlowLookup",
                    "sourceFlow": "crm_sync", "sourceSelection": "customer",
                    "sourcePath": "fields.tier", "joinBy": "links.customer",
                    "recalcInterval": "PT15M",
                    "onSourceMissing": {"policy": "defer"}}
},
"write": {"customer_tier": [{"nativeField": "tier", "expression": "$"}]}
```

Reads another flow's persisted snapshot (D92, D94). It has **no entries in the
read section** — that absence *is* how this kind is declared, since the value
does not come from either of this flow's own sides. It is *not* a field without
a write channel — the recomputed value is materialized into this flow's target
side and overwrites a manual edit made there (D103) — but it is excluded from
`create`, because the recalculation runs against a pair that does not exist yet;
the value arrives with the first `update` afterwards (D118). While the source is
not ready, the operation defers on the dependency rather than failing (D93). An
entity whose `joinBy` matches nothing references no source entity at all, so the
field simply has no value — it does not wait for a dependency that was never
named. `$lookup()` called from an ordinary expression answers the same way,
because both spellings go through one primitive.

`recalcInterval` is a time-based ISO-8601 duration — `PT15M`, `PT2H`, `P1DT6H`.
The calendar forms are refused when the document is saved: `P15M` reads as
fifteen minutes and means fifteen months, which the platform cannot measure.

## Skip rules

```json
"skipRules": [{"condition": "fields.status = 'draft'", "appliesTo": "toExternal"}]
```

`appliesTo` is `bothDirections` (the default), `toOwn`, or `toExternal`. A
`toExternal` rule blocks creating and writing the record in the external system
while the condition holds, and keeps accepting inbound changes for an already
existing pair — the asymmetry is by direction, not by operation (D106). When the
condition stops matching, the suppressed operation proceeds on the next cycle
with no manual intervention.

A condition that cannot be evaluated yet — a `$lookup()` whose source flow has
not produced a value — has **not** matched: a rule nobody can evaluate must not
silently filter out every record, and the source flow finishing loading resolves
it without anyone's help.

A condition that could not be evaluated for any *other* reason still does not
suppress the record, but it raises an incident rather than passing in silence.
An unmapped value or user inside a rule is the very case the rule was written
about, and a condition that fails on one record's data (`$number()` over a
value that is not a number) is a fault an analyst has to see — in neither case
would a rule that quietly stops applying be the safer answer.

## Custom fields

A field an administrator adds on the external side is mappable by editing this
document alone (F5, MAP-17): nothing in the configuration format enumerates
which native names may be mapped, so no schema change and no connector deploy
stands between a new custom field and a mapping for it.

The platform does not enumerate the available fields either, and cannot suggest
one: it reads no schema of the external system. The name is what the author
writes, and a misspelling is found by the first request that uses it — see the
next section.

## What validation catches, and when

Saving the document validates all of it at once (D11): an unrecognized `kind`, a
lookup that declares read entries, an irreversible table, a reference to a table
the side does not declare, a declared field no entry names, an entry naming an
undeclared field, direct access to a field whose kind must resolve, a second
unconditional entry for one field and section, an unconditional entry declared
before a conditional one, a canonical form the two sides disagree on, an
expression — an entry's `expression` or `when`, a `joinBy`, or a skip rule's
`condition` — that does not compile, and a `recalcInterval` the platform cannot
measure.

All of it at once means all of it: an irreversible inline section does not
postpone the report of a `$mapEnum()` call carrying the retired table argument
to the next save. One ordering rule does apply, and it is not this capability's:
a subtree its **schema** rejected is never shown to the section's own check, so
a document carrying the removed `enumTable` key is refused for that key alone
until the key is gone.

**What it does not catch is a native field name.** Validation reaches no
external system — saving a configuration must not become a reason to call every
one of them — and the platform holds no schema of any system to compare a name
with. A name the system does not have is stored, activated and scheduled, and
surfaces on the first request that uses it: as that system's refusal, if it
refuses a write to a field it does not have (sferaTasks answers `400` naming the
field), and otherwise as a write that silently does nothing and repeats every
cycle. The refusal is not transient, so it repeats every tick until the document
is corrected.

Two limits worth knowing:

- **Nothing about the external systems is validated at all**, per the paragraph
  above — not a field's existence, not its writability, not a link type's.
- **An edit reaches a running flow as stop → replace → start** (D127): the
  flow-admin surface accepts a document only for a stopped flow. Re-scoping a
  flow *without* stopping it is still not delivered.
