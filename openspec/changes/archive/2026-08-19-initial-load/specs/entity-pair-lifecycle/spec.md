## Purpose

Adds the three operations a backfill needs from the capability that owns `entity_pair`: finding the pair that already names a record, recording a counterpart on a pair created without one, and releasing a reservation whose creation never happened.

All three are this capability's rather than initial-load's for the reason its own rules already state — a pair is created by `entity-pair-lifecycle`, in `PENDING`, and nothing writes those columns around it. A load that wrote them itself would be the second writer that rule exists to forbid, and the one that would first disagree with the state machine.

## ADDED Requirements

### Requirement: A record's pair is found by the id it is known by on its side
The platform SHALL be able to find the `entity_pair` of a flow and entity type that names a given record on a given side, or determine that none does. The answer SHALL be at most one pair, which is F13's 1:1 identity read back rather than a separate guarantee.

#### Scenario: A record is read again after a restart
- **WHEN** a load re-reads a record whose pair it had already created, because the batch that created it was interrupted after the pair was written
- **THEN** the existing pair SHALL be found by that record's id on its side, so the record is not paired or created a second time

#### Scenario: A record has never been paired
- **WHEN** the id of a record that no pair names is looked up
- **THEN** the answer SHALL be that no pair names it, not an error

### Requirement: A counterpart is recorded on a pair that was created without one
A pair created naming one side only SHALL be able to have its counterpart's id recorded afterwards, without that being a state transition: the pair stays in the state it is in, and the record is what closes the gap between "we are about to create the counterpart" and "here is what it turned out to be". Recording a counterpart on a pair that already names one SHALL be refused — that is a second identity for the same pair, which F13 forbids.

#### Scenario: The counterpart has just been created in the external system
- **WHEN** a pair in `PENDING` naming only its source record has the id its counterpart was created under recorded
- **THEN** the pair SHALL name both records, SHALL remain in `PENDING`, and SHALL resolve from there like any other `PENDING` pair

#### Scenario: The pair already names a counterpart
- **WHEN** a counterpart id is recorded on a pair whose side already names a record
- **THEN** the write SHALL be refused rather than overwriting it, so a pair cannot silently change which record it is about

#### Scenario: The recorded counterpart is already paired to something else
- **WHEN** the id being recorded is already named by another pair of the same flow and entity type
- **THEN** the write SHALL be refused on the same terms as creating such a pair (F13), rather than producing two pairs for one record

### Requirement: A reservation whose creation never happened is released
A pair created as a reservation for a counterpart that was then never created SHALL be releasable: deleted, if and only if it is still `PENDING` and still names one side only. This is not a transition and not a general delete — a pair that has moved state or gained a counterpart since it was reserved SHALL be left alone and the release refused.

The pair-before-create ordering exists so that an interruption leaves a recorded uncertainty rather than an entity no pair names. That uncertainty is only real once the external `create` was issued; a creation that failed before it wrote nothing anywhere, and a pair kept for it would tell the next batch that the record was handled and an operator to go looking for an entity that does not exist.

#### Scenario: The create call was never issued
- **WHEN** a creation fails before its `create` call — an unreadable source, an open circuit, no creation path deployed — for a pair reserved moments earlier
- **THEN** that pair SHALL be deleted, so the source record is read and created normally on a later batch rather than reported as an unlocatable counterpart

#### Scenario: The pair is no longer a bare reservation
- **WHEN** a release is attempted on a pair that has since gained a counterpart id or moved out of `PENDING`
- **THEN** the row SHALL be left as it is and the release SHALL be refused, because such a pair stands for something and deleting it would take a real record's identity with it
