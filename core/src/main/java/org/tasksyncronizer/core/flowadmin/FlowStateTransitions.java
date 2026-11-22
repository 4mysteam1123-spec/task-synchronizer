package org.tasksyncronizer.core.flowadmin;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import static org.tasksyncronizer.core.flowadmin.FlowState.ACTIVE;
import static org.tasksyncronizer.core.flowadmin.FlowState.STOPPED;

/**
 * Закрытое множество переходов желаемого состояния потока и охрана, через
 * которую проходит каждая запись {@code flow.state} (FAPI-4, по образцу
 * {@link org.tasksyncronizer.core.pair.PairTransitions} и D12).
 *
 * <p><b>Сегодня таблица разрешает все четыре пары, и это сказано вслух, а не
 * скрыто.</b> Состояний два, а повтор уже установленного состояния — успех, а
 * не отказ (FAPI-4.3): вызывающий, не получивший ответа, обязан иметь право
 * повторить запрос, и {@code ACTIVE -> ACTIVE} к тому же перевыполняет шаги
 * активации, чем чинит недоактивированный поток. Таблица существует не ради
 * запрета, который она пока не накладывает, а ради места, куда третье
 * состояние впишет свои переходы, — и ради того, чтобы это место было одно.
 * Написать «разрешено всё» вместо неё означало бы, что такого места нет.
 */
public final class FlowStateTransitions {

    private static final Map<FlowState, Set<FlowState>> ALLOWED = allowed();

    private FlowStateTransitions() {
    }

    private static Map<FlowState, Set<FlowState>> allowed() {
        Map<FlowState, Set<FlowState>> allowed = new EnumMap<>(FlowState.class);
        // Запуск, и повтор запуска: второй перевыполняет шаги активации.
        allowed.put(STOPPED, EnumSet.of(ACTIVE, STOPPED));
        // Остановка, и повтор остановки: второй не делает ничего.
        allowed.put(ACTIVE, EnumSet.of(STOPPED, ACTIVE));
        // Значения тоже неизменяемы, а не только карта: Map.copyOf копирует
        // карту, но не множества в ней, и вызывающий targetsFrom получал бы
        // живой EnumSet этой таблицы — один add() навсегда переписал бы
        // закрытое множество, ничего при этом не бросив.
        allowed.replaceAll((state, targets) -> Set.copyOf(targets));
        return Map.copyOf(allowed);
    }

    public static boolean isAllowed(FlowState from, FlowState to) {
        Objects.requireNonNull(from, "from");
        Objects.requireNonNull(to, "to");
        return ALLOWED.get(from).contains(to);
    }

    /** Состояния, в которые можно перейти из {@code from}. */
    public static Set<FlowState> targetsFrom(FlowState from) {
        Objects.requireNonNull(from, "from");
        return ALLOWED.get(from);
    }

    /**
     * @throws IllegalFlowStateTransitionException если такого перехода нет
     */
    public static void requireAllowed(FlowState from, FlowState to) {
        if (!isAllowed(from, to)) {
            throw new IllegalFlowStateTransitionException(from, to);
        }
    }
}
