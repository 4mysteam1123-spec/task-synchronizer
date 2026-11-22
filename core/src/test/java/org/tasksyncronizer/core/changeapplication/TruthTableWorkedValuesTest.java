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
import org.tasksyncronizer.core.connector.ExternalEntity;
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
 * The four conflicting rows of §6.1, run with the worked values
 * {@code docs/sync-platform-mapping-examples.md} §9 puts through them.
 *
 * <p><b>Why a second pass over rows other tests already cover.</b> Two things
 * neither of them proves. The first is that the rule is not written to a side:
 * every other test here declares side {@code B} master, because that is the
 * shape of the flows in this repository — this one declares side {@code A}, as
 * §9 does ({@code master = Own Tracker}), and a rule that had quietly baked in
 * "the external side wins" would pass everywhere else and fail here. The
 * second is the values themselves: §9 is where the truth table was checked
 * against concrete field contents when it was written, and a transcription that
 * lost a row would show up as a row of §9 nothing here exercises.
 *
 * <p>§9.4 is in the table as a <em>contrast</em> and is exercised as one: a
 * multi-valued link never reaches this rule at all, so the pair is residual for
 * that reason and no count moves (D107, CR-17).
 */
class TruthTableWorkedValuesTest extends AbstractChangeApplicationPostgresTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String TASK = "task";
    private static final Instant NOON = Instant.parse("2026-09-23T12:00:00Z");

    /** §9.1's three values, as that section writes them. */
    private static final String SNAPSHOT_TITLE = "Fix date parser bug";
    private static final String MASTER_TITLE = "Fix date parser bug (urgent)";
    private static final String SLAVE_TITLE = "Fix date-parser crash";

    private final FlowConfigRepository configs = new FlowConfigRepository();
    private final EntityPairRepository pairs = new EntityPairRepository();
    private final DiscardedValueRepository journal = new DiscardedValueRepository(Clock.fixed(NOON, ZoneOffset.UTC));
    private final PairLifecycle lifecycle =
            new PairLifecycle(Clock.fixed(NOON, ZoneOffset.UTC), DeferredOperations.unavailable());
    private final List<RaisedIncident> raised = new ArrayList<>();

    @Test
    @DisplayName("§9.1: an ordinary scalar conflict — master's value is applied, the other is kept whole")
    void anOrdinaryScalarConflictGoesToMaster() {
        Fixture fixture = fixture(false);
        fixture.load("EXT-1");
        String ownId = fixture.counterpartOf("EXT-1");
        raised.clear();

        // Own Tracker is side A and is master here; Externo is side B.
        fixture.own.seed(ownId, NOON.plusSeconds(600), fixture.ownPayload(ownId, MASTER_TITLE));
        fixture.external.seed("EXT-1", NOON.plusSeconds(600), payload(SLAVE_TITLE, "in_progress"));
        fixture.applyFrom(SideLabel.A, ownId);

        assertThat(fixture.external.get("EXT-1")).hasValueSatisfying(record ->
                assertThat(record.nativePayload().get("summary").asText()).isEqualTo(MASTER_TITLE));
        assertThat(DiscardedValueRows.of(dsl(), fixture.pairOf("EXT-1").id())).singleElement()
                .satisfies(row -> {
                    assertThat(row.canonField()).isEqualTo("title");
                    assertThat(row.value().asText())
                            .as("discarded whole, and recoverable — §9.1 says so in as many words")
                            .isEqualTo(SLAVE_TITLE);
                });
        assertThat(RunbookCounts.resolutionsByField(dsl(), fixture.flowId)).containsEntry("title", 1L);
        assertThat(raised).isEmpty();
    }

    @Test
    @DisplayName("§9.2: master's record is deleted while the slave edits status — the deletion wins")
    void aDeletionOnMastersSideBeatsAnEdit() {
        Fixture fixture = fixture(true);
        fixture.load("EXT-1");
        String ownId = fixture.counterpartOf("EXT-1");
        UUID pairId = fixture.pairOf("EXT-1").id();
        raised.clear();

        fixture.external.seed("EXT-1", NOON.plusSeconds(600), payload(SNAPSHOT_TITLE, "done"));
        fixture.own.delete(ownId);
        fixture.applyFrom(SideLabel.B, "EXT-1");

        assertThat(fixture.external.get("EXT-1").map(ExternalEntity::deleted).orElse(true))
                .as("it is not 'a deletion always wins' as a strategy of its own — the withdrawn"
                        + " D21/D54 — but the same master rule applied to an absence")
                .isTrue();
        assertThat(pairs.find(dsl(), pairId)).hasValueSatisfying(pair ->
                assertThat(pair.state()).isEqualTo(PairState.DELETED));
        assertThat(DiscardedValueRows.of(dsl(), pairId))
                .extracting(DiscardedValue::canonField)
                .as("what the slave held, kept field by field — including the `status = done`"
                        + " §9.2 names, which is the last account of a record about to be gone")
                .contains("status");
    }

    @Test
    @DisplayName("§9.3: master edits while the slave deletes — a restore, which a flow not declaring one does not get")
    void anEditOnMastersSideAgainstADeletionWantsARestore() {
        Fixture fixture = fixture(true);
        fixture.load("EXT-1");
        String ownId = fixture.counterpartOf("EXT-1");
        raised.clear();

        fixture.own.seed(ownId, NOON.plusSeconds(600),
                fixture.ownPayload(ownId, "Fix date parser bug (v2)"));
        fixture.external.delete("EXT-1");
        fixture.applyFrom(SideLabel.A, ownId);

        assertThat(fixture.pairOf("EXT-1").state())
                .as("§9.3: master wins in the sense of the table, but because it edited rather"
                        + " than deleted the win *is* a restore — and a flow that does not declare"
                        + " `restore` gets none: the pair waits (RST-2.3, D77)")
                .isEqualTo(PairState.NEEDS_ATTENTION);
        assertThat(raised).singleElement().satisfies(incident -> assertThat(
                incident.detail().fields()).containsEntry("errorType", "RestoreNotEnabled"));
        assertThat(RunbookCounts.resolutionsByField(dsl(), fixture.flowId))
                .as("nothing was discarded, so nothing is counted")
                .isEmpty();
    }

    @Test
    @DisplayName("§6.1 row 6: both sides deleted is agreement — a tombstone, and no resolution")
    void bothSidesDeletedIsNotAConflict() {
        Fixture fixture = fixture(true);
        fixture.load("EXT-1");
        String ownId = fixture.counterpartOf("EXT-1");
        UUID pairId = fixture.pairOf("EXT-1").id();
        raised.clear();

        fixture.own.delete(ownId);
        fixture.external.delete("EXT-1");
        fixture.applyFrom(SideLabel.A, ownId);

        assertThat(pairs.find(dsl(), pairId)).hasValueSatisfying(pair ->
                assertThat(pair.state()).isEqualTo(PairState.DELETED));
        assertThat(DiscardedValueRows.of(dsl(), pairId)).isEmpty();
        assertThat(raised).isEmpty();
    }

    @Test
    @DisplayName("§9.4: the contrast — a multi-valued link is not in this table at all")
    void aMultiValuedLinkIsNotAConflictOfThisTable() {
        Fixture fixture = fixture(false, LINK_DOCUMENT);
        fixture.external.seed("EXT-50", NOON, payload("a related task", "open"));
        fixture.external.seed("EXT-51", NOON, payload("another related task", "open"));
        fixture.load("EXT-50");
        fixture.load("EXT-51");
        fixture.load("EXT-1");
        String ownId = fixture.counterpartOf("EXT-1");
        raised.clear();

        // Each side adds a different element to the set, as §9.4 has them do.
        fixture.own.seed(ownId, NOON.plusSeconds(600), read("""
                {"name": "%s", "phase": "open", "related": ["%s"]}"""
                .formatted(SNAPSHOT_TITLE, fixture.counterpartOf("EXT-50"))));
        fixture.external.seed("EXT-1", NOON.plusSeconds(600), read("""
                {"summary": "%s", "state": "open", "related": ["EXT-51"]}"""
                .formatted(SNAPSHOT_TITLE)));
        fixture.applyFrom(SideLabel.A, ownId);

        assertThat(RunbookCounts.resolutionsByField(dsl(), fixture.flowId))
                .as("§9.4 exists to show why D107 takes multi-valued links out of this table:"
                        + " without that, every parallel addition of a tag would be a conflict"
                        + " needing a master that nothing about it requires")
                .isEmpty();
        assertThat(raised)
                .filteredOn(incident -> incident.classifier() == IncidentClassifier.BOTH_SIDES_DIVERGED)
                .as("parallel additions to a many-link set are merged elementwise, not presented"
                        + " as a divergence (LINK-15, CR-17.1)")
                .isEmpty();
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

    private Fixture fixture(boolean carriesDeletions) {
        return fixture(carriesDeletions, FLOW_DOCUMENT);
    }

    private Fixture fixture(boolean carriesDeletions, String document) {
        UUID flowId = newFlow();
        configs.save(dsl(), flowId, read(document), 0);
        InMemoryConnector own = InMemoryConnector.builder().build();
        InMemoryConnector external = InMemoryConnector.builder().build()
                .seed("EXT-1", NOON, payload(SNAPSHOT_TITLE, "in_progress"));
        return new Fixture(flowId, own, external,
                carriesDeletions ? new StandingTransfer() : DeletionTransfer.none());
    }

    private final class Fixture {

        private final UUID flowId;
        private final InMemoryConnector own;
        private final InMemoryConnector external;
        private final LoadedRecordSink sink;
        private final ChangeApplication applier;

        Fixture(UUID flowId, InMemoryConnector own, InMemoryConnector external,
                DeletionTransfer deletions) {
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
                    new PendingOperations(), deletions,
                    org.tasksyncronizer.core.attachments.AttachmentIntake.none(),
                    new MasterTieBreak(journal), Clock.fixed(NOON, ZoneOffset.UTC));
        }

        void load(String externalId) {
            sink.accept(new LoadedRecord(flowId, TASK, SideLabel.B,
                    external.get(externalId).orElseThrow()), dsl());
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

        JsonNode ownPayload(String ownId, String title) {
            ObjectNode edited = ((ObjectNode) own.get(ownId).orElseThrow().nativePayload()).deepCopy();
            edited.put("name", title);
            return edited;
        }
    }

    private static JsonNode payload(String summary, String state) {
        return read("""
                {"summary": "%s", "state": "%s"}""".formatted(summary, state));
    }

    /** Own Tracker is side A and is master, exactly as §9 sets it up. */
    private static final String FLOW_DOCUMENT = """
            {"sides": {"A": {"connector": "own-system", "own": true},
                       "B": {"connector": "jira"}},
             "master": {"side": "A"},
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
                                "status": [{"nativeField": "state", "expression": "$"}]}}}}}}""";

    /** The same, with §9.4's multi-valued link beside the two scalars. */
    private static final String LINK_DOCUMENT = """
            {"sides": {"A": {"connector": "own-system", "own": true},
                       "B": {"connector": "jira"}},
             "master": {"side": "A"},
             "selections": {"task": {"mappings": {
                "A": {"canonFields": {"title": {"kind": "scalar"},
                                      "status": {"kind": "scalar"},
                                      "related": {"kind": "link", "cardinality": "many"}},
                      "read": {"title": [{"nativeField": "name", "expression": "name"}],
                               "status": [{"nativeField": "phase", "expression": "phase"}],
                               "related": [{"nativeField": "related", "expression": "related"}]},
                      "write": {"title": [{"nativeField": "name", "expression": "$"}],
                                "status": [{"nativeField": "phase", "expression": "$"}],
                                "related": [{"nativeField": "related", "expression": "$"}]}},
                "B": {"canonFields": {"title": {"kind": "scalar"},
                                      "status": {"kind": "scalar"},
                                      "related": {"kind": "link", "cardinality": "many"}},
                      "read": {"title": [{"nativeField": "summary", "expression": "summary"}],
                               "status": [{"nativeField": "state", "expression": "state"}],
                               "related": [{"nativeField": "related", "expression": "related"}]},
                      "write": {"title": [{"nativeField": "summary", "expression": "$"}],
                                "status": [{"nativeField": "state", "expression": "$"}],
                                "related": [{"nativeField": "related", "expression": "$"}]}}}}}}""";

    private static JsonNode read(String json) {
        try {
            return MAPPER.readTree(json);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
