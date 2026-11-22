-- db-scheduler's own task table (D33): the embedded scheduler keeps every
-- scheduled execution here, which is what makes "add a flow" a data
-- operation rather than a deploy (F12), and what makes task claiming
-- cluster-safe across concurrently running instances (N11) without an
-- external coordinator.
--
-- The column set is dictated by db-scheduler's JdbcTaskRepository, not by
-- this project — it selects and updates these exact names, so the table is
-- reproduced here as the library defines it for PostgreSQL rather than
-- adapted to local conventions. `priority` is included so the polling
-- strategy can be switched to priority ordering later without a migration.
create table scheduled_tasks
(
    task_name            text                     not null,
    task_instance        text                     not null,
    task_data            bytea,
    execution_time       timestamp with time zone not null,
    picked               boolean                  not null,
    picked_by            text,
    last_success         timestamp with time zone,
    last_failure         timestamp with time zone,
    consecutive_failures integer,
    last_heartbeat       timestamp with time zone,
    version              bigint                   not null,
    priority             smallint,
    primary key (task_name, task_instance)
);

create index scheduled_tasks_execution_time_idx on scheduled_tasks (execution_time);
create index scheduled_tasks_last_heartbeat_idx on scheduled_tasks (last_heartbeat);
create index scheduled_tasks_priority_execution_time_idx on scheduled_tasks (priority desc, execution_time asc);
