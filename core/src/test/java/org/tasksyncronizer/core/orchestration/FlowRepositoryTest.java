package org.tasksyncronizer.core.orchestration;

import org.jooq.DSLContext;
import org.jooq.SQLDialect;
import org.jooq.exception.IntegrityConstraintViolationException;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * D120: the advisory-lock key is a dedicated sequence-backed column, never a
 * hash of {@code flow_id} — two distinct flows must not be able to collide on
 * it, by construction.
 */
class FlowRepositoryTest extends AbstractOrchestrationPostgresTest {

    private DSLContext dsl;
    private FlowRepository repository;

    @BeforeEach
    void setUp() {
        dsl = DSL.using(dataSource(), SQLDialect.POSTGRES);
        repository = new FlowRepository(dsl);
    }

    @Test
    void createAssignsEachFlowItsOwnLockKey() {
        long first = repository.create(UUID.randomUUID());
        long second = repository.create(UUID.randomUUID());

        assertThat(first).isNotEqualTo(second);
    }

    @Test
    void createdLockKeyIsReadableBack() {
        UUID flowId = UUID.randomUUID();

        long lockKey = repository.create(flowId);

        assertThat(repository.findLockKey(flowId)).hasValue(lockKey);
    }

    @Test
    void unknownFlowHasNoLockKey() {
        assertThat(repository.findLockKey(UUID.randomUUID())).isEmpty();
    }

    @Test
    void flowInsertedWithoutALockKeyStillGetsOneFromTheSequence() {
        // The operator-facing path is raw SQL against the tables (N8: no UI in
        // v1), so "no code path can create a flow without a lock key" has to
        // hold for a plain INSERT too, not only for FlowRepository.create.
        UUID flowId = UUID.randomUUID();

        dsl.execute("insert into flow (id) values (?)", flowId);

        assertThat(repository.findLockKey(flowId)).isPresent();
    }

    @Test
    void twoFlowsCannotShareALockKey() {
        UUID existing = UUID.randomUUID();
        long lockKey = repository.create(existing);

        assertThatThrownBy(() -> dsl.execute(
                "insert into flow (id, lock_key) values (?, ?)", UUID.randomUUID(), lockKey))
                .isInstanceOf(IntegrityConstraintViolationException.class);
    }
}
