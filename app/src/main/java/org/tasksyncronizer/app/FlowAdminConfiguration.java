package org.tasksyncronizer.app;

import org.jooq.DSLContext;
import org.springframework.boot.autoconfigure.condition.AnyNestedCondition;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.tasksyncronizer.api.ConfigurationSchemaController;
import org.tasksyncronizer.api.ConsoleProperties;
import org.tasksyncronizer.api.FlowAdminController;
import org.tasksyncronizer.api.ApiErrors;
import org.springframework.beans.factory.ObjectProvider;
import org.tasksyncronizer.api.FlowAdminProperties;
import org.tasksyncronizer.api.FlowAdminSecurity;
import org.tasksyncronizer.api.fieldcatalog.FieldCatalogController;
import org.tasksyncronizer.api.fieldcatalog.FieldCatalogs;
import org.tasksyncronizer.core.activation.FlowActivation;
import org.tasksyncronizer.core.flowadmin.FlowConfigRevisionRepository;
import org.tasksyncronizer.core.flowadmin.FlowLifecycleService;
import org.tasksyncronizer.core.flowadmin.FlowState;
import org.tasksyncronizer.core.flowadmin.FlowStateRepository;
import org.tasksyncronizer.core.flowadmin.RunningCoveragePasses;
import org.tasksyncronizer.core.flowconfig.ActiveFlows;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.flowconfig.FlowConfigService;
import org.tasksyncronizer.core.flowconfig.SectionSchemaRegistry;
import org.tasksyncronizer.core.operatorconsole.OperatorJournal;
import org.tasksyncronizer.core.orchestration.FlowJobScheduler;
import org.tasksyncronizer.core.pair.EntityPairRepository;

import java.time.Clock;

/**
 * Wires the flow-admin capability in two halves, and the split is the point.
 *
 * <p>The <b>outer</b> half — flow state, the document history, and the
 * lifecycle service over them — is conditional on a database and nothing else,
 * because it is not the surface: startup validation reads the state column to
 * pick the flows it covers (FC-6), and that has to work in a deployment that
 * never opens a port.
 *
 * <p>The <b>inner</b> half is the HTTP surface, and it comes up only in a
 * servlet application — which, thanks to {@code AdminApiWebLayerToggle}, exists
 * only when the deployment explicitly enabled the surface and configured a
 * database (FAPI-10). Both conditions are named here as well as enforced there:
 * a reader of this file should not have to find the toggle to learn when these
 * beans exist.
 */
@Configuration
@ConditionalOnProperty(name = "spring.datasource.url")
class FlowAdminConfiguration {

    @Bean
    FlowStateRepository flowStateRepository() {
        return new FlowStateRepository();
    }

    /**
     * Which flows startup validation covers (FC-6): those whose desired state
     * is active.
     *
     * <p>The port is what keeps {@code flow-config} — the layer below — from
     * having to read a column the layer above it introduces.
     */
    @Bean
    ActiveFlows activeFlows(DSLContext dsl, FlowStateRepository states) {
        return () -> states.flowIdsInState(dsl, FlowState.ACTIVE);
    }

    @Bean
    FlowConfigRevisionRepository flowConfigRevisionRepository() {
        return new FlowConfigRevisionRepository(Clock.systemUTC());
    }

    @Bean
    FlowLifecycleService flowLifecycleService(
            DSLContext dsl,
            FlowConfigRepository configs,
            FlowConfigService configService,
            FlowStateRepository states,
            FlowConfigRevisionRepository revisions,
            FlowActivation activation,
            FlowJobScheduler scheduler,
            OperatorJournal journal,
            ObjectProvider<FlowAdminProperties> account,
            ObjectProvider<RunningCoveragePasses> coveragePasses) {

        // The one account the surface has (D128), or a placeholder where the
        // surface is not deployed at all — a name in the journal that nobody
        // logged in under would be worse than a stated placeholder, and the
        // journal never claims to be an audit trail (OPS-12).
        String actor = account.stream().findFirst()
                .map(FlowAdminProperties::username)
                .orElse("operator");
        return new FlowLifecycleService(
                dsl, configs, configService, states, revisions,
                new EntityPairRepository(), activation, scheduler, journal, actor,
                // Второе, что держит документ потока (D146, FAPI-3.5). Через
                // ObjectProvider, потому что «способность покрытия не
                // подключена» — законное развёртывание, и в нём отказ у пути
                // сохранения ровно один, как и до неё.
                coveragePasses.getIfAvailable(RunningCoveragePasses::none));
    }

    /**
     * The HTTP surface (FAPI-1) and the single account that guards it
     * (FAPI-11).
     *
     * <p>A nested configuration rather than a file of its own: the two halves
     * are one capability, and the condition that separates them is easier to
     * read next to what it separates than one import away.
     */
    @Configuration
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    @ConditionalOnProperty(name = FlowAdminProperties.ENABLED_PROPERTY, havingValue = "true")
    @EnableConfigurationProperties(FlowAdminProperties.class)
    static class HttpSurface {

        @Bean
        FlowAdminController flowAdminController(FlowLifecycleService flows) {
            return new FlowAdminController(flows);
        }

        /**
         * Описание конфигурационного документа этого развёртывания (FAPI-15) —
         * из того же реестра секций, по которому идёт валидация, и ни из чего
         * иного.
         */
        @Bean
        ConfigurationSchemaController configurationSchemaController(SectionSchemaRegistry registry) {
            return new ConfigurationSchemaController(registry);
        }

        /**
         * Каталоги нативных полей, на чтение (FLD-5). Здесь, а не своей
         * конфигурацией с собственным условием: путь каталога поднимается вместе
         * с поверхностью и по её флагу — второго флага веб-слоя эта способность
         * не заводит, и записанный долг об обобщении FAPI-10 остаётся нетронутым.
         */
        @Bean
        FieldCatalogController fieldCatalogController(FieldCatalogs catalogs) {
            return new FieldCatalogController(catalogs);
        }
    }

    /**
     * Отказы, доходящие до поверхности исключением, — в том же виде, что и
     * доходящие исходом (FAPI-6). Без него единственный путь, на котором
     * решение не вернулось исходом, отвечал бы телом без поля {@code reason} —
     * и вызывающий, ветвящийся по коду причины, ломался бы именно там.
     *
     * <p><b>Условие — поднятый веб-слой, а не флаг управления потоками</b>, по
     * той же причине, что и у {@code Authentication} ниже: разбор без
     * управления потоками — поддерживаемое развёртывание (OPS-17.1), и внутри
     * {@code HttpSurface} этот бин не поднимался бы в нём вовсе, оставляя
     * консоль без единого {@code @RestControllerAdvice}. Веб-слой поднимается,
     * только если его попросила хотя бы одна способность (FAPI-10), так что
     * «есть веб-слой» и «есть чьим отказам придавать форму» — одно и то же.
     */
    @Configuration
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    static class ErrorBody {

        @Bean
        ApiErrors apiErrors() {
            return new ApiErrors();
        }
    }

    /**
     * Аутентификация — общая для всякой поверхности, которую поднял этот
     * артефакт, а не принадлежность управления потоками.
     *
     * <p>Отделена от {@code HttpSurface} выше потому, что учётная запись у
     * развёртывания одна (D128), а поверхностей теперь две и включаются они
     * порознь: разбор без управления потоками — поддерживаемое развёртывание
     * (OPS-17.1), и оно обязано требовать учётных данных так же. Условие —
     * включено управление потоками <b>или</b> консоль, а не «поднят веб-слой»:
     * с публичной группой (D148) веб-слой поднимается и там, где охранять
     * учётной записью нечего, и такое развёртывание учётной записи не заводит
     * вовсе (FAPI-11.5, PUB-1.2).
     *
     * <p>Префикс настроек этой учётной записи — {@code tasksyncronizer.admin-api}
     * — исторический: она была заведена первой поверхностью и осталась
     * единственной учётной записью ядра. Переименование сломало бы каждое
     * существующее развёртывание и не сказало бы ничего нового.
     *
     * <p>Правила доступа по-прежнему пишет ровно один модуль — {@code api},
     * владеющий цепочкой. Ни консоль, ни оболочка своей цепочки не приносят.
     */
    @Configuration
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    @Conditional(AClosedSurface.class)
    @EnableConfigurationProperties(FlowAdminProperties.class)
    static class Authentication {

        @Bean
        PasswordEncoder flowAdminPasswordEncoder() {
            return FlowAdminSecurity.passwordEncoder();
        }

        /**
         * Fails the context refresh — and so the service's start — when a
         * surface is up with no credentials set (FAPI-11.2). Coming up with a
         * known password is the very defect the surfaces are disabled by
         * default to avoid.
         */
        @Bean
        UserDetailsService flowAdminAccount(FlowAdminProperties properties) {
            return FlowAdminSecurity.singleAccount(properties);
        }

        @Bean
        SecurityFilterChain flowAdminSecurityFilterChain(HttpSecurity http) throws Exception {
            return FlowAdminSecurity.chain(http);
        }
    }

    /** Включена хотя бы одна поверхность, закрытая учётной записью (FAPI-11). */
    static final class AClosedSurface extends AnyNestedCondition {

        AClosedSurface() {
            super(ConfigurationPhase.REGISTER_BEAN);
        }

        @ConditionalOnProperty(name = FlowAdminProperties.ENABLED_PROPERTY, havingValue = "true")
        static final class FlowAdmin {
        }

        @ConditionalOnProperty(name = ConsoleProperties.ENABLED_PROPERTY, havingValue = "true")
        static final class Console {
        }
    }
}
