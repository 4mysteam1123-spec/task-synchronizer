package org.tasksyncronizer.core.conflictdecisions;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.jooq.DSLContext;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.attachments.AttachmentIntake;
import org.tasksyncronizer.core.changeapplication.ChangeApplication;
import org.tasksyncronizer.core.changeapplication.ConfiguredSelection;
import org.tasksyncronizer.core.changeapplication.DeletionTransfer;
import org.tasksyncronizer.core.changeapplication.DetectedChangeApplier;
import org.tasksyncronizer.core.changeapplication.DiscardedValue;
import org.tasksyncronizer.core.conflictconsole.ComparisonRegistries;
import org.tasksyncronizer.core.conflictconsole.PairComparison;
import org.tasksyncronizer.core.conflictconsole.PairComparisons;
import org.tasksyncronizer.core.conflictresolution.DiscardedValueRepository;
import org.tasksyncronizer.core.conflictresolution.DiscardedValueRows;
import org.tasksyncronizer.core.conflictresolution.MasterTieBreak;
import org.tasksyncronizer.core.connector.ExternalEntity;
import org.tasksyncronizer.core.connector.InMemoryConnector;
import org.tasksyncronizer.core.enumdictionary.EnumDictionaries;
import org.tasksyncronizer.core.flowadmin.FlowStateRepository;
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
import org.tasksyncronizer.core.operatorconsole.DecisionOutcome;
import org.tasksyncronizer.core.operatorconsole.IncidentClassifier;
import org.tasksyncronizer.core.operatorconsole.OperatorJournal;
import org.tasksyncronizer.core.operatorconsole.Resolution;
import org.tasksyncronizer.core.operatorconsole.ResolutionRepository;
import org.tasksyncronizer.core.operatorconsole.StoredIncidentReview;
import org.tasksyncronizer.core.operatorconsole.StoringIncidentIntake;
import org.tasksyncronizer.core.operatorconsole.SyncIncident;
import org.tasksyncronizer.core.operatorconsole.SyncIncidentRepository;
import org.tasksyncronizer.core.orchestration.FlowRepository;
import org.tasksyncronizer.core.pair.EntityPair;
import org.tasksyncronizer.core.pair.EntityPairRepository;
import org.tasksyncronizer.core.pair.FormerExternalIdRepository;
import org.tasksyncronizer.core.pair.OwedReread;
import org.tasksyncronizer.core.pair.PairLifecycle;
import org.tasksyncronizer.core.pair.PairState;
import org.tasksyncronizer.core.pair.RestoreReason;
import org.tasksyncronizer.core.restore.EntityRestore;
import org.tasksyncronizer.core.usermapping.UserIdentityResolvers;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Section 3 of {@code conflict-decisions}: a decision about one pair, taken by
 * the tick's decision step and carried out by the paths the master rule, the
 * deletion transfer and the restore already take — and only over what the
 * operator was shown (DEC-1 … DEC-8, D153).
 *
 * <p>Each scenario runs the chain an operator sets going: a divergence or a
 * contested deletion raised by the applying half, the hashes read off the
 * comparison block of the card (OCC-5), the decision accepted on the surface,
 * the tick's decision step, and the re-read's delivery to the applying half.
 */
class DecisionExecutionTest extends AbstractFlowConfigPostgresTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String TASK = "task";
    private static final Instant NOON = Instant.parse("2026-10-01T12:00:00Z");

    private final Clock clock = Clock.fixed(NOON, ZoneOffset.UTC);
    private final FlowConfigRepository configs = new FlowConfigRepository();
    private final EntityPairRepository pairs = new EntityPairRepository();
    private final PairLifecycle lifecycle = new PairLifecycle(clock, new PendingOperations());
    private final SyncIncidentRepository incidents = new SyncIncidentRepository();
    private final ResolutionRepository resolutions = new ResolutionRepository();
    private final DiscardedValueRepository journal = new DiscardedValueRepository(clock);

    // --------------------------------------------------------- TAKE_SIDE

    @Test
    @DisplayName("DEC-2.1, DEC-8.1: a side taken is written by the applying half and its loss journalled apart")
    void aSideTakenIsCarriedOut() {
        Fixture fixture = fixture(Flow.PLAIN);
        String ownId = fixture.load("EXT-1");
        fixture.editOwn(ownId, "name", "own wording");
        fixture.editExternal("EXT-1", "summary", "external wording");
        fixture.applyFrom(SideLabel.B, "EXT-1");
        SyncIncident divergence = fixture.open(IncidentClassifier.BOTH_SIDES_DIVERGED);
        assertThat(divergence.detail().fields()).containsEntry("errorType", "NoMasterDeclared");

        UUID decision = fixture.submit.takeSide(divergence.id(), SideLabel.A,
                fixture.shown("title"), "the own team's wording is the agreed one").resolutionId();
        fixture.tick();
        assertThat(fixture.owedSides()).as("D150: the decision is carried out through a re-read")
                .contains(SideLabel.B);
        fixture.applyFrom(SideLabel.B, "EXT-1");

        assertThat(fixture.external.get("EXT-1").orElseThrow().nativePayload().path("summary").asText())
                .isEqualTo("own wording");
        assertThat(fixture.pair().state()).isEqualTo(PairState.SYNCED);
        assertThat(resolutions.find(dsl(), decision).orElseThrow().outcome()).isEqualTo(DecisionOutcome.APPLIED);
        assertThat(DiscardedValueRows.of(dsl(), fixture.pairId)).singleElement().satisfies(row -> {
            assertThat(row.kind()).isEqualTo(DiscardedValue.Kind.OPERATOR_CHOICE);
            assertThat(row.canonField()).isEqualTo("title");
            assertThat(row.value().asText()).isEqualTo("external wording");
            assertThat(row.confirmed()).as("written before the write, confirmed after it (CR-8)").isTrue();
        });
    }

    @Test
    @DisplayName("DEC-6.1: the other side edited again after the press — nothing written, STALE, nothing journalled")
    void aChangedSideMakesTheDecisionStale() {
        Fixture fixture = fixture(Flow.PLAIN);
        String ownId = fixture.load("EXT-1");
        fixture.editOwn(ownId, "name", "own wording");
        fixture.editExternal("EXT-1", "summary", "external wording");
        fixture.applyFrom(SideLabel.B, "EXT-1");
        SyncIncident divergence = fixture.open(IncidentClassifier.BOTH_SIDES_DIVERGED);
        UUID decision = fixture.submit.takeSide(divergence.id(), SideLabel.A,
                fixture.shown("title"), "agreed").resolutionId();

        fixture.editExternal("EXT-1", "summary", "edited once more, unseen");
        fixture.tick();
        fixture.applyFrom(SideLabel.B, "EXT-1");

        assertThat(fixture.external.get("EXT-1").orElseThrow().nativePayload().path("summary").asText())
                .as("an edit nobody was shown is not destroyed")
                .isEqualTo("edited once more, unseen");
        assertThat(resolutions.find(dsl(), decision).orElseThrow()).satisfies(row -> {
            assertThat(row.outcome()).isEqualTo(DecisionOutcome.STALE);
            assertThat(row.outcomeReason()).isEqualTo("ShownStateChanged");
        });
        assertThat(DiscardedValueRows.of(dsl(), fixture.pairId)).isEmpty();
        assertThat(fixture.open(IncidentClassifier.BOTH_SIDES_DIVERGED).open()).isTrue();
        assertThat(fixture.pair().state()).isEqualTo(PairState.NEEDS_ATTENTION);
    }

    @Test
    @DisplayName("DEC-1.1: the next edit of the field on both sides is a divergence again")
    void theDecisionIsNotADeclaredMaster() {
        Fixture fixture = fixture(Flow.PLAIN);
        String ownId = fixture.load("EXT-1");
        fixture.editOwn(ownId, "name", "own wording");
        fixture.editExternal("EXT-1", "summary", "external wording");
        fixture.applyFrom(SideLabel.B, "EXT-1");
        SyncIncident divergence = fixture.open(IncidentClassifier.BOTH_SIDES_DIVERGED);
        fixture.submit.takeSide(divergence.id(), SideLabel.A, fixture.shown("title"), "agreed");
        fixture.tick();
        fixture.applyFrom(SideLabel.B, "EXT-1");
        incidents.closeById(dsl(), divergence.id(), NOON);

        fixture.editOwn(ownId, "name", "own again");
        fixture.editExternal("EXT-1", "summary", "external again");
        fixture.applyFrom(SideLabel.B, "EXT-1");

        assertThat(fixture.pair().state()).isEqualTo(PairState.NEEDS_ATTENTION);
        assertThat(fixture.open(IncidentClassifier.BOTH_SIDES_DIVERGED).detail().fields())
                .containsEntry("errorType", "NoMasterDeclared");
        assertThat(fixture.own.get(fixture.pair().identity().idOn(SideLabel.A)).orElseThrow()
                .nativePayload().path("name").asText())
                .as("A is not master: nothing was written on the strength of the old decision")
                .isEqualTo("own again");
    }

    // ---------------------------------------------------- CARRY_DELETION

    @Test
    @DisplayName("DEC-3, DEC-8: a contested deletion carried — the surviving record journalled as OPERATOR_DELETION")
    void aContestedDeletionIsCarried() {
        Fixture fixture = fixture(Flow.DELETIONS);
        String ownId = fixture.load("EXT-1");
        fixture.editExternal("EXT-1", "summary", "edited over there");
        fixture.own.delete(ownId);
        fixture.applyFrom(SideLabel.B, "EXT-1");
        SyncIncident contested = fixture.open(IncidentClassifier.DELETE_CONTESTED);
        assertThat(contested.detail().fields()).containsEntry("errorType", "SurvivorMoved");

        PairComparison shown = fixture.compare();
        assertThat(shown.survivorSide()).isEqualTo(SideLabel.B);
        UUID decision = fixture.submit.carryDeletion(contested.id(), shown.survivorHash(),
                "the task was closed on purpose").resolutionId();
        fixture.tick();
        fixture.applyFrom(SideLabel.B, "EXT-1");

        assertThat(fixture.external.get("EXT-1").map(ExternalEntity::deleted).orElse(true)).isTrue();
        assertThat(fixture.pair().state()).isEqualTo(PairState.DELETED);
        assertThat(resolutions.find(dsl(), decision).orElseThrow().outcome()).isEqualTo(DecisionOutcome.APPLIED);
        assertThat(DiscardedValueRows.of(dsl(), fixture.pairId))
                .isNotEmpty()
                .allSatisfy(row -> {
                    assertThat(row.kind()).isEqualTo(DiscardedValue.Kind.OPERATOR_DELETION);
                    assertThat(row.confirmed()).isTrue();
                })
                .extracting(DiscardedValue::at).containsOnly(NOON);
    }

    @Test
    @DisplayName("DEC-6: the surviving record changed after the press — the deletion is not carried")
    void aChangedSurvivorMakesTheDeletionStale() {
        Fixture fixture = fixture(Flow.DELETIONS);
        String ownId = fixture.load("EXT-1");
        fixture.editExternal("EXT-1", "summary", "edited over there");
        fixture.own.delete(ownId);
        fixture.applyFrom(SideLabel.B, "EXT-1");
        SyncIncident contested = fixture.open(IncidentClassifier.DELETE_CONTESTED);
        UUID decision = fixture.submit.carryDeletion(contested.id(), fixture.compare().survivorHash(),
                "obsolete").resolutionId();

        fixture.editExternal("EXT-1", "summary", "and edited again");
        fixture.tick();
        fixture.applyFrom(SideLabel.B, "EXT-1");

        assertThat(fixture.external.get("EXT-1")).isPresent();
        assertThat(resolutions.find(dsl(), decision).orElseThrow().outcome()).isEqualTo(DecisionOutcome.STALE);
        assertThat(DiscardedValueRows.of(dsl(), fixture.pairId)).isEmpty();
    }

    @Test
    @DisplayName("DEC-7.1: the document stopped declaring the transfer — REFUSED, and nothing deleted")
    void aDocumentWithoutTheTransferRefusesTheDecision() {
        Fixture fixture = fixture(Flow.DELETIONS);
        String ownId = fixture.load("EXT-1");
        fixture.editExternal("EXT-1", "summary", "edited over there");
        fixture.own.delete(ownId);
        fixture.applyFrom(SideLabel.B, "EXT-1");
        SyncIncident contested = fixture.open(IncidentClassifier.DELETE_CONTESTED);
        UUID decision = fixture.submit.carryDeletion(contested.id(), fixture.compare().survivorHash(),
                "obsolete").resolutionId();

        fixture.replaceDocument(Flow.PLAIN);
        fixture.tick();
        fixture.applyFrom(SideLabel.B, "EXT-1");

        assertThat(fixture.external.get("EXT-1")).isPresent();
        assertThat(resolutions.find(dsl(), decision).orElseThrow()).satisfies(row -> {
            assertThat(row.outcome()).isEqualTo(DecisionOutcome.REFUSED);
            assertThat(row.outcomeReason()).isEqualTo("DeletionsNotDeclared");
        });
    }

    @Test
    @DisplayName("DEC-3.2: the surviving side is unpolled — the side the record went from owes the re-read that carries it")
    void aDeletionWhoseSurvivorIsUnpolledIsCarriedByTheOtherSidesReread() {
        Fixture fixture = fixture(Flow.DELETIONS_OWN_UNPOLLED);
        String ownId = fixture.load("EXT-1");
        fixture.editOwn(ownId, "name", "edited over here");
        fixture.external.delete("EXT-1");
        fixture.applyFrom(SideLabel.A, ownId);
        SyncIncident contested = fixture.open(IncidentClassifier.DELETE_CONTESTED);
        PairComparison shown = fixture.compare();
        assertThat(shown.survivorSide()).isEqualTo(SideLabel.A);
        UUID decision = fixture.submit.carryDeletion(contested.id(), shown.survivorHash(),
                "the issue was closed on purpose").resolutionId();

        fixture.tick();

        assertThat(fixture.owedSides())
                .as("an unpolled side's debt is settled with no read (CD-23.6); the polled one carries it")
                .contains(SideLabel.B);
        fixture.deliverAbsenceFrom(SideLabel.B, "EXT-1");
        assertThat(fixture.own.get(ownId).map(ExternalEntity::deleted).orElse(true)).isTrue();
        assertThat(fixture.pair().state()).isEqualTo(PairState.DELETED);
        assertThat(resolutions.find(dsl(), decision).orElseThrow().outcome()).isEqualTo(DecisionOutcome.APPLIED);
    }

    @Test
    @DisplayName("DEC-3.3: the dispute lapsed before the tick — the deletion the rule carries is the decision carried out")
    void aDeletionCarriedOnceTheDisputeLapsedIsTheDecisionApplied() {
        Fixture fixture = fixture(Flow.DELETIONS);
        String ownId = fixture.load("EXT-1");
        fixture.editExternal("EXT-1", "summary", "edited over there");
        fixture.own.delete(ownId);
        fixture.applyFrom(SideLabel.B, "EXT-1");
        SyncIncident contested = fixture.open(IncidentClassifier.DELETE_CONTESTED);
        UUID decision = fixture.submit.carryDeletion(contested.id(), fixture.compare().survivorHash(),
                "obsolete").resolutionId();

        fixture.editExternal("EXT-1", "summary", "an issue");
        fixture.tick();
        fixture.applyFrom(SideLabel.B, "EXT-1");

        assertThat(fixture.external.get("EXT-1").map(ExternalEntity::deleted).orElse(true)).isTrue();
        assertThat(resolutions.find(dsl(), decision).orElseThrow().outcome())
                .as("the record is gone, as the operator asked; «не исполнено» would be untrue")
                .isEqualTo(DecisionOutcome.APPLIED);
        assertThat(DiscardedValueRows.of(dsl(), fixture.pairId))
                .as("the survivor stood at the snapshot: nothing outstanding was destroyed")
                .isEmpty();
    }

    @Test
    @DisplayName("DEC-4.2: the dispute lapsed before the tick — a restore decided stands, the deletion is not carried over it")
    void aRestoreDecidedIsNotOverriddenByADeletionWhoseDisputeLapsed() {
        Fixture fixture = fixture(Flow.DELETIONS);
        String ownId = fixture.load("EXT-1");
        fixture.editExternal("EXT-1", "summary", "edited over there");
        fixture.own.delete(ownId);
        fixture.applyFrom(SideLabel.B, "EXT-1");
        SyncIncident contested = fixture.open(IncidentClassifier.DELETE_CONTESTED);
        UUID decision = fixture.submit.restoreRecord(contested.id()).resolutionId();

        fixture.editExternal("EXT-1", "summary", "an issue");
        fixture.tick();
        fixture.applyFrom(SideLabel.B, "EXT-1");

        assertThat(fixture.external.get("EXT-1").map(ExternalEntity::deleted).orElse(true))
                .as("an irreversible deletion is not carried over an operator's word to restore")
                .isFalse();
        assertThat(fixture.pair().state()).isEqualTo(PairState.SYNCED);
        assertThat(fixture.pair().identity().idOn(SideLabel.A)).isNotNull().isNotEqualTo(ownId);
        assertThat(resolutions.find(dsl(), decision).orElseThrow().outcome()).isEqualTo(DecisionOutcome.APPLIED);
    }

    // ---------------------------------------------------- RESTORE_RECORD

    @Test
    @DisplayName("DEC-4.1: restore not declared — the decision rebinds the pair and ENTITY_RESTORED is raised")
    void aRecordIsRestoredOnTheOperatorsWord() {
        Fixture fixture = fixture(Flow.MASTER_B);
        String formerOwnId = fixture.load("EXT-1");
        fixture.editExternal("EXT-1", "summary", "edited over there");
        fixture.own.delete(formerOwnId);
        fixture.applyFrom(SideLabel.B, "EXT-1");
        SyncIncident contested = fixture.open(IncidentClassifier.DELETE_CONTESTED);
        assertThat(contested.detail().fields()).containsEntry("errorType", "RestoreNotEnabled");

        UUID decision = fixture.submit.restoreRecord(contested.id()).resolutionId();
        fixture.tick();
        fixture.applyFrom(SideLabel.B, "EXT-1");

        EntityPair pair = fixture.pair();
        assertThat(pair.state()).isEqualTo(PairState.SYNCED);
        assertThat(pair.identity().idOn(SideLabel.A)).isNotNull().isNotEqualTo(formerOwnId);
        assertThat(fixture.own.get(pair.identity().idOn(SideLabel.A)).orElseThrow()
                .nativePayload().path("name").asText())
                .as("created from the survivor's current state (IL-23)")
                .isEqualTo("edited over there");
        assertThat(new FormerExternalIdRepository().ofPair(dsl(), fixture.pairId)).singleElement()
                .satisfies(row -> assertThat(row.reason()).isEqualTo(RestoreReason.OPERATOR_RESTORE));
        assertThat(incidents.open(dsl(), fixture.flowId)).extracting(SyncIncident::classifier)
                .contains(IncidentClassifier.ENTITY_RESTORED);
        assertThat(resolutions.find(dsl(), decision).orElseThrow().outcome()).isEqualTo(DecisionOutcome.APPLIED);
        assertThat(DiscardedValueRows.of(dsl(), fixture.pairId)).as("nothing destroyed").isEmpty();
    }

    @Test
    @DisplayName("DEC-4: a record served again under a tombstone is restored on the operator's word")
    void aReturnedRecordIsRestoredOnTheOperatorsWord() {
        Fixture fixture = fixture(Flow.DELETIONS);
        String ownId = fixture.load("EXT-1");
        lifecycle.markDeleted(dsl(), fixture.pairId);
        fixture.own.delete(ownId);
        fixture.applyFrom(SideLabel.B, "EXT-1");
        SyncIncident returned = fixture.open(IncidentClassifier.DELETE_CONTESTED);
        assertThat(returned.detail().fields()).containsEntry("errorType", "RecordReturned");

        UUID decision = fixture.submit.restoreRecord(returned.id()).resolutionId();
        fixture.tick();
        assertThat(fixture.owedSides()).as("a tombstone owes the returned side its re-read").contains(SideLabel.B);
        fixture.applyFrom(SideLabel.B, "EXT-1");

        assertThat(fixture.pair().state()).isEqualTo(PairState.SYNCED);
        assertThat(fixture.pair().identity().idOn(SideLabel.A)).isNotEqualTo(ownId);
        assertThat(resolutions.find(dsl(), decision).orElseThrow().outcome()).isEqualTo(DecisionOutcome.APPLIED);
    }

    // ------------------------------------------------------- REREAD_PAIR

    @Test
    @DisplayName("DEC-5.1: a change left behind the cursor is carried by a re-read, with no rewind")
    void aRereadCarriesAChangeBehindTheCursor() {
        Fixture fixture = fixture(Flow.PLAIN);
        String ownId = fixture.load("EXT-1");
        fixture.editExternal("EXT-1", "summary", "edited long ago");

        UUID decision = fixture.submit.rereadPair(fixture.pairId).resolutionId();
        fixture.tick();

        assertThat(fixture.owedSides()).containsExactlyInAnyOrder(SideLabel.A, SideLabel.B);
        assertThat(resolutions.find(dsl(), decision).orElseThrow().outcome()).isEqualTo(DecisionOutcome.APPLIED);
        fixture.applyFrom(SideLabel.B, "EXT-1");
        assertThat(fixture.own.get(ownId).orElseThrow().nativePayload().path("name").asText())
                .isEqualTo("edited long ago");
    }

    // ----------------------------------------------------------- fixture

    private enum Flow {
        PLAIN(""),
        DELETIONS("\"deletions\": {\"transferDeletions\": true},"),
        DELETIONS_OWN_UNPOLLED("\"deletions\": {\"transferDeletions\": true},", false),
        MASTER_B("\"master\": {\"side\": \"B\"},");

        private final String sections;
        private final boolean ownPolled;

        Flow(String sections) {
            this(sections, true);
        }

        Flow(String sections, boolean ownPolled) {
            this.sections = sections;
            this.ownPolled = ownPolled;
        }
    }

    private Fixture fixture(Flow flow) {
        UUID flowId = UUID.randomUUID();
        new FlowRepository(dsl()).create(flowId);
        configs.save(dsl(), flowId, document(flow), 0);
        InMemoryConnector own = InMemoryConnector.builder().build();
        InMemoryConnector external = InMemoryConnector.builder().build()
                .seed("EXT-1", NOON, payload("an issue"));
        return new Fixture(flowId, own, external);
    }

    private final class Fixture {

        private final UUID flowId;
        private final InMemoryConnector own;
        private final InMemoryConnector external;
        private final LoadMatcher door;
        private final ChangeApplication applier;
        private final StoredIncidentReview review;
        private final PairDecisions submit;
        private final PairComparisons comparisons;
        private final Map<String, Instant> versions = new HashMap<>();
        private long version = 1;
        private UUID pairId;

        Fixture(UUID flowId, InMemoryConnector own, InMemoryConnector external) {
            this.flowId = flowId;
            this.own = own;
            this.external = external;
            StoringIncidentIntake intake = new StoringIncidentIntake(incidents, configs, clock);
            Connectors connectors = Connectors.of(Map.of("own-system", own, "jira", external));
            this.door = new LoadMatcher(configs, lifecycle, pairs,
                    new LoadCounterpartCreator(configs, connectors, UserIdentityResolvers.empty(),
                            EnumDictionaries.empty(), CrossFlowValueSource.noSubscriptions(),
                            new RevisionReplayProgressRepository(), intake),
                    intake);
            this.applier = new DetectedChangeApplier(connectors, pairs, lifecycle,
                    UserIdentityResolvers.empty(), EnumDictionaries.empty(),
                    CrossFlowValueSource.noSubscriptions(), intake,
                    new LinkAttachmentRepository(), new LinkResolver(pairs), new PendingOperations(),
                    new DocumentDeclaredTransfer(), AttachmentIntake.none(),
                    new MasterTieBreak(journal), new EntityRestore(lifecycle, door),
                    new StoredOperatorDecisions(resolutions, journal, clock), clock);
            this.review = new StoredIncidentReview(incidents, resolutions, lifecycle, pairs,
                    new RevisionReplayProgressRepository(), clock);
            this.submit = new PairDecisions(dsl(), incidents, resolutions, OperatorJournal.none(),
                    new FlowStateRepository(), pairs, configs, connectors, "operator", clock);
            this.comparisons = new PairComparisons(dsl(), new LinkResolver(pairs), ComparisonRegistries.empty(),
                    CrossFlowValueSource.noSubscriptions());
        }

        String load(String externalId) {
            door.accept(new LoadedRecord(flowId, TASK, SideLabel.B, external.get(externalId).orElseThrow()), dsl());
            pairId = pairs.findBySideId(dsl(), flowId, TASK, SideLabel.B, externalId).orElseThrow().id();
            return pair().identity().idOn(SideLabel.A);
        }

        EntityPair pair() {
            return pairs.find(dsl(), pairId).orElseThrow();
        }

        void editOwn(String id, String field, String value) {
            ObjectNode edited = ((ObjectNode) own.get(id).orElseThrow().nativePayload()).deepCopy();
            edited.put(field, value);
            own.seed(id, later(id), edited);
        }

        void editExternal(String id, String field, String value) {
            ObjectNode edited = ((ObjectNode) external.get(id).orElseThrow().nativePayload()).deepCopy();
            edited.put(field, value);
            external.seed(id, later(id), edited);
        }

        private Instant later(String id) {
            Instant next = versions.getOrDefault(id, NOON).plusSeconds(60);
            versions.put(id, next);
            return next;
        }

        void applyFrom(SideLabel side, String id) {
            InMemoryConnector source = side == SideLabel.A ? own : external;
            applier.apply(new LoadedRecord(flowId, TASK, side, source.get(id).orElseThrow()),
                    ConfiguredSelection.of(configs.find(dsl(), flowId).orElseThrow(), TASK), dsl());
        }

        /** An addressed read of {@code side} that found no record, as the owed re-read hands it on (CD-23). */
        void deliverAbsenceFrom(SideLabel side, String id) {
            applier.apply(new LoadedRecord(flowId, TASK, side, ExternalEntity.tombstone(id, NOON)),
                    ConfiguredSelection.of(configs.find(dsl(), flowId).orElseThrow(), TASK), dsl());
        }

        void replaceDocument(Flow flow) {
            configs.save(dsl(), flowId, document(flow), version++);
        }

        /** The tick's decision step, under the flow's version as it stands. */
        void tick() {
            long running = configs.find(dsl(), flowId).orElseThrow().version();
            review.applyAcceptedDecisions(flowId, running, 100, NOON.plusSeconds(3600), dsl());
        }

        SyncIncident open(IncidentClassifier classifier) {
            return incidents.open(dsl(), flowId).stream()
                    .filter(incident -> incident.classifier() == classifier)
                    .reduce((first, second) -> second)
                    .orElseThrow();
        }

        /** The comparison block of the card over a live read of both sides (OCC-5). */
        PairComparison compare() {
            EntityPair pair = pair();
            Map<SideLabel, ExternalEntity> answered = new EnumMap<>(SideLabel.class);
            Map<SideLabel, String> unanswered = new EnumMap<>(SideLabel.class);
            own.get(pair.identity().idOn(SideLabel.A)).filter(e -> !e.deleted())
                    .ifPresentOrElse(e -> answered.put(SideLabel.A, e), () -> unanswered.put(SideLabel.A, "EMPTY_ANSWER"));
            external.get(pair.identity().idOn(SideLabel.B)).filter(e -> !e.deleted())
                    .ifPresentOrElse(e -> answered.put(SideLabel.B, e), () -> unanswered.put(SideLabel.B, "EMPTY_ANSWER"));
            return comparisons.of(pairId, answered, unanswered);
        }

        Resolution.ShownField shown(String field) {
            PairComparison.Row row = compare().fields().stream()
                    .filter(each -> each.canonField().equals(field))
                    .findFirst().orElseThrow();
            return new Resolution.ShownField(row.snapshotHash(), row.hashA(), row.hashB());
        }

        java.util.List<SideLabel> owedSides() {
            return pairs.allOwedRereads(dsl(), flowId).stream()
                    .filter(debt -> debt.pair().id().equals(pairId))
                    .map(OwedReread::side)
                    .toList();
        }
    }

    /** The transfer of deletions as the flow's own document declares it (DEL-13). */
    private static final class DocumentDeclaredTransfer implements DeletionTransfer {

        @Override
        public boolean enabledFor(JsonNode document) {
            return org.tasksyncronizer.core.deletions.DeletionsSettings.from(document).transferDeletions();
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

    private static JsonNode payload(String summary) {
        return read("""
                {"summary": "%s"}""".formatted(summary));
    }

    private static JsonNode document(Flow flow) {
        return read("""
                {"sides": {"A": {"connector": "own-system", "own": true, "polled": %s},
                           "B": {"connector": "jira"}},
                 %s
                 "selections": {"task": {"mappings": {
                    "A": {"canonFields": {"title": {"kind": "scalar"}},
                          "read": {"title": [{"nativeField": "name", "expression": "name"}]},
                          "write": {"title": [{"nativeField": "name", "expression": "$"}]}},
                    "B": {"canonFields": {"title": {"kind": "scalar"}},
                          "read": {"title": [{"nativeField": "summary", "expression": "summary"}]},
                          "write": {"title": [{"nativeField": "summary", "expression": "$"}]}}}}}}"""
                .formatted(flow.ownPolled, flow.sections));
    }

    private static JsonNode read(String json) {
        try {
            return MAPPER.readTree(json);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
