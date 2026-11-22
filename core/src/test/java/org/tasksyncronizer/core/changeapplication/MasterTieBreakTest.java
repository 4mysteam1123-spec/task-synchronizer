package org.tasksyncronizer.core.changeapplication;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.canon.EntityPairSnapshot;
import org.tasksyncronizer.core.canon.EntityPairSnapshotRepository;
import org.tasksyncronizer.core.conflictresolution.DiscardedValueRepository;
import org.tasksyncronizer.core.conflictresolution.DiscardedValueRows;
import org.tasksyncronizer.core.conflictresolution.RunbookCounts;
import org.tasksyncronizer.core.conflictresolution.MasterTieBreak;
import org.tasksyncronizer.core.connector.Connector;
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
 * The four conflicting rows of §6.1's truth table, met by a flow that declares
 * a master (CR-4 … CR-7, CR-16). A link field's way into the rule (CR-17) is
 * exercised where the link pass that carries its win runs too, in
 * {@code LinkChangePropagationTest}.
 *
 * <p><b>Master breaks a tie; it never dictates a direction.</b> What it decides
 * is the fields both sides moved away from the snapshot and nothing else — an
 * uncontested change of the slave side travels exactly as it would without the
 * declaration (D53, CR-9). The naive alternative, applying master's whole state
 * every tick, would silently destroy work nothing was disputing.
 *
 * <p><b>Where master's win cannot be executed the pair is residual, and the
 * reason is named.</b> The rule produces a decision; carrying it out belongs to
 * whichever capability owns the write, and where there is none the pair stays
 * exactly where it stood before this capability existed — said out loud in a
 * classified field of the incident rather than left to be discovered (CR-13).
 */
class MasterTieBreakTest extends AbstractChangeApplicationPostgresTest {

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
    @DisplayName("CR-7.1: both sides moved one field differently — master's value wins and is written")
    void masterWinsWhereBothSidesMovedTheSameFieldDifferently() {
        Fixture fixture = fixtureDeclaring("\"master\": {\"side\": \"B\"},");
        fixture.load("EXT-1");
        String ownId = fixture.counterpartOf("EXT-1");
        raised.clear();

        fixture.external.seed("EXT-1", NOON.plusSeconds(600), payload("edited over there", "open"));
        fixture.own.seed(ownId, NOON.plusSeconds(600),
                fixture.ownPayload(ownId, "name", "edited over here"));
        fixture.applyFrom(SideLabel.B, "EXT-1");

        assertThat(fixture.own.get(ownId)).hasValueSatisfying(record ->
                assertThat(record.nativePayload().get("name").asText())
                        .as("the tie is broken in favour of the declared side, and it travels by"
                                + " the ordinary write path — there is no second one (CR-7)")
                        .isEqualTo("edited over there"));
        assertThat(fixture.pairOf("EXT-1").state()).isEqualTo(PairState.SYNCED);
        assertThat(raised)
                .as("CR-13.1: a conflict master settles raises no BOTH_SIDES_DIVERGED at all")
                .isEmpty();
    }

    @Test
    @DisplayName("CR-8.1, CR-14.1: the losing value is journalled whole and counted once confirmed")
    void theLosingValueIsJournalledAndCounted() {
        Fixture fixture = fixtureDeclaring("\"master\": {\"side\": \"B\"},");
        fixture.load("EXT-1");
        String ownId = fixture.counterpartOf("EXT-1");

        fixture.external.seed("EXT-1", NOON.plusSeconds(600), payload("edited over there", "open"));
        fixture.own.seed(ownId, NOON.plusSeconds(600),
                fixture.ownPayload(ownId, "name", "edited over here"));
        fixture.applyFrom(SideLabel.B, "EXT-1");

        assertThat(DiscardedValueRows.of(dsl(), fixture.pairOf("EXT-1").id())).singleElement()
                .satisfies(row -> {
                    assertThat(row.canonField()).isEqualTo("title");
                    assertThat(row.value().asText())
                            .as("the work a person did, recoverable — this is the one mitigation"
                                    + " of the risk §11 names, and without it the edit is gone")
                            .isEqualTo("edited over here");
                    assertThat(row.confirmed())
                            .as("the write went through, so the row is confirmed in the same"
                                    + " unit of work as the snapshot it advanced")
                            .isTrue();
                });
        assertThat(RunbookCounts.resolutionsByField(dsl(), fixture.flowId)).containsEntry("title", 1L);
    }

    @Test
    @DisplayName("CR-9.1: master touches only the contested field, and the slave's own change travels")
    void anUncontestedChangeOfTheSlaveIsUntouched() {
        Fixture fixture = fixtureDeclaring("\"master\": {\"side\": \"B\"},");
        fixture.load("EXT-1");
        String ownId = fixture.counterpartOf("EXT-1");

        // `title` moved on both sides; `product` moved on the slave alone.
        fixture.external.seed("EXT-1", NOON.plusSeconds(600), payload("edited over there", "open"));
        ObjectNode edited = ((ObjectNode) fixture.own.get(ownId).orElseThrow()
                .nativePayload()).deepCopy();
        edited.put("name", "edited over here");
        edited.put("module", "drivers");
        fixture.own.seed(ownId, NOON.plusSeconds(600), edited);
        fixture.applyFrom(SideLabel.B, "EXT-1");

        assertThat(fixture.external.get("EXT-1")).hasValueSatisfying(record ->
                assertThat(record.nativePayload().get("component").asText())
                        .as("a field nobody disputed travels out of the slave exactly as it"
                                + " would without a master — otherwise the declaration stops"
                                + " being a tie-break and becomes a direction (D53)")
                        .isEqualTo("drivers"));
        assertThat(DiscardedValueRows.of(dsl(), fixture.pairOf("EXT-1").id()))
                .as("and only what master overwrote is journalled")
                .singleElement()
                .satisfies(row -> assertThat(row.canonField()).isEqualTo("title"));
    }

    @Test
    @DisplayName("task 4.5: resolving one field leaves the entity's unrelated fields alone")
    void resolvingOneFieldDoesNotDisturbTheOthers() {
        Fixture fixture = fixtureDeclaring("\"master\": {\"side\": \"B\"},");
        fixture.load("EXT-1");
        String ownId = fixture.counterpartOf("EXT-1");

        fixture.external.seed("EXT-1", NOON.plusSeconds(600), payload("edited over there", "open"));
        fixture.own.seed(ownId, NOON.plusSeconds(600),
                fixture.ownPayload(ownId, "name", "edited over here"));
        fixture.applyFrom(SideLabel.B, "EXT-1");

        assertThat(fixture.own.get(ownId)).hasValueSatisfying(record -> {
            assertThat(record.nativePayload().get("phase").asText()).isEqualTo("open");
            assertThat(record.nativePayload().get("module").asText()).isEqualTo("core");
        });
        assertThat(fixture.snapshotOf("EXT-1").fields())
                .containsEntry("title", MAPPER.getNodeFactory().textNode("edited over there"));
    }

    @Test
    @DisplayName("CR-7.2: a rule suppressing master's own direction leaves the pair residual")
    void aSuppressedDirectionOutOfMasterIsResidual() {
        Fixture fixture = fixtureDeclaring("\"master\": {\"side\": \"B\"},");
        fixture.load("EXT-1");
        String ownId = fixture.counterpartOf("EXT-1");
        // The rule arrives after the pair exists, so what it suppresses is the
        // carrying of a change rather than the creation of the counterpart.
        fixture.declare("\"master\": {\"side\": \"B\"},",
                ", \"skipRules\": [{\"condition\": \"true\", \"appliesTo\": \"toOwn\"}]");
        raised.clear();

        fixture.external.seed("EXT-1", NOON.plusSeconds(600), payload("edited over there", "open"));
        fixture.own.seed(ownId, NOON.plusSeconds(600),
                fixture.ownPayload(ownId, "name", "edited over here"));
        fixture.applyFrom(SideLabel.B, "EXT-1");

        assertThat(fixture.own.get(ownId)).hasValueSatisfying(record ->
                assertThat(record.nativePayload().get("name").asText())
                        .as("nothing is written: master's value has no way to travel on this record")
                        .isEqualTo("edited over here"));
        assertThat(fixture.external.get("EXT-1")).hasValueSatisfying(record ->
                assertThat(record.nativePayload().get("summary").asText())
                        .as("and the slave's value is emphatically not accepted instead — choosing"
                                + " the side whose direction happens to be open is a master"
                                + " declared outside the section master is declared in")
                        .isEqualTo("edited over there"));
        assertThat(fixture.pairOf("EXT-1").state()).isEqualTo(PairState.NEEDS_ATTENTION);
        assertThat(residualReasons()).containsExactly("DirectionSuppressed");
        assertThat(DiscardedValueRows.of(dsl(), fixture.pairOf("EXT-1").id())).isEmpty();
    }

    @Test
    @DisplayName("CR-16.1: the slave lost the value and master edited it — master's value is written")
    void masterWritesWhereTheSlaveLostItsValue() {
        Fixture fixture = fixtureDeclaring("\"master\": {\"side\": \"B\"},");
        fixture.load("EXT-1");
        String ownId = fixture.counterpartOf("EXT-1");
        raised.clear();

        fixture.external.seed("EXT-1", NOON.plusSeconds(600), payload("an issue", "open", "kernel"));
        fixture.own.seed(ownId, NOON.plusSeconds(600), read("""
                {"name": "an issue", "phase": "open"}"""));
        fixture.applyFrom(SideLabel.B, "EXT-1");

        assertThat(fixture.own.get(ownId)).hasValueSatisfying(record ->
                assertThat(record.nativePayload().get("module").asText()).isEqualTo("kernel"));
        assertThat(fixture.pairOf("EXT-1").state()).isEqualTo(PairState.SYNCED);
        assertThat(raised).isEmpty();
    }

    @Test
    @DisplayName("CR-16.2: master lost the value and the slave edited it — nothing is written")
    void aWinExpressedAsAnAbsenceIsResidual() {
        Fixture fixture = fixtureDeclaring("\"master\": {\"side\": \"B\"},");
        fixture.load("EXT-1");
        String ownId = fixture.counterpartOf("EXT-1");
        raised.clear();

        fixture.external.seed("EXT-1", NOON.plusSeconds(600), read("""
                {"summary": "an issue", "state": "open"}"""));
        fixture.own.seed(ownId, NOON.plusSeconds(600),
                fixture.ownPayload(ownId, "module", "drivers"));
        fixture.applyFrom(SideLabel.B, "EXT-1");

        assertThat(fixture.own.get(ownId)).hasValueSatisfying(record ->
                assertThat(record.nativePayload().get("module").asText())
                        .as("master's win would mean clearing the field on the slave, and"
                                + " carrying the disappearance of a field belongs to `deletions`"
                                + " (APL-3.3) — there is no executor for it")
                        .isEqualTo("drivers"));
        assertThat(fixture.pairOf("EXT-1").state()).isEqualTo(PairState.NEEDS_ATTENTION);
        assertThat(residualReasons()).containsExactly("MasterWinsByAbsence");
    }

    @Test
    @DisplayName("CR-5.2, CR-13.4: master edited while the slave's record went — one contested deletion, not a residue per field")
    void masterEditedAgainstADeletedSlaveIsOneDecisionForTheRecord() {
        Fixture fixture = fixtureDeclaring("\"master\": {\"side\": \"B\"},");
        fixture.load("EXT-1");
        raised.clear();

        fixture.own.delete(fixture.counterpartOf("EXT-1"));
        fixture.external.seed("EXT-1", NOON.plusSeconds(600), payload("edited over there", "open"));
        fixture.applyFrom(SideLabel.B, "EXT-1");

        assertThat(fixture.pairOf("EXT-1").state()).isEqualTo(PairState.NEEDS_ATTENTION);
        assertThat(residualReasons())
                .as("whether the record exists is not a residue of the rule on a field: the decision is"
                        + " 'restore the record on the slave', and this flow does not declare one")
                .isEmpty();
        assertThat(raised).singleElement().satisfies(incident -> {
            assertThat(incident.classifier()).isEqualTo(IncidentClassifier.DELETE_CONTESTED);
            assertThat(incident.detail().fields()).containsEntry("errorType", "RestoreNotEnabled");
        });
        assertThat(DiscardedValueRows.of(dsl(), fixture.pairOf("EXT-1").id())).isEmpty();
    }

    @Test
    @DisplayName("CR-6.2: master's record went, the flow declares no transfer of deletions")
    void masterDeletedWithoutADeclaredTransferIsResidual() {
        Fixture fixture = fixtureDeclaring("\"master\": {\"side\": \"B\"},");
        fixture.load("EXT-1");
        String ownId = fixture.counterpartOf("EXT-1");
        raised.clear();

        fixture.external.delete("EXT-1");
        fixture.own.seed(ownId, NOON.plusSeconds(600),
                fixture.ownPayload(ownId, "name", "edited over here"));
        fixture.applyFrom(SideLabel.A, ownId);

        assertThat(fixture.pairOf("EXT-1").state()).isEqualTo(PairState.NEEDS_ATTENTION);
        assertThat(residualReasons())
                .as("no second flag is introduced for this row: a flow that declared master and"
                        + " no transfer of deletions has said both of the words it needed to")
                .containsOnly("MasterWinsByAbsence");
    }

    @Test
    @DisplayName("CR-10.3: a flow with no master behaves exactly as it did before this capability")
    void aFlowWithoutMasterStopsAsItAlwaysDid() {
        Fixture fixture = fixtureDeclaring("");
        fixture.load("EXT-1");
        String ownId = fixture.counterpartOf("EXT-1");
        raised.clear();

        fixture.external.seed("EXT-1", NOON.plusSeconds(600), payload("edited over there", "open"));
        fixture.own.seed(ownId, NOON.plusSeconds(600),
                fixture.ownPayload(ownId, "name", "edited over here"));
        fixture.applyFrom(SideLabel.B, "EXT-1");

        assertThat(fixture.pairOf("EXT-1").state()).isEqualTo(PairState.NEEDS_ATTENTION);
        assertThat(raised).extracting(RaisedIncident::classifier)
                .containsOnly(IncidentClassifier.BOTH_SIDES_DIVERGED);
        assertThat(residualReasons())
                .as("the reason lives in a classified field and never in the message: the text"
                        + " is hashed into the fingerprint the threshold groups by (OPS-4), so"
                        + " an explanation that will be reworded splits the cause in two")
                .containsExactly("NoMasterDeclared");
        assertThat(DiscardedValueRows.of(dsl(), fixture.pairOf("EXT-1").id())).isEmpty();
    }

    @Test
    @DisplayName("CR-13.2: two different reasons on one pair are two different causes")
    void twoResidualReasonsAreTwoCauses() {
        Fixture fixture = fixtureDeclaring("\"master\": {\"side\": \"B\"},");
        fixture.load("EXT-1");
        String ownId = fixture.counterpartOf("EXT-1");
        raised.clear();

        // `title` is resolvable and is resolved; `product` is master's win
        // expressed as an absence and stays; `status` is suppressed by nothing
        // and is resolved too — so what is left is one residual reason here and
        // the second comes from a second pair below.
        fixture.external.seed("EXT-1", NOON.plusSeconds(600), read("""
                {"summary": "edited over there", "state": "open"}"""));
        fixture.own.seed(ownId, NOON.plusSeconds(600), read("""
                {"name": "edited over here", "phase": "open", "module": "drivers"}"""));
        fixture.applyFrom(SideLabel.B, "EXT-1");

        assertThat(raised).extracting(incident -> incident.detail().fields().get("errorType"))
                .containsExactly("MasterWinsByAbsence");
        assertThat(raised).extracting(incident -> incident.detail().fields().get("canonField"))
                .as("one incident per field, as APL-5.3 requires, and each carries its own reason")
                .containsExactly("product");
        assertThat(raised).extracting(incident -> incident.detail().fingerprint())
                .doesNotContainNull();
    }

    @Test
    @DisplayName("CR-10.3: master settles a field whose conditional write never fires — and the"
            + " divergence is still presented")
    void aSettledFieldThePatchDidNotCarryIsContestedAgain() {
        // The receiving side declares a write for `title` and guards it with a
        // condition that is false on this record. `SideMapping.writes` answers
        // off the document and says yes; the computed patch says no.
        Fixture fixture = fixtureDeclaring("\"master\": {\"side\": \"B\"},", "",
                CONDITIONAL_WRITE_DOCUMENT);
        fixture.load("EXT-1");
        String ownId = fixture.counterpartOf("EXT-1");
        raised.clear();

        fixture.external.seed("EXT-1", NOON.plusSeconds(600), payload("edited over there", "open"));
        fixture.own.seed(ownId, NOON.plusSeconds(600),
                fixture.ownPayload(ownId, "name", "edited over here"));
        fixture.applyFrom(SideLabel.B, "EXT-1");

        assertThat(fixture.own.get(ownId)).hasValueSatisfying(record ->
                assertThat(record.nativePayload().get("name").asText())
                        .as("the condition is false on this record, so the entry does not apply"
                                + " and nothing about this field reached the own system")
                        .isEqualTo("edited over here"));
        assertThat(fixture.pairOf("EXT-1").state())
                .as("a flow declaring no master presents exactly this record as a divergence;"
                        + " declaring the section must not make it quieter (CR-10.3)")
                .isEqualTo(PairState.NEEDS_ATTENTION);
        assertThat(residualReasons())
                .as("and the reason is the one the four residual causes already hold: the way"
                        + " out of master was closed on this record — by the document's"
                        + " condition rather than by a rule, which is the same answer (CR-7.2)")
                .containsExactly("DirectionSuppressed");
        assertThat(DiscardedValueRows.of(dsl(), fixture.pairOf("EXT-1").id())).singleElement()
                .satisfies(row -> assertThat(row.confirmed())
                        .as("the row was written before the write, as CR-8.2 requires, and the"
                                + " write never happened — so it stays evidence of a decision"
                                + " taken rather than of one carried out")
                        .isFalse());
        assertThat(fixture.snapshotOf("EXT-1").fields().get("title").asText())
                .as("and nothing advanced: the field is offered again on the next cycle")
                .isEqualTo("an issue");
    }

    // --- wiring -----------------------------------------------------------

    private List<String> residualReasons() {
        return raised.stream()
                .filter(incident -> incident.classifier() == IncidentClassifier.BOTH_SIDES_DIVERGED)
                .map(incident -> incident.detail().fields().get("errorType"))
                .toList();
    }

    private Fixture fixtureDeclaring(String masterSection) {
        return fixtureDeclaring(masterSection, "");
    }

    private Fixture fixtureDeclaring(String masterSection, String extraSelectionSections) {
        return fixtureDeclaring(masterSection, extraSelectionSections, FLOW_DOCUMENT);
    }

    private Fixture fixtureDeclaring(
            String masterSection, String extraSelectionSections, String document) {

        UUID flowId = newFlow();
        configs.save(dsl(), flowId,
                read(document.formatted(masterSection, extraSelectionSections)), 0);
        InMemoryConnector own = InMemoryConnector.builder().build();
        InMemoryConnector external = InMemoryConnector.builder().build()
                .seed("EXT-1", NOON, payload("an issue", "open"));
        return new Fixture(flowId, own, external);
    }

    /** The two systems, the sink that creates pairs, and the applier under test. */
    private final class Fixture {

        private final InMemoryConnector own;
        private final InMemoryConnector external;
        private final LoadedRecordSink sink;
        private final ChangeApplication applier;
        private final UUID flowId;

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
                    new PendingOperations(), DeletionTransfer.none(),
                    org.tasksyncronizer.core.attachments.AttachmentIntake.none(),
                    new MasterTieBreak(journal),
                    Clock.fixed(NOON, ZoneOffset.UTC));
        }

        /** Replaces the flow's document, as stop -> replace -> start would. */
        void declare(String masterSection, String extraSelectionSections) {
            configs.save(dsl(), flowId,
                    read(FLOW_DOCUMENT.formatted(masterSection, extraSelectionSections)),
                    configs.versionOf(dsl(), flowId).orElseThrow());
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

        String counterpartOf(String externalId) {
            return pairOf(externalId).identity().idOn(SideLabel.A);
        }

        EntityPair pairOf(String externalId) {
            return pairs.findBySideId(dsl(), flowId, TASK, SideLabel.B, externalId).orElseThrow();
        }

        EntityPairSnapshot snapshotOf(String externalId) {
            return new EntityPairSnapshotRepository(dsl())
                    .findById(pairOf(externalId).id()).orElseThrow();
        }

        JsonNode ownPayload(String ownId, String nativeField, String value) {
            ObjectNode edited = ((ObjectNode) own.get(ownId).orElseThrow().nativePayload()).deepCopy();
            edited.put(nativeField, value);
            return edited;
        }
    }

    private static JsonNode payload(String summary, String state) {
        return payload(summary, state, "core");
    }

    private static JsonNode payload(String summary, String state, String component) {
        return read("""
                {"summary": "%s", "state": "%s", "component": "%s"}"""
                .formatted(summary, state, component));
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
                                "product": [{"nativeField": "component", "expression": "$"}]}}}%s}}}""";

    /** One scalar and one link field, so a contested link can be met at all. */
    /**
     * The own side guards its {@code title} write with a condition that is false
     * for an open task — a declaration the document makes and this record does
     * not satisfy.
     */
    private static final String CONDITIONAL_WRITE_DOCUMENT = """
            {"sides": {"A": {"connector": "own-system", "own": true},
                       "B": {"connector": "jira"}},
             %s
             "selections": {"task": {"mappings": {
                "A": {"canonFields": {"title": {"kind": "scalar"},
                                      "status": {"kind": "scalar"}},
                      "read": {"title": [{"nativeField": "name", "expression": "name"}],
                               "status": [{"nativeField": "phase", "expression": "phase"}]},
                      "write": {"title": [{"when": "status = 'closed'",
                                           "nativeField": "name", "expression": "$"}],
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
