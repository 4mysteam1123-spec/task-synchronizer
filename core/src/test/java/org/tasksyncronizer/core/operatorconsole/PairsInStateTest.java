package org.tasksyncronizer.core.operatorconsole;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.flowadmin.FlowStateRepository;
import org.tasksyncronizer.core.links.PendingOperations;
import org.tasksyncronizer.core.pair.EntityPairRepository;
import org.tasksyncronizer.core.pair.PairState;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Раскладка пар по состояниям на панели хода синхронизации называет числа, а
 * карточка адресуется идентификатором пары (UI-15) — значит между ними обязан
 * быть перечень, иначе переход из числа вести некуда (OPS-19).
 *
 * <p>Строка застрявшего ожидания — это тот же перечень в состоянии
 * {@code DEFERRED}: у каждой такой пары называется момент, с которого она ждёт
 * дольше всего, — то же, что отдаёт {@code v_deferred_stuck} тому, кто пришёл с
 * {@code psql}.
 */
class PairsInStateTest extends AbstractOperatorConsolePostgresTest {

    private static final Instant NOON = Instant.parse("2026-09-07T12:00:00Z");

    private final ConsoleService console = new ConsoleService(
            dsl(), new SyncIncidentRepository(), new ResolutionRepository(),
            new StoredOperatorJournal(Clock.systemUTC()), new FlowStateRepository(),
            "operator", Clock.systemUTC());

    @Test
    @DisplayName("OPS-19: пары потока в названном состоянии, с моментом входа в него")
    void thePairsOfAFlowInOneState() {
        UUID flowId = newFlow();
        UUID deferred = newPair(flowId, "OWN-1");
        newPair(flowId, "OWN-2");
        new EntityPairRepository().updateState(dsl(), deferred, PairState.PENDING,
                PairState.DEFERRED, PairState.PENDING, null, NOON);

        List<PairInState> pairs = console.pairsInState(flowId, PairState.DEFERRED, 50);

        assertThat(pairs).singleElement().satisfies(pair -> {
            assertThat(pair.pairId()).isEqualTo(deferred);
            assertThat(pair.externalIdA()).isEqualTo("OWN-1");
            assertThat(pair.stateEnteredAt()).isEqualTo(NOON);
        });
    }

    @Test
    @DisplayName("OPS-19: у отложенной пары назван момент, с которого она ждёт дольше всего")
    void aDeferredPairNamesHowLongItHasBeenWaiting() {
        UUID flowId = newFlow();
        UUID pairId = newPair(flowId, "OWN-3");
        new EntityPairRepository().updateState(dsl(), pairId, PairState.PENDING,
                PairState.DEFERRED, PairState.PENDING, null, NOON);
        new PendingOperations().record(dsl(), pairId, "link:B:WI-9", NOON.minusSeconds(3600));
        new PendingOperations().record(dsl(), pairId, "link:B:WI-10", NOON);

        assertThat(console.pairsInState(flowId, PairState.DEFERRED, 50))
                .singleElement()
                .satisfies(pair -> assertThat(pair.waitingSince())
                        .isEqualTo(NOON.minusSeconds(3600)));
    }

    @Test
    @DisplayName("Ожидание берётся по парам страницы, и берётся именно своё")
    void eachPageRowCarriesItsOwnWait() {
        UUID flowId = newFlow();
        UUID first = newPair(flowId, "OWN-7");
        UUID second = newPair(flowId, "OWN-8");
        new EntityPairRepository().updateState(dsl(), first, PairState.PENDING,
                PairState.DEFERRED, PairState.PENDING, null, NOON.minusSeconds(60));
        new EntityPairRepository().updateState(dsl(), second, PairState.PENDING,
                PairState.DEFERRED, PairState.PENDING, null, NOON);
        new PendingOperations().record(dsl(), first, "link:B:WI-11", NOON.minusSeconds(7200));
        new PendingOperations().record(dsl(), second, "link:B:WI-12", NOON.minusSeconds(60));

        // Страница в одну строку: ожидания спрашиваются про её пары, поэтому
        // подпись второй пары не должна ни попасть в строку первой, ни быть
        // прочитанной вовсе.
        assertThat(console.pairsInState(flowId, PairState.DEFERRED, 1))
                .singleElement()
                .satisfies(pair -> {
                    assertThat(pair.pairId()).isEqualTo(first);
                    assertThat(pair.waitingSince()).isEqualTo(NOON.minusSeconds(7200));
                });
    }

    @Test
    @DisplayName("Перечень ограничен: раскладка называет число, а перечень — не выгрузка")
    void theListingIsBounded() {
        UUID flowId = newFlow();
        newPair(flowId, "OWN-4");
        newPair(flowId, "OWN-5");
        newPair(flowId, "OWN-6");

        assertThat(console.pairsInState(flowId, PairState.PENDING, 2)).hasSize(2);
    }
}
