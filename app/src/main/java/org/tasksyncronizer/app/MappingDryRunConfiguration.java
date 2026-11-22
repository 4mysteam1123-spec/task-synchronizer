package org.tasksyncronizer.app;

import org.jooq.DSLContext;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.tasksyncronizer.api.FlowAdminProperties;
import org.tasksyncronizer.api.dryrun.MappingDryRunController;
import org.tasksyncronizer.api.fieldcatalog.FieldCatalogs;
import org.tasksyncronizer.core.dryrun.DryRunDictionaries;
import org.tasksyncronizer.core.dryrun.DryRunUsers;
import org.tasksyncronizer.core.dryrun.LinkTargets;
import org.tasksyncronizer.core.dryrun.MappingDryRun;
import org.tasksyncronizer.core.flowadmin.FlowLifecycleService;
import org.tasksyncronizer.core.enumdictionary.EnumDictionaries;
import org.tasksyncronizer.core.initialload.Connectors;
import org.tasksyncronizer.core.initialload.InitialLoadBatchBudget;
import org.tasksyncronizer.core.links.LinkResolver;
import org.tasksyncronizer.core.mapping.CrossFlowValueSource;
import org.tasksyncronizer.core.pair.EntityPairRepository;
import org.tasksyncronizer.core.usermapping.UserIdentityResolvers;

/**
 * Пробный прогон маппинга (DRY-1 — DRY-15).
 *
 * <p>Тем же флагом, что и управление потоками, и той же учётной записью: это
 * инструмент авторинга, он включается вместе с редактором документа, а не
 * вместе с разбором инцидентов, который разведён с управлением намеренно
 * (OPS-17). Прецедент формы — каталог полей: своя способность, чужой {@code
 * HttpSurface}, общий флаг.
 *
 * <p><b>Два порта, и оба ради одного и того же.</b> {@link LinkTargets} и
 * {@link DryRunUsers} отвечают на вопросы о парах потока и о личностях, а
 * соединение, по которому эти ответы читаются, остаётся здесь. Именно это
 * оставляет способность в {@code core} без единого типа, которым можно было бы
 * что-нибудь записать (DRY-1): {@code DSLContext} туда не приезжает вовсе.
 *
 * <p>Соединение — обычное, из пула, и advisory lock потока не берётся: прогон
 * ничего не пишет, лок держится всю длительность задания, и прогон вставал бы в
 * очередь за работающим циклом ровно тогда, когда его запускают чаще всего
 * (D34).
 */
@Configuration
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnProperty(name = FlowAdminProperties.ENABLED_PROPERTY, havingValue = "true")
class MappingDryRunConfiguration {

    @Bean
    @ConditionalOnProperty(name = "spring.datasource.url")
    LinkTargets dryRunLinkTargets(DSLContext dsl) {
        LinkResolver resolver = new LinkResolver(new EntityPairRepository());
        return (flowId, sourceSide, links) -> resolver.classify(dsl, flowId, sourceSide, links);
    }

    /**
     * Реестр личностей той стороны, о которой спрашивают (UM-8). Читается мимо
     * лока потока намеренно: реестр принадлежит системе, а не потоку, — он общий
     * для всех потоков, чья сторона называет этот коннектор, — так что лок ни
     * одного отдельного потока не был бы здесь правильным.
     */
    @Bean
    @ConditionalOnProperty(name = "spring.datasource.url")
    DryRunUsers dryRunUsers(DSLContext dsl, ObjectProvider<UserIdentityResolvers> users) {
        UserIdentityResolvers resolvers = users.getIfAvailable(UserIdentityResolvers::empty);
        // Контекст на один вызов, а не бин: реестр защёлкивает загруженное по
        // объекту контекста, и синглтон сделал бы защёлку вечной — правка
        // реестра не была бы видна прогону до перезапуска узла (UM-11,
        // OneCallContext).
        return (envelope, side) -> resolvers.forSide(OneCallContext.of(dsl), envelope, side);
    }

    /**
     * Справочник соответствий той пары систем, которую поток охватывает (D136).
     * Читается мимо лока потока по той же причине, что и реестр личностей, и по
     * более сильной: справочник принадлежит **паре** систем и общий для всех
     * потоков этой пары, так что лок ни одного из них не был бы правильным.
     *
     * <p>Прогон обязан резолвить через него, а не через один поданный документ:
     * иначе он сообщит «соответствия нет» о каждом значении, которое справочник
     * как раз и ведёт, — то есть обо всех, ради которых он заведён, — и аналитик
     * пойдёт искать дефект в работающем маппинге (DRY-14).
     */
    @Bean
    @ConditionalOnProperty(name = "spring.datasource.url")
    DryRunDictionaries dryRunDictionaries(
            DSLContext dsl, ObjectProvider<EnumDictionaries> dictionaries) {

        EnumDictionaries store = dictionaries.getIfAvailable(EnumDictionaries::empty);
        // То же и по той же причине (ENM-9, OneCallContext).
        return (envelope, side) -> store.forSide(OneCallContext.of(dsl), envelope, side);
    }

    @Bean
    @ConditionalOnProperty(name = "spring.datasource.url")
    MappingDryRun mappingDryRun(
            Connectors connectors,
            DryRunUsers users,
            DryRunDictionaries dictionaries,
            LinkTargets links,
            ObjectProvider<CrossFlowValueSource> lookups) {

        return new MappingDryRun(connectors, users, dictionaries, links,
                lookups.getIfAvailable(CrossFlowValueSource::noSubscriptions));
    }

    /**
     * Страница ленты ревизий — <b>тот же</b> размер, что и пакет реплея.
     *
     * <p>Не потому, что это про одно и то же, а потому что второе число
     * развёртывания нечем обосновать: и пакет, и страница существуют затем,
     * чтобы одна запись не заняла собой чужую систему и чужой такт. Если
     * появится развёртывание, которому эти два числа надо развести, это
     * отдельная настройка и отдельное решение о том, чей это вопрос.
     */
    @Bean
    @ConditionalOnProperty(name = "spring.datasource.url")
    MappingDryRunController mappingDryRunController(
            FlowLifecycleService flows, MappingDryRun dryRun, FieldCatalogs catalogs) {

        return new MappingDryRunController(
                flows, dryRun, catalogs, InitialLoadBatchBudget.DEFAULT_REVISIONS);
    }
}
