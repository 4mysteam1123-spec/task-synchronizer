package org.tasksyncronizer.core.flowadmin;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.jooq.DSLContext;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.activation.FlowActivation;
import org.tasksyncronizer.core.connector.InMemoryConnector;
import org.tasksyncronizer.core.flowconfig.AbstractFlowConfigPostgresTest;
import org.tasksyncronizer.core.flowconfig.DeployedConnectors;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.flowconfig.FlowConfigService;
import org.tasksyncronizer.core.flowconfig.FlowConfigValidator;
import org.tasksyncronizer.core.flowconfig.SectionSchemaRegistry;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.orchestration.FlowJobKind;
import org.tasksyncronizer.core.orchestration.FlowJobScheduler;
import org.tasksyncronizer.core.pair.EntityPairRepository;
import org.tasksyncronizer.core.pair.PairLifecycleSections;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.InstanceOfAssertFactories.type;

/**
 * The second reason a document is refused, beside "the flow is running"
 * (FAPI-3.5, FAPI-3.6, FAPI-3.7, D146).
 *
 * <p>Coverage is computed against the <b>stored</b> document, and what values
 * will be met is decided by that document: an edit between two pages makes what
 * the third accumulated incomparable with the fourth, without a single refusal
 * anywhere. The refusal is louder than a fingerprint would have been — it names
 * the cause at the moment somebody presses Save, rather than twenty minutes
 * later as a progress counter that inexplicably went back to zero.
 *
 * <p>It holds only a <b>running</b> enumeration. A finished result is what an
 * operator keeps to come back to, and a result that locked the document would
 * leave throwing the report away as the only way to edit it again.
 */
class SaveRefusedWhileCoverageEnumeratesTest extends AbstractFlowConfigPostgresTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Instant NOON = Instant.parse("2026-09-15T12:00:00Z");

    private DSLContext dsl;
    private FlowJobScheduler scheduler;

    @BeforeEach
    void setUp() {
        dsl = DSL.using(dataSource(), SQLDialect.POSTGRES);
        scheduler = FlowJobScheduler.create(dataSource(), new EnumMap<>(FlowJobKind.class));
    }

    @Test
    @DisplayName("FAPI-3.5: a document offered while coverage enumerates is refused, naming what holds it")
    void aDocumentOfferedWhileCoverageEnumeratesIsRefused() {
        RunningCoveragePass running = new RunningCoveragePass("task", SideLabel.B, NOON);
        // The document is stored before the enumeration begins — which is the
        // only order there is: coverage is computed against a stored document.
        FlowLifecycleService before = lifecycleWith(RunningCoveragePasses.none());
        UUID flowId = created(before);
        before.saveConfiguration(flowId, document());

        FlowLifecycleService flows = lifecycleWith((context, id) -> List.of(running));
        FlowAdminOutcome outcome = flows.saveConfiguration(flowId, document());

        assertThat(outcome)
                .asInstanceOf(type(FlowAdminOutcome.CoverageEnumerationInProgress.class))
                .satisfies(refusal -> {
                    assertThat(refusal.reason()).isEqualTo("COVERAGE_ENUMERATION_IN_PROGRESS");
                    assertThat(refusal.enumerations())
                            .as("a refusal that does not name what holds the document is a dead"
                                    + " end with no way out (FAPI-3.5)")
                            .containsExactly(running);
                });
        assertThat(flows.configurationOf(flowId))
                .hasValueSatisfying(stored -> assertThat(stored.version())
                        .as("nothing was saved and the version did not move")
                        .isEqualTo(1L));
    }

    @Test
    @DisplayName("FAPI-3.6: a finished coverage result does not lock the document")
    void aFinishedCoverageResultDoesNotLockTheDocument() {
        FlowLifecycleService flows = lifecycleWith(RunningCoveragePasses.none());
        UUID flowId = created(flows);

        assertThat(flows.saveConfiguration(flowId, document()))
                .isInstanceOf(FlowAdminOutcome.ConfigurationSaved.class);
    }

    @Test
    @DisplayName("FAPI-3.7: renaming is not subject to an enumeration")
    void renamingIsNotSubjectToAnEnumeration() {
        FlowLifecycleService flows = lifecycleWith(
                (context, flowId) -> List.of(new RunningCoveragePass("task", SideLabel.B, NOON)));
        UUID flowId = created(flows);

        FlowAdminOutcome outcome = flows.rename(flowId, "Продукты");

        assertThat(outcome)
                .as("a name is outside the configuration document precisely so that it can be"
                        + " edited while the flow works (FAPI-17), and it changes nothing about"
                        + " what an enumeration enumerates")
                .isInstanceOf(FlowAdminOutcome.Renamed.class);
    }

    private UUID created(FlowLifecycleService flows) {
        return ((FlowAdminOutcome.Created) flows.create()).flowId();
    }

    private FlowLifecycleService lifecycleWith(RunningCoveragePasses coverage) {
        FlowConfigRepository configs = new FlowConfigRepository();
        FlowActivation activation = new FlowActivation(
                dsl, configs, scheduler,
                org.tasksyncronizer.core.initialload.Connectors.of(Map.of(
                        "sferaTasks", InMemoryConnector.builder().build(),
                        "someTracker", InMemoryConnector.builder().build())),
                Duration.ofMinutes(3), Duration.ofMinutes(1));
        return new FlowLifecycleService(
                dsl,
                configs,
                new FlowConfigService(dsl, configs, new FlowConfigValidator(
                        SectionSchemaRegistry.of(List.of(PairLifecycleSections.DEFERRED_WORK)),
                        DeployedConnectors.unknown())),
                new FlowStateRepository(),
                new FlowConfigRevisionRepository(Clock.system(ZoneOffset.UTC)),
                new EntityPairRepository(),
                activation,
                scheduler,
                org.tasksyncronizer.core.operatorconsole.OperatorJournal.none(),
                "operator",
                coverage);
    }

    private static JsonNode document() {
        try {
            // The mapping section is beside the point here: what is under test
            // is which of two refusals the save path reaches, and the registry
            // this service is built over registers no mapping section.
            return MAPPER.readTree("""
                    {"sides": {"A": {"connector": "sferaTasks", "own": true},
                               "B": {"connector": "someTracker"}},
                     "selections": {"task": {}}}""");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
