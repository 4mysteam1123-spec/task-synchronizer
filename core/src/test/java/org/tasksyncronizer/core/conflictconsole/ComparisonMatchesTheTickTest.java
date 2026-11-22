package org.tasksyncronizer.core.conflictconsole;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.jooq.DSLContext;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.canon.EntityPairSnapshotRepository;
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
import org.tasksyncronizer.core.initialload.LoadedRecordSink;
import org.tasksyncronizer.core.initialload.RevisionReplayProgressRepository;
import org.tasksyncronizer.core.links.LinkAttachmentRepository;
import org.tasksyncronizer.core.links.LinkResolver;
import org.tasksyncronizer.core.links.PendingOperations;
import org.tasksyncronizer.core.mapping.CrossFlowValueSource;
import org.tasksyncronizer.core.operatorconsole.RaisedIncident;
import org.tasksyncronizer.core.orchestration.FlowRepository;
import org.tasksyncronizer.core.pair.DeferredOperations;
import org.tasksyncronizer.core.pair.EntityPair;
import org.tasksyncronizer.core.pair.EntityPairRepository;
import org.tasksyncronizer.core.pair.PairLifecycle;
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
 * Task 3.3 (OCC-5, D135): one record, compared on the pair card and then carried
 * by the tick, comes out the same — the outcome and the verdict the card shows
 * for each field are what the tick then does to it.
 *
 * <p>Compared on what the tick <em>does</em> rather than on an answer it would
 * hand back: the tick hands back nothing, and a verdict the card shows that the
 * tick does not carry out is exactly the second answer D135 forbids.
 */
class ComparisonMatchesTheTickTest extends AbstractFlowConfigPostgresTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String TASK = "task";
    private static final Instant NOON = Instant.parse("2026-10-01T12:00:00Z");

    private final FlowConfigRepository configs = new FlowConfigRepository();
    private final EntityPairRepository pairs = new EntityPairRepository();
    private final PairLifecycle lifecycle =
            new PairLifecycle(Clock.fixed(NOON, ZoneOffset.UTC), DeferredOperations.unavailable());
    private final List<RaisedIncident> raised = new ArrayList<>();

    @Test
    @DisplayName("OCC-5.2: under a master, what the card says of each field is what the tick does to it")
    void underAMasterTheCardAndTheTickAgree() {
        Fixture fixture = new Fixture("\"master\": {\"side\": \"B\"},", "");
        String ownId = fixture.load("EXT-1");
        // title: both moved apart; status: only B moved; product: both moved alike.
        fixture.external.seed("EXT-1", NOON.plusSeconds(600), external("there", "closed", "kernel"));
        fixture.own.seed(ownId, NOON.plusSeconds(600), own("here", "open", "kernel"));

        PairComparison shown = fixture.compare(ownId, "EXT-1");
        fixture.tick("EXT-1");

        assertThat(shown.status()).isEqualTo(PairComparison.Status.COMPARED);
        assertThat(row(shown, "title").outcome()).isEqualTo("DIVERGED");
        assertThat(row(shown, "title").verdict()).isEqualTo("RESOLVED_BY_MASTER");
        assertThat(row(shown, "title").to()).isEqualTo(SideLabel.A);
        assertThat(fixture.ownField(ownId, "name")).as("the tick wrote master's value").isEqualTo("there");

        assertThat(row(shown, "status").outcome()).isEqualTo("CHANGED_ON_ONE_SIDE");
        assertThat(row(shown, "status").verdict()).isEqualTo("CARRY");
        assertThat(row(shown, "status").from()).isEqualTo(SideLabel.B);
        assertThat(fixture.ownField(ownId, "phase")).isEqualTo("closed");

        assertThat(row(shown, "product").outcome()).isEqualTo("CONVERGED");
        assertThat(row(shown, "product").verdict()).isEqualTo("CATCH_UP");
        assertThat(fixture.snapshotField("EXT-1", "product")).isEqualTo("kernel");

        assertThat(raised).as("nothing the card called settled was raised").isEmpty();
    }

    @Test
    @DisplayName("OCC-5.1: without a master the card names the residue and its reason, and the tick raises exactly it")
    void withoutAMasterTheResidueIsTheIncident() {
        Fixture fixture = new Fixture("", "");
        String ownId = fixture.load("EXT-1");
        fixture.external.seed("EXT-1", NOON.plusSeconds(600), external("there", "open", "core"));
        fixture.own.seed(ownId, NOON.plusSeconds(600), own("here", "open", "core"));

        PairComparison shown = fixture.compare(ownId, "EXT-1");
        fixture.tick("EXT-1");

        assertThat(row(shown, "title").verdict()).isEqualTo("RESIDUAL");
        assertThat(row(shown, "title").because()).isEqualTo("NoMasterDeclared");
        assertThat(row(shown, "status").verdict()).isEqualTo("NOTHING");
        assertThat(raised).singleElement().satisfies(incident -> {
            assertThat(incident.detail().fields()).containsEntry("canonField", "title");
            assertThat(incident.detail().fields())
                    .containsEntry("errorType", row(shown, "title").because());
        });
    }

    @Test
    @DisplayName("CD-7: a change the card calls suppressed by a rule is not written by the tick")
    void aSuppressedChangeIsNotWritten() {
        Fixture fixture = new Fixture("", "");
        String ownId = fixture.load("EXT-1");
        // The rule arrives after the pair exists, so what it suppresses is the
        // carrying of a change rather than the creation of the counterpart.
        fixture.declare("", ", \"skipRules\": [{\"condition\": \"true\", \"appliesTo\": \"toOwn\"}]");
        fixture.external.seed("EXT-1", NOON.plusSeconds(600), external("an issue", "closed", "core"));

        PairComparison shown = fixture.compare(ownId, "EXT-1");
        fixture.tick("EXT-1");

        assertThat(row(shown, "status").verdict()).isEqualTo("NOT_CARRIED");
        assertThat(row(shown, "status").closure()).isEqualTo("SKIP_RULE");
        assertThat(fixture.ownField(ownId, "phase")).isEqualTo("open");
    }

    @Test
    @DisplayName("OCC-5.3: a side that did not answer is named, and no field is compared against it")
    void aSideThatDidNotAnswerIsNamed() {
        Fixture fixture = new Fixture("", "");
        String ownId = fixture.load("EXT-1");

        PairComparison shown = fixture.comparisons.of(fixture.pairOf("EXT-1").id(),
                Map.of(SideLabel.B, fixture.external.get("EXT-1").orElseThrow()),
                Map.of(SideLabel.A, "ACCESS_DENIED"));

        assertThat(ownId).isNotNull();
        assertThat(shown.status()).isEqualTo(PairComparison.Status.NOT_COMPARED);
        assertThat(shown.reason()).isEqualTo("SIDE_NOT_READ");
        assertThat(shown.unanswered()).containsEntry(SideLabel.A, "ACCESS_DENIED");
        assertThat(shown.fields()).isEmpty();
    }

    private static PairComparison.Row row(PairComparison comparison, String field) {
        return comparison.fields().stream()
                .filter(row -> row.canonField().equals(field)).findFirst().orElseThrow();
    }

    private final class Fixture {

        final InMemoryConnector own = InMemoryConnector.builder().build();
        final InMemoryConnector external = InMemoryConnector.builder().build();
        final UUID flowId = UUID.randomUUID();
        final LoadedRecordSink sink;
        final ChangeApplication applier;
        final PairComparisons comparisons;

        Fixture(String master, String selectionSections) {
            new FlowRepository(dsl()).create(flowId);
            configs.save(dsl(), flowId, read(DOCUMENT.formatted(master, selectionSections)), 0);
            Connectors connectors = Connectors.of(Map.of("own-system", own, "jira", external));
            sink = new LoadMatcher(configs, lifecycle, pairs,
                    new LoadCounterpartCreator(configs, connectors, UserIdentityResolvers.empty(),
                            EnumDictionaries.empty(), CrossFlowValueSource.noSubscriptions(),
                            new RevisionReplayProgressRepository(), (ctx, incident) -> raised.add(incident)),
                    (ctx, incident) -> raised.add(incident));
            applier = new DetectedChangeApplier(connectors, pairs, lifecycle,
                    UserIdentityResolvers.empty(), EnumDictionaries.empty(),
                    CrossFlowValueSource.noSubscriptions(), (ctx, incident) -> raised.add(incident),
                    new LinkAttachmentRepository(), new LinkResolver(pairs), new PendingOperations(),
                    DeletionTransfer.none(),
                    org.tasksyncronizer.core.attachments.AttachmentIntake.none(),
                    new MasterTieBreak(new DiscardedValueRepository(Clock.fixed(NOON, ZoneOffset.UTC))),
                    Clock.fixed(NOON, ZoneOffset.UTC));
            comparisons = new PairComparisons(dsl(), new LinkResolver(pairs),
                    ComparisonRegistries.empty(), CrossFlowValueSource.noSubscriptions());
        }

        void declare(String master, String selectionSections) {
            configs.save(dsl(), flowId, read(DOCUMENT.formatted(master, selectionSections)),
                    configs.versionOf(dsl(), flowId).orElseThrow());
        }

        String load(String externalId) {
            external.seed(externalId, NOON, external("an issue", "open", "core"));
            sink.accept(new LoadedRecord(flowId, TASK, SideLabel.B,
                    external.get(externalId).orElseThrow()), dsl());
            raised.clear();
            return pairOf(externalId).identity().idOn(SideLabel.A);
        }

        PairComparison compare(String ownId, String externalId) {
            ExternalEntity a = own.get(ownId).orElseThrow();
            ExternalEntity b = external.get(externalId).orElseThrow();
            return comparisons.of(pairOf(externalId).id(), Map.of(SideLabel.A, a, SideLabel.B, b), Map.of());
        }

        void tick(String externalId) {
            applier.apply(new LoadedRecord(flowId, TASK, SideLabel.B, external.get(externalId).orElseThrow()),
                    ConfiguredSelection.of(configs.find(dsl(), flowId).orElseThrow(), TASK), dsl());
        }

        EntityPair pairOf(String externalId) {
            return pairs.findBySideId(dsl(), flowId, TASK, SideLabel.B, externalId).orElseThrow();
        }

        String ownField(String ownId, String nativeField) {
            return own.get(ownId).orElseThrow().nativePayload().path(nativeField).asText();
        }

        String snapshotField(String externalId, String canonField) {
            return new EntityPairSnapshotRepository(dsl()).findById(pairOf(externalId).id())
                    .orElseThrow().fields().get(canonField).asText();
        }
    }

    private static JsonNode external(String summary, String state, String component) {
        return read("{\"summary\": \"%s\", \"state\": \"%s\", \"component\": \"%s\"}"
                .formatted(summary, state, component));
    }

    private static JsonNode own(String name, String phase, String module) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("name", name);
        node.put("phase", phase);
        node.put("module", module);
        return node;
    }

    private static DSLContext dsl() {
        return DSL.using(dataSource(), SQLDialect.POSTGRES);
    }

    private static final String DOCUMENT = """
            {"sides": {"A": {"connector": "own-system", "own": true},
                       "B": {"connector": "jira"}},
             %s
             "selections": {"task": {"mappings": {
                "A": {"canonFields": {"title": {"kind": "scalar"}, "status": {"kind": "scalar"},
                                      "product": {"kind": "scalar"}},
                      "read": {"title": [{"nativeField": "name", "expression": "name"}],
                               "status": [{"nativeField": "phase", "expression": "phase"}],
                               "product": [{"nativeField": "module", "expression": "module"}]},
                      "write": {"title": [{"nativeField": "name", "expression": "$"}],
                                "status": [{"nativeField": "phase", "expression": "$"}],
                                "product": [{"nativeField": "module", "expression": "$"}]}},
                "B": {"canonFields": {"title": {"kind": "scalar"}, "status": {"kind": "scalar"},
                                      "product": {"kind": "scalar"}},
                      "read": {"title": [{"nativeField": "summary", "expression": "summary"}],
                               "status": [{"nativeField": "state", "expression": "state"}],
                               "product": [{"nativeField": "component", "expression": "component"}]},
                      "write": {"title": [{"nativeField": "summary", "expression": "$"}],
                                "status": [{"nativeField": "state", "expression": "$"}],
                                "product": [{"nativeField": "component", "expression": "$"}]}}}%s}}}""";

    private static JsonNode read(String json) {
        try {
            return MAPPER.readTree(json);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
