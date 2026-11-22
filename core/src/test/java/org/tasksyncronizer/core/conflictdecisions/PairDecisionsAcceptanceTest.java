package org.tasksyncronizer.core.conflictdecisions;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.jooq.DSLContext;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.connector.ConnectorCapabilities;
import org.tasksyncronizer.core.connector.InMemoryConnector;
import org.tasksyncronizer.core.connector.PartialUpdateSupport;
import org.tasksyncronizer.core.flowadmin.FlowStateRepository;
import org.tasksyncronizer.core.flowconfig.AbstractFlowConfigPostgresTest;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.initialload.Connectors;
import org.tasksyncronizer.core.operatorconsole.ConsoleService;
import org.tasksyncronizer.core.operatorconsole.IncidentClassifier;
import org.tasksyncronizer.core.operatorconsole.IncidentDetail;
import org.tasksyncronizer.core.operatorconsole.IncompleteResolutionException;
import org.tasksyncronizer.core.operatorconsole.OperatorJournal;
import org.tasksyncronizer.core.operatorconsole.RaisedIncident;
import org.tasksyncronizer.core.operatorconsole.Resolution;
import org.tasksyncronizer.core.operatorconsole.ResolutionAction;
import org.tasksyncronizer.core.operatorconsole.ResolutionRepository;
import org.tasksyncronizer.core.operatorconsole.SyncIncident;
import org.tasksyncronizer.core.operatorconsole.SyncIncidentRepository;
import org.tasksyncronizer.core.operatorconsole.UnknownIncidentException;
import org.tasksyncronizer.core.orchestration.FlowRepository;
import org.tasksyncronizer.core.pair.EntityPairIdentity;
import org.tasksyncronizer.core.pair.EntityPairRepository;
import org.tasksyncronizer.core.pair.PairState;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Task 2.1–2.2: the four forms accepted on the console's surface, and each
 * refused on submission with a named reason where it cannot be carried out
 * (DEC-2 … DEC-5, OPS-8).
 *
 * <p>A refusal on submission writes nothing: no {@code resolution} row, no
 * journal entry. Accepted and then refused by the tick, such a decision would
 * read as "applied" to an operator who never learns it could not have worked.
 */
class PairDecisionsAcceptanceTest extends AbstractFlowConfigPostgresTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String TASK = "task";
    private static final Instant NOON = Instant.parse("2026-10-01T12:00:00Z");
    private static final Resolution.ShownField SHOWN = new Resolution.ShownField("s0", "a1", "b1");

    private final Clock clock = Clock.fixed(NOON, ZoneOffset.UTC);
    private final SyncIncidentRepository incidents = new SyncIncidentRepository();
    private final ResolutionRepository resolutions = new ResolutionRepository();
    private final EntityPairRepository pairs = new EntityPairRepository();
    private InMemoryConnector own = connector(true);
    private InMemoryConnector external = connector(true);

    // ---------------------------------------------------------- TAKE_SIDE

    @Test
    @DisplayName("DEC-2.1: a side is taken on an open divergence with no master declared")
    void aSideIsTakenWhereNoMasterIsDeclared() {
        Fixture fixture = fixture("");
        UUID incidentId = fixture.diverged("title", "NoMasterDeclared");

        ConsoleService.Decision decision = fixture.decisions.takeSide(
                incidentId, SideLabel.A, SHOWN, "the two teams agreed on A's wording");

        assertThat(decision.flowIsRunning()).isFalse();
        assertThat(resolutions.find(dsl(), decision.resolutionId())).hasValueSatisfying(row -> {
            assertThat(row.action()).isEqualTo(ResolutionAction.TAKE_SIDE);
            assertThat(row.pairId()).isEqualTo(fixture.pairId);
            assertThat(row.canonField())
                    .as("the field is the incident's, never one the request names apart from it")
                    .isEqualTo("title");
            assertThat(row.side()).isEqualTo(SideLabel.A);
            assertThat(row.shownField()).isEqualTo(SHOWN);
            assertThat(row.reason()).isEqualTo("the two teams agreed on A's wording");
        });
        assertThat(incidents.find(dsl(), incidentId).orElseThrow().detail().fields())
                .as("the reason is the decision's; the incident's detail is hashed (OPS-4)")
                .doesNotContainValue("the two teams agreed on A's wording");
    }

    @Test
    @DisplayName("DEC-2: a side is taken on a pair whose links have no baseline")
    void aSideIsTakenOnAPairWithNoLinkBaseline() {
        Fixture fixture = fixture("");
        UUID incidentId = fixture.diverged("parent", "NoLinkBaseline");

        fixture.decisions.takeSide(incidentId, SideLabel.B, SHOWN, "B's parent is the real one");

        assertThat(resolutions.forPair(dsl(), fixture.pairId)).hasSize(1);
    }

    @Test
    @DisplayName("DEC-2.2: a closed direction refuses the submission, and no row appears")
    void aClosedDirectionIsRefused() {
        Fixture fixture = fixture("");
        UUID incidentId = fixture.diverged("title", "DirectionSuppressed");

        assertRefused(() -> fixture.decisions.takeSide(incidentId, SideLabel.A, SHOWN, "because"),
                DecisionRefusal.DIRECTION_SUPPRESSED);
        assertThat(resolutions.forPair(dsl(), fixture.pairId)).isEmpty();
    }

    @Test
    @DisplayName("DEC-2: a win by absence is refused — this path clears nothing anywhere (CR-16.2)")
    void aWinByAbsenceIsRefused() {
        Fixture fixture = fixture("");
        UUID incidentId = fixture.diverged("title", "MasterWinsByAbsence");

        assertRefused(() -> fixture.decisions.takeSide(incidentId, SideLabel.A, SHOWN, "because"),
                DecisionRefusal.MASTER_WINS_BY_ABSENCE);
    }

    @Test
    @DisplayName("DEC-2: a side is taken only on an open divergence — another cause is refused")
    void anotherCauseIsRefused() {
        Fixture fixture = fixture("");
        UUID incidentId = fixture.raise(IncidentClassifier.FIELD_MISSING, Map.of("nativeField", "name"));

        assertRefused(() -> fixture.decisions.takeSide(incidentId, SideLabel.A, SHOWN, "because"),
                DecisionRefusal.NOT_THIS_CAUSE);
    }

    @Test
    @DisplayName("DEC-2: a divergence already closed is refused — what was shown is gone")
    void aClosedDivergenceIsRefused() {
        Fixture fixture = fixture("");
        UUID incidentId = fixture.diverged("title", "NoMasterDeclared");
        incidents.closeById(dsl(), incidentId, NOON);

        assertRefused(() -> fixture.decisions.takeSide(incidentId, SideLabel.A, SHOWN, "because"),
                DecisionRefusal.INCIDENT_CLOSED);
    }

    @Test
    @DisplayName("DEC-8: a side taken with no reason is refused as incomplete")
    void aSideTakenWithoutAReasonIsIncomplete() {
        Fixture fixture = fixture("");
        UUID incidentId = fixture.diverged("title", "NoMasterDeclared");

        assertThatThrownBy(() -> fixture.decisions.takeSide(incidentId, SideLabel.A, SHOWN, ""))
                .isInstanceOf(IncompleteResolutionException.class);
    }

    @Test
    @DisplayName("an incident nobody raised is the caller's mistake, not a refusal")
    void anUnknownIncidentIsUnknown() {
        Fixture fixture = fixture("");
        assertThatThrownBy(() -> fixture.decisions.takeSide(UUID.randomUUID(), SideLabel.A, SHOWN, "x"))
                .isInstanceOf(UnknownIncidentException.class);
    }

    // ----------------------------------------------------- CARRY_DELETION

    @Test
    @DisplayName("DEC-3: a contested deletion is carried where the flow declares the transfer")
    void aContestedDeletionIsAccepted() {
        Fixture fixture = fixture(DELETIONS);
        UUID incidentId = fixture.contested("SurvivorMoved");

        ConsoleService.Decision decision =
                fixture.decisions.carryDeletion(incidentId, "survivor-hash", "the task is obsolete");

        assertThat(resolutions.find(dsl(), decision.resolutionId())).hasValueSatisfying(row -> {
            assertThat(row.action()).isEqualTo(ResolutionAction.CARRY_DELETION);
            assertThat(row.side()).as("the surviving side, as the incident names it").isEqualTo(SideLabel.B);
            assertThat(row.survivorHash()).isEqualTo("survivor-hash");
        });
    }

    @Test
    @DisplayName("DEC-3.1: a flow that declares no transfer of deletions refuses it, naming the declaration")
    void aFlowWithoutTheTransferRefusesIt() {
        Fixture fixture = fixture("");
        UUID incidentId = fixture.contested("SurvivorObservedChanged");

        assertRefused(() -> fixture.decisions.carryDeletion(incidentId, "h", "because"),
                DecisionRefusal.DELETIONS_NOT_DECLARED);
    }

    @Test
    @DisplayName("DEC-3: a receiving connector that serves no deletion refuses it (DEL-11.3)")
    void aConnectorWithoutDeletionRefusesIt() {
        external = connector(false);
        Fixture fixture = fixture(DELETIONS);
        UUID incidentId = fixture.contested("SurvivorMoved");

        assertRefused(() -> fixture.decisions.carryDeletion(incidentId, "h", "because"),
                DecisionRefusal.DELETION_NOT_SUPPORTED);
    }

    @Test
    @DisplayName("DEC-3: a closed way into the surviving side refuses it (DEL-11.4)")
    void aClosedDirectionRefusesTheDeletion() {
        Fixture fixture = fixture(DELETIONS + "\"polledA\": false,");
        UUID incidentId = fixture.contested("SurvivorMoved");

        assertRefused(() -> fixture.decisions.carryDeletion(incidentId, "h", "because"),
                DecisionRefusal.DIRECTION_SUPPRESSED);
    }

    @Test
    @DisplayName("DEC-3: a record that came back is not a deletion to carry")
    void aReturnedRecordIsNotCarried() {
        Fixture fixture = fixture(DELETIONS);
        UUID incidentId = fixture.contested("RecordReturned");

        assertRefused(() -> fixture.decisions.carryDeletion(incidentId, "h", "because"),
                DecisionRefusal.NOT_THIS_CAUSE);
    }

    // ----------------------------------------------------- RESTORE_RECORD

    @Test
    @DisplayName("DEC-4: a record is restored on a flow that does not declare restore")
    void aRecordIsRestoredWithoutTheFlag() {
        Fixture fixture = fixture("");
        UUID incidentId = fixture.contested("RestoreNotEnabled");

        ConsoleService.Decision decision = fixture.decisions.restoreRecord(incidentId);

        assertThat(resolutions.find(dsl(), decision.resolutionId()).orElseThrow().action())
                .isEqualTo(ResolutionAction.RESTORE_RECORD);
    }

    @Test
    @DisplayName("DEC-4: a closed direction refuses the restore")
    void aClosedDirectionRefusesTheRestore() {
        Fixture fixture = fixture("");
        UUID incidentId = fixture.contested("DirectionSuppressed");

        assertRefused(() -> fixture.decisions.restoreRecord(incidentId),
                DecisionRefusal.DIRECTION_SUPPRESSED);
    }

    // -------------------------------------------------------- REREAD_PAIR

    @Test
    @DisplayName("DEC-5: a pair in SYNCED is re-read, and the decision names no incident")
    void aSynchronizedPairIsReread() {
        Fixture fixture = fixture("");

        ConsoleService.Decision decision = fixture.decisions.rereadPair(fixture.pairId);

        assertThat(resolutions.find(dsl(), decision.resolutionId())).hasValueSatisfying(row -> {
            assertThat(row.action()).isEqualTo(ResolutionAction.REREAD_PAIR);
            assertThat(row.incidentId()).isNull();
            assertThat(row.pairId()).isEqualTo(fixture.pairId);
        });
    }

    @Test
    @DisplayName("DEC-5.2: a pair in PENDING, SKIPPED or DELETED is refused, each with its reason")
    void theOtherStatesAreRefused() {
        Fixture fixture = fixture("");
        UUID pending = fixture.pairIn(PairState.PENDING);
        UUID skipped = fixture.pairIn(PairState.SKIPPED);
        UUID deleted = fixture.pairIn(PairState.DELETED);

        assertRefused(() -> fixture.decisions.rereadPair(pending), DecisionRefusal.PAIR_PENDING);
        assertRefused(() -> fixture.decisions.rereadPair(skipped), DecisionRefusal.PAIR_SKIPPED);
        assertRefused(() -> fixture.decisions.rereadPair(deleted), DecisionRefusal.PAIR_DELETED);
        assertThat(resolutions.forPair(dsl(), pending)).isEmpty();
    }

    @Test
    @DisplayName("DEC-5: a pair nobody has is the caller's mistake")
    void anUnknownPairIsRefused() {
        Fixture fixture = fixture("");
        assertRefused(() -> fixture.decisions.rereadPair(UUID.randomUUID()), DecisionRefusal.NO_SUCH_PAIR);
    }

    // ----------------------------------------------------------- fixture

    private static final String DELETIONS = "\"deletions\": {\"transferDeletions\": true},";

    private static void assertRefused(org.assertj.core.api.ThrowableAssert.ThrowingCallable call,
                                      DecisionRefusal refusal) {
        assertThatThrownBy(call)
                .isInstanceOf(DecisionRefusedException.class)
                .satisfies(thrown -> assertThat(((DecisionRefusedException) thrown).refusal()).isEqualTo(refusal));
    }

    private Fixture fixture(String sections) {
        UUID flowId = UUID.randomUUID();
        new FlowRepository(dsl()).create(flowId);
        new FlowConfigRepository().save(dsl(), flowId, document(sections), 0);
        UUID pairId = pairIn(flowId, PairState.NEEDS_ATTENTION, "EXT-1");
        PairDecisions decisions = new PairDecisions(dsl(), incidents, resolutions, OperatorJournal.none(),
                new FlowStateRepository(), pairs, new FlowConfigRepository(),
                Connectors.of(Map.of("own-system", own, "jira", external)), "operator", clock);
        return new Fixture(flowId, pairId, decisions);
    }

    private record Fixture(UUID flowId, UUID pairId, PairDecisions decisions) {

        UUID diverged(String field, String errorType) {
            return raise(IncidentClassifier.BOTH_SIDES_DIVERGED,
                    Map.of("canonField", field, "errorType", errorType, "message", "m"));
        }

        UUID contested(String errorType) {
            return raise(IncidentClassifier.DELETE_CONTESTED, Map.of("errorType", errorType));
        }

        UUID raise(IncidentClassifier classifier, Map<String, String> detail) {
            SyncIncidentRepository repository = new SyncIncidentRepository();
            repository.raise(dsl(), RaisedIncident.onPair(flowId, TASK, pairId, SideLabel.B, "EXT-1", "OWN-1",
                    IncidentDetail.of(classifier, detail)), NOON);
            return repository.open(dsl(), flowId).stream()
                    .filter(incident -> incident.classifier() == classifier)
                    .map(SyncIncident::id)
                    .reduce((first, second) -> second).orElseThrow();
        }

        UUID pairIn(PairState state) {
            return PairDecisionsAcceptanceTest.pairIn(flowId, state, "EXT-" + UUID.randomUUID());
        }
    }

    private static UUID pairIn(UUID flowId, PairState state, String externalId) {
        EntityPairRepository repository = new EntityPairRepository();
        UUID id = repository.createPending(dsl(),
                new EntityPairIdentity(flowId, TASK, "OWN-" + externalId, externalId), NOON).id();
        if (state == PairState.SKIPPED) {
            new org.tasksyncronizer.core.pair.PairLifecycle(Clock.fixed(NOON, ZoneOffset.UTC),
                    new org.tasksyncronizer.core.links.PendingOperations()).skip(dsl(), id, 0);
        } else if (state != PairState.PENDING) {
            dsl().execute("update entity_pair set state = ? where id = ?", state.name(), id);
        }
        return id;
    }

    private static InMemoryConnector connector(boolean deletes) {
        return InMemoryConnector.builder()
                .capabilities(ConnectorCapabilities.builder()
                        .partialUpdate(PartialUpdateSupport.supported())
                        .supportsIdCursorPagination(true)
                        .supportsDeletion(deletes)
                        .build())
                .build();
    }

    /**
     * {@code polledA} is not a real key: it is replaced by the side's own
     * {@code polled} flag, so a test can close the way out of the own side.
     */
    private static JsonNode document(String sections) {
        boolean ownPolled = !sections.contains("\"polledA\": false");
        String rest = sections.replace("\"polledA\": false,", "");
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
                .formatted(ownPolled, rest));
    }

    private static JsonNode read(String json) {
        try {
            return MAPPER.readTree(json);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static DSLContext dsl() {
        return DSL.using(dataSource(), SQLDialect.POSTGRES);
    }
}
