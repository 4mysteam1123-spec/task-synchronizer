package org.tasksyncronizer.core.operatorconsole;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Ход синхронизации одного потока, как его видит оператор (OPS-14).
 *
 * <p>Всё это читается из базы, а не из счётчиков процесса. Развёртывание
 * многоузловое (N11): оператор попадёт на узел, который эту загрузку не ведёт,
 * и увидел бы нули на идущей загрузке; перезапуск ведущего узла обнулял бы
 * показанное посреди неё.
 *
 * <p><b>Доли выполнения здесь нет и не будет.</b> Общего числа записей
 * источника платформа не знает — перечисление курсорное, — так что «осталось
 * столько-то процентов» не будет отвечаемо никогда, и место под такое число
 * было бы обещанием, которое нечем сдержать.
 *
 * @param pairsByState раскладка пар по состояниям машины состояний (D12)
 * @param loads        по одной строке на «выборка, сторона, scope»
 * @param watermarks   положение и возраст watermark по каждой стороне и
 *                     выборке — после того, как загрузка этой стороны прошла
 * @param linksWaitForEverySelection ждёт ли фаза связей прочтения всех выборок:
 *                     ссылка ищется среди пар потока целиком, поэтому до конца
 *                     чтения последней выборки связи не привязываются вовсе
 */
public record FlowProgress(
        UUID flowId,
        Map<String, Long> pairsByState,
        List<SelectionLoad> loads,
        List<SelectionWatermark> watermarks,
        boolean linksWaitForEverySelection) {

    /**
     * @param drained курсор исчерпан — эта сторона прочитана до конца
     * @param recordsRead    накопительно, из строки прогресса
     * @param recordsWritten накопительно; отличается от прочитанного на
     *                       подавленные, уже спаренные и отложенные записи, и
     *                       расхождение этих двух чисел — первое, что
     *                       спрашивают, глядя на идущую загрузку
     */
    public record SelectionLoad(
            String selection,
            String side,
            String scope,
            boolean drained,
            long recordsRead,
            long recordsWritten) {
    }

    /**
     * @param watermark  наблюдённая верхняя граница — из данных, никогда с часов
     * @param advancedAt когда эта строка последний раз двигалась: «источник
     *                   молчит» и «поток перестал опрашивать» различаются только
     *                   этими двумя вместе
     * @param polled     опрашивает ли поток эту сторону по ТЕКУЩЕМУ документу
     *                   (FC-10, OPS-14.4). {@code false} — строка приостановленного
     *                   перечисления: она сохранена затем, чтобы опрос после
     *                   возврата признака продолжился с неё (CD-20.2), и её возраст
     *                   отставанием не является. Признак приходит отсюда, с
     *                   поверхности, а не вычисляется оболочкой из документа
     *                   (D135, UI-20)
     */
    public record SelectionWatermark(
            String selection, String side, String scope, Instant watermark, Instant advancedAt,
            boolean polled) {
    }
}
