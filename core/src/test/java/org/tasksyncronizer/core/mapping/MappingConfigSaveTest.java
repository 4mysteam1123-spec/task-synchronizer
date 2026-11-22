package org.tasksyncronizer.core.mapping;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.jooq.DSLContext;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.flowconfig.DeployedConnectors;
import org.tasksyncronizer.core.flowconfig.AbstractFlowConfigPostgresTest;
import org.tasksyncronizer.core.flowconfig.ConfigViolation;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.flowconfig.FlowConfigSaveResult;
import org.tasksyncronizer.core.flowconfig.FlowConfigService;
import org.tasksyncronizer.core.flowconfig.FlowConfigValidator;
import org.tasksyncronizer.core.flowconfig.SectionSchemaRegistry;

import java.util.UUID;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A real mapping configuration through the real save path (D11, F3): the
 * sections this capability registers, the validator flow-config assembles, and
 * a Postgres-backed {@code flow} row.
 *
 * <p>The unit tests around these rules construct a validator directly. This one
 * exists because that is not the path an analyst uses: a rule that holds only
 * when this capability validates its own section is a rule a saved document
 * never meets.
 */
class MappingConfigSaveTest extends AbstractFlowConfigPostgresTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final String VALID = """
            {
              "sides": {"A": {"connector": "own-system", "own": true}, "B": {"connector": "jira"}},
              "selections": {"task": {
                "mappings": {"A": {
                  "enumMap": {"status": {"10": "backlog", "40": "done"}},
                  "canonFields": {
                    "title": {"kind": "scalar"},
                    "status": {"kind": "enum",
                               "onUnmapped": {"policy": "incident", "code": "VALUE_NOT_MAPPED"}}
                  },
                  "read": {
                    "title": [{"nativeField": "summary", "expression": "fields.summary"}],
                    "status": [{"nativeField": "status_code",
                                "expression": "$mapEnum(fields.status_code)"}]
                  },
                  "write": {
                    "title": [{"nativeField": "summary", "expression": "$"}],
                    "status": [{"nativeField": "status_code",
                                "expression": "$mapEnum($)"}]
                  }
                },
                "B": {
                  "canonFields": {"title": {"kind": "scalar"}},
                  "read": {"title": [{"nativeField": "summary", "expression": "fields.summary"}]},
                  "write": {"title": [{"nativeField": "summary", "expression": "$"}]}
                }},
                "skipRules": [{"condition": "fields.status = 'draft'", "appliesTo": "toExternal"}]
              }}
            }
            """;

    private DSLContext dsl;
    private FlowConfigRepository repository;
    private FlowConfigService service;

    @BeforeEach
    void setUp() {
        dsl = DSL.using(dataSource(), SQLDialect.POSTGRES);
        repository = new FlowConfigRepository();
        service = new FlowConfigService(dsl, repository, new FlowConfigValidator(
                SectionSchemaRegistry.of(MappingSections.mappings(EnumDictionaryFields.none()), MappingSections.SKIP_RULES),
                DeployedConnectors.named(Set.of("own-system", "jira"))));
    }

    @Test
    void aMappingConfigurationIsSavedThroughTheOneSavePath() {
        UUID flowId = flow();

        FlowConfigSaveResult result = service.save(dsl, flowId, document(VALID), 0L);

        assertThat(result)
                .as("adding a field mapping is a configuration edit, never a code change (F3)")
                .isInstanceOf(FlowConfigSaveResult.Saved.class);
        assertThat(repository.find(dsl, flowId)).hasValueSatisfying(
                stored -> assertThat(stored.document()).isEqualTo(document(VALID)));
    }

    @Test
    void aMappingOfANonexistentFieldIsStoredRatherThanRejected() {
        UUID flowId = flow();
        String unknownField = VALID.replace("\"nativeField\": \"summary\"", "\"nativeField\": \"summaryy\"");

        FlowConfigSaveResult result = service.save(dsl, flowId, document(unknownField), 0L);

        assertThat(result)
                .as("the platform reads no external system's schema, so nothing here can tell this"
                        + " name from a correct one (MAP-17.2); sferaTasks answers the first write to"
                        + " it with a 400 naming the field, and that is where the typo surfaces")
                .isInstanceOf(FlowConfigSaveResult.Saved.class);
        assertThat(repository.find(dsl, flowId)).isPresent();
    }

    @Test
    void anIrreversibleTableIsRejectedBeforeTheRowIsWritten() {
        UUID flowId = flow();
        String collapsing = VALID.replace("\"40\": \"done\"", "\"40\": \"backlog\"");

        FlowConfigSaveResult result = service.save(dsl, flowId, document(collapsing), 0L);

        assertThat(((FlowConfigSaveResult.Rejected) result).violations())
                .as("a rule its JSON Schema cannot state is enforced by the same save (D44)")
                .extracting(ConfigViolation::source)
                .contains(MappingSections.MAPPINGS_KEY);
        assertThat(repository.find(dsl, flowId)).isEmpty();
    }

    private UUID flow() {
        UUID flowId = UUID.randomUUID();
        dsl.execute("insert into flow (id) values (?)", flowId);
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
