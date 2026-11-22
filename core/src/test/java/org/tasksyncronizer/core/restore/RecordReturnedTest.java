package org.tasksyncronizer.core.restore;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.jooq.DSLContext;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.changeapplication.ChangeApplication;
import org.tasksyncronizer.core.changeapplication.ConfiguredSelection;
import org.tasksyncronizer.core.changeapplication.DetectedChangeApplier;
import org.tasksyncronizer.core.conflictresolution.DiscardedValueRepository;
import org.tasksyncronizer.core.conflictresolution.MasterTieBreak;
import org.tasksyncronizer.core.connector.ExternalEntity;
import org.tasksyncronizer.core.connector.InMemoryConnector;
import org.tasksyncronizer.core.connector.ScopeDescriptor;
import org.tasksyncronizer.core.deletions.ReconciledDeletions;
import org.tasksyncronizer.core.deletions.ReconciliationCycle;
import org.tasksyncronizer.core.deletions.ReconciliationPassRepository;
import org.tasksyncronizer.core.deletions.ReconciliationSettings;
import org.tasksyncronizer.core.enumdictionary.EnumDictionaries;
import org.tasksyncronizer.core.flowconfig.AbstractFlowConfigPostgresTest;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.initialload.Connectors;
import org.tasksyncronizer.core.initialload.LoadCounterpartCreator;
import org.tasksyncronizer.core.initialload.LoadMatcher;
import org.tasksyncronizer.core.initialload.LoadProgressRepository;
import org.tasksyncronizer.core.initialload.LoadedRecord;
import org.tasksyncronizer.core.initialload.RevisionReplayProgressRepository;
import org.tasksyncronizer.core.links.LinkAttachmentRepository;
import org.tasksyncronizer.core.links.LinkResolver;
import org.tasksyncronizer.core.links.PendingOperations;
import org.tasksyncronizer.core.mapping.CrossFlowValueSource;
import org.tasksyncronizer.core.operatorconsole.IncidentClassifier;
import org.tasksyncronizer.core.operatorconsole.IncidentClosing;
import org.tasksyncronizer.core.operatorconsole.RaisedIncident;
import org.tasksyncronizer.core.orchestration.FlowRepository;
import org.tasksyncronizer.core.pair.EntityPair;
import org.tasksyncronizer.core.pair.EntityPairRepository;
import org.tasksyncronizer.core.pair.FormerExternalIdRepository;
import org.tasksyncronizer.core.pair.PairLifecycle;
import org.tasksyncronizer.core.pair.PairState;
import org.tasksyncronizer.core.pair.RestoreReason;
import org.tasksyncronizer.core.usermapping.UserIdentityResolvers;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Section 5 of {@code entity-restore}: a record that comes back under a
 * tombstone — found by the poll tick and by reconciliation alike, and handed to
 * one executor (RST-3, PAIR-18).
 *
 * <p>No master is declared: a record without a counterpart is not a conflict,
 * and whose side wins has nothing to do with it.
 */
class RecordReturnedTest extends AbstractFlowConfigPostgresTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String TASK = "task";
    private static final Instant NOON = Instant.parse("2026-09-30T12:00:00Z");

    private final Clock clock = Clock.fixed(NOON, ZoneOffset.UTC);
    private final FlowConfigRepository configs = new FlowConfigRepository();
    private final EntityPairRepository pairs = new EntityPairRepository();
    private final FormerExternalIdRepository formerIds = new FormerExternalIdRepository();
    private final ReconciliationPassRepository passes = new ReconciliationPassRepository();
    private final LoadProgressRepository loads = new LoadProgressRepository();
    private final PairLifecycle lifecycle = new PairLifecycle(clock, new PendingOperations());
    private final List<RaisedIncident> raised = new ArrayList<>();

    @Test
    @DisplayName("RST-3.1: reconciliation finds a tombstone's record served again on one side — the other is re-created")
    void reconciliationRecreatesTheOtherSide() {
        Fixture fixture = new Fixture(true, true);
        UUID pairId = fixture.tombstoneOf("EXT-1");
        String formerOwnId = pairs.find(dsl(), pairId).orElseThrow().identity().idOn(SideLabel.A);

        fixture.external.seed("EXT-1", NOON, payload("back from the recycle bin"));
        fixture.reconcile();

        EntityPair pair = pairs.find(dsl(), pairId).orElseThrow();
        assertThat(pair.state()).isEqualTo(PairState.SYNCED);
        String newOwnId = pair.identity().idOn(SideLabel.A);
        assertThat(newOwnId).isNotNull().isNotEqualTo(formerOwnId);
        assertThat(fixture.own.get(newOwnId).orElseThrow().nativePayload().path("name").asText())
                .isEqualTo("back from the recycle bin");
        assertThat(formerIds.ofPair(dsl(), pairId)).singleElement().satisfies(row -> {
            assertThat(row.side()).isEqualTo(SideLabel.A);
            assertThat(row.externalId()).isEqualTo(formerOwnId);
            assertThat(row.reason()).isEqualTo(RestoreReason.RECORD_RETURNED);
        });
        assertThat(raised).filteredOn(incident -> incident.classifier() == IncidentClassifier.ENTITY_RESTORED)
                .singleElement()
                .satisfies(incident -> assertThat(incident.detail().fields())
                        .containsEntry("errorType", "RecordReturned")
                        .containsEntry("side", "A"));
    }

    @Test
    @DisplayName("RST-3.1: the poll tick delivering the returned record hands it to the same executor")
    void thePollTickRecreatesTheOtherSide() {
        Fixture fixture = new Fixture(true, true);
        UUID pairId = fixture.tombstoneOf("EXT-1");

        fixture.external.seed("EXT-1", NOON, payload("back from the recycle bin"));
        fixture.poll(SideLabel.B, "EXT-1");

        assertThat(pairs.find(dsl(), pairId).orElseThrow().state()).isEqualTo(PairState.SYNCED);
        assertThat(formerIds.ofPair(dsl(), pairId)).extracting(row -> row.reason())
                .containsExactly(RestoreReason.RECORD_RETURNED);
    }

    @Test
    @DisplayName("RST-3.2: back on both sides — the pair resumes against the tombstone's snapshot, nobody is rebound")
    void backOnBothSidesResumes() {
        Fixture fixture = new Fixture(true, true);
        UUID pairId = fixture.tombstoneOf("EXT-1");
        String ownId = pairs.find(dsl(), pairId).orElseThrow().identity().idOn(SideLabel.A);

        fixture.external.seed("EXT-1", NOON, payload("an issue EXT-1"));
        fixture.own.seed(ownId, NOON, read("{\"name\": \"an issue EXT-1\"}"));
        fixture.poll(SideLabel.B, "EXT-1");

        EntityPair pair = pairs.find(dsl(), pairId).orElseThrow();
        assertThat(pair.state()).isEqualTo(PairState.SYNCED);
        assertThat(pair.identity().idOn(SideLabel.A)).isEqualTo(ownId);
        assertThat(formerIds.ofPair(dsl(), pairId)).isEmpty();
        assertThat(raised).isEmpty();
    }

    @Test
    @DisplayName("RST-3.3, task 5.4: restore off — the tombstone stays, the returned record is never deleted")
    void withRestoreOffTheTombstoneStaysAndTheRecordSurvives() {
        Fixture fixture = new Fixture(false, true);
        UUID pairId = fixture.tombstoneOf("EXT-1");

        fixture.external.seed("EXT-1", NOON, payload("back from the recycle bin"));
        fixture.reconcile();
        fixture.poll(SideLabel.B, "EXT-1");
        fixture.reconcile();

        assertThat(pairs.find(dsl(), pairId).orElseThrow().state())
                .as("PAIR-18.2: in NEEDS_ATTENTION the pair would have a snapshot, a retry would return"
                        + " it to SYNCED naming a record that is gone, and reconciliation would carry"
                        + " that 'deletion' over the record that came back (DEL-7.1)")
                .isEqualTo(PairState.DELETED);
        assertThat(fixture.external.get("EXT-1").map(ExternalEntity::deleted).orElse(true)).isFalse();
        assertThat(raised).isNotEmpty().allSatisfy(incident -> {
            assertThat(incident.classifier()).isEqualTo(IncidentClassifier.DELETE_CONTESTED);
            assertThat(incident.pairId()).isEqualTo(pairId);
            assertThat(incident.detail().fields()).containsEntry("errorType", "RecordReturned");
            assertThat(incident.externalIdB()).isEqualTo("EXT-1");
        });
        assertThat(raised).extracting(incident -> incident.detail().fingerprint()).containsOnly(
                raised.get(0).detail().fingerprint());
        assertThat(formerIds.ofPair(dsl(), pairId)).isEmpty();
    }

    @Test
    @DisplayName("RST-3.6: more returned tombstones than a pass has reads left — every one is reached, not the same few every pass")
    void everyReturnedTombstoneIsReachedPastTheBudget() {
        Fixture fixture = new Fixture(false, true);
        List<UUID> tombstones = List.of(
                fixture.tombstoneOf("EXT-1"), fixture.tombstoneOf("EXT-2"), fixture.tombstoneOf("EXT-3"));
        for (String id : List.of("EXT-1", "EXT-2", "EXT-3")) {
            fixture.external.seed(id, NOON, payload("back from the recycle bin"));
        }

        fixture.withBudget(new ReconciliationSettings(
                Duration.ofHours(24), 2, Duration.ofMinutes(2), Duration.ofDays(30)));
        for (int tick = 0; tick < 12; tick++) {
            fixture.cycle.run(fixture.flowId, dsl());
        }

        assertThat(raised)
                .filteredOn(incident -> incident.classifier() == IncidentClassifier.DELETE_CONTESTED)
                .extracting(RaisedIncident::pairId)
                .as("a tombstone left where it is takes no slot another one is owed")
                .containsAll(tombstones);
    }

    @Test
    @DisplayName("RST-3.4: nowhere to re-create — the tombstone stays with DirectionSuppressed")
    void aClosedDirectionLeavesTheTombstone() {
        Fixture fixture = new Fixture(true, false);
        UUID pairId = fixture.tombstoneOf("EXT-1");

        fixture.external.seed("EXT-1", NOON, payload("back from the recycle bin"));
        fixture.poll(SideLabel.B, "EXT-1");

        assertThat(pairs.find(dsl(), pairId).orElseThrow().state()).isEqualTo(PairState.DELETED);
        assertThat(raised).singleElement().satisfies(incident -> {
            assertThat(incident.classifier()).isEqualTo(IncidentClassifier.DELETE_CONTESTED);
            assertThat(incident.detail().fields()).containsEntry("errorType", "DirectionSuppressed");
        });
    }

    // --- fixture -----------------------------------------------------------

    private final class Fixture {

        private final UUID flowId = UUID.randomUUID();
        private final InMemoryConnector own = InMemoryConnector.builder().build();
        private final InMemoryConnector external = InMemoryConnector.builder().build();
        private final LoadMatcher door;
        private final ChangeApplication applier;
        private ReconciliationCycle cycle;
        private Connectors connectors;
        private final boolean ownWrites;

        /**
         * @param restoring whether the document declares {@code restore}
         * @param ownWrites whether the own side declares a {@code write} — the
         *                  way into it, open or closed, for a record re-created
         *                  there
         */
        Fixture(boolean restoring, boolean ownWrites) {
            this.ownWrites = ownWrites;
            new FlowRepository(dsl()).create(flowId);
            configs.save(dsl(), flowId, document(restoring, true), 0);
            loads.commit(dsl(), flowId, TASK, SideLabel.B, ReconciliationCycle.DEFAULT_SCOPE,
                    ScopeDescriptor.everything(), Optional.empty());
            this.connectors = Connectors.of(Map.of("own-system", own, "jira", external));
            this.door = new LoadMatcher(configs, lifecycle, pairs,
                    new LoadCounterpartCreator(configs, connectors, UserIdentityResolvers.empty(),
                            EnumDictionaries.empty(), CrossFlowValueSource.noSubscriptions(),
                            new RevisionReplayProgressRepository(),
                            (ctx, incident) -> raised.add(incident)),
                    (ctx, incident) -> raised.add(incident));
            this.applier = new DetectedChangeApplier(connectors, pairs, lifecycle,
                    UserIdentityResolvers.empty(), EnumDictionaries.empty(),
                    CrossFlowValueSource.noSubscriptions(),
                    (ctx, incident) -> raised.add(incident),
                    new LinkAttachmentRepository(), new LinkResolver(pairs),
                    new PendingOperations(), new ReconciledDeletions(passes, pairs),
                    org.tasksyncronizer.core.attachments.AttachmentIntake.none(),
                    new MasterTieBreak(new DiscardedValueRepository(clock)),
                    new EntityRestore(lifecycle, door),
                    clock);
            withBudget(ReconciliationSettings.DEFAULTS);
        }

        void withBudget(ReconciliationSettings settings) {
            this.cycle = new ReconciliationCycle(configs, connectors, passes, loads, pairs, lifecycle,
                    applier, (ctx, incident) -> raised.add(incident), IncidentClosing.none(),
                    settings, clock);
        }

        /** Loads {@code externalId}, deletes it on both sides, and reconciles it into a tombstone. */
        UUID tombstoneOf(String externalId) {
            external.seed(externalId, NOON, payload("an issue " + externalId));
            door.accept(new LoadedRecord(flowId, TASK, SideLabel.B,
                    external.get(externalId).orElseThrow()), dsl());
            EntityPair pair = pairs.findBySideId(dsl(), flowId, TASK, SideLabel.B, externalId).orElseThrow();
            own.delete(pair.identity().idOn(SideLabel.A));
            external.delete(externalId);
            reconcile();
            assertThat(pairs.find(dsl(), pair.id()).orElseThrow().state()).isEqualTo(PairState.DELETED);
            if (!ownWrites) {
                configs.save(dsl(), flowId, document(true, false),
                        configs.versionOf(dsl(), flowId).orElseThrow());
            }
            raised.clear();
            return pair.id();
        }

        /** Enough ticks to finish the round in progress and run one more through. */
        void reconcile() {
            for (int tick = 0; tick < 3; tick++) {
                cycle.run(flowId, dsl());
            }
        }

        void poll(SideLabel side, String id) {
            InMemoryConnector source = side == SideLabel.A ? own : external;
            door.accept(new LoadedRecord(flowId, TASK, side, source.get(id).orElseThrow()), dsl());
            applier.apply(new LoadedRecord(flowId, TASK, side, source.get(id).orElseThrow()),
                    ConfiguredSelection.of(configs.find(dsl(), flowId).orElseThrow(), TASK), dsl());
        }
    }

    private static JsonNode document(boolean restoring, boolean ownWrites) {
        String ownWrite = ownWrites
                ? ",\n \"write\": {\"title\": [{\"nativeField\": \"name\", \"expression\": \"$\"}]}"
                : "";
        return read("""
                {"sides": {"A": {"connector": "own-system", "own": true},
                           "B": {"connector": "jira"}},
                 "deletions": {"transferDeletions": true},
                 %s
                 "selections": {"task": {"mappings": {
                    "A": {"canonFields": {"title": {"kind": "scalar"}},
                          "read": {"title": [{"nativeField": "name", "expression": "name"}]}%s},
                    "B": {"canonFields": {"title": {"kind": "scalar"}},
                          "read": {"title": [{"nativeField": "summary", "expression": "summary"}]},
                          "write": {"title": [{"nativeField": "summary", "expression": "$"}]}}}}}}"""
                .formatted(restoring ? "\"restore\": {\"enabled\": true}," : "", ownWrite));
    }

    private static JsonNode payload(String summary) {
        return read("{\"summary\": \"%s\"}".formatted(summary));
    }

    private static DSLContext dsl() {
        return DSL.using(dataSource(), SQLDialect.POSTGRES);
    }

    private static JsonNode read(String json) {
        try {
            return MAPPER.readTree(json);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
