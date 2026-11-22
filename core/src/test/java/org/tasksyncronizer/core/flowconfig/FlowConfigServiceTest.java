package org.tasksyncronizer.core.flowconfig;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.jooq.DSLContext;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The save path: validation is a precondition of persistence, not a report
 * produced afterwards (D11). A document that fails any part of validation
 * never reaches the row, so no flow can read it in the window between being
 * written and being judged.
 */
class FlowConfigServiceTest extends AbstractFlowConfigPostgresTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** mapping-config's `mappings`, as it would register it (D100, D104). */
    private static final SectionDescriptor MAPPINGS = SectionDescriptor.of(
            "mappings",
            SectionLevel.SELECTION,
            """
            {"type": "object", "additionalProperties": {"type": "object",
             "required": ["native"], "properties": {"native": {"type": "string"},
             "written": {"type": "boolean"}}}}
            """);

    private static final String VALID = """
            {
              "sides": {"A": {"connector": "own-system", "own": true}, "B": {"connector": "jira"}},
              "selections": {"task": {"mappings": {"title": {"native": "summary", "written": true}}}}
            }
            """;

    private DSLContext dsl;
    private FlowConfigRepository repository;
    private FlowConfigService service;

    @BeforeEach
    void setUp() {
        dsl = DSL.using(dataSource(), SQLDialect.POSTGRES);
        repository = new FlowConfigRepository();
        service = new FlowConfigService(
                dsl,
                repository,
                new FlowConfigValidator(SectionSchemaRegistry.of(MAPPINGS), deployedConnectors()));
    }

    @Test
    void aValidDocumentIsStoredAndAdvancesTheVersion() {
        UUID flowId = flow();

        FlowConfigSaveResult result = service.save(dsl, flowId, document(VALID), 0L);

        assertThat(result).isInstanceOf(FlowConfigSaveResult.Saved.class);
        assertThat(((FlowConfigSaveResult.Saved) result).version()).isEqualTo(1L);
        assertThat(repository.find(dsl, flowId)).hasValueSatisfying(
                stored -> assertThat(stored.document()).isEqualTo(document(VALID)));
    }

    @Test
    void aDocumentFailingASectionSchemaLeavesTheStoredDocumentAndVersionUntouched() {
        UUID flowId = flow();
        service.save(dsl, flowId, document(VALID), 0L);
        String brokenSection = """
                {
                  "sides": {"A": {"connector": "own-system", "own": true}, "B": {"connector": "jira"}},
                  "selections": {"task": {"mappings": {"title": {"written": true}}}}
                }
                """;

        FlowConfigSaveResult result = service.save(dsl, flowId, document(brokenSection), 1L);

        assertThat(result).isInstanceOf(FlowConfigSaveResult.Rejected.class);
        assertThat(((FlowConfigSaveResult.Rejected) result).violations())
                .extracting(ConfigViolation::source).contains("mappings");
        assertThat(repository.find(dsl, flowId)).hasValueSatisfying(stored -> {
            assertThat(stored.document()).isEqualTo(document(VALID));
            assertThat(stored.version()).isEqualTo(1L);
        });
    }

    @Test
    void aFieldNoExternalSystemHasIsStoredRatherThanRejected() {
        UUID flowId = flow();
        String unknownField = """
                {
                  "sides": {"A": {"connector": "own-system", "own": true}, "B": {"connector": "jira"}},
                  "selections": {"task": {"mappings": {"title": {"native": "summaryy", "written": true}}}}
                }
                """;

        FlowConfigSaveResult result = service.save(dsl, flowId, document(unknownField), 0L);

        assertThat(result)
                .as("the save path reaches no external system, so it has nothing to compare a native"
                        + " name with (FC-5.2); the typo is found by the first write that uses it")
                .isInstanceOf(FlowConfigSaveResult.Saved.class);
        assertThat(repository.find(dsl, flowId)).isPresent();
    }

    @Test
    void everyViolationIsReportedSoTheDocumentIsCorrectedInOnePass() {
        UUID flowId = flow();
        String manyProblems = """
                {
                  "sides": {"A": {"connector": "own-system"}, "B": {"connector": "jira"}},
                  "selections": {"task": {"mappings": {"title": {"native": "nope"}}, "skopes": []}}
                }
                """;

        FlowConfigSaveResult result = service.save(dsl, flowId, document(manyProblems), 0L);

        List<ConfigViolation> violations = ((FlowConfigSaveResult.Rejected) result).violations();
        assertThat(violations).hasSizeGreaterThanOrEqualTo(2);
        assertThat(violations).extracting(ConfigViolation::message)
                .anyMatch(message -> message.toLowerCase().contains("own"))
                .anyMatch(message -> message.contains("skopes"));
    }

    @Test
    void aSaveAgainstAMovedVersionIsRejectedAndSeesTheNewVersion() {
        UUID flowId = flow();
        service.save(dsl, flowId, document(VALID), 0L);

        FlowConfigSaveResult result = service.save(dsl, flowId, document(VALID), 0L);

        assertThat(result).isInstanceOf(FlowConfigSaveResult.VersionConflict.class);
        assertThat(((FlowConfigSaveResult.VersionConflict) result).currentVersion()).isEqualTo(1L);
    }

    @Test
    void twoConcurrentSavesFromTheSameReadVersionYieldOneWinnerAndOneConflict() throws Exception {
        UUID flowId = flow();
        Callable<FlowConfigSaveResult> save = () -> service.save(dsl, flowId, document(VALID), 0L);

        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<FlowConfigSaveResult> first = executor.submit(save);
            Future<FlowConfigSaveResult> second = executor.submit(save);
            List<FlowConfigSaveResult> results = List.of(first.get(30, TimeUnit.SECONDS),
                    second.get(30, TimeUnit.SECONDS));

            assertThat(results).filteredOn(FlowConfigSaveResult.Saved.class::isInstance).hasSize(1);
            assertThat(results).filteredOn(FlowConfigSaveResult.VersionConflict.class::isInstance)
                    .singleElement()
                    .satisfies(conflict -> assertThat(
                            ((FlowConfigSaveResult.VersionConflict) conflict).currentVersion()).isEqualTo(1L));
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void savingAConfigurationForAFlowThatDoesNotExistIsReportedAsSuch() {
        assertThat(service.save(dsl, UUID.randomUUID(), document(VALID), 0L))
                .isInstanceOf(FlowConfigSaveResult.UnknownFlow.class);
    }

    private UUID flow() {
        UUID flowId = UUID.randomUUID();
        dsl.execute("insert into flow (id) values (?)", flowId);
        return flowId;
    }

    @Test
    @DisplayName("FAPI-13: проверка зовёт тот же валидатор, что и сохранение, и ничего не пишет")
    void validateCallsTheSameValidatorAsSaveAndPersistsNothing() {
        UUID flowId = flow();
        String brokenSection = """
                {
                  "sides": {"A": {"connector": "own-system", "own": true}, "B": {"connector": "jira"}},
                  "selections": {"task": {"mappings": {"title": {"written": true}}}}
                }
                """;

        List<ConfigViolation> fromValidate = service.validate(flowId, document(brokenSection));
        FlowConfigSaveResult fromSave = service.save(dsl, flowId, document(brokenSection), 0L);

        assertThat(fromValidate)
                .as("не собственная копия правил: то же нарушение, что дало бы сохранение")
                .extracting(ConfigViolation::source)
                .containsExactlyElementsOf(
                        ((FlowConfigSaveResult.Rejected) fromSave).violations().stream()
                                .map(ConfigViolation::source).toList());
        assertThat(repository.find(dsl, flowId)).isEmpty();
    }

    @Test
    @DisplayName("FAPI-13.1: документ, который сохранение приняло бы, проходит проверку без нарушений")
    void validateReportsNoViolationsForADocumentSaveWouldAccept() {
        assertThat(service.validate(flow(), document(VALID))).isEmpty();
    }

    @Test
    void aMalformedSectionIsRejectedRatherThanThrownOutOfTheSavePath() {
        SectionDescriptor strict = SectionDescriptor.of(
                "mappings",
                SectionLevel.SELECTION,
                """
                {"type": "object", "additionalProperties": {"type": "object",
                 "required": ["native"], "properties": {"native": {"type": "string"}}}}
                """);
        FlowConfigService strictService = new FlowConfigService(
                dsl, repository,
                new FlowConfigValidator(SectionSchemaRegistry.of(strict), deployedConnectors()));
        UUID flowId = flow();

        FlowConfigSaveResult result = strictService.save(dsl, flowId, document("""
                {
                  "sides": {"A": {"connector": "own-system", "own": true}, "B": {"connector": "jira"}},
                  "selections": {"task": {"mappings": {"title": "summary"}}}
                }
                """), 0L);

        assertThat(result)
                .as("save promises a Rejected carrying every reason; a caller cannot interpret an"
                        + " exception out of the transaction as a rejection")
                .isInstanceOf(FlowConfigSaveResult.Rejected.class);
        assertThat(((FlowConfigSaveResult.Rejected) result).violations())
                .extracting(ConfigViolation::path)
                .containsExactly("/selections/task/mappings/title");
        assertThat(repository.find(dsl, flowId))
                .as("nothing was persisted")
                .isEmpty();
    }

    /** The connectors both sides of these documents name. */
    private static DeployedConnectors deployedConnectors() {
        return DeployedConnectors.named(Set.of("own-system", "jira"));
    }

    private static JsonNode document(String json) {
        try {
            return MAPPER.readTree(json);
        } catch (Exception e) {
            throw new IllegalArgumentException(json, e);
        }
    }
}
