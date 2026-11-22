package org.tasksyncronizer.api.publicapi;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.jooq.DSLContext;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.tasksyncronizer.api.ApiErrors;
import org.tasksyncronizer.core.flowconfig.AbstractFlowConfigPostgresTest;
import org.tasksyncronizer.core.flowconfig.DeployedConnectors;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.orchestration.FlowRepository;
import org.tasksyncronizer.core.pair.EntityPairIdentity;
import org.tasksyncronizer.core.pair.EntityPairRepository;
import org.tasksyncronizer.core.pairinspection.PublicPairLookup;

import javax.sql.DataSource;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/**
 * Что публичный поиск пары отдаёт по HTTP (PUB-3 — PUB-5) — через настоящий
 * сериализатор, потому что обещание «ровно эти поля» есть свойство того, что
 * получит вызывающий, а не записи в Java.
 */
class PublicPairControllerTest extends AbstractFlowConfigPostgresTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String PAIRS = "/api/public/v1/pairs";
    private static final DeployedConnectors DEPLOYED = DeployedConnectors.named(Set.of("sferaTasks", "msTfs"));

    private static final String DOCUMENT = """
            {"sides": {"A": {"connector": "sferaTasks", "own": true},
                       "B": {"connector": "msTfs"}},
             "selections": {"task": {}}}""";

    @Test
    @DisplayName("PUB-4: элемент ответа — ровно поток, два состояния, момент и номера по системам")
    void theAnswerCarriesExactlyThePromisedFields() throws Exception {
        DSLContext dsl = DSL.using(dataSource(), SQLDialect.POSTGRES);
        String own = "SFERA-" + UUID.randomUUID();
        UUID flowId = UUID.randomUUID();
        new FlowRepository(dsl).create(flowId);
        new FlowConfigRepository().save(dsl, flowId, MAPPER.readTree(DOCUMENT), 0L);
        new EntityPairRepository().createPending(dsl,
                new EntityPairIdentity(flowId, "task", own, null), Instant.now());

        JsonNode body = body(mvc(dsl).perform(get(PAIRS)
                .param("system", "sferaTasks").param("identifier", own)), 200);

        assertThat(fieldNames(body)).containsExactlyInAnyOrder("pairs", "total");
        assertThat(body.path("total").asInt()).isEqualTo(1);
        JsonNode pair = body.path("pairs").get(0);
        assertThat(fieldNames(pair))
                .as("ни идентификатора пары, ни выборки, ни меток сторон, ни инцидентов")
                .containsExactlyInAnyOrder("flowId", "flowState", "pairState", "stateEnteredAt", "ids");
        assertThat(pair.path("flowId").asText()).isEqualTo(flowId.toString());
        assertThat(pair.path("flowState").asText()).isEqualTo("STOPPED");
        assertThat(pair.path("pairState").asText()).isEqualTo("PENDING");
        assertThat(pair.path("stateEnteredAt").isTextual())
                .as("момент — строкой ISO-8601, а не числом секунд")
                .isTrue();

        JsonNode ids = pair.path("ids");
        assertThat(ids).hasSize(2);
        assertThat(fieldNames(ids.get(0))).containsExactlyInAnyOrder("system", "id");
        assertThat(ids.get(0).path("system").asText()).isEqualTo("sferaTasks");
        assertThat(ids.get(0).path("id").asText()).isEqualTo(own);
        assertThat(ids.get(1).path("system").asText()).isEqualTo("msTfs");
        assertThat(ids.get(1).has("id"))
                .as("пустой номер стороны сериализуется как null, а не опускается")
                .isTrue();
        assertThat(ids.get(1).path("id").isNull()).isTrue();
    }

    @Test
    @DisplayName("PUB-4.5: ничего не найдено — 200, пустой список и ноль")
    void nothingFoundIsTwoHundredWithAnEmptyList() throws Exception {
        JsonNode body = body(mvc(DSL.using(dataSource(), SQLDialect.POSTGRES)).perform(get(PAIRS)
                .param("system", "msTfs").param("identifier", "NOTHING-" + UUID.randomUUID())), 200);

        assertThat(body.path("pairs").isArray()).isTrue();
        assertThat(body.path("pairs")).isEmpty();
        assertThat(body.path("total").asInt()).isZero();
    }

    @Test
    @DisplayName("PUB-3.2: система, не известная развёртыванию, — 400 UNKNOWN_SYSTEM, и ничего не читается")
    void anUnknownSystemIsRefusedBeforeAnyRead() throws Exception {
        AtomicInteger touched = new AtomicInteger();

        JsonNode body = body(mvc(untouchable(touched)).perform(get(PAIRS)
                .param("system", "jira").param("identifier", "42")), 400);

        assertThat(body.path("reason").asText()).isEqualTo("UNKNOWN_SYSTEM");
        assertThat(touched.get()).as("ни одного обращения к базе").isZero();
    }

    @Test
    @DisplayName("PUB-3.3: пустой или отсутствующий идентификатор — 400, и ничего не читается")
    void anEmptyIdentifierIsRefusedBeforeAnyRead() throws Exception {
        AtomicInteger touched = new AtomicInteger();
        MockMvc mvc = mvc(untouchable(touched));

        for (ResultActions request : List.of(
                mvc.perform(get(PAIRS).param("system", "sferaTasks").param("identifier", "   ")),
                mvc.perform(get(PAIRS).param("system", "sferaTasks")))) {
            assertThat(body(request, 400).path("reason").asText()).isEqualTo("EMPTY_IDENTIFIER");
        }
        assertThat(touched.get()).as("ни одного обращения к базе").isZero();
    }

    @Test
    @DisplayName("PUB-3.2: отсутствующее имя системы — тот же UNKNOWN_SYSTEM")
    void aMissingSystemIsAnUnknownOne() throws Exception {
        AtomicInteger touched = new AtomicInteger();

        JsonNode body = body(mvc(untouchable(touched)).perform(get(PAIRS)
                .param("identifier", "42")), 400);

        assertThat(body.path("reason").asText()).isEqualTo("UNKNOWN_SYSTEM");
        assertThat(touched.get()).isZero();
    }

    // ----------------------------------------------------------------- утилиты

    private static MockMvc mvc(DSLContext dsl) {
        return MockMvcBuilders.standaloneSetup(new PublicPairController(new PublicPairLookup(dsl), DEPLOYED))
                .setControllerAdvice(new ApiErrors())
                .build();
    }

    /** База, любое обращение к которой считается и отказывает. */
    private static DSLContext untouchable(AtomicInteger touched) {
        DataSource refusing = (DataSource) Proxy.newProxyInstance(
                DataSource.class.getClassLoader(), new Class<?>[] {DataSource.class},
                (proxy, method, args) -> {
                    touched.incrementAndGet();
                    throw new IllegalStateException("the database was reached: " + method.getName());
                });
        return DSL.using(refusing, SQLDialect.POSTGRES);
    }

    private static JsonNode body(ResultActions request, int status) throws Exception {
        MvcResult result = request.andReturn();
        assertThat(result.getResponse().getStatus())
                .as(result.getResponse().getContentAsString())
                .isEqualTo(status);
        try {
            return MAPPER.readTree(result.getResponse().getContentAsString());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static List<String> fieldNames(JsonNode node) {
        List<String> names = new java.util.ArrayList<>();
        node.fieldNames().forEachRemaining(names::add);
        return names;
    }
}
