package org.tasksyncronizer.core.flowconfig;

import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * §8.3: the flow's configuration and its version live on the {@code flow} row
 * orchestration created for {@code lock_key} (D120). This capability extends
 * that table; it must not disturb the lock key, which is what makes multi-node
 * deployment safe (D34, N11).
 */
class FlowConfigSchemaTest extends AbstractFlowConfigPostgresTest {

    @Test
    void migrationAddsConfigAndVersionToTheExistingFlowTable() throws Exception {
        Map<String, String> columns = columnTypesOf("flow");

        // Точный набор, а не «содержит»: колонка, появившаяся на этой строке
        // незамеченной, — это способность, расширившая чужую таблицу молча.
        // Поэтому список пополняет то изменение, которое колонку вводит, и
        // рядом с каждой чужой колонкой написано, чья она.
        assertThat(columns).containsExactlyInAnyOrderEntriesOf(Map.of(
                "id", "uuid",
                // orchestration's (D120)
                "lock_key", "bigint",
                "config", "jsonb",
                "config_version", "bigint",
                // flow-admin-api's желаемое состояние потока (FAPI-4, V16)
                "state", "text",
                // flow-admin-api's отображаемое имя потока (FAPI-17, V26):
                // необязательное, задаваемое человеком, уникальное в
                // развёртывании по нормализованному значению. Ни один
                // обработчик задания его не читает.
                "name", "text"));
    }

    @Test
    void configIsNullableSoAFlowMayExistBeforeItIsConfigured() throws Exception {
        assertThat(isNullable("flow", "config"))
                .as("a flow with no configuration document is not active, not invalid")
                .isTrue();
    }

    @Test
    void configVersionIsNotNullAndStartsAtZero() throws Exception {
        UUID flowId = UUID.randomUUID();
        try (Connection connection = dataSource().getConnection();
                Statement statement = connection.createStatement()) {
            statement.execute("insert into flow (id) values ('" + flowId + "')");
        }

        assertThat(isNullable("flow", "config_version")).isFalse();
        assertThat(configVersionOf(flowId))
                .as("an unconfigured flow is at version 0, so the first save reads and writes a definite version")
                .isEqualTo(0L);
    }

    @Test
    void lockKeyKeepsItsSequenceDefault() throws Exception {
        UUID flowId = UUID.randomUUID();
        try (Connection connection = dataSource().getConnection();
                Statement statement = connection.createStatement()) {
            statement.execute("insert into flow (id) values ('" + flowId + "')");

            try (ResultSet resultSet = statement.executeQuery(
                    "select lock_key from flow where id = '" + flowId + "'")) {
                assertThat(resultSet.next()).isTrue();
                assertThat(resultSet.getLong("lock_key")).isNotZero();
            }
        }
    }

    private static long configVersionOf(UUID flowId) throws Exception {
        try (Connection connection = dataSource().getConnection();
                Statement statement = connection.createStatement();
                ResultSet resultSet = statement.executeQuery(
                        "select config_version from flow where id = '" + flowId + "'")) {
            assertThat(resultSet.next()).isTrue();
            return resultSet.getLong("config_version");
        }
    }

    private static boolean isNullable(String table, String column) throws Exception {
        try (Connection connection = dataSource().getConnection();
                Statement statement = connection.createStatement();
                ResultSet resultSet = statement.executeQuery(
                        "select is_nullable from information_schema.columns where table_name = '"
                                + table + "' and column_name = '" + column + "'")) {
            assertThat(resultSet.next()).as("column %s.%s exists", table, column).isTrue();
            return "YES".equals(resultSet.getString("is_nullable"));
        }
    }

    private static Map<String, String> columnTypesOf(String table) throws Exception {
        Map<String, String> columns = new LinkedHashMap<>();
        try (Connection connection = dataSource().getConnection();
                Statement statement = connection.createStatement();
                ResultSet resultSet = statement.executeQuery(
                        "select column_name, data_type from information_schema.columns"
                                + " where table_name = '" + table + "' order by ordinal_position")) {
            while (resultSet.next()) {
                columns.put(resultSet.getString("column_name"), resultSet.getString("data_type"));
            }
        }
        return columns;
    }
}
