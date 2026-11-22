package org.tasksyncronizer.core.pairinspection;

import org.tasksyncronizer.core.operatorconsole.SyncIncident;
import org.tasksyncronizer.core.pair.DeferredOperation;
import org.tasksyncronizer.core.pair.PairState;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Хранимое состояние одной пары целиком — <b>одним ответом</b> (INSP-5).
 *
 * <p>Разложить составляющие по ссылкам нельзя, и довод не в удобстве экрана.
 * Три состояния из семи (D12) объясняются <em>не</em> строкой пары:
 * {@code DEFERRED} объясняется отложенными операциями, {@code SKIPPED} —
 * записанной версией конфигурации, {@code PENDING} — отсутствием второго
 * идентификатора. Разложенные по запросам, они возвращают ровно тот джойн под
 * отказом, ради отсутствия которого денормализована строка инцидента (D67), — и
 * между двумя запросами за одной парой проходит такт, так что оператор получает
 * состояние из одного момента и зависимости из другого. Расхождение выглядит как
 * противоречие в данных.
 *
 * <p>Собирается без единого обращения к внешним системам: карточку открывают
 * чаще всего тогда, когда одна из них не отвечает (INSP-5.2). Живое чтение —
 * отдельное действие оператора (INSP-8).
 *
 * @param waits           незакрытые отложенные операции с моментом, с которого
 *                        пара их ждёт
 * @param links           что паре причитается по связям — по строке на каждую
 *                        незакрытую (LINK-24). Пусто, когда паре не причитается
 *                        ничего; сами связи пары лежат в {@code snapshot} и
 *                        названы там другими словами (INSP-5)
 * @param closedIncidents сколько инцидентов пары закрыто. Числом, а не списком:
 *                        закрытый инцидент — единственное на карточке
 *                        доказательство, что исправление подействовало (OPS-9),
 *                        но грузить историю на каждое открытие не за что
 * @param skipReevaluation единственное производное карточки, и только у
 *                        {@code SKIPPED}; {@code null} у всех прочих состояний
 * @param rereadsOwed     стороны пары, задолжавшие перечитывание по вердикту
 *                        (INSP-16), с моментом долга; пусто — не задолжено, а
 *                        не «неизвестно»: колонка хранит ответ
 * @param pendingReadings два прочтения {@code PENDING} сразу, и пусто вне его
 * @param formerNumbers   прежние номера пары — записи, пересозданные
 *                        восстановлением, — от старых к новым, с моментом и
 *                        причиной (INSP-17, UI-27); пусто — пару не
 *                        восстанавливали
 * @param addressesDeclared объявляет ли поток секцию адресов записей вообще —
 *                        «не объявлена» сказано словом, а не показано пустым
 *                        местом (INSP-11.2)
 * @param readAt          момент чтения из базы. Своя отметка у хранимой
 *                        половины, потому что у живой своя: набираются они в
 *                        разные моменты, и общая соврала бы про обе (INSP-10)
 */
public record PairCard(
        UUID pairId,
        UUID flowId,
        String selection,
        PairState state,
        PairState deferredFrom,
        Instant stateEnteredAt,
        boolean flowIsRunning,
        InspectedSide sideA,
        InspectedSide sideB,
        StoredSnapshot snapshot,
        List<DeferredOperation> waits,
        List<CardLinks> links,
        List<CardAttachment> attachments,
        List<SyncIncident> openIncidents,
        int closedIncidents,
        SkipReevaluation skipReevaluation,
        List<RereadOwed> rereadsOwed,
        List<PendingReading> pendingReadings,
        List<FormerNumber> formerNumbers,
        boolean addressesDeclared,
        Instant readAt) {

    public PairCard {
        Objects.requireNonNull(pairId, "pairId");
        Objects.requireNonNull(flowId, "flowId");
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(snapshot, "snapshot");
        waits = List.copyOf(Objects.requireNonNull(waits, "waits"));
        links = List.copyOf(Objects.requireNonNull(links, "links"));
        attachments = List.copyOf(Objects.requireNonNull(attachments, "attachments"));
        openIncidents = List.copyOf(Objects.requireNonNull(openIncidents, "openIncidents"));
        rereadsOwed = List.copyOf(Objects.requireNonNull(rereadsOwed, "rereadsOwed"));
        pendingReadings = List.copyOf(Objects.requireNonNull(pendingReadings, "pendingReadings"));
        formerNumbers = List.copyOf(Objects.requireNonNull(formerNumbers, "formerNumbers"));
        Objects.requireNonNull(readAt, "readAt");
    }
}
