package org.tasksyncronizer.app;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.tasksyncronizer.connectors.mstfs.MsTfsConnector;
import org.tasksyncronizer.connectors.mstfs.MsTfsSettings;
import org.tasksyncronizer.core.connector.Connector;

/**
 * Puts the Microsoft TFS connector in the deployed service under the name a
 * flow's side declaration uses.
 *
 * <p><b>The bean name is the connector's name.</b> {@code InitialLoadConfiguration}
 * builds {@code Connectors.of(Map<String, Connector> byBeanName)}, so a side
 * declaring {@code "connector": "msTfs"} resolves to the bean named
 * {@code msTfs} and to nothing else. That is the whole of what flow
 * configuration says about a connector — a name, never a credential (N10, D90).
 *
 * <p>The wiring lives here rather than in the connector module because a
 * connector knows the platform through {@code Connector} and the shapes in
 * {@code core/.../connector/} alone: no Spring, no jOOQ, no scheduler.
 *
 * <p><b>Conditional on the collection URL being configured</b>, so a deployment
 * that does not talk to TFS — and {@code java -jar app.jar} as a smoke check
 * (N6) — still starts, simply serving no connector by that name. A flow that
 * then names it is refused at activation, which says so plainly, rather than
 * failing every batch under the flow's lock tick after tick.
 *
 * <p>A deployment reaching two TFS collections is two beans under two names.
 * One caveat belongs with that: the client library's transport settings — proxy,
 * redirects, HTTP version, connect timeout — are <b>per process</b>, not per
 * client, so two collections share them (D-T4).
 */
@Configuration
class MsTfsConfiguration {

    private static final Logger LOG = LoggerFactory.getLogger(MsTfsConfiguration.class);

    /**
     * Settings come from Spring's {@link Environment}, whose highest-precedence
     * source is the process environment — so the documented answer is still two
     * environment variables, and the core still never sees either of them: the
     * only thing that crosses into this module is a {@link Connector}.
     *
     * <p>Put the personal access token in the deployment's environment or its
     * secret manager, never in a checked-in properties file and never in flow
     * configuration, which has nowhere to put one (D90, D91).
     */
    @Bean(name = MsTfsConnector.NAME)
    @ConditionalOnProperty(name = MsTfsSettings.COLLECTION_URL_VARIABLE)
    Connector msTfs(Environment environment) {
        MsTfsSettings settings = MsTfsSettings.from(environment::getProperty);
        LOG.info("Serving connector '{}' against {}", MsTfsConnector.NAME, settings.collectionUrl());
        return MsTfsConnector.using(settings);
    }
}
