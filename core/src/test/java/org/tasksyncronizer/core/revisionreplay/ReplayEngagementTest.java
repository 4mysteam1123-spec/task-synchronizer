package org.tasksyncronizer.core.revisionreplay;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.changeapplication.ChangeApplication;
import org.tasksyncronizer.core.changeapplication.ConfiguredSelection;
import org.tasksyncronizer.core.changeapplication.DeletionTransfer;
import org.tasksyncronizer.core.changeapplication.DetectedChangeApplier;
import org.tasksyncronizer.core.connector.CanonFieldChange;
import org.tasksyncronizer.core.connector.Connector;
import org.tasksyncronizer.core.connector.ConnectorException;
import org.tasksyncronizer.core.connector.EntityPatch;
import org.tasksyncronizer.core.connector.ExternalEntity;
import org.tasksyncronizer.core.connector.InMemoryConnector;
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
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * When this capability takes a record on, and what happens to the records it
 * declines — which is never nothing (RR-1, task 1.2).
 *
 * <p>Every refusal here ends in the ordinary applying path. A capability that
 * declined a record into silence would turn a flag meant to carry <em>more</em>
 * history into one that stops changes travelling at all.
 */
class ReplayEngagementTest extends AbstractRevisionReplayPostgresTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String TASK = "task";
    private static final Instant NOON = Instant.parse("2026-09-14T12:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOON, ZoneOffset.UTC);

    private final FlowConfigRepository configs = new FlowConfigRepository();
    private final EntityPairRepository pairs = new EntityPairRepository();
    private final PairLifecycle lifecycle = new PairLifecycle(CLOCK, DeferredOperations.unavailable());
    private final RevisionReplayProgressRepository progress = new RevisionReplayProgressRepository();
    private final List<RaisedIncident> raised = new ArrayList<>();

    @Test
    @DisplayName("task 1.2: the flag on a side that keeps no history does nothing, and refuses nothing")
    void aFlagOnASourceWithoutHistoryIsInert() {
        InMemoryConnector external = InMemoryConnector.builder().build()
                .seed("EXT-1", NOON, payload("an issue", "new"));
        Fixture fixture = new Fixture(external);
        fixture.load("EXT-1");

        external.seed("EXT-1", NOON.plusSeconds(600), payload("an issue", "done"));
        fixture.applyFrom("EXT-1");

        assertThat(fixture.statesWritten())
                .as("the change still travels, collapsed, exactly as it did before the flag existed")
                .containsExactly("done");
        assertThat(progress.find(dsl(), fixture.flowId, TASK, "EXT-1"))
                .as("no anchor is invented for a source that has no history to anchor in")
                .isEmpty();
    }

    @Test
    @DisplayName("a flow whose two systems both keep a history replays nothing, because the anchor has no side")
    void aFlowWithHistoryOnBothSidesIsDeclined() {
        HistoryKeepingConnector external = new HistoryKeepingConnector();
        Fixture fixture = new Fixture(external, new HistoryKeepingConnector());
        external.revise("EXT-1", "r1", HistoryKeepingConnector.payload("an issue", "new"));
        fixture.load("EXT-1");

        external.revise("EXT-1", "r2", HistoryKeepingConnector.payload("an issue", "analysis"))
                .revise("EXT-1", "r3", HistoryKeepingConnector.payload("an issue", "done"));
        fixture.applyFrom("EXT-1");

        assertThat(fixture.statesWritten())
                .as("`revision_replay_progress` is keyed by identifier alone, so two sides with a"
                        + " history would share one anchor row wherever their identifiers coincide")
                .containsExactly("done");
    }

    @Test
    @DisplayName("a pair that predates the flag is anchored where it stands, and replayed from then on")
    void aPairWithNoProgressRowIsAnchoredRatherThanReplayedFromTheStart() {
        HistoryKeepingConnector external = new HistoryKeepingConnector();
        Fixture fixture = new Fixture(external);
        external.revise("EXT-1", "r1", HistoryKeepingConnector.payload("an issue", "new"));
        fixture.load("EXT-1");
        // As a pair created before this flag existed stands: a counterpart, a
        // snapshot, and no record of how far its history has been carried.
        dsl().deleteFrom(org.tasksyncronizer.core.jooq.tables.RevisionReplayProgress
                .REVISION_REPLAY_PROGRESS).execute();

        external.revise("EXT-1", "r2", HistoryKeepingConnector.payload("an issue", "analysis"))
                .revise("EXT-1", "r3", HistoryKeepingConnector.payload("an issue", "in progress"));
        fixture.applyFrom("EXT-1");

        assertThat(fixture.statesWritten())
                .as("the history before this moment was never carried, and replaying it now would"
                        + " write states the counterpart has already been through")
                .containsExactly("in progress");
        assertThat(fixture.anchor()).isEqualTo("r3");

        external.revise("EXT-1", "r4", HistoryKeepingConnector.payload("an issue", "verified"))
                .revise("EXT-1", "r5", HistoryKeepingConnector.payload("an issue", "done"));
        fixture.applyFrom("EXT-1");

        assertThat(fixture.statesWritten())
                .as("and from the anchor on, what accumulates is replayed")
                .containsExactly("in progress", "verified", "done");
    }

    @Test
    @DisplayName("a permanent refusal on the history is filed, not logged once per record for ever")
    void anAccountThatMayNotReadRevisionsIsReported() {
        HistoryKeepingConnector external = new HistoryKeepingConnector();
        Fixture fixture = new Fixture(external);
        external.revise("EXT-1", "r1", HistoryKeepingConnector.payload("an issue", "new"));
        fixture.load("EXT-1");
        // As a pair created before the flag existed stands: no anchor at all, so
        // the source has to be asked where its history stands.
        dsl().deleteFrom(org.tasksyncronizer.core.jooq.tables.RevisionReplayProgress
                .REVISION_REPLAY_PROGRESS).execute();

        external.revise("EXT-1", "r2", HistoryKeepingConnector.payload("an issue", "done"))
                .refusingTheHistory(
                        new PermissionDeniedException("revisions are not readable by this account"));
        fixture.applyFrom("EXT-1");

        assertThat(fixture.statesWritten())
                .as("the change still travels: what the refusal costs is the history, not the record")
                .containsExactly("done");
        assertThat(raised).extracting(incident -> incident.detail().classifier())
                .as("an account that may read work items and not their revisions makes the flag"
                        + " inert on every record of every cycle, for ever — and a WARN per record"
                        + " is the shape of report nobody ever reads")
                .contains(IncidentClassifier.PERMISSION_DENIED);
    }

    @Test
    @DisplayName("D19/D35: a transient refusal on the history travels to the retry tiers")
    void aTransientRefusalOnTheHistoryIsNotSwallowed() {
        HistoryKeepingConnector external = new HistoryKeepingConnector();
        Fixture fixture = new Fixture(external);
        external.revise("EXT-1", "r1", HistoryKeepingConnector.payload("an issue", "new"));
        fixture.load("EXT-1");
        dsl().deleteFrom(org.tasksyncronizer.core.jooq.tables.RevisionReplayProgress
                .REVISION_REPLAY_PROGRESS).execute();
        external.revise("EXT-1", "r2", HistoryKeepingConnector.payload("an issue", "done"))
                .refusingTheHistory(new TransientConnectorException("the gateway timed out"));

        assertThatThrownBy(() -> fixture.applyFrom("EXT-1"))
                .as("nothing was written and nothing is owed, so 'not now' belongs to the retry"
                        + " tiers — swallowed here it is indistinguishable from a source that keeps"
                        + " no history, and the anchor would silently never be established")
                .isInstanceOf(TransientConnectorException.class);
    }

    @Test
    @DisplayName("DEL-8, D135: a tombstone goes straight to the ordinary path, not into a replay")
    void aRecordConfirmedDeletedIsNotAskedForItsHistory() {
        // What reconciliation hands the applier is a tombstone, and the decorator
        // in front of it has to let one past. Taken on, an empty payload
        // canonizes to every field moved, so the gate that decides whether the
        // source is worth asking says yes — and `listRevisions` on a record the
        // source no longer serves refuses, which parks the pair under
        // REVISION_REPLAY_BLOCKED, a cause about nothing that happened, and
        // never calls the next applier at all. The deletion is then settled by
        // nobody, and the pair it parked is one no later pass may write through.
        HistoryKeepingConnector external = new HistoryKeepingConnector();
        Fixture fixture = new Fixture(external, InMemoryConnector.builder().build(),
                new StandingTransfer());
        external.revise("EXT-1", "r1", HistoryKeepingConnector.payload("an issue", "new"));
        fixture.load("EXT-1");
        String ownId = fixture.pair().identity().idOn(SideLabel.A);
        // The record is gone, so the source refuses its history the way CONN-16.3
        // has it refuse an anchor it no longer holds.
        external.refusingTheHistory(new ConnectorException("there is no such work item"));

        fixture.applyTombstoneOf("EXT-1");

        assertThat(raised).extracting(incident -> incident.detail().classifier())
                .doesNotContain(IncidentClassifier.REVISION_REPLAY_BLOCKED);
        assertThat(fixture.pair().state())
                .as("the deletion reached the one place that decides what it does to a pair")
                .isEqualTo(PairState.DELETED);
        assertThat(fixture.own.get(ownId).map(ExternalEntity::deleted).orElse(true)).isTrue();
    }

    /** A transfer that is on for every flow and disputes nothing (DEL-7.1). */
    private record StandingTransfer() implements DeletionTransfer {

        @Override
        public boolean enabledFor(JsonNode document) {
            return true;
        }

        @Override
        public boolean observedChangedSinceLastReconciliation(
                org.jooq.DSLContext dsl, UUID flowId, String selection, SideLabel side, UUID pairId) {
            return false;
        }
    }

    // --- wiring -----------------------------------------------------------



    private final class Fixture {

        private final Connector external;
        private final Connector own;
        private final LoadedRecordSink sink;
        private final ChangeApplication applier;
        private final UUID flowId;

        Fixture(Connector external) {
            this(external, InMemoryConnector.builder().build());
        }

        Fixture(Connector external, Connector own) {
            this(external, own, DeletionTransfer.none());
        }

        Fixture(Connector external, Connector own, DeletionTransfer deletions) {
            this.flowId = flow();
            this.external = external;
            this.own = own;
            Connectors connectors = Connectors.of(Map.of("own-system", own, "jira", external));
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
                    new PendingOperations(), deletions, CLOCK);
            this.applier = new SteadyStateReplay(ordinary, connectors, pairs, lifecycle,
                    UserIdentityResolvers.empty(), EnumDictionaries.empty(),
                    CrossFlowValueSource.noSubscriptions(), progress,
                    (ctx, incident) -> raised.add(incident));
        }

        void load(String externalId) {
            sink.accept(new LoadedRecord(flowId, TASK, SideLabel.B,
                    external.get(externalId).orElseThrow()), dsl());
        }

        /** What reconciliation hands the applier: an identifier and an absence. */
        void applyTombstoneOf(String externalId) {
            applier.apply(
                    new LoadedRecord(flowId, TASK, SideLabel.B,
                            ExternalEntity.tombstone(externalId, NOON)),
                    ConfiguredSelection.of(configs.find(dsl(), flowId).orElseThrow(), TASK),
                    dsl());
        }

        EntityPair pair() {
            return pairs.findBySideId(dsl(), flowId, TASK, SideLabel.B, "EXT-1").orElseThrow();
        }

        void applyFrom(String externalId) {
            applier.apply(
                    new LoadedRecord(flowId, TASK, SideLabel.B,
                            external.get(externalId).orElseThrow()),
                    ConfiguredSelection.of(configs.find(dsl(), flowId).orElseThrow(), TASK),
                    dsl());
        }

        List<String> statesWritten() {
            List<EntityPatch> patches = own instanceof InMemoryConnector store
                    ? store.patchesReceived()
                    : ((HistoryKeepingConnector) own).patchesReceived();
            return patches.stream()
                    .flatMap(patch -> patch.changes().stream())
                    .filter(change -> change instanceof CanonFieldChange.ResolvedValue value
                            && "status".equals(value.canonField()))
                    .map(change -> ((CanonFieldChange.ResolvedValue) change).nativeValue().asText())
                    .toList();
        }

        String anchor() {
            return progress.find(dsl(), flowId, TASK, "EXT-1")
                    .map(RevisionReplayProgress::lastAppliedRevision).orElse(null);
        }
    }

    private static JsonNode payload(String summary, String state) {
        return read("""
                {"summary": "%s", "state": "%s"}""".formatted(summary, state));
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
