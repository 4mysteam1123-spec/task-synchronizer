package org.tasksyncronizer.core.flowadmin;

import org.jooq.DSLContext;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.flowconfig.AbstractFlowConfigPostgresTest;
import org.tasksyncronizer.core.orchestration.FlowRepository;
import org.tasksyncronizer.core.orchestration.UnknownFlowException;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * FAPI-4: желаемое состояние потока — закрытое множество с единственной точкой
 * входа, по образцу D12 и {@code PairLifecycle}.
 */
class FlowStateRepositoryTest extends AbstractFlowConfigPostgresTest {

    private DSLContext dsl;
    private FlowStateRepository states;

    @BeforeEach
    void setUp() {
        dsl = DSL.using(dataSource(), SQLDialect.POSTGRES);
        states = new FlowStateRepository();
    }

    @Test
    @DisplayName("FAPI-2.1: созданный поток остановлен")
    void aFlowThatNobodyAskedAnythingOfIsStopped() {
        UUID flowId = newFlow();

        assertThat(states.find(dsl, flowId))
                .as("поток, о котором никто ничего не просил, работы не делает")
                .contains(FlowState.STOPPED);
    }

    @Test
    @DisplayName("FAPI-4.1 / FAPI-4.2: оба перехода закрытого множества проходят")
    void bothTransitionsOfTheClosedSetAreTaken() {
        UUID flowId = newFlow();

        assertThat(states.transitionTo(dsl, flowId, FlowState.ACTIVE)).isEqualTo(FlowState.STOPPED);
        assertThat(states.find(dsl, flowId)).contains(FlowState.ACTIVE);

        assertThat(states.transitionTo(dsl, flowId, FlowState.STOPPED)).isEqualTo(FlowState.ACTIVE);
        assertThat(states.find(dsl, flowId)).contains(FlowState.STOPPED);
    }

    @Test
    @DisplayName("FAPI-4.3: повтор уже установленного состояния — успех")
    void askingForTheStateTheFlowIsAlreadyInSucceeds() {
        UUID flowId = newFlow();
        states.transitionTo(dsl, flowId, FlowState.ACTIVE);

        assertThat(states.transitionTo(dsl, flowId, FlowState.ACTIVE))
                .as("вызывающий, не получивший ответа, обязан иметь право повторить запрос")
                .isEqualTo(FlowState.ACTIVE);
        assertThat(states.find(dsl, flowId)).contains(FlowState.ACTIVE);

        assertThat(states.transitionTo(dsl, flowId, FlowState.STOPPED)).isEqualTo(FlowState.ACTIVE);
        assertThat(states.transitionTo(dsl, flowId, FlowState.STOPPED)).isEqualTo(FlowState.STOPPED);
        assertThat(states.find(dsl, flowId)).contains(FlowState.STOPPED);
    }

    @Test
    @DisplayName("FAPI-4: состояние вне закрытого множества поднимает исключение, а не молчит")
    void aStateOutsideTheClosedSetIsNeverReadBackQuietly() {
        UUID flowId = newFlow();
        // Значение, которого не знает ни один переход, в таблицу не попадает
        // вовсе: закрытое множество объявлено и на уровне базы (V16).
        assertThatThrownBy(() -> dsl.execute(
                "update flow set state = 'PAUSED' where id = ?", flowId))
                .as("колонку читает валидация при старте (FC-6); неизвестное значение не должно"
                        + " попадать в таблицу вообще")
                .hasMessageContaining("flow_state_is_known");
    }

    @Test
    @DisplayName("FAPI-4: у потока, которого нет, состояния тоже нет")
    void aFlowThatDoesNotExistHasNoState() {
        UUID absent = UUID.randomUUID();

        assertThat(states.find(dsl, absent)).isEmpty();
        assertThatThrownBy(() -> states.transitionTo(dsl, absent, FlowState.ACTIVE))
                .isInstanceOf(UnknownFlowException.class);
    }

    private UUID newFlow() {
        UUID flowId = UUID.randomUUID();
        new FlowRepository(dsl).create(flowId);
        return flowId;
    }
}
