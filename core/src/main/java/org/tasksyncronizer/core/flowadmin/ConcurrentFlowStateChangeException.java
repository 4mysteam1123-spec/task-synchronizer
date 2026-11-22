package org.tasksyncronizer.core.flowadmin;

import java.util.UUID;

/**
 * Состояние потока изменилось между чтением и записью — другой оператор или
 * другой узел успел раньше.
 *
 * <p>Запись состояния — сравнение-с-присвоением по прочитанному значению, той
 * же формы, что и упорядочивание редакторов документа по {@code
 * config_version} (FC-7). Переход, принятый поверх чужого, означал бы, что
 * один из двух запросов исчез, не оставив следа: остановка, поданная поверх
 * запуска, выглядела бы выполненной, хотя решение о запуске уже привело к
 * постановке заданий в расписание.
 */
public class ConcurrentFlowStateChangeException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final UUID flowId;
    private final FlowState expected;

    public ConcurrentFlowStateChangeException(UUID flowId, FlowState expected) {
        super("Flow " + flowId + " was no longer in state " + expected
                + " when its transition was written; re-read it and ask again");
        this.flowId = flowId;
        this.expected = expected;
    }

    public UUID flowId() {
        return flowId;
    }

    /** The state the transition was written against — the one that turned out to be stale. */
    public FlowState expected() {
        return expected;
    }
}
