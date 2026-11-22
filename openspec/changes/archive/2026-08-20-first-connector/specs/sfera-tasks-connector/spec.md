## Purpose

sferaTasks — the organization's own task system — as a flow side: the first real implementation of the connector contract (D8), covering how its REST API is read, paged and written through, where its credentials come from (N10, D90, D91), and which parts of the contract it declares it cannot serve rather than pretending to.

## ADDED Requirements

### Requirement: The connector proves the contract with the compliance suite

The connector SHALL pass `ConnectorContractTestSuite` unmodified. The contract is mostly prohibitions — no full-entity overwrite (D99), no enum or user resolution (D104), no reading current state to compute a link delta (D117), no credential reaching the core (D90, D91) — and a prohibition checked only in review is one the next connector re-litigates.

#### Scenario: The suite runs against this connector

- **WHEN** the connector module's tests run
- **THEN** the compliance suite executes against this connector with no check overridden, skipped or weakened, and passes

### Requirement: Credentials belong to the connector alone

The connector SHALL obtain its sferaTasks bearer token from the deployment's environment, SHALL NOT read it from flow configuration, and SHALL NOT let it appear in any value it returns, in any exception it raises, or in any log line it writes (N10, D90, D91).

#### Scenario: A flow side names the connector and nothing else

- **WHEN** a flow declares this connector on one of its sides
- **THEN** the side declaration carries the connector's name only, and the connector obtains its credential without the core supplying one

#### Scenario: A failing request does not leak the token

- **WHEN** a request to sferaTasks fails and the connector raises
- **THEN** neither the exception's message nor its cause carries the bearer token or any other credential material

### Requirement: Reads are ordered, filtered and resumable

Reading changed tasks SHALL return pages ordered by ascending change time with a deterministic tiebreak on task id, SHALL declare that guarantee through the connector's capabilities (D119), and SHALL apply the requested `since` as a server-side filter. The page cursor SHALL be opaque to the core, and the final page SHALL carry no next cursor.

#### Scenario: Two tasks changed at the same instant span a page boundary

- **WHEN** the connector pages a set in which two tasks share a change time and the page boundary falls between them
- **THEN** both tasks are returned, neither is skipped, and each page's order is ascending by change time then by id

#### Scenario: A backfill asks from the beginning of time

- **WHEN** the connector is asked for changes since the beginning of time
- **THEN** every task in scope is returned across the pages, and the last page carries no next cursor

#### Scenario: Reading resumes from a committed cursor

- **WHEN** reading continues from a cursor committed earlier, after the process that produced it is gone
- **THEN** every task not yet read is returned, including any sharing the change time the cursor names, and re-reading a task already seen is acceptable where skipping one is not (D4, D119)

#### Scenario: A steady-state read asks from a watermark

- **WHEN** the connector is asked for changes since a given instant
- **THEN** the filter is applied by sferaTasks rather than by discarding fetched pages, and no task changed before that instant is required to be returned

### Requirement: Reads return sferaTasks' own JSON

An entity the connector returns SHALL carry the task's payload as sferaTasks serves it, with only the identifier, the change time and the deleted flag lifted out into the contract. The connector SHALL NOT canonize, rename, resolve an enum, resolve a user, or drop a field the current flow does not map (D6, D100, D104).

#### Scenario: A field no mapping names

- **WHEN** a task carries a field no flow maps
- **THEN** that field is present, unchanged, in the payload the connector returns

### Requirement: A task that is gone reads as absent, not as a failure

Fetching a task the system no longer serves SHALL return an empty result rather than raising. Gone is a normal outcome the deletion path acts on, not an error to retry.

#### Scenario: Fetching a task that no longer exists

- **WHEN** the connector is asked for a task sferaTasks answers as not found
- **THEN** the result is empty and no exception is raised

### Requirement: Creation returns the new task's identifier

Creating a task SHALL submit the fully resolved draft it was handed and SHALL return the identifier sferaTasks assigned. A creation whose response carries no usable identifier SHALL raise, never return quietly: the core records that identifier onto the pair the instant creation returns, and a creation that cannot be recorded is an entity nothing names.

#### Scenario: A task is created

- **WHEN** the connector is handed a draft and sferaTasks accepts it
- **THEN** the connector returns the identifier of the created task

#### Scenario: A response without an identifier

- **WHEN** sferaTasks accepts a creation but answers with no usable identifier
- **THEN** the connector raises rather than returning, so the creation is reported as unconfirmed instead of silently lost

### Requirement: Writes are patches, never overwrites

Updating a task SHALL send only the fields the patch carries, SHALL NOT read the task first, and SHALL NOT send a representation that would replace the whole task (D99). The connector SHALL declare partial-update support, so the core drives it accordingly and the read-modify-write path is never used.

#### Scenario: One field changed

- **WHEN** the connector is handed a patch carrying a single changed field
- **THEN** it issues one write to sferaTasks, that write is a partial update, its body carries that field alone, and no read precedes it

### Requirement: What sferaTasks does not offer is declared, not faked

sferaTasks serves no deletion and no attachments. The connector SHALL raise a connector failure naming that limitation from its deletion and attachment methods, and SHALL NOT report success for an operation that did not happen. The limitation SHALL be documented with the connector (F9, §12).

#### Scenario: Deletion is attempted

- **WHEN** the connector's delete is called
- **THEN** it raises a connector failure stating that sferaTasks offers no deletion, and no request claiming a deletion is issued

#### Scenario: Attachments are attempted

- **WHEN** any of the connector's attachment methods is called
- **THEN** it raises a connector failure stating that sferaTasks serves no attachments, and returns no empty list that would read as "this task has none"

### Requirement: sferaTasks keeps no revision history

The connector SHALL declare no revision support (D83), leaving the contract's two conditional methods to their throwing defaults. A core path that reaches for history against this connector therefore fails loudly instead of reading nothing as "this task never changed".

#### Scenario: Capabilities are read

- **WHEN** the core reads this connector's capabilities
- **THEN** revision support is declared absent, and the initial load creates each task in one write rather than replaying a history

#### Scenario: History is asked for anyway

- **WHEN** a caller asks this connector for a task's revisions
- **THEN** the call raises rather than returning an empty history

### Requirement: The task schema is discovered live

Schema discovery SHALL report the task's field names as sferaTasks currently serves them (D9), so a field added on the sferaTasks side becomes mappable without redeploying the connector, and the mapped-field check (D11) runs against names spelled as that API spells them.

#### Scenario: A field added in sferaTasks

- **WHEN** a field is added to tasks in sferaTasks and schema discovery runs afterwards
- **THEN** that field appears in the discovered schema, with no change to the connector's code

### Requirement: Failures are classified for the platform's retry tiers

The connector SHALL classify a failure sferaTasks might recover from — rate limiting, a server-side error, a timeout — as transient, and everything else as a plain connector failure (D19, D35). It SHALL apply its own rate limiting, retry and circuit breaking against its API, and SHALL NOT let an unbounded retry loop hold a flow's advisory lock.

#### Scenario: sferaTasks is temporarily unavailable

- **WHEN** sferaTasks answers a request with a server error or a rate-limit response
- **THEN** the connector raises a transient failure, so the platform's retry tiers reschedule the work

#### Scenario: A request is rejected on its merits

- **WHEN** sferaTasks rejects a request as invalid
- **THEN** the connector raises a non-transient failure, so the work is reported rather than retried forever
