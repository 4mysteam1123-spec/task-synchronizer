package org.tasksyncronizer.core.connector;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ExternalApiGuardTest {

    @Test
    void passesASuccessfulCallStraightThrough() {
        ExternalApiGuard guard = ExternalApiGuard.of("test", ExternalApiGuardSettings.DEFAULTS);

        assertThat(guard.call(() -> "answer")).isEqualTo("answer");
    }

    @Test
    void retriesATransientFailureWithinOneCall() {
        ExternalApiGuard guard = ExternalApiGuard.of("test", fastSettings().maxAttempts(3).build());
        AtomicInteger attempts = new AtomicInteger();

        String result = guard.call(() -> {
            if (attempts.incrementAndGet() < 3) {
                throw new TransientConnectorException("429 from external API");
            }
            return "ok";
        });

        assertThat(result).isEqualTo("ok");
        assertThat(attempts).hasValue(3);
    }

    /**
     * Retrying a permanent error just burns the external API's rate budget on a
     * call that will fail identically every time.
     */
    @Test
    void doesNotRetryAPermanentFailure() {
        ExternalApiGuard guard = ExternalApiGuard.of("test", fastSettings().maxAttempts(3).build());
        AtomicInteger attempts = new AtomicInteger();

        assertThatThrownBy(() -> guard.call(() -> {
            attempts.incrementAndGet();
            throw new ConnectorException("400 Bad Request");
        })).isInstanceOf(ConnectorException.class);

        assertThat(attempts).hasValue(1);
    }

    @Test
    void givesUpAfterTheConfiguredNumberOfAttempts() {
        ExternalApiGuard guard = ExternalApiGuard.of("test", fastSettings().maxAttempts(2).build());
        AtomicInteger attempts = new AtomicInteger();

        assertThatThrownBy(() -> guard.call(() -> {
            attempts.incrementAndGet();
            throw new TransientConnectorException("still failing");
        })).isInstanceOf(TransientConnectorException.class);

        assertThat(attempts).hasValue(2);
    }

    /**
     * Backoff, not a tight loop: two retries at a 60 ms base interval cannot
     * complete in under one interval's worth of waiting. A lower bound rather
     * than a window, so the assertion holds on a loaded CI machine.
     */
    @Test
    void waitsBetweenAttemptsRatherThanRetryingImmediately() {
        ExternalApiGuard guard = ExternalApiGuard.of("test",
                fastSettings().maxAttempts(3).initialBackoff(Duration.ofMillis(60)).build());
        AtomicInteger attempts = new AtomicInteger();

        long startedAt = System.nanoTime();
        guard.call(() -> {
            if (attempts.incrementAndGet() < 3) {
                throw new TransientConnectorException("429");
            }
            return "ok";
        });
        Duration elapsed = Duration.ofNanos(System.nanoTime() - startedAt);

        // Two waits, each at least 60 ms minus the jitter band (±50%).
        assertThat(elapsed).isGreaterThanOrEqualTo(Duration.ofMillis(60));
    }

    /**
     * D19 asks for jitter specifically. Without it, every connector instance
     * that hit the same rate limit retries in lockstep and re-creates the
     * spike that tripped the limit. Asserted on the interval function directly
     * — timing a live retry would measure scheduler noise, not randomization.
     */
    @Test
    void backoffIsJitteredSoRetriesDoNotSynchronize() {
        ExternalApiGuardSettings settings = fastSettings()
                .initialBackoff(Duration.ofMillis(1000))
                .jitterFactor(0.5)
                .build();

        Set<Long> observedWaits = new HashSet<>();
        for (int i = 0; i < 50; i++) {
            observedWaits.add(settings.backoffIntervalMillis(1));
        }

        assertThat(observedWaits).as("a jittered interval does not repeat one value").hasSizeGreaterThan(1);
        assertThat(observedWaits).allSatisfy(wait -> assertThat(wait).isBetween(500L, 1500L));
    }

    /**
     * A zero interval is a legal setting — the builder accepts it, and a
     * sub-millisecond {@code initialBackoff} rounds to it anyway — while jitter
     * defaults to 0.5. Randomizing a band of width zero is what
     * {@code ThreadLocalRandom.nextDouble(origin, bound)} refuses to do, and it
     * refuses by throwing: the first transient failure would surface as an
     * {@code IllegalArgumentException} thrown from inside the retry, meaning no
     * retry happened at all and the cause looks nothing like the configuration
     * that produced it.
     */
    @Test
    void aZeroIntervalWithJitterOnStillYieldsAWaitRatherThanThrowing() {
        ExternalApiGuardSettings zeroBackoff = fastSettings()
                .initialBackoff(Duration.ZERO)
                .jitterFactor(0.5)
                .build();

        assertThat(zeroBackoff.backoffIntervalMillis(1)).isZero();
        assertThat(zeroBackoff.backoffIntervalMillis(3)).isZero();

        ExternalApiGuardSettings subMillisecondBackoff = fastSettings()
                .initialBackoff(Duration.ofNanos(500_000))
                .jitterFactor(0.5)
                .build();

        assertThat(subMillisecondBackoff.backoffIntervalMillis(1)).isZero();
    }

    /**
     * And the guard actually retries under that setting — the point of the
     * check above is the retry, not the arithmetic.
     */
    @Test
    void aZeroBackoffStillRetriesATransientFailure() {
        ExternalApiGuard guard = ExternalApiGuard.of("zero-backoff", fastSettings()
                .maxAttempts(3)
                .initialBackoff(Duration.ZERO)
                .jitterFactor(0.5)
                .build());
        AtomicInteger attempts = new AtomicInteger();

        String result = guard.call(() -> {
            if (attempts.incrementAndGet() < 3) {
                throw new TransientConnectorException("not yet");
            }
            return "ok";
        });

        assertThat(result).isEqualTo("ok");
        assertThat(attempts).hasValue(3);
    }

    @Test
    void backoffGrowsWithEachAttempt() {
        ExternalApiGuardSettings settings = fastSettings()
                .initialBackoff(Duration.ofMillis(100))
                .backoffMultiplier(2.0)
                .jitterFactor(0.0)
                .build();

        assertThat(settings.backoffIntervalMillis(1)).isEqualTo(100);
        assertThat(settings.backoffIntervalMillis(2)).isEqualTo(200);
        assertThat(settings.backoffIntervalMillis(3)).isEqualTo(400);
    }

    @Test
    void throttlesToTheConfiguredRequestRate() {
        ExternalApiGuard guard = ExternalApiGuard.of("test", fastSettings()
                .requestsPerPeriod(2)
                .period(Duration.ofMillis(300))
                .build());

        long startedAt = System.nanoTime();
        for (int i = 0; i < 4; i++) {
            guard.call(() -> "ok");
        }
        Duration elapsed = Duration.ofNanos(System.nanoTime() - startedAt);

        assertThat(elapsed)
                .as("4 calls at 2 per 300 ms cannot all be served inside the first period")
                .isGreaterThanOrEqualTo(Duration.ofMillis(300));
    }

    @Test
    void opensTheCircuitAfterSustainedFailuresAndStopsCallingTheExternalApi() {
        ExternalApiGuard guard = ExternalApiGuard.of("test", fastSettings()
                .maxAttempts(1)
                .circuitBreakerWindow(4)
                .failureRateThresholdPercent(50)
                .circuitOpenDuration(Duration.ofMinutes(1))
                .build());
        AtomicInteger callsReachingTheApi = new AtomicInteger();

        for (int i = 0; i < 4; i++) {
            assertThatThrownBy(() -> guard.call(() -> {
                callsReachingTheApi.incrementAndGet();
                throw new TransientConnectorException("500");
            })).isInstanceOf(ConnectorException.class);
        }
        int callsBeforeOpen = callsReachingTheApi.get();

        assertThatThrownBy(() -> guard.call(callsReachingTheApi::incrementAndGet))
                .isInstanceOf(CircuitOpenException.class)
                .hasMessageContaining("test");

        assertThat(callsReachingTheApi).as("no further call reaches the external API").hasValue(callsBeforeOpen);
        assertThat(guard.circuitOpen()).isTrue();
    }

    /**
     * The open circuit is a wait, not a verdict: it is a
     * {@link TransientConnectorException}, so the scheduler's retry tier (D35)
     * brings the work back once the external API has had time to recover.
     */
    @Test
    void anOpenCircuitIsReportedAsTransient() {
        ExternalApiGuard guard = ExternalApiGuard.of("test", fastSettings()
                .maxAttempts(1)
                .circuitBreakerWindow(2)
                .failureRateThresholdPercent(50)
                .build());
        for (int i = 0; i < 2; i++) {
            assertThatThrownBy(() -> guard.call(() -> {
                throw new TransientConnectorException("500");
            })).isInstanceOf(ConnectorException.class);
        }

        assertThatThrownBy(() -> guard.call(() -> "ok")).isInstanceOf(TransientConnectorException.class);
    }

    @Test
    void closesAgainOnceTheExternalApiRecovers() {
        ExternalApiGuard guard = ExternalApiGuard.of("test", fastSettings()
                .maxAttempts(1)
                .circuitBreakerWindow(2)
                .failureRateThresholdPercent(50)
                .circuitOpenDuration(Duration.ofMillis(100))
                .permittedCallsInHalfOpenState(2)
                .build());
        for (int i = 0; i < 2; i++) {
            assertThatThrownBy(() -> guard.call(() -> {
                throw new TransientConnectorException("500");
            })).isInstanceOf(ConnectorException.class);
        }
        assertThat(guard.circuitOpen()).isTrue();

        org.awaitility.Awaitility.await()
                .atMost(Duration.ofSeconds(5))
                .pollInterval(Duration.ofMillis(20))
                .until(() -> {
                    try {
                        guard.call(() -> "recovered");
                        return true;
                    } catch (CircuitOpenException stillOpen) {
                        return false;
                    }
                });

        guard.call(() -> "recovered");
        assertThat(guard.circuitOpen()).isFalse();
    }

    @Test
    void anUnrestrictedGuardStillRunsTheCall() {
        assertThat(ExternalApiGuard.unrestricted("test").call(() -> "ok")).isEqualTo("ok");
    }

    /**
     * The breaker's sliding window is a pre-allocated array, so an absurd
     * window size is an {@link OutOfMemoryError} at construction rather than a
     * misconfiguration anyone can read in a stack trace. Bounded here so it
     * fails as what it is.
     */
    @Test
    void rejectsACircuitBreakerWindowTooLargeToAllocate() {
        assertThatThrownBy(() -> ExternalApiGuardSettings.builder()
                .circuitBreakerWindow(Integer.MAX_VALUE)
                .build())
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("circuitBreakerWindow");
    }

    /**
     * A write with no identity of its own is not repeated blindly (CMT-9).
     *
     * <p>{@code addComment} has no idempotency key and its system has no
     * identity for a comment's content: the same text posted twice is two
     * comments, measured in both systems here. A retry inside the call after a
     * response timeout is therefore a <em>second</em> comment, written before
     * the reservation that exists to settle the first one has had a chance to
     * look — which is exactly the duplicate CMT-1.1 forbids.
     */
    @Test
    void callOnceDoesNotRetryATransientFailure() {
        ExternalApiGuard guard = ExternalApiGuard.of("test", fastSettings().maxAttempts(3).build());
        AtomicInteger attempts = new AtomicInteger();

        assertThatThrownBy(() -> guard.callOnce(() -> {
            attempts.incrementAndGet();
            throw new TransientConnectorException("the response never came");
        })).isInstanceOf(TransientConnectorException.class);

        assertThat(attempts)
                .as("the second attempt is the second comment, and nothing afterwards could tell"
                        + " the platform's own copy from a person's")
                .hasValue(1);
    }

    @Test
    void callOnceStillPassesASuccessfulCallThrough() {
        ExternalApiGuard guard = ExternalApiGuard.of("test", ExternalApiGuardSettings.DEFAULTS);

        assertThat(guard.callOnce(() -> "written")).isEqualTo("written");
    }

    /**
     * The rate limiter and the breaker are <em>not</em> what is given up: a
     * second guard instance with one attempt would open and close independently
     * of the first and never see its failures, which is the alternative the
     * design refuses.
     */
    @Test
    void callOnceIsRefusedByTheSameOpenCircuitOrdinaryCallsOpen() {
        ExternalApiGuard guard = ExternalApiGuard.of("test", fastSettings()
                .maxAttempts(1)
                .circuitBreakerWindow(2)
                .failureRateThresholdPercent(50)
                .circuitOpenDuration(Duration.ofSeconds(30))
                .build());
        for (int i = 0; i < 2; i++) {
            assertThatThrownBy(() -> guard.call(() -> {
                throw new TransientConnectorException("500");
            })).isInstanceOf(ConnectorException.class);
        }
        AtomicInteger attempts = new AtomicInteger();

        assertThatThrownBy(() -> guard.callOnce(() -> {
            attempts.incrementAndGet();
            return "never reached";
        })).isInstanceOf(CircuitOpenException.class);

        assertThat(attempts)
                .as("one guard per external API, or the limit is per-caller and therefore not a limit")
                .hasValue(0);
    }

    /**
     * CMT-9's closed list of refusals that happened <em>before</em> a request
     * left this process — the only ones after which a reservation is dropped.
     *
     * <p>Everything else counts as sent, and the difference is a duplicate: a
     * reservation dropped over a response that never came lets the next tick
     * write the comment a second time, and one kept over a breaker that never
     * let the call out costs an operator's errand for nothing.
     */
    @Test
    void anOpenCircuitNeverLeftThisProcess() {
        ExternalApiGuard guard = ExternalApiGuard.of("test", fastSettings()
                .maxAttempts(1)
                .circuitBreakerWindow(2)
                .failureRateThresholdPercent(50)
                .circuitOpenDuration(Duration.ofSeconds(30))
                .build());
        for (int i = 0; i < 2; i++) {
            assertThatThrownBy(() -> guard.call(() -> {
                throw new TransientConnectorException("500");
            })).isInstanceOf(ConnectorException.class);
        }

        Throwable refused = org.assertj.core.api.Assertions.catchThrowable(
                () -> guard.callOnce(() -> "never reached"));

        assertThat(ExternalApiGuard.neverLeftThisProcess(refused)).isTrue();
    }

    /**
     * The throttle's refusal, recognized by what the guard made it out of. Built
     * from the limiter's own exception rather than provoked by racing threads
     * against a period: a refusal the test has to win a race to see is a test
     * that goes green by not seeing it.
     */
    @Test
    void theThrottleThisDeploymentSetsNeverLetTheCallOut() {
        io.github.resilience4j.ratelimiter.RateLimiter limiter =
                io.github.resilience4j.ratelimiter.RateLimiter.ofDefaults("test");
        TransientConnectorException refused = new TransientConnectorException(
                "Rate limit for external API 'test' could not be satisfied in time",
                io.github.resilience4j.ratelimiter.RequestNotPermitted.createRequestNotPermitted(limiter));

        assertThat(ExternalApiGuard.neverLeftThisProcess(refused)).isTrue();
    }

    @Test
    void aConnectionThatWasNeverEstablishedNeverCarriedTheRequest() {
        TransientConnectorException refused = new TransientConnectorException(
                "POST /comments failed", new java.net.ConnectException("Connection refused"));

        assertThat(ExternalApiGuard.neverLeftThisProcess(refused)).isTrue();
    }

    @Test
    void aResponseThatNeverCameIsNotANeverSentRequest() {
        TransientConnectorException refused = new TransientConnectorException(
                "POST /comments failed", new java.net.http.HttpTimeoutException("request timed out"));

        assertThat(ExternalApiGuard.neverLeftThisProcess(refused))
                .as("the system may well have written it — the one outcome the reservation exists for")
                .isFalse();
        assertThat(ExternalApiGuard.neverLeftThisProcess(
                new TransientConnectorException("POST /comments returned 503")))
                .isFalse();
    }

    private static ExternalApiGuardSettings.Builder fastSettings() {
        return ExternalApiGuardSettings.builder()
                .requestsPerPeriod(1000)
                .period(Duration.ofSeconds(1))
                .initialBackoff(Duration.ofMillis(10))
                .maxAttempts(3);
    }
}
