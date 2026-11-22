package org.tasksyncronizer.core.coverage;

import org.jooq.DSLContext;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.connector.ScopeDescriptor;
import org.tasksyncronizer.core.flowadmin.RunningCoveragePass;
import org.tasksyncronizer.core.flowconfig.AbstractFlowConfigPostgresTest;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.orchestration.FlowRepository;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * What the save path is told holds a flow's document — and what has stopped
 * holding it (COV-13, FAPI-3.5).
 *
 * <p>The two releases are not alternatives. Cancellation alone leaves a document
 * nobody can ever save if the person did not come back; a TTL alone leaves
 * "you may not edit for another forty minutes, and there is nothing you can do
 * about it" exactly when somebody has worked out what to edit. So the TTL is
 * spent here, where the question is actually asked, and it runs from the
 * <b>last requested page</b> rather than from the start: an enumeration
 * somebody is paging is alive by definition.
 */
class CoveragePassesTest extends AbstractFlowConfigPostgresTest {

    private static final String TASK = "task";
    private static final Instant NOON = Instant.parse("2026-09-15T12:00:00Z");

    private final CoveragePassRepository repository = new CoveragePassRepository();

    @Test
    @DisplayName("FAPI-3.5: a running enumeration is named to the save path, side and start included")
    void aRunningEnumerationIsNamedToTheSavePath() {
        UUID flowId = newFlow();
        repository.begin(dsl(), new CoverageUnit(flowId, TASK, SideLabel.B, "default"),
                ScopeDescriptor.everything(), 1L, NOON);

        assertThat(passesAt(NOON.plusSeconds(60)).of(dsl(), flowId))
                .containsExactly(new RunningCoveragePass(TASK, SideLabel.B, NOON));
    }

    @Test
    @DisplayName("COV-13.1: an enumeration nobody has paged past its TTL holds nothing any more")
    void anEnumerationNobodyHasPagedPastItsTtlHoldsNothing() {
        UUID flowId = newFlow();
        repository.begin(dsl(), new CoverageUnit(flowId, TASK, SideLabel.B, "default"),
                ScopeDescriptor.everything(), 1L, NOON);

        assertThat(passesAt(NOON.plus(Duration.ofHours(2))).of(dsl(), flowId))
                .as("the TTL is spent where the question is asked, so a closed tab does not"
                        + " leave a document nobody can ever save")
                .isEmpty();
        assertThat(repository.find(dsl(), new CoverageUnit(flowId, TASK, SideLabel.B, "default")))
                .isEmpty();
    }

    @Test
    @DisplayName("COV-13.3: a finished result holds nothing and is not swept as abandoned")
    void aFinishedResultHoldsNothingAndIsNotSweptAsAbandoned() {
        UUID flowId = newFlow();
        CoverageUnit unit = new CoverageUnit(flowId, TASK, SideLabel.A, "default");
        CoveragePass pass = repository.begin(dsl(), unit, ScopeDescriptor.everything(), 1L, NOON);
        repository.advance(dsl(), pass.id(), java.util.Optional.empty(), true, 10, 0, 0, NOON);

        assertThat(passesAt(NOON.plus(Duration.ofHours(2))).of(dsl(), flowId)).isEmpty();
        assertThat(repository.find(dsl(), unit))
                .as("a result an operator keeps to come back to is released by its own"
                        + " retention, not by the abandoned-pass TTL")
                .isPresent();
    }

    @Test
    @DisplayName("COV-13: the sweep goes through the asker's own connection and takes no second one")
    void theSweepGoesThroughTheAskersOwnConnection() {
        UUID flowId = newFlow();
        CoverageUnit unit = new CoverageUnit(flowId, TASK, SideLabel.B, "default");
        repository.begin(dsl(), unit, ScopeDescriptor.everything(), 1L, NOON);

        // The save path asks from inside its own transaction. Answered over a
        // context of the capability's own, this would take a second connection
        // out of the pool while the asker still holds the first — every
        // concurrent save holding one and waiting for another, which is a pool
        // exhausted rather than a save refused. Observed from inside a
        // transaction that is then rolled back: what the sweep did rolls back
        // with it only if it went through this very connection.
        assertThatThrownBy(() -> dsl().transaction(configuration -> {
            DSLContext tx = DSL.using(configuration);
            assertThat(passesAt(NOON.plus(Duration.ofHours(2))).of(tx, flowId)).isEmpty();
            throw new IllegalStateException("rolled back on purpose");
        })).hasMessage("rolled back on purpose");

        assertThat(repository.find(dsl(), unit))
                .as("the release rolled back with the asker's transaction, which it can only do"
                        + " if it went through that same connection; and losing it costs one"
                        + " repetition of two deletes over a table holding a row per unit"
                        + " under enumeration")
                .isPresent();
    }

    private CoveragePasses passesAt(Instant now) {
        return new CoveragePasses(repository,
                new CoverageRetention(Duration.ofMinutes(30), Duration.ofDays(7)),
                Clock.fixed(now, ZoneOffset.UTC));
    }

    private static DSLContext dsl() {
        return DSL.using(dataSource(), SQLDialect.POSTGRES);
    }

    private static UUID newFlow() {
        UUID flowId = UUID.randomUUID();
        new FlowRepository(dsl()).create(flowId);
        return flowId;
    }
}
