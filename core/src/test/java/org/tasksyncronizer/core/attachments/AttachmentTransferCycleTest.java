package org.tasksyncronizer.core.attachments;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.connector.Connector;
import org.tasksyncronizer.core.connector.ConnectorException;
import org.tasksyncronizer.core.connector.EntityDraft;
import org.tasksyncronizer.core.connector.InMemoryConnector;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.initialload.Connectors;
import org.tasksyncronizer.core.mapping.CrossFlowValueSource;
import org.tasksyncronizer.core.mapping.MappingComputer;
import org.tasksyncronizer.core.operatorconsole.IncidentClassifier;
import org.tasksyncronizer.core.operatorconsole.IncidentIntake;
import org.tasksyncronizer.core.operatorconsole.IncidentThreshold;
import org.tasksyncronizer.core.operatorconsole.StoringIncidentIntake;
import org.tasksyncronizer.core.operatorconsole.SyncIncidentRepository;
import org.tasksyncronizer.core.orchestration.FlowLockWindow;
import org.tasksyncronizer.core.pair.EntityPairRepository;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

/**
 * The attachment job, end to end against a real database and two fakes that
 * behave as the measured systems do — a fresh identifier per upload, an attach
 * that appends, and a detach that does not move the record's change time.
 */
class AttachmentTransferCycleTest extends AbstractAttachmentPostgresTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-09-15T10:00:00Z"), ZoneOffset.UTC);

    private final AttachmentRefRepository carrier = new AttachmentRefRepository();
    private final SyncIncidentRepository incidents = new SyncIncidentRepository();

    @Test
    @DisplayName("LINK-29.1: content on one side is downloaded once and uploaded once")
    void carriesContentToTheSideThatLacksIt() {
        World world = new World();
        world.attach(SideLabel.A, "PPTS-1", "evidence.log", "the bytes");

        world.tick();

        assertThat(world.b.attachmentIds())
                .as("the counterpart holds the content, under an identifier of its own")
                .hasSize(1);
        assertThat(world.b.attachmentContent(world.b.attachmentIds().get(0)))
                .get()
                .isEqualTo("the bytes".getBytes(StandardCharsets.UTF_8));
        assertThat(carrier.ofPair(dsl(), world.pair))
                .as("a row for each side, both carrying the same hash")
                .hasSize(2)
                .allSatisfy(row -> assertThat(row.sha256()).isNotNull());
    }

    @Test
    @DisplayName("RST-8.1: a record re-created by a restore gets the surviving side's attachments by the ordinary job")
    void aRestoredRecordGetsTheSurvivingSidesAttachments() {
        World world = new World();
        world.attach(SideLabel.B, "4242", "one.log", "first bytes");
        world.attach(SideLabel.B, "4242", "two.log", "second bytes");
        world.attach(SideLabel.B, "4242", "three.log", "third bytes");
        world.tick();
        assertThat(references(world.a, "PPTS-1")).hasSize(3);

        // The own record goes, master's side survives, and the pair is rebound
        // and created again under a new number (RST-4, RST-5).
        org.tasksyncronizer.core.pair.PairLifecycle lifecycle = new org.tasksyncronizer.core.pair.PairLifecycle(
                CLOCK, new org.tasksyncronizer.core.links.PendingOperations());
        lifecycle.transition(dsl(), world.pair, org.tasksyncronizer.core.pair.PairState.SYNCED);
        lifecycle.rebindForRestore(dsl(), world.pair, SideLabel.A,
                org.tasksyncronizer.core.pair.RestoreReason.MASTER_RESTORE);
        world.a.seed("PPTS-2", Instant.parse("2026-09-15T09:30:00Z"), MAPPER.createObjectNode());
        new EntityPairRepository().recordCounterpart(dsl(), world.pair, SideLabel.A, "PPTS-2");
        lifecycle.transition(dsl(), world.pair, org.tasksyncronizer.core.pair.PairState.SYNCED);

        world.tick();

        assertThat(references(world.a, "PPTS-2"))
                .as("the rebinding took the lost side's rows off the books, so the anti-join over hashes"
                        + " reads the new record as holding nothing and carries back what stands on the"
                        + " surviving side (LINK-28)")
                .hasSize(3);
    }

    @Test
    @DisplayName("LINK-19.2/LINK-10.3: a second tick over a settled pair makes no external call")
    void asettledPairCostsNothing() {
        World world = new World();
        world.attach(SideLabel.A, "PPTS-1", "evidence.log", "the bytes");
        world.tick();
        int callsAfterTheFirstTick = world.a.attachmentCalls() + world.b.attachmentCalls();

        world.tick();

        assertThat(world.a.attachmentCalls() + world.b.attachmentCalls())
                .as("both sides carry the content and both references are hashed, so a settled pair"
                        + " costs not one external call — which is what makes this channel cheap")
                .isEqualTo(callsAfterTheFirstTick);
        assertThat(carrier.ofPair(dsl(), world.pair)).hasSize(2);
    }

    @Test
    @DisplayName("LINK-19: из стороны polled: false вложения не едут, встречное направление несёт, возврат довозит")
    void anAttachmentOnAnUnpolledSideTravelsOnlyOncePollingIsBack() {
        World world = new World(document(true));
        // Rows taken in before the side stopped being polled, and one on the
        // side that still is — B's seen first, so that it is hashed first and
        // A's row meets a counterpart with nothing left to identify. In the
        // other order A's row is held back by B's unhashed reference instead
        // (LINK-10.1), and the test would pass whether the direction was asked
        // or not: rows seen at one instant are ordered by a random identifier.
        world.attach(SideLabel.B, "4242", "trace.log", "external bytes", CLOCK.instant().minusSeconds(60));
        world.attach(SideLabel.A, "PPTS-1", "evidence.log", "own bytes");

        // Two ticks: B's row, hashed first, may not upload while A's reference
        // is unidentified (LINK-10.1), so B → A goes on the tick after.
        world.tick();
        world.tick();

        assertThat(world.b.attachmentIds())
                .as("направление из неопрашиваемой стороны закрыто: строки носителя, записанные до"
                        + " выключения опроса, по нему не едут (LINK-19, D139)")
                .hasSize(1);
        assertThat(world.a.attachmentIds())
                .as("открытое направление несёт как прежде")
                .hasSize(2);

        new FlowConfigRepository().save(dsl(), world.flow, document(false), 1);
        world.tick();

        assertThat(world.b.attachmentIds())
                .as("строка осталась в носителе непереносённой и поехала, когда направление открыли")
                .hasSize(2);
    }

    @Test
    @DisplayName("LINK-19: строка стороны polled: false, пришедшая в проход хэширования, хэшируется и не загружается")
    void theHashingPassDoesNotCarryAlongAClosedDirection() {
        World world = new World(document(true));
        // Taken in before the flag was set; nothing on B is left to identify,
        // so the only thing standing between this row and an upload is the
        // direction — the hashing half of the work is not narrowed by it.
        world.attach(SideLabel.A, "PPTS-1", "evidence.log", "own bytes");

        world.tick();

        assertThat(world.b.attachmentIds())
                .as("хэширование и загрузка — один вызов, и загрузка по закрытому направлению"
                        + " запрещена (LINK-19, D139)")
                .isEmpty();
        assertThat(carrier.ofPair(dsl(), world.pair))
                .as("строка опознана и осталась в носителе непереносённой")
                .singleElement()
                .satisfies(row -> assertThat(row.hashed()).isTrue());

        new FlowConfigRepository().save(dsl(), world.flow, document(false), 1);
        world.tick();

        assertThat(world.b.attachmentIds())
                .as("когда направление открыли, её везёт половина переноса")
                .hasSize(1);
    }

    @Test
    @DisplayName("LINK-19.3: an attachment detached on the source side is not removed on the other")
    void aDetachedAttachmentIsNotRemovedFromTheCounterpart() {
        World world = new World();
        world.attach(SideLabel.A, "PPTS-1", "evidence.log", "the bytes");
        world.tick();
        String onB = world.b.attachmentIds().get(0);

        world.a.detach("PPTS-1", world.a.attachmentIds().get(0));
        world.tick();

        assertThat(world.b.attachmentContent(onB))
                .as("the collection is one nothing is taken out of, and in sferaTasks a detach does"
                        + " not even move updateDate, so it is not observable at all")
                .isPresent();
    }

    @Test
    @DisplayName("LINK-10.1: the same content attached independently on both sides is carried nowhere")
    void contentAlreadyPresentOnBothSidesIsNotCarried() {
        World world = new World();
        world.attach(SideLabel.A, "PPTS-1", "evidence.log", "the bytes");
        world.attach(SideLabel.B, "4242", "other-name.log", "the bytes");

        world.tick();

        assertThat(world.a.attachmentIds()).hasSize(1);
        assertThat(world.b.attachmentIds())
                .as("identity is the content's hash, not the file name and not the identifier")
                .hasSize(1);
    }

    @Test
    @DisplayName("LINK-30.1: one oversized file does not stop the pair's healthy attachments")
    void anOversizedAttachmentClosesItsRowAndNothingElse() {
        World world = new World(new AttachmentTransferSettings(
                java.time.Duration.ofMinutes(5), 16, AttachmentBudget.DEFAULTS));
        world.attach(SideLabel.A, "PPTS-1", "huge.bin", "a payload well past sixteen bytes");
        world.attach(SideLabel.A, "PPTS-1", "small.txt", "tiny");

        world.tick();

        assertThat(world.b.attachmentIds())
                .as("cutting the pair out on this cause would stop the record's healthy attachments"
                        + " over a file the limit is about and they are not")
                .hasSize(1);
        assertThat(carrier.ofPair(dsl(), world.pair))
                .filteredOn(row -> row.fileName().equals("huge.bin") && row.side() == SideLabel.A)
                .singleElement()
                .satisfies(row -> {
                    assertThat(row.closed()).isTrue();
                    assertThat(row.closedReason()).isEqualTo(AttachmentClosure.TOO_LARGE);
                    assertThat(row.observedSize())
                            .as("the observed size is what makes the closure reversible by its own"
                                    + " parameter — the intake creates no rows afresh")
                            .isNotNull();
                });
        assertThat(world.openCauses()).contains(IncidentClassifier.ATTACHMENT_TOO_LARGE);
    }

    @Test
    @DisplayName("LINK-30.6: a row closed by the limit is not offered again under that same limit")
    void anOversizedRowIsNotReopenedUnderTheLimitThatClosedIt() {
        World world = new World(new AttachmentTransferSettings(
                java.time.Duration.ofMinutes(5), 16, AttachmentBudget.DEFAULTS));
        world.attach(SideLabel.A, "PPTS-1", "huge.bin", "a payload well past sixteen bytes");

        world.tick();
        int callsAfterTheFirstTick = world.a.attachmentCalls();
        world.tick();

        assertThat(carrier.ofPair(dsl(), world.pair))
                .singleElement()
                .satisfies(row -> {
                    assertThat(row.closed())
                            .as("the reopening pass selects on observed_size <= the current limit, so"
                                    + " a size recorded from what reached the disk — which is never"
                                    + " more than the limit — brings the row straight back: download,"
                                    + " close, reopen, on every tick for ever, spending the budget"
                                    + " and raising the same cause again")
                            .isTrue();
                    assertThat(row.observedSize()).isGreaterThan(16);
                });
        assertThat(world.a.attachmentCalls())
                .as("and the bytes are not fetched a second time")
                .isEqualTo(callsAfterTheFirstTick);
    }

    @Test
    @DisplayName("LINK-30.6, LINK-33.1: a raised limit carries the file and closes the cause it raised")
    void aRaisedLimitCarriesTheFileAndClosesItsCause() {
        World world = new World(new AttachmentTransferSettings(
                java.time.Duration.ofMinutes(5), 16, AttachmentBudget.DEFAULTS));
        world.attach(SideLabel.A, "PPTS-1", "huge.bin", "a payload well past sixteen bytes");
        world.attach(SideLabel.A, "PPTS-1", "small.txt", "tiny");
        world.tick();
        assertThat(world.openCauses())
                .as("the small file travelling in the same tick answers nothing about the large one")
                .contains(IncidentClassifier.ATTACHMENT_TOO_LARGE);

        world.restartWith(AttachmentTransferSettings.DEFAULTS);
        world.tick();

        assertThat(world.b.attachmentIds()).hasSize(2);
        assertThat(world.openCauses())
                .as("stand run E2E-20260929-1, Н-15: the file travelled and the incident about it"
                        + " stood open, closable only by a verdict")
                .doesNotContain(IncidentClassifier.ATTACHMENT_TOO_LARGE);
    }

    @Test
    @DisplayName("LINK-30.1: a side that declares no length is closed at what was read past the limit")
    void anOversizedRowOfASideThatDeclaresNoLengthCarriesWhatWasCounted() {
        World world = new World(new AttachmentTransferSettings(
                java.time.Duration.ofMinutes(5), 16, AttachmentBudget.DEFAULTS));
        // sferaTasks reports metadata size in kilobytes and the real length only
        // as Content-Length, with the body (CONN-24.2) — so this is the path the
        // one system measured here actually takes.
        world.a.declaringNoContentLength();
        world.attach(SideLabel.A, "PPTS-1", "huge.bin", "a payload well past sixteen bytes");

        world.tick();
        int callsAfterTheFirstTick = world.a.attachmentCalls();
        world.tick();

        assertThat(carrier.ofPair(dsl(), world.pair))
                .singleElement()
                .satisfies(row -> assertThat(row.observedSize())
                        .as("a lower bound rather than the true length — reading on to the end is"
                                + " the download the limit exists to avoid — and being over the"
                                + " limit is what keeps the row closed")
                        .isGreaterThan(16));
        assertThat(world.a.attachmentCalls()).isEqualTo(callsAfterTheFirstTick);
    }

    @Test
    @DisplayName("OPS-4/LINK-30: one refusal on many pairs is one cause, not one cause per attachment")
    void oneRefusalOnManyAttachmentsIsOneCause() {
        World world = new World();
        world.attach(SideLabel.A, "PPTS-1", "one.log", "the first bytes");
        world.attach(SideLabel.A, "PPTS-1", "two.log", "the second bytes");
        UUID second = world.anotherPair("PPTS-2", "4343");
        world.attach(second, SideLabel.A, "PPTS-2", "three.log", "the third bytes");
        world.b.refuseAttachmentWrites(new ConnectorException("this system carries no attachments"));

        world.tick();

        assertThat(world.openFingerprints())
                .as("the whole detail is canonicalized and hashed into the fingerprint the threshold"
                        + " groups by, message included — so an attachment identifier written into"
                        + " it makes every attachment a cause of its own, the threshold never fires"
                        + " and v_incidents_by_cause shows no spike")
                .hasSize(1);
        assertThat(world.occurrencesOf(IncidentClassifier.ATTACHMENT_TRANSFER_REFUSED))
                .as("three refusals, two pairs, one cause: what grows is the count and the number of"
                        + " distinct pairs the threshold reads (OPS-11)")
                .isEqualTo(3);
    }

    @Test
    @DisplayName("LINK-30.5: an attachment detached after it was hashed closes its row and holds nothing")
    void anAttachmentDetachedAfterHashingIsClosedWithoutAnIncident() {
        World world = new World();
        world.attach(SideLabel.A, "PPTS-1", "evidence.log", "the bytes");
        world.attach(SideLabel.A, "PPTS-1", "healthy.log", "other bytes");
        // Hashed by an earlier tick that could not upload yet — the opposite
        // side was not fully known — and then detached by a person.
        StoredAttachmentRef detached = carrier.ofPair(dsl(), world.pair).stream()
                .filter(row -> row.fileName().equals("evidence.log"))
                .findFirst()
                .orElseThrow();
        carrier.hashed(dsl(), detached.id(), "a hash computed on an earlier tick", 9);
        world.a.detach("PPTS-1", detached.externalId());
        world.a.danglingAttachment(detached.externalId());

        world.tick();

        assertThat(world.openCauses())
                .as("a hashed row whose reference the record no longer names is not a dangling"
                        + " reference: there is nothing in the source system to go and look at, and"
                        + " an incident here would cut the pair out of the transfer for good over a"
                        + " file somebody legitimately removed")
                .isEmpty();
        assertThat(carrier.ofPair(dsl(), world.pair))
                .filteredOn(row -> row.id().equals(detached.id()))
                .singleElement()
                .satisfies(row -> {
                    assertThat(row.closed())
                            .as("closed rather than withdrawn: its hash is what stops the anti-join"
                                    + " carrying the file back from the opposite side (LINK-28.5)")
                            .isTrue();
                    assertThat(row.closedReason()).isEqualTo(AttachmentClosure.CONTENT_GONE);
                });
        assertThat(world.b.attachmentIds())
                .as("and the record's healthy attachment travels in the same tick")
                .hasSize(1);
    }

    @Test
    @DisplayName("CONN-21: a refused credential is the flow's failure, not a verdict on one pair")
    void aRefusedCredentialTravelsRatherThanBecomingAPerPairIncident() {
        World world = new World();
        world.attach(SideLabel.A, "PPTS-1", "evidence.log", "the bytes");
        world.b.refuseAttachmentWrites(new org.tasksyncronizer.core.connector.CredentialRefusedException(
                "the token this flow carries was not accepted"));

        assertThatCode(world::tick)
                .as("caught as a permanent refusal by the receiving system, a rotated token would"
                        + " leave every pair of the flow with a blocking incident of its own, each"
                        + " to be cleared by hand — while the flow-level PERMISSION_DENIED the job's"
                        + " boundary files, and the threshold that counts it, never happen")
                .isInstanceOf(org.tasksyncronizer.core.connector.CredentialRefusedException.class);
        assertThat(world.openCauses()).isEmpty();
        assertThat(carrier.ofPair(dsl(), world.pair))
                .allSatisfy(row -> assertThat(row.closed()).isFalse());
    }

    @Test
    @DisplayName("LINK-30.2: a reference the record still names with no content behind it is an incident")
    void aDanglingReferenceIsReported() {
        World world = new World();
        world.attach(SideLabel.A, "PPTS-1", "evidence.log", "the bytes");
        world.a.danglingAttachment(world.a.attachmentIds().get(0));

        world.tick();

        assertThat(world.openCauses())
                .as("the platform did not create this reference and may not remove it; where an"
                        + " operator goes is the source system")
                .contains(IncidentClassifier.ATTACHMENT_CONTENT_MISSING);
        assertThat(carrier.ofPair(dsl(), world.pair))
                .as("the row stays: the record still names the reference")
                .hasSize(1);
    }

    @Test
    @DisplayName("LINK-30.5: an attachment detached before hashing is withdrawn quietly")
    void anAttachmentDetachedBeforeHashingIsWithdrawnWithoutAnIncident() {
        World world = new World();
        world.attach(SideLabel.A, "PPTS-1", "evidence.log", "the bytes");
        // Intake has the reference; the attachment then goes away entirely —
        // the download answers exactly as a dangling reference does, and the
        // addressed read is what tells the two apart.
        String storageId = world.a.attachmentIds().get(0);
        world.a.detach("PPTS-1", storageId);
        world.a.danglingAttachment(storageId);

        world.tick();

        assertThat(world.openCauses()).isEmpty();
        assertThat(carrier.ofPair(dsl(), world.pair))
                .as("withdrawn, because nothing had hashed it — a hashed row is evidence the content"
                        + " was there and is never taken away")
                .isEmpty();
    }

    @Test
    @DisplayName("LINK-30.3/LINK-33.2: a permanent refusal is one incident per pair, and holds the pair")
    void aPermanentRefusalCostsOneIncidentAndHoldsThePair() {
        World world = new World();
        world.attach(SideLabel.A, "PPTS-1", "evidence.log", "the bytes");
        world.b.refuseAttachmentWrites(new ConnectorException("this system carries no attachments"));

        world.tick();
        long afterFirstTick = world.occurrencesOf(IncidentClassifier.ATTACHMENT_TRANSFER_REFUSED);
        world.tick();

        assertThat(world.openCauses()).contains(IncidentClassifier.ATTACHMENT_TRANSFER_REFUSED);
        assertThat(world.occurrencesOf(IncidentClassifier.ATTACHMENT_TRANSFER_REFUSED))
                .as("the pair is cut out of the transfer while the cause is open and undecided, so"
                        + " the same refusal is not met again and the unchanged incident is not"
                        + " re-issued on every tick")
                .isEqualTo(afterFirstTick);
    }

    @Test
    @DisplayName("LINK-30.4: a transient failure goes to the retry tiers and raises no incident")
    void aTransientFailureRaisesNothing() {
        World world = new World();
        world.attach(SideLabel.A, "PPTS-1", "evidence.log", "the bytes");
        world.b.refuseAttachmentWrites(
                new org.tasksyncronizer.core.connector.TransientConnectorException("the network blinked"));

        assertThatCode(world::tick)
                .as("a network blip is not an operator's errand")
                .isInstanceOf(org.tasksyncronizer.core.connector.TransientConnectorException.class);
        assertThat(world.openCauses()).isEmpty();
    }

    @Test
    @DisplayName("LINK-9.7: an attachment larger than the remaining budget is carried whole")
    void anAttachmentLargerThanTheBudgetIsCarriedWhole() {
        World world = new World(new AttachmentTransferSettings(
                java.time.Duration.ofMinutes(5), -1, new AttachmentBudget(10, 4)));
        world.attach(SideLabel.A, "PPTS-1", "evidence.log", "far more than four bytes");

        world.tick();

        assertThat(world.b.attachmentContent(world.b.attachmentIds().get(0)))
                .get()
                .as("a budget that cut a transfer off half way would make an attachment larger than"
                        + " the budget impossible to carry ever — every tick starting it and"
                        + " stopping in the same place, with no progress and nothing said")
                .isEqualTo("far more than four bytes".getBytes(StandardCharsets.UTF_8));
    }

    @Test
    @DisplayName("LINK-9.3: a pair that went while the bytes moved has nothing written for it")
    void aPairThatWentInTheMeantimeIsNotResurrected() {
        World world = new World();
        world.attach(SideLabel.A, "PPTS-1", "evidence.log", "the bytes");
        UUID pair = world.pair;

        // The window is what the lock-releasing job runs its bytes in; a pair
        // deleted there is the state the second grab has to meet.
        world.tick(work -> {
            Object outcome = work.get();
            // Deleted while the bytes were moving, which is what the second
            // grab of the lock has to meet: the reservation is what a pair with
            // no snapshot is, and this is the shortest way to make it vanish.
            dsl().execute("delete from attachment_ref where pair_id = ?", pair);
            dsl().execute("delete from entity_pair where id = ?", pair);
            return outcome;
        });

        assertThat(carrier.ofPair(dsl(), pair))
                .as("nothing is written for a pair that is no longer there, and no row of it is"
                        + " resurrected")
                .isEmpty();
    }

    @Test
    @DisplayName("LINK-9.2: a pair deferred on an unpaired link target still gets its attachments")
    void aDeferredPairStillGetsItsAttachments() {
        World world = new World();
        world.attach(SideLabel.A, "PPTS-1", "evidence.log", "the bytes");
        // As `defer` leaves it: the state, and where it is to return to.
        dsl().execute(
                "update entity_pair set state = 'DEFERRED', deferred_from = 'PENDING' where id = ?",
                world.pair);

        world.tick();

        assertThat(world.b.attachmentIds())
                .as("what is deferred is an operation about a link field, not the record — the same"
                        + " line APL-10 already drew for field changes")
                .hasSize(1);
    }

    @Test
    @DisplayName("LINK-12.3/ORCH-3: an unfinished transfer moves no pair state and records no wait")
    void anUnfinishedTransferLeavesThePairExactlyWhereItWas() {
        World world = new World();
        world.attach(SideLabel.A, "PPTS-1", "evidence.log", "the bytes");
        world.b.refuseAttachmentWrites(new ConnectorException("this system carries no attachments"));
        String before = stateOf(world.pair);

        world.tick();

        assertThat(stateOf(world.pair))
                .as("a refused attachment is an incident and never a transition: otherwise the"
                        + " exception that lets the lock down would smuggle a pair write outside it"
                        + " by another road (ORCH-3, condition 3)")
                .isEqualTo(before);
        assertThat(dsl().fetchCount(
                org.tasksyncronizer.core.jooq.tables.PendingOperation.PENDING_OPERATION,
                org.tasksyncronizer.core.jooq.tables.PendingOperation.PENDING_OPERATION.PAIR_ID
                        .eq(world.pair)))
                .as("an unfinished transfer is not a pending_operation, so the deferred-work TTL"
                        + " knows nothing of it and raises no DEPENDENCY_TIMEOUT over it")
                .isZero();
    }

    private static String stateOf(UUID pair) {
        return dsl().fetchValue(
                dsl().resultQuery("select state from entity_pair where id = ?", pair)
                        .coerce(org.jooq.impl.DSL.field("state", String.class)));
    }

    // ------------------------------------------------------------- the world

    /** Two systems, a flow between them, and one pair. */
    private final class World {

        private final InMemoryConnector a = InMemoryConnector.builder().build();
        private final InMemoryConnector b = InMemoryConnector.builder().build();
        private final UUID flow = newFlow();
        private final UUID pair;
        private AttachmentTransferCycle cycle;

        World() {
            this(AttachmentTransferSettings.DEFAULTS);
        }

        World(AttachmentTransferSettings settings) {
            this(settings, document());
        }

        World(JsonNode document) {
            this(AttachmentTransferSettings.DEFAULTS, document);
        }

        World(AttachmentTransferSettings settings, JsonNode document) {
            a.seed("PPTS-1", Instant.parse("2026-09-15T09:00:00Z"), MAPPER.createObjectNode());
            b.seed("4242", Instant.parse("2026-09-15T09:00:00Z"), MAPPER.createObjectNode());
            pair = pairedRecord(flow, "PPTS-1", "4242");
            new FlowConfigRepository().save(dsl(), flow, document, 0);
            cycle = cycleWith(settings);
        }

        /** The same world on a node restarted with other settings — a raised limit, say. */
        void restartWith(AttachmentTransferSettings settings) {
            cycle = cycleWith(settings);
        }

        private AttachmentTransferCycle cycleWith(AttachmentTransferSettings settings) {
            IncidentIntake intake = new StoringIncidentIntake(incidents, new FlowConfigRepository(), CLOCK);
            return new AttachmentTransferCycle(
                    new FlowConfigRepository(),
                    Connectors.of(Map.of("sferaTasks", a, "msTfs", b)),
                    new EntityPairRepository(),
                    carrier,
                    incidents,
                    intake,
                    IncidentThreshold.none(),
                    AttachmentMetrics.none(),
                    settings,
                    new MappingComputer(CrossFlowValueSource.noSubscriptions()),
                    AttachmentTransferCycle.Registries.empty(),
                    CLOCK);
        }

        /** A second pair of the same flow, for what is asked about a whole flow. */
        UUID anotherPair(String idOnA, String idOnB) {
            a.seed(idOnA, Instant.parse("2026-09-15T09:00:00Z"), MAPPER.createObjectNode());
            b.seed(idOnB, Instant.parse("2026-09-15T09:00:00Z"), MAPPER.createObjectNode());
            return pairedRecord(flow, idOnA, idOnB);
        }

        /** Attaches content the way a person would, and takes the reference in. */
        void attach(SideLabel side, String entityId, String fileName, String content) {
            attach(pair, side, entityId, fileName, content);
        }

        /** The same, taken in at {@code seenAt} — for a test whose rows' order matters. */
        void attach(SideLabel side, String entityId, String fileName, String content, Instant seenAt) {
            attach(pair, side, entityId, fileName, content, Clock.fixed(seenAt, ZoneOffset.UTC));
        }

        void attach(UUID pair, SideLabel side, String entityId, String fileName, String content) {
            attach(pair, side, entityId, fileName, content, CLOCK);
        }

        private void attach(
                UUID pair, SideLabel side, String entityId, String fileName, String content, Clock seenBy) {
            InMemoryConnector system = side == SideLabel.A ? a : b;
            system.withAttachment(entityId, fileName, content.getBytes(StandardCharsets.UTF_8));
            new StoredAttachmentIntake(carrier, seenBy).record(
                    dsl(), flow, pair, side,
                    Map.of("attachments", references(system, entityId)),
                    org.tasksyncronizer.core.mapping.SelectionMapping.of(
                            org.tasksyncronizer.core.flowconfig.FlowConfigEnvelope.of(document()), "task"));
        }

        void tick() {
            tick(java.util.function.Supplier::get);
        }

        /** The distinct causes open on this flow, as the threshold groups them (OPS-4, OPS-11). */
        List<String> openFingerprints() {
            return incidents.open(dsl(), flow).stream()
                    .map(incident -> incident.detail().fingerprint())
                    .distinct()
                    .toList();
        }

        List<IncidentClassifier> openCauses() {
            return incidents.open(dsl(), flow).stream()
                    .map(incident -> incident.classifier())
                    .toList();
        }

        long occurrencesOf(IncidentClassifier classifier) {
            return incidents.open(dsl(), flow).stream()
                    .filter(incident -> incident.classifier() == classifier)
                    .mapToLong(incident -> incident.occurrences())
                    .sum();
        }

        /** Runs one tick with a window a test can intervene in. */
        void tick(java.util.function.Function<java.util.function.Supplier<Object>, Object> window) {
            cycle.run(flow, dsl(), new FlowLockWindow() {
                @SuppressWarnings("unchecked")
                @Override
                public <T> T outsideTheLock(java.util.function.Supplier<T> work) {
                    return (T) window.apply((java.util.function.Supplier<Object>) work);
                }
            });
        }
    }

    /** The canonical value a `kind: attachmentRef` mapping would produce for this record. */
    private static JsonNode references(InMemoryConnector system, String entityId) {
        JsonNode payload = system.get(entityId).orElseThrow().nativePayload();
        var array = MAPPER.createArrayNode();
        for (JsonNode element : payload.path(InMemoryConnector.ATTACHMENTS_FIELD)) {
            array.addObject()
                    .put("id", element.path("id").asText())
                    .put("fileName", element.path("name").asText())
                    .put("contentType", element.path("contentType").asText());
        }
        return array;
    }


    /**
     * Both sides read their references and write one scalar, so each direction
     * is open (FC-10, D139): LINK-19 carries attachments only where the flow
     * writes, and a document writing nothing anywhere would carry nothing.
     */
    private static JsonNode document() {
        return document(false);
    }

    /** The same, with the own side declared {@code polled: false} when {@code ownUnpolled}. */
    private static JsonNode document(boolean ownUnpolled) {
        try {
            return MAPPER.readTree("""
                    {
                      "sides": {"A": {"connector": "sferaTasks", "own": true%s},
                                "B": {"connector": "msTfs"}},
                      "attachments": {"transferAttachments": true},
                      "selections": {"task": {"mappings": {
                        "A": {"canonFields": {"attachments": {"kind": "attachmentRef"},
                                              "title": {"kind": "scalar"}},
                              "read": {"attachments": [{"nativeField": "attachments",
                                        "expression": "attachments.{'id': id, 'fileName': name}"}],
                                       "title": "name"},
                              "write": {"title": "name"}},
                        "B": {"canonFields": {"attachments": {"kind": "attachmentRef"},
                                              "title": {"kind": "scalar"}},
                              "read": {"attachments": [{"nativeField": "attachments",
                                        "expression": "attachments.{'id': id, 'fileName': name}"}],
                                       "title": "title"},
                              "write": {"title": "title"}}
                      }}}
                    }
                    """.formatted(ownUnpolled ? ", \"polled\": false" : ""));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
