package org.tasksyncronizer.core.flowconfig;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.jooq.DSLContext;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.OptionalLong;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The storage half of the configuration document: reading it back as it was
 * written, and the compare-and-set on {@code config_version} that gives two
 * concurrent editors a definite outcome (§8.3).
 *
 * <p>The repository validates nothing — validation is the save path's, and it
 * runs before this class is ever reached (D11).
 */
class FlowConfigRepositoryTest extends AbstractFlowConfigPostgresTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private DSLContext dsl;
    private FlowConfigRepository repository;

    @BeforeEach
    void setUp() {
        dsl = DSL.using(dataSource(), SQLDialect.POSTGRES);
        repository = new FlowConfigRepository();
    }

    @Test
    void storedDocumentIsReadBackAsWritten() {
        UUID flowId = flowWithoutConfiguration();
        JsonNode document = document("{\"sides\":{\"A\":{\"connector\":\"own\",\"own\":true},"
                + "\"B\":{\"connector\":\"jira\"}},\"selections\":{\"task\":{}}}");

        repository.save(dsl, flowId, document, 0L);

        assertThat(repository.find(dsl, flowId))
                .hasValueSatisfying(stored -> {
                    assertThat(stored.document()).isEqualTo(document);
                    assertThat(stored.version()).isEqualTo(1L);
                });
    }

    @Test
    void unconfiguredFlowHasNoDocumentButHasAVersionToSaveAgainst() {
        UUID flowId = flowWithoutConfiguration();

        assertThat(repository.find(dsl, flowId)).isEmpty();
        assertThat(repository.versionOf(dsl, flowId)).hasValue(0L);
    }

    @Test
    void unknownFlowHasNoVersion() {
        assertThat(repository.versionOf(dsl, UUID.randomUUID())).isEmpty();
    }

    @Test
    void eachAcceptedSaveAdvancesTheVersion() {
        UUID flowId = flowWithoutConfiguration();

        OptionalLong first = repository.save(dsl, flowId, document("{\"selections\":{}}"), 0L);
        OptionalLong second = repository.save(dsl, flowId, document("{\"selections\":{\"task\":{}}}"), 1L);

        assertThat(first).hasValue(1L);
        assertThat(second).hasValue(2L);
    }

    @Test
    void saveAgainstAStaleVersionIsRejectedAndChangesNothing() {
        UUID flowId = flowWithoutConfiguration();
        JsonNode stored = document("{\"selections\":{\"task\":{}}}");
        repository.save(dsl, flowId, stored, 0L);

        OptionalLong rejected = repository.save(dsl, flowId, document("{\"selections\":{\"bug\":{}}}"), 0L);

        assertThat(rejected).isEmpty();
        assertThat(repository.find(dsl, flowId))
                .hasValueSatisfying(current -> {
                    assertThat(current.document()).isEqualTo(stored);
                    assertThat(current.version()).isEqualTo(1L);
                });
    }

    @Test
    void everyConfiguredFlowIsReadInOneQueryAndAnUnconfiguredOneIsNotThere() {
        UUID configured = flowWithoutConfiguration();
        UUID alsoConfigured = flowWithoutConfiguration();
        UUID never = flowWithoutConfiguration();
        repository.save(dsl, configured, document("{\"selections\":{\"task\":{}}}"), 0L);
        repository.save(dsl, alsoConfigured, document("{\"selections\":{\"bug\":{}}}"), 0L);

        assertThat(repository.allConfigured(dsl))
                .as("a caller that needs every flow's document — which connectors each spans is"
                        + " written in its envelope and nowhere else — reads them together rather"
                        + " than one query per flow over rows a listing already returned")
                .extracting(StoredFlowConfig::flowId)
                .contains(configured, alsoConfigured)
                .doesNotContain(never);
        assertThat(repository.allConfigured(dsl))
                .filteredOn(stored -> stored.flowId().equals(configured))
                .singleElement()
                .satisfies(stored -> {
                    assertThat(stored.document()).isEqualTo(document("{\"selections\":{\"task\":{}}}"));
                    assertThat(stored.version()).isEqualTo(1L);
                });
    }

    private UUID flowWithoutConfiguration() {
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
