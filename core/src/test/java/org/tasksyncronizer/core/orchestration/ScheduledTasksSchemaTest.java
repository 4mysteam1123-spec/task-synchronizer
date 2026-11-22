package org.tasksyncronizer.core.orchestration;

import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The scheduler's task table is db-scheduler's own schema, not ours: it is
 * read and written by {@code JdbcTaskRepository}, which selects these exact
 * column names. A missing or wrongly-typed column would surface as a runtime
 * SQL error on the first poll, so it is asserted here directly.
 */
class ScheduledTasksSchemaTest extends AbstractOrchestrationPostgresTest {

    @Test
    void migrationCreatesTheTableDbSchedulerReadsAndWrites() throws Exception {
        Map<String, String> columns = columnTypesOf("scheduled_tasks");

        assertThat(columns).containsExactlyInAnyOrderEntriesOf(Map.ofEntries(
                Map.entry("task_name", "text"),
                Map.entry("task_instance", "text"),
                Map.entry("task_data", "bytea"),
                Map.entry("execution_time", "timestamp with time zone"),
                Map.entry("picked", "boolean"),
                Map.entry("picked_by", "text"),
                Map.entry("last_success", "timestamp with time zone"),
                Map.entry("last_failure", "timestamp with time zone"),
                Map.entry("consecutive_failures", "integer"),
                Map.entry("last_heartbeat", "timestamp with time zone"),
                Map.entry("version", "bigint"),
                Map.entry("priority", "smallint")));
    }

    @Test
    void taskIdentityIsThePrimaryKey() throws Exception {
        assertThat(primaryKeyColumnsOf("scheduled_tasks"))
                .as("db-scheduler identifies an execution by (task_name, task_instance)")
                .containsExactly("task_name", "task_instance");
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

    private static java.util.List<String> primaryKeyColumnsOf(String table) throws Exception {
        java.util.List<String> columns = new java.util.ArrayList<>();
        try (Connection connection = dataSource().getConnection();
                Statement statement = connection.createStatement();
                ResultSet resultSet = statement.executeQuery(
                        "select a.attname from pg_index i"
                                + " join pg_attribute a on a.attrelid = i.indrelid"
                                + " and a.attnum = any(i.indkey)"
                                + " where i.indrelid = '" + table + "'::regclass and i.indisprimary"
                                + " order by array_position(i.indkey, a.attnum)")) {
            while (resultSet.next()) {
                columns.add(resultSet.getString(1));
            }
        }
        return columns;
    }
}
