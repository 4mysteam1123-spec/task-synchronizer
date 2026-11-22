package org.tasksyncronizer.core.comments;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.connector.CommentTextFormat;
import org.tasksyncronizer.core.connector.ConnectorException;
import org.tasksyncronizer.core.connector.CredentialRefusedException;
import org.tasksyncronizer.core.connector.ExternalComment;
import org.tasksyncronizer.core.connector.InMemoryConnector;
import org.tasksyncronizer.core.connector.PermissionDeniedException;
import org.tasksyncronizer.core.connector.RateLimitedException;
import org.tasksyncronizer.core.connector.TransientConnectorException;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.initialload.Connectors;
import org.tasksyncronizer.core.operatorconsole.IncidentClassifier;
import org.tasksyncronizer.core.operatorconsole.IncidentIntake;
import org.tasksyncronizer.core.operatorconsole.IncidentThreshold;
import org.tasksyncronizer.core.operatorconsole.Resolution;
import org.tasksyncronizer.core.operatorconsole.ResolutionRepository;
import org.tasksyncronizer.core.operatorconsole.StoringIncidentIntake;
import org.tasksyncronizer.core.operatorconsole.SyncIncident;
import org.tasksyncronizer.core.operatorconsole.SyncIncidentRepository;
import org.tasksyncronizer.core.pair.EntityPairRepository;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The comment job, end to end against a real database and two fakes that behave
 * as the measured systems do: a fresh identifier per write, no identity by
 * content, and an author and date the receiving system stamps for itself.
 */
class CommentTransferCycleTest extends AbstractCommentPostgresTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Instant NOON = Instant.parse("2026-09-16T12:00:00Z");

    private final CommentRefRepository carrier = new CommentRefRepository();
    private final CommentScanRepository scans = new CommentScanRepository();
    private final SyncIncidentRepository incidents = new SyncIncidentRepository();

    @Test
    @DisplayName("CMT-1: a comment written on one side arrives on the other, once")
    void aCommentTravelsOnce() {
        World world = new World();
        world.a.withComment("PPTS-1", "первый", "ivanov");

        world.tick();

        assertThat(world.b.commentsOn("4242")).extracting(ExternalComment::text)
                .containsExactly("первый");
        assertThat(carrier.ofPair(dsl(), world.pair))
                .as("two rows: the original and the copy that names it")
                .hasSize(2);
    }

    @Test
    @DisplayName("RST-8.2: a re-created record gets the survivor's originals, and copies of lost originals with two headers")
    void aRestoredRecordGetsItsCommentsBack() {
        World world = new World(CommentAttribution.HEADER, CommentTransferSettings.DEFAULTS);
        world.a.withComment("PPTS-1", "написано на удалённой записи", "ivanov");
        world.b.withComment("4242", "written on the survivor", "smith");
        world.tick();
        assertThat(world.b.commentsOn("4242")).hasSize(2);

        // The own record goes and the pair is rebound, then created again under
        // a new number (RST-4, RST-5).
        org.tasksyncronizer.core.pair.PairLifecycle lifecycle = new org.tasksyncronizer.core.pair.PairLifecycle(
                world.clock, new org.tasksyncronizer.core.links.PendingOperations());
        lifecycle.transition(dsl(), world.pair, org.tasksyncronizer.core.pair.PairState.SYNCED);
        lifecycle.rebindForRestore(dsl(), world.pair, SideLabel.A,
                org.tasksyncronizer.core.pair.RestoreReason.MASTER_RESTORE);
        world.a.seed("PPTS-2", NOON, MAPPER.createObjectNode());
        new org.tasksyncronizer.core.pair.EntityPairRepository()
                .recordCounterpart(dsl(), world.pair, SideLabel.A, "PPTS-2");
        lifecycle.transition(dsl(), world.pair, org.tasksyncronizer.core.pair.PairState.SYNCED);

        world.markBoth();
        world.tick();

        assertThat(world.a.commentsOn("PPTS-2")).extracting(ExternalComment::text)
                .as("both come back: the survivor's own comment as an original, and its copy of the"
                        + " comment the lost record held — read now as an original, under a second"
                        + " attribution header, which is the honest statement of where the text came from")
                .hasSize(2)
                .anySatisfy(text -> assertThat(text).contains("written on the survivor"))
                .anySatisfy(text -> assertThat(text)
                        .contains("написано на удалённой записи")
                        .contains("msTfs:")
                        .contains("sferaTasks:"));
    }

    @Test
    @DisplayName("CMT-1.1: a repeated tick over a settled pair writes nothing")
    void arepeatedTickWritesNothing() {
        World world = new World();
        world.a.withComment("PPTS-1", "первый", "ivanov");
        world.tick();

        world.tick();

        assertThat(world.b.commentsOn("4242"))
                .as("idempotence rests on the carrier's row, never on comparing text: the same text"
                        + " written twice is two comments in both systems")
                .hasSize(1);
    }

    @Test
    @DisplayName("CMT-2.1: a copy does not travel back")
    void aCopyIsNeverCarriedBack() {
        World world = new World();
        world.a.withComment("PPTS-1", "первый", "ivanov");
        world.tick();

        world.markBoth();
        world.tick();

        assertThat(world.a.commentsOn("PPTS-1"))
                .as("the copy on B is recognized by its carrier row, so B's side has no original to"
                        + " carry — the attribution header never has to be recognized (CMT-5)")
                .hasSize(1);
    }

    @Test
    @DisplayName("CMT-1.2: two identical texts written independently both travel")
    void twoIdenticalTextsBothTravel() {
        World world = new World();
        world.a.withComment("PPTS-1", "+1", "ivanov");
        world.a.withComment("PPTS-1", "+1", "petrov");

        world.tick();

        assertThat(world.b.commentsOn("4242"))
                .as("collapsing them would lose one, and two people legitimately write the same thing")
                .hasSize(2);
    }

    @Test
    @DisplayName("CMT-1.3: both sides adding between two ticks is not a conflict")
    void bothSidesAddingIsNoConflict() {
        World world = new World();
        world.a.withComment("PPTS-1", "с нашей стороны", "ivanov");
        world.b.withComment("4242", "from the other side", "smith");

        world.tick();

        assertThat(world.a.commentsOn("PPTS-1")).hasSize(2);
        assertThat(world.b.commentsOn("4242")).hasSize(2);
        assertThat(world.openCauses()).isEmpty();
    }

    @Test
    @DisplayName("CMT-5.1: the attribution header names the author, the time, the zone and the connector")
    void theHeaderIsRenderedExactly() {
        World world = new World(CommentAttribution.HEADER,
                new CommentTransferSettings(Duration.ofMinutes(5), 50, 200, ZoneId.of("Europe/Moscow")));
        world.b.withComment("4242", "текст комментария", "ivanov", Instant.parse("2026-09-15T09:00:00Z"));

        world.tick();

        assertThat(world.a.commentsOn("PPTS-1")).singleElement().satisfies(comment ->
                assertThat(comment.text()).isEqualTo(
                        "ivanov, 15.09.2026 12:00 (Europe/Moscow), msTfs:\n\nтекст комментария"));
    }

    @Test
    @DisplayName("CMT-5: an author nobody has mapped still travels, and raises nothing")
    void anUnmappedAuthorStopsNothing() {
        World world = new World(CommentAttribution.HEADER, CommentTransferSettings.DEFAULTS);
        world.a.withComment("PPTS-1", "текст", "nobody-knows-this-login");

        world.tick();

        assertThat(world.b.commentsOn("4242")).hasSize(1);
        assertThat(world.openCauses())
                .as("a signature is written for a person to read, and resolving it through the"
                        + " identity registry would stop a text over the line above it")
                .isEmpty();
    }

    @Test
    @DisplayName("CMT-6.3: HTML going into a plain-text system arrives with no tag at all")
    void htmlIsTranslatedOnItsWayOut() {
        World world = new World();
        world.b.withComment("4242", "<p>first</p><p>second</p>", "smith");

        world.tick();

        assertThat(world.a.commentsOn("PPTS-1")).singleElement().satisfies(comment ->
                assertThat(comment.text()).isEqualTo("first\n\nsecond"));
    }

    @Test
    @DisplayName("CMT-6.4: plain text going into an HTML system keeps every character")
    void plainTextIsEscapedOnItsWayOut() {
        World world = new World();
        world.a.withComment("PPTS-1", "a<b & c", "ivanov");

        world.tick();

        assertThat(world.b.commentsOn("4242")).singleElement().satisfies(comment ->
                assertThat(comment.text()).isEqualTo("a&lt;b &amp; c"));
    }

    @Test
    @DisplayName("CMT-8.2: a budget carries the oldest and the next tick continues from there")
    void abudgetLeavesTheRestToTheNextTick() {
        World world = new World(CommentAttribution.NONE,
                new CommentTransferSettings(Duration.ofMinutes(5), 50, 2, ZoneId.of("UTC")));
        for (int i = 1; i <= 5; i++) {
            world.a.withComment("PPTS-1", "комментарий " + i, "ivanov");
        }

        world.tick();
        assertThat(world.b.commentsOn("4242")).extracting(ExternalComment::text)
                .as("originals are written in createdAt order")
                .containsExactly("комментарий 1", "комментарий 2");

        world.tick();

        assertThat(world.b.commentsOn("4242")).extracting(ExternalComment::text)
                .as("the cut-off pair-side comes back by itself, through its untransferred"
                        + " originals rather than through a second mark")
                .containsExactly("комментарий 1", "комментарий 2", "комментарий 3", "комментарий 4");
    }

    @Test
    @DisplayName("CMT-8.3: an original deleted before it travelled is closed, quietly")
    void anOriginalDeletedBeforeTransferIsClosed() {
        World world = new World(CommentAttribution.NONE,
                new CommentTransferSettings(Duration.ofMinutes(5), 50, 1, ZoneId.of("UTC")));
        world.a.withComment("PPTS-1", "первый", "ivanov");
        world.a.withComment("PPTS-1", "второй", "ivanov");
        String second = world.a.commentsOn("PPTS-1").get(1).id();
        world.tick();

        world.a.removeComment("PPTS-1", second);
        world.tick();

        assertThat(world.b.commentsOn("4242")).extracting(ExternalComment::text)
                .containsExactly("первый");
        assertThat(world.openCauses())
                .as("a person deleted a comment before it travelled; there is no incident in that")
                .isEmpty();
        assertThat(carrier.untransferred(dsl(), world.pair, SideLabel.A))
                .as("the row is closed rather than deleted: deleted, the next read would take the"
                        + " comment in as new — except that it is gone, which is the point")
                .isEmpty();
    }

    @Test
    @DisplayName("CMT-8.5: a side the flow cannot carry from is not read at all")
    void asideWithNowhereToCarryToIsNotRead() {
        World world = new World(oneWayDocument());
        world.a.withComment("PPTS-1", "первый", "ivanov");
        world.b.withComment("4242", "from the other side", "smith");
        int before = world.a.commentCalls() + world.b.commentCalls();

        world.tick();

        assertThat(world.a.commentsOn("PPTS-1"))
                .as("the flow writes to B only, so A's originals travel and B's have nowhere to go")
                .hasSize(1);
        assertThat(world.b.commentsOn("4242")).hasSize(2);
        assertThat(world.b.commentCalls() - before)
                .as("B is written to and never read for its own originals: a read there would be an"
                        + " external call whose answer nothing could act on")
                .isLessThanOrEqualTo(1);
    }

    @Test
    @DisplayName("CMT-7.5: со стороны polled: false комментарии не читаются и не едут, а после возврата едут")
    void aSideDeclaredUnpolledGivesNoCommentsUntilPollingIsBack() {
        World world = new World(unpolledOwnDocument());
        world.a.withComment("PPTS-1", "первый", "ivanov");
        world.b.withComment("4242", "from the other side", "smith");

        world.tick();

        assertThat(world.a.commentReads())
                .as("направление из стороны закрыто (D139), поэтому её не читают ни по отметке, ни"
                        + " как ни разу не просмотренную")
                .isZero();
        assertThat(world.b.commentsOn("4242")).extracting(ExternalComment::text)
                .containsExactly("from the other side");
        assertThat(world.a.commentsOn("PPTS-1")).extracting(ExternalComment::text)
                .as("открытое направление несёт как прежде")
                .contains("from the other side");

        new FlowConfigRepository().save(dsl(), world.flow, document(CommentAttribution.NONE), 1);
        world.tick();

        assertThat(world.b.commentsOn("4242")).extracting(ExternalComment::text)
                .as("пара-сторона осталась ни разу не просмотренной и стала работой, когда признак"
                        + " вернули: накопленный оригинал уехал")
                .containsExactly("from the other side", "первый");
    }

    @Test
    @DisplayName("CMT-8.11: отметка на стороне polled: false не снимается без чтения и после возврата признака ведёт к чтению")
    void aMarkOnAnUnpolledSideOutlivesTheClosedDirection() {
        World world = new World();
        world.tick();
        // The poll marked the record shortly before the operator switched the
        // side's polling off: the comment was there, nobody has read it yet.
        world.a.withComment("PPTS-1", "написан до выключения опроса", "ivanov");
        world.markBoth();
        new FlowConfigRepository().save(dsl(), world.flow, unpolledOwnDocument(), 1);
        int readsBefore = world.a.commentReads();

        world.tick();

        assertThat(world.a.commentReads())
                .as("направление из стороны закрыто: читать её не за чем (CMT-8.10)")
                .isEqualTo(readsBefore);
        assertThat(world.b.commentsOn("4242")).isEmpty();

        new FlowConfigRepository().save(dsl(), world.flow, document(CommentAttribution.NONE), 2);
        world.tick();

        assertThat(world.b.commentsOn("4242")).extracting(ExternalComment::text)
                .as("отметка дожила до открытия направления, и сторону прочитали, хотя опрос запись"
                        + " больше не доставлял; снятая без чтения, она оставила бы комментарий"
                        + " непрочитанным до следующей доставки — а у записи, правленной раньше"
                        + " возобновлённого окна, её не будет")
                .containsExactly("написан до выключения опроса");
    }

    @Test
    @DisplayName("CMT-8.10: оригиналы стороны polled: false не отбирают её к работе и не читаются")
    void untransferredOriginalsOfAnUnpolledSideDoNotBringItBack() {
        World world = new World(CommentAttribution.NONE,
                new CommentTransferSettings(Duration.ofMinutes(5), 50, 1, ZoneId.of("UTC")));
        world.a.withComment("PPTS-1", "первый", "ivanov");
        world.a.withComment("PPTS-1", "второй", "ivanov");
        world.tick();
        assertThat(world.b.commentsOn("4242"))
                .as("предпосылка: бюджет записи оставил на стороне A неперенесённый оригинал")
                .hasSize(1);
        new FlowConfigRepository().save(dsl(), world.flow, unpolledOwnDocument(), 1);
        int readsBefore = world.a.commentReads();

        world.tick();

        assertThat(world.a.commentReads())
                .as("третья ветвь отбирает сторону, только если из неё есть куда везти")
                .isEqualTo(readsBefore);
        assertThat(world.b.commentsOn("4242")).hasSize(1);
    }

    @Test
    @DisplayName("CMT-8.10: резерв на стороне polled: false читается по ветви резерва")
    void aReservationOnAnUnpolledSideIsStillSettled() {
        World world = new World();
        world.b.withComment("4242", "from the other side", "smith");
        world.a.loseTheAnswerToTheNextCommentWrite(
                new TransientConnectorException("the response never came"));
        assertThatThrownBy(world::tick).isInstanceOf(TransientConnectorException.class);
        assertThat(carrier.reservationsOn(dsl(), world.pair, SideLabel.A)).hasSize(1);
        new FlowConfigRepository().save(dsl(), world.flow, unpolledOwnDocument(), 1);

        world.tick();

        assertThat(carrier.reservationsOn(dsl(), world.pair, SideLabel.A))
                .as("копию, уже записанную в сторону, надо опознать, чем бы ни было закрыто"
                        + " направление из неё (CMT-9)")
                .isEmpty();
        assertThat(world.a.commentsOn("PPTS-1")).hasSize(1);
    }

    @Test
    @DisplayName("CMT-8.4: a tombstone is neither read nor written")
    void atombstoneIsLeftAlone() {
        World world = new World();
        world.a.withComment("PPTS-1", "первый", "ivanov");
        new EntityPairRepository().updateState(dsl(), world.pair,
                org.tasksyncronizer.core.pair.PairState.PENDING,
                org.tasksyncronizer.core.pair.PairState.DELETED, null, null, NOON);

        world.tick();

        assertThat(world.b.commentsOn("4242")).isEmpty();
    }

    @Test
    @DisplayName("CMT-8.6: «no such record» drops the reservation and stops the asking")
    void anAbsentTargetIsASignalAndNotAnIncident() {
        World world = new World();
        world.a.withComment("PPTS-1", "первый", "ivanov");
        world.b.refuseCommentWrites(new org.tasksyncronizer.core.connector.TargetMissingException(
                "4242", "no such work item"));

        world.tick();

        assertThat(world.openCauses())
                .as("what became of the record is `deletions`' question, not this job's")
                .isEmpty();
        assertThat(carrier.reservationsOn(dsl(), world.pair, SideLabel.B))
                .as("the record that was being written to is not there, so there is nothing the"
                        + " reservation could later be settled against")
                .isEmpty();

        int callsAfterTheRefusal = world.a.commentCalls() + world.b.commentCalls();
        world.tick();

        assertThat(world.a.commentCalls() + world.b.commentCalls())
                .as("and it is not asked again until a poll delivers the record")
                .isEqualTo(callsAfterTheRefusal);
    }

    @Test
    @DisplayName("CMT-9.1: a write whose answer never came is found by its text, not written again")
    void alostAnswerIsSettledByTheCheck() {
        World world = new World();
        world.a.withComment("PPTS-1", "первый", "ivanov");
        world.b.loseTheAnswerToTheNextCommentWrite(
                new TransientConnectorException("the response never came"));

        assertThatThrownBy(world::tick)
                .as("sent, outcome unknown: the failure travels to the retry tiers, and the"
                        + " reservation stays for the next tick to settle (CONN-25.4)")
                .isInstanceOf(TransientConnectorException.class);
        assertThat(world.b.commentsOn("4242"))
                .as("the system took it; the platform does not know its identifier")
                .hasSize(1);
        assertThat(carrier.reservationsOn(dsl(), world.pair, SideLabel.B)).hasSize(1);

        world.markBoth();
        world.tick();

        assertThat(world.b.commentsOn("4242"))
                .as("writing again after a timeout is exactly the duplicate CMT-1.1 forbids")
                .hasSize(1);
        assertThat(carrier.reservationsOn(dsl(), world.pair, SideLabel.B)).isEmpty();
        assertThat(world.openCauses()).isEmpty();
    }

    @Test
    @DisplayName("CMT-9.2: a check that cannot tell two apart raises rather than choosing")
    void anambiguousCheckRaises() {
        World world = new World();
        world.a.withComment("PPTS-1", "+1", "ivanov");
        world.b.loseTheAnswerToTheNextCommentWrite(
                new TransientConnectorException("the response never came"));
        assertThatThrownBy(world::tick).isInstanceOf(TransientConnectorException.class);
        // A person writes the same text on the receiving side before the check
        // runs: two unknown comments, both matching what was sent.
        world.b.withComment("4242", "+1", "smith");

        world.markBoth();
        world.tick();

        assertThat(world.openCauses()).containsExactly(IncidentClassifier.COMMENT_UNCONFIRMED);
        assertThat(world.a.commentsOn("PPTS-1"))
                .as("and neither of the two travels back while it is open — one of them is the"
                        + " platform's own copy and it cannot tell which")
                .hasSize(1);
    }

    @Test
    @DisplayName("CMT-9.3: a repeat that finds nothing is the operator saying the copy is not there")
    void arepeatWithNoMatchWritesTheCopyAgain() {
        World world = new World();
        world.a.withComment("PPTS-1", "первый", "ivanov");
        world.b.refuseCommentWrites(new TransientConnectorException("the response never came"));
        assertThatThrownBy(world::tick).isInstanceOf(TransientConnectorException.class);
        world.b.refuseCommentWrites(null);
        // The system wrote nothing, so the check finds no match: that is the
        // reservation the operator's repeat settles.
        world.markBoth();
        world.tick();
        assertThat(world.openCauses()).containsExactly(IncidentClassifier.COMMENT_UNCONFIRMED);

        world.retry(IncidentClassifier.COMMENT_UNCONFIRMED);
        world.markBoth();
        world.tick();
        // The reservation stands on B and its original on A. Units are taken
        // in pair-then-side order, so the tick that drops the reservation has
        // already looked at A — the original is work again on A's next look,
        // which its untransferred row brings about by itself.
        world.tick();

        assertThat(world.b.commentsOn("4242"))
                .as("zero matches on a settled reservation is the operator's statement that the copy"
                        + " is not there; the reservation goes and the copy is written again")
                .extracting(ExternalComment::text).containsExactly("первый");
        assertThat(world.openCauses())
                .as("and nothing written to B waits for a verdict any more, so the question is closed")
                .isEmpty();
    }

    @Test
    @DisplayName("CMT-8: a side whose reservation waits for a verdict is not read again on every tick")
    void aReservationWaitingForAVerdictCostsNoReadPerTick() {
        World world = new World();
        world.a.withComment("PPTS-1", "первый", "ivanov");
        world.b.refuseCommentWrites(new TransientConnectorException("the response never came"));
        assertThatThrownBy(world::tick).isInstanceOf(TransientConnectorException.class);
        world.b.refuseCommentWrites(null);
        world.tick();
        assertThat(world.openCauses()).containsExactly(IncidentClassifier.COMMENT_UNCONFIRMED);
        int callsOnceRaised = world.a.commentCalls() + world.b.commentCalls();

        world.tick();
        world.tick();

        assertThat(world.a.commentCalls() + world.b.commentCalls())
                .as("the incident is open and undecided, so a read can settle nothing: without this"
                        + " the side is an external call on every tick for as long as nobody looks")
                .isEqualTo(callsOnceRaised);
    }

    @Test
    @DisplayName("CMT-8.9: after the verdict the reservation is checked again with no poll having marked it")
    void theVerdictAloneBringsTheReservationBack() {
        World world = new World();
        world.a.withComment("PPTS-1", "первый", "ivanov");
        world.b.refuseCommentWrites(new TransientConnectorException("the response never came"));
        assertThatThrownBy(world::tick).isInstanceOf(TransientConnectorException.class);
        world.b.refuseCommentWrites(null);
        world.tick();
        assertThat(world.openCauses()).containsExactly(IncidentClassifier.COMMENT_UNCONFIRMED);

        world.retry(IncidentClassifier.COMMENT_UNCONFIRMED);
        world.tick();
        world.tick();

        assertThat(world.b.commentsOn("4242"))
                .as("an operator's RETRY_CAUSE is the whole of what they do; a reservation that waited"
                        + " for somebody to edit the record as well would leave the retry doing nothing")
                .extracting(ExternalComment::text).containsExactly("первый");
    }

    @Test
    @DisplayName("CMT-10.1: a permanent refusal is one incident per pair, and stops the writing")
    void apermanentRefusalCostsOneIncidentPerPair() {
        World world = new World();
        world.a.withComment("PPTS-1", "первый", "ivanov");
        world.a.withComment("PPTS-1", "второй", "ivanov");
        world.b.refuseCommentWrites(new PermissionDeniedException("POST comments on 4242 was refused on rights (403)"));

        world.tick();

        assertThat(world.openCauses()).containsExactly(IncidentClassifier.COMMENT_TRANSFER_REFUSED);
        int callsAfterTheRefusal = world.a.commentCalls() + world.b.commentCalls();

        world.tick();

        assertThat(world.a.commentCalls() + world.b.commentCalls())
                .as("the pair is out of the transfer while the incident stands: a refusal on every"
                        + " tick is what one incident per pair exists to prevent")
                .isEqualTo(callsAfterTheRefusal);
    }

    @Test
    @DisplayName("CMT-10.7: a refused read is not repeated on every tick, and comes back on the verdict alone")
    void arefusedReadWaitsForAVerdict() {
        World world = new World();
        world.a.refuseCommentReads(new ConnectorException("this collection serves no comments"));
        world.tick();
        assertThat(world.openCauses()).containsExactly(IncidentClassifier.COMMENT_READ_REFUSED);
        int readsOnceRaised = world.a.commentCalls();

        world.tick();
        world.tick();

        assertThat(world.a.commentCalls())
                .as("A was never looked at, so «never looked at» would select it on every tick and"
                        + " the same refusal would cost a call and a bumped incident each time")
                .isEqualTo(readsOnceRaised);

        world.a.refuseCommentReads(null);
        world.a.withComment("PPTS-1", "первый", "ivanov");
        world.retry(IncidentClassifier.COMMENT_READ_REFUSED);
        world.tick();

        assertThat(world.b.commentsOn("4242"))
                .as("the operator's RETRY_CAUSE is the whole of what they do: whatever brought the side"
                        + " here brings it back")
                .extracting(ExternalComment::text).containsExactly("первый");
        assertThat(world.openCauses())
                .as("the read went through, which is what the incident asked")
                .isEmpty();
    }

    @Test
    @DisplayName("CMT-10.4: a refused write whose original was deleted is closed once the verdict is in")
    void aVerdictOverADeletedOriginalClosesTheRefusal() {
        World world = new World();
        world.a.withComment("PPTS-1", "первый", "ivanov");
        String original = world.a.commentsOn("PPTS-1").get(0).id();
        world.b.refuseCommentWrites(new PermissionDeniedException("POST comments on 4242 was refused on rights (403)"));
        world.tick();
        assertThat(world.openCauses()).containsExactly(IncidentClassifier.COMMENT_TRANSFER_REFUSED);

        // The way out the incident's own message offers: delete the original,
        // and retry.
        world.a.removeComment("PPTS-1", original);
        world.retry(IncidentClassifier.COMMENT_TRANSFER_REFUSED);
        world.tick();
        world.tick();

        assertThat(world.b.commentsOn("4242")).isEmpty();
        assertThat(world.openCauses())
                .as("nothing is owed to B any more and nothing written to B waits to be recognized;"
                        + " left open, the row would count towards the threshold for ever")
                .isEmpty();
    }

    @Test
    @DisplayName("CMT-10.5: a refused write that landed after all is closed by the check that finds it")
    void aRefusedWriteThatLandedIsSettledByTheCheck() {
        World world = new World();
        world.a.withComment("PPTS-1", "первый", "ivanov");
        world.b.loseTheAnswerToTheNextCommentWrite(
                new PermissionDeniedException("POST comments on 4242 was refused on rights (403)"));

        world.tick();
        world.markBoth();
        world.tick();

        assertThat(world.b.commentsOn("4242")).hasSize(1);
        assertThat(world.openCauses())
                .as("the comment is on B, so the refusal is answered — and an open one would hold the"
                        + " pair over a comment that has been delivered")
                .isEmpty();

        world.a.withComment("PPTS-1", "второй", "ivanov");
        world.markBoth();
        world.tick();

        assertThat(world.b.commentsOn("4242")).extracting(ExternalComment::text)
                .as("and the pair is not held")
                .containsExactly("первый", "второй");
    }

    @Test
    @DisplayName("CMT-10: a refusal that still stands after the verdict is the same incident, counted again")
    void aRefusalThatStandsAfterTheVerdictStaysOnItsRow() {
        World world = new World();
        world.a.withComment("PPTS-1", "первый", "ivanov");
        world.b.refuseCommentWrites(new PermissionDeniedException("POST comments on 4242 was refused on rights (403)"));
        world.tick();
        UUID refused = world.open().get(0).id();

        world.retry(IncidentClassifier.COMMENT_TRANSFER_REFUSED);
        world.tick();
        world.tick();

        assertThat(world.open())
                .as("an operator reads a fresh row as a new problem rather than as their fix not having"
                        + " worked (OPS-9)")
                .singleElement()
                .satisfies(incident -> {
                    assertThat(incident.id()).isEqualTo(refused);
                    assertThat(incident.occurrences()).isEqualTo(2);
                });
    }

    @Test
    @DisplayName("CMT-10.8: a read refused on both sides is two incidents, and neither side is read again")
    void aReadRefusedOnBothSidesIsOneIncidentPerSide() {
        World world = new World();
        world.a.refuseCommentReads(new ConnectorException("this system serves no comments"));
        world.b.refuseCommentReads(new ConnectorException("this collection serves no comments"));

        world.tick();

        assertThat(world.open())
                .as("one incident per pair, side and cause: merged into one row, the second side keeps"
                        + " no record of its refusal and is read, and refused, on every tick")
                .extracting(SyncIncident::side)
                .containsExactlyInAnyOrder(SideLabel.A, SideLabel.B);
        assertThat(world.open())
                .as("and the detail says which side, since the side is part of the cause")
                .allSatisfy(incident -> assertThat(incident.detail().fields())
                        .containsEntry("side", incident.side().name()));
        int readsOnceRaised = world.a.commentCalls() + world.b.commentCalls();

        world.tick();
        world.tick();

        assertThat(world.a.commentCalls() + world.b.commentCalls()).isEqualTo(readsOnceRaised);
    }

    @Test
    @DisplayName("OPS-10.4: one RETRY_CAUSE releases every pair the refusal held")
    void oneRetryReleasesEveryPairTheRefusalHeld() {
        World world = new World();
        UUID second = world.anotherPair("PPTS-2", "4243");
        world.a.withComment("PPTS-1", "первый", "ivanov");
        world.a.withComment("PPTS-2", "второй", "ivanov");
        world.b.refuseCommentWrites(new PermissionDeniedException("POST comments was refused on rights (403)"));
        world.tick();
        assertThat(world.open()).extracting(SyncIncident::pairId)
                .containsExactlyInAnyOrder(world.pair, second);

        world.b.refuseCommentWrites(null);
        world.retry(IncidentClassifier.COMMENT_TRANSFER_REFUSED);
        world.tick();
        world.tick();

        assertThat(world.b.commentsOn("4242")).hasSize(1);
        assertThat(world.b.commentsOn("4243"))
                .as("the right was granted once and the operator said so once: a button per record is"
                        + " what OPS-10.2 forbids")
                .hasSize(1);
        assertThat(world.openCauses()).isEmpty();
    }

    @Test
    @DisplayName("CMT-9.5: a write refused for its call budget leaves no reservation to settle")
    void aRateLimitedWriteLeavesNothingToSettle() {
        World world = new World();
        world.a.withComment("PPTS-1", "первый", "ivanov");
        world.b.refuseCommentWrites(new RateLimitedException("POST comments returned 429"));

        assertThatThrownBy(world::tick)
                .as("still a transient failure, and still the retry tiers' (D19, D35)")
                .isInstanceOf(RateLimitedException.class);
        assertThat(carrier.reservationsOn(dsl(), world.pair, SideLabel.B))
                .as("the system said it did not take the request; a reservation left over it could only"
                        + " ever be settled by an operator")
                .isEmpty();

        world.b.refuseCommentWrites(null);
        world.tick();

        assertThat(world.b.commentsOn("4242")).hasSize(1);
        assertThat(world.openCauses())
                .as("every tick of a rate limit would otherwise be a COMMENT_UNCONFIRMED")
                .isEmpty();
    }

    @Test
    @DisplayName("CMT-9: a write refused as unauthenticated leaves no reservation to settle")
    void anUnauthenticatedWriteLeavesNothingToSettle() {
        World world = new World();
        world.a.withComment("PPTS-1", "первый", "ivanov");
        world.b.refuseCommentWrites(new CredentialRefusedException("POST comments was not accepted as authenticated (401)"));

        assertThatThrownBy(world::tick).isInstanceOf(CredentialRefusedException.class);
        assertThat(carrier.reservationsOn(dsl(), world.pair, SideLabel.B)).isEmpty();

        world.b.refuseCommentWrites(null);
        world.tick();

        assertThat(world.b.commentsOn("4242")).hasSize(1);
        assertThat(world.openCauses()).isEmpty();
    }

    @Test
    @DisplayName("CMT-10: a side that refuses the read is its own cause, in its own place")
    void arefusedReadIsItsOwnCause() {
        World world = new World();
        world.a.refuseCommentReads(new ConnectorException("this collection serves no comments"));

        world.tick();

        assertThat(world.openCauses())
                .as("an operator goes to the account's rights or to the API's composition, which is"
                        + " a different place from a refused write")
                .contains(IncidentClassifier.COMMENT_READ_REFUSED);
    }

    @Test
    @DisplayName("CMT-10.3: a transient refusal goes to the retry tiers and raises nothing")
    void atransientRefusalIsNotAnIncident() {
        World world = new World();
        world.a.refuseCommentReads(new TransientConnectorException("the network blinked"));

        assertThatThrownBy(world::tick)
                .as("a network blip is not an operator's errand (D19, D35)")
                .isInstanceOf(TransientConnectorException.class);
        assertThat(world.openCauses()).isEmpty();
    }

    @Test
    @DisplayName("CMT-4.1: a flow that declares no transfer reads nothing and writes nothing")
    void aflowThatDeclaresNothingDoesNothing() {
        World world = new World(silentDocument());
        world.a.withComment("PPTS-1", "первый", "ivanov");

        world.tick();

        assertThat(world.a.commentCalls() + world.b.commentCalls()).isZero();
        assertThat(world.b.commentsOn("4242")).isEmpty();
    }

    private final class World {

        private final InMemoryConnector a = InMemoryConnector.builder()
                .commentTextFormat(CommentTextFormat.PLAIN).build();
        private final InMemoryConnector b = InMemoryConnector.builder()
                .commentTextFormat(CommentTextFormat.HTML).build();
        private final Moving clock = new Moving();
        private final UUID flow = newFlow();
        private final UUID pair;
        private final CommentTransferCycle cycle;
        private final JsonNode document;

        World() {
            this(CommentAttribution.NONE, CommentTransferSettings.DEFAULTS);
        }

        World(JsonNode document) {
            this(document, CommentTransferSettings.DEFAULTS);
        }

        World(CommentAttribution attribution, CommentTransferSettings settings) {
            this(document(attribution), settings);
        }

        World(JsonNode document, CommentTransferSettings settings) {
            this.document = document;
            a.seed("PPTS-1", NOON.minusSeconds(3600), MAPPER.createObjectNode());
            b.seed("4242", NOON.minusSeconds(3600), MAPPER.createObjectNode());
            pair = pairedRecord(flow, "PPTS-1", "4242");
            new FlowConfigRepository().save(dsl(), flow, document, 0);
            IncidentIntake intake =
                    new StoringIncidentIntake(incidents, new FlowConfigRepository(), clock);
            cycle = new CommentTransferCycle(
                    new FlowConfigRepository(),
                    Connectors.of(Map.of("sferaTasks", a, "msTfs", b)),
                    carrier,
                    scans,
                    incidents,
                    intake,
                    IncidentThreshold.none(),
                    settings,
                    clock);
        }

        /** A second pair of the same flow, both of its records present. */
        UUID anotherPair(String idOnA, String idOnB) {
            a.seed(idOnA, NOON.minusSeconds(3600), MAPPER.createObjectNode());
            b.seed(idOnB, NOON.minusSeconds(3600), MAPPER.createObjectNode());
            return pairedRecord(flow, idOnA, idOnB);
        }

        /** One execution of the job, a minute after the last thing that happened. */
        void tick() {
            clock.advance(Duration.ofMinutes(1));
            cycle.run(flow, dsl());
        }

        /** What a poll tick that delivered both records would leave behind. */
        void markBoth() {
            clock.advance(Duration.ofSeconds(1));
            scans.mark(dsl(), flow, pair, SideLabel.A, clock.instant());
            scans.mark(dsl(), flow, pair, SideLabel.B, clock.instant());
        }

        /**
         * An operator's RETRY_CAUSE on one open incident of {@code cause},
         * accepted and then applied by a poll tick — which writes the decision
         * and closes nothing (OPS-8, OPS-9). What this job makes of it is the
         * job's.
         */
        void retry(IncidentClassifier cause) {
            SyncIncident subject = open().stream()
                    .filter(incident -> incident.classifier() == cause)
                    .findFirst()
                    .orElseThrow();
            clock.advance(Duration.ofSeconds(1));
            ResolutionRepository resolutions = new ResolutionRepository();
            UUID decision = resolutions.accept(dsl(),
                    Resolution.retryCause(subject.id(), flow, "operator"), clock.instant());
            clock.advance(Duration.ofSeconds(1));
            resolutions.markApplied(dsl(), decision, clock.instant());
        }

        List<SyncIncident> open() {
            return incidents.open(dsl(), flow);
        }

        List<IncidentClassifier> openCauses() {
            return open().stream()
                    .map(SyncIncident::classifier)
                    .distinct()
                    .toList();
        }
    }

    /** A clock the job's ticks move, so that «fired again after the verdict» can happen at all. */
    private static final class Moving extends Clock {

        private Instant now = NOON;

        void advance(Duration by) {
            now = now.plus(by);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    private static JsonNode document(CommentAttribution attribution) {
        return read("""
                {
                  "sides": {"A": {"connector": "sferaTasks", "own": true},
                            "B": {"connector": "msTfs"}},
                  "comments": {"transferComments": true, "attribution": "%s"},
                  "selections": {"task": {"mappings": {
                    "A": {"canonFields": {"title": {"kind": "scalar"}},
                          "read": {"title": "name"}, "write": {"title": "name"}},
                    "B": {"canonFields": {"title": {"kind": "scalar"}},
                          "read": {"title": "title"}, "write": {"title": "title"}}
                  }}}
                }
                """.formatted(attribution.configured()));
    }

    /** A flow that writes to B and never to A (CMT-8.5). */
    private static JsonNode oneWayDocument() {
        return read("""
                {
                  "sides": {"A": {"connector": "sferaTasks", "own": true},
                            "B": {"connector": "msTfs"}},
                  "comments": {"transferComments": true, "attribution": "none"},
                  "selections": {"task": {"mappings": {
                    "A": {"canonFields": {"title": {"kind": "scalar"}},
                          "read": {"title": "name"}},
                    "B": {"canonFields": {"title": {"kind": "scalar"}},
                          "read": {"title": "title"}, "write": {"title": "title"}}
                  }}}
                }
                """);
    }

    /** The two-way document with the own side declared {@code polled: false} (FC-10). */
    private static JsonNode unpolledOwnDocument() {
        return read(document(CommentAttribution.NONE).toString()
                .replace("\"own\":true}", "\"own\":true,\"polled\":false}"));
    }

    private static JsonNode silentDocument() {
        return read("""
                {
                  "sides": {"A": {"connector": "sferaTasks", "own": true},
                            "B": {"connector": "msTfs"}},
                  "selections": {"task": {"mappings": {
                    "A": {"canonFields": {"title": {"kind": "scalar"}},
                          "read": {"title": "name"}, "write": {"title": "name"}},
                    "B": {"canonFields": {"title": {"kind": "scalar"}},
                          "read": {"title": "title"}, "write": {"title": "title"}}
                  }}}
                }
                """);
    }

    private static JsonNode read(String json) {
        try {
            return MAPPER.readTree(json);
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }
}
