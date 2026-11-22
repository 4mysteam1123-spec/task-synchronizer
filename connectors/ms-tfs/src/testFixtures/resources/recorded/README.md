# Recorded Azure DevOps Server responses

Every file under this directory is a response a real Azure DevOps Server
collection returned. Nothing here is hand-written and nothing is derived from
the REST API documentation — where the two disagree, these files are what the
connector is built against (`TFS-19`).

Captured **2026-08-28** against an on-premises collection (`deploymentType:
onPremises`, four team projects, 1701 work items), authenticated with a personal
access token. The token is not here and never will be: `record.sh` reads it from
`MS_TFS_PAT`, exactly as `MsTfsSettings` reads it at runtime (D90/D91), and the
manifest writes the host as `{collectionUrl}` for the same reason the first
connector does — which collection answered is not part of the evidence.

## "Observed" here means *with a named replacement*, not byte for byte

The first connector's recorded set can say "saved byte for byte". **This one
cannot, and the difference is deliberate.** The collection carries real people —
display names, Windows logon names and SIDs — so every stored file passes
through [`scrub.py`](./scrub.py) first: the responses, and the request bodies
stored beside them, which a predicate can name a person in just as a payload
can.

The replacement **preserves the shape of what it replaces** (D-T23), because by
D-T16 these payloads are kept as illustrations of shape and nothing else. A SID
becomes a SID, `MACHINE\User` becomes such a pair, a GUID becomes a GUID, and a
base64-encoded SID inside an identity descriptor is decoded, replaced as a SID
and re-encoded. A replacement that turned an identity into `"redacted"` would
destroy the one property the payload is stored for.

It is mechanical and it is a function of the original value, so one person is
one pseudonym across the whole set, and a relation URL still names the same
project GUID its sibling payloads carry. What that costs: the manifest's SHA-256
is of the file **as stored**, not of what the server sent, so it proves the set
is internally consistent and not that these are the server's exact bytes.

**What is replaced:** identity display names, logon names, e-mail addresses,
Windows SIDs (plain and base64), every GUID, and the collection URL.

**What is not:** everything that is structure rather than a person — reference
names, field labels, work item types, states, reasons, area and iteration paths,
dates, revision numbers. Also **not** replaced: work item titles, descriptions
and test steps. They are this collection's real business text, kept because a
title replaced by a marker stops illustrating that `System.Title` is a plain
string while a title replaced by another title illustrates nothing more than the
original did. No requirement rests on any of it (D-T16).

## What is here

| Path | What it holds |
| --- | --- |
| `manifest.jsonl` | one line per recording: method, URL, status, byte count, SHA-256 of the stored file, and the request body for the POSTs |
| `access/connection-data.json` | what the collection says about itself and about the caller it authenticated — the one request `checkAccess` makes (TFS-22). **Not yet recorded:** this row appears in `record.sh` and not on disk until the script is run again against a live collection |
| `listing/wiql-*.json` | the same WIQL query sent to the same team project's path, with and without the `[System.TeamProject]` predicate |
| `listing/batch-team-projects-*.json` | what each of those two pages actually selected, read back by team project |
| `entity/batch-expand-relations.json` | one page hydrated as `listChanged` hydrates it — `$expand=relations`, `errorPolicy: omit` |
| `entity/work-item-expand-relations.json` | one work item as `get` reads it, carrying a relation |
| `history/` | the revision list, one revision as full state, and a revision the collection does not hold |
| `errors/` | the five refusals classification rests on |
| `comments/` | one work item's comments (`record.sh --comments-only`, 2026-09-16, read only): the item and its `updates`, the comment resource at `6.0-preview.3` newest-first, ascending and paged by `continuationToken`, the older revision-addressed resource at `5.0-preview.2`, and the two refusals — `5.0` without `-preview`, and the path without a team project. Comment text and `System.History` pass through `scrub.py` with letters replaced and markup kept |
| `comments/write/` | add, the same text again, plain text read as HTML, ignored author and date, edit, delete, and the listing with deleted comments — on the same item, with its owner's consent (`--comment-writes`), each beside the item's revision, comment count and change time |
| `*.request.json` | the body of each POST, beside the response it produced — the same bytes the manifest's `requestBody` carries, and `MsTfsRecordedFixtureTest` checks they agree |

The two field catalogues (`catalog/fields.json`, `catalog/relation-types.json`)
were here until schema discovery left the connector contract; nothing in the
module reads a catalogue any more, so they were removed rather than kept as a
recording of a request nobody makes. The `errors/` refusals were taken from the
field catalogue endpoint and are still those bytes — `record.sh` now takes them
from `/_apis/connectionData`, and the module README's observed/transcribed table
says which column that leaves them in until it is re-run.

`_apis/projects` is deliberately absent: this connector never calls it, so the
only team projects the set names are the one this run was pointed at — in the
request path and the WIQL predicate of the two listings — and those carried by
`System.TeamProject` on a work item it did read. There is no catalogue of the
collection's projects here.

## What these files prove

- **The api-version ceiling is 6.0**, and the collection says so by name:
  `errors/api-version-above-ceiling-400.json` answers `VssVersionOutOfRangeException`
  — *"The latest REST API version this server supports is 6.0"*. The client
  library pins `7.2-preview.*` in every typed work-item-tracking builder, so
  the typed path is not merely more expensive here, it is inoperable (D-T21).
- **`workitemsbatch` answers at `api-version=5.0`**, the floor this module pins
  (`entity/batch-expand-relations.json`) — documented as 5.1 and observed lower.
- **The request path does not narrow a WIQL query; the predicate does** (D-T19).
  `listing/wiql-with-project-predicate.json` and
  `listing/wiql-without-project-predicate.json` were sent to the *same*
  `/{team project}/_apis/wit/wiql` path. Read back by team project, the first
  page is 26 work items of that project and the second is 10 of it and 16 of
  another (`listing/batch-team-projects-*.json`). Against the whole collection
  the counts are 1586 and 1701.
- **A relation's target URL carries a project GUID segment** (D-T20):
  `{collectionUrl}/{project GUID}/_apis/wit/workItems/{id}` in
  `entity/work-item-expand-relations.json`, not the documented form without it.
- **Two different `404`s, and only one of them means absence** (D-T18).
  `errors/work-item-not-found-404.json` is `TF401232` /
  `WorkItemUnauthorizedAccessException` — no such work item.
  `errors/project-not-found-404.json` is `VS800075` /
  `ProjectDoesNotExistException`, and it answers for a work item that **does**
  exist: id `1` appears in `listing/wiql-without-project-predicate.json` and
  hydrates in `listing/batch-team-projects-without-predicate.json`. Its team
  project was deleted — which is what its `System.TeamProject` value, a `D`
  followed by a GUID, is.
- **The refusal to an unauthenticated request is not absence, and it has two
  bodies** (D-T17). Asked for JSON, the collection answers its ordinary error
  envelope — `TF400813` / `UnauthorizedRequestException`, 332 bytes
  (`errors/unauthenticated-401.json`). Asked for nothing in particular, it
  answers a 20 KB HTML sign-in page carrying the same code
  (`errors/unauthenticated-401-sign-in-page.html`). Both are recorded because
  either can arrive, and both carry the string that `MsTfsFailures` used to read
  as "no such work item".
- **A rejected credential of the right shape is a *different* refusal**:
  `errors/rejected-credential-401.json` is **empty** — zero bytes, no `TF400813`,
  nothing naming authentication. That is why an expired token was already
  classified correctly and an anonymous request was not.
- **Revision history ascends, in full states, each with its own change time**
  (`history/revisions.json`, `history/revision-first.json`), and a revision the
  collection does not hold is a `404` rather than the nearest surviving one
  (`history/revision-absent-404.json`).

## Re-recording

```sh
export MS_TFS_COLLECTION_URL=http://…/DefaultCollection
export MS_TFS_PAT=…                      # never committed, never written to a file
export MS_TFS_LIVE_TEAM_PROJECT=…        # a project holding work items
export MS_TFS_ORPHANED_WORK_ITEM=…       # optional: an item whose team project was deleted
export MS_TFS_SCRUB_SALT=…               # optional: stable pseudonyms across re-records
./record.sh
```

`record.sh` **only reads**. Creation and update against somebody else's
collection leave records in it, so the write path stays proved on the bytes the
connector sends and nothing here touches it (TFS-17.3).

Without `MS_TFS_SCRUB_SALT` the pseudonyms are salted from fresh randomness, so
a re-record produces a consistent set with different pseudonyms — which is the
safe default, since the mapping then cannot be undone by hashing a guess.

**The salt this set was taken with is deliberately not written down here, and no
salt ever should be.** Each replacement is a pure function of (salt, purpose,
original value) and `person()` maps to 900 ordinals, so a published salt lets
anyone holding a list of candidate account names — which is everyone inside the
organization — compute `person(guess)` and read back who `User 956` is; `as_sid`
and `as_guid` confirm a guessed SID or project GUID the same way. Titles and
descriptions are kept unscrubbed on purpose (above), so a set whose salt is
known ties real people to real internal text. Keep the salt outside the
repository if stable pseudonyms across re-records are wanted; nothing here needs
them, because no test asserts on a value (D-T16).

**For the set as committed today that protection is not in force, and saying so
is the point of this paragraph.** The salt these files were taken with was
written into this README once and is still readable in this branch's history, so
*these* pseudonyms are reversible by anyone with the repository. What restores
the property is a re-record under a salt that was never committed — not an edit
to this file. Until that happens, treat the identities here as pseudonymous
against an outsider and not against a reader of the history.

Re-recording against a collection whose process template has been changed is
expected to keep every test green: no test asserts on a value (D-T16). What is
*meant* to break the set is a change of server version — which is exactly the
thing worth learning about.
