package org.tasksyncronizer.core.enumdictionary;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.jooq.DSLContext;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.flowconfig.AbstractFlowConfigPostgresTest;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The three edits of a dictionary value and what each one costs (ENM-7, ENM-8).
 *
 * <p>They are not equally cheap, and the difference is not danger but reach.
 * Adding puts a value in the canon for the first time and touches no existing
 * pair. Changing the canonical half rewrites the canonical value of every pair
 * that ever went through that row. Removing sends every record holding that
 * native value to its {@code onUnmapped} policy. The second and third are
 * latent today — a change to a paired record is detected and passed over
 * (CD-19) — so they would surface on the day applying changes ships, months
 * from the edit and unattributable to it.
 */
class EnumDictionaryServiceTest extends AbstractFlowConfigPostgresTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final ConnectorPair PAIR = ConnectorPair.of("sferaTasks", "msTfs");

    private final EnumDictionaryRepository repository = new EnumDictionaryRepository();
    private final List<ConfiguredFlow> flows = new ArrayList<>();
    private DSLContext dsl;
    private EnumDictionaryService service;

    @BeforeEach
    void clean() {
        dsl = DSL.using(dataSource(), SQLDialect.POSTGRES);
        dsl.execute("delete from enum_dictionary");
        flows.clear();
        service = new EnumDictionaryService(dsl, repository, pass -> List.copyOf(flows), Clock.systemUTC());
    }

    @Test
    @DisplayName("ENM-7.1: значение добавляется при работающем потоке пары")
    void addingAValueDoesNotRequireStoppingAnything() {
        flows.add(flow(true, documentDeclaring("status", false)));

        service.add(PAIR, "status", entry("Active", "in_progress"));

        assertThat(repository.entriesOf(dsl, PAIR, "status"))
                .as("это и есть назначение справочника: новое значение внешней системы доезжает до"
                        + " работающей синхронизации, а не ждёт цикла стоп → замена → старт (D127)")
                .hasSize(1);
    }

    @Test
    @DisplayName("ENM-8.1: изменение и удаление отклоняются, пока поток пары активен")
    void changingAndRemovingRefuseWhileAnyFlowOfThePairIsActive() {
        UUID active = UUID.randomUUID();
        flows.add(flow(active, true, documentDeclaring("status", false)));
        service.add(PAIR, "status", entry("Active", "in_progress"));

        assertThatThrownBy(() -> service.change(PAIR, "status", "Active", "msTfs",
                entry("Active", "review")))
                .isInstanceOf(EnumDictionaryEditRefusedException.class)
                .hasMessageContaining(active.toString());
        assertThatThrownBy(() -> service.remove(PAIR, "status", "Active", "msTfs"))
                .isInstanceOf(EnumDictionaryEditRefusedException.class)
                .hasMessageContaining(active.toString());
    }

    @Test
    @DisplayName("ENM-8.1: остановленные потоки пары правку пропускают")
    void bothPassOnceEveryFlowOfThePairIsStopped() {
        flows.add(flow(false, documentDeclaring("status", false)));
        service.add(PAIR, "status", entry("Active", "in_progress"));

        service.change(PAIR, "status", "Active", "msTfs", entry("Active", "review"));
        assertThat(repository.entriesOf(dsl, PAIR, "status"))
                .singleElement()
                .satisfies(value -> assertThat(value.canonValue()).isEqualTo("review"));

        service.remove(PAIR, "status", "Active", "msTfs");
        assertThat(repository.entriesOf(dsl, PAIR, "status")).isEmpty();
    }

    @Test
    @DisplayName("ENM-8.1: активный поток ДРУГОЙ пары правке не мешает")
    void aFlowOfAnotherPairIsNoReasonToRefuse() {
        flows.add(flow(true, document("sferaTasks", "jira", "status", false)));
        service.add(PAIR, "status", entry("Active", "in_progress"));

        service.remove(PAIR, "status", "Active", "msTfs");

        assertThat(repository.entriesOf(dsl, PAIR, "status")).isEmpty();
    }

    @Test
    @DisplayName("ENM-8.2: удаление по коду поля отклоняется, пока на него опирается документ")
    void removingAWholeFieldRefusesWhileADocumentNamesIt() {
        flows.add(flow(false, documentDeclaring("status", false)));
        service.add(PAIR, "status", entry("Active", "in_progress"));

        assertThatThrownBy(() -> service.removeField(PAIR, "status"))
                .as("документ объявляет поле enum и берёт его значения отсюда; вычистить их значит"
                        + " отправить каждую запись в политику несопоставленного значения")
                .isInstanceOf(EnumDictionaryEditRefusedException.class)
                .hasMessageContaining("status");

        flows.clear();
        service.removeField(PAIR, "status");
        assertThat(repository.entriesOf(dsl, PAIR, "status")).isEmpty();
    }

    @Test
    @DisplayName("MAP-3.9: код поля, объявленный инлайн, в справочник не принимается")
    void aFieldDeclaredInlineByAStoredDocumentIsRefusedByTheDictionary() {
        flows.add(flow(false, documentDeclaring("status", true)));

        assertThatThrownBy(() -> service.add(PAIR, "status", entry("Active", "in_progress")))
                .as("без этой половины проверки коллизия возникает после сохранения документа и не"
                        + " сообщается никем; обе половины называют код поля, а не таблицу")
                .isInstanceOf(EnumDictionaryEditRefusedException.class)
                .hasMessageContaining("status");
    }

    @Test
    @DisplayName("ENM-3: отказ хранилища доходит до вызывающего, а не теряется")
    void anEntryClaimingAnOccupiedHalfIsRefused() {
        flows.add(flow(false, documentDeclaring("status", false)));
        service.add(PAIR, "status", entry("Active", "in_progress"));

        assertThatThrownBy(() -> service.add(PAIR, "status", entry("Resolved", "in_progress")))
                .isInstanceOf(RuntimeException.class);
    }

    @Test
    @DisplayName("ENM-8: правка, не попавшая ни в одну строку, отличима от сработавшей")
    void anEditMatchingNoRowIsDistinguishableFromOneThatLanded() {
        flows.add(flow(false, documentDeclaring("status", false)));
        service.add(PAIR, "status", entry("Active", "in_progress"));

        assertThat(service.change(PAIR, "status", "Actve", "msTfs", entry("Active", "done")))
                .as("опечатка в нативном значении не находит строки; счётчик — единственное, чем"
                        + " это отличается от сработавшей правки, и поверхность, ради которой этот"
                        + " метод так устроен (ENM-10), иначе показала бы успех")
                .isZero();
        assertThat(service.change(PAIR, "status", "Active", "sferaTasks", entry("Active", "done")))
                .as("та же строка, но названная не той половиной пары: значение принадлежит TFS,"
                        + " а спрошено оно у «Сферы»")
                .isZero();

        assertThat(service.change(PAIR, "status", "Active", "msTfs", entry("Active", "done")))
                .isOne();
        assertThat(service.remove(PAIR, "status", "Actve", "msTfs")).isZero();
        assertThat(service.remove(PAIR, "status", "Active", "msTfs")).isOne();
    }

    @Test
    @DisplayName("ENM-2: половины кладутся по названной системе, а не по порядку аргументов")
    void theHalvesAreOrderedByTheSystemNamedRatherThanByThePositionWrittenIn() {
        EnumDictionaryEntry named = EnumDictionaryEntry.of(
                PAIR, "sferaTasks", "in_progress", "Active", "in_progress");

        assertThat(named.nativeFor(PAIR, "msTfs"))
                .as("оператор держит в руках значение и систему, из которой оно взято;"
                        + " лексикографический порядок пары — дело хранилища")
                .isEqualTo("Active");
        assertThat(named)
                .as("та же строка, названная с другой стороны")
                .isEqualTo(EnumDictionaryEntry.of(PAIR, "msTfs", "Active", "in_progress", "in_progress"));
        assertThatThrownBy(() -> EnumDictionaryEntry.of(
                PAIR, "jira", "Active", "in_progress", "in_progress"))
                .as("система, которой в паре нет, — это не третья половина, а ошибка адреса")
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("jira");
    }

    private static EnumDictionaryEntry entry(String tfsValue, String sferaValue) {
        // The halves go in named by the system each came from; which of them
        // is the pair's first is the factory's business, not the caller's.
        return EnumDictionaryEntry.of(PAIR, "msTfs", tfsValue, sferaValue, sferaValue);
    }

    private static ConfiguredFlow flow(boolean active, JsonNode document) {
        return flow(UUID.randomUUID(), active, document);
    }

    private static ConfiguredFlow flow(UUID id, boolean active, JsonNode document) {
        return new ConfiguredFlow(id, active, document);
    }

    private static JsonNode documentDeclaring(String canonField, boolean inline) {
        return document("sferaTasks", "msTfs", canonField, inline);
    }

    private static JsonNode document(String own, String external, String canonField, boolean inline) {
        String enumMap = inline
                ? "\"enumMap\": {\"" + canonField + "\": {\"Active\": \"in_progress\"}},"
                : "";
        try {
            return MAPPER.readTree("""
                    {
                      "sides": {"A": {"connector": "%s", "own": true}, "B": {"connector": "%s"}},
                      "selections": {"task": {"mappings": {"B": {
                        %s
                        "canonFields": {"%s": {"kind": "enum",
                          "onUnmapped": {"policy": "incident", "code": "VALUE_NOT_MAPPED"}}},
                        "read": {"%s": [{"nativeField": "State", "expression": "$mapEnum(State)"}]}
                      }}}}
                    }
                    """.formatted(own, external, enumMap, canonField, canonField));
        } catch (Exception e) {
            throw new IllegalArgumentException(e);
        }
    }
}
