package org.tasksyncronizer.core.changeapplication;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.jooq.DSLContext;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.conflictresolution.DiscardedValueRepository;
import org.tasksyncronizer.core.conflictresolution.DiscardedValueRows;
import org.tasksyncronizer.core.conflictresolution.RunbookCounts;
import org.tasksyncronizer.core.conflictresolution.MasterTieBreak;
import org.tasksyncronizer.core.connector.ConnectorCapabilities;
import org.tasksyncronizer.core.connector.ExternalEntity;
import org.tasksyncronizer.core.connector.PartialUpdateSupport;
import org.tasksyncronizer.core.connector.InMemoryConnector;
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

/**
 * The two rows of §6.1 where the conflict is about the record's existence and
 * the flow does carry deletions (CR-4, CR-6, CR-5).
 *
 * <p><b>A deletion is a value of the comparison, not a strategy of its own.</b>
 * The requirements document records that dedicated {@code DELETE_WINS} /
 * {@code UPDATE_WINS} strategies were considered and withdrawn once it was
 * clear that "master resolves conflicts" already decides every one of these
 * rows: master deleted, so the deletion wins by the same rule any other change
 * of master's would; master edited while the slave deleted, so master's edit
 * wins — which is exactly what restoring the record means.
 *
 * <p><b>Both deleted is not a conflict at all</b>, and the master rule must not
 * be consulted for it (D15, CR-4): there is nothing to choose between, and the
 * pair becomes a tombstone by the transition {@code deletions} owns.
 */
class MasterAgainstADeletionTest extends AbstractChangeApplicationPostgresTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String TASK = "task";
    private static final Instant NOON = Instant.parse("2026-09-23T12:00:00Z");

    private final FlowConfigRepository configs = new FlowConfigRepository();
    private final EntityPairRepository pairs = new EntityPairRepository();
    private final DiscardedValueRepository journal = new DiscardedValueRepository(Clock.fixed(NOON, ZoneOffset.UTC));
    private final PairLifecycle lifecycle =
            new PairLifecycle(Clock.fixed(NOON, ZoneOffset.UTC), DeferredOperations.unavailable());
    private final List<RaisedIncident> raised = new ArrayList<>();

    @Test
    @DisplayName("CR-6.1: master's record went and the slave edited — the deletion is carried")
    void aDeletionOnMastersSideWinsOverAnEditOnTheSlaves() {
        Fixture fixture = fixture("B");
        fixture.load("EXT-1");
        String ownId = fixture.counterpartOf("EXT-1");
        UUID pairId = fixture.pairOf("EXT-1").id();
        raised.clear();

        fixture.own.seed(ownId, NOON.plusSeconds(600),
                fixture.ownPayload(ownId, "name", "edited over here"));
        fixture.external.delete("EXT-1");
        fixture.applyFrom(SideLabel.A, ownId);

        assertThat(fixture.own.get(ownId).map(ExternalEntity::deleted).orElse(true))
                .as("carried by the existing path and under its existing conditions (DEL-13,"
                        + " DEL-11): no second flag is introduced for this row of the table")
                .isTrue();
        assertThat(pairs.find(dsl(), pairId)).hasValueSatisfying(pair ->
                assertThat(pair.state()).isEqualTo(PairState.DELETED));
    }

    @Test
    @DisplayName("CR-6.1, CR-8: what the slave held is journalled whole, field by field")
    void theDiscardedRecordIsJournalledFieldByField() {
        Fixture fixture = fixture("B");
        fixture.load("EXT-1");
        String ownId = fixture.counterpartOf("EXT-1");
        UUID pairId = fixture.pairOf("EXT-1").id();

        fixture.own.seed(ownId, NOON.plusSeconds(600),
                fixture.ownPayload(ownId, "name", "edited over here"));
        fixture.external.delete("EXT-1");
        fixture.applyFrom(SideLabel.A, ownId);

        assertThat(DiscardedValueRows.of(dsl(), pairId))
                .as("a row per field even where a whole record is discarded: a row of its own"
                        + " carrying the whole canon would be a second format for one question,"
                        + " and the display would take it apart again anyway (CR-8)")
                .extracting(DiscardedValue::canonField)
                .containsExactlyInAnyOrder("title", "status", "product");
        assertThat(DiscardedValueRows.of(dsl(), pairId))
                .as("this is the one outcome of the rule that nothing undoes (D23), so the"
                        + " journal is the last state of a record that is about to not exist")
                .allSatisfy(row -> assertThat(row.confirmed()).isTrue());
        assertThat(DiscardedValueRows.of(dsl(), pairId))
                .as("and the rows carry a kind of their own, sharing one moment: the journal"
                        + " keeps the record whole, field by field, while the event it makes up"
                        + " is one carried deletion (CR-6, CR-14)")
                .allSatisfy(row -> assertThat(row.kind())
                        .isEqualTo(DiscardedValue.Kind.MASTER_DELETION))
                .extracting(DiscardedValue::at).containsOnly(
                        DiscardedValueRows.of(dsl(), pairId).getFirst().at());
        assertThat(RunbookCounts.deletionsCarried(dsl(), fixture.flowId))
                .as("one event, however wide the record — counted by row, a task of twenty"
                        + " fields would read as twenty times master's word outweighing an edit")
                .isEqualTo(1);
        assertThat(RunbookCounts.resolutionsByField(dsl(), fixture.flowId))
                .as("and it does not enter the by-field count, whose unit is the row: the three"
                        + " fields here were not three ties broken, they are one record"
                        + " destroyed")
                .isEmpty();
    }

    @Test
    @DisplayName("CR-8.2: a deletion the flow cannot carry journals nothing, on this tick or any")
    void aDeletionThatCannotBeCarriedWritesNoJournalRow() {
        // The own system declares no deletion, so the transfer declines before
        // it writes — and the pair stays SYNCED, so the branch is reached again
        // by the next tick inside the overlap window and by every reconciliation
        // pass after it.
        Fixture fixture = fixture("B", false);
        fixture.load("EXT-1");
        String ownId = fixture.counterpartOf("EXT-1");
        UUID pairId = fixture.pairOf("EXT-1").id();

        fixture.own.seed(ownId, NOON.plusSeconds(600),
                fixture.ownPayload(ownId, "name", "edited over here"));
        fixture.external.delete("EXT-1");
        fixture.applyFrom(SideLabel.A, ownId);
        fixture.applyFrom(SideLabel.A, ownId);

        assertThat(fixture.pairOf("EXT-1").state())
                .as("nothing was written to either system, so the surviving record is alive and"
                        + " the pair is where it was (DEL-11.3)")
                .isEqualTo(PairState.SYNCED);
        assertThat(DiscardedValueRows.of(dsl(), pairId))
                .as("a row is the only copy of work that was destroyed; here nothing was"
                        + " destroyed, and written anyway it would be a fresh unconfirmed set"
                        + " per field per tick that `onConflictDoNothing` collapses none of,"
                        + " the moment being part of the address. The journal's having no"
                        + " retention rests on its volume being the number of real conflicts")
                .isEmpty();
    }

    @Test
    @DisplayName("CR-5.2: the slave's record went and master edited — the flow does not declare restore")
    void anEditOnMastersSideAgainstADeletionOnTheSlavesIsResidual() {
        Fixture fixture = fixture("B");
        fixture.load("EXT-1");
        String ownId = fixture.counterpartOf("EXT-1");
        raised.clear();

        fixture.external.seed("EXT-1", NOON.plusSeconds(600), payload("edited over there", "open"));
        fixture.own.delete(ownId);
        fixture.applyFrom(SideLabel.B, "EXT-1");

        assertThat(fixture.pairOf("EXT-1").state())
                .as("neither the deletion nor the edit is carried: re-creating the counterpart"
                        + " by the creation path would give one record two pairs (F13), and"
                        + " accepting the deletion would settle the row for the slave")
                .isEqualTo(PairState.NEEDS_ATTENTION);
        assertThat(raised).singleElement().satisfies(incident -> {
            assertThat(incident.classifier()).isEqualTo(IncidentClassifier.DELETE_CONTESTED);
            assertThat(incident.detail().fields())
                    .as("the reason lives in a classified field, because the text of a detail"
                            + " is hashed into the fingerprint the threshold groups by (OPS-4)")
                    .containsEntry("errorType", "RestoreNotEnabled")
                    .as("the record is named by the row's external-id columns; a number in the"
                            + " detail gives every pair a fingerprint of its own (DEL-7, OPS-4)")
                    .doesNotContainKey("identifier")
                    .doesNotContainKey("message");
        });
        assertThat(DiscardedValueRows.of(dsl(), fixture.pairOf("EXT-1").id())).isEmpty();
    }

    @Test
    @DisplayName("CR-4.1: both sides deleted is agreement, and the master rule is not consulted")
    void bothSidesDeletedIsATombstoneAndNotAConflict() {
        Fixture fixture = fixture("B");
        fixture.load("EXT-1");
        String ownId = fixture.counterpartOf("EXT-1");
        UUID pairId = fixture.pairOf("EXT-1").id();
        raised.clear();

        fixture.own.delete(ownId);
        fixture.external.delete("EXT-1");
        fixture.applyDeletionOf(SideLabel.B, "EXT-1");

        assertThat(pairs.find(dsl(), pairId)).hasValueSatisfying(pair ->
                assertThat(pair.state()).isEqualTo(PairState.DELETED));
        assertThat(DiscardedValueRows.of(dsl(), pairId))
                .as("nothing was discarded, because nothing was chosen between: §6.1 marks this"
                        + " row 'no conflict' and the count of master resolutions must not move")
                .isEmpty();
        assertThat(RunbookCounts.resolutionsByField(dsl(), fixture.flowId)).isEmpty();
        assertThat(raised).isEmpty();
    }

    @Test
    @DisplayName("DEL-7: without a master a contested deletion is still contested, and says so")
    void withoutAMasterAContestedDeletionIsUnchanged() {
        Fixture fixture = fixture(null);
        fixture.load("EXT-1");
        String ownId = fixture.counterpartOf("EXT-1");
        raised.clear();

        fixture.own.seed(ownId, NOON.plusSeconds(600),
                fixture.ownPayload(ownId, "name", "edited over here"));
        fixture.external.delete("EXT-1");
        fixture.applyFrom(SideLabel.A, ownId);

        assertThat(fixture.own.get(ownId).map(ExternalEntity::deleted).orElse(true))
                .as("a deletion that met an edit is never carried on a flow with no master:"
                        + " there is nothing that says whose side wins (DEL-7.2)")
                .isFalse();
        assertThat(raised).singleElement().satisfies(incident -> {
            assertThat(incident.classifier()).isEqualTo(IncidentClassifier.DELETE_CONTESTED);
            assertThat(incident.detail().fields())
                    .as("without a master the reason is what the surviving side did; there is no"
                            + " separate 'no master' value, because with one declared this row is"
                            + " decided by the rule (DEL-7)")
                    .containsEntry("errorType", "SurvivorMoved")
                    .doesNotContainKey("identifier");
        });
    }

    @Test
    @DisplayName("DEL-7.6: contested deletions of one cause share one fingerprint, whichever record they are about")
    void contestedDeletionsOfOneCauseAreOneCause() {
        Fixture fixture = fixture(null);
        fixture.external.seed("EXT-2", NOON, payload("another issue", "open"));
        fixture.load("EXT-1");
        fixture.load("EXT-2");
        String first = fixture.counterpartOf("EXT-1");
        String second = fixture.counterpartOf("EXT-2");
        raised.clear();

        fixture.own.seed(first, NOON.plusSeconds(600), fixture.ownPayload(first, "name", "edited"));
        fixture.own.seed(second, NOON.plusSeconds(600), fixture.ownPayload(second, "name", "edited too"));
        fixture.external.delete("EXT-1");
        fixture.external.delete("EXT-2");
        fixture.applyFrom(SideLabel.A, first);
        fixture.applyFrom(SideLabel.A, second);

        assertThat(raised).hasSize(2)
                .extracting(incident -> incident.detail().fingerprint())
                .as("the threshold counts distinct pairs within a fingerprint (OPS-11); a record's number"
                        + " in the detail gave every pair its own, and the threshold never fired")
                .containsOnly(raised.get(0).detail().fingerprint());
        assertThat(raised).extracting(RaisedIncident::pairId).doesNotHaveDuplicates();
    }

    // --- wiring -----------------------------------------------------------

    /** A transfer that is on for every flow and reports no observed change. */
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

    private Fixture fixture(String masterSide) {
        return fixture(masterSide, true);
    }

    /**
     * @param ownServesDeletion whether the side a deletion would be carried to
     *                          declares one at all — the condition
     *                          {@code carryDeletionTo} reads before attempting
     *                          anything (DEL-11.3)
     */
    private Fixture fixture(String masterSide, boolean ownServesDeletion) {
        UUID flowId = newFlow();
        configs.save(dsl(), flowId, read(FLOW_DOCUMENT.formatted(
                masterSide == null ? "" : "\"master\": {\"side\": \"%s\"},".formatted(masterSide))), 0);
        InMemoryConnector own = InMemoryConnector.builder()
                .capabilities(ConnectorCapabilities.builder()
                        .partialUpdate(PartialUpdateSupport.supported())
                        .supportsIdCursorPagination(true)
                        .supportsDeletion(ownServesDeletion)
                        .build())
                .build();
        InMemoryConnector external = InMemoryConnector.builder().build()
                .seed("EXT-1", NOON, payload("an issue", "open"));
        return new Fixture(flowId, own, external);
    }

    private final class Fixture {

        private final UUID flowId;
        private final InMemoryConnector own;
        private final InMemoryConnector external;
        private final LoadedRecordSink sink;
        private final ChangeApplication applier;

        Fixture(UUID flowId, InMemoryConnector own, InMemoryConnector external) {
            this.flowId = flowId;
            this.own = own;
            this.external = external;
            Connectors connectors = Connectors.of(Map.of("own-system", own, "jira", external));
            this.sink = new LoadMatcher(configs, lifecycle, pairs,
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
                    new PendingOperations(), new StandingTransfer(),
                    org.tasksyncronizer.core.attachments.AttachmentIntake.none(),
                    new MasterTieBreak(journal), Clock.fixed(NOON, ZoneOffset.UTC));
        }

        void load(String externalId) {
            sink.accept(new LoadedRecord(flowId, TASK, SideLabel.B,
                    external.get(externalId).orElseThrow()), dsl());
            raised.clear();
        }

        void applyFrom(SideLabel side, String id) {
            InMemoryConnector source = side == SideLabel.A ? own : external;
            applier.apply(new LoadedRecord(flowId, TASK, side, source.get(id).orElseThrow()),
                    ConfiguredSelection.of(configs.find(dsl(), flowId).orElseThrow(), TASK),
                    dsl());
        }

        /** What reconciliation hands the applier: an identifier and an absence. */
        void applyDeletionOf(SideLabel side, String id) {
            applier.apply(
                    new LoadedRecord(flowId, TASK, side,
                            new ExternalEntity(id, NOON.plusSeconds(600), true,
                                    MAPPER.createObjectNode())),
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

    private static JsonNode payload(String summary, String state) {
        return read("""
                {"summary": "%s", "state": "%s", "component": "core"}"""
                .formatted(summary, state));
    }

    private static final String FLOW_DOCUMENT = """
            {"sides": {"A": {"connector": "own-system", "own": true},
                       "B": {"connector": "jira"}},
             %s
             "selections": {"task": {"mappings": {
                "A": {"canonFields": {"title": {"kind": "scalar"},
                                      "status": {"kind": "scalar"},
                                      "product": {"kind": "scalar"}},
                      "read": {"title": [{"nativeField": "name", "expression": "name"}],
                               "status": [{"nativeField": "phase", "expression": "phase"}],
                               "product": [{"nativeField": "module", "expression": "module"}]},
                      "write": {"title": [{"nativeField": "name", "expression": "$"}],
                                "status": [{"nativeField": "phase", "expression": "$"}],
                                "product": [{"nativeField": "module", "expression": "$"}]}},
                "B": {"canonFields": {"title": {"kind": "scalar"},
                                      "status": {"kind": "scalar"},
                                      "product": {"kind": "scalar"}},
                      "read": {"title": [{"nativeField": "summary", "expression": "summary"}],
                               "status": [{"nativeField": "state", "expression": "state"}],
                               "product": [{"nativeField": "component", "expression": "component"}]},
                      "write": {"title": [{"nativeField": "summary", "expression": "$"}],
                                "status": [{"nativeField": "state", "expression": "$"}],
                                "product": [{"nativeField": "component", "expression": "$"}]}}}}}}""";

    private static JsonNode read(String json) {
        try {
            return MAPPER.readTree(json);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
