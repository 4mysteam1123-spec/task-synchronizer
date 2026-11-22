#!/usr/bin/env bash
#
# Re-records the fixtures in this directory from a running sferaTasks.
#
#   export SFERA_TASKS_BASE_URL=http://…
#   export SFERA_TASKS_TOKEN=…            # bearer JWT, never committed
#   ./record.sh                     # reads only, safe to repeat
#   ./record.sh --with-writes       # also creates, patches, archives and deletes
#   ./record.sh --with-attachments  # also uploads, downloads and detaches
#   ./record.sh --attachments-only  # the attachment block alone, every other recording kept
#   ./record.sh --with-comments     # also adds, edits and deletes comments
#   ./record.sh --comments-only     # the comment block alone, every other recording kept
#
# The flags combine. The credential is read from the environment, the same
# variables the connector itself reads (D90/D91), and the host is written to the
# manifest as {baseUrl}: which instance answered is not part of the evidence.
set -euo pipefail

BASE=${SFERA_TASKS_BASE_URL:?set SFERA_TASKS_BASE_URL}
TOKEN=${SFERA_TASKS_TOKEN:?set SFERA_TASKS_TOKEN}
OUT="$(cd "$(dirname "$0")" && pwd)"
MAN="$OUT/manifest.jsonl"
WITH_READS=yes
WITH_WRITES=
WITH_ATTACHMENTS=
WITH_COMMENTS=
WITH_RELATIONS=
for arg in "$@"; do
  case "$arg" in
    --with-writes) WITH_WRITES=yes ;;
    --with-attachments) WITH_ATTACHMENTS=yes ;;
    # Re-taking the reads rewrites every listing with whatever the instance holds
    # now — including the entities an attachment capture itself creates — so the
    # one capture that is still owed has to be takeable without that.
    --attachments-only) WITH_ATTACHMENTS=yes; WITH_READS= ;;
    --with-comments) WITH_COMMENTS=yes ;;
    --comments-only) WITH_COMMENTS=yes; WITH_READS= ;;
    --with-relations) WITH_RELATIONS=yes ;;
    --relations-only) WITH_RELATIONS=yes; WITH_READS= ;;
    *) echo "unknown argument: $arg" >&2; exit 2 ;;
  esac
done

# A run must not drop the recordings it does not re-take: writes and
# attachments are one-shot events, and re-taking them means mutating the
# instance again.
PRESERVED=$(mktemp)
if [ -f "$MAN" ]; then
  [ -n "$WITH_WRITES" ] || grep '"file": "write/' "$MAN" >> "$PRESERVED" || true
  [ -n "$WITH_ATTACHMENTS" ] || grep '"file": "attachments/' "$MAN" >> "$PRESERVED" || true
  [ -n "$WITH_COMMENTS" ] || grep '"file": "comments/' "$MAN" >> "$PRESERVED" || true
  [ -n "$WITH_RELATIONS" ] || grep '"file": "relations/' "$MAN" >> "$PRESERVED" || true
  [ -n "$WITH_READS" ] || grep -v '"file": "write/\|"file": "attachments/\|"file": "comments/\|"file": "relations/' "$MAN" >> "$PRESERVED" || true
fi
: > "$MAN"

finish() { # keep the manifest in a stable order whatever ran
  cat "$PRESERVED" >> "$MAN"
  python3 - "$MAN" <<'SORT'
import json, sys
p = sys.argv[1]
lines = sorted((json.loads(l) for l in open(p, encoding='utf-8')), key=lambda l: l['file'])
with open(p, 'w', encoding='utf-8') as f:
    for l in lines:
        f.write(json.dumps(l, ensure_ascii=False) + "\n")
SORT
  rm -f "$PRESERVED"
}
trap finish EXIT

manifest() { # manifest <file> <method> <url> <status> [request-body]
  python3 - "$@" <<'PY'
import hashlib, json, sys
file, method, url, status = sys.argv[1:5]
body = sys.argv[5] if len(sys.argv) > 5 else None
raw = open(file, 'rb').read()
line = {"file": file.split('/recorded/')[1], "method": method,
        "url": url.replace(__import__('os').environ['SFERA_TASKS_BASE_URL'], '{baseUrl}'),
        "status": int(status), "bytes": len(raw),
        "sha256": hashlib.sha256(raw).hexdigest()}
if body:
    line["requestBody"] = json.loads(body)
with open(__import__('os').environ['MANIFEST'], 'a', encoding='utf-8') as f:
    f.write(json.dumps(line, ensure_ascii=False) + "\n")
print(f'{status:>3}  {line["file"]}')
PY
}
export MANIFEST="$MAN"

get() { # get <file> <path> [--data-urlencode k=v …]
  local file="$OUT/$1"; shift
  local path="$1"; shift
  mkdir -p "$(dirname "$file")"
  local code
  code=$(curl -sS -G -H "Authorization: Bearer $TOKEN" -H 'Accept: application/json' \
      -w '%{http_code}' -o "$file" "$BASE$path" "$@")
  local url="$BASE$path" sep='?'
  local want=0
  for arg in "$@"; do
    if [ "$arg" = "--data-urlencode" ]; then want=1
    elif [ "$want" = 1 ]; then url="$url$sep$arg"; sep='&'; want=0
    fi
  done
  manifest "$file" GET "$url" "$code"
}

send() { # send <file> <METHOD> <path> <json-body>
  local file="$OUT/$1" method="$2" path="$3" body="$4"
  mkdir -p "$(dirname "$file")"
  local code
  code=$(curl -sS -X "$method" -H "Authorization: Bearer $TOKEN" \
      -H 'Content-Type: application/json' -H 'Accept: application/json' \
      -d "$body" -w '%{http_code}' -o "$file" "$BASE$path")
  printf '%s\n' "$body" > "${file%.json}.request.json"
  manifest "$file" "$method" "$BASE$path" "$code" "$body"
}

S='state in ("Normal","Archived","Draft")'
TIE='2026-08-21T11:17:31Z'   # the same-instant group; see README

if [ -n "$WITH_READS" ]; then
echo '--- catalogues (paged, and the page past the end) ---'
get catalogs/system-fields-page0.json /api/v1/system-fields
get catalogs/system-fields-page1.json /api/v1/system-fields --data-urlencode "page=1"
get catalogs/system-fields-page2.json /api/v1/system-fields --data-urlencode "page=2"
get catalogs/system-fields-page3-empty.json /api/v1/system-fields --data-urlencode "page=3"
get catalogs/custom-fields.json /api/v1/custom-fields
get catalogs/entity-types.json /api/v1/entity-types
get catalogs/entity-type-task-attributes.json /api/v1/entity-types/task/attributes
get catalogs/entity-type-task-priorities.json /api/v1/entity-types/task/entity-priorities
get catalogs/areas.json /api/v1/areas
get catalogs/ql-metadata.json /api/v1/ql/metadata
get catalogs/current-user.json /api/v1/users/current-user

echo '--- listing: to the empty page past the end ---'
for p in 0 1 2 3 4; do
  get "listing/states-size5-page$p.json" /api/v1/entities \
      --data-urlencode "query=$S" --data-urlencode "size=5" \
      --data-urlencode "page=$p" --data-urlencode "sort=updateDate,asc"
done
get listing/unfiltered-size5-page0.json /api/v1/entities \
    --data-urlencode "size=5" --data-urlencode "sort=updateDate,asc"
get listing/archived-hidden-without-state-predicate.json /api/v1/entities \
    --data-urlencode "size=30" --data-urlencode "sort=updateDate,asc"
get listing/archived-visible-with-state-predicate.json /api/v1/entities \
    --data-urlencode "query=$S" --data-urlencode "size=30" --data-urlencode "sort=updateDate,asc"
get listing/deleted-excluded-under-every-state.json /api/v1/entities \
    --data-urlencode 'query=state in ("Deleted","Archived","Normal","Draft")' \
    --data-urlencode "size=30" --data-urlencode "sort=updateDate,asc"
get listing/deleted-state-alone-returns-nothing.json /api/v1/entities \
    --data-urlencode 'query=state = "Deleted"' --data-urlencode "size=30"
get listing/empty-envelope-omits-content.json /api/v1/entities \
    --data-urlencode 'query=number = "NOPE-1"' --data-urlencode "size=3"
get listing/selection-composed-with-watermark.json /api/v1/entities \
    --data-urlencode "query=type in (\"task\",\"defect\") and $S and updateDate >= \"2026-08-21T11:00:00Z\"" \
    --data-urlencode "size=30" --data-urlencode "sort=updateDate,asc"

echo '--- sorting: the second key is ignored ---'
get sorting/updateDate-asc-only.json /api/v1/entities \
    --data-urlencode "query=$S" --data-urlencode "sort=updateDate,asc" --data-urlencode "size=30"
get sorting/updateDate-then-id-asc.json /api/v1/entities \
    --data-urlencode "query=$S" --data-urlencode "sort=updateDate,asc" \
    --data-urlencode "sort=id,asc" --data-urlencode "size=30"
get sorting/id-asc-only.json /api/v1/entities \
    --data-urlencode "query=$S" --data-urlencode "sort=id,asc" --data-urlencode "size=30"
get sorting/two-keys-semicolon-500.json /api/v1/entities \
    --data-urlencode "query=$S" --data-urlencode "sort=updateDate,asc;id,asc" --data-urlencode "size=30"

echo '--- watermark: the wire value is truncated to the second ---'
get watermark/eq-tie-instant-finds-nothing.json /api/v1/entities \
    --data-urlencode "query=$S and updateDate = \"$TIE\"" --data-urlencode "size=30"
get watermark/gte-tie-instant.json /api/v1/entities \
    --data-urlencode "query=$S and updateDate >= \"$TIE\"" \
    --data-urlencode "sort=updateDate,asc" --data-urlencode "size=30"
get watermark/gt-tie-instant-is-not-strict.json /api/v1/entities \
    --data-urlencode "query=$S and updateDate > \"$TIE\"" \
    --data-urlencode "sort=updateDate,asc" --data-urlencode "size=30"
get watermark/lt-tie-instant-excludes-it.json /api/v1/entities \
    --data-urlencode "query=$S and updateDate < \"$TIE\"" \
    --data-urlencode "sort=updateDate,asc" --data-urlencode "size=30"
get watermark/gt-tie-instant-millis-999.json /api/v1/entities \
    --data-urlencode "query=$S and updateDate > \"2026-08-21T11:17:31.999Z\"" \
    --data-urlencode "sort=updateDate,asc" --data-urlencode "size=30"
get watermark/naive-keyset-or-branch-adds-nothing.json /api/v1/entities \
    --data-urlencode "query=$S and (updateDate > \"$TIE\" or (updateDate = \"$TIE\" and id > 127))" \
    --data-urlencode "sort=updateDate,asc" --data-urlencode "size=30"
get watermark/from-epoch.json /api/v1/entities \
    --data-urlencode "query=$S and updateDate >= \"1970-01-01T00:00:00Z\"" \
    --data-urlencode "sort=updateDate,asc" --data-urlencode "size=30"

echo '--- single reads ---'
get entity/PPTS-1.json /api/v1/entities/PPTS-1
get entity/PPTS-2-mirrored-relation.json /api/v1/entities/PPTS-2
get entity/PPTS-16-relation-source.json /api/v1/entities/PPTS-16
get entity/PPTS-6-archived.json /api/v1/entities/PPTS-6
get entity/PPTS-20-custom-field-flat.json /api/v1/entities/PPTS-20
get entity/PPTS-7-deleted-404.json /api/v1/entities/PPTS-7
get entity/unknown-number-404.json /api/v1/entities/PPTS-9999

echo '--- history: listed, but every version reads back as the live entity ---'
get history/PPTS-1-versions.json /api/v1/entities/PPTS-1/history-versions
get history/PPTS-1-version-1.json /api/v1/entities/PPTS-1/history-versions/1
get history/PPTS-1-version-2.json /api/v1/entities/PPTS-1/history-versions/2
get history/PPTS-2-versions.json /api/v1/entities/PPTS-2/history-versions
get history/PPTS-2-version-1.json /api/v1/entities/PPTS-2/history-versions/1

echo '--- QL refusals, and the id filter that finds nothing ---'
get errors/unsupported-identifier-400.json /api/v1/entities --data-urlencode 'query=garbageField = "x"'
get errors/number-greater-unsupported-400.json /api/v1/entities --data-urlencode 'query=number > "PPTS-1"'
get errors/id-gte-finds-nothing.json /api/v1/entities --data-urlencode 'query=id >= 127' --data-urlencode "size=30"
get errors/id-eq-finds-nothing.json /api/v1/entities --data-urlencode 'query=id = 127'

fi

if [ -z "$WITH_WRITES" ]; then
  echo 'write/ kept as recorded. Pass --with-writes to re-take it (it mutates the instance).'
else

echo '--- create: what the schema says is required, and what the instance demands ---'
send write/create-name-and-type-only-400.json POST /api/v1/entities \
     '{"name":"probe create (minimal)","type":"task"}'
send write/create-without-type-400.json POST /api/v1/entities \
     '{"name":"probe create (no type)","area":"PPTS","priority":"average"}'
send write/create-without-area-400.json POST /api/v1/entities \
     '{"name":"probe create (no area)","type":"task","priority":"average"}'
send write/create-without-priority-400.json POST /api/v1/entities \
     '{"name":"probe create (no priority)","type":"task","area":"PPTS"}'
send write/create-unknown-field-400.json POST /api/v1/entities \
     '{"name":"probe create (unknown field)","type":"task","area":"PPTS","priority":"average","garbageField":"x"}'
send write/create-201.json POST /api/v1/entities \
     '{"name":"probe create (area+priority)","type":"task","area":"PPTS","priority":"average"}'
send write/create-custom-field-flat-201.json POST /api/v1/entities \
     '{"name":"probe create (flat custom)","type":"task","area":"PPTS","priority":"average","estimation":3600,"description":"flat custom field"}'
send write/create-custom-field-nested-201.json POST /api/v1/entities \
     '{"name":"probe create (nested custom)","type":"task","area":"PPTS","priority":"average","additionalProperties":{"estimation":7200}}'

echo '--- patch ---'
CREATED=$(python3 -c "import json,sys; print(json.load(open('$OUT/write/create-201.json'))['number'])")
FLAT=$(python3 -c "import json,sys; print(json.load(open('$OUT/write/create-custom-field-flat-201.json'))['number'])")
NESTED=$(python3 -c "import json,sys; print(json.load(open('$OUT/write/create-custom-field-nested-201.json'))['number'])")
send write/patch-one-field-200.json PATCH "/api/v1/entities/$CREATED" '{"description":"patched once"}'
send write/patch-custom-field-flat-200.json PATCH "/api/v1/entities/$CREATED" '{"estimation":5400}'
send write/patch-custom-field-nested-200.json PATCH "/api/v1/entities/$FLAT" '{"additionalProperties":{"estimation":9000}}'
send write/patch-unknown-field-400.json PATCH "/api/v1/entities/$CREATED" '{"garbageField":"x"}'
send write/patch-unknown-entity-404.json PATCH /api/v1/entities/PPTS-9999 '{"description":"nobody"}'

echo '--- archive, then delete: the two steps, and what a repeat answers ---'
send write/archive-200.json PATCH "/api/v1/entities/$NESTED" '{"state":"Archived"}'
send write/archive-already-archived-400.json PATCH "/api/v1/entities/$NESTED" '{"state":"Archived"}'
send write/create-delete-probe-201.json POST /api/v1/entities \
     '{"name":"probe delete","type":"task","area":"PPTS","priority":"average"}'
DOOMED=$(python3 -c "import json,sys; print(json.load(open('$OUT/write/create-delete-probe-201.json'))['number'])")
send write/delete-direct-from-normal-400.json PATCH "/api/v1/entities/$DOOMED" '{"state":"Deleted"}'
send write/delete-step1-archive-200.json PATCH "/api/v1/entities/$DOOMED" '{"state":"Archived"}'
send write/delete-step2-delete-200.json PATCH "/api/v1/entities/$DOOMED" '{"state":"Deleted"}'
send write/delete-again-404.json PATCH "/api/v1/entities/$DOOMED" '{"state":"Deleted"}'
send write/archive-already-deleted-404.json PATCH "/api/v1/entities/$DOOMED" '{"state":"Archived"}'
get write/delete-then-get-404.json "/api/v1/entities/$DOOMED"
fi

# ---------------------------------------------------------------- attachments
#
# It mutates the instance: it creates one entity, uploads three blobs, attaches,
# replaces and detaches them. What it is for is the properties the connector
# depends on and none of which follows from the shape of the API — the
# published VmUpdateEntity does not even declare `attachments`:
#
# - a fresh storageId per upload, and a `size` in kilobytes;
# - an attach carries the upload's metadata, not a storageId alone (400);
# - the `attachments` a patch carries is NOT reliably appended: onto an entity
#   holding one attachment a single element is added, onto one holding two it
#   replaces them, and the full set is the one form that behaves the same way
#   every time;
# - an unknown storageId is accepted by the attach and refused by the download.
#
# Every write is a second apart: `updateDate` is truncated to the second on the
# wire, and whether a write moved it is part of what is recorded.
if [ -n "$WITH_ATTACHMENTS" ]; then
  echo '--- attachments ---'

  upload() { # upload <file> <local-path> <filename>
    local file="$OUT/$1" path="$2" name="$3"
    mkdir -p "$(dirname "$file")"
    local code
    code=$(curl -sS -X POST -H "Authorization: Bearer $TOKEN" -H 'Accept: application/json' \
        -F "file=@$path;filename=$name;type=text/plain" -w '%{http_code}' -o "$file" \
        "$BASE/api/v1/attachments/upload")
    manifest "$file" POST "$BASE/api/v1/attachments/upload" "$code"
  }

  raw() { # raw <file> <path> — a response that is bytes rather than JSON
    local file="$OUT/$1" path="$2"
    mkdir -p "$(dirname "$file")"
    local code
    code=$(curl -sS -H "Authorization: Bearer $TOKEN" -w '%{http_code}' -o "$file" "$BASE$path")
    manifest "$file" GET "$BASE$path" "$code"
  }

  meta() { # meta <upload-recording> [storageId-override] — the upload's answer, as an attach element
    python3 -c "import json,sys; m=json.load(open('$OUT/attachments/$1')); m.update({'storageId': sys.argv[1]} if len(sys.argv) > 1 else {}); print(json.dumps(m))" "${@:2}"
  }

  attach() { # attach <file> <elements…> — one PATCH carrying exactly these elements
    local file="$1"; shift
    local IFS=,
    sleep 1.2
    send "$file" PATCH "/api/v1/entities/$HOST" "{\"attachments\":[$*]}"
  }

  PROBE=$(mktemp); printf 'a twenty five byte payload' > "$PROBE"
  UNKNOWN=00000000-0000-0000-0000-000000000000

  send attachments/create-host-201.json POST /api/v1/entities \
       '{"name":"probe attachments","type":"task","area":"PPTS","priority":"average"}'
  HOST=$(python3 -c "import json; print(json.load(open('$OUT/attachments/create-host-201.json'))['number'])")

  # The same bytes twice: the two storageIds must differ (D17). A third blob
  # under another name, for the replacement below.
  upload attachments/upload-first-200.json "$PROBE" first.txt
  upload attachments/upload-same-bytes-again-200.json "$PROBE" first.txt
  upload attachments/upload-third-200.json "$PROBE" third.txt
  FIRST=$(python3 -c "import json; print(json.load(open('$OUT/attachments/upload-first-200.json'))['storageId'])")
  M1=$(meta upload-first-200.json)
  M2=$(meta upload-same-bytes-again-200.json)
  M3=$(meta upload-third-200.json)

  # A storageId alone: refused, `name` and `size` are NOT NULL.
  attach attachments/attach-storage-id-only-400.json "{\"storageId\":\"$FIRST\"}"
  attach attachments/attach-200.json "$M1"
  # The same element again: still one row.
  attach attachments/attach-again-idempotent-200.json "$M1"
  # One element onto an entity holding one: added.
  attach attachments/attach-single-onto-one-adds-200.json "$M2"
  # One element onto an entity holding two: the two are gone.
  attach attachments/attach-single-onto-two-replaces-200.json "$M3"
  # The full set, current plus new: exactly that set.
  attach attachments/attach-full-set-200.json "$M3" "$M1" "$M2"
  # Accepted with 200 although no such blob exists — the whole reason the
  # dangling reference is found on the download and nowhere else.
  attach attachments/attach-unknown-storage-id-200.json "$M3" "$M1" "$M2" "$(meta upload-first-200.json "$UNKNOWN")"

  raw attachments/download-200.bin "/api/v1/attachments/$FIRST"
  raw attachments/download-unknown-404.json "/api/v1/attachments/$UNKNOWN"

  # The entity as it stands: the element shape, the kilobyte `size`, and the
  # `createdBy` object a mapping has to project away (LINK-34).
  get attachments/host-with-attachments.json "/api/v1/entities/$HOST"

  # The detach the platform does not use, recorded so that whoever brings
  # deleteAttachment back does not have to measure it again — and to establish
  # whether it moves `updateDate`.
  sleep 2
  ATTACHMENT_ID=$(python3 -c "import json; print([a['id'] for a in json.load(open('$OUT/attachments/host-with-attachments.json'))['attachments'] if a['storageId'] == '$FIRST'][0])")
  code=$(curl -sS -X DELETE -H "Authorization: Bearer $TOKEN" -w '%{http_code}' \
      -o "$OUT/attachments/detach-204.json" \
      "$BASE/api/v1/entities/$HOST/attributes/attachments/$ATTACHMENT_ID")
  manifest "$OUT/attachments/detach-204.json" DELETE \
      "$BASE/api/v1/entities/$HOST/attributes/attachments/$ATTACHMENT_ID" "$code"
  get attachments/host-after-detach.json "/api/v1/entities/$HOST"

  # An empty list: every attachment is gone, through the same patch.
  attach attachments/attach-empty-clears-200.json

  rm -f "$PROBE"
fi

if [ -n "$WITH_COMMENTS" ]; then
  echo '--- comments ---'

  # Every step that may move the entity's `updateDate` is spaced by more than
  # the second that column resolves to, so "did it move" is answerable by
  # comparing two host reads rather than by trust.
  bare() { # bare <file> <METHOD> <path> — a write with no body
    local file="$OUT/$1" method="$2" path="$3"
    mkdir -p "$(dirname "$file")"
    sleep 1.2
    local code
    code=$(curl -sS -X "$method" -H "Authorization: Bearer $TOKEN" -w '%{http_code}' -o "$file" "$BASE$path")
    manifest "$file" "$method" "$BASE$path" "$code"
  }
  comment() { # comment <file> <path> <json-body> — spaced like every other step
    sleep 1.2
    send "$@"
  }
  newest() { # newest <recording> — the id of the last element of `comments`
    python3 -c "import json; print(json.load(open('$OUT/comments/$1'))['comments'][-1]['id'])"
  }

  send comments/create-host-201.json POST /api/v1/entities \
       '{"name":"probe comments","type":"task","area":"PPTS","priority":"average"}'
  HOST=$(python3 -c "import json; print(json.load(open('$OUT/comments/create-host-201.json'))['number'])")
  sleep 1.2
  get comments/host-before.json "/api/v1/entities/$HOST"

  # Markup sent verbatim: whatever comes back is what the instance stores.
  comment comments/add-200.json PATCH "/api/v1/entities/$HOST" \
          '{"comments":[{"text":"первый\nвторая строка <b>жирный</b> **md** &amp;"}]}'
  get comments/host-after-add.json "/api/v1/entities/$HOST"
  FIRST=$(newest add-200.json)

  # `author` and `createDate` in the request are ignored.
  comment comments/add-author-and-date-ignored-200.json PATCH "/api/v1/entities/$HOST" \
          '{"comments":[{"text":"второй","author":"someone_else","createDate":"2020-01-01T00:00:00Z"}]}'
  # One element onto an entity holding two: appended, unlike `attachments`.
  comment comments/add-onto-two-appends-200.json PATCH "/api/v1/entities/$HOST" '{"comments":[{"text":"третий"}]}'
  # The same text again: a second comment — there is no identity by content.
  comment comments/add-same-text-again-200.json PATCH "/api/v1/entities/$HOST" '{"comments":[{"text":"третий"}]}'
  # An element naming an existing id through the entity patch: a new comment, not an edit.
  comment comments/add-with-existing-id-creates-200.json PATCH "/api/v1/entities/$HOST" \
          "{\"comments\":[{\"id\":$FIRST,\"text\":\"первый — через id\"}]}"
  # An empty list: nothing is cleared.
  comment comments/add-empty-list-clears-nothing-200.json PATCH "/api/v1/entities/$HOST" '{"comments":[]}'
  # The attribute-level patch the published contract describes as a replacement: appends.
  comment comments/attribute-patch-appends-200.json PATCH "/api/v1/entities/$HOST/attributes/comments" \
          '{"comments":[{"text":"через атрибут"}]}'

  # The read the platform uses, and the listing projection that carries no `comments`.
  get comments/attribute-read-200.json "/api/v1/entities/$HOST/attributes/comments"
  get comments/listing-projection-without-comments.json /api/v1/entities \
      --data-urlencode "query=number = \"$HOST\""

  # The edit the platform does not use (CMT-3), recorded so it need not be measured again.
  sleep 1.2
  get comments/host-before-edit.json "/api/v1/entities/$HOST"
  comment comments/edit-bare-text-400.json PATCH "/api/v1/entities/$HOST/attributes/comments/$FIRST" \
          '{"text":"первый — правка"}'
  comment comments/edit-by-identifier-200.json PATCH "/api/v1/entities/$HOST/attributes/comments/$FIRST" \
          "{\"comments\":[{\"id\":$FIRST,\"text\":\"первый — правка\"}]}"
  get comments/host-after-edit.json "/api/v1/entities/$HOST"

  # The delete the platform does not use either — and whether it moves `updateDate`.
  sleep 1.2
  bare comments/delete-by-identifier-204.json DELETE "/api/v1/entities/$HOST/attributes/comments/$FIRST"
  sleep 1.2
  get comments/host-after-delete.json "/api/v1/entities/$HOST"
fi

# ------------------------------------------------------------------ relations
#
# It mutates the instance: it creates entities in two areas and links,
# repeats, appends and unlinks them. What it is for are the properties the
# link write path depends on, none of which follows from the published
# contract — `VmUpdateEntity` declares neither `relations` nor `children` as
# anything a patch may carry in this form:
#
# - the subresource GET answers the array WRAPPED UNDER ITS OWN KEY, for both
#   fields: `currentLinks` reads `body.path(nativeField)`, and against a bare
#   array the list would come back empty — nothing would ever be filtered and
#   nothing would ever be removed, without a single refusal;
# - the `{add, remove}` wrapper is refused in both of its forms, and the
#   top-level list is the one shape taken;
# - the type rides INSIDE each element of `relations` and is mandatory: absent
#   or unknown, the whole patch is refused;
# - a repeat of an existing process link is refused together with the whole
#   patch, and a repeat of an existing child is not;
# - a list is APPENDED, never merged, and an empty one clears nothing while
#   still moving `updateDate`;
# - an element leaves only by DELETE …/attributes/{field}/{address}: a process
#   link by its `relationId`, a child by the target's own number;
# - whether a removal moves `updateDate` — measured for both fields, and they
#   DIFFER;
# - the inverse link the system writes onto the other entity, and whether that
#   write moves the other entity's `updateDate`.
#
# Every step whose question is "did `updateDate` move" is spaced by more than
# the second that column resolves to, so the answer is read off two recordings
# rather than trusted.
if [ -n "$WITH_RELATIONS" ]; then
  echo '--- relations ---'

  mkentity() { # mkentity <file> <name> <type> <area> — prints the number, and
    # only the number: the progress line `manifest` writes goes to the terminal
    # rather than into the caller's command substitution.
    send "$1" POST /api/v1/entities \
         "{\"name\":\"$2\",\"type\":\"$3\",\"area\":\"$4\",\"priority\":\"average\"}" >&2
    python3 -c "import json; print(json.load(open('$OUT/$1'))['number'])"
  }
  patch() { # patch <file> <entity> <json-body> — spaced, since it may move updateDate
    sleep 1.2
    send "$1" PATCH "/api/v1/entities/$2" "$3"
  }
  unlink() { # unlink <file> <entity> <field> <address>
    local file="$OUT/$1"
    mkdir -p "$(dirname "$file")"
    sleep 1.2
    local code
    code=$(curl -sS -X DELETE -H "Authorization: Bearer $TOKEN" -w '%{http_code}' -o "$file" \
        "$BASE/api/v1/entities/$2/attributes/$3/$4")
    manifest "$file" DELETE "$BASE/api/v1/entities/$2/attributes/$3/$4" "$code"
  }

  # --- process links, on the type that carries them in this instance --------
  HOST=$(mkentity relations/create-host-201.json 'probe relations host' monoBug MONOREPO)
  TARGET=$(mkentity relations/create-target-201.json 'probe relations target' monoBug MONOREPO)
  OTHER=$(mkentity relations/create-second-target-201.json 'probe relations second target' monoBug MONOREPO)

  # THE reading this whole path rests on: wrapped under the field's own key.
  get relations/attribute-read-empty-200.json "/api/v1/entities/$HOST/attributes/relations"

  # The delta of D117, in both of the forms it could be written: refused, and
  # refused in Spring's own envelope rather than this system's `{message}` one.
  patch relations/wrapper-add-remove-objects-400.json "$HOST" \
        "{\"relations\":{\"add\":[{\"type\":\"relatedTo\",\"entity\":\"$TARGET\"}],\"remove\":[]}}"
  patch relations/wrapper-add-remove-ids-400.json "$HOST" \
        "{\"relations\":{\"add\":[\"$TARGET\"],\"remove\":[]}}"

  # The type, which the canon does not hold and the flow's write expression
  # supplies: mandatory, and checked against the instance's own catalogue.
  patch relations/element-without-type-400.json "$HOST" \
        "{\"relations\":[{\"entity\":\"$TARGET\"}]}"
  patch relations/unknown-type-400.json "$HOST" \
        "{\"relations\":[{\"type\":\"nosuchtype\",\"entity\":\"$TARGET\"}]}"

  # The one accepted shape, and what both ends hold afterwards.
  get relations/host-before-add.json "/api/v1/entities/$HOST"
  get relations/target-before-add.json "/api/v1/entities/$TARGET"
  patch relations/list-accepted-200.json "$HOST" \
        "{\"relations\":[{\"type\":\"relatedTo\",\"entity\":\"$TARGET\"}]}"
  sleep 1.2
  get relations/attribute-read-after-add-200.json "/api/v1/entities/$HOST/attributes/relations"
  # The inverse the system writes for itself (SFERA-15) — and, beside the two
  # readings above, whether it moved the OTHER entity's change time.
  get relations/mirror-on-target-200.json "/api/v1/entities/$TARGET/attributes/relations"
  get relations/host-after-add.json "/api/v1/entities/$HOST"
  get relations/target-after-add.json "/api/v1/entities/$TARGET"

  # The repeat: refused together with the whole patch, which is why the
  # connector filters what it read instead of sending and coping.
  patch relations/repeat-refused-400.json "$HOST" \
        "{\"relations\":[{\"type\":\"relatedTo\",\"entity\":\"$TARGET\"}]}"
  # And a second, different link: appended to what is held, not replacing it.
  patch relations/append-second-element-200.json "$HOST" \
        "{\"relations\":[{\"type\":\"relatedTo\",\"entity\":\"$OTHER\"}]}"
  get relations/attribute-read-after-append-200.json "/api/v1/entities/$HOST/attributes/relations"

  # An empty list: clears nothing, and still moves `updateDate` — which is why
  # one is never sent.
  patch relations/empty-list-clears-nothing-200.json "$HOST" '{"relations":[]}'
  sleep 1.2
  get relations/host-after-empty-list.json "/api/v1/entities/$HOST"

  # Removal, addressed by the identifier the system assigned, which is the one
  # thing the canonical value does not hold.
  RID=$(python3 -c "
import json
held = json.load(open('$OUT/relations/attribute-read-after-append-200.json'))['relations']
print([r['relationId'] for r in held if r['entity'] == '$TARGET'][0])")
  get relations/host-before-detach.json "/api/v1/entities/$HOST"
  get relations/target-before-detach.json "/api/v1/entities/$TARGET"
  unlink relations/detach-204.json "$HOST" relations "$RID"
  sleep 1.2
  get relations/host-after-detach.json "/api/v1/entities/$HOST"
  # Both ends, because the removal takes the inverse with it.
  get relations/target-after-detach.json "/api/v1/entities/$TARGET"
  # The same removal again: NOT the absence the connector treats as its
  # postcondition reached, but a refusal — unreachable while the connector
  # removes only what its own read showed, and a race away.
  unlink relations/detach-again-400.json "$HOST" relations "$RID"

  # A field name this type does not have — the one value on that path written
  # by hand in a flow's document, and so the one that can be wrong.
  get relations/unknown-attribute-name-400.json "/api/v1/entities/$HOST/attributes/nosuchfield"

  # --- symmetry, which decides what the OTHER record reads back ------------
  # The catalogue declares each type's inverse; these two recordings are what
  # the flow actually meets. `duplicates` is its own inverse, so both records
  # read the link back; `blocks` is not, and the other end holds `isBlockedBy`.
  get relations/relation-type-catalogue.json /api/v1/entity-relation-types
  DUPA=$(mkentity relations/create-duplicate-a-201.json 'probe duplicates a' monoBug MONOREPO)
  DUPB=$(mkentity relations/create-duplicate-b-201.json 'probe duplicates b' monoBug MONOREPO)
  patch relations/duplicates-add-200.json "$DUPA" \
        "{\"relations\":[{\"type\":\"duplicates\",\"entity\":\"$DUPB\"}]}"
  get relations/duplicates-symmetric-inverse-200.json "/api/v1/entities/$DUPB/attributes/relations"
  BLKA=$(mkentity relations/create-directed-a-201.json 'probe blocks a' monoBug MONOREPO)
  BLKB=$(mkentity relations/create-directed-b-201.json 'probe blocks b' monoBug MONOREPO)
  patch relations/directed-add-200.json "$BLKA" \
        "{\"relations\":[{\"type\":\"blocks\",\"entity\":\"$BLKB\"}]}"
  get relations/directed-inverse-is-another-type-200.json "/api/v1/entities/$BLKB/attributes/relations"

  # --- children: the same field kind, a different element shape ------------
  # `monoBug` declares no child types in this instance, so the hierarchy is
  # recorded on the type that does.
  PARENT=$(mkentity relations/create-parent-201.json 'probe children parent' task PPTS)
  KID=$(mkentity relations/create-child-201.json 'probe children kid' subtask PPTS)
  get relations/children-attribute-read-empty-200.json "/api/v1/entities/$PARENT/attributes/children"
  patch relations/children-wrapper-400.json "$PARENT" \
        "{\"children\":{\"add\":[\"$KID\"],\"remove\":[]}}"
  # A bare identifier rather than an object: what a child element IS here, and
  # so what its removal is addressed by.
  patch relations/children-list-accepted-200.json "$PARENT" "{\"children\":[\"$KID\"]}"
  get relations/children-attribute-read-after-add-200.json "/api/v1/entities/$PARENT/attributes/children"
  # Tolerated where the same repeat on `relations` is refused. The connector
  # filters for both fields and must not build on the difference.
  patch relations/children-repeat-tolerated-200.json "$PARENT" "{\"children\":[\"$KID\"]}"
  get relations/parent-before-detach.json "/api/v1/entities/$PARENT"
  unlink relations/children-detach-204.json "$PARENT" children "$KID"
  sleep 1.2
  get relations/parent-after-detach.json "/api/v1/entities/$PARENT"
  unlink relations/children-detach-again-400.json "$PARENT" children "$KID"
fi
