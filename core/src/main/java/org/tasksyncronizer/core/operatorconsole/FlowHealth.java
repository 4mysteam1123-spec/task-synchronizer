package org.tasksyncronizer.core.operatorconsole;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Здоровье одного потока развёртывания — строка дашборда (OPS-20).
 *
 * <p>Отвечает на вопрос «в каком потоке что-то требует человека», с которым
 * оператор приходит, ещё не зная, какой поток его ждёт. Приезжает <b>одним</b>
 * чтением на всё развёртывание: собранная из чтений по потоку, она была бы
 * вторым определением того, что считать открытым (OPS-1), и разошлась бы с
 * представлением при первой правке любого из них.
 *
 * <p><b>Ярлык здесь не склеивается.</b> Строка несёт имя и, у безымянного
 * потока, СОСТАВНЫЕ производного ярлыка — коннекторы сторон и ключи выборок;
 * склейка принадлежит показывающей стороне, которая уже вычисляет ярлык над
 * открытым документом (UI-22). Второе вычисление того же (D135) разошлось бы с
 * первым молча.
 *
 * @param name                    имя, заданное человеком (FAPI-17), или
 *                                {@code null} — состояние, в котором UI-22
 *                                разрешает показать производный ярлык
 * @param sideConnectors          коннекторы сторон, по метке стороны; пусто у
 *                                потока, которому документ ещё не подан
 * @param selectionKeys           ключи выборок документа, в порядке документа
 * @param thresholdPairsPerCause  объявленный порог или {@code null} — «не
 *                                объявлен»; такой поток не останавливается
 *                                платформой ни при каком числе инцидентов
 *                                (D131), и пустое значение, прочитанное как
 *                                «порог большой», сообщало бы обратное
 * @param worstCausePairs         число пар у худшей открытой причины — то самое
 *                                число, по которому поток останавливается
 *                                (OPS-11). Ноль ровно тогда, когда не открыто
 *                                ни одной причины
 * @param pairsByState            раскладка по ВСЕМ состояниям D12: каждое
 *                                состояние присутствует ключом, потому что
 *                                отсутствующий ключ читается как «такого
 *                                состояния не бывает», а не как «таких пар нет»
 * @param stoppedByPlatform       остановил ли поток сам порог инцидентов
 *                                (OPS-11.3). Отдельно от желаемого состояния:
 *                                {@code flow.state} несёт намерение и не
 *                                различает «я остановил» и «платформа
 *                                остановила», — а оператор, не различивший их,
 *                                нажмёт «запустить» и получит остановку снова
 * @param oldestWatermark         положение самого отставшего watermark потока,
 *                                или {@code null}, если ни одна сторона ещё не
 *                                опрашивалась
 * @param lastPolledAt            когда строка watermark последний раз
 *                                двигалась: «источник молчит» и «поток перестал
 *                                опрашивать» различаются только этими двумя
 *                                вместе
 * @param leastRecentlyPolledAt   самый давний успешный опрос среди опрашиваемых
 *                                сторон (#90): {@code lastPolledAt} — максимум,
 *                                и сторона, которая встала, прячется за
 *                                соседней, которая идёт. Падения самого такта
 *                                сюда не входят: они — строка расписания и
 *                                читаются у планировщика ({@code ScheduledJob})
 * @param masterEvents            события master-разрешения за окно (OCC-2, D73):
 *                                подтверждённые строки журнала, в единицах
 *                                события — перенесённое удаление одно, сколько
 *                                бы полей ни уничтожило (CR-14.3). Окно —
 *                                {@code master.alert.window}, без него — всё
 *                                время. Остановки переноса ревизий входят в
 *                                любом потоке (RR-6)
 * @param worstMasterField        поле с наибольшим счётом за окно, или
 *                                {@code null}, если счёт пуст
 * @param masterAlertEventsPerField объявленный порог на поле или {@code null} —
 *                                «не объявлен», и тогда флаг ложен всегда (D131)
 * @param masterAlertWindow       объявленное окно, ISO-8601, или {@code null}
 * @param masterAlertExceeded     худшее поле выше порога. Флаг, а не инцидент:
 *                                D73 называет рост организационной проблемой,
 *                                и поток он не останавливает
 * @param restores                восстановления сущности за то же окно, все
 *                                причины (OCC-6, D152); порога у них нет
 */
public record FlowHealth(
        UUID flowId,
        String name,
        List<String> sideConnectors,
        List<String> selectionKeys,
        String desiredState,
        long configVersion,
        long incidentsOpen,
        long incidentsOpenFlowLevel,
        long causesOpen,
        long worstCausePairs,
        Integer thresholdPairsPerCause,
        long decisionsPending,
        long pairs,
        Map<String, Long> pairsByState,
        long recordsRead,
        long recordsWritten,
        long sidesDrained,
        long sidesWithProgress,
        Instant oldestWatermark,
        Instant lastPolledAt,
        boolean stoppedByPlatform,
        Instant leastRecentlyPolledAt,
        long masterEvents,
        String worstMasterField,
        long worstMasterFieldEvents,
        Integer masterAlertEventsPerField,
        String masterAlertWindow,
        boolean masterAlertExceeded,
        long restores) {
}
