package org.tasksyncronizer.core.revisionreplay;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.canon.EntityPairSnapshot;
import org.tasksyncronizer.core.canon.EntityPairSnapshotRepository;
import org.tasksyncronizer.core.changeapplication.ChangeApplication;
import org.tasksyncronizer.core.changeapplication.ConfiguredSelection;
import org.tasksyncronizer.core.changeapplication.DetectedChangeApplier;
import org.tasksyncronizer.core.connector.CanonFieldChange;
import org.tasksyncronizer.core.connector.PermissionDeniedException;
import org.tasksyncronizer.core.connector.TransientConnectorException;
import org.tasksyncronizer.core.enumdictionary.EnumDictionaries;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.initialload.Connectors;
import org.tasksyncronizer.core.initialload.LoadCounterpartCreator;
import org.tasksyncronizer.core.initialload.LoadMatcher;
import org.tasksyncronizer.core.initialload.LoadedRecord;
import org.tasksyncronizer.core.initialload.LoadedRecordSink;
import org.tasksyncronizer.core.initialload.RevisionReplayProgress;
import org.tasksyncronizer.core.initialload.RevisionReplayProgressRepository;
import org.tasksyncronizer.core.links.LinkAttachmentRepository;
import org.tasksyncronizer.core.links.LinkResolver;
import org.tasksyncronizer.core.links.PendingOperations;
import org.tasksyncronizer.core.mapping.CrossFlowValueSource;
import org.tasksyncronizer.core.operatorconsole.IncidentClassifier;
import org.tasksyncronizer.core.operatorconsole.IncidentClosing;
import org.tasksyncronizer.core.operatorconsole.PairIncidentClosing;
import org.tasksyncronizer.core.operatorconsole.Resolution;
import org.tasksyncronizer.core.operatorconsole.ResolutionRepository;
import org.tasksyncronizer.core.operatorconsole.StoredIncidentReview;
import org.tasksyncronizer.core.operatorconsole.StoringIncidentIntake;
import org.tasksyncronizer.core.operatorconsole.SyncIncident;
import org.tasksyncronizer.core.operatorconsole.SyncIncidentRepository;
import org.tasksyncronizer.core.pair.DeferredOperations;
import org.tasksyncronizer.core.pair.EntityPair;
import org.tasksyncronizer.core.pair.EntityPairRepository;
import org.tasksyncronizer.core.pair.PairLifecycle;
import org.tasksyncronizer.core.pair.PairState;
import org.tasksyncronizer.core.usermapping.UserIdentityResolvers;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * What a stop in the middle of a batch costs, what it keeps, and the two ways
 * out of it (RR-4, RR-5, RR-7, RR-8, D111–D115).
 *
 * <p>The operator's half runs through the real {@code operator-console}: a
 * decision is accepted the way the surface accepts one and applied the way a
 * tick applies one. A test that wrote the two rows by hand would prove the
 * replay resumes from something, and not that it resumes from what an operator
 * can actually produce.
 */
class ReplayStopAndResumeTest extends AbstractRevisionReplayPostgresTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String TASK = "task";
    private static final Instant NOON = Instant.parse("2026-09-14T12:00:00Z");

    /**
     * Moved by hand where a test asserts that a <em>later</em> step stamped the
     * pair: with a fixed clock, "this job carried the pair through" and
     * "somebody else did" are one instant, and a closing session would close on
     * either.
     */
    private final MovingClock CLOCK = new MovingClock(NOON);

    private final FlowConfigRepository configs = new FlowConfigRepository();
    private final EntityPairRepository pairs = new EntityPairRepository();
    private final PairLifecycle lifecycle =
            new PairLifecycle(CLOCK, DeferredOperations.unavailable());
    private final RevisionReplayProgressRepository progress = new RevisionReplayProgressRepository();
    private final SyncIncidentRepository incidents = new SyncIncidentRepository();
    private final ResolutionRepository resolutions = new ResolutionRepository();
    private final IncidentClosing closing = new PairIncidentClosing(incidents, pairs, CLOCK);

    @Test
    @DisplayName("RR-4.1/RR-5.1: the third of five revisions conflicts — two stay applied, two never go")
    void aConflictPartWayThroughStopsTheBatchAndKeepsWhatWentBefore() {
        Fixture fixture = fiveAccumulatedRevisions(target -> target.meddleAfter(2));

        fixture.applyFrom("EXT-1");

        assertThat(fixture.statesWritten())
                .as("r2 and r3 are applied; r4, r5 and r6 are not attempted in this cycle (D111)")
                .containsExactly("analysis", "in progress");
        assertThat(fixture.anchor()).isEqualTo("r3");
        assertThat(fixture.snapshot().fields())
                .as("the checkpoint is the last error-free revision, neither the state before the"
                        + " batch nor the one it was aiming at (D112)")
                .containsEntry("status", MAPPER.getNodeFactory().textNode("in progress"));
        assertThat(fixture.pair().state()).isEqualTo(PairState.NEEDS_ATTENTION);
    }

    @Test
    @DisplayName("RR-7.1: the stop is filed as REVISION_REPLAY_BLOCKED, naming the revision it stopped at")
    void aConflictStopIsFiledAgainstThePair() {
        Fixture fixture = fiveAccumulatedRevisions(target -> target.meddleAfter(2));

        fixture.applyFrom("EXT-1");

        SyncIncident raised = fixture.blockingIncident();
        assertThat(raised.classifier()).isEqualTo(IncidentClassifier.REVISION_REPLAY_BLOCKED);
        assertThat(raised.detail().fields())
                .containsEntry("revision", "r4")
                .containsEntry("errorType", "TargetDiverged")
                .as("the field the target moved on, so that the cause an operator reads is the"
                        + " mapping or the edit and not merely 'the replay stopped'")
                .containsEntry("canonField", "title");
    }

    @Test
    @DisplayName("OPS-4/OPS-11: a stop over two fields is two causes, one per field, not one naming a set")
    void aDivergenceOverTwoFieldsIsOneIncidentPerField() {
        Fixture fixture = fiveAccumulatedRevisions(target -> target.meddleAfter(2)
                .meddlingWith(Map.of("name", "renamed by somebody else", "phase", "meddled")));

        fixture.applyFrom("EXT-1");

        assertThat(fixture.blockingIncidents())
                .as("the detail is hashed whole into the fingerprint the threshold groups by, and"
                        + " the threshold counts distinct pairs within one fingerprint (OPS-4,"
                        + " OPS-11) — so a row naming the whole set gives a pair that diverged on"
                        + " {title} a different cause from one that diverged on {title, status},"
                        + " every pair becomes a cause holding exactly itself, and a mapping that"
                        + " does not round-trip shows up as a hundred unrelated causes rather than"
                        + " as the one spike it is. A row per field costs nothing in that count,"
                        + " since one pair contributes one to each of its causes")
                .extracting(incident -> incident.detail().fields().get("canonField"))
                .containsExactlyInAnyOrder("status", "title");
        assertThat(fixture.blockingIncidents())
                .extracting(incident -> incident.detail().fields().get("message"))
                .as("and the message is the same on both, so that two pairs stuck on one field meet"
                        + " in one cause however many other fields each of them also lost")
                .hasSameElementsAs(Set.of(fixture.blockingIncident().detail().fields().get("message")));
    }

    @Test
    @DisplayName("RR-7.2: the batch that follows a RETRY_CAUSE closes the incident it unblocked")
    void aResumedBatchThatRanThroughClosesTheBlockingIncident() {
        Fixture fixture = fiveAccumulatedRevisions(target ->
                target.refuseAfter(2, new TransientConnectorException("the gateway timed out")));
        fixture.applyFrom("EXT-1");
        SyncIncident blocked = fixture.blockingIncident();
        fixture.own.stopRefusing();
        fixture.accept(Resolution.retryCause(blocked.id(), fixture.flowId, "operator"));

        // One tick, in the order PollMergeCycle runs it: the decisions first,
        // then the closing session, then the poll — the session after the review
        // on purpose, so that a retry on its own is never read as the pair
        // having gone through (OPS-9.4).
        fixture.applyAcceptedDecisions();
        CLOCK.advance(Duration.ofSeconds(1));
        IncidentClosing.Session session = closing.open(dsl(), fixture.flowId);
        CLOCK.advance(Duration.ofSeconds(1));
        fixture.applyFrom("EXT-1");
        session.closeWhatWentThrough(dsl());

        assertThat(incidents.openForPair(dsl(), fixture.pair().id()))
                .as("a batch that ran through and moved no state leaves the block an operator has"
                        + " already cleared open for ever: counted by the flow's threshold"
                        + " (OPS-11.3) and displayed as a block that is gone")
                .isEmpty();
    }

    @Test
    @DisplayName("RR-4.2/RR-7: a refusal from the target stops the batch the same way, and says so differently")
    void aTechnicalRefusalStopsTheBatchAndIsToldApartInTheDetail() {
        Fixture fixture = fiveAccumulatedRevisions(
                target -> target.refuseAfter(2, new TransientConnectorException("the gateway timed out")));

        fixture.applyFrom("EXT-1");

        assertThat(fixture.statesWritten()).containsExactly("analysis", "in progress");
        assertThat(fixture.anchor()).isEqualTo("r3");
        assertThat(fixture.pair().state()).isEqualTo(PairState.NEEDS_ATTENTION);
        assertThat(fixture.blockingIncident().detail().fields())
                .as("both causes stop the batch identically; only the detail tells them apart (RR-7)")
                .containsEntry("revision", "r4")
                .containsEntry("errorType", "TransientConnectorException");
    }

    @Test
    @DisplayName("RR-7: a stopped pair is not retried on its own, however many cycles go past")
    void aStoppedPairWaitsForAnOperatorAndNotForTheNextCycle() {
        Fixture fixture = fiveAccumulatedRevisions(target ->
                target.refuseAfter(2, new TransientConnectorException("the gateway timed out")));
        fixture.applyFrom("EXT-1");
        fixture.own.stopRefusing();

        fixture.applyFrom("EXT-1");
        fixture.applyFrom("EXT-1");

        assertThat(fixture.statesWritten())
                .as("the cause being gone is not the platform's to notice: what moves the pair is a"
                        + " decision, and until one is taken it stays where the stop left it")
                .containsExactly("analysis", "in progress");
        assertThat(fixture.anchor()).isEqualTo("r3");
    }

    @Test
    @DisplayName("RR-7.2: the cause removed, the replay carries on from the revision after the stop")
    void resolvingTheCauseResumesAfterTheCheckpoint() {
        Fixture fixture = fiveAccumulatedRevisions(target ->
                target.refuseAfter(2, new TransientConnectorException("the gateway timed out")));
        fixture.applyFrom("EXT-1");
        SyncIncident blocked = fixture.blockingIncident();

        fixture.own.stopRefusing();
        fixture.accept(Resolution.retryCause(blocked.id(), fixture.flowId, "operator"));
        fixture.applyAcceptedDecisions();
        fixture.applyFrom("EXT-1");

        assertThat(fixture.statesWritten())
                .as("r2 and r3 are not applied a second time, and the batch does not start over")
                .containsExactly("analysis", "in progress", "review", "verified", "done");
        assertThat(fixture.anchor()).isEqualTo("r6");
    }

    @Test
    @DisplayName("RR-8.1: a revision the target cannot express is skipped, and never written")
    void skippingOneRevisionCarriesOnWithoutApplyingIt() {
        Fixture fixture = fiveAccumulatedRevisions(target -> target.refusingTheState(
                "review", new org.tasksyncronizer.core.connector.ConnectorException(
                        "no transition to 'review' exists in this work item type")));
        fixture.applyFrom("EXT-1");
        SyncIncident blocked = fixture.blockingIncident();

        fixture.accept(Resolution.skipRevision(blocked.id(), fixture.flowId, "operator", "r4"));
        fixture.applyAcceptedDecisions();
        fixture.applyFrom("EXT-1");

        assertThat(fixture.statesWritten())
                .as("'review' is the state of the skipped revision and is never written as an"
                        + " update of its own (D115)")
                .containsExactly("analysis", "in progress", "verified", "done");
        assertThat(fixture.anchor()).isEqualTo("r6");
    }

    @Test
    @DisplayName("RR-3.3: an anchor the source has purged is a technical stop, and the anchor stays")
    void anAnchorTheSourceNoLongerHoldsStopsTheBatch() {
        Fixture fixture = fiveAccumulatedRevisions(target -> target);
        fixture.forgetHistoryBefore("r4");

        fixture.applyFrom("EXT-1");

        assertThat(fixture.statesWritten())
                .as("nothing is replayed from the start of the history, which would rewrite what"
                        + " has already been applied (RR-3.3)")
                .isEmpty();
        assertThat(fixture.anchor()).isEqualTo("r1");
        assertThat(fixture.pair().state()).isEqualTo(PairState.NEEDS_ATTENTION);
        assertThat(fixture.blockingIncident().classifier())
                .isEqualTo(IncidentClassifier.REVISION_REPLAY_BLOCKED);
        assertThat(fixture.blockingIncident().detail().fields())
                .as("told apart from every other stop, because the way out of it is different: the"
                        + " revision named here is the anchor and is already applied, so a"
                        + " SKIP_REVISION naming it records what is already recorded and the next"
                        + " cycle fails identically")
                .containsEntry("errorType", "AnchorNotInHistory");
        assertThat(fixture.blockingIncident().detail().fields().get("message"))
                .as("and the runbook sends an operator to the detail for the revision to name, so"
                        + " the detail has to say which one that is here")
                .contains("a revision the source still holds");
    }

    @Test
    @DisplayName("RR-8.1: a purged anchor is escaped by naming a revision the source does still hold")
    void aPurgedAnchorIsEscapedBySkippingToARevisionTheSourceHolds() {
        Fixture fixture = fiveAccumulatedRevisions(target -> target);
        fixture.forgetHistoryBefore("r4");
        fixture.applyFrom("EXT-1");
        SyncIncident blocked = fixture.blockingIncident();

        fixture.accept(Resolution.skipRevision(blocked.id(), fixture.flowId, "operator", "r4"));
        fixture.applyAcceptedDecisions();
        fixture.applyFrom("EXT-1");

        assertThat(fixture.statesWritten())
                .as("r2 and r3 are gone from the source and can be carried by nothing; what the"
                        + " decision buys is the rest of the history")
                .containsExactly("verified", "done");
        assertThat(fixture.anchor()).isEqualTo("r6");
    }

    @Test
    @DisplayName("a refused history on an anchored pair is a refusal, not a purged anchor")
    void anAccountRefusedTheHistoryIsNotReportedAsAPurgedAnchor() {
        Fixture fixture = fiveAccumulatedRevisions(target -> target);
        fixture.external.refusingTheHistory(
                new PermissionDeniedException("revisions of EXT-1 are not readable by this account"));

        fixture.applyFrom("EXT-1");

        assertThat(fixture.anchor())
                .as("nothing was read, so nothing moves: the remainder is still owed")
                .isEqualTo("r1");
        assertThat(fixture.pair().state())
                .as("a batch is owed here, unlike on the anchoring call — so the pair is blocked and"
                        + " a rebasing pass has to hold it (RR-9), which PERMISSION_DENIED would not")
                .isEqualTo(PairState.NEEDS_ATTENTION);
        assertThat(fixture.blockingIncident().detail().fields())
                .as("the two refusals arrive as one exception type and mean opposite things: the"
                        + " source purged its history, or this account may not read it. Told apart"
                        + " by errorType, because the way out differs — a right restored and a"
                        + " RETRY_CAUSE against revisions given up for lost")
                .containsEntry("errorType", "PermissionDeniedException");
        assertThat(fixture.blockingIncident().detail().fields().get("message"))
                .as("and it must not carry the purged-anchor instruction: a SKIP_REVISION named"
                        + " against a history that is intact steps over revisions nothing lost")
                .doesNotContain("a revision the source still holds");
    }

    @Test
    @DisplayName("OPS-4/OPS-11: one cause on two pairs is one cause, whatever the systems said about each")
    void twoPairsStoppedByOneCauseMeetInOneFingerprint() {
        Fixture first = fiveAccumulatedRevisions(target -> target.refuseAfter(2,
                new TransientConnectorException("the gateway timed out reading work item EXT-1")));
        Fixture second = fiveAccumulatedRevisions(target -> target.refuseAfter(2,
                new TransientConnectorException("the gateway timed out reading work item EXT-9")));

        first.applyFrom("EXT-1");
        second.applyFrom("EXT-1");

        assertThat(first.blockingIncident().detail().fingerprint())
                .as("a connector words its refusal about the request it refused, so a detail"
                        + " carrying that text gives every pair a cause holding exactly itself: the"
                        + " threshold counts distinct pairs within one fingerprint (OPS-4, OPS-11)"
                        + " and would never fire, and v_incidents_by_cause would show one outage as"
                        + " a hundred unrelated causes. It is the rule a divergence already keeps by"
                        + " saying the same thing on every field it names")
                .isEqualTo(second.blockingIncident().detail().fingerprint());
    }

    // --- wiring -----------------------------------------------------------

    @Test
    @DisplayName("RR-4.6 / DEL-8.4: the target of a replayed history is gone part way through")
    void aTargetThatVanishesMidBatchGoesToTheDeletionSignalRatherThanParkingThePair() {
        // Read as an unclassified permanent refusal this would park the pair
        // under a cause about something else, and an operator would go looking
        // for a receiving system that turned a write down — when what happened
        // is that the record is not there any more.
        Fixture fixture = fiveAccumulatedRevisions(target -> target.vanishAfter(2));

        fixture.applyFrom("EXT-1");

        assertThat(fixture.statesWritten())
                .as("the revisions applied before it stand, and none after it is applied (D111)")
                .containsExactly("analysis", "in progress");
        assertThat(fixture.anchor())
                .as("the anchor stays at the last applied revision: moved to the newest, it would"
                        + " give the unapplied ones up in silence")
                .isEqualTo("r3");
        assertThat(fixture.blockingIncidents())
                .as("no batch-stop incident: the batch was not blocked, the target is gone — and"
                        + " what that means for the pair is the deletion path's to say (DEL-8)")
                .isEmpty();
    }

    private Fixture fiveAccumulatedRevisions(
            java.util.function.UnaryOperator<ScriptedTargetConnector> script) {

        Fixture fixture = new Fixture(flow(), script);
        fixture.external.revise("EXT-1", "r1", HistoryKeepingConnector.payload("an issue", "new"));
        fixture.load("EXT-1");
        fixture.external
                .revise("EXT-1", "r2", HistoryKeepingConnector.payload("an issue", "analysis"))
                .revise("EXT-1", "r3", HistoryKeepingConnector.payload("an issue", "in progress"))
                .revise("EXT-1", "r4", HistoryKeepingConnector.payload("an issue", "review"))
                .revise("EXT-1", "r5", HistoryKeepingConnector.payload("an issue", "verified"))
                .revise("EXT-1", "r6", HistoryKeepingConnector.payload("an issue", "done"));
        return fixture;
    }

    private final class Fixture {

        private final ScriptedTargetConnector own;
        private final HistoryKeepingConnector external = new HistoryKeepingConnector();
        private final LoadedRecordSink sink;
        private final ChangeApplication applier;
        private final StoredIncidentReview review;
        private final UUID flowId;

        Fixture(UUID flowId, java.util.function.UnaryOperator<ScriptedTargetConnector> script) {
            this.flowId = flowId;
            this.own = script.apply(new ScriptedTargetConnector());
            Connectors connectors = Connectors.of(Map.of("own-system", own, "jira", external));
            StoringIncidentIntake intake = new StoringIncidentIntake(incidents, configs, CLOCK);
            this.sink = new LoadMatcher(configs, lifecycle, pairs,
                    new LoadCounterpartCreator(configs, connectors, UserIdentityResolvers.empty(),
                            EnumDictionaries.empty(), CrossFlowValueSource.noSubscriptions(),
                            progress, intake),
                    intake);
            ChangeApplication ordinary = new DetectedChangeApplier(connectors, pairs, lifecycle,
                    UserIdentityResolvers.empty(), EnumDictionaries.empty(),
                    CrossFlowValueSource.noSubscriptions(), intake,
                    new LinkAttachmentRepository(), new LinkResolver(pairs),
                    new PendingOperations(), CLOCK);
            this.applier = new SteadyStateReplay(ordinary, connectors, pairs, lifecycle,
                    UserIdentityResolvers.empty(), EnumDictionaries.empty(),
                    CrossFlowValueSource.noSubscriptions(), progress, intake);
            this.review = new StoredIncidentReview(
                    incidents, resolutions, lifecycle, pairs, progress, CLOCK);
        }

        void load(String externalId) {
            sink.accept(new LoadedRecord(flowId, TASK, SideLabel.B,
                    external.get(externalId).orElseThrow()), dsl());
        }

        void applyFrom(String externalId) {
            applier.apply(
                    new LoadedRecord(flowId, TASK, SideLabel.B,
                            external.get(externalId).orElseThrow()),
                    ConfiguredSelection.of(configs.find(dsl(), flowId).orElseThrow(), TASK),
                    dsl());
        }

        void forgetHistoryBefore(String revision) {
            external.forgetHistoryBefore("EXT-1", revision);
        }

        void accept(Resolution resolution) {
            resolutions.accept(dsl(), resolution, NOON);
        }

        void applyAcceptedDecisions() {
            review.applyAcceptedDecisions(flowId, 0L, 10, NOON.plusSeconds(600), dsl());
        }

        List<String> statesWritten() {
            return own.patchesReceived().stream()
                    .flatMap(patch -> patch.changes().stream())
                    .filter(change -> change instanceof CanonFieldChange.ResolvedValue value
                            && "status".equals(value.canonField()))
                    .map(change -> ((CanonFieldChange.ResolvedValue) change).nativeValue().asText())
                    .toList();
        }

        EntityPair pair() {
            return pairs.findBySideId(dsl(), flowId, TASK, SideLabel.B, "EXT-1").orElseThrow();
        }

        EntityPairSnapshot snapshot() {
            return new EntityPairSnapshotRepository(dsl()).findById(pair().id()).orElseThrow();
        }

        String anchor() {
            return progress.find(dsl(), flowId, TASK, "EXT-1")
                    .map(RevisionReplayProgress::lastAppliedRevision).orElse(null);
        }

        SyncIncident blockingIncident() {
            return blockingIncidents().stream().findFirst().orElseThrow();
        }

        /** Every row the stop raised — one per field where the stop names fields. */
        List<SyncIncident> blockingIncidents() {
            return incidents.openForPair(dsl(), pair().id()).stream()
                    .filter(incident ->
                            incident.classifier() == IncidentClassifier.REVISION_REPLAY_BLOCKED)
                    .toList();
        }
    }

    private UUID flow() {
        UUID flowId = newFlow();
        configs.save(dsl(), flowId, read(FLOW_DOCUMENT), 0);
        return flowId;
    }

    private static final String FLOW_DOCUMENT = """
            {"sides": {"A": {"connector": "own-system", "own": true},
                       "B": {"connector": "jira"}},
             "selections": {"task": {"revisionReplay": {"replayUpdateRevisions": true},
                "mappings": {
                "A": {"canonFields": {"title": {"kind": "scalar"},
                                      "status": {"kind": "scalar"}},
                      "read": {"title": [{"nativeField": "name", "expression": "name"}],
                               "status": [{"nativeField": "phase", "expression": "phase"}]},
                      "write": {"title": [{"nativeField": "name", "expression": "$"}],
                                "status": [{"nativeField": "phase", "expression": "$"}]}},
                "B": {"canonFields": {"title": {"kind": "scalar"},
                                      "status": {"kind": "scalar"}},
                      "read": {"title": [{"nativeField": "summary", "expression": "summary"}],
                               "status": [{"nativeField": "state", "expression": "state"}]},
                      "write": {"title": [{"nativeField": "summary", "expression": "$"}],
                                "status": [{"nativeField": "state", "expression": "$"}]}}}}}}""";

    private static JsonNode read(String json) {
        try {
            return MAPPER.readTree(json);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
