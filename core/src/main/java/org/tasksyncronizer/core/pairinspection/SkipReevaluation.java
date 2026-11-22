package org.tasksyncronizer.core.pairinspection;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * Единственное производное на карточке: подавлена ли пара под версией
 * конфигурации, отличной от работающей (INSP-6).
 *
 * <p>Без него {@code SKIPPED} говорит «не едет» и не говорит, ждать или
 * действовать. С ним — «подавлена под версией 7, поток работает под 9, будет
 * переоценена ближайшим тактом». Стоит одного чтения {@code flow.config_version},
 * которое карточка делает и так.
 *
 * <p>Вторая половина обязательна и стоит рядом: <b>у остановленного потока
 * тактов нет</b>, поэтому переоценка не наступит, пока поток не запустят. Без
 * неё производное превращается в обещание, которое никто не выполнит.
 *
 * @param suppressedUnder версия документа, под которой пару подавили
 * @param runningUnder    версия, под которой поток работает сейчас
 * @param flowIsRunning   запущен ли поток — то есть есть ли такт, которому
 *                        переоценивать
 */
public record SkipReevaluation(long suppressedUnder, long runningUnder, boolean flowIsRunning) {

    /**
     * Правило правили, и поток работает: пару переоценит ближайший такт.
     *
     * <p>Помечено для сериализации явно, как и {@code PairSearchResult.total()}
     * и по той же причине: у record'а Jackson выкладывает компоненты, а не
     * выведенные методы, и {@code willBeReevaluated} — не bean-getter, поэтому
     * автоопределением тоже не подхватывается. Без пометки на экран приезжает
     * {@code undefined}, оболочка сваливается в последнюю ветку и печатает
     * «правило с тех пор не менялось» — то есть ровно обратное тому, что здесь
     * посчитано, и молча.
     */
    @JsonProperty("willBeReevaluated")
    public boolean willBeReevaluated() {
        return ruleChanged() && flowIsRunning;
    }

    /**
     * Правило правили, а потока нет: переоценка ждёт запуска, а не времени.
     *
     * <p>Помечено по той же причине, что и {@link #willBeReevaluated()}: без
     * пометки вторая половина INSP-6 недостижима вовсе — на экране её не
     * бывает ни при каком состоянии потока.
     */
    @JsonProperty("waitsForTheFlowToStart")
    public boolean waitsForTheFlowToStart() {
        return ruleChanged() && !flowIsRunning;
    }

    private boolean ruleChanged() {
        return suppressedUnder != runningUnder;
    }
}
