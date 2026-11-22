package org.tasksyncronizer.core.orchestration;

import org.jooq.DSLContext;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.guardrail.ProductionSources;
import org.tasksyncronizer.core.operatorconsole.IncidentIntake;
import org.tasksyncronizer.core.operatorconsole.IncidentReportingJob;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * A handler reaches its window through the <b>assembled</b> chain, not only
 * through {@link FlowLock} (D145, ORCH-3).
 *
 * <p>Every registration this deployment schedules is wrapped in a decorator, and
 * {@link FlowJobHandler}'s three-argument {@code run} is defaulted to dropping
 * the window — right for a handler that wants none, silently wrong for anything
 * that stands in front of one. Inherited there, the chain reads
 * {@code FlowJobScheduler} → decorator → default → two-argument {@code run} →
 * {@code FlowLockWindow.neverReleased()}, and the attachment job holds the
 * flow's advisory lock for the whole of a hundred-megabyte upload — the one
 * thing the window exists to prevent.
 *
 * <p><b>Why it took a test of its own.</b> The mechanism's tests drive
 * {@code FlowLock} directly and are green on a deployment where the window never
 * releases, because the defect is in the wiring between them. So this one goes
 * the way a running node goes: schedule a job, let db-scheduler pick it up, and
 * ask from inside the window whether another connection can take that flow's
 * lock.
 */
class FlowJobDecoratorKeepsTheWindowTest extends AbstractOrchestrationPostgresTest {

    private FlowJobScheduler scheduler;

    @AfterEach
    void stopScheduler() {
        if (scheduler != null) {
            scheduler.close();
        }
        DSL.using(dataSource(), SQLDialect.POSTGRES).execute("delete from scheduled_tasks");
    }

    @Test
    @DisplayName("ORCH-3.5: the lock is genuinely down inside the window of a scheduled, decorated job")
    void aDecoratedHandlerStillGetsAWindowThatReleasesTheLock() {
        DSLContext dsl = DSL.using(dataSource(), SQLDialect.POSTGRES);
        UUID flowId = UUID.randomUUID();
        new FlowRepository(dsl).create(flowId);

        AtomicBoolean anotherConnectionGotTheLock = new AtomicBoolean();
        AtomicBoolean ran = new AtomicBoolean();
        FlowJobHandler job = new FlowJobHandler() {
            @Override
            public void run(UUID flow, DSLContext lockedContext) {
                throw new AssertionError("the scheduler must reach the windowed form");
            }

            @Override
            public void run(UUID flow, DSLContext lockedContext, FlowLockWindow window) {
                window.outsideTheLock(() -> {
                    anotherConnectionGotTheLock.set(
                            new FlowLock(dataSource()).tryRunExclusively(flow, other -> { }));
                    return null;
                });
                ran.set(true);
            }
        };

        Map<FlowJobKind, FlowJobHandler> registry = new EnumMap<>(FlowJobKind.class);
        // Registered exactly as the deployment registers one: through the
        // decorator every registration is wrapped in.
        registry.put(FlowJobKind.ATTACHMENT_TRANSFER,
                IncidentReportingJob.reporting(
                        new FlowJobHandlerRegistration(FlowJobKind.ATTACHMENT_TRANSFER, job),
                        IncidentIntake.logging()).handler());
        scheduler = FlowJobScheduler.create(dataSource(), registry,
                new FlowJobSchedulerSettings(Duration.ofMillis(50), 2));
        scheduler.start();
        scheduler.schedule(flowId, FlowJobKind.ATTACHMENT_TRANSFER, Duration.ofHours(1));

        await().atMost(20, TimeUnit.SECONDS).untilTrue(ran);
        assertThat(anotherConnectionGotTheLock.get())
                .as("with the decorator inheriting the window-dropping default, this is false in the"
                        + " assembled application and true in every test that drives FlowLock"
                        + " directly — a hundred-megabyte upload then delays that flow's poll tick"
                        + " by exactly its own duration (D16, D145)")
                .isTrue();
    }

    @Test
    @DisplayName("D145: a handler standing in front of another handler passes the window on")
    void everyDecoratorDeclaresTheWindowedForm() {
        List<Path> decorators = ProductionSources.matching(
                        ProductionSources.all(), Pattern.compile("implements\\s+FlowJobHandler"))
                .stream()
                .filter(source -> Pattern.compile("FlowJobHandler\\s+\\w+\\s*;").matcher(read(source)).find())
                .toList();

        assertThat(decorators)
                .as("a decorator over a job handler is where the window is lost without a symptom;"
                        + " if a second one appears it owes this override too")
                .isNotEmpty();
        for (Path decorator : decorators) {
            assertThat(read(decorator))
                    .as("%s stands in front of another handler and must hand the window on: the"
                            + " interface's default drops it, which turns every lock-releasing job"
                            + " kind behind it into one that never releases", decorator.getFileName())
                    .containsPattern("void\\s+run\\([^)]*FlowLockWindow[^)]*\\)");
        }
    }

    private static String read(Path source) {
        try {
            return Files.readString(source);
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }
}
