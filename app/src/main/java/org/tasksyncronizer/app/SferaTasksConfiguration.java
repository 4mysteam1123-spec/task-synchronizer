package org.tasksyncronizer.app;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.tasksyncronizer.connectors.sferatasks.SferaTasksConnector;
import org.tasksyncronizer.connectors.sferatasks.SferaTasksSettings;
import org.tasksyncronizer.core.connector.Connector;

/**
 * Puts the sferaTasks connector in the deployed service under the name a flow's
 * side declaration uses.
 *
 * <p><b>The bean name is the connector's name.</b> {@code InitialLoadConfiguration}
 * builds {@code Connectors.of(Map<String, Connector> byBeanName)}, so a side
 * declaring {@code "connector": "sferaTasks"} resolves to the bean named
 * {@code sferaTasks} and to nothing else. That is the whole of what flow
 * configuration says about a connector — a name, never a credential (N10, D90).
 *
 * <p>The wiring lives here rather than in the connector module because a
 * connector knows the platform through {@code Connector} and the shapes in
 * {@code core/.../connector/} alone: no Spring, no jOOQ, no scheduler. Making
 * every future connector a Spring module to save one bean method here would
 * trade that for nothing.
 *
 * <p><b>Conditional on the base URL being configured</b>, so a deployment that
 * does not talk to sferaTasks — and {@code java -jar app.jar} as a smoke check
 * (N6) — still starts, simply serving no connector by that name. A flow that
 * then names it is refused at activation, which says so plainly, rather than
 * failing every batch under the flow's lock tick after tick.
 */
@Configuration
class SferaTasksConfiguration {

    private static final Logger LOG = LoggerFactory.getLogger(SferaTasksConfiguration.class);

    /**
     * Settings come from Spring's {@link Environment}, whose highest-precedence
     * source is the process environment — so the documented answer is still two
     * environment variables, and the core still never sees either of them: the
     * only thing that crosses into this module is a {@link Connector}.
     *
     * <p>Put the token in the deployment's environment or its secret manager,
     * never in a checked-in properties file and never in flow configuration,
     * which has nowhere to put one (D90, D91).
     */
    @Bean(name = SferaTasksConnector.NAME)
    @ConditionalOnProperty(name = SferaTasksSettings.BASE_URL_VARIABLE)
    Connector sferaTasks(Environment environment) {
        SferaTasksSettings settings = SferaTasksSettings.from(environment::getProperty);
        LOG.info("Serving connector '{}' against {}", SferaTasksConnector.NAME, settings.baseUrl());
        return SferaTasksConnector.using(settings);
    }
}
