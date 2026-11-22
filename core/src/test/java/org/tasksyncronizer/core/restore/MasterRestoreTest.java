package org.tasksyncronizer.core.restore;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.jooq.DSLContext;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.changeapplication.ChangeApplication;
import org.tasksyncronizer.core.changeapplication.ConfiguredSelection;
import org.tasksyncronizer.core.changeapplication.DeletionTransfer;
import org.tasksyncronizer.core.changeapplication.DetectedChangeApplier;
import org.tasksyncronizer.core.conflictresolution.DiscardedValueRepository;
import org.tasksyncronizer.core.conflictresolution.MasterTieBreak;
import org.tasksyncronizer.core.connector.ExternalEntity;
import org.tasksyncronizer.core.connector.InMemoryConnector;
import org.tasksyncronizer.core.enumdictionary.EnumDictionaries;
import org.tasksyncronizer.core.flowconfig.AbstractFlowConfigPostgresTest;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.initialload.Connectors;
import org.tasksyncronizer.core.initialload.LoadCounterpartCreator;
import org.tasksyncronizer.core.initialload.LoadMatcher;
import org.tasksyncronizer.core.initialload.LoadedRecord;
import org.tasksyncronizer.core.initialload.RevisionReplayProgressRepository;
import org.tasksyncronizer.core.links.LinkAttachmentRepository;
import org.tasksyncronizer.core.links.LinkResolver;
import org.tasksyncronizer.core.links.PendingOperations;
import org.tasksyncronizer.core.mapping.CrossFlowValueSource;
import org.tasksyncronizer.core.operatorconsole.IncidentClassifier;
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
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Section 4 of {@code entity-restore}: the executor of the master rule's
 * restore, met by the reconciliation's comparison and by the poll tick's
 * field-by-field one alike, one decision per record (RST-2, CR-5, CR-13.4).
 *
 * <p>Master is side {@code B} — the external system, as in every flow of this
 * repository — so "the slave's record went" is the own system's task being
 * deleted while the external one is edited.
 */
class MasterRestoreTest extends AbstractFlowConfigPostgresTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String TASK = "task";
    private static final Instant NOON = Instant.parse("2026-09-30T12:00:00Z");

    private final Clock clock = Clock.fixed(NOON, ZoneOffset.UTC);
    private final FlowConfigRepository configs = new FlowConfigRepository();
    private final EntityPairRepository pairs = new EntityPairRepository();
    private final FormerExternalIdRepository formerIds = new FormerExternalIdRepository();
    private final PairLifecycle lifecycle = new PairLifecycle(clock, new PendingOperations());
    private final List<RaisedIncident> raised = new ArrayList<>();

    @Test
    @DisplayName("RST-2.1: master edited, the slave's record went, restore declared — it is re-created")
    void theSlavesRecordIsRecreated() {
        Fixture fixture = fixture(Carrying.DELETIONS, "\"restore\": {\"enabled\": true},");
        fixture.load("EXT-1");
        String formerOwnId = fixture.counterpartOf("EXT-1");
        UUID pairId = fixture.pairOf("EXT-1").id();

        fixture.external.seed("EXT-1", NOON.plusSeconds(600), payload("edited over there", "open"));
        fixture.own.delete(formerOwnId);
        fixture.applyFrom(SideLabel.B, "EXT-1");

        EntityPair pair = pairs.find(dsl(), pairId).orElseThrow();
        assertThat(pair.state())
                .as("the same pair, created again by the one creation path in the same tick (RST-5.1)")
                .isEqualTo(PairState.SYNCED);
        String newOwnId = pair.identity().idOn(SideLabel.A);
        assertThat(newOwnId).isNotNull().isNotEqualTo(formerOwnId);
        assertThat(fixture.own.get(newOwnId).orElseThrow().nativePayload().path("name").asText())
                .as("created from master's current state")
                .isEqualTo("edited over there");
        assertThat(formerIds.ofPair(dsl(), pairId)).singleElement().satisfies(row -> {
            assertThat(row.externalId()).isEqualTo(formerOwnId);
            assertThat(row.side()).isEqualTo(SideLabel.A);
            assertThat(row.reason()).isEqualTo(RestoreReason.MASTER_RESTORE);
        });
        assertThat(raised).singleElement().satisfies(incident -> {
            assertThat(incident.classifier()).isEqualTo(IncidentClassifier.ENTITY_RESTORED);
            assertThat(incident.pairId()).isEqualTo(pairId);
            assertThat(incident.externalIdA()).isEqualTo(newOwnId);
            assertThat(incident.detail().fields())
                    .containsEntry("side", "A")
                    .containsEntry("errorType", "MasterRestore")
                    .doesNotContainKey("identifier");
        });
    }

    @Test
    @DisplayName("RST-2.2, CR-5.3: met by the poll's comparison with three fields moved — one decision, not three")
    void thePollTicksComparisonDecidesOncePerRecord() {
        Fixture fixture = fixture(Carrying.NOTHING, "\"restore\": {\"enabled\": true},");
        fixture.load("EXT-1");
        String formerOwnId = fixture.counterpartOf("EXT-1");
        UUID pairId = fixture.pairOf("EXT-1").id();

        fixture.external.seed("EXT-1", NOON.plusSeconds(600), read("""
                {"summary": "new title", "state": "done", "component": "ui"}"""));
        fixture.own.delete(formerOwnId);
        fixture.applyFrom(SideLabel.B, "EXT-1");

        assertThat(pairs.find(dsl(), pairId).orElseThrow().state()).isEqualTo(PairState.SYNCED);
        assertThat(formerIds.ofPair(dsl(), pairId)).hasSize(1);
        assertThat(raised).extracting(RaisedIncident::classifier)
                .containsExactly(IncidentClassifier.ENTITY_RESTORED);
    }

    @Test
    @DisplayName("RST-2.2, RST-2.3: the same with restore off — one DELETE_CONTESTED, not a residue per field")
    void withRestoreOffThePollTicksComparisonRaisesOneIncident() {
        Fixture fixture = fixture(Carrying.NOTHING, "");
        fixture.load("EXT-1");
        String formerOwnId = fixture.counterpartOf("EXT-1");
        UUID pairId = fixture.pairOf("EXT-1").id();

        fixture.external.seed("EXT-1", NOON.plusSeconds(600), read("""
                {"summary": "new title", "state": "done", "component": "ui"}"""));
        fixture.own.delete(formerOwnId);
        fixture.applyFrom(SideLabel.B, "EXT-1");

        assertThat(pairs.find(dsl(), pairId).orElseThrow().state()).isEqualTo(PairState.NEEDS_ATTENTION);
        assertThat(raised).singleElement().satisfies(incident -> {
            assertThat(incident.classifier())
                    .as("CR-13.4: a question about whether the record exists, not a residue of the rule"
                            + " on a field")
                    .isEqualTo(IncidentClassifier.DELETE_CONTESTED);
            assertThat(incident.detail().fields()).containsEntry("errorType", "RestoreNotEnabled");
            assertThat(incident.externalIdB()).isEqualTo("EXT-1");
        });
        assertThat(fixture.own.get(formerOwnId).map(ExternalEntity::deleted).orElse(true))
                .as("nothing re-created it")
                .isTrue();
        assertThat(fixture.pairOf("EXT-1").identity().idOn(SideLabel.A)).isEqualTo(formerOwnId);
        assertThat(formerIds.ofPair(dsl(), pairId)).isEmpty();
    }

    @Test
    @DisplayName("RST-2.3: restore off on a flow carrying deletions — DELETE_CONTESTED, nothing carried")
    void withRestoreOffTheReconciliationPresentsIt() {
        Fixture fixture = fixture(Carrying.DELETIONS, "");
        fixture.load("EXT-1");
        String formerOwnId = fixture.counterpartOf("EXT-1");

        fixture.external.seed("EXT-1", NOON.plusSeconds(600), payload("edited over there", "open"));
        fixture.own.delete(formerOwnId);
        fixture.applyFrom(SideLabel.B, "EXT-1");

        assertThat(fixture.pairOf("EXT-1").state()).isEqualTo(PairState.NEEDS_ATTENTION);
        assertThat(fixture.external.get("EXT-1")).isPresent();
        assertThat(raised).singleElement().satisfies(incident ->
                assertThat(incident.detail().fields()).containsEntry("errorType", "RestoreNotEnabled"));
    }

    @Test
    @DisplayName("RST-2.4: restore turned on for a pair already presented — the verdict's re-read restores it")
    void aPresentedPairIsRestoredOnceTheFlagIsOnAndItIsReread() {
        Fixture fixture = fixture(Carrying.NOTHING, "");
        fixture.load("EXT-1");
        String formerOwnId = fixture.counterpartOf("EXT-1");
        UUID pairId = fixture.pairOf("EXT-1").id();
        fixture.external.seed("EXT-1", NOON.plusSeconds(600), payload("edited over there", "open"));
        fixture.own.delete(formerOwnId);
        fixture.applyFrom(SideLabel.B, "EXT-1");
        raised.clear();

        fixture.replaceDocument("\"restore\": {\"enabled\": true},");
        // What D69's pull does with an incident raised under the previous
        // version, and what an operator's RETRY_CAUSE does alike (D150).
        lifecycle.retryOwingReread(dsl(), pairId, SideLabel.B);
        fixture.applyFrom(SideLabel.B, "EXT-1");

        assertThat(pairs.find(dsl(), pairId).orElseThrow().state()).isEqualTo(PairState.SYNCED);
        assertThat(pairs.find(dsl(), pairId).orElseThrow().identity().idOn(SideLabel.A))
                .isNotNull().isNotEqualTo(formerOwnId);
        assertThat(raised).extracting(RaisedIncident::classifier)
                .containsExactly(IncidentClassifier.ENTITY_RESTORED);
    }

    @Test
    @DisplayName("RST-2.5: the way into the slave is closed — the pair is not rebound")
    void aClosedDirectionIsNotRebound() {
        Fixture fixture = fixture(Carrying.DELETIONS, "\"restore\": {\"enabled\": true},");
        fixture.load("EXT-1");
        String formerOwnId = fixture.counterpartOf("EXT-1");
        UUID pairId = fixture.pairOf("EXT-1").id();
        fixture.replaceDocument("\"restore\": {\"enabled\": true},", false);

        fixture.external.seed("EXT-1", NOON.plusSeconds(600), payload("edited over there", "open"));
        fixture.own.delete(formerOwnId);
        fixture.applyFrom(SideLabel.B, "EXT-1");

        assertThat(pairs.find(dsl(), pairId).orElseThrow().identity().idOn(SideLabel.A))
                .as("a rebound pair with nowhere to be created would wait for its permit for ever")
                .isEqualTo(formerOwnId);
        assertThat(formerIds.ofPair(dsl(), pairId)).isEmpty();
        assertThat(raised).singleElement().satisfies(incident -> {
            assertThat(incident.classifier()).isEqualTo(IncidentClassifier.DELETE_CONTESTED);
            assertThat(incident.detail().fields()).containsEntry("errorType", "DirectionSuppressed");
        });
    }

    @Test
    @DisplayName("RST-2: a deletion on master's side is not a restore — the master rule carries it")
    void masterDeletingIsNotARestore() {
        Fixture fixture = fixture(Carrying.DELETIONS, "\"restore\": {\"enabled\": true},");
        fixture.load("EXT-1");
        String ownId = fixture.counterpartOf("EXT-1");
        UUID pairId = fixture.pairOf("EXT-1").id();

        fixture.own.seed(ownId, NOON.plusSeconds(600), fixture.ownPayload(ownId, "name", "edited here"));
        fixture.external.delete("EXT-1");
        fixture.applyFrom(SideLabel.A, ownId);

        assertThat(pairs.find(dsl(), pairId).orElseThrow().state()).isEqualTo(PairState.DELETED);
        assertThat(formerIds.ofPair(dsl(), pairId)).isEmpty();
    }

    @Test
    @DisplayName("RST-4.3: a pair waiting on a dependency is restored like a synchronized one")
    void aDeferredPairIsRestored() {
        Fixture fixture = fixture(Carrying.DELETIONS, "\"restore\": {\"enabled\": true},");
        fixture.load("EXT-1");
        String formerOwnId = fixture.counterpartOf("EXT-1");
        UUID pairId = fixture.pairOf("EXT-1").id();
        lifecycle.defer(dsl(), pairId, "a link target that has not been loaded");

        fixture.external.seed("EXT-1", NOON.plusSeconds(600), payload("edited over there", "open"));
        fixture.own.delete(formerOwnId);
        fixture.applyFrom(SideLabel.B, "EXT-1");

        EntityPair pair = pairs.find(dsl(), pairId).orElseThrow();
        assertThat(pair.state()).isEqualTo(PairState.SYNCED);
        assertThat(pair.identity().idOn(SideLabel.A)).isNotEqualTo(formerOwnId);
        assertThat(new PendingOperations().unresolvedFor(dsl(), pairId))
                .as("its own waits are for targets of its outgoing links, which the creation's link"
                        + " phase decides afresh")
                .isEmpty();
    }

    @Test
    @DisplayName("RST-2.6: a write refused for want of a target is a signal, and a record still served is no restore")
    void aRefusedWriteAloneRestoresNothing() {
        Fixture fixture = fixture(Carrying.DELETIONS, "\"restore\": {\"enabled\": true},");
        fixture.load("EXT-1");
        String ownId = fixture.counterpartOf("EXT-1");
        UUID pairId = fixture.pairOf("EXT-1").id();

        fixture.own.refuseWriteAsIfTargetWereMissing(ownId);
        fixture.external.seed("EXT-1", NOON.plusSeconds(600), payload("edited over there", "open"));
        fixture.applyFrom(SideLabel.B, "EXT-1");

        assertThat(pairs.find(dsl(), pairId).orElseThrow().identity().idOn(SideLabel.A)).isEqualTo(ownId);
        assertThat(formerIds.ofPair(dsl(), pairId))
                .as("the confirming read found the record alive (DEL-8.3): the refusal is a signal to"
                        + " reconcile one pair by address, never a verdict")
                .isEmpty();
    }

    @Test
    @DisplayName("RST-2.6: the same refusal confirmed by an empty read is a restore")
    void aRefusedWriteConfirmedByAnEmptyReadIsRestored() {
        Fixture fixture = fixture(Carrying.DELETIONS, "\"restore\": {\"enabled\": true},");
        fixture.load("EXT-1");
        String ownId = fixture.counterpartOf("EXT-1");
        UUID pairId = fixture.pairOf("EXT-1").id();

        fixture.external.seed("EXT-1", NOON.plusSeconds(600), payload("edited over there", "open"));
        fixture.own.vanishAfterTheNextRead(ownId);
        fixture.applyFrom(SideLabel.B, "EXT-1");

        assertThat(pairs.find(dsl(), pairId).orElseThrow().identity().idOn(SideLabel.A))
                .isNotNull().isNotEqualTo(ownId);
        assertThat(formerIds.ofPair(dsl(), pairId)).extracting(row -> row.externalId()).containsExactly(ownId);
    }

    // --- fixture -----------------------------------------------------------

    private enum Carrying { NOTHING, DELETIONS }

    private Fixture fixture(Carrying carrying, String restoreSection) {
        UUID flowId = UUID.randomUUID();
        new FlowRepository(dsl()).create(flowId);
        configs.save(dsl(), flowId, document(restoreSection, true), 0);
        InMemoryConnector own = InMemoryConnector.builder().build();
        InMemoryConnector external = InMemoryConnector.builder().build()
                .seed("EXT-1", NOON, payload("an issue", "open"));
        return new Fixture(flowId, own, external, carrying);
    }

    private final class Fixture {

        private final UUID flowId;
        private final InMemoryConnector own;
        private final InMemoryConnector external;
        private final LoadMatcher door;
        private final ChangeApplication applier;
        private long version = 1;

        Fixture(UUID flowId, InMemoryConnector own, InMemoryConnector external, Carrying carrying) {
            this.flowId = flowId;
            this.own = own;
            this.external = external;
            Connectors connectors = Connectors.of(Map.of("own-system", own, "jira", external));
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
                    new PendingOperations(),
                    carrying == Carrying.DELETIONS ? new StandingTransfer() : DeletionTransfer.none(),
                    org.tasksyncronizer.core.attachments.AttachmentIntake.none(),
                    new MasterTieBreak(new DiscardedValueRepository(clock)),
                    new EntityRestore(lifecycle, door),
                    clock);
        }

        void load(String externalId) {
            door.accept(new LoadedRecord(flowId, TASK, SideLabel.B,
                    external.get(externalId).orElseThrow()), dsl());
            raised.clear();
        }

        void replaceDocument(String restoreSection) {
            replaceDocument(restoreSection, true);
        }

        void replaceDocument(String restoreSection, boolean ownWrites) {
            configs.save(dsl(), flowId, document(restoreSection, ownWrites), version++);
        }

        void applyFrom(SideLabel side, String id) {
            InMemoryConnector source = side == SideLabel.A ? own : external;
            applier.apply(new LoadedRecord(flowId, TASK, side, source.get(id).orElseThrow()),
                    ConfiguredSelection.of(configs.find(dsl(), flowId).orElseThrow(), TASK),
                    dsl());
        }

        String counterpartOf(String externalId) {
            return pairOf(externalId).identity().idOn(SideLabel.A);
        }

        EntityPair pairOf(String externalId) {
            return pairs.findBySideId(dsl(), flowId, TASK, SideLabel.B, externalId).orElseThrow();
        }

        JsonNode ownPayload(String ownId, String nativeField, String value) {
            ObjectNode edited = ((ObjectNode) own.get(ownId).orElseThrow().nativePayload()).deepCopy();
            edited.put(nativeField, value);
            return edited;
        }
    }

    /** A transfer of deletions that is on for every flow and reports no observed change. */
    private record StandingTransfer() implements DeletionTransfer {

        @Override
        public boolean enabledFor(JsonNode document) {
            return true;
        }

        @Override
        public boolean observedChangedSinceLastReconciliation(
                DSLContext dsl, UUID flowId, String selection, SideLabel side, UUID pairId) {
            return false;
        }
    }

    private static DSLContext dsl() {
        return DSL.using(dataSource(), SQLDialect.POSTGRES);
    }

    private static JsonNode payload(String summary, String state) {
        return read("""
                {"summary": "%s", "state": "%s", "component": "core"}"""
                .formatted(summary, state));
    }

    private static JsonNode document(String restoreSection, boolean ownWrites) {
        String ownWrite = ownWrites ? """
                ,
                      "write": {"title": [{"nativeField": "name", "expression": "$"}],
                                "status": [{"nativeField": "phase", "expression": "$"}],
                                "product": [{"nativeField": "module", "expression": "$"}]}""" : "";
        return read("""
                {"sides": {"A": {"connector": "own-system", "own": true},
                           "B": {"connector": "jira"}},
                 "master": {"side": "B"},
                 %s
                 "selections": {"task": {"mappings": {
                    "A": {"canonFields": {"title": {"kind": "scalar"},
                                          "status": {"kind": "scalar"},
                                          "product": {"kind": "scalar"}},
                          "read": {"title": [{"nativeField": "name", "expression": "name"}],
                                   "status": [{"nativeField": "phase", "expression": "phase"}],
                                   "product": [{"nativeField": "module", "expression": "module"}]}%s},
                    "B": {"canonFields": {"title": {"kind": "scalar"},
                                          "status": {"kind": "scalar"},
                                          "product": {"kind": "scalar"}},
                          "read": {"title": [{"nativeField": "summary", "expression": "summary"}],
                                   "status": [{"nativeField": "state", "expression": "state"}],
                                   "product": [{"nativeField": "component", "expression": "component"}]},
                          "write": {"title": [{"nativeField": "summary", "expression": "$"}],
                                    "status": [{"nativeField": "state", "expression": "$"}],
                                    "product": [{"nativeField": "component", "expression": "$"}]}}}}}}"""
                .formatted(restoreSection, ownWrite));
    }

    private static JsonNode read(String json) {
        try {
            return MAPPER.readTree(json);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
