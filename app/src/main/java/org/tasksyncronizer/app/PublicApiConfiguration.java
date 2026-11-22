package org.tasksyncronizer.app;

import org.jooq.DSLContext;
import org.springdoc.core.models.GroupedOpenApi;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.autoconfigure.condition.NoneNestedConditions;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.SecurityFilterChain;
import org.tasksyncronizer.api.ConsoleProperties;
import org.tasksyncronizer.api.FlowAdminProperties;
import org.tasksyncronizer.api.FlowAdminSecurity;
import org.tasksyncronizer.api.publicapi.PublicApi;
import org.tasksyncronizer.api.publicapi.PublicApiProperties;
import org.tasksyncronizer.api.publicapi.PublicPairController;
import org.tasksyncronizer.core.flowconfig.DeployedConnectors;
import org.tasksyncronizer.core.pairinspection.PublicPairLookup;

/**
 * Публичная группа путей для других сервисов (PUB-1 — PUB-8).
 *
 * <p>Собственным флагом, а не флагом консоли или управления: группа открыта без
 * аутентификации (D148), и подниматься вместе с чужой поверхностью значило бы
 * открывать её там, где об этом не просили.
 *
 * <p>Цепочки фильтров здесь только проводятся: правила доступа пишет модуль
 * {@code api}. Соединение — из пула, лока потока нет (D34, PUB-8).
 */
@Configuration
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnProperty(name = PublicApiProperties.ENABLED_PROPERTY, havingValue = "true")
@EnableConfigurationProperties(PublicApiProperties.class)
class PublicApiConfiguration {

    @Bean
    PublicPairLookup publicPairLookup(DSLContext dsl) {
        return new PublicPairLookup(dsl);
    }

    @Bean
    PublicPairController publicPairController(PublicPairLookup lookup, DeployedConnectors deployed) {
        return new PublicPairController(lookup, deployed);
    }

    @Bean
    GroupedOpenApi publicApiDescription() {
        return PublicApi.description();
    }

    /**
     * Раньше всякой другой цепочки: у основной нет {@code securityMatcher}, и,
     * стоя первой, она забрала бы публичные пути себе.
     */
    @Bean
    @Order(Ordered.HIGHEST_PRECEDENCE)
    SecurityFilterChain publicApiSecurityFilterChain(HttpSecurity http) throws Exception {
        return FlowAdminSecurity.publicChain(http);
    }

    /**
     * Ни управления, ни консоли: всё, кроме публичной группы, отклоняется, и
     * учётной записи не заводится (PUB-1.2, FAPI-11.5).
     *
     * <p>Условия внешнего класса повторены здесь, и это не небрежность:
     * сканирование компонентов находит вложенную конфигурацию само и
     * проверяет только её собственные условия. Без них она поднималась бы в
     * любом развёртывании без закрытых поверхностей — включая то, где веб-слоя
     * нет вовсе, и где нет {@code HttpSecurity}, из которого строить цепочку.
     */
    @Configuration
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    @ConditionalOnProperty(name = PublicApiProperties.ENABLED_PROPERTY, havingValue = "true")
    @Conditional(NoClosedSurface.class)
    static class OnlyThePublicGroup {

        @Bean
        SecurityFilterChain denyAllSecurityFilterChain(HttpSecurity http) throws Exception {
            return FlowAdminSecurity.denyAllChain(http);
        }
    }

    static final class NoClosedSurface extends NoneNestedConditions {

        NoClosedSurface() {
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
