package org.tasksyncronizer.core.pairinspection;

import org.tasksyncronizer.core.flowadmin.FlowState;
import org.tasksyncronizer.core.pair.PairState;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Одна пара, найденная по системе и идентификатору (PUB-4).
 *
 * <p><b>Ничего, кроме того, что ответ обещает, — по построению.</b> Ни
 * идентификатора пары, ни выборки, ни метки стороны в записи нет, а не
 * «есть, но не сериализуется»: поле, которое есть в типе, рано или поздно
 * сериализуют.
 *
 * @param flowState желаемое состояние потока (D126): пара в {@code SYNCED} у
 *                  остановленного потока не синхронизируется, и без него её
 *                  состояние читалось бы как «синхронизация идёт»
 * @param pairState одно из семи состояний D12 как есть — без сведения в меньший
 *                  словарь (PUB-5)
 * @param ids       номера записи по сторонам потока, в порядке {@code A},
 *                  {@code B}; имя системы в них не обязано быть уникальным
 *                  (PUB-4.6)
 */
public record PublicPairMatch(
        UUID flowId,
        FlowState flowState,
        PairState pairState,
        Instant stateEnteredAt,
        List<SystemId> ids) {

    public PublicPairMatch {
        Objects.requireNonNull(flowId, "flowId");
        Objects.requireNonNull(flowState, "flowState");
        Objects.requireNonNull(pairState, "pairState");
        Objects.requireNonNull(stateEnteredAt, "stateEnteredAt");
        ids = List.copyOf(Objects.requireNonNull(ids, "ids"));
    }
}
