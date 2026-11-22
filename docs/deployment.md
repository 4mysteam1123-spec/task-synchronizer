# Deployment

How Task Syncronizer is installed and operated. Requirement ids in parentheses
refer to [sync-platform-requirements-v2.0.md](sync-platform-requirements-v2.0.md).

## What you deploy

One artifact: `app/build/libs/app.jar`, started with `java -jar app.jar` (N6).
The scheduler is embedded in that process — there is no orchestrator, worker,
or workflow engine to install alongside it (D33), and the build produces
exactly one jar so there is nothing to choose between.

Everything runs on premises (N1). Nothing in the stack requires a managed
cloud service, and every dependency is under an OSI-approved open source
license (N4), enforced on each build by `./gradlew checkLicense` against
[config/allowed-licenses.json](../config/allowed-licenses.json).

## What it needs

| Component | Required | Notes |
|---|---|---|
| PostgreSQL | yes | All platform state: `flow`, `entity_pair`, `scheduled_tasks`. Version 16 is what CI tests against. |
| JDK | 21 | The jar targets JDK 21 (N5); modules are Java-only, checked by `./gradlew checkJavaOnlyModule`. |
| Writable temp space | only for attachments | A node carrying attachments spills each one to its own disk for the length of one transfer and deletes it afterwards — including after a refusal (`LINK-29`). Size it as *the attachment size limit × how many attachment jobs this node runs at once*, and where no limit is declared there is nothing to size it against: see below. Nothing is stored beyond one transfer, and no object storage is part of this deployment (D144). |

Schema migrations run automatically at startup (Flyway), so a fresh database
needs no preparation beyond existing and being reachable.

## Configuration

| Property | Default | Meaning |
|---|---|---|
| `spring.datasource.url` | — | JDBC URL. **The orchestration wiring only activates when this is set**: without it the jar boots and exits, which is what makes `java -jar app.jar` usable as a smoke check. |
| `spring.datasource.username` / `.password` | empty | Database credentials. |
| `tasksyncronizer.orchestration.polling-interval` | `10s` | How often this node looks for due flow jobs. Also the upper bound on how long a schedule change made on another node takes to be noticed. |
| `tasksyncronizer.orchestration.threads` | `10` | How many flow jobs this node runs concurrently. |
| `tasksyncronizer.orchestration.heartbeat-interval` | `30s` | How often a node running a flow job stamps that job's row in `scheduled_tasks` as still alive. |
| `tasksyncronizer.orchestration.missed-heartbeats-limit` | `4` | How many heartbeats a job's row may miss before any node treats the execution as dead and runs the job again (at least `4`). Together with the interval above this is **how long a flow stays unpolled after the node running its job dies** — two minutes by default. Nothing else gives such a row back: a node restarted under the same name does not reclaim it, and every surface keeps reporting the flow active and scheduled meanwhile (#86). Running the job again is safe, because a tick re-reads from a watermark written only after a whole tick and the dead node's advisory lock went with its connection. Shorter declares a node dead sooner — too short, and one paused by a long garbage collection has its job run a second time while it is still running, which the flow's advisory lock turns into a skipped cycle rather than a double write. |
| `tasksyncronizer.activation.initial-load-interval` | `PT1M` | How often each activated flow runs one bounded batch of its backfill (D36). A deployment-level throughput knob, not analyst-facing configuration: no flow-config section declares it, because how often a backfill takes the flow's advisory lock is a question about *these* nodes. Every interval a flow's own document *does* declare is read from there instead — see `deferredWork.sweepInterval`. |
| `tasksyncronizer.initial-load.records` | `500` | The most records one backfill batch reads before giving the flow's advisory lock back (D34). Lower it for a flow whose external system is fragile; the load simply takes more batches, each resuming from the committed cursor. One number for every flow these nodes serve. **The bound is checked between the connector's pages, never inside one** — a batch does not abandon a page it has read — so a value below the connector's page size bounds nothing: the TFS connector pages by 100, and with `records: 5` one batch reads and creates up to 100 (run `E2E-20260929-1`, `C-07`). The batch summary then reads «spent 5 of its 5-record batch budget … 23 record(s) read». |
| `tasksyncronizer.initial-load.time` | `PT2M` | The longest one backfill batch keeps a flow's advisory lock, checked between pages — a batch never abandons a page it has already read. |
| `tasksyncronizer.initial-load.revisions` | `200` | The most revisions one entity's per-revision replay applies inside a batch before yielding (D84, D86); the pair stays `PENDING` and a later batch's resume pass finishes it. Part of the same budget as the two above rather than a setting of its own: a replay bounded more loosely than its batch would hold the lock past the batch's deadline. A value below `1` in any of the three stops the node at startup, because a batch that reads or applies nothing never finishes a load and would say so to nobody. |
| `tasksyncronizer.activation.poll-merge-interval` | `PT1M` | How often each activated flow runs one bounded steady-state poll cycle (D60, CD-13). A deployment knob for the same reason as the backfill interval above and set beside it: how often a job takes a flow's advisory lock is a question about *these* nodes. Fixed — the engine does not adapt it to observed load in v1, and this capability's flow-config section refuses a `pollInterval` key **by name**, so a document carrying one is rejected at save time rather than accepted and ignored. Set it from the strictest propagation target among the flows these nodes serve (see `propagationLag.target`). |
| `tasksyncronizer.activation.reconciliation-interval` | `PT24H` | How often each flow **that declares the transfer of deletions** reconciles its sides against its pairs (D22, DEL-6). A deployment knob for the same reason as the two above it, and the one whose consequence is worth reading twice — see *Reconciliation, and the asymmetry it creates* below. A flow that does not declare the transfer is not scheduled for it at all and pays nothing. |
| `tasksyncronizer.deletions.reads` | `500` | The most identifiers one reconciliation tick reads, shared out between the `(selection, side)` pairs it reconciles. It bounds the enumeration and the addressed reads that confirm candidates alike, because both are reads of an external system made under the flow's advisory lock. Lower it for a flow whose external system is fragile; the pass simply takes more ticks to read a side through, and concludes nothing until it has (DEL-12.1). |
| `tasksyncronizer.deletions.time` | `PT2M` | The longest one reconciliation tick keeps a flow's advisory lock, checked between pages — a tick never abandons a page it has already read. |
| `tasksyncronizer.deletions.tombstone-retention` | `P30D` | How long a pair whose record is gone from both sides stays queryable before its row is cleaned up (D23). A window of **recognizability**, not a depth of history: while the tombstone stands a record that comes back is recognized as a restoration, and once the row is gone the ordinary creation path makes a second counterpart for it, silently (F17, F13). Cleaning the row up also removes that pair's `sync_incident` rows, by the cascade `V18` declares. |
| `tasksyncronizer.activation.attachment-interval` | `PT5M` | How often each flow **that declares the transfer of attachments** looks for bytes to carry (LINK-31). A deployment knob for the same reason as the three above it. A flow that does not declare the transfer is not scheduled for it at all and pays neither the lock nor a read. |
| `tasksyncronizer.attachments.max-size-bytes` | `-1` | The largest single attachment this deployment will spill onto its own disk. **Negative means no limit, and that is the default**: nothing is cut off by size at all, and this node is bounded by the largest file anybody attaches rather than by the tick's budget (LINK-30.7). A finite default would be a number the platform invented. |
| `tasksyncronizer.attachments.budget-count` | `50` | How many attachments one tick of the attachment job **begins**. |
| `tasksyncronizer.attachments.budget-bytes` | `536870912` | How many bytes one tick moves before stopping **between** two attachments. Never inside one: a transfer cut off half way would make an attachment larger than the budget impossible to carry ever (LINK-9.7). |
| `tasksyncronizer.activation.comment-interval` | `PT5M` | How often each flow **that declares the transfer of comments** looks for comments to carry (CMT-4). A deployment knob for the same reason as the attachment interval above: a look is an external call per pair-side, so this answers how hard these nodes read somebody's systems. A flow that does not declare the transfer is not scheduled for it at all and pays neither the lock nor a read. |
| `tasksyncronizer.comments.pair-sides` | `50` | How many pair-sides one tick of the comment job looks at — each look is an external call, two on TFS. It spreads the first pass after a flow turns the transfer on over ticks; it does not make that pass cheaper (CMT-7). |
| `tasksyncronizer.comments.writes` | `200` | How many comments one tick writes, checked between comments; the rest continue on the next tick (CMT-8.2). |
| `tasksyncronizer.comments.time-zone` | `UTC` | The zone an attribution header renders its time in, named in the text itself (CMT-5). A property of the organization these nodes serve, not of a document; changing it affects future copies only. See *Comments* below. |
| `tasksyncronizer.admin-api.enabled` | `false` | Whether the flow-admin HTTP surface comes up (D125). **Off by default, and the port opens only when this is `true` *and* `spring.datasource.url` is set** — upgrading the service must not open a network port by itself, and `java -jar app.jar` has to stay a smoke check (N6). |
| `tasksyncronizer.admin-api.username` | — | The surface's single account. No default; roles do not exist, because there is nobody to tell apart yet. |
| `tasksyncronizer.admin-api.password-hash` | — | That account's password **as a hash carrying its algorithm prefix**, e.g. `{bcrypt}$2a$10$…`. No default. |
| `tasksyncronizer.public-api.enabled` | `false` | Whether the public API group comes up — reads for other services under `/api/public/v1/…` (PUB-1). Off by default for the same reason as the surface above (D125), and like it opens the port only with `spring.datasource.url` set. **Its paths answer without authentication in every combination of surfaces** (D148), so this is the setting that exposes which record of one system is paired with which of the other. See *The public API group* below. |
| `tasksyncronizer.field-catalog.directory` | — | Where this deployment keeps its field catalogs (FLD-1) — the lists of native field names the configuration editor offers. **Optional, and its absence is a normal state**: a deployment that does not set it behaves exactly as it did before the capability. Nothing else reads it: a declared directory does not open a port, and an unreadable file stops nothing. See *Editor hints* below. |
| `server.port` | `8080` | Where the surface listens, when it is enabled at all. |

**With the flow-admin surface or the console enabled and either credential
unset, the service refuses to start** (D128) and names which one is missing.
That is deliberate: coming up with a known password is the very defect the
surface is disabled by default to avoid. A deployment that enables **only** the
public API group needs no credentials and creates no account at all — neither a
configured one nor one Spring would otherwise generate with its password printed
into the log (FAPI-11.5).

The surface's account is the **one** credential the core carries — a named
exception to "no secrets in the core" (N10, D90–D91), not its repeal. Connector
credentials are **not** configured here: each connector still loads its own.

**TLS is not the platform's.** Terminate it on a reverse proxy in front of the
service. The consequence, stated rather than left to be discovered: HTTP basic
over plain HTTP is the password in clear text over the whole path, on every
request — including the request that stops a flow.

**The browser shell keeps the password in the tab's `sessionStorage`**
(UI-3.3), so a signed-in operator survives a page reload. Closing the tab
forgets it, and so do **Выйти** and a `401` on the next load (a changed
password); nothing puts it in `localStorage` or a cookie, and the browser never
attaches `sessionStorage` to a request by itself, so the surface's reasons for
running without CSRF protection (FAPI-11.3) are unchanged. The cost: **any
script of the same origin running in that tab can read it**. If the reverse
proxy serves other applications under the same scheme, host and port, an
operator who opens one of them in the same tab exposes the password to it —
give the platform a host of its own when that matters. Duplicating a browser
tab copies its `sessionStorage`, and with it the sign-in.

### Connector settings

Read by the connector modules themselves, from the deployment's environment.
Supply them however this deployment supplies secrets — a secret manager, an
injected container variable, or a mounted file read into the environment. Never
in a checked-in properties file, never in a commit, and never in a flow's
configuration document, which has nowhere to put one (N10, D90, D91).

| Variable | Required for | Meaning |
|---|---|---|
| `SFERA_TASKS_BASE_URL` | the `sferaTasks` connector | REST root of sferaTasks, e.g. `https://sfera.example.org`. **The connector is only served when this is set**, so a deployment that does not talk to sferaTasks still starts and simply serves no connector by that name. |
| `SFERA_TASKS_TOKEN` | the `sferaTasks` connector | Bearer token, sent as `Authorization: Bearer …` and never anywhere else. |
| `MS_TFS_COLLECTION_URL` | the `msTfs` connector | The whole URL up to and including the TFS collection, e.g. `https://tfs.example.org/DefaultCollection`. **The connector is only served when this is set**, so a deployment that does not talk to TFS still starts and simply serves no connector by that name. |
| `MS_TFS_PAT` | the `msTfs` connector | Personal access token, sent as an `Authorization` header and never in a path, a body, a log line or an exception. |

A missing variable fails the connector at construction, naming it — rather than
failing every batch of every flow tick after tick, in a log nobody reads as a
deployment mistake. See [connectors/sfera-tasks/README.md](../connectors/sfera-tasks/README.md),
which also records what sferaTasks does and does not offer — deletion is served
but cannot be *detected*, an attachment removed from a record is invisible to
polling, and revision history is kept and listed but cannot be read back — and
what each of those means for a flow configured against it.

[connectors/ms-tfs/README.md](../connectors/ms-tfs/README.md) does the same for
TFS, and three of its entries change how a deployment is operated rather than
how a flow is written: a flow's TFS side **must** declare a `selection` naming a
team project (there is no lawful "whole collection", and the refusal is a
runtime one on every `INITIAL_LOAD` tick until the document is fixed); a write
to TFS carries no version precondition, so a concurrent edit there is
overwritten on the mapped fields without an incident; and the client library's
transport settings — proxy, redirects, HTTP version, connect timeout — are **per
process**, so a deployment serving two collections through two beans shares
them.

**Before pointing the TFS connector at a production collection**, run its opt-in
live test against a real one. Its whole test suite is otherwise green against a
wire shape derived from documentation, and this repository has already measured
what that is worth: the first connector's equally green suite met a live
instance and not one of twelve format assumptions held, with one discrepancy
silently losing data.

```
MS_TFS_COLLECTION_URL=… MS_TFS_PAT=… MS_TFS_LIVE_TEAM_PROJECT=… \
  ./gradlew :connectors:ms-tfs:test -PliveTfs --tests '*MsTfsLiveTest*'
```

A flow whose side names a connector this deployment does not serve is **refused
at activation**, naming the side and the connector. That is deliberate: without
the refusal, every batch would fail under that flow's advisory lock, tick after
tick, and surface as a recurring job error rather than as the deployment mistake
it is.

**Activation also asks each side's external system whether it answers and
accepts the connector's credentials** (`checkAccess`, D124) — one request per
side, before anything is written — and refuses, naming the side and the
connector, if either does not. This catches the commonest and quietest
deployment accident, a credential that never arrived or is no longer accepted.
The price is stated rather than discovered: **re-activating an already
configured flow is unavailable while its external system is down or its
credentials are rejected**, and re-activation is the documented answer to any
partial failure. There is no periodic probe and nothing about this appears in
`/actuator/health`.

## Logs, and what each level is for

Logging is the deployment's only observability channel, and that is a fact to
plan around rather than an oversight to route around: the platform declares
Micrometer meters — the backfill's writes, the detection lag, incidents raised,
watermark staleness — and **nothing in this artifact creates a `MeterRegistry`,
so none of them is collected anywhere**. `app/build.gradle` says so in as many
words. Adding an exporter is a change to that module; until somebody makes it,
what the log says is what is known.

The artifact ships `application.yml` carrying **logging settings and nothing
else**. Every other setting of this deployment arrives as an environment
variable or a `-D` property and is listed above; none of them is given a value
in the jar. Logging is the exception because the pattern has to match the
fields the code puts in the MDC, and a deployment that must discover the right
pattern before its logs are readable has observability it has to configure to
obtain.

### Every line says which flow it belongs to

The line prefix carries `[flow/job]`, filled at the one boundary every
scheduled job passes:

```
2026-09-15T11:04:22.118Z  INFO 1 --- [pool-2-thread-3] [6f2c…a71/POLL_MERGE_TICK] o.t.c.c.PollMergeCycle : Flow 6f2c…a71: poll cycle finished in 412 ms — 37 record(s) read, 2 counterpart(s) created, 35 offered to the applier
```

**`[/]` — both halves empty — means the line belongs to no flow's tick** — an HTTP request to
the admin surface, a startup check, a connector being built. Under N11 a node
runs several flows' jobs at once on different threads, so without this the
lines of two flows interleave and cannot be told apart; with it, `grep` on a
flow's id is the whole of reading one flow's history. Messages that also name
the flow in their own text keep doing so, deliberately: a message has to stay
readable in a deployment that replaced the pattern.

### What the levels mean here

| level | what goes in it |
|---|---|
| `ERROR` | the platform refused an operator's request for a reason they must change something to fix — a start with no stored configuration, a rename colliding with another flow. Not used for an external system's failure: that is not this deployment's defect. |
| `WARN` | something is not working and nobody here can put it right by reading further: a system refused, a circuit opened, a pair diverged, a rule could not be evaluated, a job threw. A quiet log at this level is the thing to alert on. |
| `INFO` | an event worth having in a log nobody is currently investigating — a flow's desired state moving, the summary of a backfill batch that did work (budget spent, records read from the source, counterparts created), the summary of a poll cycle that created a counterpart or attached links, **a change carried into an external system**, a deletion carried, a counterpart of a decision applied. Deliberately *not* written by a tick that changed nothing: an active flow ticks on the poll interval for ever, and a line per quiet tick is a log in which nothing can be found. A poll cycle that only read records is such a tick — the overlap window re-delivers records every cycle, so "records read" is what a quiet source looks like. |
| `DEBUG` | one flow's trace, turned on while it is being investigated and off otherwise: every external request with its status and duration, every move of the pair state machine (D12), every counterpart created (named individually — their number is in the phase's `INFO` summary), the summary of a poll cycle that changed nothing, which skip rule suppressed which record, what the retry and the breaker are doing. Per-record volume — a backfill writes one or more lines per record, which is why a counterpart created is said here and counted, not named, at `INFO`: a large migration creates hundreds of thousands. |
| `TRACE` | not used. |

The asymmetry between `INFO` and `DEBUG` is the rule to keep to when adding a
line: **a healthy tick that did nothing writes nothing above `DEBUG`, and
anything that changed an external system writes at least one line at `INFO`.**

### Turning a flow's trace on

There is no per-flow log level — the levels are per *logger*, and a flow is
data. What to do instead is turn the level up for the capability you are asking
about and filter the output by the flow's id, which is on every line:

```bash
# everything the platform does, per record
-Dlogging.level.org.tasksyncronizer=DEBUG

# only what goes out to the external systems, with status and duration
-Dlogging.level.org.tasksyncronizer.connectors=DEBUG

# only the pair state machine and the skip rules
-Dlogging.level.org.tasksyncronizer.core.pair=DEBUG
```

At `DEBUG` the two connectors log one line per request — method, path and
status, the duration, and nothing else. **No request body, no response body and
no query string** is ever logged, at any level: a body is where an echoed
authorization header arrives, a query string is where a scope's predicate would
drag kilobytes onto one line, and building every message out of paths alone is
what makes "no token in any log line" (D90, D91) something a reader can check
by inspection rather than take on trust. What an external system *said* about a
refusal travels on the exception, which is where the field a mapping got wrong
is named.

### A failed job is two adjacent lines, on purpose

A job that throws is reported twice and neither is redundant:

- the platform's own `WARN` names the flow, the job kind, how long it ran and
  the failure's **type** — the line to read;
- db-scheduler's `WARN` that follows carries the **stack trace**, and with it
  the failure's own message; this platform deliberately does not print a second
  copy of either.

The platform's line carries the type and not the message on purpose, and it is
the same rule as the paragraph above: a connector words a refusal about the
request it refused, so the message is where a query string with a scope's whole
predicate, or half a page of HTML a gateway answered with, gets into a log line
that is written on every failing tick. What the external system said travels on
the exception — to the incident an operator reads, and to the stack trace
db-scheduler prints once.

The execution is rescheduled by db-scheduler either way (D35); a failure is not
a flow that stopped.

## Running more than one instance

Start as many copies of the same jar against the same database as you need
(N11). There is no primary instance and no leader election to configure:

- db-scheduler claims each due execution through the database, so a given
  execution runs on exactly one node;
- on top of that, every job that mutates a flow's `entity_pair` rows holds that
  flow's PostgreSQL advisory lock for the duration of the job, so two nodes
  never interleave writes to the same flow (D34). The key is `flow.lock_key`, a
  sequence-backed unique column (D120).
- A node that finds a flow locked skips that cycle and moves on; the next tick
  picks the work up.

The lock is tied to the database connection, so it is released automatically
when a node shuts down, crashes, or loses its connection — there is no TTL or
heartbeat to tune, and nothing to clean up after a crash.

**Two nodes may run different builds only where no migration between them
renames or removes something an older build reads** — see *Upgrading* below,
which names the one migration in the tree that does.

## Upgrading

Every node applies Flyway at startup against the same database, so the first
node to start decides which schema the others are running against. That makes
the schema, not the jar, what an upgrade has to be planned around.

**`V15` requires stopping every node first. There is no rolling upgrade across
it.** It renames `entity_type` to `selection` on `entity_pair`,
`load_progress`, `revision_replay_progress` and `link_attachment` (and frees
the name by renaming `load_progress.selection` to `scope_descriptor`). A node
still running a pre-`V15` jar keeps claiming work through db-scheduler, and
every one of its flow queries then fails with
`ERROR: column "entity_type" does not exist` — burning retries under that
flow's advisory lock, tick after tick, until the node is replaced. Stop all
nodes, start one, let it migrate, then start the rest.

**`V25` is additive to the schema and hostile to a mixed-version window all the
same, and the reason is the jar rather than the tables.** It widens three closed
constraints (`sync_incident.classifier` gains `BOTH_SIDES_DIVERGED`,
`resolution.action` gains `REWIND_WATERMARK`, `operator_journal.action` gains
`WATERMARK_REWOUND`) and drops the `not null` on `resolution.incident_id`. An
older jar reads those columns back through `valueOf` and through a constructor
that requires an incident, so the first row carrying a new value makes that
node's tick — or its console — throw, tick after tick, until it is replaced. The
rows appear as soon as **one** new node is running, because the applying half
ships in the same jar. So: replace every node, then let flows run. A node left
behind does not corrupt anything and produces no wrong answer; it simply stops
being able to read what the new ones write. Rolling *back* to a pre-`V25` jar
has the same problem and additionally leaves rows the constraint would now
refuse — restore from backup rather than downgrading in place.

**`V29` is `V25`'s hazard a third time, and it also leaves every existing pair
without the baseline a link change is detected against.** The hazard first: it
widens `sync_incident.classifier` with `LINK_TARGET_IN_ANOTHER_FLOW`, and an
older jar reads that column back through `valueOf` — so the first row carrying
the new code makes that node's tick or its console throw, tick after tick,
until it is replaced. Additive to a `check` is not additive to `valueOf`, and a
migration that widens a closed vocabulary owes this note every time.

The second half is not a hazard but a thing to expect. The pair's links
(`entity_pair.links`) are `NULL` for every pair that existed before this
version, and `NULL` means "not written yet" rather than "this record has no
links" — deliberately, because reading it the other way would strip, on the
other side, every link the backfill wrote, across the whole volume. The first
cycle that reaches such a pair therefore reads **both** sides, and writes the
baseline only where the two already agree; where they do not, nothing is
written and the pair is presented as any other divergence is
(`BOTH_SIDES_DIVERGED`). Two consequences to plan around: the first cycle after
this upgrade costs one extra external read per paired record it reaches — once
per pair, and it fits inside the cycle's own record budget, so a cycle that
runs out simply finishes and the rest follow on the next one — and a flow whose
two systems had genuinely drifted apart on a link will surface that drift now,
as incidents, rather than having gone on ignoring it.

A pair whose counterpart is **gone** is the one case that does not go through
that alignment: a side that served nothing has no links rather than an empty set
of them, so its links take no part in the comparison at all, and what to do
about such a pair belongs to `deletions`. Without that rule the first cycle
after the upgrade would read every such pair as two sides disagreeing and move
them to `NEEDS_ATTENTION` in a batch — and a flow declaring an incident
threshold would stop on the first cycle after its own upgrade.

`V29` also recreates `v_deferred_stuck`, which now skips a wait the applying
half **withdrew** (`pending_operation.withdrawn_at`, the column this version
adds). Withdrawal does not move the pair out of `DEFERRED` — it means "nobody
asks for this link any more", not "the dependency arrived" — so without the
change a pair still waiting on one dependency would show one row per withdrawn
wait beside it, none of which would ever shift.

**`V30` is `V25`'s hazard a fourth time, and the rest of it is additive in
every sense.** It widens `sync_incident.classifier` with `DELETE_CONTESTED`, and
an older jar reads that column back through `valueOf` — so the first row
carrying the new code makes that node's tick or its console throw, tick after
tick, until it is replaced. Additive to a `check` is not additive to `valueOf`,
and a migration that widens a closed vocabulary owes this note every time.

Unlike `V25` and `V29`, the rows do **not** start appearing as soon as one new
node runs: `DELETE_CONTESTED` is raised only by a flow whose document declares
`deletions.transferDeletions`, and no flow in this repository does. So the
practical order is: replace every node, and only then edit a document to turn
the transfer on. A node left behind while every flow stays silent about
deletions reads nothing it cannot understand.

Everything else `V30` adds is new and read by nothing older: the reconciliation
pass's own tables, and two nullable columns on `entity_pair`
(`observed_change_a`, `observed_change_b`) that record when a poll tick last saw
a side standing apart from the snapshot. Both are empty for every existing pair,
and empty means "no tick has seen this side move" — which is the answer that
lets a deletion through, so the safety of the first passes after an upgrade
rests on the snapshot comparison alone until each flow has reconciled once. That
window is described under *Deletions* below.

**`V26` is `V25`'s hazard again, from the same direction and for one value.**
The column it adds (`flow.name`, a flow's optional display name) is additive in
every sense — no older jar reads it, nothing in the platform's behaviour keys on
it. Its second half is not: it widens `operator_journal.action` with
`FLOW_RENAMED`, and an older jar reads that column back through
`JournalAction.valueOf`, which throws on the first row a new node writes. The
row appears as soon as **one** new node renames a flow, and the operator journal
is read by the console, so what breaks is an operator's screen at exactly the
moment they are sorting flows out. Replace every node before renaming anything;
a node left behind corrupts nothing and simply stops being able to read the
journal. Rolling back to a pre-`V26` jar has the same problem and leaves rows
the old constraint would refuse — restore from backup rather than downgrading in
place.

`V1`–`V14` and `V16`–`V24` are additive in this respect and carry no such
requirement — the list is written out because it is exhaustive: `V15`, `V25` and
`V26` are the migrations that are *not* additive in it, each with its own
paragraph above, and a later migration that renames anything or widens a closed
vocabulary joins them there rather than being read into this sentence by
default. `V16` adds `flow.state` (defaulting to stopped) and the
`flow_config_revision` table; `V17` adds the `watermark` table; `V18`–`V22` add
the operator console's own tables (`sync_incident`, `resolution`,
`operator_journal`), two counters on `load_progress` and four read-only views;
`V23` adds the empty `enum_dictionary` table; `V24` adds four indexes and
nothing else. An older jar reads none of them.

**`V24` is the cheapest migration in the tree, and the order it is rolled out in
does not matter.** It creates two indexes on `entity_pair (external_id_a)` /
`(external_id_b)` and two partial ones on `sync_incident`, so that a pair can be
found by a record's identifier without naming a flow. Nothing is renamed,
nothing is dropped, and a node still running the previous jar reads the schema
exactly as before — the opposite of `V15` in every respect. On a large
deployment the index build is the only cost worth planning for; nothing about
the platform's behaviour changes until the console's own flag is on.

**`V23` is additive, but the jar that comes with it is not: every stored flow
document has to be rewritten before it can be saved again.** `enumTable` is
removed and refused by name, the inline `enumMap` is keyed by canonical field
code instead of a free table name, and `$mapEnum()` takes one argument. A
document already in `flow.config` keeps running — no job handler re-validates
it, and the runtime reads the inline section by whatever key it carries — but
**the first attempt to save it back is refused**, and startup validation reports
every active flow's document as invalid. Rewrite each document before upgrading,
or immediately after: three mechanical edits per side, none of which changes
what the flow does. There is no synonym and no transitional period, and nothing
migrates stored documents — the address a correspondence had (a table name) and
the address it now has (a canonical field code) do not have to be the same
string, and in the pilot document they were not.

**`V18`–`V22` change what an operator sees, not what a flow does — with two
exceptions worth planning for.**

The first is a visible jump in volume. Conditions that until now were only
logged — an unconfirmed creation, a blocked replay, a link that could not be
resolved, a skip rule that could not be evaluated, a deferred pair past its TTL
— begin producing rows in `sync_incident` the moment the intake point exists.
**That first wave is a backlog surfacing, not a new defect.** The one-row-per-
cause rule (OPS-4) keeps it readable: expect a few rows with large
`occurrences`, not thousands of rows. Read `v_incidents_by_cause` before
`v_incidents_open` and the shape of it is obvious.

The second is the incident threshold, and it is opt-in for exactly this reason:
a flow that declares no `incidentThreshold` section is never stopped by the
platform, at any volume of incidents and including a flow-level refusal such as
a revoked right. Adding the section is a decision to be made per flow, after
looking at what `v_incidents_by_cause` reports for it.

**`V16` has no backfill, and a flow that was already activated comes back
stopped.** The column it adds defaults to `STOPPED` for every existing row,
and nothing derives the true value from the scheduler: a flow whose jobs are
in `scheduled_tasks` keeps running them — no job handler reads `flow.state` —
while the surface, and startup validation, read it as stopped. Two
consequences follow, both silent: `FlowConfigStartupValidation` selects the
flows in state `ACTIVE` and therefore validates nothing, and the surface
accepts a replacement document for a flow that is in fact working, because its
"only a stopped flow may be reconfigured" gate reads the same column.

The blast radius is a deployment that activated a flow **before** this
version, which needed calling `FlowActivation` from inside the process —
there was no other way in, since flow documents have never been picked up from
disk. If that describes yours, after upgrading either stop those flows
(`PUT /api/admin/flows/{id}/state` with `{"state":"STOPPED"}`, which
unschedules every kind) or start them again through the surface, which writes
the column and re-runs activation. A flow you only ever configured, never
activated, needs nothing.

**Upgrading to the version that ships `change-detection` does not start an
already-active flow polling — you have to stop and start it.**
`POLL_MERGE_TICK` was registered and deliberately left unscheduled while its
body was empty, and it now joins the kinds a flow gets. But scheduling happens
in exactly one place, `FlowActivation.activate`, reachable only from
`PUT /api/admin/flows/{id}/state` with `{"state":"ACTIVE"}`: nothing runs at
startup that re-schedules an already-running flow, so a flow activated before
the upgrade keeps its two old job rows in `scheduled_tasks` and never acquires
the third. It reads as `ACTIVE` in the surface, no `watermark` row appears for
it, and `change_detection.watermark_age` is never registered — the gauge is
created by the first cycle that observes something, so a flow that never polls
publishes no staleness either, and nothing distinguishes it from a flow that
is polling and finding nothing.

After upgrading, stop and start each flow you want polled (`PUT
/api/admin/flows/{id}/state` to `STOPPED`, then to `ACTIVE`). Starting alone is
enough only for a flow that was already stopped. `GET /api/admin/flows/{id}`
returns the jobs actually in the schedule, which is how you check: three kinds,
not two.

Three things then follow the first time each flow ticks, and none of them is
reversible by downgrading the jar alone:

- **Both of a flow's external systems start being read**, not just the one its
  backfill reads. A flow whose own system was only ever written to now receives
  listing calls as well — sized by that side's declared `scope`, which is worth
  checking before the upgrade if that side has none.
- **A record on either side that no `entity_pair` row names gets a counterpart
  created** (F17), by the same path the backfill uses. On a flow whose backfill
  has drained, that means anything added since. This is the intended behavior,
  and it is the first time it happens outside a backfill.
- **A record that already has a pair now has its change carried to the other
  side**, where `change-application` is deployed — see *What is applied, what is
  stopped, and the rewind that closes the old window* below, including the
  rewind that recovers the window the detecting-only period left behind.

A flow whose backfill has **not** drained is not polled at all until it has, so
an upgrade in the middle of a large first load changes nothing for that flow
until the load finishes. «Drained» means drained **under the scope the flow
declares now**: after an edit of a side's `scope` (stop → replace → start) the
backfill re-enumerates that side from the start, and polling — and the
reconciliation pass — wait for it, so whatever the new scope adds is created in
the backfill's batches and under its budget rather than in one poll tick.

**`V31` widens the incident vocabulary, and the same warning applies as to
`V25` and `V29`: additive to a `check` is not additive to `valueOf`.** It adds
`ATTACHMENT_TOO_LARGE`, `ATTACHMENT_CONTENT_MISSING` and
`ATTACHMENT_TRANSFER_REFUSED` to `sync_incident.classifier`. A node still on the
previous jar tolerates the widened constraint in the database and fails on the
first *row* carrying one of the new codes — `IncidentClassifier.valueOf` throws
— and such a row appears as soon as one node of the new jar is running a flow
that declares the transfer. Since no flow declares it until somebody edits a
document, the practical rule is: upgrade every node before turning the transfer
on anywhere.

Nothing else in `V31` changes behavior for an existing flow. The new table
`attachment_ref` starts empty, and a flow that declares no transfer gets no
attachment job scheduled at all — neither the lock nor a read (`LINK-31`).

**`V33` widens the incident vocabulary once more, and the warning is the same
one: additive to a `check` is not additive to `valueOf`.** It adds
`COMMENT_READ_REFUSED`, `COMMENT_TRANSFER_REFUSED` and `COMMENT_UNCONFIRMED` to
`sync_incident.classifier`. A node still on the previous jar fails on the first
*row* carrying one of them, and such a row appears as soon as one node of the
new jar runs a flow that declares the transfer of comments. No flow declares it
until somebody edits a document, so the rule is the attachment one: upgrade
every node before turning the transfer on anywhere.

Nothing else in `V33` changes behavior for an existing flow. `comment_ref` and
`comment_scan` start empty, and a flow that declares no transfer gets no comment
job scheduled at all (`CMT-4`).

**`V34` only rebuilds `v_flow_health`, and the save rules that ship with it make
older documents unsavable — not unrunnable.** The view's `oldest_watermark`
leaves out the watermark row of a side declared `polled: false`; the column set
is unchanged, so the view rolls in both directions. What changes for existing
flows is the save path: a document in which a polled side declares no `read`,
or has no `write` on the opposite side to carry to (`MAP-21`, `MAP-22`), is now
refused — and that is the shape every one-way flow had before `polled-sides`,
with the unconditional `toExternal` skip rule. There is no migration of stored
documents (the precedent is FC-3.4). An active flow keeps running on its stored
document: startup validation reports the violation at `ERROR` and carries on with
the other flows. The next save of such a document is refused until it is edited
— declare the own side `polled: false` and remove the unconditional
`toExternal` rule in the same edit, as the five documents in `config/flows/` do.

Pairs such a flow reserved before the upgrade — own-side records sent down the
creation path, stuck in `PENDING` with `CREATE_UNCONFIRMED` — are **not** cleaned
up by any of this. The flag stops new ones appearing; nothing in the platform
removes the existing ones, and this runbook offers no direct SQL for them:
deleting `entity_pair` rows contradicts F13 and takes the pair's incidents with
them by cascade.

**`V35` adds one table and reworded one incident's message, and the second of
those is the part that needs planning.** The table is `discarded_value`, the
journal of what a declared master overwrites; it starts empty, it has no foreign
key on `entity_pair` on purpose, and a flow that declares no master never writes
to it. Nothing about it breaks an older jar, which simply does not know the
table exists.

What does need a note is the detail of `BOTH_SIDES_DIVERGED`. It gains an
`errorType` field and its `message` is reworded: the old text stated that this
deployment has no declared master, which stops being true exactly where one is
declared. **The text of a detail is hashed into the cause fingerprint**, so
every `BOTH_SIDES_DIVERGED` row open at the moment of the upgrade keeps its old
fingerprint and stays open **beside** the rows raised afterwards — same pair,
same field, two causes. The threshold counts distinct pairs *within* a
fingerprint (`OPS-11`), so a flow sitting at its threshold on this cause stops
later than it would have, or not at all, until the old rows are closed. They
close the ordinary way: the pair goes through, or an operator accepts a
`RETRY_CAUSE` on them. `DELETE_CONTESTED` gains the same field, and the same
applies to it. Nothing in the platform derives this, which is why it is written
here.

This is the general rule for anything that edits a cause's text: it breaks no
build and fails no test, and it belongs in this section.

**`V36` widens the incident vocabulary with `WRITE_REFUSED`, and unlike the
earlier widenings nothing has to be switched on for it to appear.** A node still
on the previous jar fails on the first row carrying it (`IncidentClassifier.valueOf`),
and one of the new jar raises it on the first permanent refusal a connector
could not name — on any running flow, with no document edited. Stop every node
of the previous jar before the first node of this one starts. What it changes
for a running flow is the point of it: a record such a refusal used to stop the
whole poll on (#90) now parks its own pair in `ERROR` and the flow goes on —
see *A record the receiving system refuses, on its own*.

**`V38` widens the vocabulary of causes again, and cannot be rolled through for
the reason `V25` and `V36` cannot.** It adds `entity_pair.create_refused_at` — additive in
every sense, an older jar never reads it — and `CREATE_REFUSED` to the closed
list of `sync_incident.classifier`. The second is additive to the `check` and not
to `IncidentClassifier.valueOf`: a node of the previous jar falls over on the
first row carrying the new code, and one appears as soon as any node of the new
jar meets a receiving system refusing a creation. Stop every node before the
first `V38` node starts. Pairs stuck in `PENDING` under `CREATE_UNCONFIRMED`
before the upgrade stay exactly where they are: they carry no refused-creation
mark, the platform cannot tell them from a creation that may have written, and
nothing in this release creates them again (`PAIR-25`).

**`V40` widens the vocabulary of causes with `REREAD_FAILED`, and cannot be
rolled through for the same reason.** It also adds `entity_pair.reread_owed_a` /
`reread_owed_b` and two columns at the tail of `v_incidents_by_cause`
(`pairs_reread_owed`, `pairs_refired_after_decision`) — additive in every sense,
an older jar reads neither — but a node of the previous jar falls over on the
first `sync_incident` row carrying the new code (`IncidentClassifier.valueOf`),
and one appears as soon as a node of the new jar meets a re-read a connector
refuses without naming why. Stop every node of the previous jar before the first
`V40` node starts; rolling back means closing or deleting the `REREAD_FAILED`
rows first. **Incidents open before the upgrade owe nothing, and decisions
applied before it are not carried out retroactively**: the migration sets no
debt on any pair. What releases such a cause now is one new `RETRY_CAUSE` on it
(*Deciding an incident by hand*); a watermark rewind already made for the same
purpose does not need replacing.

**`V41` renames a column the previous jar reads, and cannot be rolled through
for the reason `V15` cannot.** `entity_pair.create_refused_at` becomes
`create_permitted_at` (with its partial index): what was the mark of a creation
the receiving system refused is now the **permit to create** (`PAIR-25`, D149 as
amended by `create-permit`), set when a pair is reserved, when it leaves
`SKIPPED` and when a creation is refused by name, and taken away just before a
`create` is issued. A node still on the previous jar fails every query naming the
old column (`column "create_refused_at" does not exist`) under the flow's lock;
stop every node before the first `V41` node starts. Rolling back is a forward
migration renaming the column back, not an undo. Existing marks carry over as
permits unchanged; pairs stuck in `PENDING` with no mark before the upgrade —
including those a skip rule released before this release (issue #91) — get no
permit and stay reported as `CREATE_UNCONFIRMED`: nothing is left to tell them
apart from a `create` that may have written.

**The same release rewords `CREATE_UNCONFIRMED`'s message**, which now says that a
`create` was issued and its outcome is unknown, and no longer speaks of an
interrupted batch. The text is hashed into the cause fingerprint, so a
`CREATE_UNCONFIRMED` row open at the upgrade stays open **beside** the rows raised
afterwards — two causes where there was one — and the threshold (`OPS-11`)
counts them apart until the old rows are closed. They close the ordinary way;
nothing in the platform derives this.

**`V42` adds the journal of former numbers (`former_external_id`) and is
additive in every sense** — a node of the previous jar never reads the table. What
the same release changes is two incident details, and both split a cause the way
a reworded message does. **`DELETE_CONTESTED` no longer carries the surviving
record's number or a sentence**: its detail is the reason alone, in `errorType`
(`SurvivorMoved`, `SurvivorObservedChanged`, `RestoreNotEnabled`,
`DirectionSuppressed`, `RecordReturned`). The old detail gave every pair a cause
of its own, which is why a flow's threshold never fired on a mass of contested
deletions; the rows open at the upgrade stay open **beside** the new ones, and the
threshold counts the two forms apart until the old rows close — the ordinary way,
when the pair goes through or becomes a tombstone. And **`BOTH_SIDES_DIVERGED`
with `errorType: RestoreHasNoExecutor` is no longer raised**: "master edited while
the other side's record went" is one decision per record now — a restore, or,
where the flow declares none, one `DELETE_CONTESTED` with `RestoreNotEnabled`
instead of a row per field. Rows of the old reason open at the upgrade stay open
until something closes them; a `RETRY_CAUSE` on one owes the pair a re-read, and
the tick that reads it reaches the new decision. A node of the previous jar left
running beside the new ones keeps raising the old forms, so replace every node
before relying on the threshold.

**`V44` adds columns to the end of `v_flow_health` and is additive in every
sense** — `create or replace` keeps the earlier columns where they were, so a node
of the previous jar reads the view without knowing the new ones are there. They
are `master_events`, `worst_master_field`, `worst_master_field_events`,
`master_alert_events_per_field`, `master_alert_window`, `master_alert_exceeded`
and `restores` (`OCC-2`, `OCC-6`, D73), and they are **not** back-filled into
anything: a dashboard built before the upgrade selects the columns it named and
does not see these until somebody adds them. The same migration adds four SQL
functions the columns are computed with, among them `master_field_events`, the
one definition of a field's count that the tick's `WARN` reads too. The same
release adds the optional `master.alert` key (*Declaring a master*); a document
without it behaves exactly as before — no threshold, no flag, no line in the log.

**`V45` is `V25`'s hazard once more, on two vocabularies at once.** It widens
`resolution_action_is_known` with `TAKE_SIDE`, `CARRY_DELETION`, `RESTORE_RECORD`
and `REREAD_PAIR`, and `discarded_value_kind_is_known` with `OPERATOR_CHOICE` and
`OPERATOR_DELETION`, and `former_external_id_reason_is_known` with
`OPERATOR_RESTORE` (`conflict-decisions`, D153). Additive to a `check` is not
additive to `valueOf`: a node of the previous jar reading the decisions of its
flow falls over on `ResolutionAction.valueOf` at the first row of a new form, and
the conflict console's journal read on `DiscardedValue.Kind.valueOf` at the first
row an operator's decision destroyed, and the pair card on `RestoreReason.valueOf`
at the first record re-created on an operator's word — and all three are written
as soon as one node
of the new jar is running and somebody presses a button. Replace every node
before offering an operator the new forms. The rest of the migration is additive
in every sense: `resolution` gains `pair_id` and a decision's **outcome**
(`outcome`, `outcome_reason`, `outcome_at`), every decision already applied is
given `APPLIED` — what it was, since none of the earlier forms can go stale — and
`resolution_names_its_subject` is rebuilt so that a re-read names a pair and no
incident, and the three new forms about one pair name both. The counts of master
resolutions (`v_flow_health`, the runbook's SQL under *Declaring a master*) name
their kinds and so do not see the new ones, deliberately: an operator's decision
is not the rule outweighing anybody (D73, D103).

**`V15` also renames a metric tag, and the break is silent.**
`initial_load.writes` and `initial_load.records_read` are tagged `selection`
where they were tagged `entityType`. In Prometheus a changed label set is a
different series, so a panel or alert written as
`initial_load.writes{entityType="milestone"}` does not fail after the upgrade —
it returns nothing, which reads as a backfill doing no work rather than as a
query naming a label that no longer exists. Re-point every dashboard and alert
rule on those two counters before upgrading; nothing in the platform reports
that one was missed.

## Where an operator starts: the health of every flow

The shell opens on the deployment's own health, one row per flow, and the flow
list is a section of that screen rather than an entrance of its own (UI-16). The
reason is not layout. An operator arrives not knowing which flow is waiting for
them; a screen that asks them to pick a flow first asks them for the very answer
they came for — the same ground on which the pair search sits in the header, on
every screen (UI-15).

The row comes from **one** read (OPS-20):

```
GET /api/console/health   ->  [ one row per flow of this deployment ]
```

It is one read and not a walk over the flows on purpose. A number added up by
the browser would be a second definition of what counts as open (OPS-1), and it
would part company with `v_flow_health` on the first edit to either; two of the
row's fields are moreover unreachable per flow at all — the declared threshold
lives in the configuration document, which is served whole (57–207 KB in the
shipped flows), and no address serves the pending decisions. The row also
carries the flow's **name** and, where none is set, the constituents of the
label the shell derives (UI-22) — connectors and selection keys — because the
screen refreshes itself, and a document read per unnamed flow per repaint is
exactly the cost this read exists to avoid.

Three things the screen says out loud, because a number alone is silent about
them and the silence reads as the opposite of what happens (OPS-21):

- **A flow that declares no threshold is never stopped by the platform**, at any
  number of incidents (D131). That is a normal deployment state, not a fault.
- **An advanced watermark does not mean changes were carried.** The cursor moves
  on whatever the apply made of the record, a record left in `NEEDS_ATTENTION`
  included (CD-19, APL-8).
- **A divergence is presented, never resolved.** Such a pair goes to
  `NEEDS_ATTENTION` with a `BOTH_SIDES_DIVERGED` incident and waits for a person.
  The "waiting for a human" column is not a queue the platform is working
  through — which is the same mistake `v_flow_health` shipped without a
  master-resolution column to avoid (D73).

**A flow that stands still is told apart from one whose source is quiet**
(#90). Neither moves its watermark, and for a long time the only difference
was in the log. Two things on the row now say it:

- the moment shown beside the watermark is the **least recent** successful
  poll among the sides the flow polls (`least_recently_polled_at`), not the
  most recent (`last_polled_at`, still in the view) — the maximum hid a side
  whose tick failed every interval behind a side that polled fine;
- where the poll tick **fails in a row**, the row says so in words: «такт
  опроса падает N раз подряд». The count is db-scheduler's own, served with the
  schedule by `GET /api/admin/flows` (`failuresInARow`, `lastFailureAt` on each
  job, FAPI-5.4) and read through the scheduler's API rather than out of its
  table; zero means the tick passes. Why it fails is in the node's `WARN` line
  for that tick — a failure a connector names, or one it could not, is filed as
  an incident against its pair and does not stop the tick (APL-9).

A stop **by the threshold** is shown apart from an ordinary stop, and it is read
from the journal entry the platform writes when it stops a flow itself
(OPS-12.1) — not inferred by comparing the worst cause against the threshold. An
operator who cannot tell "I stopped it" from "the platform stopped it" presses
start and gets the stop again.

Colour on these screens is a signal and not decoration (UI-21): what is neutral
and deliberate (`SKIPPED`, `DELETED`) and what is under way (`PENDING`,
`DEFERRED`) carry no colour at all; only what waits for a person is coloured —
the sum of `NEEDS_ATTENTION` and `ERROR`, and a threshold that has been reached.
`SKIPPED` is never coloured as a refusal anywhere: suppression is intended and
routine, and colouring it sends an operator to investigate something working as
designed.

**No timer of the shell polls while the tab is not visible** (UI-19), and it
resumes — bringing what is shown up to date — when the tab comes back. The
period is a constant of the shell: not a deployment property and not a number
the surface sends, on the same ground UI-1 refused the shell a second setting —
a knob nobody will turn goes stale without ever being turned. `GET
/api/console/health` is the most expensive request this platform makes on a
timer rather than on a person's action, and forgotten open tabs are its largest
multiplier.

What refreshes itself on that screen is the **health section only**. The flow
list below it carries actions — Delete among them — and a list rebuilt under the
cursor leads to an action on the row that has just moved, so the timer leaves it
alone (UI-8). The two sections therefore drift apart as a matter of course, and
the screen says so rather than letting them disagree quietly: when the surface
starts answering differently from what the list shows, the list is marked stale
and an explicit **Обновить** brings it up to date. Without that mark a flow the
platform stopped a minute ago reads as stopped in the health table and as active
in the list right below it, with nothing saying which to believe.

Both reads are refreshed on the same tick even so, because the health row needs
them both: the schedule behind "active, and nothing scheduled" (UI-2.2) lives in
the scheduler's own table and not in `v_flow_health`. A row assembled from one
fresh answer and one stale one shows a divergence that is not there — for a flow
someone started from another tab, until a person refreshes by hand.

Two things on those screens are **stubs, and say so on screen**: the "detected"
and "skipped" columns beside a flow's watermark. The platform stores no poll
counters today — `watermark` (V17) carries none, and `records_read` /
`records_written` belong to the initial load rather than to polling — so the
layout ships and the numbers do not. They are named as stubs in each cell
because an unnamed constant reads as a measurement.

### Inside one flow: open incidents by cause

The health row says *where* something is burning; a flow's incidents tab says
*what*. It opens on a **summary by cause** above the flat list (UI-25), from one
read of its own (OPS-23):

```
GET /api/console/flows/{flowId}/causes
  ->  { flowId, threshold, classifiers: [ { classifier, pairs, causes,
                                            flowLevelIncidents, rows: [ … ] } ] }
```

The rows are `v_incidents_by_cause` as it stands — one per cause, with its
detail, distinct pairs, occurrences and first and last firing — laid out under
their classifier's total, and `threshold` is the flow's declared threshold from
`v_flow_health`, `null` where none is declared. What an operator needs to know
about reading it:

- **Every number is the database's.** A classifier's total is counted over the
  open incidents, not added up from its causes: one pair diverged on `priority`
  *and* on `status` is counted by both of those rows and once by the total, so
  the rows of a classifier routinely add up to more than its total. The shell
  sums, groups and re-sorts nothing, and the three parts of the answer — rows,
  totals and threshold — are read in one `repeatable read` transaction, so they
  describe one moment.
- **Two more numbers say what became of a decision** (OPS-23, D150), both
  counted by the database. *Waiting to be re-read* is the pairs of the cause
  whose side still owes the addressed read a `RETRY_CAUSE` set; *fired again
  after the decision* is the pairs whose incident fired later than the last
  applied `RETRY_CAUSE` of that cause, read by the same «decided» rule the holds
  read. Where no retry was ever applied the second is `null` and the shell says
  "no decision" rather than a zero, which would read as "it worked". A cause with
  open pairs of which none waits is a cause the platform did everything it owed
  about, and which is alive. "Applied" on a decision says only that the debts
  were set.
- **"Causes" are not "distinct values".** A cause is a classifier plus the
  fingerprint of its detail, and the detail of `VALUE_NOT_MAPPED` carries the
  native field as well as the value; the same value unmapped on two fields is
  two causes.
- **Flow-level causes come first**, whatever their pairs: under a declared
  threshold such a cause stops the flow at any number of pairs (OPS-11.3), and a
  list ordered by pairs alone would put it at the bottom. A flow-level cause is
  shown as such, never as "0 pairs". A cause that fires with one detail on both
  levels is one row of level `PAIR`, which is why each classifier's total names
  its flow-level incidents separately — and says what they mean for the flow,
  coloured under a declared threshold. Read the total, not only the row: such a
  row reads "1 of 2" while the flow it belongs to is already stopped.
- **A `BOTH_SIDES_DIVERGED` row is a field, not a decision.** It names the
  canonical field and the number of pairs, and says the divergence is presented
  and never resolved (OPS-21). Many pairs on one field are usually one mapping
  defect — the same one APL-6 reports as a mapping that does not round-trip — and
  the shell says so as a hint, marking nothing in the document (D133).
- **The summary and the list are two reads.** An incident raised or closed
  between them is in one and not the other, and the shell says that rather than
  reconciling their numbers. **К строкам** on a cause narrows the list to that
  cause by fingerprint, resetting the level and selection filters (the view has
  no selection column, so the summary counts a cause over the whole flow); if
  the cause closed in between, the list says so instead of showing nothing.
  The level and selection filters can then narrow that cause further without
  lifting it, and a list they empty says nothing more than "0 of N" — pressing
  **Обновить** would not change it. Neither the summary nor the list refreshes
  itself — both carry actions — and **Обновить** re-reads both together.

Each of the two reads shows its own refusal in its place and leaves the other
standing. A node older than this read answers `404` on `/causes`; the summary
shows the refusal and the list works as before. A refused list — an expired
credential, a failing database — is named as refused, with no rows and no
"shown 0 of 0", which would read as nothing being open.

## Operating flows

A flow's schedule is data, not code or configuration files (D33, F12). Adding,
changing, and removing scheduled work happens against a running service, over
the flow-admin surface (D125) — three separate calls, in this order:

```
POST   /api/admin/flows                              -> 201 {"flowId": "..."}
PUT    /api/admin/flows/{id}/configuration           <- the document itself
PUT    /api/admin/flows/{id}/state                   <- {"state": "ACTIVE"}
```

What those three calls set in motion — which jobs are scheduled and at what
interval, when the backfill starts and when it is finished, what survives an
interruption and what a stop leaves behind — is walked through in
[first-run-and-initial-load.md](first-run-and-initial-load.md).

Every request carries HTTP basic credentials, reads included — and the surface
no longer sends the `WWW-Authenticate` challenge on a refusal (FAPI-11.3), so a
client that relied on the browser's own login prompt now has to supply
credentials itself, the way `curl -u` already does. This changed with
`flow-admin-ui`: a browser that cached credentials off that challenge would
attach them to *any* request to this deployment on its own, including one made
by an unrelated page, and that "ambient" credential was the same class of risk
a cookie is.

The rest of the surface: `GET /api/admin/flows` and `GET /api/admin/flows/{id}`
(desired state, configuration version, and the jobs actually scheduled), `GET
.../state`, `GET .../configuration` (the stored document, with its version in
the `X-Flow-Config-Version` header), `POST .../configuration/validate` (the
same validating path as a save, without persisting anything — FAPI-13), `GET
.../configuration/revisions` and `GET .../configuration/revisions/{version}`
(every accepted save, so an overwritten document can be read back and
submitted again), `PUT .../name`, `DELETE /api/admin/flows/{id}`, and `GET
/v3/api-docs` for the machine-readable contract.

**Naming a flow.** A flow has an optional display name a person gives it, so
four flows of one connector pair are not told apart by UUID:

```
PUT /api/admin/flows/{id}/name    <- {"name": "Продукты"}
PUT /api/admin/flows/{id}/name    <- {"name": null}       # takes the name away
```

It works at any desired state, **including an active flow** — the name is not
part of the configuration document, so the stop → replace → start rule (D127)
does not reach it, and a name is edited exactly when flows are being confused
for one another, which is rarely a moment anyone wants to stop one. It moves
neither the document nor its version nor the flow's state, and no job handler
reads it.

Names are unique across the deployment, compared with edge whitespace trimmed,
case ignored and Unicode NFC applied — "Продукты" and "продукты" are what an
operator cannot tell apart in a list, and the same holds for Cyrillic written
with combining marks. The name is *stored* exactly as typed. A taken name
answers `409 FLOW_NAME_TAKEN`; an empty or whitespace-only name answers `422
FLOW_NAME_UNUSABLE` rather than being read as "clear it" (send `null` for
that). Uniqueness covers only names a person gave: a flow with no name is shown
by the browser shell as a label derived from its document (`sferaTasks ↔ msTfs
· products`), and that label is not a name — two flows may show the same one,
and neither is refused anything for it.

**The name lives only in the shell.** `v_flow_health` and the other three views
(OPS-13), and every query in this runbook, know a flow by its identifier and
nothing else. That is why the shell shows the identifier next to the name
everywhere, copyable: it is the bridge between the two ways of investigating.
A rename is recorded in the operator journal as `FLOW_RENAMED`, carrying the
old name and the new — it is the one action after which the journal's own
earlier entries refer to a name that no longer exists.

**A browser shell is served by the same process, at `/ui/index.html`.** It is
the same lifecycle operations above with a document editor in front of them —
create/delete a flow, edit and validate its document with violations marked at
their location, start/stop, name a flow, and browse the document's history — and
nothing more: no sync progress, no pairs, no incidents (that is `operator-console`,
not shipped yet). It comes up under the same `tasksyncronizer.admin-api.enabled`
setting as the rest of the surface, with no toggle of its own, and its static
files (plus the Monaco editor it embeds) are served anonymously — neither
carries a fact about any flow — while every path that does still requires the
credentials above. There is no separate build step for it: the shell is plain
JavaScript shipped in the `ui` module, part of the one deployable JAR (N6).

- **the document is the request body, with nothing wrapped around it**, so the
  file in the repository is what gets sent. Note that it is stored as `jsonb`,
  which does not preserve key order — reading it back gives the same document,
  not the same bytes.
- **configuration is accepted only for a stopped flow** (D127). Stopping forgets
  nothing — the document, the load progress and the `entity_pair` rows all stay
  — so the sequence for an edit is stop, replace, start. A tick that was already
  running when the flow stopped plays out on the document it read at its start;
  the surface does not wait for it, because that would make an edit depend on
  catching the flow between ticks.
- **starting is `{"state": "ACTIVE"}`**, and it is what activates the flow:
  resolve both sides' connectors, check access to both external systems, then
  schedule. Repeating it is a success, not a conflict, and it re-runs those
  steps — which is how a partly activated flow is repaired. A flow with no
  stored configuration cannot be started at all.
- **stopping is `{"state": "STOPPED"}`** — every job of the flow is unscheduled;
  starting it again resumes the backfill from the cursor its last batch
  committed rather than restarting it.
- **deleting** is accepted only for a flow with no configuration and no
  `entity_pair` row. Deleting a configured or working flow is not offered:
  `entity_pair` is the only record of what is paired with what and cannot be
  rebuilt from the two systems (F13, D123). What `DELETE` is for is the flow a
  retried `POST` left behind after a network timeout.

**Flow documents are never read from disk — not at startup, not ever.** A file
sitting next to the jar, or in `config/flows/`, configures nothing; a deployment
starting from scratch means submitting each document over this surface. The
repository ships `config/flows/sfera-tfs-products/flow.json` as a document an
operator carries, not as one the service picks up.

Behind the surface, `FlowActivation.activate(flowId)` / `.deactivate(flowId)`
are still the programmatic entry points, and activation reads the **stored**
document: it takes no document argument and creates no flow row, so a flow can
never be running one document while storing another.

**What an activated flow has scheduled**, and why it is only two things:

| Job kind | Scheduled | Interval from |
|---|---|---|
| `INITIAL_LOAD` | yes | `tasksyncronizer.activation.initial-load-interval` |
| `DEFERRED_TTL_EXPIRY` | yes | the flow's own `deferredWork.sweepInterval` (default `PT15M`) |
| `POLL_MERGE_TICK` | **no** | its handler is a registered skeleton owning no polling logic until `change-detection` lands. A tick that does nothing still takes the flow's advisory lock for its duration, in direct competition with the backfill that needs it (D34). |
| `REVISION_REPLAY`, `CROSS_FLOW_RECOMPUTE` | **no** | no handler exists. |

**`flow.state` is what the operator asked for; the schedule is what is actually
happening** (D126), and the two are read side by side because their disagreement
is the one thing worth seeing: a flow whose desired state is `ACTIVE` with
nothing scheduled is a flow that was activated part-way — activation is not one
transaction, so a crash between writing the state and scheduling the jobs is
possible. `PUT .../state` with `ACTIVE` again is the repair.

No operation of the surface takes the flow's advisory lock, so all of them
complete while that flow's batch is running — an operator can stop a flow that
is busy, which is exactly when stopping it matters. Renaming is in that set too, and for
the same kind of reason: a rename that queued behind a running poll cycle would
make the shell unusable at the one moment an operator is sorting out which flow
is which. This is the same deliberate exception the configuration save path
carries (D34), and it is guarded by tests.

The interval itself is visible in the row:

```sql
select task_instance, execution_time, convert_from(task_data, 'UTF8') as job
from scheduled_tasks
order by execution_time;
```

```
 task_instance                                     | execution_time         | job
 3f2a…:POLL_MERGE_TICK                             | 2026-08-17 14:02:11+00 | {"schedule":{"type":"fixedDelay","duration":"PT10M"},"flowId":"3f2a…","jobKind":"POLL_MERGE_TICK"}
```

An activated flow is scheduled perpetually (F1). Nothing in the platform ever
decides a flow is "finished" — successful ticks, however many, do not remove it
from the schedule, and only an explicit unschedule stops it.

## Editor hints, and what a field catalog does not promise

The browser shell hints while an analyst types a flow's configuration document.
Two sources feed it, and both are readable without a browser:

- `GET /api/admin/configuration-schema` — the shape of the document in *this*
  deployment: the envelope with every registered section's schema embedded at
  its level, assembled from the same registry validation goes through (FAPI-15).
  It needs no flow and depends on no stored document, which makes it usable in a
  build pipeline next to `POST …/configuration/validate`.
- `GET /api/admin/field-catalogs/{connector}` — the native field names an
  operator declared for one system.

Both sit behind the surface's own flag and its own authentication: they come up
with `tasksyncronizer.admin-api.enabled=true` and refuse a request without
credentials, exactly like every other path. **No second web-layer flag exists** —
setting the catalog directory alone opens nothing.

**A hint is not a check.** Neither source ever marks the document: a native name
absent from a catalog is an ordinary name, saved like any other. The platform
reads no external system's schema (D9 and D10 are withdrawn), so it can confirm
no name and refuse none.

### Laying out catalogs

One file per connector, named by the connector's name in this deployment
(`msTfs.json`), in the directory the property above names. Put them on a node the
same way the artifact itself gets there — the service does not fetch them, and
there is no HTTP path that writes one. The file's shape, the mandatory signature
and a worked example are in
[config/field-catalog/README.md](../config/field-catalog/README.md).

Reading a catalog has **three** outcomes, and the surface tells them apart:

| Outcome | When | What an analyst sees |
|---|---|---|
| not declared | no directory set, or no file for that connector | no field hints for that system, and nothing else changes |
| read | a signed, parseable file | the names, with the catalog's origin and capture date on every hint |
| unreadable | unparseable JSON, a missing `origin` or `capturedOn`, a file naming another connector, or a declared directory that is not there | the shell says so, naming the reason |

The middle distinction matters: "this system has no such field" and "I could not
read the list" lead an analyst in different directions, and quietly equating them
produces a confident "there is no such field" out of nothing. **Nothing here
stops synchronization** — a bad catalog leaves the service running, the flows
polling and the save path unchanged.

### Several nodes, several catalogs

Catalogs are files on a node, so two nodes can hold different ones. Nothing
reconciles them, and nothing needs to: it shows up as two operators seeing
different hints, and affects neither validation nor synchronization. Roll them
out the way you roll out the jar.

Rolling back is symmetric: unset the property (field hints disappear) or return
the previous artifact (all hints disappear). Neither leaves a trace in the data —
no table, no migration, no stored document is touched.

## The mapping dry run, and what a green one does not mean

An analyst writing a mapping between two trackers has, until the moment a flow
runs, no feedback but production. Validating a document answers a question about
its **shape** (FAPI-13, D11): it catches a misspelled key and catches none of the
mistakes that matter — a JSONata expression that returned the wrong thing, a skip
rule with its direction inverted, a conditional mapping entry that matched first
where the author expected another one, an `enum` value with no row in the table,
a user nobody has mapped. Every one of those is found by the first tick of a
running flow, and repeated by every tick after it, because none of them is
transient.

The dry run computes what a flow would do with **one real record** and writes
nothing:

```
POST /api/admin/flows/{flowId}/configuration/dry-run
{
  "document":  { ...the whole flow document, as the editor has it... },
  "selection": "milestone",
  "side":      "B",
  "recordId":  "12345"
}
```

The document travels in the body, exactly as it does for validation without
saving, and it need not be saved: otherwise the authoring cycle would still be
"to run it, save it; to save it, stop the flow" (D127). The side is `A` or `B`,
and the direction of travel is derived from it through the document's own
envelope. Instead of `recordId` you may paste the system's native JSON as
`record` — the same computation, without a call to that system.

The answer explains **every field**, three times over: as the record was
canonized, as the creation draft would carry it, and as the update patch would.
The three differ, and the difference is the point — a creation draft carries no
`crossFlowLookup` (D118) and no links at all (D29), so a field the receiving
system requires at creation, dropped by an `onUnmapped: incident` policy, means
there will be no record, and that is visible on the draft alone. Each field
names the native address it was read from and would be written to, the value at
each stage, and **what produced it**: the conditional mapping entry that
matched, the row of the translation table, the entry of the identity registry —
with a JSON Pointer into the document you submitted, so the shell can take you
to the line. A skip rule's verdict comes back per rule, by its position in
`skipRules`, and the patch is computed and shown even when a rule suppressed the
record: an inverted rule stops everything and raises nothing, and the only way
to tell it from a working one is to see the patch it silently discarded.

**Nothing is written.** Not to the receiving system, and not to this platform's
own database: not `sync_incident`, not `resolution`, not `entity_pair`, not
`user_mapping`, not `watermark`, not the operator journal. That is not hygiene.
An incident raised by a dry run would be indistinguishable from a production
one, the incident threshold counts distinct pairs against a cause and **stops
the flow** (D131) — so checking a document would have acquired the power to stop
a running one. Everything a transfer would have raised comes back in the
response body instead. The path takes no advisory lock either, so it answers
while the flow's own tick is running.

### The revision feed

For a source that declares `supportsRevisions`, the creation draft is computed
from the record's **first** revision, because that is how the transfer builds it
— the rest arrives as a replay on top — and a draft computed from the current
state would be a patch that never happens.

The patches of the whole history are available separately, and in two steps on
purpose:

```
POST …/configuration/dry-run/revisions/plan   → how long the history is, and how
                                                many calls walking it would cost
POST …/configuration/dry-run/revisions        → one page of patches
POST …/configuration/dry-run/revisions?anchor=<revision>   → the next page
```

Enumerating the revisions costs one call and gives the length straight away; the
feed itself costs one call per revision, which is what the plan asks you to agree
to first. A page is the deployment's replay batch, so a page boundary is a batch
boundary. Revisions whose patch is **empty** are counted rather than hidden —
empty patches all the way through are the known signature of a source that
answers the current state for every version number asked for, and a replay built
on such a source reports a completed migration having moved nothing. A read that
refuses part-way returns the patches already computed and names the revision it
failed on. And the feed says once, not per patch, that links are in no replay
patch by construction (D29): without that sentence a working link mapping reads
as broken on every one of them.

### What a green dry run does not mean

**It does not mean the receiving system will accept the patch.** The platform
reads no external system's schema and checks no native field name — not at save,
not at startup, not ever. A mapping that writes to a field the receiver will
refuse is accepted by the save path, computed by the dry run, and refused by that
system on the first write and every tick after it. The field catalog changes
nothing about this: it is an **operator's** artifact (D134), a list somebody
captured from some installation at some moment, and the dry run marks a name
absent from it as absent *from the catalog*, naming the catalog's origin and
capture date. A name outside a catalog is an ordinary name; a name inside one is
not thereby confirmed.

**It resolves through the pair's enum dictionary, exactly as a tick does.** A
run reads the same correspondences a running flow reads (D136, ENM-9), so a
value the dictionary carries resolves in the run and a value it does not carry
is reported unmapped in both. That is not a courtesy: a run that consulted only
the submitted document would report `VALUE_NOT_MAPPED` for every value the
dictionary holds — which is every value it exists to hold — and send an analyst
looking for a defect in a mapping that works. The corollary is the one to
remember: **a run is as current as the dictionary was a moment ago**, so a value
added between the run and the flow's next tick changes the answer, and a value
removed does too.

Three other things it deliberately does not answer:

- **Coverage across a selection** — which `enum` values actually occurring in the
  data have no row, which users do not resolve. That reads pages from the
  external system and is a capability of its own, described in the next section;
  merged in here it would make one action that sometimes costs one read and
  sometimes a hundred. A green run says nothing about the rest of the selection:
  the one record chosen may be the only one whose every value happens to be
  covered.
- **A link change inside a replayed history.** Links are in no replay patch
  (D29), so the feed shows the field mapping's history and not the link
  mapping's.
- **Whether a paired record's change would be applied.** That is
  `conflict-resolution`'s, and it does not exist yet.

## Mapping coverage over a selection, and the four things a report must say

A dry run answers about **one** record. This answers about a **selection**:
which native values were met without a correspondence — enum values, user
identifiers, `$lookup` keys — how many records the skip rules suppress, and at
which addresses a value was missing altogether. It is the answer an analyst
wants *before* starting a flow, and it is the one thing that catches a mapping
reading the wrong native field: a field empty on 96% of a selection almost never
means the data is empty.

**It is asked of a stopped flow, and only of a stopped flow.** A job kind is
scheduled only for an active one (`FA-1`), which is exactly the flow this is not
about, so the enumeration is a paged operator's action instead: begin, page,
page, cancel. Nothing schedules it, no job kind is added, and no advisory lock is
taken — it changes no `entity_pair` row at all. At a *running* flow an unmapped
value arrives on its own and arrives more precisely: as an incident about that
value, counting the pairs it actually stopped.

```bash
FLOW=... ; BASE=https://ops.example.com/api/admin/flows/$FLOW/coverage

# what a page will cost, and what is already holding this flow's document
curl -u "$ADMIN" "$BASE"

# begin, then page until the answer says the enumeration is complete
curl -u "$ADMIN" -X POST "$BASE/products/B"
curl -u "$ADMIN" -X POST "$BASE/products/B/page"

# the report — read it as often as you like; it costs no external read
curl -u "$ADMIN" "$BASE/products/B"

# give the document back without finishing
curl -u "$ADMIN" -X DELETE "$BASE/products/B"

# the half that follows from the document alone, at the cost of nothing
curl -u "$ADMIN" "$BASE/static"
```

The unit is `(flow, selection, side, scope)` — the same level `load_progress`,
`watermark` and the reconciliation pass are keyed by. One enumeration reads one
side, so coverage of both sides of a selection is two enumerations with two
cursors and two results.

### While it runs, the document cannot be saved

This is **D146**, and it is not caution. What native values will be met is
decided by the document: changing a canonical field's declared read from one
native name to another makes what page three accumulated incomparable with what
page four does, and nothing would refuse anything. So the document is held still
by refusing the save outright, and the refusal names what holds it:

```
409  COVERAGE_ENUMERATION_IN_PROGRESS
     Flow ... is not savable while mapping coverage is being enumerated ...
     Enumerating: products/B since 2026-09-15T12:00:00Z.
     Cancel it (DELETE .../coverage/{selection}/{side}) or wait ...
```

The alternative — computing against the *submitted* document and forgetting the
accumulation whenever its fingerprint changed — was rejected for being quiet: the
operator would see a progress counter that had gone back to zero twenty minutes
later, with nothing saying why.

**Two things release it, and separately each leaves a hole.** Cancellation alone
means a closed tab jams the document for ever; a time limit alone means "you may
not edit for another forty minutes and there is nothing you can do about it"
exactly when somebody has worked out what to edit. So both: an explicit
cancellation, and a TTL counted from the **last requested page** — an enumeration
somebody is paging is alive by definition, and a large selection must not die in
the middle of the work. A **finished** result holds nothing: it is what the
operator came back for, and a result that locked the document would leave
throwing the report away as the only way to edit again.

Renaming a flow is untouched by all of this: a name lives outside the
configuration document precisely so that it can be edited while the flow works,
and it changes nothing about what an enumeration enumerates.

### Two claims, two prices

**"Something uncovered was met" is true from the first page.** Found is found,
and the screen shows it immediately — the first uncovered statuses appear in
seconds, not after twenty minutes.

**"There is nothing uncovered" requires the enumeration to have been carried
through.** Until then the report says how many records were enumerated and
refuses the other claim; an empty list mid-enumeration reads as *nothing has been
met so far*. It is the same rule the reconciliation pass lives by, for the same
reason.

**"N of M" is never said.** No connector's `Page` carries a total number of
records, and introducing one for a progress line would mean extending the D8
contract with a capability flag nobody else would read. So the form is weak and
unconditional — "enumerated 4000, not complete" — which is less than one would
like and true.

**Two further things withhold the all-clear, and both are printed beside it.** A
record the flow's own mapping could not be computed for at all — an expression
that holds on one record and raises on the next — is counted apart from the ones
the skip rules suppressed, because the skip is the document's decision and this
is its defect; it contributed no values, so "nothing is uncovered" about it would
be an answer about a record nobody read. And where the pass accumulated more
distinct values than one answer carries (below), the report says how many it
carries and of how many, and does not give the all-clear over the ones it did
not read. Neither case stops the enumeration: a throw out of the record loop
would leave the cursor where it was, so every further page request would re-read
the same records and fail the same way — the enumeration could never complete,
and the document would stay locked until the abandoned-pass TTL.

### What is accumulated, and when the verdict is taken

The pass accumulates **values**, never verdicts, and the report resolves them
when it is read. Two reasons, and both are load-bearing. The enum dictionary a
tick loads does not outlive that tick (`ENM-9`), so verdicts taken page by page
would be several dictionaries' answers stitched together with nothing to tell
them apart. And "corrected the dictionary, looked at what is left" is the cycle
the whole capability exists for (`ENM-7`): with deferred resolution it costs one
re-read of the report, with verdicts it would cost a fresh enumeration of the
whole selection per correction.

The report also carries, per row, **one record the value was met on** — enough to
ask the dry run to show that record in full, which is the next question a person
has. And the skip rules are applied **before** anything is accumulated, in the
same order the transfer applies them: a record the flow would never carry holds
values that need no correspondence at all, and on a selection where the rules
suppress four fifths, four fifths of the report would otherwise be false.

A separate counter records **absence**: how many records carried no value at that
address at all. Nothing else in the platform catches a declared read of the wrong
native field — the platform reads no schemas, the field catalog renders no
verdict, and a dry run on one record shows an empty field and stays green.

Conditional mapping entries and skip rules are not expressible as values, so
those are counted by **JSON Pointer into the document coverage was computed
against**, zero included: a conditional entry that fired on no record of the
whole selection is a fact about the document that is visible from nowhere else.

### The four things a report says out loud

Every report carries all four, because its numbers are silent about them and the
silence reads as the opposite:

1. **It promises nothing about whether the receiving system will accept the
   patch.** The platform reads no external schema (D9 and D10 are withdrawn) and
   the field catalog is an operator's artifact (D134).
2. **It speaks of the data as it stood when the enumeration ran** — not as it
   stands when the report is read. The report names both that moment and the
   configuration version it was computed against.
3. **Only what the declared scope let through was enumerated.** This is the
   expensive one: "covered" reads as "the selection is covered", when what was
   covered is the subset the scope passed.
4. **Coverage is not correctness.** A value may have a correspondence, and the
   correspondence may be wrong.

### What it deliberately does not do

- **It raises no incident and moves no threshold.** An incident is about a record
  (`OPS-3`, `OPS-4`); an uncovered value is about a value. One value met on three
  hundred records would file three hundred rows and stop the flow at a declared
  threshold, over a defect of configuration that costs extra writes rather than
  correctness. The precedent is `APL-6`.
- **It is not computed for a running flow**, and the refusal says where to look
  instead. The one blind spot this leaves is named in every report: a field whose
  `onUnmapped` policy substitutes a **default value** raises no incident at a
  running flow either, so its coverage is visible from nowhere at all. No flow in
  this repository declares one today.
- **It offers no way to add the correspondence it just asked for.** That is a
  psql session against `enum_dictionary`, per *Filling the enum dictionary*
  below, and it bypasses the service's normalization.
- **A refusal by the external system never ends an enumeration.** The cursor does
  not move, the pass stays unfinished, and the same page may be asked for again.
  An empty page caused by a refusal is not the end of anything: read as one, the
  report would answer "everything is covered" at exactly the moment a credential
  was revoked half-way through (`CONN-21`).
- **It answers about the selection the document declares now.** A finished
  enumeration releases the document, so renaming or dropping a selection
  afterwards is the ordinary next thing an analyst does — and the pass row
  outlives it. Reading such a report is refused by name
  (`422 UNKNOWN_SELECTION`), the same answer an enumeration of it would get, and
  the stale pass is released by its own retention.

### Deployment settings

| property | default | what it decides |
| --- | --- | --- |
| `tasksyncronizer.coverage.records` | `500` | records one page reads, whatever the caller asks for |
| `tasksyncronizer.coverage.time` | `PT30S` | how long one page spends reading, checked between the connector's own pages |
| `tasksyncronizer.coverage.abandoned-after` | `PT30M` | how long after the **last requested page** an abandoned enumeration gives the document back |
| `tasksyncronizer.coverage.result-retention` | `P7D` | how long a finished result stays readable |
| `tasksyncronizer.coverage.report-values` | `1000` | how many distinct accumulated **values** one reading of the report carries — the most-met first |

All five are the deployment's, never a flow document's: the capability registers
no configuration section at all. A page size left to the caller would let one
request read a whole selection, and the two lifetimes are a property of these
nodes rather than of anybody's mapping.

The last one bounds the answer rather than the reading of the external system,
and it exists because the enumeration is paged for a reason that applies just as
much on the way back: a free-text field declared as an `enum` — one of the very
mistakes this report is asked to find — accumulates one row per distinct value of
the whole selection, and read whole, the answer naming the mistake is the answer
nothing can render. Only the **values** are bounded. Absences and document sites
are counted by the document rather than by the data, and one bound across all
three, ordered most-met-first, would drop the document sites first: they sit at
zero by construction, which is exactly the half of the answer nothing else in the
platform can give.

**The report is the third independent consumer of an external system's API**,
beside the poll cycle and the backfill, and the platform has no limiter over the
three of them. What keeps that from biting today is one measured fact rather than
a mechanism: coverage is never computed for a running flow, so a report never
competes with its own flow's cycle — only with the *other* flows of the same
deployment pointing at the same system.

## Steady-state change detection

Once a flow's backfill has read its source side through, the flow's
`POLL_MERGE_TICK` starts finding what changed. Three things an operator has to
know about it, none of which the platform can derive for itself.

### Setting the overlap window (Δ)

Every cycle queries from `watermark − Δ`, never from the watermark itself, so a
record that was committed before the last cycle's newest observation but became
*visible* only afterwards is still picked up. Δ is declared per selection, in the
flow's own document:

```json
"selections": {
  "task": {
    "changeDetection": { "overlapWindow": "PT5M" }
  }
}
```

Starting values, by what the connector talks to (D38):

| The connector queries | Suggested Δ | Why |
|---|---|---|
| the system's primary store, over REST | `PT1M`–`PT2M` | Little between a commit and its visibility beyond transaction visibility itself. |
| a search index, or a read replica | `PT5M`–`PT15M` | Index refresh and replication lag are both larger and far more variable, and both spike under load. |

The default is `PT5M` — wide enough to cover the whole of the first class with
margin, and the honest direction to err in. **Widening Δ costs re-delivery,
which is always safe; narrowing it past the real lag loses records silently.**
That asymmetry is the whole reason the number is worth thinking about: a record
missed because the window was too narrow never reaches the engine, so nothing
downstream can notice, report or retry it.

Δ and the poll interval are independent (D62). The interval says how often the
engine looks; Δ says how far back each look reaches. Widening one does not
change what the other does.

### A side the flow does not poll

A side can be declared unpolled in the flow's own document (`FC-10`, D139):

```json
"sides": {
  "A": { "connector": "sferaTasks", "own": true, "polled": false },
  "B": { "connector": "msTfs" }
}
```

That closes the **direction out of the side**, not one call. The cycle never
lists it for changes, and nothing found on it travels to the other side — not a
field, not a link, not an attachment, not a comment, not a deletion. That includes
what was already on its way when the flag was set: a link change owed to the
other side and an attachment reference taken in stay in their carriers and
travel once the flag comes back. The side is
still written to, read back after a write, read as the counterpart in a
comparison, enumerated by the reconciliation pass, and its access is checked at
activation, so its credentials have to stay valid. Only the organization's own
side may be declared so: the external side is the initial load's only source,
and a document making it unpolled is refused by name (`FC-11`). All five
documents under `config/flows/` declare «Сфера» this way.

**Turning it off and back on** is an ordinary document edit, and therefore
stop → replace → start like every other (D127). Nothing has to be deleted: the
side's `read` section, its `scope` and the other side's `write` section stay in
the document as they are, doing nothing while the flag is off and working again
the moment it is removed. The side's watermark row is **kept** — it is the same
enumeration, suspended — so the first cycle after the flag comes back asks from
the stored watermark less Δ, not from the beginning of time. The catch-up is as
large as the gap: every record of that side edited while it was off is read
again, spread over as many cycles as the record budget takes. Re-delivery is
safe (D4); expect the volume, not a problem.

**What an operator sees meanwhile.** The flow screen keeps showing the side's
watermark row, marked «сторона не опрашивается»: its time is where polling will
resume, not a lag. `v_flow_health.oldest_watermark` leaves that row out, and the
staleness gauge is not published for it — so none of the three places reads the
suspended side as a flow that stopped polling. The D69 sweep leaves that side's
suppressed pairs suppressed and stamps them in one statement, with one `INFO`
line per flow and side saying how many; it raises no incident about them.

**What happens to an edit made directly in the own system while the flag is
off.** It is not found by polling. The cycle may still *see* it — when the
external record of the same pair moves, the counterpart is read — and then it is
compared, marked as observed and **left outstanding**: not carried to TFS, and
not overwritten from TFS either. If somebody edited the same field in TFS as
well, that is a divergence of both sides: the pair goes to `NEEDS_ATTENTION` with
a `BOTH_SIDES_DIVERGED` incident per field, because the flag declares no master.
Everything outstanding travels once the flag comes back. Nor is such an edit
erased by a deletion made in TFS: the deletion check looks at every field a
declared direction would carry, the direction the flag closed included, so while
the edit is outstanding a deletion of the TFS counterpart is presented as
`DELETE_CONTESTED` rather than carried (`DEL-7`). A deletion made in the own
system is found and recorded by the reconciliation pass, and carried only after
the flag comes back (`DEL-11.4`).

**What the save path refuses around it.** A side the flow polls must declare a
`read` section (`MAP-21`), and the side opposite it must declare at least one
`write` (`MAP-22`) — otherwise the flow would read a side whose records it can do
nothing with. An empty section counts as absent; an entry guarded by `when`
counts as declared. The way to make a flow one-way is the flag on the source
side, never a one-field `write` added to the receiver to get past the check —
that brings back exactly the empty draft and the `PENDING` pair the flag exists
to prevent.

### Reading the metrics

| Metric | What it is | What it means |
|---|---|---|
| `change_detection.detection_lag` | Timer, tagged by flow, selection and side. How far behind the previous cycle's watermark a **newly discovered** record sat. | Its distribution is bounded on the right by Δ, by construction. Watch the shape, not the mean. |
| `change_detection.watermark_age` | Gauge, tagged by flow, selection, side and scope. `now() − watermark`, read at scrape time. | Steady-state noise is roughly the poll interval plus the source's own quiet periods. |
| `change_detection.propagation_target` | Gauge, tagged by flow. What that flow declared it is aiming at (N7). | Published so the comparison against `watermark_age` is one expression, not a number to remember. |

**A `detection_lag` distribution piling up against Δ is a data-loss signal, not
a busy system.** It says records are arriving at the very edge of the window,
which means the source's real visibility lag has grown to about Δ — and records
whose lag exceeded it were not delivered at all. Widen Δ for that selection. In
ordinary steady state the distribution sits well left of Δ and is not
edge-heavy; a healthy flow rarely populates the right-hand tail at all, because
only records the window *rescued* enter this metric.

It is a lagging indicator, and deliberately paired with the other one: by the
time the distribution has shifted, records may have been lost for a while.

**`watermark_age` growing steadily for one flow's row means polling has
stopped** (D43) — a stalled job, a held lock, an external system that is not
answering. Alert on it; this is the signal that catches the abrupt failure the
lag distribution cannot see, because a cycle that has stopped publishes no lags
at all and "no lags" reads exactly like "nothing is wrong". Compare it against
that flow's `propagation_target` to see whether the flow is meeting the delay it
declared; if it is not, the lever is this deployment's
`tasksyncronizer.activation.poll-merge-interval`, since a flow declares a target
but no lever of its own.

Two things about that alert an operator has to know, because neither is visible
from the series alone:

- **Stopping a flow drops its meters**, so its series disappear rather than
  going on growing — otherwise the alert would say the same thing about a flow
  doing exactly what it was told as about a flow that broke. A meter registry is
  one process's, though, and a flow is stopped through whichever node served the
  request: on a multi-node deployment the *other* nodes keep publishing the last
  value they held until they are restarted. If an alert fires for a flow you
  know is stopped, that is what it is, and a rolling restart clears it.
- **`watermark_age` is derived from the data, not from the clock**, so a
  selection whose source has genuinely not changed for a week reads as a week
  stale — correctly. Alert on the *rate of growth against the poll interval*
  rather than on an absolute age, or a quiet source is indistinguishable from a
  stopped one. The log line about a flow missing its declared target is
  deliberately narrower: it is only written on a cycle that actually found
  something newer than its own watermark, for the same reason.

The row's `advanced_at` column is the other half of that reading: it is written
on **every** cycle, including one that observed nothing, so a row whose
`watermark` is a week old but whose `advanced_at` is a minute old is a quiet
source, and one where both are a week old is a flow that stopped polling.

### What is applied, what is stopped, and the rewind that closes the old window

**A change to an already-paired record is now carried to its counterpart.** The
tick compares each side's current canonical value against the pair's snapshot,
field by field:

- **Neither side moved** — nothing is written, nothing is raised, and the record
  is indistinguishable in the tick's journal from one that was never read.
- **One side moved** — the value travels to the other side as a patch of that
  direction's mapping. No side is declared master for this and none is needed:
  the direction comes from the data.
- **Both sides moved, to the same value** — nothing travels, and only the pair's
  snapshot catches up. This is what an interruption between an external write
  and its snapshot advance leaves behind, and it is deliberately not presented
  as a conflict: the two systems agree.
- **Both sides moved, differently** — nothing is written on either side, the
  pair goes to `NEEDS_ATTENTION`, and one incident is raised naming every field
  that diverged. See below.

Fields are independent. A pair with one contested field and one uncontested one
carries the second and stops on the first; the pair still ends in
`NEEDS_ATTENTION`, because something is still owed to it.

**What the snapshot advances by is what was *applied*, never what the source
holds.** After a write the receiving side is read back and its canonical state
is what the snapshot records, so that the platform's own write shows up on the
next poll as an echo rather than as somebody's edit. Where the receiving side
declares no `read` for a field there is nothing to read back and the value that
was sent is recorded instead.

Two cases that look like that one and are not, because in both of them nothing
is known about what the receiver holds:

- **A field the computed patch did not carry.** A patch that went out is not the
  plan that was made — a field with no `write` entry on the receiving side, or
  one the mapping could not resolve, is dropped from the patch while the rest of
  it travels. Those fields stay outstanding and are offered again next cycle.
- **A `get` that comes back empty straight after a successful write.** That is a
  replica or an index still catching up, or a refusal misread as an absence — it
  is not an account of what the record now holds, so nothing advances for that
  record at all. A `WARN` names the flow, the side and the fields left
  outstanding.

**One consequence of that, worth knowing before you meet it.** If a mapping does
not round-trip — the receiving system stores a value that canonizes to something
other than what was written, and the sending side keeps canonizing to the
original — then that record is written again on every cycle, for ever. Neither
side is corrupted and nothing is lost; it is a wasted write per record per
cycle. The platform says so once per flow and field, at `WARN`:

```
Flow <id>: 'status' canonizes differently on side B after being written to it,
so this flow will write that field again on every cycle. The mapping does not
round-trip
```

The fix is in the flow's document — usually a `read` expression that normalizes
what the `write` expression sends — and not in the data.

**What is still not applied**, and is owed to other capabilities:

- **A link field whose pair has no baseline for its links**, where the two sides
  name different sets. Without a baseline what one side removed cannot be told
  from what the other added, so neither the elementwise merge nor master has
  anything to decide; the pair is presented under `errorType: NoLinkBaseline`.
  A link set both sides edited is otherwise *not* a divergence: a `many` field
  is merged element by element, and a single link or a `strict` set goes to
  master like a scalar (see *Declaring a master*).
- **A deletion.** "Absent" takes part in the comparison like any other value, so
  a record edited on one side and deleted on the other is a divergence and is
  presented as one. But a deletion that *nobody* disputes is not carried: the
  mechanics of performing one belong to `deletions`. The snapshot keeps such a
  field outstanding, so it travels on the day there is something to carry it
  with.
- **A tie-break.** There is no master, so a divergence is presented and never
  resolved. That is `conflict-resolution`'s.
- **A field only one side maps.** A canonical field the other side declares no
  `read` for is *unknown* there rather than absent there, so that side never
  counts as having moved it. This matters more than it sounds: the shipped flows
  declare nineteen TFS fields the own system does not map at all (`updateDate`,
  `workItemChangedDate`, `stateChangeDate`, and the rest of what TFS stamps on
  every edit). Read as absences, each of them would make the first edit of any
  record look like the two sides moving apart.
- **A field nothing can carry.** If no direction of the flow has a `write` for a
  canonical field on the side that would receive it, that field is outside the
  comparison altogether, like a link field. There is no outcome for it but
  "nothing was done".

### `BOTH_SIDES_DIVERGED`, and why the platform does not pick a side

The incident names the pair, one diverged field, and nothing else. It is **one
row per field**: a pair that diverged on three of them raises three rows, all
naming that pair. That is not the same as counting the record three times. The
threshold counts *distinct pairs* within one cause (OPS-11), and a cause is a
classifier plus the hash of its detail — so a row naming the whole *set* of
fields would give a pair that diverged on `{title}` a different cause from one
that diverged on `{title, status}`: every record its own cause, holding exactly
one pair, no threshold ever reached however many pairs are stuck, and no spike
in `v_incidents_by_cause`. With a field per row, a pair counts once against each
of its causes, and `BOTH_SIDES_DIVERGED on 40 pairs` in a stop reason means
forty records diverged on that one field.

The platform does not choose between the two values **unless the flow declares
a master**, and even then only where the winning value can actually be written.
"The side the change came from wins" is a declaration of master made outside the
section where master is declared — without immutability, without the journal of
what it destroyed and without the count that makes it auditable — and it
silently erases whichever edit lost. So on a flow that declares nothing,
somebody has to look; on a flow that declares one, see *Declaring a master*
below, and note that the incident's `errorType` says which of the two you are
looking at.

**The detail carries `errorType`, and that is where the reason lives.** The
values are `NoMasterDeclared` (this flow declares none, so nothing was asked),
`NoLinkBaseline` (a link field of a pair whose links have no baseline, and whose
sides name different sets — there is nothing to tell a removal from an addition
by), `MasterWinsByAbsence` (master's win means clearing a field or deleting a
record, which belongs to `deletions`) and `DirectionSuppressed` (the way master's
value would have travelled is closed on this record — by a skip rule, by the
polling flag, or because the receiving side declares no `write` for that field).
"Master edited while the other side's record went" is **not** among them: that
is a question about whether the record exists, decided once for the record — a
restore, or `DELETE_CONTESTED` where the flow declares none (*Restoring a
record*, below). They are four different investigations and they group apart in
`v_incidents_by_cause`,
which is the whole reason the explanation is not in the message text: a message
is hashed into the fingerprint, so rewording one splits the cause in two.

What an operator does with one:

1. Open the pair (the card takes a record identifier — see below), press
   **Прочитать обе стороны** and read the comparison block.
2. On a residue with `NoMasterDeclared` or `NoLinkBaseline`, write why in
   **Почему** and press **Оставить A** or **Оставить B** on the field's row
   (`TAKE_SIDE`, DEC-2, D153). It is a one-off master of that one field of that
   one pair, not a declaration: the next edit of the field on both sides is a
   divergence again. The decision carries the hashes the block showed, and the
   tick carries it out only if its re-read finds the same values — a side edited
   again since the click makes it `STALE` and nothing is written over an edit
   nobody saw (DEC-6). What the losing side held goes to the journal of
   destroyed values as `OPERATOR_CHOICE`, which the counts of master resolutions
   do not read. On a link field of a pair with no links baseline the chosen
   side's set stands whole, and the baseline is set for every link field at once
   — so where two link fields of one pair diverge, the first decision waits for
   the second rather than being refused.
3. `DirectionSuppressed` and `MasterWinsByAbsence` are refused on submission:
   the first would be writing into a direction the document closed, the second
   clearing a field, which nothing on this path does. For those, and on a
   deployment without the console's surface (D59), the way is still the manual
   one: make the two sides agree by editing one of them in its own system, then
   accept a `RETRY_CAUSE` on the incident; the next tick re-compares, agreeing
   sides produce no divergence, the pair returns to `SYNCED` and the incident
   closes.

A **stopped** flow applies no decision and re-compares nothing, because both are
work a tick does and a stopped flow has no ticks.

One case where a divergence is deliberately *not* raised: if a skip rule
suppresses **every** direction of that record, there is nothing to present — an
operator would be choosing between two outcomes the flow may not perform, and
the pair would leave `SYNCED` for good over it. The fields stay outstanding and
the divergence is found again by the first tick on which the rule no longer
matches. One direction suppressed and the other open is *not* that case: the
divergence is presented as usual, because carrying the open direction's value
over the other side's edit is precisely the master rule the platform does not
have.

### A creation the receiving system refused

When the system a flow writes to refuses to create a counterpart — a required
value the mapping did not supply, a dictionary with no row for a value, a field
it does not have, a right the integration account lacks — the connector names
that refusal, and the platform files it against the pair (`IL-8.5`, D149):

- the pair goes to `ERROR` and carries the permit to create
  (`entity_pair.create_permitted_at`) — the platform's record that no `create`
  that could have written stands behind it;
- the incident is `CREATE_REFUSED` (a field refusal is `FIELD_MISSING` naming
  the field, a refusal on rights is `PERMISSION_DENIED`). Its detail names the
  refusal's **type** and never the system's text, so every such refusal of one
  flow and side is **one** cause — look in the node's log, at `WARN`, for what
  the system actually said about each record;
- the load and the poll go on with the next record.

What an operator does with one:

1. Read the refusal in the log and fix its cause — in the mapping, in the enum
   dictionary, in the record at its source, or in the account's rights.
2. If the fix was an edit of the flow's document (stop → replace → start), do
   nothing more: D69's pull puts the pairs back to work by itself (`OPS-10.1`).
   Otherwise accept one `RETRY_CAUSE` on the incident; it releases every pair of
   that cause.
3. The next backfill batch reads each such record **addressed** and creates it
   again (`IL-21`). A cause that is still there puts the pair back in `ERROR`
   under the same incident, at the price of one `create` per pair per decision.
   A source record gone meanwhile releases the reservation.

`INITIAL_LOAD` keeps ticking after a flow's backfill is done precisely so this
can happen, and a **stopped** flow does none of it.

**`CREATE_UNCONFIRMED` is not this, and a retry does nothing for it.** It says
a `create` was issued and its outcome is unknown: it may have written a record
whose id was never recorded (`IL-8.2`), so creating again could make a
duplicate. It is raised about such a pair and no other — a pair whose `create`
was never issued carries the permit and is created, not reported (`OPS-5.6`). The console answers a `RETRY_CAUSE` on it
with `409 RETRY_NOT_APPLICABLE` and offers no button (`OPS-26`); look in the target
system for the record instead. There is no form of decision that settles one yet
— "there is no counterpart" and "the counterpart is this record" are both owed to
`seed-entity-pairs`.

### A record a skip rule suppressed, once the rule stops matching

A record a skip rule suppresses leaves its pair in `SKIPPED`. When the rule stops
matching it — the record changed, or the rule was edited or removed (stop →
replace → start) — the pair returns to `PENDING` **carrying the permit to
create**, and its counterpart is created without anybody pressing anything
(`PAIR-7`, `CD-5`):

- a record delivered by the poll is judged again where it arrives and created in
  the same delivery;
- a record nobody lists any more — edited long before the watermark — is read by
  the tick's sweep over suppressed pairs after the document changed, and created
  in the same tick; the tick's log says how many at `INFO`;
- where that creation did not happen (a transient failure, the tick's deadline,
  a restart), the next backfill batch creates the pair by an addressed read,
  exactly as it does a refused creation that was retried.

No `CREATE_UNCONFIRMED` is raised about such a pair: no `create` had been issued
for it. Pairs a rule released **before** `V41` did not get the permit and stay
where they are (see *Upgrading*).

### Declaring a master, and what it does not do

A flow may declare which of its two sides wins when **both** of them have moved
away from what the pair last agreed. It is one optional section of the flow's
document:

```json
{"master": {"side": "B"}}
```

**It breaks a tie and nothing else.** A change exactly one side made travels
exactly as it would without the declaration, in either direction — declaring a
master does not turn the flow into a one-way replication, and it does not touch
a field nobody disputed on a record where some other field is disputed. What it
decides is the fields where both sides moved, and only those.

**A link field reaches it only where the field is one value.** A single link
(`cardinality: one`) and a set declared `mergeStrategy: strict` are settled like
a scalar: master's set is written to the other side and the other side's set —
as the identifiers of the pairs it named — goes into the journal below. An
emptied link on master's side wins too: removing a link is an ordinary write,
so this is not the "win by an absence" that stays unresolved for a field. A
`many` field merged elementwise (the default) never reaches master at all —
both sides' edits are kept, and nothing is journalled or counted. Two things
are particular to links. The write is made by the link pass rather than by the
comparison, so the journal row is confirmed when that pass has written master's
set and read it back — ordinarily in the same tick, later if the pass's budget
ran out. And where master's set names a record that has no pair yet, nothing is
decided and nothing is journalled: the pair waits for that record like any link
does, master's side is read again on each tick until it arrives, and the
decision is taken on the tick that can carry it out.

**No timestamps are compared, ever.** Because the master is constant for the
flow, the platform never asks which edit is newer or whose clock to trust — a
question a polling transport cannot answer honestly anyway. There is no
clock-skew case to reason about here, and there is no setting that would
introduce one.

**Every value it overwrites is kept.** A resolution writes a row into
`discarded_value` *before* the external write and marks it confirmed after, so a
node that stops in between leaves an unconfirmed row — evidence that the
decision was taken, not that the write landed. The rows are keyed by flow,
selection, pair, canonical field and moment; they hold the **canonical** value
and never the external system's native one; and they have **no foreign key on
`entity_pair`**, deliberately, so that a pair turned into a tombstone by a
carried deletion does not take the only copy of the erased work with it when the
retention sweep removes it. There is no retention on the journal itself, and
that is not an oversight: it is the one copy of work that was destroyed, and its
volume growing is the signal, not a reason to add a cleanup pass.

**How often it has fired**, by flow and by field. `v_flow_health` carries the
same numbers as columns — `master_events`, `worst_master_field` and its count —
and the conflict console shows the rows themselves, on the pair card and as the
flow's **Уничтоженное** tab. The SQL below stays the way in without a surface
(D59), and a test holds it to the view's numbers on the same rows:

```sql
select canon_field, count(*) as resolutions
  from discarded_value
 where flow_id = '<flow id>'
   and confirmed_at is not null
   and kind in ('MASTER_RESOLUTION', 'REPLAY_STOPPED')
 group by canon_field
 order by resolutions desc;
```

A carried master **deletion** is counted apart, because it is the one row shape
whose unit is not the row — it writes one per field of the record it destroyed,
so counted with the others a record of twenty fields would read as twenty
resolutions. The rows of one deletion share their moment, so the event is
`(pair_id, at)`:

```sql
select count(distinct (pair_id, at)) as deletions_carried
  from discarded_value
 where flow_id = '<flow id>'
   and confirmed_at is not null
   and kind = 'MASTER_DELETION';
```

and to read what one pair lost:

```sql
select at, canon_field, kind, value
  from discarded_value
 where pair_id = '<pair id>'
 order by at desc;
```

**A threshold, if you want one** (`OCC-2`, N9, D73). The section takes an
optional `alert`:

```json
{"master": {"side": "B", "alert": {"eventsPerField": 20, "window": "P7D"}}}
```

It is applied to **every field separately** — the organisational problem D73
means is nearly always one field the two systems' people agreed on differently,
and a sum over the flow would dilute it. `window` is an ISO-8601 duration of days
and time (`P7D`, `PT12H`; months and years are refused, because the two readers
of the key would measure a month differently, and each component takes at most
six digits, because the view subtracts the window from now and a longer one would
fall out of a timestamp's range), and it is required beside the number, which is
at most 2147483647: a count over the flow's life only grows and would cross any threshold
once and for ever. When a tick confirms an event after which a field's count over
the window is **above** the number, it writes one `WARN` naming the flow, the
field, the count and the threshold — never a value — and
`v_flow_health.master_alert_exceeded` reads true. That is all it does: it raises
no incident and never stops the flow, because the growth is a disagreement between
people rather than a defect of a record, and the incident threshold (`OPS-11`)
would stop a flow on a signal that breaks nothing. Without the key there is no
threshold and no default; the columns are still filled, over all time. Stopped
batches of replayed revisions count in any flow (`RR-6`); fields a cross-flow
lookup drives (D103) never do; a carried deletion is one event of the flow and
none of any field.

Unconfirmed rows are excluded from both counts on purpose. `kind` is
`MASTER_RESOLUTION` for a value master overwrote, `MASTER_DELETION` for a field
of a record a carried master deletion destroyed, and `REPLAY_STOPPED` for a
batch of accumulated revisions that stopped because the target had moved — the
last carries no value, because nothing was overwritten, and it is here so that
"how often has this happened" stays one table rather than a counter beside it.

**What a declaration does to what has already accumulated** (`CR-13.3`). Saving
the document moves `config_version`, and D69's pull re-evaluates the incidents
raised under the previous version: it puts their pairs back to work and **owes
each an addressed re-read** (D150), which the poll tick carries out within its own
budget. The record reaches the master rule on that read, whatever the watermark
says — so a declaration does resolve the pairs that were waiting for one, a tick
or a few after the flow is started again. The platform still never rewinds a
cursor on its own; `REWIND_WATERMARK` is for records no incident stands behind.
The same path carries a `restore` declared later: pairs presented as
`DELETE_CONTESTED` with `RestoreNotEnabled` are re-read and restored (`RST-2.4`).
And the incident stays open until something actually carries the change through
— closing it on the strength of the retry alone is forbidden.

**Two documents the save path refuses.** Moving master to the other side on a
flow that already has an `entity_pair` row is refused by name: a pair's snapshot
is the state the two sides agreed under the master in force when it was written,
so moving it over existing pairs needs those pairs rebased — and no operator
action rebases anything today. Dropping the section on such a flow is refused for
the same reason, because `A` → none → `B` in two saves is the same move. The
other refusal is a master declared on a side out of which a selection opens no
direction (the side is not polled, or the opposite side declares no `write`):
such a declaration names a winner whose value cannot be written anywhere, and
accepting it would mean a setting that changes nothing and says so to nobody.

**Declaring one for the first time is always accepted**, however many pairs the
flow has. That is the ordinary case: every flow this exists for is already
running and already accumulating divergences.

**A flow that declares no master is unchanged in every respect.**

### A record the receiving system refuses, on its own

Some refusals are about one record and will never succeed: a native field name
that system does not have, or a right the integration account is short of on
that record alone. Left to travel, such a refusal takes the whole poll of that
`(selection, side)` down with it — and the next cycle re-reads the same window,
reaches the same record and falls over again, so **nothing behind that record is
ever detected**.

So a refusal the connector *named* is filed against that pair, the pair moves to
`ERROR`, and the cycle carries on with the rest of the window. It reads like any
other pair-level incident, is counted by the threshold, and is cleared with a
`RETRY_CAUSE` decision once the cause is fixed.

A permanent refusal the connector could **not** name is filed the same way,
under `WRITE_REFUSED`, with the refusal's type in `errorType`; what the system
actually said is in the `WARN` line that filed it, never in the incident — that
text names the record it refused, and a detail is hashed into the cause
fingerprint, so one outage would read as a hundred causes of one pair each.
Until #90 such a refusal was let go on the belief that the flow-level boundary
would file it; that boundary files only the refusals it can name, so it raised
nothing at all, failed the whole tick on every interval and held the flow still
for as long as the record stood. A refusal met on every record alike — an
endpoint that is broken, not a record that is wrong — parks pairs one by one
under one cause, and a declared threshold (`OPS-11`) stops the flow on it.

What still travels as before: a **transient** refusal (the watermark is not
advanced and the next cycle re-reads the window — which is what a retry is for),
and a refused credential, which is about the account and not the record and is
filed at the level of the flow.

### Winding a flow's watermark back

**Why it exists.** `change-detection` shipped before the applying half. In that
period a change to an already-paired record was detected, counted and passed
over — while the watermark advanced past it, which was the right call (held back
at the first paired record it would have stopped for ever, since after a
backfill nearly everything is paired). The consequence is bounded and datable:
**edits made to paired records between the day a flow started polling and the
day `change-application` was deployed are behind the cursor and will not be
found again.**

**The remedy is a named decision, not a lever.** A cursor that moves backwards
without the operator knowing is indistinguishable from a lost cursor, so the
rewind carries its own bound and its own reason, both required, and lands in the
operator journal as `WATERMARK_REWOUND`:

```
POST /api/console/flows/{flowId}/watermark-rewind
{"bound": "2026-09-04T00:00:00Z",
 "reason": "change-application deployed; re-reading the window CD-19 left"}
```

It answers `202`: like every other decision, the row records an intention and
the flow's own tick applies it under the flow's advisory lock. A rewind with no
bound, or an unparseable one, is refused with `400` rather than applied to some
default. It is the one form of decision that is about the **flow** rather than
about a cause, so it names no incident, and applying it does not end in one pair
being reworked.

**It is safe by construction**: re-reading records the engine has already
handled leaves the system exactly as it was (D4), and the comparison against
each pair's snapshot finds nothing outstanding for the ones that were already
carried. It only ever moves a cursor **backwards** — a bound later than a
stored watermark leaves that row alone, so a rewind can never skip a window.

Pick the bound at or before the moment the flow's backfill finished. Re-reading
costs one pass; reading too little cannot be undone. There is no need to stop
the flow first.

**It is for changes no incident stands behind, and only for those.** A cause
somebody fixed — a correspondence added to the dictionary, a right granted, a
record corrected — is carried out by one `RETRY_CAUSE` on its incident: that
owes each pair of the cause an addressed read, and nothing else is re-read
(D150). A rewind reaching the same records is named per flow and side and
re-reads everything behind its bound with them.

### Carrying accumulated history revision by revision

**Off unless a flow asks for it.** Ordinary steady-state synchronization carries
a record's *latest* state: whatever happened between two polls arrives as one
update. Two situations make that wrong rather than merely lossy — a receiving
system whose status model refuses a jump between non-adjacent statuses (the
write is *rejected*, not just poorer), and an integration that may not lose the
transitions in between. A selection may ask for those transitions to be carried
one at a time:

```json
"selections": {"task": {"revisionReplay": {"replayUpdateRevisions": true}, "mappings": { … }}}
```

Its own section, per selection, and `false` where nothing declares it. **Turn it
on only where one of those two situations applies**: unlike the replay at
creation, which runs once at a fixed price, this one runs on every cycle where a
record gained more than one revision, and costs one `update` per revision for as
long as the flag is on.

**It does nothing unless the side the record was read from keeps a history.**
The flag is accepted either way — which connectors a deployment serves is a
property of these nodes rather than of the document, so a save is never refused
on it — and a flow that asks for a replay from a connector declaring no
`supportsRevisions` gets one `WARN` per flow, selection and side saying the flag
is inert, and its changes travel collapsed exactly as before. Today only
`msTfs` declares a history; `sferaTasks` does not (its per-version read is
broken upstream), so a flow between them can replay changes made **in TFS** and
not changes made in the own system.

**A flow whose two systems both keep a history replays neither**, and says so
once per flow and selection. Replay progress is keyed by identifier alone, so
two records with the same identifier on opposite sides would share one anchor —
and two numeric identifier spaces meeting on `1234` is ordinary. Nothing is
lost: such a flow's changes travel collapsed, as they did before.

**What a cycle does.** With the flag on, a paired record whose source has gained
more than one revision since the last one carried is replayed: each revision's
state is read, the patch from the pair's snapshot to it is computed through the
flow's own mapping, and it is written on its own. Exactly one new revision is an
ordinary update — there is no batch to speak of. Before each revision the
counterpart is read and compared three ways, as any other change is: the pair's
snapshot, the state the revision carries, and what the counterpart holds now.

**A batch stops at the first revision it cannot apply, and never continues
blindly.** Two things stop it, and they stop it identically:

- the counterpart has moved away from what the pair agreed — somebody edited it
  directly, or a mapping does not survive a round trip (see below);
- one of the two systems refused — a timeout, a 4xx or 5xx, a validation the
  receiving system performs.

Everything applied before the stop **stays applied** and is never replayed: each
applied revision moves the pair's snapshot and its `last_applied_revision` in one
commit. The pair goes to `NEEDS_ATTENTION` with one
`REVISION_REPLAY_BLOCKED` incident naming the revision it stopped at, and
`errorType` distinguishing the two causes (`TargetDiverged`, or the refusal's own
class). **What the external system actually said about that one request is in
the flow's log, not in the incident** — with its stack trace, where it is worth
more. A detail is hashed whole into the fingerprint the threshold groups by, and
wording that names the record would give every pair a cause of its own: one
outage would read as a hundred unrelated causes in `v_incidents_by_cause`, and
the threshold would never fire.

**Two ways out, and the platform takes neither on its own.**

- *The cause is gone* — the direct edit reconciled, the right granted, the
  system back. `RETRY_CAUSE` on the incident, and the next cycle carries on from
  the revision after the checkpoint. Nothing already applied is applied twice,
  and the batch does not start over.
- *The revision itself cannot be expressed there* — the source passed through a
  status the receiving system has no equivalent for. `SKIP_REVISION` naming that
  revision moves the anchor past it without ever writing it, and the history
  after it goes on being carried.

```
POST /api/console/incidents/{incidentId}/decisions
{"action": "SKIP_REVISION", "revision": "..."}
```

The revision to name is in the incident's own detail. Both forms are decisions
like any other: accepted immediately, applied by the flow's next tick under its
advisory lock — so **a stopped flow applies neither**.

**The one stop where the detail's revision is not the one to name.** A source
that prunes its audit trail can drop the very revision this pair's history was
carried up to; the batch then stops before it begins, with `errorType`
`AnchorNotInHistory` and the *anchor* in `revision`. That revision is already
applied — `SKIP_REVISION` naming it records what is already recorded, and the
next cycle fails identically. Name a revision the source **does** still hold
instead (the oldest of them loses the least); the revisions before it are gone
from the source and can be carried by nothing. The incident's own message says
so, and the `errorType` is what tells this case apart on the console.

**The other stop that names the anchor, and it means the opposite.** A source
may serve the record and refuse its *history* — an integration account whose
right to read revisions was taken away after the anchor was established. The
batch stops before it begins, the anchor in `revision` again, but with the
refusal's own class in `errorType` rather than `AnchorNotInHistory`. Here the
history is **intact and merely unread**, so the way out is the right restored
and `RETRY_CAUSE`; a `SKIP_REVISION` would give up revisions nothing has lost.
The incident's message says which of the two cases it is — read `errorType`
before naming a revision. (The same refusal on a pair that has *no* anchor yet
is not this: it is filed as `PERMISSION_DENIED`, leaves the pair alone, and lets
the change travel collapsed, because there is no unplayed remainder to protect.)

**A rule that suppresses the direction suppresses the batch.** `skipRules` are
consulted before a history is replayed, against the record as its own system
holds it, exactly as they are on the ordinary path (`D106`, `CD-7`): a flow that
suppresses `toExternal` for closed projects does not start carrying them the
first cycle one of them happens to have gained two revisions. Nothing is
recorded as carried either, so the accumulated revisions travel on the first
cycle the rule stops matching.

**What a cycle does not do costs nothing.** A record the overlap window
re-delivered unchanged — the platform's own write coming back, most often — is
not asked for its history at all: the pair's snapshot is compared against the
record already in hand first, and only a record that has moved costs a
`listRevisions`. One consequence is worth knowing: a record whose revisions
cancel out between two cycles is not replayed on that cycle. The anchor stays
where it is, so those revisions are still owed, and they travel with the batch
of the first cycle on which the record has in fact moved.

**A pair that predates the flag is anchored where it stands.** Turning the flag
on does not replay a record's whole past: a pair with no recorded progress takes
the source's newest revision as its anchor, travels that cycle the ordinary way,
and is replayed from the next revision on. Replaying a history the counterpart
has already been through would rewrite it from behind. Establishing that anchor
is the one moment the source is asked for a whole history, and an account that
may read records but not their revisions is found out here: it is filed as
`PERMISSION_DENIED` against the pair rather than logged, the pair is left where
it is, and the record's change travels collapsed — the flag is inert for that
flow until the right is granted.

**A batch that ran through is still handed to the ordinary path.** A replay
carries a record's *fields* and never its links (`D29`), so the comparison of
the pair's links — and the carrier row a link change produces — happen after the
last revision, in the same tick. In the ordinary case that costs nothing: the
record stands exactly where the last applied revision left the snapshot.

**A mapping that does not round-trip stops a replay.** Where the receiving
system stores a value that canonizes to something other than what was sent —
trimmed, normalized, truncated — the comparison before each revision reads that
back as the counterpart having moved, and the batch stops with
`TargetDiverged` naming the field. It is the same defect that, on the ordinary
path, costs one wasted write per cycle and is reported at `WARN` rather than
filed (`APL-6`); a replay cannot carry on past it, because laying a history over
a counterpart the platform can no longer predict is exactly what stopping
exists to prevent. Fix the mapping — the incident names the field.

**What is *not* here.** Rebasing (`D48`) must leave a pair with an open,
undecided `REVISION_REPLAY_BLOCKED` alone: its snapshot holds a history that is
only half carried, and realigning it would take the part for the whole. The
rule is enforced in the operation itself — it refuses to produce a plan for such
a pair — but there is no rebasing *pass* in the platform yet, and so nothing
publishes how many pairs a pass would have skipped.

## Deletions, and the reconciliation that is the only way one is found

**A deletion cannot be detected by polling, and that is a property of the
transport rather than a gap** (D22). `listChanged` answers "what changed since
T"; a record that is gone changes nothing and appears in no answer, so a
watermark cannot tell "deleted" from "unchanged". Neither system this platform
connects reports a tombstone either — sferaTasks makes a deleted entity
unreadable and absent from every listing, TFS moves a work item to the recycle
bin where it drops out of query results. So the platform learns of a deletion in
exactly one way: by **reconciling** what it believes exists against what a system
answers about it.

Reconciliation comes in two forms and both are reconciliation. The **bulk** form
is the pass below: it enumerates a side's identifiers and compares them with the
flow's pairs. The **addressed** form is one pair, one read — used when a write
comes back saying there is no such record. They differ in how a candidate is
found and in nothing else: the verdict in both comes from what the system
answers about that one record, never from its absence from a listing.

### Turning it on, per flow

Off unless a flow's document says otherwise, and nothing about the capability
runs for a flow that has not declared it — not the pass, not an enumeration, not
one external read:

```json
"deletions": {"transferDeletions": true}
```

Flow level, and `transferDeletions` is **required inside the section**: a
section that said nothing would have to be read as one of "on" or "off", and
both readings are wrong somewhere. Declared `false` is the same as not declared
at all.

**Turn it on deliberately.** A carried deletion cannot be undone by a retry, by
a rewind, or by anything else this platform offers. The four flows in this
repository do not declare it, and a release therefore changes nothing for them.

Neither the reconciliation interval nor its read budget is a key of that
section; a document declaring one is refused **by that name** at save time, for
the reason `pollInterval` is (CD-13): how much of an external system these nodes
are willing to read is the deployment's question.

### Reconciliation, and the asymmetry it creates

`tasksyncronizer.activation.reconciliation-interval` defaults to a day, against
a poll interval of a minute — roughly two orders of magnitude apart. **That gap
is the thing to plan around** (D75): field changes are noticed within minutes, a
deletion within a day, so a deletion is correspondingly likelier to meet an
independent edit on the other side than an ordinary field change is. A flow
between two systems people both edit will accumulate contested deletions in
proportion to that interval.

Neither direction of getting it wrong announces itself when you choose it. Too
long widens the window in which a deletion races an edit, and shows up a month
later as `DELETE_CONTESTED` piling up. Too short spends the external systems'
capacity enumerating identifiers that have not changed, and shows up as the poll
falling behind its own targets.

A flow that needs a tighter interval cannot declare one, exactly as it cannot
declare a tighter poll interval.

### What one pass does

Per flow, per selection, per **side** — both sides, including one the poll does
not read: a record erased in the receiving system otherwise leaves a pair
pointing at nothing, and every later tick writing to an identifier that is gone.

1. **Enumerate** the side's identifiers through `listIds`, accumulating them
   across as many ticks as the read budget takes. A selection is as large as its
   external system, and the pass holds the flow's advisory lock while it runs —
   a pass obliged to finish within one tick would be a flow that stops
   synchronizing for the duration of its reconciliation.
2. **Conclude nothing until the enumeration is complete.** A pass cut short
   half-way would call every pair it had not yet reached deleted — the whole
   selection at once.
3. **Compare** the flow's pairs against what was enumerated. A pair whose
   identifier did not come back is a *candidate*, which is not a deletion: the
   flow creates records on both sides for as long as the pass runs, so a page
   read early does not contain a record created late.
4. **Confirm** each candidate with one addressed read. Three outcomes, and the
   third is the one to know about: the record came back (not deleted), the read
   came back empty (deleted), or **the read was refused** — which concludes
   nothing at all. A work item whose team project was deleted refuses a read
   rather than answering empty, and a refusal by credentials arrives under the
   same status; read as an absence, either would report a whole selection as
   vanished. Such a candidate is left for the next pass, and a permanently
   unreadable one is filed against its pair so it is visible.
5. **Clean up** the tombstones whose retention has run out — a step of this same
   pass, under the same lock, rather than a job of its own.

A refusal never escapes the pass: candidates are confirmed one after another,
and one unreadable record must not end the reconciliation of a whole selection.

A selection whose backfill has not yet read its source side through is not
reconciled at all, for the reason it is not polled either.

### When a deletion travels, and when it is presented instead

A deletion confirmed on **both** sides is not a conflict: the pair becomes a
tombstone and nothing is written.

A deletion confirmed on **one** side travels to the other only when **both** of
these hold (D76):

- the surviving side still stands exactly where the pair's snapshot left it, and
- no poll tick observed that side changed since it was last reconciled through.

The two are not the same test and neither replaces the other. Snapshot equality
looks at what the side holds *now*, so it catches a divergence no tick ever saw
— on a side that is not polled, or when the budget went to another selection. An
observed change looks at what a tick *saw*, so it catches an edit that was
undone again: the net effect is back at the snapshot while somebody was working
in the record. Either failing gives the outcome every two-sided divergence gets
— nothing is written, and the pair is presented as `DELETE_CONTESTED`.

Where the flow declares a master, the row is decided rather than presented:
master's deletion is carried with the journal of what it destroyed, and master's
edit against the other side's deletion is a **restore** (*Restoring a record*,
below). What is still presented is named in the incident's `errorType`:
`SurvivorMoved` or `SurvivorObservedChanged` on a flow with no master,
`RestoreNotEnabled` where master's edit decided a restore the flow does not
declare, and `DirectionSuppressed` where the record would be re-created on a side
the flow cannot write to. The detail carries no record number — the incident's
external-id columns do — so a hundred of them of one reason are one cause, and a
declared threshold counts them.

**An operator decides a `DELETE_CONTESTED` for one pair from its card**
(`conflict-decisions`, D153), with one of two forms. **Перенести удаление**
(`CARRY_DELETION`) stands in for D76's unmet condition for that pair and nothing
else: it is offered on `SurvivorMoved` and `SurvivorObservedChanged`, carries the
hash of the surviving record as the comparison block showed it, and is carried
out by the same transfer under the same declarations — refused on submission
where the flow does not declare the transfer, the receiving connector serves no
deletion or the way into it is closed, and settled `STALE` where the survivor
was edited again since the click. What the survivor held goes to the journal as
`OPERATOR_DELETION`. **Восстановить запись** (`RESTORE_RECORD`) re-creates the
record on the side where it went, through the same rebinding and the same
creation door a declared `restore` uses, also on a flow that declares none, and
raises `ENTITY_RESTORED` the same way; it is offered on `RestoreNotEnabled`,
`RecordReturned`, `SurvivorMoved` and `SurvivorObservedChanged`, and refused on
`DirectionSuppressed`. There is deliberately no form deciding a whole cause of
them at once: that would destroy every edit under one fingerprint with one
click. Without the surface (D59) the way is the manual one: delete the survivor
or restore the deleted record in the external system, after which the next pass
finds both sides in agreement; or, for `RestoreNotEnabled`, declare `restore`
and let the pull re-read the pair. A flow declaring an incident threshold will
stop on an accumulation of them, which is the intended behaviour and not a
fault.

**The first pass of a flow has no predecessor**, so there is no "since the last
reconciliation" to measure against, and the decision rests on the snapshot
comparison alone — which is what the platform did before D76. That is a window
the release leaves behind, once per flow, and it closes with the first completed
pass.

### Where a deletion does not travel

- **To a side this flow never writes to.** A flow configured for a one-way
  export does not acquire the right to erase records in the other system, with
  `delete` as the first and immediately destructive write it ever made there.
  The deletion is found and recorded; the pair stays `SYNCED`, because the
  surviving record is alive.
- **From a side this flow does not poll** (`DEL-11.4`, D139). The pass still
  enumerates that side — a deletion there must be found even when it is not
  carried — and records it; the pair stays `SYNCED`, and the first pass after
  the flag comes back carries it like any other.
- **To a system whose connector declares it serves no deletion.** Read *before*
  the attempt rather than learnt from a refusal: `DELETE_NOT_SUPPORTED` is
  raised and the pair stays `SYNCED`.

### The tombstone, and what its retention is actually for

A pair whose record is gone from both sides is not deleted — it moves to
`DELETED` and stays a queryable row: it is found by the pair search, it has a
card, and it is counted in `v_flow_health.pairs_deleted`. It is also, once the
records are gone, the **only** account anywhere of what those two records were.

Retention defaults to thirty days, and what it buys is not history but
**recognizability**: while the tombstone stands, a record that comes back is
recognized as a return — the poll tick and the reconciliation pass both hand it
to the restore, which re-creates the other side or resumes the pair
(*Restoring a record*, below). Once the row is cleaned up, a returned record is
a record no pair names, and the ordinary creation path makes a counterpart for it
as for any new record — with no restore flag, no `ENTITY_RESTORED`, and no
memory of the pair it once had (`RST-3.5`). Restoring from a recycle bin is an
everyday operator action in TFS, so the figure is worth choosing rather than
inheriting: **it is the horizon of the platform's memory of a record**, and a flow
that does not want a record re-created automatically after it was deleted keeps
the retention longer. Longer keeps more rows alive for ever in a table built for
years of operation; shorter narrows the window in which a return is still
distinguishable from an arrival.

A tombstone past its retention is **not** cleaned up while either side is still
serving one of its records — checked against the enumeration the pass already
has in hand, at no extra read.

### What this pass does not do

§6.4 puts three obligations on reconciliation and this closes one of them.
Edits that do not move `updated_at`, and records back-dated into the past, are
**not** detected: that would mean reading every pair's content on every pass,
which is the read volume of a full reload, and neither system here behaves that
way. Stated so that nobody reads a completed pass as "the two systems agree".

## Restoring a record, and what a restore does not bring back

A restore re-creates a record on the side where it is gone, under a **new
number**, and binds the **same pair** to it (D77, D152). It happens in two ways:

- **Master edited, the other side's record went** (§6.1, `CR-5`). Met by the
  reconciliation pass of a flow carrying deletions, and by the poll tick of a flow
  that carries none, when the read of the counterpart comes back empty. It is one
  decision for the record — never a residue per field.
- **A record came back under a tombstone** (`RST-3`): restored from a recycle bin
  on one side, say. Found by the poll tick that delivers it and by the
  reconciliation pass whose enumeration serves its number again. No master takes
  part. Back on **both** sides, the pair simply resumes (`DELETED → SYNCED`) and
  the ordinary comparison runs against the snapshot the tombstone kept.

### Turning it on

```json
"restore": {"enabled": true}
```

A flow-level section, off unless declared, with the flag required inside it. It
is refused by the save path in a document that declares neither `master` nor a
transfer of deletions, because there it could never do anything (`RST-1.3`).

Off, nothing is re-created: master's edit against a deletion is presented as
`DELETE_CONTESTED` with `RestoreNotEnabled` and the pair waits in
`NEEDS_ATTENTION`; a record back under a tombstone leaves the pair **in
`DELETED`** with `DELETE_CONTESTED` / `RecordReturned`, and every later finding
only moves that incident's counter. The tombstone is kept rather than parked on
an operator on purpose: a pair in `NEEDS_ATTENTION` has a snapshot, a retry would
return it to `SYNCED` naming a record that is gone, and reconciliation would then
carry that "deletion" over the record that came back.

Where the side the record would be re-created on is not written by the flow, or
the side it would be read from is not polled, nothing is re-created either and
the reason is `DirectionSuppressed`.

### What happens, in order

1. **The rebinding**, one unit of work: the former number goes to the journal of
   former numbers; the pair forgets the lost side's number, its snapshot (values
   and links), its replay progress, its observed-change marks and re-read debts;
   the lost side's attachment and comment carrier rows go; the pair's own waits
   are closed; every pair linking to it loses it from its links baseline and owes
   its surviving side a re-read; and the pair gets the permit to create and moves
   to `PENDING`.
2. **The creation**, by the one creation path there is, in the same tick: the
   skip rules, the permit taken away before `create`, a named refusal parking the
   pair in `ERROR` with `CREATE_REFUSED`, an unnamed outcome reported as
   `CREATE_UNCONFIRMED`. The record is created from the surviving side's
   **current state** — never by replaying its history, even from a source that
   keeps one. Interrupted, the pass that creates permitted pairs finishes it.
3. **`ENTITY_RESTORED`** is raised when the new number is recorded, naming the
   side and the reason (`MasterRestore`, `RecordReturned`) and never the number.
   It is written after the number is committed, in a unit of its own: if the
   incident cannot be stored, the pair keeps its new number and goes on, and the
   node's log carries a `WARN` saying the restore went unreported — search for
   `ENTITY_RESTORED could not be stored` if a restore you expected has no
   incident.

### What an operator does with `ENTITY_RESTORED`

Go to the people who work in the system where the record was re-created and give
them the new number: their links, bookmarks and conversations point at the old
one. The pair card lists every former number with its moment and reason, and the
pair search finds the pair by a former number and says so. The public API group
does **not** — it answers about the mapping in force.

It is not closed by the pair going through, which is exactly what follows a
restore; an operator's `RETRY_CAUSE` on it means "read" and closes every row of
the cause at once, owing no re-read. The pull never offers it. It counts towards a
declared threshold: a hundred restores means somebody is clearing a project out,
and stopping the flow is the safety catch.

`v_flow_health.restores` counts restores of every reason over `master.alert.window`
where one is declared and over all time where not (`OCC-6`); it has no threshold —
a restore is a rare, irreversible fact rather than a frequency to be woken by. To
count those decided by master alone:

```sql
select count(*)
  from former_external_id
 where flow_id = '<flow id>'
   and reason = 'MASTER_RESTORE';
```

### What a restore does not bring back

- **The history and the former number** (D77). The new record has neither, and
  nothing pretends otherwise.
- **Attachments that stood only on the lost side.** Where the flow carries
  attachments, everything on the surviving side travels back by the ordinary job;
  a file the lost side alone held — never carried because that side is not polled,
  or because the flow carries no attachments — is lost: the platform keeps no copy
  of the bytes (D144).
- **Links written by a tick that ran before the restore.** Where the side that
  lost the record is polled, a tick that read a record linking to it before the
  restore already saw the link gone and carried the removal to the surviving side.
  The restore sees the link absent from the baseline and does not repair that.
  (Where that side is not polled, as in the flows of this repository, there is no
  such window.)

Comments do come back where the flow carries them: the survivor's own comments
travel as originals, and its copies of comments the lost record held travel back
too — read now as originals, under a second attribution header, which is the
honest statement of where the text came from.

### A restored record deleted again

It is an ordinary record. If the side where it was re-created deletes it again
and the surviving side has not changed since, a flow carrying deletions carries
that deletion — to master's side too (`DEL-7.1`). There is no "once restored,
never deleted" exception: that would be a master declared per record, outside the
section master is declared in.

## Attachments, and the one job that is allowed to put the lock down

A flow carries attachment **bytes** only where its document declares it, the
same form the transfer of deletions takes and for the same reason: switched on
by default, the first release would push the whole accumulated attachment
history of every configured flow across this deployment, and none of them asked
for it. A flow that declares nothing gets no attachment job at all — no lock, no
reads.

```json
"attachments": {"transferAttachments": true}
```

The declaration is refused if the document maps no `kind: attachmentRef` field
on either side (`LINK-31.2`): a mechanism that is switched on and has nothing to
enumerate looks like it is working and says nothing about it.

### The two channels

The **list of references** arrives through the ordinary paged read the poll tick
performs anyway — a `kind: attachmentRef` field, canonized like any other
(`LINK-27`). The **bytes** travel their own job kind. That split is what makes
the channel cheap, and it is why the connector surface has no "list attachments"
method: the core already has that answer (`CONN-24`).

References are recorded by **every** tick that read a record — the poll tick and
the backfill alike (`LINK-32`), and within the backfill by **both** places that
finish a pair's creation: the ordinary one, and the resume pass that picks up a
record whose history was deeper than the batch's revision budget. Taking them in
from the poll tick alone, or from only one of those two, would be a silent hole:
polling delivers what changed after the watermark, so a record created by the
backfill and never edited since is never delivered, its attachments never travel,
and nothing could be shown for it because no row would exist to report.

### What one tick of the attachment job does

Under the flow's advisory lock it reads two things, in one query each: rows whose
content nothing has hashed yet, and rows whose content is on one side of a pair
and on no other. Then — **with the lock down** — it downloads, spills to this
node's disk, takes the SHA-256 on the way through, and uploads where the
counterpart lacks the content. Then it takes the lock again and records what it
did.

That release is the one exception to D34 in the platform, and it is allowed
because the job writes no `entity_pair` row: holding the lock throughout would
delay that flow's poll tick by exactly the time the bytes take, which is what
D16 forbids (D145, `ORCH-3`). Three conditions bound it — nothing of the
platform's is written while the lock is down, what was read under it is re-read
before the write, and the job moves no pair state — and a source-tree check
holds them.

Identity is the SHA-256 of the **content**, never an external identifier:
sferaTasks issues a fresh `storageId` on every upload, so the same file uploaded
twice has two identifiers and one hash. The steady state that follows is what
makes this cheap — for a pair whose sides both carry the content, a tick makes
**no external call at all**.

**Nothing is ever taken out of the collection** (D18). An attachment detached on
one side stays on the other for ever and the platform does not report it; in
sferaTasks a detach does not even move `updateDate`, so polling cannot see one
at all.

### Settings, and the limit that defaults to nothing

| Property | Default | Meaning |
|---|---|---|
| `tasksyncronizer.activation.attachment-interval` | `PT5M` | How often a declaring flow's attachment job runs. |
| `tasksyncronizer.attachments.max-size-bytes` | `-1` | The largest single attachment this deployment will spill onto its disk. Negative means **no limit**. |
| `tasksyncronizer.attachments.budget-count` | `50` | How many attachments one tick begins. |
| `tasksyncronizer.attachments.budget-bytes` | `536870912` | How many bytes one tick moves before stopping **between** two attachments. |

Two consequences that are stated rather than softened.

**Where no limit is declared, nothing is cut off by size**, and this node is
bounded by the largest single file anybody attaches — not by the budget. The
budget is checked between attachments and never inside one: cutting a transfer
off half way would make an attachment larger than the budget impossible to carry
*ever*, every tick starting it and stopping in the same place, with no progress,
no incident and no line in the log. A finite default would be a number the
platform invented, and the first operator with project documentation running to
two hundred megabytes would meet it as incidents about healthy files.

**The first pass over a flow with attachment history is a transfer of the whole
volume.** The hash is computed once per reference for ever, but the first time
it is computed for every one of them. A flow that turns the transfer on over
already-populated systems downloads every attachment of both sides once. There
is no budgeting for that beyond the job's own, and an operator should know it
**before** turning it on rather than after.

### When an attachment does not travel

Three causes, kept apart because they send an operator to three different
places:

- **`ATTACHMENT_TOO_LARGE`** — over the declared limit. The outcome is *fixed*,
  so this is the one of the three that closes the carrier's row rather than
  cutting the pair out of the transfer: cutting the pair would stop the record's
  healthy attachments over a file the limit is about and they are not. The row
  carries the observed size and **comes back by itself** when the deployment's
  limit is raised above it — no operator action on the row, and no fresh read of
  the record. The observed size is always *over* the limit that closed the row:
  the declared length where the side declares one, and otherwise the count read
  past the limit, which is a **lower bound** rather than the true length (reading
  on to the end would be the download the limit exists to avoid). So a limit
  raised above that bound costs at most one more read of that file, which either
  fits or closes the row at a higher bound again.
- **`ATTACHMENT_CONTENT_MISSING`** — the record still names the reference and
  the system serves no content for it. Go to the source system: the reference is
  dangling there, the platform did not create it and may not remove it.
  sferaTasks accepts a `storageId` it does not hold with `200`, so this is
  found on the download and nowhere earlier. An attachment *detached* between
  two ticks answers identically and is told apart by one addressed read of the
  record — on the refusal path only. Such a row raises nothing: withdrawn if
  nothing had hashed it yet, and otherwise **closed** as detached, because a
  hashed row's hash is what keeps the anti-join from carrying the file back from
  the opposite side. Where the record itself does not read back, or reads back
  deleted, the incident *is* raised — what became of the record is `deletions`'
  question — but its wording does not claim the record still names the file.
- **`ATTACHMENT_TRANSFER_REFUSED`** — the receiving system refused, permanently.
  Go to the account's rights, or to what that system can do at all. A system
  with no attachment channel lands here too: it costs **one incident per pair**
  rather than a refusal on every tick.

The last two hold the **pair** back from the transfer while they are open and
undecided, which is what stops the same refusal being met and the same incident
re-issued on every tick. `RETRY_CAUSE` releases it through the existing
mechanism — the attachment job does not apply decisions, the poll tick does, and
a second applier would find `resolution.applied_at` already stamped and do
nothing.

None of the three is closed by a pair going through some **other** job. That
rule — a successful pass over a pair closes its incidents (OPS-9) — reads the
pair's *state* as its evidence, and this job writes no pair state at all, so
nothing it reports is ever reflected there. Left in, an edit to a record's
description would carry a field change, close the attachment incident with it,
and have the next attachment tick download the refused file all over again — on
every edit, for ever. These causes are closed by the attachment job itself, for
that pair and that cause, or by an operator's verdict.

A **transient** failure raises no incident at all and goes to the retry tiers,
like everywhere else.

### What this job does not do

It does not wait for the backfill to finish (an attachment needs its own pair's
two identifiers and nothing else), it does not move a pair's state, and an
unfinished transfer is **not** a `pending_operation` — so the deferred-work TTL
knows nothing about it and never raises `DEPENDENCY_TIMEOUT` over one.

And the bytes are stored nowhere. `attachment_ref` holds a hash and two
references; the content is on a node's disk for exactly as long as one transfer
takes (D144). An entity restored after both sides lost a file cannot get it
back from the platform, because the platform never had it.

## Comments, and why a copy is recognized by a row rather than by its text

A flow carries comments only where its document declares it, and the
declaration has **no default for attribution**: a document that turns the
transfer on without choosing is refused at save time.

```json
"comments": {"transferComments": true, "attribution": "header"}
```

`attribution` is `header` or `none`, and both lose something (`CMT-5`):

- **`header`** writes a line before the copy's text — the author as the
  *source* system labels them, the time in the deployment's zone with the zone
  named, and the source connector: `ivanov, 15.09.2026 12:00 (Europe/Moscow),
  msTfs:`. The author is that system's label verbatim and is **never** resolved
  through the identity registry, so an unmapped commenter stops nothing. The
  line is rendered once, when the copy is written, and never rewritten.
- **`none`** writes the text alone, and the copy then stands in the receiving
  system **written by the integration account and dated by the transfer**.
  That is not a choice the platform makes: sferaTasks ignores `author` and
  `createDate` in a request and stamps its own, and the TFS comment resource
  takes neither field at all — both measured.

### Why this is not the attachment channel

An attachment's identity is its content's SHA-256, and carrying the same file
twice adds nothing. A comment has **no identity by content**: the same text
posted twice is two comments in both systems, and two people legitimately write
«+1». So the correspondence is **stored** — `comment_ref.origin_id` names the
row of the opposite side a copy was written from — and a copy never travels
back *by construction*: only a row with no origin is carried. The attribution
header is text for a person; nothing reads it back.

Nor is a comment a mapped field: neither system serves comments in its paged
listing (TFS has no field at all; sferaTasks' projection carries no `comments`
key), which is the argument that justified `kind: attachmentRef` and does not
hold here. That rules out a seventh `kind`; it is **not** a ban on a native
name (`CMT-4`). The platform checks no native field name, so a mapping that
writes a scalar into the attribute a system keeps comments in is saved like any
other — and in sferaTasks a patch carrying `comments` **appends a comment**
(measured). Such a mapping is a defect of the flow's document; the comment
transfer neither fixes nor detects it.

### What one tick of the comment job does

`COMMENT_TRANSFER` holds the flow's lock for its whole duration — it is not the
job that puts the lock down — and writes no `entity_pair` row. It picks its work
with one query per flow, among pairs that name both sides and are not
tombstones, and a **pair-side** is due on one of four grounds:

1. a poll tick marked it since the last look;
2. nobody has ever looked at it;
3. it still has originals that have not travelled, the flow writes to the
   opposite side in that pair's selection, no undecided incident holds the
   pair, and the receiving record has not answered «there is no such record»;
4. a **reservation** stands on it — a copy's row still waiting for its
   identifier (see *The window between writing and recording* below) — and no
   undecided incident holds the pair.

The fourth is what brings a side back after an operator's decision. The look
that met a reservation still waiting for a verdict is recorded — otherwise an
undecided incident would cost an external call on every tick — and after that
nothing else would return the side: the original the reservation claims does
not count as untransferred, and no poll need ever mark the record again. An
operator's `RETRY_CAUSE` alone is therefore enough.

For each pair-side, the job reads that side's comments, records the ones it has
not seen, and writes the ones that have not travelled to the other side, oldest
first. The text is never stored between ticks. Each tick starts its work past
the pair the previous tick reached, so a pair-side that keeps failing is not
first in line on every tick while the rest of the flow waits. A tick that wrote
a comment, confirmed a reservation by the check or raised an incident writes one
`INFO` line with counts and never with text; each incident raised is a `WARN`
naming the cause, the side and the refusal's type; a tick that did none of these
writes nothing above `DEBUG`.

The mark comes from the poll tick, which asks the connector — with no call —
whether the record it just read may have comments. TFS answers from
`System.CommentCount`; sferaTasks' listing does not say, so every delivered
record of that side is marked. An **unchanged count is not a reason to skip**:
it counts live comments, and one added while another is deleted leaves it where
it was. The poll tick marks **every paired record it delivers, whatever the
pair's state** — a pair in `ERROR` or `NEEDS_ATTENTION` gets no field change
applied, but the comments written on it while it waits are owed to it the moment
somebody settles it.

A side is read only if the flow writes to the **opposite** side — its comments
have somewhere to go — or a reservation stands on it, which has to be checked
whatever else is owed. Any other side is not read at all, and its mark is taken
down without a read.

### Turning it on over existing pairs

Stated before you do it, not after:

- **The first pass is one external call per pair-side of the flow.** A pair-side
  nobody has looked at is always work — which is how the history travels, and
  how a record the backfill created and nobody has edited since gets the
  original's comments. `pair-sides` spreads the pass over ticks; it does not
  make it cheaper. On TFS each look is two requests, because the comment
  resource wants the work item's team project in its path and the record is
  read once for it.
- **Over systems whose comments were already copied by some other means, it
  doubles them.** There is no identity by text to recognize an earlier copy with,
  and the carrier starts empty. The four flows in this repository created their
  counterparts by backfill and declare no transfer of comments, so they are not
  in this position; a flow over independently populated systems is.
- **The `KAVKIS` document writes into sferaTasks' `comments` attribute anyway,
  and that is not comment transfer.** `config/flows/sfera-tfs-kavkis/flow.json`
  declares a scalar field `comments`: side A (sferaTasks) reads and **writes**
  the native `comments`, side B (msTfs) reads `Microsoft.VSTS.CMMI.Comments`. A
  sferaTasks patch carrying `comments` appends a comment (measured); what
  sferaTasks does with a string where it keeps an array is **not** measured.
  Nothing refuses the mapping at save time (`CMT-4`), and turning the transfer
  on does not remove it. It is a defect of that flow's document, booked in
  [its CLAUDE.md](../config/flows/sfera-tfs-kavkis/CLAUDE.md); which TFS field
  should travel there instead is the flow's decision.
- **A TFS collection whose REST ceiling does not admit `6.0-preview.3`** — the
  version the connector pins the comment resource to — refuses every comment
  call. Every look there raises `COMMENT_READ_REFUSED`, one per pair, and a
  declared threshold stops the flow on it. What is known is narrow: one
  installation was measured, with a ceiling of `6.0`; that a `5.0` ceiling
  serves no comment resource with an identifier at all is inferred from the
  resource's versions, and whether a `5.1` ceiling refuses the pinned version
  was **not** checked. Do not turn the transfer on against a collection whose
  ceiling is below `6.0` without trying a comment read there first. Nothing
  checks this at activation — `checkAccess` answers for credentials, not for
  the composition of an API.

### What is not carried

**Edits and deletions do not travel, in either direction** (`CMT-3`). A copy
stays as it was written; a deleted original leaves its copy in place; a deleted
copy is not written again. An edit made **before** the comment travelled does
arrive, because what is written is the text read in that tick. A side declared
`polled: false` gives **no** comments at all (`CMT-7`, D139): the direction out
of it is closed, so it is not read by a mark or as never looked at, and it is
read only to settle a reservation already standing on it (`CMT-9`) — a copy
written there has to be recognized whatever closed the direction. Its originals
stay where they are and travel once polling is back, and so does a mark a poll
left on the side before the flag was set: it is kept rather than taken down
unread, so the comments that were on the record then are read on the first tick
after the flag comes back, whether or not the poll delivers that record again.

### When a comment does not travel

Three causes, kept apart because they send an operator to different places:

- **`COMMENT_READ_REFUSED`** — the side refused, permanently, to say what
  comments a record has. The account's rights, or the API's composition.
- **`COMMENT_TRANSFER_REFUSED`** — the receiving side refused to take one. The
  account's rights, or a system with no comment channel at all. Correct or
  delete the original and retry: a corrected one travels as it now reads, a
  deleted one stops being owed.
- **`COMMENT_UNCONFIRMED`** — a comment was sent and its answer never came, and
  the check on the next tick could not settle it (below).

Each is **one incident per pair, side and cause**. The side is part of the
incident's detail, so the same refusal on both sides of one pair is two
incidents, each naming its side.

While one is open and undecided it holds **the whole pair**, not the side it
names: nothing is carried from that pair in either direction, and the pair's
untransferred originals and reservations do not bring it back into work. The
price is stated: **a refusal in one direction stops the other direction for that
pair too.** Holding one side only would buy less than it seems — after a refused
write into a side, the reservation that write left behind keeps anything from
being carried *from* that side until it is decided anyway. A poll's mark still
reaches a held pair: the marked side is looked at once per mark, and what it
reads is recorded but not carried — except on a side where a copy waits for its
verdict, whose unrecorded comments are not taken in at all (below). A refused
read goes further and keeps that side from being picked on **any** ground, mark
or never looked at; the refused look is not recorded either, so the decision
brings the side back by whatever brought it in the first place.

`RETRY_CAUSE` releases the hold — **every pair the same cause holds, not only the
one it was pressed on**: a decision applied on any row of the same classifier and
detail fingerprint in the flow counts for all of them, and the attachment job and
the rebasing hold read it the same way (`OPS-10`). A right granted to the
integration account is therefore one press, not one per record — one per side,
because the side is part of the cause. The poll tick applies decisions, as for
every other cause; a stopped flow applies none.

None of the three is closed by a pair going through some other job — this job
moves no pair state. This job closes each when its question is answered, and a
retry is what lets the question be asked again:

- `COMMENT_READ_REFUSED` — when a read of that side goes through.
- `COMMENT_UNCONFIRMED` — when nothing written to that side waits for a verdict
  any more: the copy was found, or the retry found nothing and the comment is
  written again.
- `COMMENT_TRANSFER_REFUSED` — when the refused write turns out to have landed,
  or when the receiving side holds everything owed to it with nothing written to
  it unsettled. A retry after deleting the original therefore closes it on the
  next ticks. A retry while the right is still missing does **not** open a
  second incident: the refused write is attempted again, and the same row counts
  one more occurrence.

A transient failure raises nothing and goes to the retry tiers.

### The window between writing and recording, and the check that closes it

The copy's row — the **reservation** — is written **before** `addComment`, with
no identifier, and gets one the moment the call returns. Where the answer never
comes — a timeout, a reset, a node that stopped — the row stays, and the next
tick, before carrying anything from that side, looks among that side's comments
nobody has recorded for one whose text matches what was sent (compared as plain
text with runs of whitespace collapsed; the row keeps a SHA-256 of that, never
the text).

- **Exactly one** match: that is the copy, and its identifier is recorded.
- **None, or more than one**: `COMMENT_UNCONFIRMED`, and while it is open the
  unrecorded comments of that side are **not** taken in — one of them may be the
  platform's own copy, which would otherwise travel back as somebody else's.

The write itself is **never repeated inside the call**: a retry after a lost
answer is a second comment, written before the check could look. Connectors send
it through `ExternalApiGuard.callOnce`. The price is stated: a timeout after
which the system really did write nothing costs one `COMMENT_UNCONFIRMED` and
one `RETRY_CAUSE` — the repeat that still finds nothing is the operator saying
the copy is not there, and the comment is written again. The platform does not
choose a duplicate on anyone's behalf.

Some failures leave nothing to check, and the row is dropped at once: the
request never left the node (an open breaker, the node's own throttle, a
connection never established), or the receiving system answered that it did not
take it — **`429`** (its call budget is spent) or **`401`** (the request was not
accepted as authenticated), as the connector names them. The comment is simply
written on a later tick. sferaTasks names both. **TFS reports its throttling as
an ordinary transient failure**, so a throttled comment write there still counts
as sent and costs a `COMMENT_UNCONFIRMED` if nothing was written.

A record that answers «there is no such record» is a **signal**, not an
incident: the pair-side is set aside until a poll delivers the record again —
any delivery, including one of a record with no comments at all — and what
became of it is `deletions`' question.

### Settings

| Property | Default | Meaning |
|---|---|---|
| `tasksyncronizer.activation.comment-interval` | `PT5M` | How often a declaring flow's comment job runs. |
| `tasksyncronizer.comments.pair-sides` | `50` | How many pair-sides one tick looks at — each look is an external call. |
| `tasksyncronizer.comments.writes` | `200` | How many comments one tick writes, checked between comments; the rest continue on the next tick. |
| `tasksyncronizer.comments.time-zone` | `UTC` | The zone an attribution header renders its time in, named in the text. Changing it affects future copies only. |

## Inspecting one pair, starting from a record's identifier

An operator's day starts with an identifier, not with a flow: "the analyst says
task `WI-48213` did not travel". Every other console path is
`/flows/{flowId}/…`, which asks for exactly what that operator does not know —
several flows run over one pair of systems, one per team project, and "which
flow is this record in" is the question, not the input.

The pair inspection answers it. It is up on the console's own flag
(`tasksyncronizer.console.enabled`) and behind the same single account as every
other surface (D128); the browser shell puts the search at its top level, beside
the flow list, and every screen that already names a pair — an incident row, a
row of pairs in one state — leads into the card.

```
GET /api/console/pairs?identifier=WI-48213     the pairs and open incidents naming it
GET /api/console/pairs/{pairId}                the pair's stored state, one answer
GET /api/console/pairs/{pairId}/live           both sides read in the live systems
GET /api/console/pairs/{pairId}/incidents/closed   the history the card counts
```

**What it answers.** The card is assembled from what is stored, without touching
either external system: the pair's row and how long it has been in its state,
both records with the addresses to open them, the snapshot, every unresolved
wait and since when, the state of link attachment, and the pair's open
incidents with the count of closed ones. One derived fact travels with it and
only one — whether a suppressed pair was suppressed under a configuration
version other than the one its flow is running, and therefore whether the next
tick will re-evaluate it. If the flow is stopped it will not: decisions and
re-evaluations are moved by a tick, and a stopped flow has none. A side that owes
a re-read by an operator's decision (D150) is named on the card in the same
place, with the moment the debt was set — stored, not derived — and with the
same second half: nothing re-reads it until the flow is started (INSP-16).

**What it does not promise.**

- **It finds no incident that belongs to no record.** A flow-level refusal —
  rights on an enumeration, a spent call budget, a credential refused — names no
  pair and carries no external identifier by construction (OPS-3). Searching by
  an identifier will never turn one up; the flow's own incident list will.
- **An empty answer from a live read is not a deletion, and nothing here will
  ever call it one.** Neither connected system reports a deleted record: in
  «Сфера» it is absent from every listing, and in TFS it moves to the recycle bin
  and drops out of query results. "Deleted" would be a claim about something the
  platform structurally does not know, on a screen that closes the question.
  A refusal on credentials can also arrive under a foreign status code
  (CONN-21), which is the second reason the same words are never used.
- **It shows the links the load read, not the pair's current canonical links.**
  There are no current ones to show: `entity_pair` holds `fields` and
  `field_hashes` and has no column for links — an outstanding debt to
  `canon-model`, of which this card is the first reader.
- **It shows no version of either side.** `entity_pair.version_a` /
  `version_b` were added in `V6` and nothing has ever written to them; an empty
  column reads as "the versions agree", which is precisely the mistake
  `v_flow_health` avoided by shipping without a master-resolution column.
- **A pair in `PENDING` is presented as both of its readings at once** — a
  creation interrupted between writing the row and confirming the counterpart,
  or a pair seeded in advance — because the platform does not tell them apart
  and a guess presented as a fact on this screen is worse than an honest "not
  known".
- **Nothing on it changes anything.** There is no unpair button, no re-create,
  no state override, and there will not be one: `entity_pair` is the only record
  of what is paired with what, nothing can rebuild it from the two systems, and
  the next load would create a second copy of the record without a single
  failure (F13). An operator's decision already has exactly one path — a
  `resolution` row (D57, D71).
- **The search takes an identifier and not a link.** A record's address template
  is declared by a configuration section and is under no obligation to be
  reversible, so parsing a link would not fail — it would show somebody else's
  pair as this one.
- **Several hits are a normal answer.** Two systems number their records
  independently, so `42` legitimately names pairs in several flows. That is not
  `MATCH_AMBIGUOUS`, which is a refusal *within one flow* where a link could not
  be written.

Reading is safe while a flow is working: nothing here writes, and nothing here
takes a flow's advisory lock (INSP-14) — which is why the card opens at once
during exactly the tick an operator is asking about.

### What the card says about a conflict, and what it does not do about it

Three more blocks sit on the card. Two belong to `conflict-console` and only
show; the third, **Решения по паре**, belongs to `conflict-decisions` and is
where a decision about this one pair is submitted (D153).

```
GET /api/console/pairs/{pairId}/discarded      what the platform destroyed on this pair
GET /api/console/flows/{flowId}/discarded      the same over a flow, by field, since `since`
```

**Destroyed values** (`OCC-1`). The rows of `discarded_value` for the pair, newest
first: the field, the event — master's resolution, a carried deletion, a stopped
batch of replayed revisions — the moment, the canonical value that was lost, and
whether the write behind it was confirmed. An **unconfirmed** row is a decision
whose write nothing confirmed: the receiving system may or may not hold master's
value, and the row is not evidence that anything was lost. An empty journal is
said in words. The flow's **Уничтоженное** tab lists the same rows by field over a
period (thirty days by default), and it keeps the rows of a pair that no longer
exists — the journal outlives the pair (CR-8.3), and a carried deletion's rows
are looked for exactly after the tombstone sweep has removed it; such a row names
the pair's identifier and links nowhere. This is the platform's answer to "why
does this field hold this value" where it threw something away, and only there:
there is no log of every write (D52), and the history of the external system is
what answers "who last wrote this".

**The comparison** (`OCC-5`). Computed from the two answers of **Прочитать обе
стороны** — the same two reads, not a third — and stored nowhere: for every field
the comparison takes part in, how the snapshot and the two sides compare
(unchanged, one side moved, both alike, apart) and what the next tick will do
with it — carry it and which way, leave it because a direction is closed and why,
let the snapshot catch up, leave an absence to the deletion path, let master win,
or leave a residue with the reason `BOTH_SIDES_DIVERGED` would name. It is
computed by the applying half's own functions (`TickVerdict`), never re-derived on
the surface, and a test runs one record through both and requires them to agree.
Three things it does not do. A side that refused or did not answer is named and
**nothing is compared**: a missing corner would read as every field moved by the
other side. A side that answered with no record gets no field-by-field answer
either — what happens to such a record is the deletion and restore paths'
decision about the record. And a field master decides whose patch turns out not
to carry it on this record (a guarded `write` that does not fire) is shown as
resolved, while the tick finds out only after computing the patch and files it
under `DirectionSuppressed` — the one answer the card can give only as a plan.
A pair held by an incident is compared all the same, and the block says the tick
carries it only once it is released. Each row carries the hashes of the three
corners it was computed over, and a side that answered with no record leaves the
surviving one's state as one hash — what the decision forms carry.

**Decisions** (`DEC-1` … `DEC-7`). Each is a row of `resolution` and nothing else
(`INSP-13`): the card inserts it, and the pair is moved by its flow's tick under
the flow's lock, through the paths the master rule, the deletion transfer and
the restore already take — there is no executor of its own.

```
POST /api/console/incidents/{incidentId}/take-side       {side, shown: {snapshot, a, b}, reason}
POST /api/console/incidents/{incidentId}/carry-deletion  {survivorHash, reason}
POST /api/console/incidents/{incidentId}/restore-record
POST /api/console/pairs/{pairId}/reread
GET  /api/console/pairs/{pairId}/decisions               every decision about the pair, with its outcome
GET  /api/console/flows/{flowId}/latest-decisions        the newest decision on each open incident
```

The two destructive forms require a reason, kept on the decision and never in
the incident's detail, which is hashed into the fingerprint. A refusal known on
submission is `409` with the refusal as `reason` (`NOT_THIS_CAUSE`,
`INCIDENT_CLOSED`, `DIRECTION_SUPPRESSED`, `MASTER_WINS_BY_ABSENCE`,
`DELETIONS_NOT_DECLARED`, `DELETION_NOT_SUPPORTED`, `PAIR_PENDING`,
`PAIR_SKIPPED`, `PAIR_DELETED`) and writes nothing. An accepted one is taken by
the next tick, which owes the pair a re-read, and **settled** by the delivery
that meets it: `APPLIED`; `STALE` where what was shown no longer stands
(`ShownStateChanged`, `IncidentClosed`); `REFUSED` where the tick could not
carry it out (`DirectionSuppressed`, `DeletionsNotDeclared`,
`DeletionNotSupported`, `PairStateChanged`, `WriteRefused`, …). The outcome stands
on the card and beside the incident's row, apart from «taken by a tick»: silence
would read as «it did not work, press again», and pressing again on a stale
decision destroys an edit nobody was shown. **Перечитать пару** (`REREAD_PAIR`)
is the pair's own way back where no incident stands behind it: it owes both
sides a re-read, so an edit the overlap window left behind reaches the applying
half without rewinding a whole side's watermark; it is refused for a pair in
`PENDING`, `SKIPPED` or `DELETED`, whose next step belongs to the creation door,
the skip rule and reconciliation.

## The public API group

Other services of the organization need to know what became of *their* record in
synchronization: whether it has a counterpart, under which number it lives in
the other system, and what state the pair is in. The console's search answers
that for an operator; it is closed by the deployment's single account, searches
an identifier on **both** sides, and answers with side labels, selections and
incidents. The public API group answers it for a service.

```
GET /api/public/v1/pairs?system=sferaTasks&identifier=SFERA-15
GET /v3/api-docs/public                      the group's machine-readable contract
```

`system` is the **connector name** this deployment serves the system under, and
the identifier is looked up only on the side that connector serves, in every
flow. The answer is always `200` with `pairs` and `total`; each element is the
flow's id, its desired state (`ACTIVE`/`STOPPED`), the pair's state as one of the
seven of D12 and the moment it entered it, and `ids` — the record's number per
system, with `id: null` for a side that has none yet. `400 UNKNOWN_SYSTEM` is a
name no deployed connector answers to, and `400 EMPTY_IDENTIFIER` an empty one.
The contract at `/v3/api-docs/public` names only the group's paths and carries
the version's compatibility rules: an added field or a new state value is not a
new version, and a client must tolerate both; anything else ships as `v2`
beside `v1`. It describes both bodies — the answer and the refusal — field by
field, and publishes `flowState` and `pairState` as **strings naming their
current values, never as an `enum`**: a schema `enum` is closed, so a client
generated from one rejects exactly the new state value the rules above promise
is compatible.

**Turning it on is exposing the correspondence.** With
`tasksyncronizer.public-api.enabled=true` the group answers **without
authentication, whatever else is enabled**, and an `Authorization` header a
caller's gateway attaches — valid, wrong, or of another scheme — changes nothing
(D148). Whoever reaches the port can read which record of one system is paired
with which of the other and the state of every such pair. Nothing in the
platform limits how often: an enumeration of identifiers costs two indexed reads
and a read of the matching flows' documents per request, without a flow's lock,
on pooled connections. **Closing it to the network and rate-limiting it are the
reverse proxy's job**, the same proxy that already terminates TLS. The group
opens nothing else: the console, the flow-admin surface and their contract at
`/v3/api-docs` stay behind the account exactly as before. A deployment that
enables *only* this group refuses every other path, the shell's static files
included.

**What an answer does not say.**

- **No pair is not the same as no problem.** A record may have no pair because
  it stands behind an open incident — an ambiguous match, an unconfirmed
  creation, a refused right — and this group returns no incidents at all;
  triage is the console's (N8).
- **A tombstone disappears.** A pair whose record was deleted is returned as
  `DELETED` for as long as its row stands, and after
  `tasksyncronizer.deletions.tombstone-retention` it is gone from the answer,
  indistinguishable from a record that was never synchronized.
- **`SYNCED` under a `STOPPED` flow is not synchronizing.** A stopped flow has no
  ticks; that is why the flow's state travels with the pair's.
- **The system is read from the flow's current document.** A flow whose side was
  switched to another connector while it already had pairs answers the old
  system's numbers under the new name; nothing refuses that switch today.

## Triage without the console

The browser screens are one way in; the four views are the other, and they are
the whole tool when the HTTP surface is switched off (OPS-1.2). Every query
below is checked against the shipped schema rather than illustrative.

**What is stuck right now, worst first.**

```sql
select classifier, pairs, occurrences, first_seen_at, last_seen_at, cause_detail
from v_incidents_by_cause
where flow_id = :flow
order by pairs desc, occurrences desc;
```

**How many pairs each classifier holds, flow-level first.**

```sql
select o.classifier,
       count(distinct o.pair_id)                   as pairs,
       count(*) filter (where o.pair_id is null)   as flow_level_incidents,
       (select count(*) from v_incidents_by_cause c
         where c.flow_id = o.flow_id and c.classifier = o.classifier) as causes
from v_incidents_open o
where o.flow_id = :flow
group by o.flow_id, o.classifier
order by count(*) filter (where o.pair_id is null) > 0 desc, pairs desc, o.classifier;
```

This is the total the console's summary shows (OPS-23), and it **cannot be
added up from the rows of the query above**: one pair held by two causes of one
classifier — diverged on `priority` and on `status` — is counted by each of
their rows and once here, so the sum overstates the number silently. Flow-level
classifiers sort first because, under a declared threshold, a flow-level
incident stops the flow at any number of pairs (OPS-11.3). To read this and the
query above as one moment, run both inside `begin transaction isolation level
repeatable read, read only;` … `commit;` — under the default level each
statement takes its own snapshot, and an incident raised between them makes the
two disagree.

**One cause, record by record — with the address to go and fix each.**

```sql
select external_id_a, external_id_b, url_a, url_b, pair_state, occurrences, cause_detail
from v_incidents_open
where flow_id = :flow and classifier = :classifier
order by last_seen_at desc
limit 100;
```

A row whose counterpart column is empty is not a defect of the view. It is the
subject of that incident: a `CREATE_UNCONFIRMED` is a pair naming no
counterpart, and a `MATCH_AMBIGUOUS` is a link that was not written (OPS-2.2).

**Is this flow healthy, and would it stop itself?**

```sql
select desired_state, incidents_open, causes_open, worst_cause_pairs,
       threshold_pairs_per_cause, decisions_pending,
       pairs_pending, pairs_synced, pairs_error, pairs_needs_attention, pairs_deferred,
       records_read, records_written, sides_drained, sides_with_progress,
       oldest_watermark, last_polled_at, least_recently_polled_at,
       master_events, worst_master_field, worst_master_field_events,
       master_alert_events_per_field, master_alert_exceeded, restores
from v_flow_health
where flow_id = :flow;
```

`threshold_pairs_per_cause` null means this flow declares no threshold and will
never stop itself. The master columns (`master_events`, `worst_master_field`,
`worst_master_field_events`, `master_alert_exceeded`) count **confirmed** rows of
the journal in units of the event, over `master.alert.window` or over all time
where none is declared; `master_alert_events_per_field` null means no master
threshold, and then `master_alert_exceeded` is false whatever the counts say
(*Declaring a master*).

**A wait that is not ending.**

```sql
select pair_id, selection, dependency, waiting_since, declared_ttl, deferred_from
from v_deferred_stuck
where flow_id = :flow
order by waiting_since;
```

`declared_ttl` is what the flow's document declares; a flow that declares none
is swept on the code's default (`PT24H`). The view reports the age and the
declared bound and leaves the comparison to the reader rather than writing the
default down a second time.

### Deciding an incident by hand

An operator's decision is a row in `resolution` and nothing else — direct edits
of `entity_pair` are excluded (D57, D71). The insert takes no flow lock, so it
completes while the flow is busy; **a tick of that flow applies it.**

"I fixed the cause outside the platform; try everything it was holding":

```sql
insert into resolution (id, incident_id, flow_id, action, detail, actor, created_at)
select gen_random_uuid(), i.id, i.flow_id, 'RETRY_CAUSE', '{}'::jsonb, :actor, now()
from sync_incident i
where i.id = :incident;
```

The insert is not checked the way the console checks a decision: a
`RETRY_CAUSE` written this way on a `CREATE_UNCONFIRMED` incident is accepted by
the table and then applied without settling anything — a pair in `PENDING` is
left where it was, and one in `ERROR` goes back to `PENDING` under the same
uncertainty — which is exactly what the console refuses it for (`OPS-26`). Do
not write one.

One such row releases **every** pair that cause holds, not just the record the
incident happens to name (OPS-10.2), **and what it releases them into is a
re-read** (D150): the tick that applies it owes each pair of the cause an
addressed read of the side its incident names, whatever state the pair stands
in — a `VALUE_NOT_MAPPED` never stops its pair, which stays `SYNCED` — and the
following ticks carry those reads out, oldest first, twenty per tick, handing
each record to the same path a record of the overlap window takes. A record the
window has long left behind is therefore reached by the decision alone, at the
price of one read per pair. Causes with an executor of their own (a refused
creation, attachments, comments) owe no read. Whether it worked is read off the
summary by cause, or off the view directly:

```sql
select classifier, cause_fingerprint, pairs, pairs_reread_owed, pairs_refired_after_decision
from v_incidents_by_cause
where flow_id = :flow
order by pairs desc;
```

`pairs_reread_owed` falls as the ticks read; what stays in `pairs` once it is
zero fired again after the decision (`pairs_refired_after_decision`) — the
cause is still there. The release reaches pairs a job holds without moving
their state (the attachment job, the comment job) and the rebasing hold too: each
reads a `RETRY_CAUSE` applied on any row of the same classifier and detail
fingerprint as a decision on its own row (OPS-10.4). `SKIP_REVISION` below is the
exception and concerns its own row only, because it names one revision of one
record (OPS-10.5); it owes a re-read too, of that one pair's source side, and the
read is what resumes the stopped batch from the revision after the skipped one.

"This one revision cannot be expressed in the target system; go on from the
next" (D115):

```sql
insert into resolution (id, incident_id, flow_id, action, detail, actor, created_at)
select gen_random_uuid(), i.id, i.flow_id, 'SKIP_REVISION',
       jsonb_build_object('revision', :revision), :actor, now()
from sync_incident i
where i.id = :incident and i.classifier = 'REVISION_REPLAY_BLOCKED';
```

"Read this flow's window again from here" — the one form that is about the
**flow** and therefore names no incident (APL-7). Both the bound and the reason
are required; a row missing either is a cursor moved by nobody's decision, and
the check constraint on the table refuses one that names an incident:

```sql
insert into resolution (id, incident_id, flow_id, action, detail, actor, created_at)
values (gen_random_uuid(), null, :flow, 'REWIND_WATERMARK',
        jsonb_build_object('bound', '2026-09-04T00:00:00Z',
                           'reason', 'change-application deployed'),
        :actor, now());
```

Written by hand this way, the bound and the reason are **not** validated by the
platform the way the HTTP path validates them — a missing `bound` makes the
applying tick fail on that one decision and step over it, which is visible only
in the log. The surface exists to make this path unnecessary rather than
convenient.

"Read this pair again" — about a **pair**, so it names the pair and no incident
(`DEC-5`), and the check constraint refuses one that names an incident:

```sql
insert into resolution (id, incident_id, pair_id, flow_id, action, detail, actor, created_at)
select gen_random_uuid(), null, p.id, p.flow_id, 'REREAD_PAIR', '{}'::jsonb, :actor, now()
from entity_pair p
where p.id = :pair and p.state in ('SYNCED', 'DEFERRED', 'ERROR', 'NEEDS_ATTENTION');
```

"Re-create this record where it went" (`DEC-4`) names the incident and its pair:

```sql
insert into resolution (id, incident_id, pair_id, flow_id, action, detail, actor, created_at)
select gen_random_uuid(), i.id, i.pair_id, i.flow_id, 'RESTORE_RECORD', '{}'::jsonb, :actor, now()
from sync_incident i
where i.id = :incident and i.open and i.classifier = 'DELETE_CONTESTED'
  and i.cause_detail ->> 'errorType' <> 'DirectionSuppressed';
```

The two destructive forms, `TAKE_SIDE` and `CARRY_DELETION`, are **not** given
here. They carry the hashes of what the comparison block showed, and a hand-made
row has nothing honest to put there: a guessed hash makes the decision go
`STALE`, and one copied from a read made at some other moment executes it over a
state nobody looked at. Without the surface, settle a divergence or a contested
deletion the manual way — edit the external system, then `RETRY_CAUSE`.

Two things to expect, both correct behaviour rather than defects:

- **A stopped flow applies nothing.** Decisions are applied by a tick, and a
  stopped flow has no ticks — so the row waits, and the pull that re-evaluates
  incidents after a document edit does not run either. Start the flow.
- **A fix that did not work does not close the incident.** Re-processing that
  hits the same refusal leaves the row open and moves `occurrences` and
  `last_seen_at` — and a pass that raised the cause again never closes it, even
  when it carried another field of the same record (OPS-9.6). That is the report, not a broken button: closing follows the
  pair actually going through (OPS-9). If the count moves and the row stays
  open, the cause is still there.

### A flow the platform stopped on an incident that belongs to no record

An incident with `pair_id` null is about the flow's access to a system, not
about a record (OPS-3) — a refused credential, a right the integration account
does not have, a spent call budget, a write refused by field name. A flow that
declares a threshold **stops itself while one is open**, whatever the count
(OPS-11.3): there is nothing to count and nothing to be gained by repeating it.

```sql
select id, classifier, cause_detail, occurrences, first_seen_at, last_seen_at
from v_incidents_open
where flow_id = :flow and pair_id is null
order by first_seen_at;
```

**No pair's success can close such a row**, so it is closed by a verdict and by
nothing else. Fix the cause outside the platform, then decide it exactly as any
other cause — the `RETRY_CAUSE` insert above — and start the flow. The tick that
applies the decision closes the row before it polls; if the refusal is still
live, the same tick meets it, raises it again and stops the flow again, which is
the honest report rather than a promise. A document edit does the same thing on
its own: the pull reaches a verdict on every incident raised under an earlier
version, which is what closes a `FIELD_MISSING` once the `nativeField` is
corrected.

Starting the flow **without** deciding the incident does not help: the first
tick finds the row still open and stops the flow again.

### Filling the enum dictionary

Correspondences for a `kind: enum` field live in exactly one of two places: the
flow document's own `enumMap` (short lists), or the **enum dictionary**, which
belongs to a *pair of connectors* and is shared by every flow spanning that pair
(D136). Four team projects synchronized by four flows over sferaTasks ↔ msTfs
share one dictionary; correcting a value corrects it for all four.

A row is addressed by the two connector names and the **canonical field code** —
never by a table name, which no longer exists, and never by a flow or a
selection. The two connector names are stored in lexicographic order and the
half a side reads is chosen by that side's **connector name**, not by its
`A`/`B` label: two flows over one pair may put the same connector under
different labels, and a half chosen by the label would come apart between them
without a single failure.

**What may be done while flows are running:**

| Edit | With a flow of the pair `ACTIVE` |
| --- | --- |
| add a value | **allowed** — the next tick of that flow resolves through it, with no restart of the process and no restart of the flow |
| change a value | refused, naming the flows to stop |
| remove a value, or clear a field | refused, naming the flows to stop |

Adding is the case the dictionary exists for: a sprint created in TFS this
morning reaches a working synchronization without the stop → replace the
document → start cycle a document edit requires (D127). Changing the canonical
half rewrites the canonical value of *every* pair that ever resolved through
that row, and removing a value sends every record holding it to the field's
`onUnmapped` policy — both across the whole volume, and both invisible until
applying changes to paired records ships. That is why they wait for a stop, and
why the stop is of **all** flows over the pair, not one.

**How to write to it.** `EnumDictionaryService` is a bean inside the process —
there is no HTTP surface yet, and the operator screen belongs to
`operator-console`. Until it exists, filling a dictionary of any size in a
running deployment means SQL:

```sql
-- The columns are in the pair's normalized order, which is lexicographic by
-- connector name: 'msTfs' < 'sferaTasks', so native_first is the TFS value and
-- native_second the Sfera one. Get this the wrong way round and every check
-- passes — both strings are non-empty, the check constraint is about the
-- connector columns, and all three unique indexes are satisfied — while each
-- side then reads the other system's value: TFS reports every record
-- VALUE_NOT_MAPPED and Sfera is written the TFS spelling. That is
-- indistinguishable from a correspondence nobody entered, so check the order
-- against the connector names, not against the order you wrote the pair in.
insert into enum_dictionary
    (id, connector_first, connector_second, canon_field,
     native_first, native_second, canon_value, created_at, updated_at)
values (gen_random_uuid(), 'msTfs', 'sferaTasks', 'actualSprint',
        'MILESTONES\2026\Q3', 'SPR-2026-Q3', 'SPR-2026-Q3', now(), now());
```

In Java the order is not the caller's to get wrong: `EnumDictionaryEntry.of(pair,
connector, nativeValue, otherNativeValue, canonValue)` takes the system the value
came from and places the halves itself, and it is the only way to build one from
outside the capability. SQL has no such factory, which is why the trap is spelled
out above.

**That path is not protected by the rules above, and this is said rather than
left to be discovered.** A direct `INSERT` or `DELETE` applies whether or not a
flow of the pair is running, and whether or not a document declares the same
field code inline. What *does* hold on that path is reversibility: the three
unique indexes refuse a second row claiming an occupied native half or an
occupied canonical value, on every path into the table, which is exactly why
that invariant was put in the schema rather than in the service.

Two things a script has to get right, because the table will refuse it
otherwise: the connector names go in **lexicographic order** (`connector_first <
connector_second` is a check constraint), and all six values are `NOT NULL` and
non-empty — "the external value is known and nothing corresponds to it yet" is
expressed by the **absence** of a row, so that "nobody has got to it" and "there
will never be a correspondence" stay distinguishable.

**One value at a time is what an operator adds; hundreds is what a migration
does.** For the second, write the script against the table and re-read what it
wrote — nothing in the platform reconciles a dictionary against either system,
and nothing will tell you a value is missing until a record carrying it raises
`VALUE_NOT_MAPPED`.

**A dictionary edit is not observed by the platform, and one decision carries
it.** `flow.config_version` does not move, so the D69 pull — which retries
incidents whose configuration version has changed — does not see it. The cycle
is: add the correspondence, apply «retry this cause» to one incident of the
`VALUE_NOT_MAPPED` cause (from the console, or *Deciding an incident by hand*),
and watch the cause's row in the summary — *waiting to be re-read* falls tick by
tick while the value travels to every pair of the cause, including records the
overlap window left behind long ago (ENM-7). It costs one read of the external
system per pair, twenty pairs a tick. A watermark rewind is not the way to carry
a dictionary edit: it is named per flow and side and re-reads everything behind
its bound along with the stuck pairs.

### Filling the user identity registry by hand

Until `user-mapping-surface` ships, the registry has no write path from outside
the process, and `USER_NOT_MAPPED` is fixed by inserting into `user_mapping`
directly. **This path bypasses the normalization `UserMappingService` performs,
so normalize by hand or the resolver will not find what you inserted:** an email
is matched lower-cased and trimmed, and a login likewise. A row written with
`Ivan.Petrov@Example.COM ` is a row nothing resolves.

**And restart every node after the insert.** Each node holds the registry in
memory (`UserRegistryCache`) and reloads a system's rows only when
`UserMappingService` writes them — a direct `INSERT` is invisible to a running
node, however many ticks pass. Measured on the live stands (run
`E2E-20260929-1`, `A-04`, `H-13`): a row inserted after the node had resolved
its first record left `USER_NOT_MAPPED` firing on the very identity it named,
and a `RETRY_CAUSE` re-read the pair, resolved against the stale registry,
raised the cause again and spent the debt. The cycle is therefore: insert,
restart the nodes, then retry the cause. A node started after the insert reads
the row on its first resolution.

## Failure modes to watch

**A node hangs while holding a flow's lock.** If a node degrades without its
database connection dropping, the lock stays held and no other node can take
over that flow: the flow stalls until the connection is torn down (network
timeout, process kill, restart). This is an accepted trade-off for not running a
heartbeat protocol, and it is deliberately *not* mitigated by lock preemption —
preempting a lock whose holder might still be writing would reintroduce exactly
the interleaving the lock prevents.

The signal for it is flow staleness, not lock inspection: `now() − watermark`
growing for a flow (D43, owned by the `change-detection` capability) is what
surfaces a stalled flow, and it covers this case for the same reason it covers
any other stall — a flow that is not progressing stops advancing its watermark,
whatever the cause. No lock-specific alert is defined, on purpose: a
"lock held for a long time" alert would fire on every legitimately long initial
load, while the staleness signal fires on the thing that actually matters.

To confirm the cause when staleness fires, the lock holder is visible:

```sql
select f.id as flow_id, l.pid, a.state, a.query_start, a.application_name
from pg_locks l
join flow f on f.lock_key = l.objid
join pg_stat_activity a on a.pid = l.pid
where l.locktype = 'advisory';
```

**A flow job fails repeatedly.** Failures reschedule from the flow's own
interval rather than unscheduling it, and `scheduled_tasks.consecutive_failures`
counts them. A flow is never dropped from the schedule because it is failing.
