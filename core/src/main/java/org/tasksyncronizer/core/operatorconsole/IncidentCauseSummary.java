package org.tasksyncronizer.core.operatorconsole;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Открытые инциденты одного потока, сведённые по причинам (OPS-23): что горит
 * внутри потока, тогда как здоровье развёртывания (OPS-20) отвечает, где.
 *
 * <p><b>Ни одно число здесь не оставлено показывающей стороне.</b> Итог по
 * классификатору приходит посчитанным базой, а не складывается из строк
 * причин: одна пара бывает задета несколькими причинами одного классификатора,
 * и сумма по строкам завысила бы число молча. По той же причине строки
 * приходят уже разложенными под свои классификаторы и в своём порядке —
 * раскладка в оболочке была бы группировкой, то есть вторым вычислением того,
 * что считает база (N8, D135).
 *
 * @param threshold   объявленный порог потока или {@code null} — «не
 *                    объявлен»; такой поток не останавливается платформой ни
 *                    при каком числе пар (D131), и пустое значение, прочитанное
 *                    как «порог большой», сообщало бы обратное (OPS-20.2)
 * @param classifiers классификаторы с открытыми причинами: сначала те, у кого
 *                    есть открытый инцидент уровня потока, затем по числу пар,
 *                    наибольшее первым (design Р6)
 */
public record IncidentCauseSummary(UUID flowId, Integer threshold, List<ClassifierCauses> classifiers) {

    public IncidentCauseSummary {
        classifiers = List.copyOf(classifiers);
    }

    /**
     * Итог одного классификатора и его причины под ним.
     *
     * @param pairs              различные пары, задетые хоть одной открытой
     *                           причиной этого классификатора, — посчитаны базой
     *                           и потому НЕ сумма {@link Cause#pairs()} строк
     * @param causes             число различных причин, то есть строк
     *                           {@code v_incidents_by_cause} этого
     *                           классификатора. У {@code VALUE_NOT_MAPPED} это
     *                           не «различные значения»: отпечаток включает и
     *                           нативное поле
     * @param flowLevelIncidents открытые инциденты этого классификатора, не
     *                           относящиеся ни к одной паре. Называется отдельно,
     *                           потому что причина с одной деталью на обоих
     *                           уровнях приходит одной строкой уровня пары
     * @param rows               строки причин, в порядке ответа: причина уровня
     *                           потока первой, затем по числу пар
     */
    public record ClassifierCauses(
            IncidentClassifier classifier,
            long pairs,
            long causes,
            long flowLevelIncidents,
            List<Cause> rows) {

        public ClassifierCauses {
            rows = List.copyOf(rows);
        }
    }

    /**
     * Одна открытая причина — строка {@code v_incidents_by_cause} такой, какой
     * её видит представление.
     *
     * <p>Отпечаток причины — {@code detail.fingerprint}, в том же месте, что у
     * строки инцидента, и отдельного поля у строки нет: два почти всегда равных
     * отпечатка в одном ответе — приглашение взять не тот (design Р3).
     *
     * @param pairs число различных задетых пар — то, что считает порог
     *              (OPS-11); ноль ровно у причины уровня потока
     * @param pairsRereadOwed пары причины, на стороне инцидента которых стоит
     *              долг перечитывания (PAIR-26, OPS-23), — посчитаны базой
     * @param pairsRefiredAfterDecision пары, чей инцидент сработал позже
     *              последнего применённого {@code RETRY_CAUSE} этой причины, по
     *              тому же правилу «решено», что читают удержания (OPS-10), либо
     *              {@code null}, если такого решения не было: «решения не было» и
     *              «ничего не сработало снова» ведут оператора в разные стороны
     */
    public record Cause(
            IncidentClassifier classifier,
            IncidentDetail detail,
            long pairs,
            long occurrences,
            Instant firstSeenAt,
            Instant lastSeenAt,
            long pairsRereadOwed,
            Long pairsRefiredAfterDecision) {

        /**
         * Выводится из числа пар, а не хранится и не принимается: поле,
         * переданное рядом с числом, могло бы с ним разойтись (OPS-3).
         */
        @JsonProperty("level")
        public IncidentLevel level() {
            return pairs == 0 ? IncidentLevel.FLOW : IncidentLevel.PAIR;
        }
    }
}
