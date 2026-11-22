package org.tasksyncronizer.core.initialload;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.TextNode;
import org.jooq.DSLContext;
import org.jooq.exception.DataAccessException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.canon.CanonEntity;
import org.tasksyncronizer.core.canon.EntityPairSnapshot;
import org.tasksyncronizer.core.canon.EntityPairSnapshotRepository;
import org.tasksyncronizer.core.connector.Connector;
import org.tasksyncronizer.core.connector.ExternalEntity;
import org.tasksyncronizer.core.connector.InMemoryConnector;
import org.tasksyncronizer.core.enumdictionary.EnumDictionaries;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.links.PendingOperations;
import org.tasksyncronizer.core.mapping.CrossFlowValueSource;
import org.tasksyncronizer.core.operatorconsole.IncidentClassifier;
import org.tasksyncronizer.core.operatorconsole.RaisedIncident;
import org.tasksyncronizer.core.pair.EntityPair;
import org.tasksyncronizer.core.pair.EntityPairIdentity;
import org.tasksyncronizer.core.pair.EntityPairRepository;
import org.tasksyncronizer.core.pair.FormerExternalIdRepository;
import org.tasksyncronizer.core.pair.PairLifecycle;
import org.tasksyncronizer.core.pair.PairState;
import org.tasksyncronizer.core.pair.RestoreReason;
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

/**
 * Section 6 of {@code entity-restore}: a pair rebound for a restore is created
 * again by the one creation path there is — its door and the pass over
 * permitted pairs alike — from the surviving record's current state and never
 * by replaying its history (IL-23, RST-5, D152).
 */
class RecreationTest extends AbstractInitialLoadPostgresTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String TASK = "task";
    private static final Instant NOON = Instant.parse("2026-09-30T12:00:00Z");

    private final Clock clock = Clock.fixed(NOON, ZoneOffset.UTC);
    private final FlowConfigRepository configs = new FlowConfigRepository();
    private final EntityPairRepository pairs = new EntityPairRepository();
    private final FormerExternalIdRepository formerIds = new FormerExternalIdRepository();
    private final PairLifecycle lifecycle = new PairLifecycle(clock, new PendingOperations());
    private final List<RaisedIncident> raised = new ArrayList<>();
    private IncidentClassifier refuseToStore;

    @Test
    @DisplayName("IL-23.1: a source keeping forty revisions — one create out of the current state, no revision replayed")
    void aRecreationReplaysNoHistory() {
        UUID flowId = flow("");
        RevisionCapableFake system = new RevisionCapableFake();
        for (int revision = 1; revision <= 40; revision++) {
            system.withRevision("r" + revision, "draft " + revision, "open");
        }
        UUID pairId = reboundPair(flowId, "EXT-1");

        door(system).accept(survivor(flowId, "EXT-1", "draft 40"), dsl());

        assertThat(system.writes()).as("one create, and no update replaying a revision").containsExactly("create");
        assertThat(system.anchorsAskedFor())
                .as("the history is not restorable (D77), so it is not even asked for")
                .isEmpty();
        assertThat(system.drafts()).singleElement().satisfies(draft ->
                assertThat(draft.values()).anySatisfy(value ->
                        assertThat(value.nativeValue().asText()).isEqualTo("draft 40")));
        EntityPair pair = pairs.find(dsl(), pairId).orElseThrow();
        assertThat(pair.state()).isEqualTo(PairState.SYNCED);
        assertThat(pair.identity().idOn(SideLabel.A)).isEqualTo("own-1");
        assertThat(raised).extracting(RaisedIncident::classifier).contains(IncidentClassifier.ENTITY_RESTORED);
    }

    @Test
    @DisplayName("RST-9.5: the report of a restore cannot be stored — the new number stays on the pair and the creation finishes")
    void aFailedReportDoesNotUndoTheNewNumber() {
        UUID flowId = flow("");
        RevisionCapableFake system = new RevisionCapableFake().withRevision("r1", "draft", "open");
        UUID pairId = reboundPair(flowId, "EXT-1");
        refuseToStore = IncidentClassifier.ENTITY_RESTORED;

        door(system).accept(survivor(flowId, "EXT-1", "draft"), dsl());

        EntityPair pair = pairs.find(dsl(), pairId).orElseThrow();
        assertThat(pair.identity().idOn(SideLabel.A))
                .as("the record exists in the target system, so a row must name it whatever became of the report")
                .isEqualTo("own-1");
        assertThat(pair.state()).isEqualTo(PairState.SYNCED);
        assertThat(pairs.createPermittedAt(dsl(), pairId)).isEmpty();
        assertThat(raised).extracting(RaisedIncident::classifier)
                .doesNotContain(IncidentClassifier.CREATE_UNCONFIRMED);
    }

    @Test
    @DisplayName("RST-5.2, IL-23.2: the tick that rebound the pair died before its create — the pass over permitted pairs creates it, without history")
    void thePassOverPermittedPairsFinishesARestore() {
        UUID flowId = flow("");
        RevisionCapableFake system = new RevisionCapableFake()
                .withRevision("r1", "first", "open")
                .withRevision("r2", "second", "open");
        UUID pairId = reboundPair(flowId, "EXT-1");

        int worked = new PermittedCreationPass(configs, Connectors.of(Map.of("own-system", system, "jira", system)),
                pairs, lifecycle, door(system), clock)
                .create(flowId, TASK, 10, NOON.plusSeconds(60), dsl());

        assertThat(worked).isEqualTo(1);
        assertThat(system.writes()).containsExactly("create");
        assertThat(system.anchorsAskedFor()).isEmpty();
        assertThat(pairs.find(dsl(), pairId).orElseThrow().state()).isEqualTo(PairState.SYNCED);
    }

    @Test
    @DisplayName("RST-5.3: the receiving side refuses the re-creation by name — ERROR with the permit, not SYNCED")
    void aRefusedRecreationIsParkedWithItsPermit() {
        UUID flowId = flow("");
        InMemoryConnector own = InMemoryConnector.builder().build().refuseNextCreations(1);
        InMemoryConnector external = InMemoryConnector.builder().build()
                .seed("EXT-1", NOON, payload("an issue"));
        UUID pairId = reboundPair(flowId, "EXT-1");

        door(own, external).accept(new LoadedRecord(flowId, TASK, SideLabel.B,
                external.get("EXT-1").orElseThrow()), dsl());

        assertThat(pairs.find(dsl(), pairId).orElseThrow().state()).isEqualTo(PairState.ERROR);
        assertThat(pairs.createPermittedAt(dsl(), pairId)).isPresent();
        assertThat(pairs.hasSnapshot(dsl(), pairId))
                .as("a retry of a pair without a snapshot goes back to PENDING, where the creation path"
                        + " runs again (PAIR-24) — with one it would read as synchronized with no counterpart")
                .isFalse();
        assertThat(raised).extracting(RaisedIncident::classifier)
                .containsExactly(IncidentClassifier.CREATE_REFUSED);
    }

    @Test
    @DisplayName("RST-5.4: the surviving record vanished while the pair waited — the reservation is released, the journal kept")
    void aSurvivorGoneBeforeTheCreateIsReleased() {
        UUID flowId = flow("");
        InMemoryConnector own = InMemoryConnector.builder().build();
        InMemoryConnector external = InMemoryConnector.builder().build();
        UUID pairId = reboundPair(flowId, "EXT-1");

        new PermittedCreationPass(configs, Connectors.of(Map.of("own-system", own, "jira", external)),
                pairs, lifecycle, door(own, external), clock)
                .create(flowId, TASK, 10, NOON.plusSeconds(60), dsl());

        assertThat(pairs.find(dsl(), pairId)).isEmpty();
        assertThat(formerIds.ofPair(dsl(), pairId))
                .as("the record is on neither side now, and the journal holds both numbers")
                .hasSize(1);
    }

    @Test
    @DisplayName("RST-5.5: a skip rule matches the surviving record — SKIPPED, and no ENTITY_RESTORED")
    void aSkipRuleParksTheRestore() {
        UUID flowId = flow("\"skipRules\": [{\"condition\": \"summary = 'skip me'\", \"appliesTo\": \"toOwn\"}],");
        InMemoryConnector own = InMemoryConnector.builder().build();
        InMemoryConnector external = InMemoryConnector.builder().build()
                .seed("EXT-1", NOON, payload("skip me"));
        UUID pairId = reboundPair(flowId, "EXT-1");

        door(own, external).accept(new LoadedRecord(flowId, TASK, SideLabel.B,
                external.get("EXT-1").orElseThrow()), dsl());

        assertThat(pairs.find(dsl(), pairId).orElseThrow().state()).isEqualTo(PairState.SKIPPED);
        assertThat(raised).extracting(RaisedIncident::classifier)
                .doesNotContain(IncidentClassifier.ENTITY_RESTORED);
    }

    // --- fixture -----------------------------------------------------------

    /** A pair paired on both sides and synchronized, then rebound on side A. */
    private UUID reboundPair(UUID flowId, String externalId) {
        EntityPair pair = lifecycle.createPending(dsl(), new EntityPairIdentity(flowId, TASK, null, externalId));
        pairs.recordCounterpart(dsl(), pair.id(), SideLabel.A, "OWN-OLD");
        new EntityPairSnapshotRepository(dsl()).save(EntityPairSnapshot.of(pair.id(), new CanonEntity(
                externalId, TASK, NOON, false, Map.of(), Map.of("title", TextNode.valueOf("an issue")), 1)));
        lifecycle.transition(dsl(), pair.id(), PairState.SYNCED);
        lifecycle.rebindForRestore(dsl(), pair.id(), SideLabel.A, RestoreReason.MASTER_RESTORE);
        return pair.id();
    }

    private LoadMatcher door(Connector system) {
        return door(system, system);
    }

    private LoadMatcher door(Connector own, Connector external) {
        Connectors connectors = Connectors.of(Map.of("own-system", own, "jira", external));
        return new LoadMatcher(configs, lifecycle, pairs,
                new LoadCounterpartCreator(configs, connectors, UserIdentityResolvers.empty(),
                        EnumDictionaries.empty(), CrossFlowValueSource.noSubscriptions(),
                        new RevisionReplayProgressRepository(),
                        this::store),
                this::store);
    }

    /** The intake, refusing one classifier the way a failed insert would. */
    private void store(DSLContext context, RaisedIncident incident) {
        if (incident.classifier() == refuseToStore) {
            throw new DataAccessException("sync_incident insert failed");
        }
        raised.add(incident);
    }

    private static LoadedRecord survivor(UUID flowId, String id, String summary) {
        return new LoadedRecord(flowId, TASK, SideLabel.B,
                new ExternalEntity(id, NOON, false, payload(summary)));
    }

    private UUID flow(String selectionSections) {
        UUID flowId = newFlow();
        configs.save(dsl(), flowId, read("""
                {"sides": {"A": {"connector": "own-system", "own": true},
                           "B": {"connector": "jira"}},
                 "master": {"side": "B"},
                 "restore": {"enabled": true},
                 "selections": {"task": {%s "mappings": {
                    "A": {"canonFields": {"title": {"kind": "scalar"}},
                          "read": {"title": [{"nativeField": "name", "expression": "name"}]},
                          "write": {"title": [{"nativeField": "name", "expression": "$"}]}},
                    "B": {"canonFields": {"title": {"kind": "scalar"}},
                          "read": {"title": [{"nativeField": "summary", "expression": "summary"}]},
                          "write": {"title": [{"nativeField": "summary", "expression": "$"}]}}}}}}"""
                .formatted(selectionSections)), 0);
        return flowId;
    }

    private static JsonNode payload(String summary) {
        return read("{\"summary\": \"%s\", \"state\": \"open\"}".formatted(summary));
    }

    private static JsonNode read(String json) {
        try {
            return MAPPER.readTree(json);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
