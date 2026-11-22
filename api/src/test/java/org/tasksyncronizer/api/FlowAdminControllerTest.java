package org.tasksyncronizer.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.jooq.DSLContext;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.tasksyncronizer.core.activation.FlowActivation;
import org.tasksyncronizer.core.connector.ConnectorCapabilities;
import org.tasksyncronizer.core.connector.ConnectorException;
import org.tasksyncronizer.core.connector.InMemoryConnector;
import org.tasksyncronizer.core.flowadmin.FlowConfigRevisionRepository;
import org.tasksyncronizer.core.flowadmin.FlowLifecycleService;
import org.tasksyncronizer.core.flowadmin.FlowStateRepository;
import org.tasksyncronizer.core.flowconfig.AbstractFlowConfigPostgresTest;
import org.tasksyncronizer.core.flowconfig.DeployedConnectors;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.flowconfig.FlowConfigService;
import org.tasksyncronizer.core.flowconfig.FlowConfigValidator;
import org.tasksyncronizer.core.flowconfig.SectionSchemaRegistry;
import org.tasksyncronizer.core.initialload.Connectors;
import org.tasksyncronizer.core.orchestration.FlowJobKind;
import org.tasksyncronizer.core.orchestration.FlowJobScheduler;
import org.tasksyncronizer.core.pair.EntityPairRepository;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.ZoneOffset;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/**
 * Ресурсы поверхности и то, что через них проходит (FAPI-1…FAPI-9).
 *
 * <p>Над настоящей службой жизненного цикла и настоящей схемой, а не над
 * заглушкой: проверяется, что запрос доходит до решения и что решение
 * возвращается тем кодом, по которому вызывающий поймёт, что делать. Заглушка
 * на её месте проверяла бы, что контроллер вызвал заглушку.
 *
 * <p>Аутентификации здесь нет намеренно — она проверяется там, где живёт
 * цепочка фильтров, то есть в собранном приложении ({@code app}); {@code
 * standaloneSetup} фильтров не поднимает, и «проверка» безопасности без них
 * была бы проверкой ничего.
 */
class FlowAdminControllerTest extends AbstractFlowConfigPostgresTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String FLOWS = "/api/admin/flows";

    private static final String VALID_DOCUMENT = """
            {"sides":{"A":{"connector":"sferaTasks","own":true},"B":{"connector":"someTracker"}},\
"selections":{"task":{}}}""";

    /** Ключ {@code selections} объявлен дважды — то, что FAPI-14 отклоняет по имени. */
    private static final String DUPLICATE_KEY_DOCUMENT = """
            {"sides":{"A":{"connector":"sferaTasks","own":true},"B":{"connector":"someTracker"}},
             "selections":{"task":{}},
             "selections":{"defect":{}}}""";

    private DSLContext dsl;
    private FlowJobScheduler scheduler;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        dsl = DSL.using(dataSource(), SQLDialect.POSTGRES);
        scheduler = FlowJobScheduler.create(dataSource(), new EnumMap<>(FlowJobKind.class));
        mvc = surfaceOver(connector(), connector());
    }

    /**
     * Поверхность над настоящей службой, обслуживающей обе стороны названными
     * коннекторами. Схема и планировщик — те же, что у {@link #mvc}, поэтому
     * поток, заведённый одной поверхностью, виден другой.
     */
    private MockMvc surfaceOver(InMemoryConnector own, InMemoryConnector external) {
        FlowConfigRepository configs = new FlowConfigRepository();
        FlowConfigValidator validator =
                new FlowConfigValidator(SectionSchemaRegistry.empty(), DeployedConnectors.unknown());
        FlowLifecycleService flows = new FlowLifecycleService(
                dsl,
                configs,
                new FlowConfigService(dsl, configs, validator),
                new FlowStateRepository(),
                new FlowConfigRevisionRepository(Clock.system(ZoneOffset.UTC)),
                new EntityPairRepository(),
                new FlowActivation(
                        dsl,
                        configs,
                        scheduler,
                        Connectors.of(Map.of("sferaTasks", own, "someTracker", external)),
                        Duration.ofMinutes(3),
                        Duration.ofMinutes(1)),
                scheduler);
        // Вместе с ApiErrors: код причины есть свойство отказа, а не того,
        // каким способом отказ добрался до транспорта (FAPI-6), — а часть
        // отказов доходит исключением. Без совета над контроллером они
        // отвечали бы пустым телом, и «форма ответа» проверялась бы наполовину.
        return MockMvcBuilders.standaloneSetup(new FlowAdminController(flows))
                .setControllerAdvice(new ApiErrors())
                .build();
    }

    @AfterEach
    void close() {
        scheduler.close();
        dsl.execute("delete from scheduled_tasks");
    }

    @Test
    @DisplayName("FAPI-2.1: создание потока отдаёт его идентификатор и его расположение")
    void creatingAFlowAnswersItsIdentifier() throws Exception {
        MvcResult created = mvc.perform(post(FLOWS)).andReturn();

        assertThat(created.getResponse().getStatus()).isEqualTo(201);
        JsonNode body = json(created);
        UUID flowId = UUID.fromString(body.get("flowId").asText());
        assertThat(created.getResponse().getHeader("Location")).isEqualTo(FLOWS + "/" + flowId);
        assertThat(body.get("desiredState").asText()).isEqualTo("STOPPED");
        assertThat(body.get("configured").asBoolean()).isFalse();
        assertThat(body.get("schedule")).isEmpty();
    }

    @Test
    @DisplayName("FAPI-3 / Р5: документ, отправленный по HTTP, читается обратно без обрамления")
    void theDocumentSentOverHttpIsTheDocumentReadBack() throws Exception {
        UUID flowId = createdFlow();

        mvc.perform(configure(flowId, VALID_DOCUMENT)).andReturn();
        MvcResult read = mvc.perform(get(FLOWS + "/" + flowId + "/configuration")).andReturn();

        assertThat(read.getResponse().getStatus()).isEqualTo(200);
        assertThat(read.getResponse().getHeader("X-Flow-Config-Version")).isEqualTo("1");
        assertThat(json(read))
                .as("тело — сам документ, а не структура вокруг него: обрамление развело бы"
                        + " «документ потока» и «тело запроса» на два представления одного, и файл"
                        + " в репозитории перестал бы быть тем, что отправляется")
                .isEqualTo(MAPPER.readTree(VALID_DOCUMENT));
    }

    @Test
    @DisplayName("FAPI-3.3: отказ валидации перечисляет все нарушения")
    void aRejectedDocumentIsAnsweredWithEveryViolation() throws Exception {
        UUID flowId = createdFlow();

        MvcResult refused = mvc.perform(configure(flowId, """
                {"sides":{"A":{"connector":"sferaTasks","own":true},
                          "B":{"connector":"someTracker","own":true}},
                 "selections":{"task":{"nobodysSection":{}}}}""")).andReturn();

        assertThat(refused.getResponse().getStatus()).isEqualTo(422);
        JsonNode error = json(refused);
        assertThat(error.get("reason").asText()).isEqualTo("DOCUMENT_REJECTED");
        assertThat(error.get("violations")).hasSizeGreaterThanOrEqualTo(2);
        assertThat(mvc.perform(get(FLOWS + "/" + flowId + "/configuration")).andReturn()
                .getResponse().getStatus())
                .as("ничего не сохранено")
                .isEqualTo(404);
    }

    @Test
    @DisplayName("FAPI-3.2: подача документа активному потоку отклонена по названной причине")
    void configuringAnActiveFlowIsRefusedByName() throws Exception {
        UUID flowId = startedFlow();

        MvcResult refused = mvc.perform(configure(flowId, VALID_DOCUMENT)).andReturn();

        assertThat(refused.getResponse().getStatus()).isEqualTo(409);
        assertThat(json(refused).get("reason").asText()).isEqualTo("FLOW_IS_ACTIVE");
    }

    @Test
    @DisplayName("FAPI-4.1 / FAPI-5.1: запущенный поток читается вместе со своим расписанием")
    void aStartedFlowIsReadWithItsSchedule() throws Exception {
        UUID flowId = startedFlow();

        JsonNode view = json(mvc.perform(get(FLOWS + "/" + flowId)).andReturn());

        assertThat(view.get("desiredState").asText()).isEqualTo("ACTIVE");
        assertThat(view.get("configVersion").asLong()).isEqualTo(1L);
        assertThat(view.get("schedule"))
                .hasSize(FlowActivation.scheduledKindsFor(MAPPER.readTree(VALID_DOCUMENT)).size());
        assertThat(view.get("schedule")).allSatisfy(job -> {
            assertThat(job.get("nextExecution").asText()).isNotBlank();
            // #90: a tick failing every interval and a quiet source move no
            // watermark alike; the scheduler's count is what tells them apart.
            assertThat(job.get("failuresInARow").asInt()).isZero();
            assertThat(job.has("lastFailureAt")).isTrue();
        });
    }

    @Test
    @DisplayName("FAPI-4.4: запуск потока без конфигурации отклонён")
    void startingAnUnconfiguredFlowIsRefused() throws Exception {
        UUID flowId = createdFlow();

        MvcResult refused = mvc.perform(state(flowId, "ACTIVE")).andReturn();

        assertThat(refused.getResponse().getStatus()).isEqualTo(409);
        assertThat(json(refused).get("reason").asText()).isEqualTo("FLOW_NOT_CONFIGURED");
        assertThat(json(mvc.perform(get(FLOWS + "/" + flowId + "/state")).andReturn())
                .get("state").asText()).isEqualTo("STOPPED");
    }

    @Test
    @DisplayName("FAPI-4.3: повтор уже установленного состояния — успех, а не конфликт")
    void repeatingAStateChangeSucceeds() throws Exception {
        UUID flowId = startedFlow();

        assertThat(mvc.perform(state(flowId, "ACTIVE")).andReturn().getResponse().getStatus())
                .as("вызывающий, не получивший ответа, обязан иметь право повторить запрос")
                .isEqualTo(200);
        assertThat(mvc.perform(state(flowId, "STOPPED")).andReturn().getResponse().getStatus())
                .isEqualTo(200);
        assertThat(mvc.perform(state(flowId, "STOPPED")).andReturn().getResponse().getStatus())
                .isEqualTo(200);
    }

    @Test
    @DisplayName("FAPI-8.1: перезаписанный документ читается по версии и подаётся снова")
    void anOverwrittenDocumentIsRecoveredFromTheHistory() throws Exception {
        UUID flowId = createdFlow();
        mvc.perform(configure(flowId, VALID_DOCUMENT)).andReturn();
        mvc.perform(configure(flowId, """
                {"sides":{"A":{"connector":"sferaTasks","own":true},"B":{"connector":"someTracker"}},\
"selections":{"defect":{}}}""")).andReturn();

        JsonNode versions = json(mvc.perform(
                get(FLOWS + "/" + flowId + "/configuration/revisions")).andReturn());
        MvcResult first = mvc.perform(
                get(FLOWS + "/" + flowId + "/configuration/revisions/1")).andReturn();

        assertThat(versions).hasSize(2);
        assertThat(versions.get(0).get("version").asLong()).isEqualTo(2L);
        assertThat(json(first)).isEqualTo(MAPPER.readTree(VALID_DOCUMENT));
        assertThat(mvc.perform(configure(flowId, first.getResponse().getContentAsString()))
                .andReturn().getResponse().getStatus())
                .as("возвращённый документ подаётся снова обычным сохранением")
                .isEqualTo(200);
    }

    @Test
    @DisplayName("FAPI-13.1: документ, который сохранение приняло бы, проходит проверку без сохранения")
    void aDocumentSaveWouldAcceptPassesValidationWithoutBeingSaved() throws Exception {
        UUID flowId = createdFlow();

        MvcResult validated = mvc.perform(validate(flowId, VALID_DOCUMENT)).andReturn();

        assertThat(validated.getResponse().getStatus()).isEqualTo(200);
        assertThat(json(validated).get("valid").asBoolean()).isTrue();
        assertThat(mvc.perform(get(FLOWS + "/" + flowId + "/configuration")).andReturn()
                .getResponse().getStatus())
                .as("проверка ничего не сохраняет")
                .isEqualTo(404);
    }

    @Test
    @DisplayName("FAPI-13.2: отклонённая проверка отвечает всеми нарушениями, как и сохранение")
    void aRejectedValidationAnswersWithEveryViolation() throws Exception {
        UUID flowId = createdFlow();

        MvcResult refused = mvc.perform(validate(flowId, """
                {"sides":{"A":{"connector":"sferaTasks","own":true},
                          "B":{"connector":"someTracker","own":true}},
                 "selections":{"task":{"nobodysSection":{}}}}""")).andReturn();

        assertThat(refused.getResponse().getStatus()).isEqualTo(422);
        assertThat(json(refused).get("reason").asText()).isEqualTo("DOCUMENT_REJECTED");
        assertThat(json(refused).get("violations")).hasSizeGreaterThanOrEqualTo(2);
    }

    @Test
    @DisplayName("FAPI-13.3: проверка документа активного потока выполняется, поток продолжает работать")
    void validatingAnActiveFlowsDocumentSucceedsWithoutStoppingTheFlow() throws Exception {
        UUID flowId = startedFlow();

        MvcResult validated = mvc.perform(validate(flowId, """
                {"sides":{"A":{"connector":"sferaTasks","own":true},"B":{"connector":"someTracker"}},\
"selections":{"defect":{}}}""")).andReturn();

        assertThat(validated.getResponse().getStatus()).isEqualTo(200);
        assertThat(json(mvc.perform(get(FLOWS + "/" + flowId + "/state")).andReturn())
                .get("state").asText())
                .as("поток продолжает работать")
                .isEqualTo("ACTIVE");
    }

    @Test
    @DisplayName("FAPI-14.1: документ с дублирующимся ключом отклонён с указанием ключа, ничего не сохранено")
    void aDocumentWithADuplicateKeyIsRejectedNamingTheKey() throws Exception {
        UUID flowId = createdFlow();

        MvcResult refused = mvc.perform(configure(flowId, DUPLICATE_KEY_DOCUMENT)).andReturn();

        assertThat(refused.getResponse().getStatus()).isEqualTo(422);
        JsonNode error = json(refused);
        assertThat(error.get("reason").asText()).isEqualTo("DOCUMENT_REJECTED");
        assertThat(error.get("violations")).hasSize(1);
        assertThat(error.get("violations").get(0).get("message").asText())
                .as("ключ назван по имени, а не только сообщено о нарушении")
                .contains("selections");
        assertThat(mvc.perform(get(FLOWS + "/" + flowId + "/configuration")).andReturn()
                .getResponse().getStatus())
                .as("ничего не сохранено")
                .isEqualTo(404);
    }

    @Test
    @DisplayName("FAPI-6: тело, которое не разобрать, отвечается одинаково, каким бы путём оно ни читалось")
    void anUnreadableBodyAnswersTheSameWhicheverPathReadIt() throws Exception {
        UUID flowId = createdFlow();

        // Путь конфигурации читает тело сам, ради строгого разбора (FAPI-14);
        // путь состояния — штатным конвертером, и его отказ доходит до
        // поверхности исключением. Условие при этом одно и то же.
        MvcResult readByHand = mvc.perform(configure(flowId, "not json at all")).andReturn();
        MvcResult readByTheConverter = mvc.perform(state(flowId, "not json at all")).andReturn();

        assertThat(readByHand.getResponse().getStatus()).isEqualTo(400);
        assertThat(json(readByHand))
                .as("иначе вызывающий, ветвящийся по коду причины, получал бы два разных тела на"
                        + " одно условие — в зависимости от того, какой путь читал тело")
                .isEqualTo(json(readByTheConverter));
        assertThat(json(readByHand).get("reason").asText()).isEqualTo("MALFORMED_REQUEST");
    }

    @Test
    @DisplayName("FAPI-14.2: проверка без сохранения сообщает о том же нарушении, что и сохранение")
    void validationReportsTheSameDuplicateKeyViolationAsSave() throws Exception {
        UUID flowId = createdFlow();

        MvcResult saved = mvc.perform(configure(flowId, DUPLICATE_KEY_DOCUMENT)).andReturn();
        MvcResult validated = mvc.perform(validate(flowId, DUPLICATE_KEY_DOCUMENT)).andReturn();

        assertThat(validated.getResponse().getStatus()).isEqualTo(saved.getResponse().getStatus());
        assertThat(json(validated)).isEqualTo(json(saved));
    }

    @Test
    @DisplayName("FAPI-9.1 / FAPI-9.2: удаляется поток, за которым не стоит ни одного факта")
    void onlyAFlowWithNoConfigurationAndNoPairsIsDeleted() throws Exception {
        UUID configured = createdFlow();
        mvc.perform(configure(configured, VALID_DOCUMENT)).andReturn();

        MvcResult refused = mvc.perform(delete(FLOWS + "/" + configured)).andReturn();

        assertThat(refused.getResponse().getStatus()).isEqualTo(409);
        assertThat(json(refused).get("reason").asText()).isEqualTo("FLOW_CARRIES_SYNC_FACTS");

        UUID bare = createdFlow();
        assertThat(mvc.perform(delete(FLOWS + "/" + bare)).andReturn().getResponse().getStatus())
                .isEqualTo(204);
        assertThat(mvc.perform(get(FLOWS + "/" + bare)).andReturn().getResponse().getStatus())
                .isEqualTo(404);
    }

    @Test
    @DisplayName("FAPI-6.1: разные причины отказа различимы по коду, а не по тексту")
    void everyRefusalCarriesItsOwnReasonCode() throws Exception {
        UUID absent = UUID.randomUUID();

        MvcResult unknown = mvc.perform(get(FLOWS + "/" + absent)).andReturn();
        assertThat(unknown.getResponse().getStatus()).isEqualTo(404);
        assertThat(json(unknown).get("reason").asText()).isEqualTo("UNKNOWN_FLOW");
        assertThat(json(unknown).get("message").asText()).isNotBlank();

        UUID unserved = createdFlow();
        mvc.perform(configure(unserved, """
                {"sides":{"A":{"connector":"sferaTasks","own":true},\
"B":{"connector":"notDeployed"}},"selections":{"task":{}}}""")).andReturn();
        MvcResult refused = mvc.perform(state(unserved, "ACTIVE")).andReturn();
        assertThat(refused.getResponse().getStatus()).isEqualTo(422);
        assertThat(json(refused).get("reason").asText()).isEqualTo("UNSERVED_CONNECTOR");
    }

    @Test
    @DisplayName("FAPI-6: неизвестный поток называется неизвестным на каждом пути, включая версии")
    void anUnknownFlowIsNamedUnknownOnEveryPathThatTakesOne() throws Exception {
        UUID absent = UUID.randomUUID();
        List<String> paths = List.of(
                FLOWS + "/" + absent,
                FLOWS + "/" + absent + "/configuration",
                FLOWS + "/" + absent + "/configuration/revisions",
                FLOWS + "/" + absent + "/configuration/revisions/1",
                FLOWS + "/" + absent + "/state");

        for (String path : paths) {
            MvcResult refused = mvc.perform(get(path)).andReturn();
            assertThat(refused.getResponse().getStatus()).as("путь %s", path).isEqualTo(404);
            assertThat(json(refused).get("reason").asText())
                    .as("вызывающий, ветвящийся по машиночитаемому коду (FAPI-6), не должен узнать"
                            + " от одного пути, что потока нет, а от соседнего — что поток есть и"
                            + " не хватает лишь версии: путь %s", path)
                    .isEqualTo("UNKNOWN_FLOW");
        }
    }

    @Test
    @DisplayName("FAPI-8.1: у существующего потока отсутствующая версия остаётся отсутствующей версией")
    void anAbsentRevisionOfAFlowThatExistsIsStillNamedAnAbsentRevision() throws Exception {
        UUID flowId = createdFlow();

        MvcResult refused = mvc.perform(
                get(FLOWS + "/" + flowId + "/configuration/revisions/7")).andReturn();

        assertThat(refused.getResponse().getStatus()).isEqualTo(404);
        assertThat(json(refused).get("reason").asText()).isEqualTo("UNKNOWN_CONFIG_REVISION");
    }

    @Test
    @DisplayName("FAPI-5: перечень потоков читается целиком")
    void everyFlowOfTheDeploymentIsListed() throws Exception {
        UUID first = createdFlow();
        UUID second = createdFlow();

        JsonNode listed = json(mvc.perform(get(FLOWS)).andReturn());

        assertThat(listed).hasSizeGreaterThanOrEqualTo(2);
        assertThat(listed.findValuesAsText("flowId"))
                .contains(first.toString(), second.toString());
    }

    @Test
    @DisplayName("FAPI-6.3: текст, которым коннектор описал отказ внешней системы, наружу не идёт")
    void whatTheExternalSystemAnsweredStaysOutOfTheResponseBody() throws Exception {
        // Ровно та строка, которую строит клиентская библиотека: URI запроса
        // со строкой параметров. Коннектор её не сочиняет — он передаёт то,
        // что ему бросили.
        String whatTheLibrarySaid =
                "GET https://tracker.example/api/wit?api-version=5.0&access_token=s3cr3t failed: 401";
        UUID flowId = createdFlow();
        assertThat(mvc.perform(configure(flowId, VALID_DOCUMENT)).andReturn()
                .getResponse().getStatus()).isEqualTo(200);
        MockMvc refusing = surfaceOver(
                connector(), connector().refuseAccess(new ConnectorException(whatTheLibrarySaid)));

        MvcResult refused = refusing.perform(state(flowId, "ACTIVE")).andReturn();

        assertThat(refused.getResponse().getStatus()).isEqualTo(503);
        assertThat(json(refused).get("reason").asText()).isEqualTo("SYSTEM_UNAVAILABLE");
        assertThat(refused.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .as("вызывающему называют сторону, коннектор и тип отказа — этого хватает, чтобы"
                        + " решить «повторить позже» и найти строку журнала")
                .contains("B", "someTracker", ConnectorException.class.getSimpleName())
                .as("а сказанное внешней системой остаётся в журнале: платформа заявляет, что"
                        + " секретов не носит (N10, D90–D91), и тело ответа — не то место, где"
                        + " заявление можно нарушить")
                .doesNotContain("access_token", "s3cr3t", whatTheLibrarySaid);
    }

    // ------------------------------------------------------ отображаемое имя

    @Test
    @DisplayName("FAPI-17.2: чтение потока и перечень отдают имя; у безымянного его нет")
    void readingAFlowAndTheListCarryTheName() throws Exception {
        UUID named = createdFlow();
        UUID unnamed = createdFlow();
        String name = unique() + " Продукты";

        assertThat(mvc.perform(rename(named, "\"" + name + "\"")).andReturn()
                .getResponse().getStatus()).isEqualTo(200);

        assertThat(json(mvc.perform(get(FLOWS + "/" + named)).andReturn()).get("name").asText())
                .isEqualTo(name);
        assertThat(json(mvc.perform(get(FLOWS + "/" + unnamed)).andReturn()).get("name").isNull())
                .as("«не задано» отличимо от имени из пустой строки и на проводе")
                .isTrue();

        JsonNode list = json(mvc.perform(get(FLOWS)).andReturn());
        assertThat(list).anySatisfy(flow -> {
            assertThat(flow.get("flowId").asText()).isEqualTo(named.toString());
            assertThat(flow.get("name").asText()).isEqualTo(name);
        });
    }

    @Test
    @DisplayName("FAPI-18.1: активный поток переименовывается тем же обращением, без остановки")
    void anActiveFlowIsRenamedByTheSameRequestWithNoStopFirst() throws Exception {
        UUID flowId = startedFlow();
        String name = unique() + " Работающий";

        MvcResult renamed = mvc.perform(rename(flowId, "\"" + name + "\"")).andReturn();

        assertThat(renamed.getResponse().getStatus()).isEqualTo(200);
        JsonNode view = json(renamed);
        assertThat(view.get("name").asText()).isEqualTo(name);
        assertThat(view.get("desiredState").asText())
                .as("D127 сюда не применяется: имя не входит в конфигурационный документ")
                .isEqualTo("ACTIVE");
    }

    /**
     * Половина пары: здесь ключ ЕСТЬ и его значение — {@code null}. Вторая
     * половина — {@link #aBodyWithoutTheNameKeyIsRefusedRatherThanExecutedAsAClearing()},
     * где ключа нет вовсе, и это не снятие имени, а отказ.
     */
    @Test
    @DisplayName("FAPI-18.3: имя снимается тем же путём, значением null")
    void theNameIsClearedByTheSameResourceWithANullValue() throws Exception {
        UUID flowId = createdFlow();
        mvc.perform(rename(flowId, "\"" + unique() + " Снимаемое\"")).andReturn();

        MvcResult cleared = mvc.perform(rename(flowId, "null")).andReturn();

        assertThat(cleared.getResponse().getStatus()).isEqualTo(200);
        assertThat(json(cleared).get("name").isNull()).isTrue();
    }

    @Test
    @DisplayName("FAPI-19.1: занятое имя — 409 с кодом причины, а не 500")
    void aTakenNameIsAConflictWithAReasonCodeRatherThanAServerError() throws Exception {
        String name = unique() + " Продукты";
        mvc.perform(rename(createdFlow(), "\"" + name + "\"")).andReturn();

        MvcResult refused = mvc.perform(rename(createdFlow(), "\"" + name + "\"")).andReturn();

        assertThat(refused.getResponse().getStatus())
                .as("нарушение уникального индекса, дошедшее до вызывающего пятисотым кодом, —"
                        + " ровно то, чего FAPI-6 требует избежать")
                .isEqualTo(409);
        assertThat(json(refused).get("reason").asText()).isEqualTo("FLOW_NAME_TAKEN");
    }

    @Test
    @DisplayName("FAPI-17: пустое имя — 422 с кодом причины")
    void anEmptyNameIsRefusedWithAReasonCode() throws Exception {
        MvcResult refused = mvc.perform(rename(createdFlow(), "\"   \"")).andReturn();

        assertThat(refused.getResponse().getStatus()).isEqualTo(422);
        assertThat(json(refused).get("reason").asText()).isEqualTo("FLOW_NAME_UNUSABLE");
    }

    @Test
    @DisplayName("FAPI-18: тело без ключа name — отказ, а не снятие имени")
    void aBodyWithoutTheNameKeyIsRefusedRatherThanExecutedAsAClearing() throws Exception {
        UUID flowId = createdFlow();
        String name = unique() + " Продукты";
        mvc.perform(rename(flowId, "\"" + name + "\"")).andReturn();

        for (String body : List.of("{}", "{\"nmae\": \"Продукты\"}", "[]", "\"Продукты\"")) {
            MvcResult refused = mvc.perform(put(FLOWS + "/" + flowId + "/name")
                    .contentType("application/json").content(body)).andReturn();

            assertThat(refused.getResponse().getStatus())
                    .as("снятие имени заявляется явным null: тело %s исполнилось бы как снятие,"
                            + " ответив 200 и оставив запись в журнале", body)
                    .isEqualTo(400);
            assertThat(json(refused).get("reason").asText()).isEqualTo("MALFORMED_REQUEST");
        }

        assertThat(json(mvc.perform(get(FLOWS + "/" + flowId)).andReturn()).get("name").asText())
                .as("имя не тронуто ни одним из этих запросов")
                .isEqualTo(name);
    }

    @Test
    @DisplayName("FAPI-18: значение не строкой не приводится к строке, а отклоняется")
    void aNonStringValueIsRefusedRatherThanCoercedIntoAName() throws Exception {
        UUID flowId = createdFlow();

        MvcResult refused = mvc.perform(rename(flowId, "17")).andReturn();

        assertThat(refused.getResponse().getStatus())
                .as("имя потока стало бы тем, что получилось из приведения, а не тем, что набрали")
                .isEqualTo(400);
        assertThat(json(refused).get("reason").asText()).isEqualTo("MALFORMED_REQUEST");
    }

    @Test
    @DisplayName("FAPI-18: переименование несуществующего потока — 404 с кодом причины")
    void renamingAFlowThatDoesNotExistIsANotFoundWithAReasonCode() throws Exception {
        MvcResult refused =
                mvc.perform(rename(UUID.randomUUID(), "\"" + unique() + " Ничей\"")).andReturn();

        assertThat(refused.getResponse().getStatus()).isEqualTo(404);
        assertThat(json(refused).get("reason").asText()).isEqualTo("UNKNOWN_FLOW");
    }

    // ----------------------------------------------------------------- утилиты

    /**
     * Уникальность имени объявлена на развёртывание, а база в прогоне одна на
     * все классы тестов: без своего префикса два класса, назвавшие поток
     * одинаково, отказывали бы друг другу по причине, которой ни один из них не
     * создавал.
     */
    private static String unique() {
        return "a" + UUID.randomUUID().toString().substring(0, 8);
    }

    private static org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder rename(
            UUID flowId, String jsonNameValue) {
        return put(FLOWS + "/" + flowId + "/name")
                .contentType("application/json")
                .content("{\"name\": " + jsonNameValue + "}");
    }

    private UUID createdFlow() throws Exception {
        return UUID.fromString(json(mvc.perform(post(FLOWS)).andReturn()).get("flowId").asText());
    }

    private UUID startedFlow() throws Exception {
        UUID flowId = createdFlow();
        assertThat(mvc.perform(configure(flowId, VALID_DOCUMENT)).andReturn()
                .getResponse().getStatus()).isEqualTo(200);
        assertThat(mvc.perform(state(flowId, "ACTIVE")).andReturn()
                .getResponse().getStatus()).isEqualTo(200);
        return flowId;
    }

    private static org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder configure(
            UUID flowId, String document) {
        return put(FLOWS + "/" + flowId + "/configuration")
                .contentType("application/json")
                .content(document);
    }

    private static org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder validate(
            UUID flowId, String document) {
        return post(FLOWS + "/" + flowId + "/configuration/validate")
                .contentType("application/json")
                .content(document);
    }

    private static org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder state(
            UUID flowId, String state) {
        return put(FLOWS + "/" + flowId + "/state")
                .contentType("application/json")
                .content("{\"state\": \"" + state + "\"}");
    }

    private static JsonNode json(MvcResult result) throws Exception {
        return MAPPER.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    private static InMemoryConnector connector() {
        return InMemoryConnector.builder().capabilities(ConnectorCapabilities.builder().build()).build();
    }
}
