package org.tasksyncronizer.api;

import org.tasksyncronizer.core.pair.PairState;

import java.util.Arrays;

/**
 * Запрос назвал состояние пары, которого нет в закрытом наборе D12.
 *
 * <p>Ошибка вызывающего, а не дефект службы, — и разведены они здесь потому,
 * что {@code valueOf} отвечает на оба одинаково: голая
 * {@code IllegalArgumentException} доехала бы пятисоткой и отправила оператора
 * в журнал службы за тем, что он видит сам.
 */
public class UnknownPairStateException extends RuntimeException {

    public UnknownPairStateException(String state) {
        super("'" + state + "' — не состояние пары. Набор закрыт (D12) и держит "
                + Arrays.toString(PairState.values()) + "; восьмое состояние — это изменение"
                + " самого перечисления, а не значение в запросе.");
    }
}
