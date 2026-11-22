#!/usr/bin/env bash
#
# Re-records the fixtures in this directory from a real Azure DevOps Server
# collection.
#
#   export MS_TFS_COLLECTION_URL=http://…/DefaultCollection
#   export MS_TFS_PAT=…                       # never committed, never written to a file
#   export MS_TFS_LIVE_TEAM_PROJECT=Contoso
#   export MS_TFS_ORPHANED_WORK_ITEM=1234      # optional: an item whose project was deleted
#   export MS_TFS_SCRUB_SALT=…                 # optional: stable pseudonyms across re-records
#   export MS_TFS_COMMENTED_WORK_ITEM=1696     # optional: an item carrying comments
#   ./record.sh
#   ./record.sh --comments-only                # the comment reads alone, every other recording kept
#   ./record.sh --comments-only --comment-writes  # also adds, edits and deletes comments on that item
#
# It only ever reads — except under --comment-writes, which adds, edits and
# deletes comments on MS_TFS_COMMENTED_WORK_ITEM and on nothing else, and is
# meant for an item its owner has given over to probing. Creation and update against somebody else's collection
# leave records in it, so the write path stays proved on the bytes the connector
# sends and nothing here mutates anything (TFS-17.3).
#
# The credential is read from the environment — the same two variables
# MsTfsSettings reads at runtime (D90/D91) — and is given to curl as the
# *password* of an empty user name, because that is the one scheme a PAT is
# accepted under: the collection offers Bearer, Basic and NTLM, and only Basic
# with an empty user name lets a PAT through.
#
# It is written on curl's **stdin**, never into its arguments. A process's
# arguments are world-readable through /proc/<pid>/cmdline and are shown by ps
# for as long as the request runs, so `curl -u ":$PAT"` would publish the token
# to every user of the host — a channel neither the file nor the commit rule
# covers (D90/D91). Nothing here writes it to a file either.
#
# Every stored file passes through ./scrub.py first — responses and the request
# bodies stored beside them alike: the collection carries real people, and the
# replacement preserves the shape of what it replaces (D-T23). The manifest
# therefore records the SHA-256 of the file **as stored**, not of what the
# server sent — see README.md.
set -euo pipefail

COMMENTS_ONLY=
COMMENT_WRITES=
for arg in "$@"; do
  case "$arg" in
    --comments-only) COMMENTS_ONLY=yes ;;
    --comment-writes) COMMENT_WRITES=yes ;;
    *) echo "unknown argument: $arg" >&2; exit 2 ;;
  esac
done

COLLECTION=${MS_TFS_COLLECTION_URL:?set MS_TFS_COLLECTION_URL}
COLLECTION=${COLLECTION%/}
PAT=${MS_TFS_PAT:?set MS_TFS_PAT}
if [ -n "$COMMENTS_ONLY" ]; then
  PROJECT=
else
  PROJECT=${MS_TFS_LIVE_TEAM_PROJECT:?set MS_TFS_LIVE_TEAM_PROJECT to the team project this run may read}
fi
COMMENTED=${MS_TFS_COMMENTED_WORK_ITEM:-}
ORPHANED=${MS_TFS_ORPHANED_WORK_ITEM:-}

OUT="$(cd "$(dirname "$0")" && pwd)"
MANIFEST="$OUT/manifest.jsonl"
# Written beside the real one and moved into place only by a run that reached
# the end. Truncating the manifest up front and appending as it went left a run
# that died midway — and `set -e` means any of them can — with fresh responses
# on disk and a manifest naming only the ones recorded before the failure: a set
# quietly smaller than itself.
export MANIFEST_PARTIAL="$MANIFEST.partial"
export MS_TFS_COLLECTION_URL="$COLLECTION"
: > "$MANIFEST_PARTIAL"
# A partial run keeps the lines of everything it does not re-take — re-taking
# them would rewrite every pseudonym in the set under a fresh salt for nothing.
if [ -f "$MANIFEST" ]; then
  if [ -n "$COMMENTS_ONLY" ]; then
    grep -v '"file": "comments/' "$MANIFEST" >> "$MANIFEST_PARTIAL" || true
    [ -n "$COMMENT_WRITES" ] || grep '"file": "comments/write/' "$MANIFEST" >> "$MANIFEST_PARTIAL" || true
  elif [ -z "${MS_TFS_COMMENTED_WORK_ITEM:-}" ]; then
    grep '"file": "comments/' "$MANIFEST" >> "$MANIFEST_PARTIAL" || true
  fi
fi

# The api-version this connector pins on every request (MsTfsWire.API_VERSION).
V=5.0
# The page size the connector asks a listing for, so the recorded listing is the
# one it actually sends rather than the whole collection (D-T23).
TOP=26

finish() {
  local status=$?
  if [ "$status" -ne 0 ]; then
    rm -f "$MANIFEST_PARTIAL"
    echo "run failed (exit $status) — manifest.jsonl left as it was; responses already"\
         "rewritten on disk now disagree with it, and MsTfsRecordedFixtureTest says so" >&2
    return
  fi
  python3 - "$MANIFEST_PARTIAL" <<'SORT'
import json, sys
path = sys.argv[1]
lines = sorted((json.loads(l) for l in open(path, encoding='utf-8')), key=lambda l: l['file'])
with open(path, 'w', encoding='utf-8') as out:
    for line in lines:
        out.write(json.dumps(line, ensure_ascii=False) + "\n")
SORT
  mv -f "$MANIFEST_PARTIAL" "$MANIFEST"
}
trap finish EXIT

manifest() { # manifest <file> <method> <url> <status> [request-body]
  python3 - "$@" <<'PY'
import hashlib, json, os, sys
path, method, url, status = sys.argv[1:5]
body = sys.argv[5] if len(sys.argv) > 5 else None
raw = open(path, 'rb').read()
line = {"file": path.split('/recorded/')[1], "method": method,
        "url": url.replace(os.environ['MS_TFS_COLLECTION_URL'], '{collectionUrl}'),
        "status": int(status), "bytes": len(raw),
        "sha256": hashlib.sha256(raw).hexdigest()}
if body:
    line["requestBody"] = json.loads(body)
with open(os.environ['MANIFEST_PARTIAL'], 'a', encoding='utf-8') as out:
    out.write(json.dumps(line, ensure_ascii=False) + "\n")
print('%3s  %s  (%d bytes)' % (status, line["file"], len(raw)))
PY
}

# curl, with a secret it reads off stdin instead of carrying in its argv. The
# `printf` is a shell builtin, so the secret is not an argument of any process.
authenticated() { # authenticated <secret> [curl args…]
  local secret="$1"; shift
  printf 'user = ":%s"\n' "$secret" | curl -sS -K - "$@"
}

scrubbed() { # scrubbed — filters stdin to stdout
  python3 "$OUT/scrub.py"
}

store() { # store <file> <method> <url> <status> [request-body] — scrubs, then records
  local file="$1"
  # Through a temporary and into place, never straight onto the target: `>` here
  # would create and truncate the fixture before python had produced a byte, so
  # a filter that died mid-run would leave an empty file behind and `set -e`
  # would stop with the manifest already truncated.
  scrubbed < "$file.raw" > "$file.scrubbed"
  mv -f "$file.scrubbed" "$file"
  rm -f "$file.raw"
  manifest "$@"
}

get() { # get <file> <url> [curl args…]
  local file="$OUT/$1"; shift
  local url="$1"; shift
  mkdir -p "$(dirname "$file")"
  local code
  code=$(authenticated "$PAT" -H 'Accept: application/json' \
      -w '%{http_code}' -o "$file.raw" "$url" "$@")
  store "$file" GET "$url" "$code"
}

post() { # post <file> <url> <json-body>
  local file="$OUT/$1" url="$2" body="$3"
  mkdir -p "$(dirname "$file")"
  local code
  code=$(authenticated "$PAT" -X POST -H 'Content-Type: application/json' \
      -H 'Accept: application/json' -d "$body" -w '%{http_code}' -o "$file.raw" "$url")
  # The request is sent as it was built and *stored* through the same filter as
  # the response it produced: a WIQL predicate names whatever it selects on, and
  # a predicate naming a person would otherwise reach the set unscrubbed — in
  # the file beside the answer and in the manifest's requestBody both.
  local stored
  stored=$(printf '%s' "$body" | scrubbed)
  printf '%s\n' "$stored" > "${file%.json}.request.json"
  store "$file" POST "$url" "$code" "$stored"
}

wiql() { # wiql <file> <where> — one WIQL query in the shape MsTfsConnector sends
  local file="$1" where="$2"
  local query="SELECT [System.Id] FROM WorkItems WHERE $where"
  query="$query ORDER BY [System.ChangedDate] ASC, [System.Id] ASC"
  post "$file" \
      "$COLLECTION/$(urlencode "$PROJECT")/_apis/wit/wiql?api-version=$V&timePrecision=true&%24top=$TOP" \
      "$(python3 -c 'import json,sys; print(json.dumps({"query": sys.argv[1]}))' "$query")"
}

urlencode() {
  python3 -c 'import sys,urllib.parse; print(urllib.parse.quote(sys.argv[1], safe=""))' "$1"
}

ids_of() { # ids_of <recorded wiql answer> [count]
  python3 -c '
import json, sys
answer = json.load(open(sys.argv[1], encoding="utf-8"))
ids = [str(r["id"]) for r in answer.get("workItems", [])]
print(json.dumps([int(i) for i in ids[: int(sys.argv[2])]]))' "$1" "${2:-200}"
}

if [ -n "$COMMENTED" ]; then
  echo "--- comments of work item $COMMENTED (comment-transfer) ---"
  # The item as the batch read sees it: `System.CommentCount` is the free signal
  # the poll cycle reads, and `System.History` carries the newest comment's text.
  get comments/work-item.json "$COLLECTION/_apis/wit/workitems/$COMMENTED?api-version=$V"
  # A comment is a revision: CommentCount, History, Rev and ChangedDate move together.
  get comments/updates.json "$COLLECTION/_apis/wit/workitems/$COMMENTED/updates?api-version=$V"
  CPROJECT=$(python3 -c 'import json,sys; print(json.load(open(sys.argv[1], encoding="utf-8"))["fields"]["System.TeamProject"])' "$OUT/comments/work-item.json")
  CBASE="$COLLECTION/$(urlencode "$CPROJECT")/_apis/wit/workItems/$COMMENTED/comments"
  # The resource this connector would use: ids, version, createdBy, HTML text, newest first.
  get comments/list-6.0-preview.3.json "$CBASE?api-version=6.0-preview.3"
  get comments/list-order-asc.json "$CBASE?api-version=6.0-preview.3&order=asc"
  get comments/list-page-1.json "$CBASE?api-version=6.0-preview.3&%24top=1"
  TOKEN=$(python3 -c 'import json,sys,urllib.parse; print(urllib.parse.quote(json.load(open(sys.argv[1], encoding="utf-8"))["continuationToken"], safe=""))' "$OUT/comments/list-page-1.json")
  get comments/list-page-2.json "$CBASE?api-version=6.0-preview.3&%24top=1&continuationToken=$TOKEN"
  # The older, revision-addressed resource: no stable comment id, only a revision number.
  get comments/list-revision-based-5.0-preview.2.json "$CBASE?api-version=5.0-preview.2"
  # The version the rest of the connector pins is refused here: the resource is preview-only.
  get comments/list-api-version-5.0-400.json "$CBASE?api-version=$V"
  # Without the team project in the path the resource does not exist.
  get comments/list-without-project-404.txt \
      "$COLLECTION/_apis/wit/workItems/$COMMENTED/comments?api-version=6.0-preview.3"

  if [ -n "$COMMENT_WRITES" ]; then
    echo "--- comment writes on work item $COMMENTED ---"
    send() { # send <file> <METHOD> <url> [json-body]
      local file="$OUT/$1" method="$2" url="$3" body="${4:-}"
      mkdir -p "$(dirname "$file")"
      sleep 1.2
      local code stored=
      if [ -n "$body" ]; then
        code=$(authenticated "$PAT" -X "$method" -H 'Content-Type: application/json' \
            -H 'Accept: application/json' -d "$body" -w '%{http_code}' -o "$file.raw" "$url")
        stored=$(printf '%s' "$body" | scrubbed)
        printf '%s\n' "$stored" > "${file%.json}.request.json"
      else
        code=$(authenticated "$PAT" -X "$method" -H 'Accept: application/json' \
            -w '%{http_code}' -o "$file.raw" "$url")
      fi
      if [ -n "$stored" ]; then
        store "$file" "$method" "$url" "$code" "$stored"
      else
        store "$file" "$method" "$url" "$code"
      fi
    }
    counters() { # counters <file> — the item's revision, comment count and change time
      get "$1" "$COLLECTION/_apis/wit/workitems/$COMMENTED?api-version=$V&fields=System.Rev,System.CommentCount,System.ChangedDate,System.History"
    }
    CV="api-version=6.0-preview.3"
    counters comments/write/item-before.json
    send comments/write/add-200.json POST "$CBASE?$CV" '{"text":"<div>probe comment-transfer</div>"}'
    ADDED=$(python3 -c 'import json,sys; print(json.load(open(sys.argv[1], encoding="utf-8"))["id"])' "$OUT/comments/write/add-200.json")
    counters comments/write/item-after-add.json
    # No identity by content: the same text is a second comment.
    send comments/write/add-same-text-again-200.json POST "$CBASE?$CV" '{"text":"<div>probe comment-transfer</div>"}'
    AGAIN=$(python3 -c 'import json,sys; print(json.load(open(sys.argv[1], encoding="utf-8"))["id"])' "$OUT/comments/write/add-same-text-again-200.json")
    # Plain text is read as HTML: everything from an unescaped `<` on is swallowed.
    send comments/write/add-plain-text-read-as-html-200.json POST "$CBASE?$CV" '{"text":"line1\nline2 a<b & c"}'
    # The author and the time are the caller's and now, whatever the request says.
    send comments/write/add-author-and-date-ignored-200.json POST "$CBASE?$CV" \
         '{"text":"<div>author probe</div>","createdBy":{"displayName":"someone_else"},"createdDate":"2020-01-01T00:00:00Z"}'
    # The revision-addressed resource takes no writes at all.
    send comments/write/add-revision-based-405.json POST "$CBASE?api-version=5.0-preview.2" '{"text":"x"}'
    counters comments/write/item-before-edit.json
    send comments/write/edit-200.json PATCH "$CBASE/$ADDED?$CV" '{"text":"<div>probe edited</div>"}'
    counters comments/write/item-after-edit.json
    send comments/write/delete-204.json DELETE "$CBASE/$AGAIN?$CV"
    counters comments/write/item-after-delete.json
    get comments/write/list-include-deleted.json "$CBASE?$CV&order=asc&includeDeleted=true"
  fi
fi
if [ -n "$COMMENTS_ONLY" ]; then
  : "${COMMENTED:?--comments-only needs MS_TFS_COMMENTED_WORK_ITEM}"
  echo
  if [ -n "$COMMENT_WRITES" ]; then
    echo "done — comments added, edited and deleted on work item $COMMENTED and nowhere else."
  else
    echo 'done — comment reads only; nothing in the collection was changed.'
  fi
  exit 0
fi

echo '--- the access check: what the collection says about the caller it authenticated ---'
get access/connection-data.json "$COLLECTION/_apis/connectionData?api-version=$V"

echo '--- listing: the selection predicate is what narrows it, not the request path (D-T19) ---'
PROJECT_LITERAL=$(python3 -c "print(\"'\" + \"$PROJECT\".replace(\"'\", \"''\") + \"'\")")
wiql listing/wiql-with-project-predicate.json \
     "[System.TeamProject] = $PROJECT_LITERAL AND [System.ChangedDate] >= '1970-01-01T00:00:00Z'"
wiql listing/wiql-without-project-predicate.json \
     "[System.ChangedDate] >= '1970-01-01T00:00:00Z'"

echo '--- what those two pages actually selected, by team project ---'
post listing/batch-team-projects-with-predicate.json \
     "$COLLECTION/_apis/wit/workitemsbatch?api-version=$V" \
     "{\"ids\":$(ids_of "$OUT/listing/wiql-with-project-predicate.json" "$TOP"),\"fields\":[\"System.Id\",\"System.TeamProject\"]}"
post listing/batch-team-projects-without-predicate.json \
     "$COLLECTION/_apis/wit/workitemsbatch?api-version=$V" \
     "{\"ids\":$(ids_of "$OUT/listing/wiql-without-project-predicate.json" "$TOP"),\"fields\":[\"System.Id\",\"System.TeamProject\"]}"

echo '--- the page read whole, in the shape listChanged hydrates it ---'
post entity/batch-expand-relations.json \
     "$COLLECTION/_apis/wit/workitemsbatch?api-version=$V" \
     "{\"ids\":$(ids_of "$OUT/listing/wiql-with-project-predicate.json" "$TOP"),\"\$expand\":\"relations\",\"errorPolicy\":\"omit\"}"

# One work item that carries relations, so the recorded relation URL is a real
# one — its project-GUID segment is the whole point (D-T20).
LINKED=$(python3 -c '
import json, sys
page = json.load(open(sys.argv[1], encoding="utf-8"))
items = page.get("value", [])
linked = [i for i in items if i.get("relations")]
print((linked or items)[0]["id"] if items else "")' "$OUT/entity/batch-expand-relations.json")
: "${LINKED:?the recorded page came back empty; point MS_TFS_LIVE_TEAM_PROJECT at a project holding work items}"

echo "--- a single work item ($LINKED), read as get reads it ---"
get entity/work-item-expand-relations.json \
    "$COLLECTION/_apis/wit/workitems/$LINKED?api-version=$V&%24expand=relations"

echo '--- revision history, and one revision as full state ---'
get history/revisions.json \
    "$COLLECTION/_apis/wit/workitems/$LINKED/revisions?api-version=$V&%24top=200&%24skip=0"
get history/revision-first.json \
    "$COLLECTION/_apis/wit/workitems/$LINKED/revisions/1?api-version=$V&%24expand=relations"
get history/revision-absent-404.json \
    "$COLLECTION/_apis/wit/workitems/$LINKED/revisions/999999?api-version=$V&%24expand=relations"

echo '--- the refusals, which is where the classification lives ---'
get errors/work-item-not-found-404.json \
    "$COLLECTION/_apis/wit/workitems/2147483000?api-version=$V&%24expand=relations"
# The endpoint here is the field catalogue, which this connector no longer calls
# — kept because the ceiling belongs to the collection rather than to any one
# endpoint, and because the recorded refusal is what the classifier is proved
# against. Any path would do; changing it would invalidate the recording for no
# gain.
get errors/api-version-above-ceiling-400.json \
    "$COLLECTION/_apis/wit/fields?api-version=7.2-preview.2"

if [ -n "$ORPHANED" ]; then
  echo "--- a work item that lists and batches but refuses a single read ($ORPHANED) ---"
  get errors/project-not-found-404.json \
      "$COLLECTION/_apis/wit/workitems/$ORPHANED?api-version=$V&%24expand=relations"
else
  echo 'MS_TFS_ORPHANED_WORK_ITEM unset — errors/project-not-found-404.json kept as recorded.'
  if [ -f "$OUT/errors/project-not-found-404.json" ]; then
    manifest "$OUT/errors/project-not-found-404.json" GET \
        "$COLLECTION/_apis/wit/workitems/{orphaned}?api-version=$V&\$expand=relations" 404
  fi
fi

echo '--- the two refusals of a credential, which are not the same refusal ---'
mkdir -p "$OUT/errors"
# No Authorization header at all: the request the server reads as anonymous.
# This is the one that carries TF400813 — the marker MsTfsFailures used to read
# as "no such work item" (D-T17).
#
# It has two bodies, and which one arrives is content negotiation: asked for
# JSON, the server answers the same error envelope every other refusal uses;
# asked for nothing in particular, it answers a 20 KB HTML sign-in page. Both
# are recorded, because the second is what a deployment sees the moment
# anything between it and TFS drops the Accept header, and both carry TF400813.
#
# Taken from the endpoint `checkAccess` asks (CONN-22): that is the one request
# whose refusal the platform reads before it will activate a flow, so the sample
# the contract suite is handed has to come from there. Until this script is run
# again against a live collection, the committed bodies are the ones taken from
# the field catalogue, and the module README says so.
code=$(curl -sS -H 'Accept: application/json' -w '%{http_code}' \
    -o "$OUT/errors/unauthenticated-401.json.raw" "$COLLECTION/_apis/connectionData?api-version=$V")
store "$OUT/errors/unauthenticated-401.json" GET "$COLLECTION/_apis/connectionData?api-version=$V" "$code"

code=$(curl -sS -w '%{http_code}' \
    -o "$OUT/errors/unauthenticated-401-sign-in-page.html.raw" "$COLLECTION/_apis/connectionData?api-version=$V")
store "$OUT/errors/unauthenticated-401-sign-in-page.html" GET \
    "$COLLECTION/_apis/connectionData?api-version=$V" "$code"

# A token of the right shape that the server parsed and rejected — what an
# expired or revoked PAT looks like. Generated here, never a real one, and the
# answer is an empty body: nothing in it says "authentication", which is why
# this one was already classified correctly and the anonymous one was not.
REJECTED=$(python3 -c 'import base64,os; print(base64.b32encode(os.urandom(32)).decode().rstrip("=")[:52].lower())')
code=$(authenticated "$REJECTED" -H 'Accept: application/json' -w '%{http_code}' \
    -o "$OUT/errors/rejected-credential-401.json.raw" "$COLLECTION/_apis/connectionData?api-version=$V")
store "$OUT/errors/rejected-credential-401.json" GET \
    "$COLLECTION/_apis/connectionData?api-version=$V" "$code"

echo
echo 'done — reads only; nothing in the collection was changed.'
