package org.tasksyncronizer.core.canon;

import org.flywaydb.core.Flyway;
import org.jooq.DSLContext;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import org.tasksyncronizer.core.orchestration.FlowRepository;
import org.tasksyncronizer.core.pair.EntityPairIdentity;
import org.tasksyncronizer.core.pair.EntityPairRepository;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Instant;
import java.util.UUID;

/**
 * Shared Testcontainers Postgres + Flyway-migrated {@link DSLContext} for
 * tests that exercise the {@code entity_pair} snapshot columns against a
 * real database. One container and one JDBC connection for every subclass,
 * rather than each test class standing up (and leaking a connection from)
 * its own.
 */
@Testcontainers
abstract class AbstractSnapshotPostgresTest {

    /** These tests do not reason about time; the pair just needs one. */
    private static final Instant CREATED_AT = Instant.parse("2026-08-19T10:00:00Z");

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    private static Connection connection;

    static DSLContext dsl;

    @BeforeAll
    static void migrateAndConnect() throws SQLException {
        Flyway.configure()
                .dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
                .load()
                .migrate();

        connection = DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        dsl = DSL.using(connection, SQLDialect.POSTGRES);
    }

    @AfterAll
    static void closeConnection() throws SQLException {
        connection.close();
    }

    /**
     * A pair for a snapshot to belong to.
     *
     * <p>A snapshot is a property of an existing pair, not a way of bringing
     * one into being: entity-pair-lifecycle's identity and state columns are
     * NOT NULL on this same row, so {@link EntityPairSnapshotRepository#save}
     * updates a pair rather than inserting one.
     */
    static UUID newPair() {
        UUID flowId = UUID.randomUUID();
        new FlowRepository(dsl).create(flowId);
        return new EntityPairRepository()
                .createPending(dsl, new EntityPairIdentity(flowId, "task", "own-1", "ext-1"), CREATED_AT)
                .id();
    }
}
