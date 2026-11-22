package org.tasksyncronizer.app;

import org.jooq.DSLContext;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.tasksyncronizer.api.FlowAdminProperties;
import org.tasksyncronizer.api.coverage.MappingCoverageController;
import org.tasksyncronizer.core.coverage.CoverageBudget;
import org.tasksyncronizer.core.coverage.CoverageDictionaries;
import org.tasksyncronizer.core.coverage.CoveragePassRepository;
import org.tasksyncronizer.core.coverage.CoveragePasses;
import org.tasksyncronizer.core.coverage.CoverageReports;
import org.tasksyncronizer.core.coverage.CoverageRetention;
import org.tasksyncronizer.core.coverage.CoverageUsers;
import org.tasksyncronizer.core.coverage.MappingCoverage;
import org.tasksyncronizer.core.coverage.RunningFlows;
import org.tasksyncronizer.core.enumdictionary.EnumDictionaries;
import org.tasksyncronizer.core.flowadmin.FlowState;
import org.tasksyncronizer.core.flowadmin.FlowStateRepository;
import org.tasksyncronizer.core.flowadmin.RunningCoveragePasses;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.initialload.Connectors;
import org.tasksyncronizer.core.mapping.CrossFlowValueSource;
import org.tasksyncronizer.core.usermapping.UserIdentityResolvers;

import java.time.Clock;

/**
 * Покрытие маппинга по выборке (COV-1 — COV-18).
 *
 * <p>Разложено на две половины, и разрез не косметический. <b>Внешняя</b> —
 * хранилище проходов и порт, которым путь сохранения узнаёт, что держит его
 * документ (D146, FAPI-3.5), — поднимается при наличии базы и ни при чём более:
 * отказ на сохранении обязан работать в развёртывании, где вкладка покрытия
 * вообще не поднята, иначе документ правился бы посреди чужого перечисления.
 * <b>Внутренняя</b> — сама способность и её HTTP-путь — поднимается тем же
 * флагом, что и управление потоками, и закрыта той же единственной учётной
 * записью (D128): это инструмент авторинга, он включается вместе с редактором
 * документа, а не вместе с разбором инцидентов (OPS-17).
 *
 * <p><b>Ни одного вида задания и ни одного планировщика</b> (COV-2). Замкнутый
 * набор {@code FlowJobKind} не пополняется: перечисление — действие оператора,
 * потому что вид задания планируется только активному потоку (FA-1), то есть
 * ровно не тому, ради которого способность заводится. Отсюда же и то, что срок
 * брошенного прохода тратится при обращении, а не подметается заданием.
 *
 * <p>Соединение — обычное, из пула, и advisory lock потока не берётся: проход не
 * изменяет ни одной строки {@code entity_pair} (D34, {@code
 * CoveragePassTakesNoFlowLockTest}).
 */
@Configuration
@ConditionalOnProperty(name = "spring.datasource.url")
@EnableConfigurationProperties(MappingCoverageProperties.class)
class MappingCoverageConfiguration {

    @Bean
    CoveragePassRepository coveragePassRepository() {
        return new CoveragePassRepository();
    }

    /**
     * Что держит документ потока помимо его собственного состояния (FAPI-3.5).
     *
     * <p>Поднимается вместе с базой, а не вместе с поверхностью: проход мог
     * остаться от другого узла развёртывания, у которого вкладка поднята, — и
     * узел, не поднявший её, обязан отказывать так же, иначе документ, против
     * которого считают покрытие, подменит именно он.
     *
     * <p>Здесь же тратятся оба срока: задания у этой способности нет, а
     * единственный момент, когда ответ важен, — момент, когда человек нажал
     * «Сохранить» (COV-13). Тратятся они по соединению <b>спрашивающего</b>:
     * путь сохранения спрашивает изнутри собственной транзакции, и второй
     * контекст занял бы второе соединение пула, пока первое ещё держат.
     */
    @Bean
    RunningCoveragePasses runningCoveragePasses(
            CoveragePassRepository passes, MappingCoverageProperties properties) {

        return new CoveragePasses(passes,
                new CoverageRetention(properties.abandonedAfter(), properties.resultRetention()),
                Clock.systemUTC());
    }

    /**
     * HTTP-путь покрытия (COV-2) — тем же флагом, что и управление потоками.
     *
     * <p>Вложенная конфигурация, а не файл рядом: обе половины — одна
     * способность, и условие, их разделяющее, читается проще рядом с тем, что
     * оно разделяет. Прецедент формы — {@code FlowAdminConfiguration}.
     */
    @Configuration
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    @ConditionalOnProperty(name = FlowAdminProperties.ENABLED_PROPERTY, havingValue = "true")
    static class HttpSurface {

        /**
         * Активен ли поток (COV-18).
         *
         * <p>Порт, а не запрос внутри способности: колонку {@code flow.state}
         * вводит {@code flow-admin-api}, слой над этим, — и запрос по ней,
         * написанный в ядре покрытия, поставил бы нижний слой в зависимость от
         * верхнего. Тот же довод, по которому портом сделан {@code ActiveFlows}.
         */
        @Bean
        RunningFlows coverageRunningFlows(DSLContext dsl, FlowStateRepository states) {
            return flowId -> states.find(dsl, flowId)
                    .filter(state -> state == FlowState.ACTIVE)
                    .isPresent();
        }

        /**
         * Реестр личностей той стороны, о которой спрашивают (UM-8). Читается
         * мимо лока потока намеренно: реестр принадлежит системе, а не потоку.
         *
         * <p>Спрашивается дважды: проходом — чтобы канон вообще был построен, и
         * чтением отчёта — чтобы вердикт был взят по реестру на момент чтения
         * (COV-5).
         */
        @Bean
        CoverageUsers coverageUsers(DSLContext dsl, ObjectProvider<UserIdentityResolvers> users) {
            UserIdentityResolvers resolvers = users.getIfAvailable(UserIdentityResolvers::empty);
            // Контекст на один вызов, а не бин: реестр защёлкивает загруженное
            // по объекту контекста, и синглтон сделал бы защёлку вечной —
            // см. OneCallContext.
            return (envelope, side) ->
                    resolvers.forSide(OneCallContext.of(dsl), envelope, side);
        }

        /**
         * Справочник соответствий той пары систем, которую поток охватывает
         * (D136). Мимо лока по более сильной причине, чем реестр: справочник
         * принадлежит <b>паре</b> систем и общий для всех потоков этой пары.
         *
         * <p>То, что загружено для одной страницы, не переживает её и не должно:
         * значение, добавленное между двумя страницами, обязано быть видно
         * второй (ENM-9) — и обязано быть видно отчёту без нового перечисления
         * (ENM-7), для чего вердикт и берётся при чтении.
         */
        @Bean
        CoverageDictionaries coverageDictionaries(
                DSLContext dsl, ObjectProvider<EnumDictionaries> dictionaries) {

            EnumDictionaries store = dictionaries.getIfAvailable(EnumDictionaries::empty);
            // Тот же довод, что и у реестра личностей, и здесь он адресован
            // прямо требованию: защёлка на синглтоне держала бы справочник
            // до перезапуска узла, и «поправил словарь — перечитал отчёт» не
            // работало бы вообще (COV-5, ENM-7, ENM-9).
            return (envelope, side) -> store.forSide(OneCallContext.of(dsl), envelope, side);
        }

        @Bean
        MappingCoverage mappingCoverage(
                DSLContext dsl,
                FlowConfigRepository configs,
                CoveragePassRepository passes,
                Connectors connectors,
                RunningFlows running,
                CoverageUsers users,
                CoverageDictionaries dictionaries,
                ObjectProvider<CrossFlowValueSource> lookups,
                MappingCoverageProperties properties) {

            return new MappingCoverage(dsl, configs, passes, connectors, running, users, dictionaries,
                    lookups.getIfAvailable(CrossFlowValueSource::noSubscriptions),
                    new CoverageBudget(properties.records(), properties.time()),
                    Clock.systemUTC());
        }

        @Bean
        CoverageReports coverageReports(
                DSLContext dsl,
                FlowConfigRepository configs,
                CoveragePassRepository passes,
                CoverageUsers users,
                CoverageDictionaries dictionaries,
                ObjectProvider<CrossFlowValueSource> lookups,
                MappingCoverageProperties properties) {

            return new CoverageReports(dsl, configs, passes, users, dictionaries,
                    lookups.getIfAvailable(CrossFlowValueSource::noSubscriptions),
                    properties.reportValues());
        }

        @Bean
        MappingCoverageController mappingCoverageController(
                MappingCoverage coverage,
                CoverageReports reports,
                FlowConfigRepository configs,
                RunningCoveragePasses running,
                DSLContext dsl) {

            // Тот же порт, которым отвечает путь сохранения: два источника
            // ответа «что держит документ» разошлись бы молча, и экран
            // предлагал бы сохранение, которое поверхность отклоняет.
            return new MappingCoverageController(coverage, reports, configs, running, dsl);
        }
    }
}
