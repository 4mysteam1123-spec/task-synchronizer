package org.tasksyncronizer.core.operatorconsole;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.jooq.DSLContext;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.connector.PageCursor;
import org.tasksyncronizer.core.connector.ScopeDescriptor;
import org.tasksyncronizer.core.flowadmin.FlowStateRepository;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.flowconfig.DeployedConnectors;
import org.tasksyncronizer.core.flowconfig.FlowConfigValidator;
import org.tasksyncronizer.core.flowconfig.SectionSchemaRegistry;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.flowconfig.ValidatedFlow;
import org.tasksyncronizer.core.initialload.LoadProgressRepository;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tasks 10.4c and 10.4e (OPS-14.2, OPS-2): what the screen shows comes out of
 * the database, and the address an operator opens is rendered when the incident
 * is raised.
 *
 * <p>The multi-node argument is the whole reason the counters are columns.
 * Micrometer counters live in one process; a deployment runs several (N11), so
 * an operator opening the screen on a node that is not running this load would
 * see zeros on a backfill that is plainly moving, and restarting the node that
 * <em>is</em> running it would zero them mid-load.
 */
class ConsoleReadsFromTheDatabaseTest extends AbstractOperatorConsolePostgresTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Instant NOON = Instant.parse("2026-09-05T12:00:00Z");
    private static final String SCOPE = "default";

    private final SyncIncidentRepository incidents = new SyncIncidentRepository();
    private final FlowConfigRepository configs = new FlowConfigRepository();

    /**
     * "Another node" is another connection and another service instance holding
     * no state of its own — which is exactly what a second node is, as far as
     * these numbers are concerned.
     */
    @Test
    void theNumbersAreTheSameOnANodeThatIsNotRunningTheLoad() {
        UUID flowId = newFlow();
        DSLContext leadingNode = DSL.using(dataSource(), SQLDialect.POSTGRES);
        new LoadProgressRepository().commit(leadingNode, flowId, TASK, SideLabel.B, SCOPE,
                ScopeDescriptor.everything(), Optional.of(new PageCursor("page-2")), 120, 42);

        FlowProgress seenElsewhere = consoleOn(DSL.using(dataSource(), SQLDialect.POSTGRES))
                .progressOf(flowId);

        assertThat(seenElsewhere.loads()).singleElement().satisfies(load -> {
            assertThat(load.recordsRead()).isEqualTo(120);
            assertThat(load.recordsWritten()).isEqualTo(42);
            assertThat(load.drained())
                    .as("a cursor still set is a side still being read")
                    .isFalse();
        });
    }

    /** And they accumulate across batches rather than being replaced by the last one. */
    @Test
    void theCountersAccumulateAcrossBatchesRatherThanBeingOverwritten() {
        UUID flowId = newFlow();
        LoadProgressRepository progress = new LoadProgressRepository();
        progress.commit(dsl(), flowId, TASK, SideLabel.B, SCOPE, ScopeDescriptor.everything(),
                Optional.of(new PageCursor("page-2")), 100, 40);
        progress.commit(dsl(), flowId, TASK, SideLabel.B, SCOPE, ScopeDescriptor.everything(),
                Optional.empty(), 20, 2);

        assertThat(consoleOn(dsl()).progressOf(flowId).loads()).singleElement().satisfies(load -> {
            assertThat(load.recordsRead())
                    .as("a page is one instalment of a pass that spans batches and, after an"
                            + " interruption, processes")
                    .isEqualTo(120);
            assertThat(load.recordsWritten()).isEqualTo(42);
            assertThat(load.drained()).isTrue();
        });
    }

    @Test
    @org.junit.jupiter.api.DisplayName("OPS-14.4: строка вотермарки неопрашиваемой стороны несёт признак, прочитанный из документа")
    void theWatermarkRowOfAnUnpolledSideCarriesTheFlagFromTheCurrentDocument() {
        UUID flowId = newFlow();
        configs.save(dsl(), flowId, read("""
                {"sides": {"A": {"connector": "own-system", "own": true, "polled": false},
                           "B": {"connector": "jira"}},
                 "selections": {"task": {}}}"""), 0);
        for (SideLabel side : SideLabel.values()) {
            new org.tasksyncronizer.core.changedetection.WatermarkRepository().advance(
                    dsl(), flowId, TASK, side, SCOPE, ScopeDescriptor.everything(), NOON, NOON);
        }

        assertThat(consoleOn(dsl()).progressOf(flowId).watermarks())
                .as("строка не скрывается — это единственное видимое свидетельство того, с какой"
                        + " отметки продолжится опрос, — но несёт признак, пришедший с поверхности,"
                        + " а не вычисленный в браузере из документа (D135, UI-20)")
                .extracting(FlowProgress.SelectionWatermark::side, FlowProgress.SelectionWatermark::polled)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("A", false),
                        org.assertj.core.groups.Tuple.tuple("B", true));
    }

    /**
     * OPS-2: the row is self-sufficient, including where to go and fix the
     * record — rendered at the moment the incident is raised, not recomputed
     * when it is read.
     */
    @Test
    void anIncidentCarriesTheAddressAnOperatorOpens() {
        UUID flowId = newFlow();
        configs.save(dsl(), flowId, documentAddressing(), 0);
        UUID pairId = newPair(flowId, "OWN-1");
        IncidentIntake intake = new StoringIncidentIntake(
                incidents, configs, Clock.fixed(NOON, ZoneOffset.UTC));

        intake.raise(dsl(), RaisedIncident.onPair(
                flowId, TASK, pairId, SideLabel.B, "EXT-7", "OWN-1",
                IncidentDetail.of(IncidentClassifier.FIELD_MISSING, Map.of("nativeField", "titel"))));

        assertThat(incidents.open(dsl(), flowId)).singleElement().satisfies(incident -> {
            assertThat(incident.urlA()).isEqualTo("https://sfera.example.com/tasks/OWN-1");
            assertThat(incident.urlB()).isEqualTo("https://tfs.example.com/_workitems/edit/EXT-7");
            assertThat(incident.configVersion())
                    .as("and the version the pull compares against, from the same read")
                    .isEqualTo(1);
        });
    }

    /** A side the flow declares no template for carries no address, not half of one. */
    @Test
    void aSideWithNoTemplateCarriesNoAddress() {
        UUID flowId = newFlow();
        configs.save(dsl(), flowId, documentAddressingOneSide(), 0);
        UUID pairId = newPair(flowId, "OWN-1");
        new StoringIncidentIntake(incidents, configs, Clock.fixed(NOON, ZoneOffset.UTC))
                .raise(dsl(), RaisedIncident.onPair(
                        flowId, TASK, pairId, SideLabel.B, "EXT-7", "OWN-1",
                        IncidentDetail.of(IncidentClassifier.FIELD_MISSING,
                                Map.of("nativeField", "titel"))));

        assertThat(incidents.open(dsl(), flowId)).singleElement().satisfies(incident -> {
            assertThat(incident.urlA()).isEqualTo("https://sfera.example.com/tasks/OWN-1");
            assertThat(incident.urlB())
                    .as("a link to the collection's root, or one with a literal {id} in it, sends"
                            + " the operator somewhere and tells them nothing")
                    .isNull();
        });
    }

    /**
     * An external identifier is an unconstrained string, and it goes into a URL.
     *
     * <p>Substituted raw, an id carrying {@code #} truncates the address at the
     * fragment and the operator opens the collection's root instead of the
     * record — with nothing saying the address was spoilt, which is the whole
     * failure mode the field exists to prevent (D67). The same reason
     * {@code LinkDependency} escapes an external id before putting it in a key.
     */
    @Test
    void anIdentifierThatWouldSpoilTheAddressIsEscaped() {
        RecordUrls urls = RecordUrls.from(documentAddressing());

        assertThat(urls.of(SideLabel.A, "AB#3"))
                .isEqualTo("https://sfera.example.com/tasks/AB%233");
        assertThat(urls.of(SideLabel.B, "PROJ 42/a?b"))
                .isEqualTo("https://tfs.example.com/_workitems/edit/PROJ%2042%2Fa%3Fb");
        assertThat(urls.of(SideLabel.A, "ORD-7.1_a~b"))
                .as("the unreserved set passes through, so an ordinary id reads as it always did")
                .isEqualTo("https://sfera.example.com/tasks/ORD-7.1_a~b");
    }

    /**
     * A template written without {@code {id}} renders no address for any
     * incident of that side, and used to be accepted with no violation at all —
     * configuration taken, nothing reported, nothing working.
     */
    @Test
    void aTemplateWithNoPlaceholderIsRefusedByTheSchema() {
        JsonNode document = read("""
                {"sides": {"A": {"connector": "own-system", "own": true},
                           "B": {"connector": "jira"}},
                 "selections": {"task": {}},
                 "recordUrls": {"A": {"template": "https://sfera.example.com/tasks/"}}}""");

        assertThat(new FlowConfigValidator(
                SectionSchemaRegistry.of(OperatorConsoleSections.descriptors()),
                DeployedConnectors.unknown()).validate(document))
                .as("the placeholder is the whole of what makes a template an address; without it"
                        + " the document is accepted, no violation is reported, and every incident"
                        + " of that side carries no link at all")
                .isNotEmpty()
                .anySatisfy(violation ->
                        assertThat(violation.path()).contains("/recordUrls/A/template"));
    }

    /** The section refuses a subtree keyed by anything that is not a side (OPS-2). */
    @Test
    void aSubtreeKeyedBySomethingThatIsNotASideIsRefusedByName() {
        JsonNode section = read("""
                {"A": {"template": "https://x/{id}"}, "sferaTasks": {"template": "https://y/{id}"}}""");

        assertThat(OperatorConsoleSections.checkSides(section, "/recordUrls", section,
                ValidatedFlow.unattached()))
                .singleElement()
                .satisfies(violation -> assertThat(violation.message())
                        .contains("'sferaTasks' is not a side of this flow"));
    }

    /**
     * A decision and the journal entry naming who took it are one transaction.
     *
     * <p>Written apart, a failure between them leaves the decision accepted and
     * about to be applied by the next tick, with nothing in the journal — the
     * very record the capability keeps in order to answer "who did this" (D132).
     * A journal that diverges from what happened is worse than no journal:
     * people make decisions on it believing it complete. The neighbouring
     * configuration save has always been written this way.
     */
    @Test
    void aDecisionAndItsJournalEntryAreOneTransaction() {
        UUID flowId = newFlow();
        UUID pairId = newPair(flowId, "OWN-1");
        DSLContext dsl = DSL.using(dataSource(), SQLDialect.POSTGRES);
        incidents.raise(dsl, RaisedIncident.onPair(
                flowId, TASK, pairId, SideLabel.A, "OWN-1", null,
                IncidentDetail.of(IncidentClassifier.FIELD_MISSING, Map.of("nativeField", "titel"))),
                NOON);
        UUID incidentId = incidents.open(dsl, flowId).get(0).id();

        ConsoleService console = new ConsoleService(dsl, incidents, new ResolutionRepository(),
                new OperatorJournal() {

                    @Override
                    public void record(DSLContext context, UUID flow, JournalAction action,
                            String actor, String reason) {
                        throw new IllegalStateException("the journal write failed");
                    }

                    @Override
                    public java.util.List<JournalEntry> of(DSLContext context, UUID flow, int limit) {
                        return java.util.List.of();
                    }
                },
                new FlowStateRepository(), "operator", Clock.fixed(NOON, ZoneOffset.UTC));

        assertThatThrownBy(() -> console.decide(incidentId, ResolutionAction.RETRY_CAUSE, null))
                .isInstanceOf(RuntimeException.class);

        assertThat(new ResolutionRepository().pending(dsl, flowId, 100))
                .as("a decision the journal has no record of would be applied by the next tick with"
                        + " nobody able to say who asked for it")
                .isEmpty();
    }

    private ConsoleService consoleOn(DSLContext dsl) {
        return new ConsoleService(dsl, incidents, new ResolutionRepository(),
                OperatorJournal.none(), new FlowStateRepository(), "operator",
                Clock.fixed(NOON, ZoneOffset.UTC));
    }

    private static JsonNode documentAddressing() {
        return read("""
                {"sides": {"A": {"connector": "own-system", "own": true},
                           "B": {"connector": "jira"}},
                 "selections": {"task": {}},
                 "recordUrls": {"A": {"template": "https://sfera.example.com/tasks/{id}"},
                                "B": {"template": "https://tfs.example.com/_workitems/edit/{id}"}}}""");
    }

    private static JsonNode documentAddressingOneSide() {
        return read("""
                {"sides": {"A": {"connector": "own-system", "own": true},
                           "B": {"connector": "jira"}},
                 "selections": {"task": {}},
                 "recordUrls": {"A": {"template": "https://sfera.example.com/tasks/{id}"}}}""");
    }

    private static JsonNode read(String json) {
        try {
            return MAPPER.readTree(json);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
