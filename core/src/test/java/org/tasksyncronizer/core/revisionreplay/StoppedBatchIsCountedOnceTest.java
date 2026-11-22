package org.tasksyncronizer.core.revisionreplay;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.changeapplication.ChangeApplication;
import org.tasksyncronizer.core.changeapplication.ConfiguredSelection;
import org.tasksyncronizer.core.changeapplication.DetectedChangeApplier;
import org.tasksyncronizer.core.changeapplication.DiscardedValue;
import org.tasksyncronizer.core.conflictresolution.DiscardedValueRepository;
import org.tasksyncronizer.core.conflictresolution.DiscardedValueRows;
import org.tasksyncronizer.core.conflictresolution.RunbookCounts;
import org.tasksyncronizer.core.conflictresolution.MasterTieBreak;
import org.tasksyncronizer.core.connector.CanonFieldChange;
import org.tasksyncronizer.core.connector.TransientConnectorException;
import org.tasksyncronizer.core.enumdictionary.EnumDictionaries;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.initialload.Connectors;
import org.tasksyncronizer.core.initialload.LoadCounterpartCreator;
import org.tasksyncronizer.core.initialload.LoadMatcher;
import org.tasksyncronizer.core.initialload.LoadedRecord;
import org.tasksyncronizer.core.initialload.LoadedRecordSink;
import org.tasksyncronizer.core.initialload.RevisionReplayProgressRepository;
import org.tasksyncronizer.core.links.LinkAttachmentRepository;
import org.tasksyncronizer.core.links.LinkResolver;
import org.tasksyncronizer.core.links.PendingOperations;
import org.tasksyncronizer.core.mapping.CrossFlowValueSource;
import org.tasksyncronizer.core.operatorconsole.StoringIncidentIntake;
import org.tasksyncronizer.core.operatorconsole.SyncIncidentRepository;
import org.tasksyncronizer.core.pair.EntityPair;
import org.tasksyncronizer.core.pair.EntityPairRepository;
import org.tasksyncronizer.core.pair.PairLifecycle;
import org.tasksyncronizer.core.pair.PairState;
import org.tasksyncronizer.core.usermapping.UserIdentityResolvers;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.function.UnaryOperator;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Task 7: a batch of accumulated revisions that stops is one event, not one per
 * revision (RR-6, D113).
 *
 * <p><b>The declared master is not asked inside the replay, and that is not an
 * omission.</b> Laying the rest of a history over a target that has already
 * moved away from the snapshot would bring that target to a state neither side
 * was ever in — exactly what D111 refuses to do for a single revision, and more
 * so for half a recorded history. So the stop stays unconditional whatever the
 * flow declares.
 *
 * <p><b>But the stop is still counted, and by the same aggregate.</b> D113 asks
 * for one increment per stopped batch, however many revisions went through
 * before it. Since the stop discards nothing, it writes a row of the journal's
 * own second kind — naming the field the batch stood on and carrying no value —
 * so that the answer to "how often has this happened" stays one number over one
 * table rather than two numbers beside each other.
 */
class StoppedBatchIsCountedOnceTest extends AbstractRevisionReplayPostgresTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String TASK = "task";
    private static final Instant NOON = Instant.parse("2026-09-23T12:00:00Z");

    private final MovingClock clock = new MovingClock(NOON);
    private final FlowConfigRepository configs = new FlowConfigRepository();
    private final EntityPairRepository pairs = new EntityPairRepository();
    // A real record of deferred operations, because one test below deliberately
    // parks a pair in DEFERRED: that is the one state a stop does not move a
    // pair out of (APL-10.3), so it is the state the pair keeps meeting the
    // same stop in.
    private final PairLifecycle lifecycle = new PairLifecycle(clock, new PendingOperations());
    private final RevisionReplayProgressRepository progress = new RevisionReplayProgressRepository();
    private final SyncIncidentRepository incidents = new SyncIncidentRepository();
    private final DiscardedValueRepository journal = new DiscardedValueRepository(clock);

    @Test
    @DisplayName("RR-6.1: a batch stopped after two applied revisions counts one, not two")
    void aStoppedBatchCountsOnce() {
        Fixture fixture = fiveAccumulatedRevisions(target -> target.meddleAfter(2));

        fixture.applyFrom("EXT-1");

        assertThat(fixture.pair().state()).isEqualTo(PairState.NEEDS_ATTENTION);
        assertThat(DiscardedValueRows.of(dsl(), fixture.pair().id()))
                .as("one row for the batch, whatever it managed to apply before stopping — a row"
                        + " per applied revision would answer a different question from the one"
                        + " D73 asks, and would grow with the length of the history")
                .singleElement()
                .satisfies(row -> {
                    assertThat(row.kind()).isEqualTo(DiscardedValue.Kind.REPLAY_STOPPED);
                    assertThat(row.canonField())
                            .as("the field the batch stood on, so the count is readable by field"
                                    + " exactly as a master resolution's is")
                            .isEqualTo("title");
                    assertThat(row.value())
                            .as("a stop overwrites nothing: it declines to write, and there is no"
                                    + " discarded value to keep")
                            .isNull();
                });
        assertThat(RunbookCounts.resolutionsByField(dsl(), fixture.flowId))
                .as("counted by the same aggregate as a master resolution, rather than by a"
                        + " second number that parts company with the first")
                .containsEntry("title", 1L);
    }

    @Test
    @DisplayName("RR-6.2: a batch stopped by a technical failure is not counted at all")
    void aTechnicalStopIsNotCounted() {
        Fixture fixture = fiveAccumulatedRevisions(target ->
                target.refuseAfter(2, new TransientConnectorException("the gateway timed out")));

        fixture.applyFrom("EXT-1");

        assertThat(fixture.pair().state()).isEqualTo(PairState.NEEDS_ATTENTION);
        assertThat(DiscardedValueRows.of(dsl(), fixture.pair().id()))
                .as("a refusal from a connector is not a conflict — it is an incident of its own"
                        + " class (D111), and counted here it would drown the signal D73 exists"
                        + " to give")
                .isEmpty();
        assertThat(RunbookCounts.resolutionsByField(dsl(), fixture.flowId)).isEmpty();
    }

    @Test
    @DisplayName("RR-6.3: a declared master does not make the batch carry on past the divergence")
    void aDeclaredMasterDoesNotContinueTheBatch() {
        Fixture fixture = fiveAccumulatedRevisions(
                target -> target.meddleAfter(2), "\"master\": {\"side\": \"B\"},");

        fixture.applyFrom("EXT-1");

        assertThat(fixture.statesWritten())
                .as("r2 and r3 are applied and nothing after them is attempted: playing the rest"
                        + " over a target that has moved would bring it to a state neither side"
                        + " was ever in, which is what D111 refuses at a single revision")
                .containsExactly("analysis", "in progress");
        assertThat(fixture.pair().state())
                .as("the pair goes exactly where it went before a master was declared (RR-4.1)")
                .isEqualTo(PairState.NEEDS_ATTENTION);
        assertThat(DiscardedValueRows.of(dsl(), fixture.pair().id())).singleElement()
                .satisfies(row -> assertThat(row.kind())
                        .as("and the row is the stop's own kind, not a master resolution: nothing"
                                + " was chosen between and nothing was overwritten")
                        .isEqualTo(DiscardedValue.Kind.REPLAY_STOPPED));
    }

    @Test
    @DisplayName("RR-6.1: a DEFERRED pair meeting the same stop every tick is counted once")
    void aStopMetAgainIsNotASecondStoppedBatch() {
        Fixture fixture = fiveAccumulatedRevisions(target -> target.meddleAfter(2));
        // The pair waits on a dependency, which is the one state a stop leaves
        // alone: CarriedPair goes on admitting it, the source goes on standing
        // apart from the checkpoint, and the same batch is re-read and stopped
        // again on every tick the cycle delivers the record.
        lifecycle.defer(dsl(), fixture.pair().id(), "a link target that has not arrived");

        fixture.applyFrom("EXT-1");
        // Each tick is a minute later, which is what makes the repeat visible at
        // all: the row's address carries the moment, so an unmoving clock would
        // collapse three ticks into one row on the primary key and the count
        // would look right for a reason production does not have.
        clock.advance(Duration.ofMinutes(1));
        fixture.applyFrom("EXT-1");
        clock.advance(Duration.ofMinutes(1));
        fixture.applyFrom("EXT-1");

        assertThat(fixture.pair().state())
                .as("presented and not moved: the way out of DEFERRED is closed to a plain"
                        + " transition (APL-10.3)")
                .isEqualTo(PairState.DEFERRED);
        assertThat(DiscardedValueRows.of(dsl(), fixture.pair().id()))
                .as("one row for the stopped batch and not one per tick. sync_incident absorbs"
                        + " a repeat in a firing counter (OPS-4); this journal cannot, its"
                        + " address carrying the moment — so a day of minute ticks on one stuck"
                        + " pair would publish some fourteen hundred conflicts, which is the"
                        + " signal D73 exists to give, drowned by the pair it is about")
                .singleElement()
                .satisfies(row -> assertThat(row.kind())
                        .isEqualTo(DiscardedValue.Kind.REPLAY_STOPPED));
    }

    // --- wiring -----------------------------------------------------------

    private Fixture fiveAccumulatedRevisions(UnaryOperator<ScriptedTargetConnector> script) {
        return fiveAccumulatedRevisions(script, "");
    }

    private Fixture fiveAccumulatedRevisions(
            UnaryOperator<ScriptedTargetConnector> script, String masterSection) {

        UUID flowId = newFlow();
        configs.save(dsl(), flowId, read(FLOW_DOCUMENT.formatted(masterSection)), 0);
        Fixture fixture = new Fixture(flowId, script);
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

        private final UUID flowId;
        private final ScriptedTargetConnector own;
        private final HistoryKeepingConnector external = new HistoryKeepingConnector();
        private final LoadedRecordSink sink;
        private final ChangeApplication applier;

        Fixture(UUID flowId, UnaryOperator<ScriptedTargetConnector> script) {
            this.flowId = flowId;
            this.own = script.apply(new ScriptedTargetConnector());
            Connectors connectors = Connectors.of(Map.of("own-system", own, "jira", external));
            StoringIncidentIntake intake = new StoringIncidentIntake(incidents, configs, clock);
            this.sink = new LoadMatcher(configs, lifecycle, pairs,
                    new LoadCounterpartCreator(configs, connectors, UserIdentityResolvers.empty(),
                            EnumDictionaries.empty(), CrossFlowValueSource.noSubscriptions(),
                            progress, intake),
                    intake);
            ChangeApplication ordinary = new DetectedChangeApplier(connectors, pairs, lifecycle,
                    UserIdentityResolvers.empty(), EnumDictionaries.empty(),
                    CrossFlowValueSource.noSubscriptions(), intake,
                    new LinkAttachmentRepository(), new LinkResolver(pairs),
                    new PendingOperations(),
                    org.tasksyncronizer.core.changeapplication.DeletionTransfer.none(),
                    org.tasksyncronizer.core.attachments.AttachmentIntake.none(),
                    new MasterTieBreak(journal), clock);
            this.applier = new SteadyStateReplay(ordinary, connectors, pairs, lifecycle,
                    UserIdentityResolvers.empty(), EnumDictionaries.empty(),
                    CrossFlowValueSource.noSubscriptions(), progress, intake,
                    new MasterTieBreak(journal), new BlockedReplays(incidents), clock);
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

        EntityPair pair() {
            return pairs.findBySideId(dsl(), flowId, TASK, SideLabel.B, "EXT-1").orElseThrow();
        }

        java.util.List<String> statesWritten() {
            return own.patchesReceived().stream()
                    .flatMap(patch -> patch.changes().stream())
                    .filter(change -> change instanceof CanonFieldChange.ResolvedValue value
                            && "status".equals(value.canonField()))
                    .map(change -> ((CanonFieldChange.ResolvedValue) change).nativeValue().asText())
                    .toList();
        }
    }

    private static final String FLOW_DOCUMENT = """
            {"sides": {"A": {"connector": "own-system", "own": true},
                       "B": {"connector": "jira"}},
             %s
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
