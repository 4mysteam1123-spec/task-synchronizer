package org.tasksyncronizer.core.flowconfig;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.jooq.DSLContext;
import org.jooq.ExecuteContext;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.jooq.impl.DefaultExecuteListener;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.flowadmin.FlowState;
import org.tasksyncronizer.core.flowadmin.FlowStateRepository;

import java.util.List;
import java.util.UUID;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * D11's second half: a configuration that validated when it was saved can stop
 * validating without anyone touching it — an administrator removes a field on
 * the external side and the mapping now points at nothing. Startup is where
 * that is noticed, not the flow's next poll.
 */
class FlowConfigStartupValidationTest extends AbstractFlowConfigPostgresTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final SectionDescriptor MAPPINGS = SectionDescriptor.of(
            "mappings",
            SectionLevel.SELECTION,
            """
            {"type": "object", "additionalProperties": {"type": "object",
             "required": ["native"], "properties": {"native": {"type": "string"},
             "written": {"type": "boolean"}}}}
            """);

    /** Both sides served by a deployed connector, so nothing here is about connector names. */
    private static final DeployedConnectors DEPLOYED =
            DeployedConnectors.named(Set.of("own-system", "jira"));

    private static final String MAPS_SUMMARY = """
            {
              "sides": {"A": {"connector": "own-system", "own": true}, "B": {"connector": "jira"}},
              "selections": {"task": {"mappings": {"title": {"native": "summary", "written": true}}}}
            }
            """;

    /**
     * Stored when it was acceptable, refused now — on two unrelated rules, so
     * an agreement between the two passes is an agreement about both.
     *
     * <p>Side {@code B} names a connector this deployment does not serve
     * (FC-5.4, an envelope rule), and the {@code title} mapping is missing the
     * {@code native} its registered section's schema requires. One is checked
     * by the envelope and one inside a section: a startup pass that ran only
     * the envelope would still match on the first and differ on the second.
     */
    private static final String REJECTED_ON_TWO_COUNTS = """
            {
              "sides": {"A": {"connector": "own-system", "own": true},
                        "B": {"connector": "a-tracker-this-deployment-does-not-serve"}},
              "selections": {"task": {"mappings": {"title": {"written": true}}}}
            }
            """;

    private DSLContext dsl;
    private FlowConfigRepository repository;

    @BeforeEach
    void setUp() {
        dsl = DSL.using(dataSource(), SQLDialect.POSTGRES);
        repository = new FlowConfigRepository();
        // Startup validation's subject is "every active flow", so each test
        // needs the set of flows to be exactly the ones it created.
        dsl.execute("delete from flow");
    }

    @Test
    void aStoredConfigurationThatStillSatisfiesEveryRuleIsValid() {
        configuredFlow(MAPS_SUMMARY);

        assertThat(startupValidation().validateActiveFlows())
                .singleElement()
                .satisfies(report -> assertThat(report.valid()).isTrue());
    }

    @Test
    void aStoredDocumentValidatesAtStartupExactlyAsItWouldOnSave() {
        // FC-6.5. The two used to differ: the mapped-field half was skipped at
        // startup because the schema cache was cold for a flow activated in
        // another process. No part of validation asks an external system
        // anything now, so there is nothing left to be warm or cold.
        //
        // Run on a document both passes must REJECT, and on more than one rule
        // at once. On a valid document the property is `[] == []`, which two
        // passes agree on however far apart they have drifted — including a
        // startup pass that dropped every section violation on the floor.
        UUID flowId = configuredFlow(REJECTED_ON_TWO_COUNTS);
        FlowConfigValidator validator =
                new FlowConfigValidator(SectionSchemaRegistry.of(MAPPINGS), DEPLOYED);

        List<ConfigViolation> onSave = validator.validate(document(REJECTED_ON_TWO_COUNTS));
        List<FlowValidationReport> atStartup = new FlowConfigStartupValidation(dsl, repository, validator, activeFlows())
                .validateActiveFlows();

        assertThat(onSave)
                .as("the premise: this document is refused on the envelope rule AND inside a"
                        + " registered section, so agreement below is agreement about something")
                .hasSizeGreaterThanOrEqualTo(2);
        assertThat(atStartup).singleElement().satisfies(report -> {
            assertThat(report.flowId()).isEqualTo(flowId);
            assertThat(report.valid()).isFalse();
            assertThat(report.violations()).isEqualTo(onSave);
        });
    }

    @Test
    void aStoredDocumentThatStillPassesIsReportedValidByBothPassesToo() {
        // The other half of FC-6.5, and it needs saying separately: a pass that
        // rejected everything would agree with the save path above on the
        // document above.
        UUID flowId = configuredFlow(MAPS_SUMMARY);
        FlowConfigValidator validator =
                new FlowConfigValidator(SectionSchemaRegistry.of(MAPPINGS), DEPLOYED);

        assertThat(validator.validate(document(MAPS_SUMMARY))).isEmpty();
        assertThat(new FlowConfigStartupValidation(dsl, repository, validator, activeFlows()).validateActiveFlows())
                .singleElement()
                .satisfies(report -> {
                    assertThat(report.flowId()).isEqualTo(flowId);
                    assertThat(report.violations()).isEmpty();
                });
    }

    @Test
    void oneInvalidFlowDoesNotStopTheOthersFromBeingProcessed() {
        UUID invalid = configuredFlow("""
                {
                  "sides": {"A": {"connector": "own-system", "own": true}, "B": {"connector": "jira"}},
                  "selections": {"task": {"skopes": []}}
                }
                """);
        UUID firstValid = configuredFlow(MAPS_SUMMARY);
        UUID secondValid = configuredFlow(MAPS_SUMMARY);

        List<FlowValidationReport> reports = startupValidation().validateActiveFlows();

        assertThat(reports).hasSize(3);
        assertThat(reports).filteredOn(FlowValidationReport::valid)
                .extracting(FlowValidationReport::flowId)
                .containsExactlyInAnyOrder(firstValid, secondValid);
        assertThat(reports).filteredOn(report -> !report.valid())
                .extracting(FlowValidationReport::flowId)
                .containsExactly(invalid);
    }

    @Test
    @DisplayName("FC-11.3: внешняя сторона без опроса предъявляется при старте, обход продолжается")
    void anExternalSideDeclaredUnpolledIsReportedAtStartupWithoutStoppingTheOthers() {
        UUID sourceless = configuredFlow("""
                {
                  "sides": {"A": {"connector": "own-system", "own": true},
                            "B": {"connector": "jira", "polled": false}},
                  "selections": {"task": {"mappings": {"title": {"native": "summary", "written": true}}}}
                }
                """);
        UUID valid = configuredFlow(MAPS_SUMMARY);

        List<FlowValidationReport> reports = startupValidation().validateActiveFlows();

        assertThat(reports).filteredOn(report -> !report.valid())
                .singleElement()
                .satisfies(report -> {
                    assertThat(report.flowId()).isEqualTo(sourceless);
                    assertThat(report.violations())
                            .extracting(ConfigViolation::path)
                            .containsExactly("/sides/B/polled");
                });
        assertThat(reports).filteredOn(FlowValidationReport::valid)
                .extracting(FlowValidationReport::flowId)
                .containsExactly(valid);
    }

    @Test
    @DisplayName("FC-6.4: активный поток без документа отчёта не вносит")
    void anActiveFlowWithNoConfigurationDocumentIsNotValidated() {
        UUID unconfigured = UUID.randomUUID();
        dsl.execute("insert into flow (id) values (?)", unconfigured);
        new FlowStateRepository().transitionTo(dsl, unconfigured, FlowState.ACTIVE);

        assertThat(startupValidation().validateActiveFlows())
                .as("количество отчётов нельзя прочитать как покрывающее поток, который ничто"
                        + " не валидировало")
                .extracting(FlowValidationReport::flowId)
                .doesNotContain(unconfigured);
    }

    @Test
    @DisplayName("FC-6.6: остановленный поток не валидируется при старте")
    void aStoppedFlowWhoseDocumentWouldNotValidateIsNotReportedAtAll() {
        UUID stopped = storedDocumentOf(REJECTED_ON_TWO_COUNTS);
        UUID active = configuredFlow(MAPS_SUMMARY);

        List<FlowValidationReport> reports = startupValidation().validateActiveFlows();

        assertThat(reports)
                .as("конфигурация остановленного потока не исполняется ни одним заданием, и"
                        + " предъявление её невалидной при каждом старте — шум, за которым"
                        + " перестают следить")
                .extracting(FlowValidationReport::flowId)
                .containsExactly(active)
                .doesNotContain(stopped);
    }

    @Test
    void startupReportsTheVersionTheStoredDocumentIsAt() {
        configuredFlow(MAPS_SUMMARY);

        assertThat(startupValidation().validateActiveFlows())
                .singleElement()
                .satisfies(report -> assertThat(report.configVersion()).isEqualTo(1L));
    }

    @Test
    void aFlowWhoseDocumentVanishedBetweenListingAndReadingIsNotReportedAsValidated() {
        UUID flowId = configuredFlow(MAPS_SUMMARY);
        UUID survivor = configuredFlow(MAPS_SUMMARY);

        // The interleaving the code guards against, made deterministic rather
        // than raced for: the listing query has already returned both flows
        // when another node's edit clears one of their documents, so the read
        // that follows finds nothing for it. The flow row itself stays, which
        // is what makes this different from a deleted flow.
        AtomicBoolean listed = new AtomicBoolean();
        DSLContext racing = DSL.using(dsl.configuration().derive(new DefaultExecuteListener() {
            @Override
            public void fetchEnd(ExecuteContext ctx) {
                if (listed.compareAndSet(false, true)) {
                    dsl.execute("update flow set config = null where id = ?", flowId);
                }
            }
        }));

        // Перечень активных потоков читается тем же контекстом, что и
        // документы: гонка, которую воспроизводит тест, лежит именно между
        // перечислением и чтением.
        List<FlowValidationReport> reports = new FlowConfigStartupValidation(
                racing, repository, new FlowConfigValidator(SectionSchemaRegistry.of(MAPPINGS), DEPLOYED),
                () -> new FlowStateRepository().flowIdsInState(racing, FlowState.ACTIVE))
                .validateActiveFlows();

        assertThat(reports)
                .as("a flow nothing validated must not arrive looking like a flow validated and found"
                        + " clean — the report count is what a caller reads as 'documents checked'")
                .extracting(FlowValidationReport::flowId)
                .containsExactly(survivor);
    }

    private FlowConfigStartupValidation startupValidation() {
        return new FlowConfigStartupValidation(
                dsl, repository, new FlowConfigValidator(SectionSchemaRegistry.of(MAPPINGS), DEPLOYED),
                activeFlows());
    }

    /**
     * Отбор потоков по желаемому состоянию (FAPI-4) — порт, а не запрос внутри
     * flow-config: колонку вводит слой над этой способностью, и читать её
     * отсюда означало бы поставить её в зависимость от него.
     */
    private ActiveFlows activeFlows() {
        return () -> new FlowStateRepository().flowIdsInState(dsl, FlowState.ACTIVE);
    }

    /**
     * Stores a document without going through the save path — which is the
     * situation startup validation exists for: the document was acceptable when
     * it was saved, and the world changed underneath it.
     */
    private UUID configuredFlow(String json) {
        UUID flowId = storedDocumentOf(json);
        new FlowStateRepository().transitionTo(dsl, flowId, FlowState.ACTIVE);
        return flowId;
    }

    /** То же, но поток остаётся остановленным. */
    private UUID storedDocumentOf(String json) {
        UUID flowId = UUID.randomUUID();
        dsl.execute("insert into flow (id) values (?)", flowId);
        repository.save(dsl, flowId, document(json), 0L);
        return flowId;
    }


    private static JsonNode document(String json) {
        try {
            return MAPPER.readTree(json);
        } catch (Exception e) {
            throw new IllegalArgumentException(json, e);
        }
    }
}
