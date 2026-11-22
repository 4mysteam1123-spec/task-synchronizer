package org.tasksyncronizer.core.flowadmin;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.jooq.DSLContext;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.flowconfig.AbstractFlowConfigPostgresTest;
import org.tasksyncronizer.core.orchestration.FlowRepository;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * FAPI-8: каждое принятое сохранение документа сохраняется навсегда, и это
 * единственный способ вернуть перезаписанный документ.
 */
class FlowConfigRevisionRepositoryTest extends AbstractFlowConfigPostgresTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Instant WHEN = Instant.parse("2026-09-02T10:15:30Z");

    private DSLContext dsl;
    private FlowConfigRevisionRepository revisions;

    @BeforeEach
    void setUp() {
        dsl = DSL.using(dataSource(), SQLDialect.POSTGRES);
        revisions = new FlowConfigRevisionRepository(Clock.fixed(WHEN, ZoneOffset.UTC));
    }

    @Test
    @DisplayName("FAPI-8.1: перезаписанный документ читается по своей версии")
    void anOverwrittenDocumentIsReadBackByItsVersion() {
        UUID flowId = newFlow();
        JsonNode first = document("{\"selections\": {\"task\": {}}}");
        JsonNode second = document("{\"selections\": {\"defect\": {}}}");

        revisions.record(dsl, flowId, 1L, first);
        revisions.record(dsl, flowId, 2L, second);

        assertThat(revisions.find(dsl, flowId, 1L))
                .as("история существует ради одной операции — вернуть перезаписанный документ")
                .hasValueSatisfying(revision -> {
                    assertThat(revision.version()).isEqualTo(1L);
                    assertThat(revision.document()).isEqualTo(first);
                    assertThat(revision.createdAt()).isEqualTo(WHEN);
                });
        assertThat(revisions.find(dsl, flowId, 2L))
                .hasValueSatisfying(revision -> assertThat(revision.document()).isEqualTo(second));
    }

    @Test
    @DisplayName("FAPI-8: список версий потока читается от новой к старой")
    void theVersionsOfAFlowAreListedNewestFirst() {
        UUID flowId = newFlow();
        revisions.record(dsl, flowId, 1L, document("{\"a\": 1}"));
        revisions.record(dsl, flowId, 2L, document("{\"a\": 2}"));
        revisions.record(dsl, flowId, 3L, document("{\"a\": 3}"));

        assertThat(revisions.versionsOf(dsl, flowId))
                .extracting(FlowConfigRevisionSummary::version)
                .containsExactly(3L, 2L, 1L);
    }

    @Test
    @DisplayName("FAPI-8: история одного потока не видна другому")
    void theHistoryOfOneFlowIsNotTheHistoryOfAnother() {
        UUID mine = newFlow();
        UUID yours = newFlow();
        revisions.record(dsl, mine, 1L, document("{\"mine\": true}"));

        assertThat(revisions.versionsOf(dsl, yours)).isEmpty();
        assertThat(revisions.find(dsl, yours, 1L)).isEmpty();
    }

    @Test
    @DisplayName("FAPI-8: append-only — одна версия записывается один раз")
    void oneVersionIsRecordedExactlyOnce() {
        UUID flowId = newFlow();
        revisions.record(dsl, flowId, 1L, document("{\"a\": 1}"));

        assertThatThrownBy(() -> revisions.record(dsl, flowId, 1L, document("{\"a\": \"rewritten\"}")))
                .as("версия продвигается сравнением-с-присвоением (FC-7), поэтому вторая запись той"
                        + " же версии означала бы, что одно из двух сохранений потерялось")
                .isInstanceOf(RuntimeException.class);
        assertThat(revisions.find(dsl, flowId, 1L))
                .hasValueSatisfying(revision ->
                        assertThat(revision.document().path("a").asInt()).isEqualTo(1));
    }

    private UUID newFlow() {
        UUID flowId = UUID.randomUUID();
        new FlowRepository(dsl).create(flowId);
        return flowId;
    }

    private static JsonNode document(String json) {
        try {
            return MAPPER.readTree(json);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
