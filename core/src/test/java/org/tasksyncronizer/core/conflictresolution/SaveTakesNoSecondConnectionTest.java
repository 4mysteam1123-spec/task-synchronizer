package org.tasksyncronizer.core.conflictresolution;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.jooq.DSLContext;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.flowconfig.AbstractFlowConfigPostgresTest;
import org.tasksyncronizer.core.flowconfig.DeployedConnectors;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.flowconfig.FlowConfigSaveResult;
import org.tasksyncronizer.core.flowconfig.FlowConfigService;
import org.tasksyncronizer.core.flowconfig.FlowConfigValidator;
import org.tasksyncronizer.core.flowconfig.SectionSchemaRegistry;
import org.tasksyncronizer.core.mapping.EnumDictionaryFields;
import org.tasksyncronizer.core.mapping.MappingSections;
import org.tasksyncronizer.core.orchestration.FlowRepository;
import org.tasksyncronizer.core.pair.EntityPairRepository;

import javax.sql.DataSource;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.UncheckedIOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * CR-10.1, D11: the rule about a change reads on the connection its caller is
 * already holding, and never takes a second one.
 *
 * <p><b>Why this is a test and not a comment.</b> The save path validates
 * <em>inside</em> its own transaction, so a rule that reaches for the pooled
 * {@code DSLContext} holds one connection and asks for another. Nothing fails
 * while the pool is wide: it fails when as many saves run at once as the pool is
 * deep, and then every one of them waits for a connection nobody will release.
 * The surface's dry validation (FAPI-13) stands on the same path and is called
 * on every trial run, so there are more competing callers than the save button
 * suggests.
 *
 * <p>Pinned by refusal rather than by a timeout: the data source below hands out
 * one connection and throws on a second, so the defect is a failed test in two
 * seconds instead of a hung one after however long a pool waits.
 */
class SaveTakesNoSecondConnectionTest extends AbstractFlowConfigPostgresTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    @DisplayName("CR-10.1: the master rule reads on the save's own transaction")
    void theSavePathValidatesWithoutTakingASecondConnection() {
        UUID flowId = UUID.randomUUID();
        new FlowRepository(DSL.using(dataSource(), SQLDialect.POSTGRES)).create(flowId);

        OneAtATime source = new OneAtATime(dataSource());
        DSLContext oneConnection = DSL.using(source, SQLDialect.POSTGRES);
        FlowConfigService service = new FlowConfigService(
                oneConnection,
                new FlowConfigRepository(),
                new FlowConfigValidator(
                        SectionSchemaRegistry.of(
                                MasterSections.master(new StoredMasterFacts(
                                        new FlowConfigRepository(), new EntityPairRepository())),
                                MappingSections.mappings(EnumDictionaryFields.none())),
                        DeployedConnectors.named(java.util.Set.of("own-system", "jira"))));

        FlowConfigSaveResult result = service.save(oneConnection, flowId, document(), 0);

        assertThat(result)
                .as("a second connection here is a deadlock at pool depth, and the read is about"
                        + " the very row this transaction is replacing")
                .isInstanceOf(FlowConfigSaveResult.Saved.class);
        assertThat(source.mostOpenAtOnce())
                .as("the rule is handed the caller's unit of work; it holds none of its own")
                .isEqualTo(1);
    }

    private static JsonNode document() {
        try {
            return MAPPER.readTree("""
                    {"sides": {"A": {"connector": "own-system", "own": true},
                               "B": {"connector": "jira"}},
                     "master": {"side": "B"},
                     "selections": {"task": {"mappings": {
                        "A": {"canonFields": {"title": {"kind": "scalar"}},
                              "read": {"title": [{"nativeField": "name", "expression": "name"}]},
                              "write": {"title": [{"nativeField": "name", "expression": "$"}]}},
                        "B": {"canonFields": {"title": {"kind": "scalar"}},
                              "read": {"title": [{"nativeField": "summary", "expression": "summary"}]},
                              "write": {"title": [{"nativeField": "summary", "expression": "$"}]}}}}}}""");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** A data source that refuses to lend a second connection while one is out. */
    private static final class OneAtATime implements DataSource {

        private final DataSource delegate;
        private final AtomicInteger open = new AtomicInteger();
        private volatile int mostOpenAtOnce;

        OneAtATime(DataSource delegate) {
            this.delegate = delegate;
        }

        int mostOpenAtOnce() {
            return mostOpenAtOnce;
        }

        @Override
        public Connection getConnection() throws SQLException {
            int now = open.incrementAndGet();
            mostOpenAtOnce = Math.max(mostOpenAtOnce, now);
            if (now > 1) {
                open.decrementAndGet();
                throw new SQLException("a second connection was taken while the first was held —"
                        + " at pool depth that is every concurrent save waiting on a connection"
                        + " no one will release");
            }
            Connection connection = delegate.getConnection();
            return (Connection) java.lang.reflect.Proxy.newProxyInstance(
                    Connection.class.getClassLoader(), new Class<?>[]{Connection.class},
                    (proxy, method, args) -> {
                        if ("close".equals(method.getName())) {
                            open.decrementAndGet();
                        }
                        return method.invoke(connection, args);
                    });
        }

        @Override
        public Connection getConnection(String username, String password) throws SQLException {
            return getConnection();
        }

        @Override
        public PrintWriter getLogWriter() throws SQLException {
            return delegate.getLogWriter();
        }

        @Override
        public void setLogWriter(PrintWriter out) throws SQLException {
            delegate.setLogWriter(out);
        }

        @Override
        public void setLoginTimeout(int seconds) throws SQLException {
            delegate.setLoginTimeout(seconds);
        }

        @Override
        public int getLoginTimeout() throws SQLException {
            return delegate.getLoginTimeout();
        }

        @Override
        public Logger getParentLogger() throws SQLFeatureNotSupportedException {
            return delegate.getParentLogger();
        }

        @Override
        public <T> T unwrap(Class<T> iface) throws SQLException {
            return delegate.unwrap(iface);
        }

        @Override
        public boolean isWrapperFor(Class<?> iface) throws SQLException {
            return delegate.isWrapperFor(iface);
        }
    }
}
