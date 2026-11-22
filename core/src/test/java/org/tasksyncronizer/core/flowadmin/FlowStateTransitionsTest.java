package org.tasksyncronizer.core.flowadmin;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * FAPI-4 / D126: закрытая таблица переходов желаемого состояния.
 */
class FlowStateTransitionsTest {

    @Test
    @DisplayName("D126: таблица переходов закрыта и снаружи не переписывается")
    void theClosedSetCannotBeReopenedByItsOwnCaller() {
        assertThatThrownBy(() -> FlowStateTransitions.targetsFrom(FlowState.ACTIVE).clear())
                .as("Map.copyOf копирует карту, но не множества в ней: живой EnumSet, отданный"
                        + " наружу, переписывался бы одним вызовом — и закрытое множество"
                        + " переставало бы быть закрытым, ничего при этом не бросив")
                .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> FlowStateTransitions.targetsFrom(FlowState.STOPPED)
                .add(FlowState.STOPPED))
                .isInstanceOf(UnsupportedOperationException.class);

        assertThat(FlowStateTransitions.isAllowed(FlowState.ACTIVE, FlowState.STOPPED)).isTrue();
        assertThat(FlowStateTransitions.targetsFrom(FlowState.ACTIVE))
                .containsExactlyInAnyOrder(FlowState.STOPPED, FlowState.ACTIVE);
    }
}
