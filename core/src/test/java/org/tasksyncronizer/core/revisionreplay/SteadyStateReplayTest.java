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
import org.tasksyncronizer.core.connector.Connector;
import org.tasksyncronizer.core.connector.CanonFieldChange;
import org.tasksyncronizer.core.connector.InMemoryConnector;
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
import org.tasksyncronizer.core.operatorconsole.RaisedIncident;
import org.tasksyncronizer.core.pair.DeferredOperations;
import org.tasksyncronizer.core.pair.EntityPair;
import org.tasksyncronizer.core.pair.EntityPairRepository;
import org.tasksyncronizer.core.pair.PairLifecycle;
import org.tasksyncronizer.core.pair.PairState;
import org.tasksyncronizer.core.usermapping.UserIdentityResolvers;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Carrying the history a source accumulated between two polls, revision by
 * revision (RR-2, RR-3, RR-5).
 *
 * <p>The pair is made by the load path rather than by an insert, because what
 * this capability continues is exactly what that path leaves behind: a
 * {@code SYNCED} pair, a snapshot of the state that was applied (D87), and a
 * {@code revision_replay_progress} row naming the revision the creation stopped
 * at (D86).
 */
class SteadyStateReplayTest extends AbstractRevisionReplayPostgresTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String TASK = "task";
    private static final Instant NOON = Instant.parse("2026-09-14T12:00:00Z");

    private final FlowConfigRepository configs = new FlowConfigRepository();
    private final EntityPairRepository pairs = new EntityPairRepository();
    private final PairLifecycle lifecycle =
            new PairLifecycle(Clock.fixed(NOON, ZoneOffset.UTC), DeferredOperations.unavailable());
    private final RevisionReplayProgressRepository progress = new RevisionReplayProgressRepository();
    private final List<RaisedIncident> raised = new ArrayList<>();

    @Test
    @DisplayName("RR-2.1: three revisions accumulated between two cycles arrive as three updates")
    void accumulatedRevisionsAreCarriedOneAtATime() {
        Fixture fixture = new Fixture(flow(true));
        fixture.external.revise("EXT-1", "r1", HistoryKeepingConnector.payload("an issue", "new"));
        fixture.load("EXT-1");

        fixture.external
                .revise("EXT-1", "r2", HistoryKeepingConnector.payload("an issue", "analysis"))
                .revise("EXT-1", "r3", HistoryKeepingConnector.payload("an issue", "in progress"))
                .revise("EXT-1", "r4", HistoryKeepingConnector.payload("an issue", "done"));

        fixture.applyFrom(SideLabel.B, "EXT-1");

        assertThat(statesWritten(fixture.own))
                .as("the target's status model may refuse a jump, so every intermediate state is"
                        + " written in the order the source recorded it (D109, D111)")
                .containsExactly("analysis", "in progress", "done");
    }

    @Test
    @DisplayName("RR-5.2: a batch that ran through leaves the snapshot and the anchor on its last revision")
    void aCompletedBatchCheckpointsOnItsLastRevision() {
        Fixture fixture = new Fixture(flow(true));
        fixture.external.revise("EXT-1", "r1", HistoryKeepingConnector.payload("an issue", "new"));
        fixture.load("EXT-1");

        fixture.external
                .revise("EXT-1", "r2", HistoryKeepingConnector.payload("an issue", "analysis"))
                .revise("EXT-1", "r3", HistoryKeepingConnector.payload("an issue", "done"));
        fixture.applyFrom(SideLabel.B, "EXT-1");

        assertThat(fixture.anchorOf("EXT-1")).isEqualTo("r3");
        assertThat(fixture.snapshotOf("EXT-1").fields())
                .containsEntry("status", MAPPER.getNodeFactory().textNode("done"));
    }

    @Test
    @DisplayName("RR-1.1: with the flag left alone the accumulated history is not replayed")
    void aFlowThatDeclaresNothingCollapsesTheChangeAsBefore() {
        Fixture fixture = new Fixture(flow(false));
        fixture.external.revise("EXT-1", "r1", HistoryKeepingConnector.payload("an issue", "new"));
        fixture.load("EXT-1");

        fixture.external
                .revise("EXT-1", "r2", HistoryKeepingConnector.payload("an issue", "analysis"))
                .revise("EXT-1", "r3", HistoryKeepingConnector.payload("an issue", "done"));
        fixture.applyFrom(SideLabel.B, "EXT-1");

        assertThat(statesWritten(fixture.own))
                .as("one update to the latest state, which is what incremental sync did before")
                .containsExactly("done");
    }

    @Test
    @DisplayName("RR-2.2: exactly one new revision is an ordinary update, with no batch mechanics")
    void oneNewRevisionIsAnOrdinaryUpdate() {
        Fixture fixture = new Fixture(flow(true));
        fixture.external.revise("EXT-1", "r1", HistoryKeepingConnector.payload("an issue", "new"));
        fixture.load("EXT-1");

        fixture.external.revise("EXT-1", "r2", HistoryKeepingConnector.payload("an issue", "done"));
        fixture.applyFrom(SideLabel.B, "EXT-1");

        assertThat(statesWritten(fixture.own)).containsExactly("done");
        assertThat(fixture.anchorOf("EXT-1"))
                .as("the anchor moves all the same, or the next cycle counts this revision again")
                .isEqualTo("r2");
    }

    @Test
    @DisplayName("RR-3.1: the anchor is handed to listRevisions, and nothing before it is replayed")
    void theAnchorIsHandedToTheConnector() {
        Fixture fixture = new Fixture(flow(true));
        fixture.external.revise("EXT-1", "r1", HistoryKeepingConnector.payload("an issue", "new"));
        fixture.load("EXT-1");

        fixture.external
                .revise("EXT-1", "r2", HistoryKeepingConnector.payload("an issue", "analysis"))
                .revise("EXT-1", "r3", HistoryKeepingConnector.payload("an issue", "done"));
        fixture.applyFrom(SideLabel.B, "EXT-1");

        assertThat(fixture.external.anchorsAskedFor())
                .as("asked for the tail rather than for the whole history on every cycle (D110)")
                .contains(Optional.of("r1"));
    }

    @Test
    @DisplayName("RR-3.2: a connector that cannot filter returns everything, and the same batch travels")
    void aConnectorThatServesTheWholeHistoryYieldsTheSameBatch() {
        Fixture fixture = new Fixture(flow(true));
        fixture.external.servingTheWholeHistory()
                .revise("EXT-1", "r1", HistoryKeepingConnector.payload("an issue", "new"));
        fixture.load("EXT-1");

        fixture.external
                .revise("EXT-1", "r2", HistoryKeepingConnector.payload("an issue", "analysis"))
                .revise("EXT-1", "r3", HistoryKeepingConnector.payload("an issue", "done"));
        fixture.applyFrom(SideLabel.B, "EXT-1");

        assertThat(statesWritten(fixture.own))
                .as("the core cuts by the anchor's position, so the outcome does not depend on"
                        + " whether the connector narrowed the range (RR-3)")
                .containsExactly("analysis", "done");
    }

    @Test
    @DisplayName("RR-5: a field the source's mapping could not resolve keeps its baseline, and does"
            + " not stop the next revision")
    void anUnresolvedFieldDoesNotEraseItsBaselineFromTheCheckpoint() {
        Fixture fixture = new Fixture(flowWhoseEnumHasAGap());
        fixture.external.revise("EXT-1", "r1", HistoryKeepingConnector.payload("an issue", "new"));
        fixture.load("EXT-1");

        // 'review' is in nobody's correspondences, so the canonical state of r2
        // simply has no `status` at all — which is a field nothing could resolve
        // and emphatically not a field the source cleared.
        fixture.external
                .revise("EXT-1", "r2", HistoryKeepingConnector.payload("an issue", "review"))
                .revise("EXT-1", "r3", HistoryKeepingConnector.payload("an issue", "done"));
        fixture.applyFrom(SideLabel.B, "EXT-1");

        assertThat(fixture.snapshotOf("EXT-1").fields())
                .as("written as the whole snapshot, r2's state would take `status` out of the"
                        + " baseline, and r3 would then read the counterpart's untouched value as"
                        + " an edit made there")
                .containsEntry("status", MAPPER.getNodeFactory().textNode("DONE"));
        assertThat(statesWritten(fixture.own))
                .as("r2 carries nothing — there is no value to write — and r3 carries the state the"
                        + " correspondences do cover")
                .containsExactly("done");
        assertThat(fixture.pairOf("EXT-1").state())
                .as("nothing diverged: the counterpart never moved")
                .isEqualTo(PairState.SYNCED);
        assertThat(raised).extracting(incident -> incident.detail().classifier())
                .as("the unresolvable value is still reported, once, where it arose")
                .contains(IncidentClassifier.VALUE_NOT_MAPPED);
    }

    @Test
    @DisplayName("RR-5.4: a value that did not resolve on write keeps the agreed baseline, and does not"
            + " stop the next revision")
    void aValueUnmappedOnWriteKeepsTheAgreedBaseline() {
        Fixture fixture = new Fixture(flowWhoseWriteHasAGap());
        fixture.external.revise("EXT-1", "r1", HistoryKeepingConnector.payload("an issue", "new"));
        fixture.load("EXT-1");

        // 'review' reads as REVIEW, and the own side has no correspondence to
        // write it with: r2's patch goes without it.
        fixture.external
                .revise("EXT-1", "r2", HistoryKeepingConnector.payload("an issue", "review"))
                .revise("EXT-1", "r3", HistoryKeepingConnector.payload("an issue, retitled", "review"));
        fixture.applyFrom(SideLabel.B, "EXT-1");

        assertThat(fixture.anchorOf("EXT-1"))
                .as("the counterpart never moved, so r3 is no stop: the check runs against the"
                        + " baseline the target actually holds")
                .isEqualTo("r3");
        assertThat(fixture.pairOf("EXT-1").state()).isEqualTo(PairState.SYNCED);
        assertThat(fixture.snapshotOf("EXT-1").fields())
                .as("no patch carried REVIEW, so the snapshot does not claim the target holds it")
                .containsEntry("status", MAPPER.getNodeFactory().textNode("NEW"))
                .containsEntry("title", MAPPER.getNodeFactory().textNode("an issue, retitled"));
        assertThat(fixture.own.get(fixture.pairOf("EXT-1").identity().idOn(SideLabel.A)).orElseThrow()
                .nativePayload().path("name").asText()).isEqualTo("an issue, retitled");
        assertThat(raised).extracting(incident -> incident.detail().classifier())
                .contains(IncidentClassifier.VALUE_NOT_MAPPED)
                .doesNotContain(IncidentClassifier.REVISION_REPLAY_BLOCKED);
    }

    @Test
    @DisplayName("CD-7: a rule that suppresses the direction suppresses the batch too, not only the"
            + " one-revision case")
    void aSuppressedDirectionCarriesNoHistory() {
        Fixture fixture = new Fixture(flowThatSuppressesWhatIsClosed());
        fixture.external.revise("EXT-1", "r1", payload("an issue", "new", false));
        fixture.load("EXT-1");

        fixture.external
                .revise("EXT-1", "r2", payload("an issue", "analysis", true))
                .revise("EXT-1", "r3", payload("an issue", "done", true));
        fixture.applyFrom(SideLabel.B, "EXT-1");

        assertThat(statesWritten(fixture.own))
                .as("the rule forbids this direction, and a batch of accumulated revisions is not"
                        + " a way round it")
                .isEmpty();
        assertThat(fixture.anchorOf("EXT-1"))
                .as("nothing was carried, so nothing is recorded as carried: the revisions travel"
                        + " on the first cycle the rule stops matching")
                .isEqualTo("r1");
    }

    @Test
    @DisplayName("a record the tick re-delivered unchanged is not asked for a history at all")
    void anUnmovedRecordCostsNoExternalCall() {
        Fixture fixture = new Fixture(flow(true));
        fixture.external.revise("EXT-1", "r1", HistoryKeepingConnector.payload("an issue", "new"));
        fixture.load("EXT-1");
        int askedWhileLoading = fixture.external.anchorsAskedFor().size();

        fixture.applyFrom(SideLabel.B, "EXT-1");
        fixture.applyFrom(SideLabel.B, "EXT-1");

        assertThat(fixture.external.anchorsAskedFor())
                .as("the overlap window re-delivers every record edited within Δ on every cycle,"
                        + " and the platform's own writes come back through it; asked"
                        + " unconditionally, that is one round trip per such record per cycle under"
                        + " the flow's advisory lock, to be told nothing accumulated")
                .hasSize(askedWhileLoading);
    }

    @Test
    @DisplayName("a batch that ran through still ends in the ordinary path, which is what carries"
            + " a link change (D29)")
    void aCompletedBatchHandsTheRecordOnAllTheSame() {
        Fixture fixture = new Fixture(flow(true));
        fixture.external.revise("EXT-1", "r1", HistoryKeepingConnector.payload("an issue", "new"));
        fixture.load("EXT-1");

        fixture.external
                .revise("EXT-1", "r2", HistoryKeepingConnector.payload("an issue", "analysis"))
                .revise("EXT-1", "r3", HistoryKeepingConnector.payload("an issue", "done"));
        fixture.handedOn.clear();
        fixture.applyFrom(SideLabel.B, "EXT-1");

        assertThat(fixture.handedOn)
                .as("a replay patch holds no link field at all, and the poll's watermark goes past"
                        + " the record whatever this made of it (CD-19) — so a link change not"
                        + " compared on this tick is not compared again until somebody edits it")
                .containsExactly("EXT-1");
    }

    // --- wiring -----------------------------------------------------------

    private static List<String> statesWritten(InMemoryConnector target) {
        return target.patchesReceived().stream()
                .flatMap(patch -> patch.changes().stream())
                .filter(change -> change instanceof CanonFieldChange.ResolvedValue value
                        && "status".equals(value.canonField()))
                .map(change -> ((CanonFieldChange.ResolvedValue) change).nativeValue().asText())
                .toList();
    }

    /** The two systems, the sink that creates pairs, and the decorator under test. */
    private final class Fixture {

        private final InMemoryConnector own = InMemoryConnector.builder().build();
        private final HistoryKeepingConnector external = new HistoryKeepingConnector();
        private final Connectors connectors =
                Connectors.of(Map.of("own-system", own, "jira", external));
        /** Every record the decorator handed on to the ordinary applying path. */
        private final List<String> handedOn = new ArrayList<>();
        private final LoadedRecordSink sink;
        private final ChangeApplication applier;
        private final UUID flowId;

        Fixture(UUID flowId) {
            this.flowId = flowId;
            this.sink = new LoadMatcher(configs, lifecycle, pairs,
                    new LoadCounterpartCreator(configs, connectors, UserIdentityResolvers.empty(),
                            EnumDictionaries.empty(), CrossFlowValueSource.noSubscriptions(),
                            progress, (ctx, incident) -> raised.add(incident)),
                    (ctx, incident) -> raised.add(incident));
            ChangeApplication ordinary = new DetectedChangeApplier(connectors, pairs, lifecycle,
                    UserIdentityResolvers.empty(), EnumDictionaries.empty(),
                    CrossFlowValueSource.noSubscriptions(),
                    (ctx, incident) -> raised.add(incident),
                    new LinkAttachmentRepository(), new LinkResolver(pairs),
                    new PendingOperations(), Clock.fixed(NOON, ZoneOffset.UTC));
            // The real applier, watched: what a record that reaches it is
            // carried through is its own business, but *whether* one reaches it
            // is this decorator's whole contract.
            ChangeApplication watched = (record, selection, context) -> {
                handedOn.add(record.entity().id());
                ordinary.apply(record, selection, context);
            };
            this.applier = new SteadyStateReplay(watched, connectors, pairs, lifecycle,
                    UserIdentityResolvers.empty(), EnumDictionaries.empty(),
                    CrossFlowValueSource.noSubscriptions(), progress,
                    (ctx, incident) -> raised.add(incident));
        }

        void load(String externalId) {
            sink.accept(new LoadedRecord(flowId, TASK, SideLabel.B,
                    external.get(externalId).orElseThrow()), dsl());
        }

        void applyFrom(SideLabel side, String id) {
            Connector source = side == SideLabel.A ? own : external;
            applier.apply(new LoadedRecord(flowId, TASK, side, source.get(id).orElseThrow()),
                    ConfiguredSelection.of(configs.find(dsl(), flowId).orElseThrow(), TASK),
                    dsl());
        }

        EntityPair pairOf(String externalId) {
            return pairs.findBySideId(dsl(), flowId, TASK, SideLabel.B, externalId).orElseThrow();
        }

        EntityPairSnapshot snapshotOf(String externalId) {
            return new EntityPairSnapshotRepository(dsl())
                    .findById(pairOf(externalId).id()).orElseThrow();
        }

        String anchorOf(String externalId) {
            return progress.find(dsl(), flowId, TASK, externalId)
                    .map(RevisionReplayProgress::lastAppliedRevision).orElse(null);
        }
    }

    private UUID flow(boolean replayUpdateRevisions) {
        UUID flowId = newFlow();
        configs.save(dsl(), flowId, read(FLOW_DOCUMENT.formatted(
                replayUpdateRevisions
                        ? ", \"revisionReplay\": {\"replayUpdateRevisions\": true}" : "")), 0);
        return flowId;
    }

    /**
     * A flow whose correspondences do not cover one of the states the source
     * passes through — so the canonical state of that revision simply has no
     * {@code status} in it.
     */
    private UUID flowWhoseEnumHasAGap() {
        UUID flowId = newFlow();
        configs.save(dsl(), flowId, read(ENUM_GAP_DOCUMENT), 0);
        return flowId;
    }

    /**
     * A flow whose external side reads a state the own side has no
     * correspondence to write: the value enters the canon and stops at the
     * write (RR-5.4), where {@link #flowWhoseEnumHasAGap} stops it at the read.
     */
    private UUID flowWhoseWriteHasAGap() {
        UUID flowId = newFlow();
        configs.save(dsl(), flowId, read(ENUM_GAP_DOCUMENT.replace(
                "\"B\": {\"enumMap\": {\"status\": {\"new\": \"NEW\",",
                "\"B\": {\"enumMap\": {\"status\": {\"review\": \"REVIEW\", \"new\": \"NEW\",")), 0);
        return flowId;
    }

    /** A flow whose rules forbid carrying a closed record to the own system. */
    private UUID flowThatSuppressesWhatIsClosed() {
        UUID flowId = newFlow();
        configs.save(dsl(), flowId, read(SUPPRESSING_DOCUMENT), 0);
        return flowId;
    }

    private static JsonNode payload(String summary, String state, boolean closed) {
        return read("""
                {"summary": "%s", "state": "%s", "closed": %s}"""
                .formatted(summary, state, closed));
    }

    private static final String ENUM_GAP_DOCUMENT = """
            {"sides": {"A": {"connector": "own-system", "own": true},
                       "B": {"connector": "jira"}},
             "selections": {"task": {"revisionReplay": {"replayUpdateRevisions": true},
                "mappings": {
                "A": {"enumMap": {"status": {"new": "NEW", "analysis": "ANALYSIS", "done": "DONE"}},
                      "canonFields": {"title": {"kind": "scalar"},
                                      "status": {"kind": "enum",
                                                 "onUnmapped": {"policy": "incident"}}},
                      "read": {"title": [{"nativeField": "name", "expression": "name"}],
                               "status": [{"nativeField": "phase", "expression": "$mapEnum(phase)"}]},
                      "write": {"title": [{"nativeField": "name", "expression": "$"}],
                                "status": [{"nativeField": "phase", "expression": "$mapEnum($)"}]}},
                "B": {"enumMap": {"status": {"new": "NEW", "analysis": "ANALYSIS", "done": "DONE"}},
                      "canonFields": {"title": {"kind": "scalar"},
                                      "status": {"kind": "enum",
                                                 "onUnmapped": {"policy": "incident"}}},
                      "read": {"title": [{"nativeField": "summary", "expression": "summary"}],
                               "status": [{"nativeField": "state", "expression": "$mapEnum(state)"}]},
                      "write": {"title": [{"nativeField": "summary", "expression": "$"}],
                                "status": [{"nativeField": "state", "expression": "$mapEnum($)"}]}}}}}}""";

    private static final String SUPPRESSING_DOCUMENT = """
            {"sides": {"A": {"connector": "own-system", "own": true},
                       "B": {"connector": "jira"}},
             "selections": {"task": {"revisionReplay": {"replayUpdateRevisions": true},
                "skipRules": [{"appliesTo": "toOwn", "condition": "closed = true"}],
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

    private static final String FLOW_DOCUMENT = """
            {"sides": {"A": {"connector": "own-system", "own": true},
                       "B": {"connector": "jira"}},
             "selections": {"task": {"mappings": {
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
                                "status": [{"nativeField": "state", "expression": "$"}]}}}%s}}}""";

    private static JsonNode read(String json) {
        try {
            return MAPPER.readTree(json);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
