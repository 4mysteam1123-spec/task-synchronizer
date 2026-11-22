package org.tasksyncronizer.core.flowadmin;

import org.jooq.DSLContext;
import org.tasksyncronizer.core.orchestration.UnknownFlowException;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

import static org.tasksyncronizer.core.jooq.tables.Flow.FLOW;

/**
 * Единственное место, которое пишет {@code flow.state} (FAPI-4).
 *
 * <p>«Единственное» — это требование, а не оборот речи: колонку читает
 * валидация при старте (FC-6) и чтение потока, а состояние, записанное в обход
 * охраны {@link FlowStateTransitions}, ничем не отличалось бы от состояния,
 * достигнутого переходом. Проверяется тестом
 * {@code FlowStateHasOneWriterTest}, который ищет обращения к колонке по всему
 * дереву исходников, — потому что «записать состояние прямо здесь, это же одна
 * строка» выглядит безобидно ровно до того момента, когда переход перестанет
 * что-либо гарантировать.
 *
 * <p><b>Отображаемое имя читается и пишется здесь же</b>, хотя класс назван по
 * состоянию. Причина та же, по которой здесь живёт перечисление потоков: это
 * единственное место способности, обращающееся к таблице {@code flow} напрямую,
 * и второе такое место развело бы доступ к одной таблице по двум. Правило
 * «пишет ровно один класс» при этом относится к колонке {@code state} — её
 * охраняет закрытое множество переходов, а имя не охраняется ничем, кроме
 * ограничений самой схемы.
 *
 * <p>Каждый метод принимает {@link DSLContext} вызывающего, а не держит свой:
 * запись состояния и постановка/снятие заданий должны иметь возможность лечь в
 * одну единицу работы вызывающего, если тот её открыл.
 */
public final class FlowStateRepository {

    /** Желаемое состояние потока, или пусто, если такого потока нет. */
    public Optional<FlowState> find(DSLContext dsl, UUID flowId) {
        Objects.requireNonNull(dsl, "dsl");
        Objects.requireNonNull(flowId, "flowId");
        return dsl.select(FLOW.STATE)
                .from(FLOW)
                .where(FLOW.ID.eq(flowId))
                .fetchOptional()
                .map(record -> FlowState.valueOf(record.value1()));
    }

    /**
     * То же чтение, но блокирующее строку потока до конца транзакции
     * вызывающего.
     *
     * <p>Существует ради решений, которые принимаются по состоянию и потом
     * что-то пишут: подача документа отказывает активному потоку, запуск
     * отказывает ненастроенному. Прочитанное без блокировки состояние — это
     * наблюдение, устаревающее сразу после чтения, и между ним и записью
     * помещается целый чужой переход.
     *
     * <p>Осмысленно только внутри транзакции: вне её блокировка снимается тем
     * же запросом, который её взял, и метод вырождается в {@link #find}.
     */
    public Optional<FlowState> findForUpdate(DSLContext dsl, UUID flowId) {
        Objects.requireNonNull(dsl, "dsl");
        Objects.requireNonNull(flowId, "flowId");
        return dsl.select(FLOW.STATE)
                .from(FLOW)
                .where(FLOW.ID.eq(flowId))
                .forUpdate()
                .fetchOptional()
                .map(record -> FlowState.valueOf(record.value1()));
    }

    /**
     * Записывает {@code target} как желаемое состояние потока.
     *
     * <p>Читает текущее состояние, проверяет переход по закрытому множеству и
     * пишет сравнением-с-присвоением: обновление обусловлено тем состоянием,
     * которое было прочитано, поэтому переход, начатый поверх чужого, не
     * проходит молча.
     *
     * @return состояние, в котором поток был <em>до</em> вызова — вызывающему
     * оно нужно, чтобы отличить «запустили» от «повторили запрос уже
     * запущенного» (FAPI-4.3)
     * @throws UnknownFlowException                  если такого потока нет
     * @throws IllegalFlowStateTransitionException   если такого перехода нет
     * @throws ConcurrentFlowStateChangeException    если состояние изменилось
     *                                               между чтением и записью
     */
    public FlowState transitionTo(DSLContext dsl, UUID flowId, FlowState target) {
        Objects.requireNonNull(dsl, "dsl");
        Objects.requireNonNull(flowId, "flowId");
        Objects.requireNonNull(target, "target");

        FlowState current = find(dsl, flowId).orElseThrow(() -> new UnknownFlowException(flowId));
        FlowStateTransitions.requireAllowed(current, target);

        int updated = dsl.update(FLOW)
                .set(FLOW.STATE, target.name())
                .where(FLOW.ID.eq(flowId))
                .and(FLOW.STATE.eq(current.name()))
                .execute();
        if (updated != 1) {
            throw new ConcurrentFlowStateChangeException(flowId, current);
        }
        return current;
    }

    /**
     * Отображаемое имя потока, или пусто, если имени нет <em>или</em> нет
     * такого потока (FAPI-17).
     *
     * <p>Два случая здесь не различаются намеренно: вызывающий, которому эта
     * разница нужна, устанавливает существование потока отдельным чтением — и
     * переименование так и делает, потому что ему всё равно нужна блокировка
     * строки.
     */
    public Optional<String> nameOf(DSLContext dsl, UUID flowId) {
        Objects.requireNonNull(dsl, "dsl");
        Objects.requireNonNull(flowId, "flowId");
        return dsl.select(FLOW.NAME)
                .from(FLOW)
                .where(FLOW.ID.eq(flowId))
                .fetchOptional()
                .map(org.jooq.Record1::value1);
    }

    /**
     * Записывает отображаемое имя потока; {@code null} снимает его (FAPI-18.3).
     *
     * <p>Имя пишется таким, каким его набрали (FAPI-19.3). Нормализация — дело
     * уникального индекса {@code flow_name_is_unique}, а не этого метода:
     * второе написание того же правила разошлось бы с первым молча, и
     * разошлось бы ровно на том, ради чего имя заводится.
     *
     * @return сколько строк изменилось — {@code 0}, если такого потока нет
     */
    public int rename(DSLContext dsl, UUID flowId, String name) {
        Objects.requireNonNull(dsl, "dsl");
        Objects.requireNonNull(flowId, "flowId");
        return dsl.update(FLOW)
                .set(FLOW.NAME, name)
                .where(FLOW.ID.eq(flowId))
                .execute();
    }

    /**
     * Все потоки развёртывания вместе с их желаемым состоянием — перечень,
     * который читает поверхность (FAPI-5). Здесь, а не в отдельном классе: это
     * единственное место способности, которое обращается к таблице {@code
     * flow} напрямую, и второе такое место развело бы доступ к одной таблице
     * по двум.
     *
     * <p>Состояние отдаётся тем же запросом, а не дочитывается по потоку:
     * перечисление и последующее чтение каждой строки — это N+1 поверх строк,
     * которые первый запрос уже прочитал, и вдобавок два наблюдения с окном
     * между ними, в котором поток успевает исчезнуть и молча выпасть из
     * перечня.
     */
    public java.util.Map<UUID, FlowState> allFlows(DSLContext dsl) {
        Objects.requireNonNull(dsl, "dsl");
        java.util.Map<UUID, FlowState> flows = new java.util.LinkedHashMap<>();
        dsl.select(FLOW.ID, FLOW.STATE)
                .from(FLOW)
                .orderBy(FLOW.LOCK_KEY)
                .forEach(record -> flows.put(record.value1(), FlowState.valueOf(record.value2())));
        return java.util.Collections.unmodifiableMap(flows);
    }

    /** Идентификаторы потоков, чьё желаемое состояние — {@code state}. */
    public java.util.List<UUID> flowIdsInState(DSLContext dsl, FlowState state) {
        Objects.requireNonNull(dsl, "dsl");
        Objects.requireNonNull(state, "state");
        return dsl.select(FLOW.ID)
                .from(FLOW)
                .where(FLOW.STATE.eq(state.name()))
                .fetch(FLOW.ID);
    }
}
