package org.tasksyncronizer.core.connector;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Task 5.1: the in-process tier of D35's two-level retry, and — just as
 * importantly — where it stops.
 *
 * <p>The split is what makes the pair work. In-process retry handles what
 * resolves in seconds (a timeout, a 502, a rate-limit pause) without giving the
 * scheduled tick back and re-acquiring the flow lock. Everything that outlives
 * the process — the node dying, the external system being down for an hour —
 * is the scheduler's, because only a durable row survives a restart. An
 * in-process tier that tried to cover the second case would hold a flow's
 * advisory lock for the duration and block every other node from that flow
 * (D34).
 */
class ConnectorCallRetryTierTest {

    @Test
    void transientFailuresAreAbsorbedWithinTheScheduledExecution() {
        ExternalApiGuard guard = guard(3);
        AtomicInteger attempts = new AtomicInteger();

        String result = guard.call(() -> {
            if (attempts.incrementAndGet() < 3) {
                throw new TransientConnectorException("502 from the external API");
            }
            return "polled";
        });

        assertThat(result).isEqualTo("polled");
        assertThat(attempts).as("the scheduled tick never had to be re-run").hasValue(3);
    }

    /**
     * The handoff: once the in-process budget is spent, the failure escapes the
     * handler, and it escapes as something the scheduler can recognize as worth
     * running again rather than as a permanent error.
     */
    @Test
    void aFailureThatOutlastsTheInProcessBudgetEscapesToTheSchedulerTier() {
        ExternalApiGuard guard = guard(2);
        AtomicInteger attempts = new AtomicInteger();

        assertThatThrownBy(() -> guard.call(() -> {
            attempts.incrementAndGet();
            throw new TransientConnectorException("external system is down");
        })).isInstanceOf(TransientConnectorException.class);

        assertThat(attempts).hasValue(2);
    }

    @Test
    void aPermanentFailureIsNotRetriedByEitherTierOnItsOwnAccount() {
        ExternalApiGuard guard = guard(3);
        AtomicInteger attempts = new AtomicInteger();

        assertThatThrownBy(() -> guard.call(() -> {
            attempts.incrementAndGet();
            throw new ConnectorException("422 Unprocessable Entity");
        })).isInstanceOf(ConnectorException.class)
                .isNotInstanceOf(TransientConnectorException.class);

        assertThat(attempts).hasValue(1);
    }

    /**
     * An open circuit is explicitly <em>not</em> retried in process: waiting out
     * the breaker inside a tick would hold the flow lock doing nothing. It is
     * transient so the scheduler brings it back later.
     */
    @Test
    void anOpenCircuitSkipsTheInProcessTierAndGoesStraightToTheScheduler() {
        ExternalApiGuard guard = ExternalApiGuard.of("external", ExternalApiGuardSettings.builder()
                .requestsPerPeriod(1000)
                .maxAttempts(5)
                .initialBackoff(Duration.ofMillis(5))
                .circuitBreakerWindow(2)
                .failureRateThresholdPercent(50)
                .circuitOpenDuration(Duration.ofMinutes(1))
                .build());
        for (int i = 0; i < 2; i++) {
            assertThatThrownBy(() -> guard.call(() -> {
                throw new TransientConnectorException("500");
            })).isInstanceOf(TransientConnectorException.class);
        }

        AtomicInteger attemptsAfterOpen = new AtomicInteger();
        assertThatThrownBy(() -> guard.call(attemptsAfterOpen::incrementAndGet))
                .isInstanceOf(CircuitOpenException.class)
                .isInstanceOf(TransientConnectorException.class);

        assertThat(attemptsAfterOpen).as("not even once, let alone five times").hasValue(0);
    }

    private static ExternalApiGuard guard(int maxAttempts) {
        return ExternalApiGuard.of("external", ExternalApiGuardSettings.builder()
                .requestsPerPeriod(1000)
                .maxAttempts(maxAttempts)
                .initialBackoff(Duration.ofMillis(5))
                .circuitBreakerWindow(100)
                .build());
    }
}
