package org.tasksyncronizer.core.enumdictionary;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.jooq.DSLContext;
import org.jooq.ExecuteContext;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.jooq.impl.DefaultConfiguration;
import org.jooq.impl.DefaultExecuteListener;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.flowconfig.AbstractFlowConfigPostgresTest;
import org.tasksyncronizer.core.flowconfig.FlowConfigEnvelope;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.mapping.EnumDictionary;

import java.time.Clock;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * ENM-9: what a tick loads is loaded once and does not outlive the tick.
 *
 * <p>The two halves are one decision seen from either side. Loading once is
 * what keeps a cycle over a few hundred records from issuing a query per value
 * while holding the flow's advisory lock; not outliving the tick is what makes
 * a value added to a running flow's dictionary visible at all (ENM-7). A cache
 * that survived the tick would turn the second into "restart the process", and
 * the whole capability with it.
 *
 * <p>A tick is the {@link DSLContext} the job was handed, whose lifetime is
 * exactly one job's — so the test uses two contexts for two ticks, which is
 * what {@code FlowLock} really does.
 */
class DictionaryLifetimeTest extends AbstractFlowConfigPostgresTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final ConnectorPair PAIR = ConnectorPair.of("sferaTasks", "msTfs");

    private final EnumDictionaryRepository repository = new EnumDictionaryRepository();
    private final AtomicInteger dictionaryReads = new AtomicInteger();
    private EnumDictionaries dictionaries;
    private EnumDictionaryService service;

    @BeforeEach
    void clean() {
        DSL.using(dataSource(), SQLDialect.POSTGRES).execute("delete from enum_dictionary");
        dictionaryReads.set(0);
        dictionaries = new StoredEnumDictionaries(repository);
        service = new EnumDictionaryService(
                DSL.using(dataSource(), SQLDialect.POSTGRES), repository,
                pass -> List.of(), Clock.systemUTC());
    }

    @Test
    @DisplayName("ENM-9.1: значение, добавленное между тактами, резолвится следующим тактом")
    void aValueAddedBetweenTicksResolvesOnTheNextOne() {
        service.add(PAIR, "actualSprint",
                EnumDictionaryEntry.of(
                        PAIR, "msTfs", "MILESTONES\\2026\\Q3", "SPR-2026-Q3", "SPR-2026-Q3"));

        DSLContext firstTick = tick();
        assertThat(dictionaryOf(firstTick).translationOf("actualSprint").toCanon())
                .containsEntry("MILESTONES\\2026\\Q3", "SPR-2026-Q3");

        service.add(PAIR, "actualSprint",
                EnumDictionaryEntry.of(
                        PAIR, "msTfs", "MILESTONES\\2026\\Q4", "SPR-2026-Q4", "SPR-2026-Q4"));

        assertThat(dictionaryOf(tick()).translationOf("actualSprint").toCanon())
                .as("no process restart and no flow restart: the previous tick simply carried"
                        + " nothing forward (ENM-9)")
                .containsEntry("MILESTONES\\2026\\Q4", "SPR-2026-Q4");
    }

    @Test
    @DisplayName("ENM-9: за один такт один код поля читается из хранилища один раз")
    void oneFieldIsReadOncePerTickHoweverManyRecordsAskForIt() {
        service.add(PAIR, "status", EnumDictionaryEntry.of(PAIR, "msTfs", "Active", "in_progress", "in_progress"));

        DSLContext tick = tick();
        EnumDictionary dictionary = dictionaryOf(tick);
        for (int record = 0; record < 50; record++) {
            assertThat(dictionary.translationOf("status").toCanon())
                    .containsEntry("Active", "in_progress");
        }

        assertThat(dictionaryReads.get())
                .as("a query per value per record would be thousands of point queries a cycle,"
                        + " issued while the flow's advisory lock is held")
                .isEqualTo(1);

        dictionaryOf(tick).translationOf("priority");
        assertThat(dictionaryReads.get())
                .as("loading is lazy per canonical field: a pair may record a hundred and thirty-six"
                        + " of them while a tick touches twenty")
                .isEqualTo(2);
    }

    @Test
    @DisplayName("ENM-6.1: каждая сторона читает свою половину строки")
    void eachSideReadsItsOwnHalfOfTheSameRow() {
        service.add(PAIR, "status", EnumDictionaryEntry.of(PAIR, "msTfs", "Active", "in_progress", "in_progress"));

        DSLContext tick = tick();
        FlowConfigEnvelope flow = envelope();

        assertThat(dictionaries.forSide(tick, flow, SideLabel.B).translationOf("status").toCanon())
                .as("side B is served by msTfs, whose spelling is 'Active'")
                .containsEntry("Active", "in_progress");
        assertThat(dictionaries.forSide(tick, flow, SideLabel.A).translationOf("status").toCanon())
                .as("side A is served by sferaTasks, whose spelling is the canonical one here (D122)")
                .containsEntry("in_progress", "in_progress");
    }

    @Test
    @DisplayName("ENM-6: поток, обе стороны которого — один коннектор, справочника пары не адресует")
    void aFlowWhoseSidesNameOneConnectorAddressesNoDictionary() {
        service.add(PAIR, "status", EnumDictionaryEntry.of(PAIR, "msTfs", "Active", "in_progress", "in_progress"));

        FlowConfigEnvelope oneSystem = FlowConfigEnvelope.of(document("sferaTasks", "sferaTasks"));

        assertThat(dictionaries.forSide(tick(), oneSystem, SideLabel.A)
                .translationOf("status").isEmpty())
                .as("a row would carry that system's values in both halves and nothing could tell"
                        + " them apart; such a flow declares its correspondences inline")
                .isTrue();
    }

    @Test
    @DisplayName("ENM-9: сторона, спрошенная дважды за такт, отдаёт тот же справочник")
    void askingForOneSideTwiceWithinATickAnswersWithTheSameDictionary() {
        DSLContext tick = tick();
        FlowConfigEnvelope flow = envelope();

        EnumDictionary first = dictionaries.forSide(tick, flow, SideLabel.B);
        EnumDictionary again = dictionaries.forSide(tick, flow, SideLabel.B);

        assertThat(again)
                .as("создание записи спрашивает обе стороны на каждую запись, а фаза ссылок — по"
                        + " разу на сущность; новый экземпляр на каждый вызов означал бы"
                        + " аллокацию на запись и два прохода через единственный на узел монитор"
                        + " слабой карты, тогда как за этим ключом уже всё загружено")
                .isSameAs(first);
        assertThat(dictionaries.forSide(tick, flow, SideLabel.A))
                .as("две стороны читают одну строку с разных концов, поэтому это разные ключи")
                .isNotSameAs(first);
        assertThat(dictionaries.forSide(tick(), flow, SideLabel.B))
                .as("а другой такт — другой справочник, иначе значение, добавленное между"
                        + " тактами, не доехало бы (ENM-9)")
                .isNotSameAs(first);
    }

    private EnumDictionary dictionaryOf(DSLContext tick) {
        return dictionaries.forSide(tick, envelope(), SideLabel.B);
    }

    /** A context that counts what it reads out of the dictionary — one per tick. */
    private DSLContext tick() {
        DefaultConfiguration configuration = new DefaultConfiguration();
        configuration.set(dataSource());
        configuration.set(SQLDialect.POSTGRES);
        configuration.set(() -> new DefaultExecuteListener() {
            @Override
            public void executeStart(ExecuteContext context) {
                if (context.sql() != null && context.sql().contains("enum_dictionary")) {
                    dictionaryReads.incrementAndGet();
                }
            }
        });
        return DSL.using(configuration);
    }

    private static FlowConfigEnvelope envelope() {
        return FlowConfigEnvelope.of(document("sferaTasks", "msTfs"));
    }

    private static JsonNode document(String a, String b) {
        try {
            return MAPPER.readTree("""
                    {
                      "sides": {"A": {"connector": "%s", "own": true}, "B": {"connector": "%s"}},
                      "selections": {"task": {}}
                    }
                    """.formatted(a, b));
        } catch (Exception e) {
            throw new IllegalArgumentException(e);
        }
    }
}
