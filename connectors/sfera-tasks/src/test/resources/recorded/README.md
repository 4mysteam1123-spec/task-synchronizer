# Recorded sferaTasks responses

Every file under this directory is a response a running sferaTasks instance
actually returned, saved byte for byte. Nothing here is hand-written, and
nothing is derived from the published schema — where the two disagree, these
files are what the connector is built against (`SFERA-16`).

Captured **2026-08-26** against a live instance, authenticated with a bearer
JWT. The token is not here and never will be: `record.sh` reads it from
`SFERA_TASKS_TOKEN`, exactly as `SferaTasksSettings` reads it at runtime
(D90/D91). The manifest writes the host as `{baseUrl}` for the same reason —
which instance answered is not part of the evidence.

## What is here

| Path | What it holds |
| --- | --- |
| `manifest.jsonl` | one line per recording: method, URL, status, byte count, SHA-256, and the request body for writes |
| `catalogs/` | `system-fields` (all three pages), `custom-fields`, `entity-types`, `areas`, `ql/metadata`, one type's `attributes` |
| `listing/` | `GET /api/v1/entities` — paged to past the end, with and without the state predicate, and the empty envelope |
| `sorting/` | the same listing under one, two, and malformed sort keys |
| `watermark/` | `updateDate` under `=`, `>`, `>=`, `<`, and a sub-second bound |
| `entity/` | single reads: plain, archived, deleted (404), unknown number (404), one carrying a custom field |
| `history/` | `history-versions` and two version reads, which are byte-identical to the live entity |
| `errors/` | the QL refusals, and the `id` filter that returns 200 and finds nothing |
| `write/` | create, patch, archive and delete — each with its `*.request.json` |
| `openapi/` | the published contract, trimmed to the eight operations this connector uses plus their `$ref` closure |
| `attachments/` | upload, attach, replace, detach and download — captured 2026-09-16 on entity `PPTS-31` |
| `comments/` | add, repeat, attribute read, listing projection, edit and delete — captured 2026-09-16 on entity `PPTS-33` |

**`attachments/` contradicts two things the 2026-09-15 account of this API
said**, and the recordings are what the connector has to follow:

- **An attach carries the upload's metadata, not a `storageId` alone.**
  `{"attachments":[{"storageId":…}]}` is refused with `400` — `name` and `size`
  are `NOT NULL` in the instance's own table
  (`attachments/attach-storage-id-only-400.json`); the element the upload
  answered with, sent back whole, is accepted (`attachments/attach-200.json`).
  The published `VmUpdateEntity` does not declare `attachments` at all.
- **A patch's `attachments` is not reliably appended.** One element onto an
  entity holding one is added (`attach-single-onto-one-adds-200.json`); one
  element onto an entity holding two **replaces them**
  (`attach-single-onto-two-replaces-200.json`), and an empty list clears the
  collection (`attach-empty-clears-200.json`). The full set — current plus new —
  is the one form that yields exactly what was sent every time
  (`attach-full-set-200.json`).

What the recordings confirm: a fresh `storageId` per upload of the same bytes
(`upload-first-200.json`, `upload-same-bytes-again-200.json`); `size` in
kilobytes, `0` for a 26-byte file; repeating an element adds no row
(`attach-again-idempotent-200.json`) but **does** move `updateDate`; an unknown
`storageId` accepted by the attach (`attach-unknown-storage-id-200.json`) and
refused with `404` by the download (`download-unknown-404.json`); and the detach
answering `204` without moving `updateDate` (`host-with-attachments.json`
against `host-after-detach.json`, two seconds apart).

## The dataset these were captured against

`PPTS-1`…`PPTS-22` in area `PPTS`. `PPTS-1`…`PPTS-18` are the set the earlier
probe built (types `task`/`defect`/`subtask`, a parent with children, mirrored
`relations`, `PPTS-6` archived, `PPTS-7` deleted). `PPTS-19`…`PPTS-22` were
created by this capture: `PPTS-19` patched, `PPTS-20` carrying a custom field,
`PPTS-21` archived, `PPTS-22` created only to be deleted.

Three of those are load-bearing and worth keeping alive:

- **`PPTS-1`, `PPTS-17`, `PPTS-18` share `updateDate` `2026-08-21T11:17:31Z`.**
  A same-instant group is what proves the cursor, and it is not something you
  can ask the system to produce on demand.
- **`PPTS-6` and `PPTS-21` are archived** — invisible to an unfiltered listing.
- **`PPTS-7` and `PPTS-22` are deleted** — invisible to *every* listing.

## Re-recording

```sh
export SFERA_TASKS_BASE_URL=http://…    # the instance
export SFERA_TASKS_TOKEN=…              # bearer JWT
./record.sh                             # reads only
./record.sh --with-writes               # also creates, patches, archives, deletes
./record.sh --with-attachments          # also uploads, attaches and detaches
./record.sh --attachments-only          # attachments alone; reads and writes kept as recorded
./record.sh --with-comments             # also adds, edits and deletes comments
./record.sh --comments-only             # comments alone; everything else kept as recorded
```

Reads are safe to repeat. `--with-writes` mutates the instance: it creates
throwaway entities and deletes one of them. The recorded bodies carry the
numbers assigned on 2026-08-26; a re-run will produce different ones, which is
why the fixtures — not the script — are the artifact.

## What these files prove, and what the fixture check must tolerate

The connector's own tests assert the behaviour; these are the observations
behind it, each with the file that shows it:

- **The page envelope carries no `last`.** `{content, number, size,
  totalElements, totalPages}` — and an empty result omits `content` entirely
  (`listing/empty-envelope-omits-content.json`). Exhaustion follows from a
  short page, and a listing whose last page is exactly full needs one more
  request to learn it is done (`listing/states-size5-page4.json`).
- **The catalogues are paged too, and default to 20.** There are 43 system
  fields (`catalogs/system-fields-page0..2.json`); one unpaged request reports
  20 of them, and `page=3` past the end answers `totalPages: 1`. Schema
  discovery that trusts a single request reports a partial schema.
- **`updateDate` on the wire is truncated to the second.** `= T` matches
  nothing (`watermark/eq-tie-instant-finds-nothing.json`), while `> T` and
  `>= T` both return the records stored within that second — their stored value
  carries a fraction the wire drops. A sub-second bound proves it:
  `> …31.999Z` excludes them (`watermark/gt-tie-instant-millis-999.json`).
- **There is no server-side tiebreak.** A second sort key is ignored
  (`sorting/updateDate-then-id-asc.json` matches `sorting/updateDate-asc-only.json`
  record for record), `id` filters return 200 and find nothing
  (`errors/id-gte-finds-nothing.json`), and `number` refuses ordering
  comparisons (`errors/number-greater-unsupported-400.json`).
- **Deletion is two steps.** `Normal → Deleted` is refused
  (`write/delete-direct-from-normal-400.json`); archive first, then delete
  (`write/delete-step1-archive-200.json`, `write/delete-step2-delete-200.json`).
  Afterwards the entity is gone from `get` and from every listing, including one
  naming `Deleted` (`listing/deleted-excluded-under-every-state.json`).
- **Create needs more than the schema says.** `VmCreateEntity` declares
  `name` and `type` required; the instance also demands `area` and `priority`,
  each with its own refusal (`write/create-without-*.json`), and rejects a field
  it does not know (`write/create-unknown-field-400.json`).
- **Custom fields are flat.** No payload carries `additionalProperties`;
  `estimation` — a custom field — is written and read at the top level, whether
  it was sent flat or nested (`write/create-custom-field-*-201.json`).
- **Revision history is listed but not restorable.**
  `history/PPTS-1-version-1.json` and `history/PPTS-1-version-2.json` are
  byte-identical to `entity/PPTS-1.json`.

Two known divergences between the payloads and `openapi/`, which the fixture
check has to allow rather than fail on:

1. **`VmEntity` declares `additionalProperties`; no payload carries it.**
2. **Every payload carries 19 fields `VmEntity` does not declare** — `id`,
   `attachments`, `comments`, `checklists`, `closedSprints`, `component`,
   `directLink`, `externalLinks`, `history`, `label`, `path`, `securityLevel`,
   `slaCounter`, `worklog`, and the five interface affordances.

A field a payload omits means *unset*, not null: `entity/PPTS-1.json` carries
no `description`, `assignee`, `owner`, `dueDate`, `estimation`, `spent` or
`remainder` at all.
