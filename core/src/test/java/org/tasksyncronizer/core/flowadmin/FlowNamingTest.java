package org.tasksyncronizer.core.flowadmin;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.jooq.DSLContext;
import org.jooq.SQLDialect;
import org.jooq.exception.DataAccessException;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.AfterEach;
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
import org.tasksyncronizer.core.initialload.Connectors;
import org.tasksyncronizer.core.operatorconsole.JournalAction;
import org.tasksyncronizer.core.operatorconsole.JournalEntry;
import org.tasksyncronizer.core.operatorconsole.OperatorJournal;
import org.tasksyncronizer.core.operatorconsole.StoredOperatorJournal;
import org.tasksyncronizer.core.orchestration.FlowJobKind;
import org.tasksyncronizer.core.orchestration.FlowJobScheduler;
import org.tasksyncronizer.core.pair.EntityPairRepository;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Clock;
import java.time.Duration;
import java.time.ZoneOffset;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.InstanceOfAssertFactories.type;

/**
 * Отображаемое имя потока: необязательное, задаваемое отдельным действием в
 * любой момент, уникальное в развёртывании по нормализованному значению
 * (FAPI-17…FAPI-19).
 *
 * <p>База в этом модуле одна на все классы тестов, поэтому имена здесь несут
 * случайный префикс: уникальность объявлена <b>на развёртывание</b>, и два
 * класса, назвавшие поток одинаково, отказывали бы друг другу по причине,
 * которой ни один из них не создавал.
 */
class FlowNamingTest extends AbstractFlowConfigPostgresTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final String DOCUMENT = """
            {"sides": {"A": {"connector": "sferaTasks", "own": true},
                       "B": {"connector": "someTracker"}},
             "selections": {"task": {}}}""";

    private final String unique = "n" + UUID.randomUUID().toString().substring(0, 8);

    private DSLContext dsl;
    private FlowJobScheduler scheduler;
    private OperatorJournal journal;
    private FlowLifecycleService flows;

    @BeforeEach
    void setUp() {
        dsl = DSL.using(dataSource(), SQLDialect.POSTGRES);
        scheduler = FlowJobScheduler.create(dataSource(), new EnumMap<>(FlowJobKind.class));
        journal = new StoredOperatorJournal(Clock.system(ZoneOffset.UTC));
        FlowConfigRepository configs = new FlowConfigRepository();
        flows = new FlowLifecycleService(
                dsl,
                configs,
                new FlowConfigService(dsl, configs, new FlowConfigValidator(
                        SectionSchemaRegistry.empty(), DeployedConnectors.unknown())),
                new FlowStateRepository(),
                new FlowConfigRevisionRepository(Clock.system(ZoneOffset.UTC)),
                new EntityPairRepository(),
                new FlowActivation(
                        dsl,
                        configs,
                        scheduler,
                        Connectors.of(Map.of(
                                "sferaTasks", InMemoryConnector.builder().build(),
                                "someTracker", InMemoryConnector.builder().build())),
                        Duration.ofMinutes(1),
                        Duration.ofMinutes(1)),
                scheduler,
                journal,
                "operator");
    }

    @AfterEach
    void clearSchedules() {
        scheduler.close();
        dsl.execute("delete from scheduled_tasks");
    }

    @Test
    @DisplayName("FAPI-17.1: заведённый поток имени не имеет, и это отличимо от имени из пустой строки")
    void aCreatedFlowHasNoNameAndThatIsDistinguishableFromAnEmptyOne() {
        UUID flowId = created();

        assertThat(flows.find(flowId))
                .hasValueSatisfying(summary -> assertThat(summary.name())
                        .as("«не задано» — состояние, в котором показывающая сторона вправе"
                                + " показать что-то своё (UI-22); пустая строка именем не является")
                        .isNull());

        assertThat(flows.rename(flowId, ""))
                .as("пустая строка именем не является и не принимается")
                .asInstanceOf(type(FlowAdminOutcome.FlowNameUnusable.class))
                .satisfies(refusal -> assertThat(refusal.reason()).isEqualTo("FLOW_NAME_UNUSABLE"));
        assertThat(flows.rename(flowId, "   "))
                .as("как и строка из одних пробелов: обрезанная, она и есть пустая")
                .isInstanceOf(FlowAdminOutcome.FlowNameUnusable.class);
        assertThat(flows.find(flowId)).hasValueSatisfying(
                summary -> assertThat(summary.name()).isNull());
    }

    @Test
    @DisplayName("FAPI-17.2: перечень потоков отдаёт имя")
    void theListCarriesTheName() {
        UUID named = created();
        UUID unnamed = created();
        assertThat(flows.rename(named, unique + " Продукты")).isInstanceOf(FlowAdminOutcome.Renamed.class);

        assertThat(flows.findAll())
                .filteredOn(summary -> summary.flowId().equals(named))
                .singleElement()
                .satisfies(summary -> assertThat(summary.name()).isEqualTo(unique + " Продукты"));
        assertThat(flows.findAll())
                .filteredOn(summary -> summary.flowId().equals(unnamed))
                .singleElement()
                .satisfies(summary -> assertThat(summary.name()).isNull());
    }

    @Test
    @DisplayName("FAPI-18.1: активный поток переименовывается, продолжает работать, версия документа не меняется")
    void anActiveFlowIsRenamedKeepsRunningAndItsDocumentVersionDoesNotMove() {
        UUID flowId = created();
        assertThat(flows.saveConfiguration(flowId, document()))
                .isInstanceOf(FlowAdminOutcome.ConfigurationSaved.class);
        assertThat(flows.start(flowId)).isInstanceOf(FlowAdminOutcome.Started.class);

        FlowSummary before = flows.find(flowId).orElseThrow();
        JsonNode documentBefore = flows.configurationOf(flowId).orElseThrow().document();
        assertThat(flows.rename(flowId, unique + " Активный"))
                .as("имя правят ровно тогда, когда потоков стало много и оператор в них путается,"
                        + " — а это чаще всего на ходу (D127 сюда не применяется)")
                .isInstanceOf(FlowAdminOutcome.Renamed.class);

        FlowSummary after = flows.find(flowId).orElseThrow();
        assertThat(after.name()).isEqualTo(unique + " Активный");
        assertThat(after.desiredState()).isEqualTo(FlowState.ACTIVE);
        assertThat(after.configVersion()).isEqualTo(before.configVersion());
        assertThat(after.schedule()).isEqualTo(before.schedule());
        assertThat(flows.configurationOf(flowId).orElseThrow().document())
                .isEqualTo(documentBefore);
    }

    @Test
    @DisplayName("FAPI-18.3: снятое имя возвращает поток в «имя не задано»")
    void clearingTheNameReturnsTheFlowToUnnamed() {
        UUID flowId = created();
        flows.rename(flowId, unique + " Снимаемое");

        assertThat(flows.rename(flowId, null))
                .asInstanceOf(type(FlowAdminOutcome.Renamed.class))
                .satisfies(renamed -> {
                    assertThat(renamed.previousName()).isEqualTo(unique + " Снимаемое");
                    assertThat(renamed.name()).isNull();
                });
        assertThat(flows.find(flowId).orElseThrow().name()).isNull();

        assertThat(flows.rename(created(), unique + " Снимаемое"))
                .as("снятое имя освобождено: другой поток может его занять")
                .isInstanceOf(FlowAdminOutcome.Renamed.class);
    }

    @Test
    @DisplayName("FAPI-19.1: занятое имя отклонено машиночитаемым кодом причины")
    void aTakenNameIsRefusedWithAMachineReadableReason() {
        UUID first = created();
        UUID second = created();
        flows.rename(first, unique + " Продукты");

        assertThat(flows.rename(second, unique + " Продукты"))
                .asInstanceOf(type(FlowAdminOutcome.FlowNameTaken.class))
                .satisfies(refusal -> assertThat(refusal.reason()).isEqualTo("FLOW_NAME_TAKEN"));
        assertThat(flows.find(second).orElseThrow().name())
                .as("отказ ничего не записал")
                .isNull();
    }

    @Test
    @DisplayName("FAPI-19.2: отличие только регистром или краевыми пробелами отклоняется так же")
    void aNameDifferingOnlyInCaseOrEdgeWhitespaceIsRefusedTheSameWay() {
        UUID first = created();
        flows.rename(first, unique + " Продукты");

        assertThat(flows.rename(created(), unique.toUpperCase(java.util.Locale.ROOT) + " ПРОДУКТЫ"))
                .as("«Продукты» и «продукты» оператор в перечне не различит")
                .isInstanceOf(FlowAdminOutcome.FlowNameTaken.class);
        assertThat(flows.rename(created(), "  " + unique + " Продукты  "))
                .as("краевые пробелы человек в перечне не увидит")
                .isInstanceOf(FlowAdminOutcome.FlowNameTaken.class);
        assertThat(flows.rename(created(), unique + "  Продукты"))
                .as("внутренние пробелы НЕ схлопываются: схлопывание изменило бы имя, которое"
                        + " человек увидит, а не только то, по которому сравнивают")
                .isInstanceOf(FlowAdminOutcome.Renamed.class);
    }

    @Test
    @DisplayName("FAPI-19.2: составные символы Unicode приводятся к NFC перед сравнением")
    void unicodeCompositionIsNormalisedBeforeComparison() {
        // «Й» одним символом против «И» с U+0306: две строки, выглядящие
        // одинаково и не равные побайтно.
        String composed = unique + " \u0419";
        String decomposed = unique + " \u0418\u0306";
        assertThat(composed).isNotEqualTo(decomposed);

        flows.rename(created(), composed);

        assertThat(flows.rename(created(), decomposed))
                .isInstanceOf(FlowAdminOutcome.FlowNameTaken.class);
    }

    @Test
    @DisplayName("FAPI-19.3: имя читается ровно в том виде, в каком было задано")
    void theNameReadsBackExactlyAsItWasTyped() {
        UUID flowId = created();
        String asTyped = "  " + unique + "  Продукты И Вехи  ";

        flows.rename(flowId, asTyped);

        assertThat(flows.find(flowId).orElseThrow().name())
                .as("хранится как набрано; нормализуется только то, по чему сравнивают")
                .isEqualTo(asTyped);
    }

    @Test
    @DisplayName("FAPI-19.4: два потока без имени друг другу не отказывают")
    void twoUnnamedFlowsDoNotRefuseEachOther() {
        UUID first = created();
        UUID second = created();

        assertThat(flows.saveConfiguration(first, document()))
                .isInstanceOf(FlowAdminOutcome.ConfigurationSaved.class);
        assertThat(flows.saveConfiguration(second, document()))
                .as("документы совпадают сторонами и ключами выборок, и это не коллизия имён:"
                        + " уникальность распространяется только на имена, заданные человеком")
                .isInstanceOf(FlowAdminOutcome.ConfigurationSaved.class);
        assertThat(flows.rename(first, null)).isInstanceOf(FlowAdminOutcome.Renamed.class);
        assertThat(flows.rename(second, null)).isInstanceOf(FlowAdminOutcome.Renamed.class);
    }

    @Test
    @DisplayName("FAPI-18: поток можно переименовать в его же имя")
    void aFlowMayBeRenamedToTheNameItAlreadyCarries() {
        UUID flowId = created();
        flows.rename(flowId, unique + " Продукты");

        assertThat(flows.rename(flowId, unique + " Продукты"))
                .as("вызывающий, не дождавшийся ответа, обязан иметь право повторить запрос")
                .isInstanceOf(FlowAdminOutcome.Renamed.class);
    }

    @Test
    @DisplayName("FAPI-18: переименование несуществующего потока — отказ, а не заведение потока")
    void renamingAFlowThatDoesNotExistIsARefusal() {
        assertThat(flows.rename(UUID.randomUUID(), unique + " Ничей"))
                .isInstanceOf(FlowAdminOutcome.UnknownFlow.class);
    }

    @Test
    @DisplayName("OPS-12.4: переименование попадает в журнал с прежним и новым именем")
    void aRenameIsRecordedInTheJournalWithBothNames() {
        UUID flowId = created();
        flows.rename(flowId, unique + " Первое");
        flows.rename(flowId, unique + " Второе");

        List<JournalEntry> entries = journal.of(dsl, flowId, 10);

        assertThat(entries)
                .filteredOn(entry -> entry.action() == JournalAction.FLOW_RENAMED)
                .hasSize(2);
        assertThat(entries.get(0))
                .satisfies(entry -> {
                    assertThat(entry.action()).isEqualTo(JournalAction.FLOW_RENAMED);
                    assertThat(entry.reason())
                            .as("единственное действие, после которого прежние строки журнала"
                                    + " ссылаются на имя, которого больше нет")
                            .contains(unique + " Первое")
                            .contains(unique + " Второе");
                    assertThat(entry.byAPerson()).isTrue();
                });
    }

    @Test
    @DisplayName("OPS-12.4: отклонённое переименование в журнал не попадает")
    void aRefusedRenameIsNotRecorded() {
        UUID first = created();
        UUID second = created();
        flows.rename(first, unique + " Занятое");

        flows.rename(second, unique + " Занятое");

        assertThat(journal.of(dsl, second, 10))
                .as("журнал говорит, что произошло, а не что просили")
                .noneMatch(entry -> entry.action() == JournalAction.FLOW_RENAMED);
    }

    @Test
    @DisplayName("FAPI-17: схема не принимает имени, которое отвергает читающая сторона")
    void theSchemaRefusesEveryNameTheReadingSideRefuses() {
        UUID flowId = created();

        // Путь не гипотетический: строку правит и рука по runbook'у, а имя,
        // записанное мимо поверхности, ничем не отличается от принятого ею.
        // Прошло бы оно — и на нём падал бы не этот поток, а весь перечень:
        // одна несобираемая запись валит findAll() целиком.
        assertThatThrownBy(() -> dsl.execute(
                "update flow set name = E'\t' where id = ?", flowId))
                .as("односоставный btrim обрезает только пробел, а String.isBlank() —"
                        + " любой пробельный символ; разойдясь, два написания одного правила"
                        + " дают строку, которую схема принимает, а чтение отвергает")
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("flow_name_is_not_blank");
        assertThatThrownBy(() -> dsl.execute(
                "update flow set name = E'\u0001' where id = ?", flowId))
                .as("управляющий символ пробельным по POSIX не считается, а Java считает"
                        + " U+001C..U+001F пробельными — ограничение покрывает и то и другое")
                .isInstanceOf(DataAccessException.class);

        assertThat(flows.findAll())
                .as("перечень собирается: строки, на которой он падает, схема породить не может")
                .isNotEmpty();
    }

    @Test
    @DisplayName("FAPI-17: имя, которое схема не приняла, отвечает названной причиной, а не пятисотым кодом")
    void aNameTheSchemaRefusesComesBackAsANamedRefusal() {
        UUID flowId = created();

        // Зазор между двумя написаниями: isBlank() эту строку пропускает
        // (U+0001 пробельным в Java не считается), ограничение — нет.
        assertThat(flows.rename(flowId, "\u0001"))
                .asInstanceOf(type(FlowAdminOutcome.FlowNameUnusable.class))
                .satisfies(refusal -> assertThat(refusal.reason()).isEqualTo("FLOW_NAME_UNUSABLE"));
        assertThat(flows.find(flowId)).hasValueSatisfying(
                summary -> assertThat(summary.name()).isNull());
    }

    private UUID created() {
        return ((FlowAdminOutcome.Created) flows.create()).flowId();
    }

    private static JsonNode document() {
        try {
            return MAPPER.readTree(DOCUMENT);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
