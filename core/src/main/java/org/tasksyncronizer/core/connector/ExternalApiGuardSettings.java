package org.tasksyncronizer.core.connector;

import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.ThreadLocalRandom;

/**
 * How hard a connector is allowed to lean on its external API (D19).
 *
 * <p>Every value is per-connector on purpose: rate limits are a property of the
 * external system, and one global setting would either throttle a generous API
 * needlessly or overrun a strict one.
 *
 * @param requestsPerPeriod           calls allowed per {@link #period}
 * @param period                      the throttling window
 * @param maxAttempts                 total tries per call, including the first —
 *                                    {@code 1} disables in-process retry, leaving
 *                                    only the scheduler tier (D35)
 * @param initialBackoff              wait before the second attempt
 * @param backoffMultiplier           growth per subsequent attempt
 * @param jitterFactor                randomization of each wait, as a fraction
 *                                    of it ({@code 0.5} = ±50%). Zero is
 *                                    allowed but discouraged: D19 asks for
 *                                    jitter because unjittered retries from
 *                                    several nodes re-converge into the spike
 *                                    that tripped the rate limit
 * @param circuitBreakerWindow        calls the failure rate is measured over
 * @param failureRateThresholdPercent failure rate that opens the circuit
 * @param circuitOpenDuration         how long the circuit stays open before
 *                                    admitting trial calls
 * @param permittedCallsInHalfOpenState trial calls used to decide whether the
 *                                    external API has recovered
 */
public record ExternalApiGuardSettings(
        int requestsPerPeriod,
        Duration period,
        int maxAttempts,
        Duration initialBackoff,
        double backoffMultiplier,
        double jitterFactor,
        int circuitBreakerWindow,
        int failureRateThresholdPercent,
        Duration circuitOpenDuration,
        int permittedCallsInHalfOpenState) {

    /**
     * Deliberately cautious: an unknown external API is assumed to be stricter
     * than it probably is, since the cost of being wrong in that direction is a
     * slower sync, and in the other direction is a rate-limit ban.
     */
    public static final ExternalApiGuardSettings DEFAULTS = builder().build();

    /**
     * Well above any useful failure-rate window, and far below the point where
     * allocating it is a problem.
     */
    public static final int MAX_CIRCUIT_BREAKER_WINDOW = 100_000;

    public ExternalApiGuardSettings {
        Objects.requireNonNull(period, "period");
        Objects.requireNonNull(initialBackoff, "initialBackoff");
        Objects.requireNonNull(circuitOpenDuration, "circuitOpenDuration");
        if (requestsPerPeriod < 1) {
            throw new IllegalArgumentException("requestsPerPeriod must be at least 1: " + requestsPerPeriod);
        }
        if (period.isZero() || period.isNegative()) {
            throw new IllegalArgumentException("period must be positive: " + period);
        }
        if (maxAttempts < 1) {
            throw new IllegalArgumentException("maxAttempts must be at least 1: " + maxAttempts);
        }
        if (initialBackoff.isNegative()) {
            throw new IllegalArgumentException("initialBackoff must not be negative: " + initialBackoff);
        }
        if (backoffMultiplier < 1.0) {
            throw new IllegalArgumentException("backoffMultiplier must be at least 1.0: " + backoffMultiplier);
        }
        if (jitterFactor < 0.0 || jitterFactor >= 1.0) {
            throw new IllegalArgumentException("jitterFactor must be in [0, 1): " + jitterFactor);
        }
        // Upper bound because the breaker's count-based window is a
        // pre-allocated array: an oversized value is an OutOfMemoryError deep
        // inside Resilience4j's constructor rather than a legible complaint
        // about configuration.
        if (circuitBreakerWindow < 1 || circuitBreakerWindow > MAX_CIRCUIT_BREAKER_WINDOW) {
            throw new IllegalArgumentException("circuitBreakerWindow must be in [1, "
                    + MAX_CIRCUIT_BREAKER_WINDOW + "]: " + circuitBreakerWindow);
        }
        if (failureRateThresholdPercent < 1 || failureRateThresholdPercent > 100) {
            throw new IllegalArgumentException(
                    "failureRateThresholdPercent must be in [1, 100]: " + failureRateThresholdPercent);
        }
        if (permittedCallsInHalfOpenState < 1) {
            throw new IllegalArgumentException(
                    "permittedCallsInHalfOpenState must be at least 1: " + permittedCallsInHalfOpenState);
        }
    }

    /**
     * The wait before attempt {@code attempt + 1}, jittered.
     *
     * <p>Exposed rather than left inside the retry configuration so the jitter
     * requirement can be asserted directly: whether a wait is randomized is not
     * something you can read off a stopwatch without measuring scheduler noise
     * along with it.
     *
     * @param attempt 1 for the wait after the first failure, 2 after the
     *                second, and so on
     */
    public long backoffIntervalMillis(int attempt) {
        if (attempt < 1) {
            throw new IllegalArgumentException("attempt starts at 1: " + attempt);
        }
        double base = initialBackoff.toMillis() * Math.pow(backoffMultiplier, attempt - 1.0);
        double spread = base * jitterFactor;
        if (spread <= 0.0) {
            // Either jitter is off or the interval is zero (a sub-millisecond
            // initialBackoff rounds to it). Both are legitimate settings, and
            // both would make the randomizer below an IllegalArgumentException:
            // nextDouble requires origin < bound. Failing there would surface as
            // a retry that never happened, thrown from inside the retry.
            return Math.round(base);
        }
        return Math.max(0, Math.round(ThreadLocalRandom.current().nextDouble(base - spread, base + spread)));
    }

    public static Builder builder() {
        return new Builder();
    }

    public static final class Builder {

        private int requestsPerPeriod = 10;
        private Duration period = Duration.ofSeconds(1);
        private int maxAttempts = 3;
        private Duration initialBackoff = Duration.ofMillis(500);
        private double backoffMultiplier = 2.0;
        private double jitterFactor = 0.5;
        private int circuitBreakerWindow = 20;
        private int failureRateThresholdPercent = 50;
        private Duration circuitOpenDuration = Duration.ofSeconds(30);
        private int permittedCallsInHalfOpenState = 3;

        private Builder() {
        }

        public Builder requestsPerPeriod(int requestsPerPeriod) {
            this.requestsPerPeriod = requestsPerPeriod;
            return this;
        }

        public Builder period(Duration period) {
            this.period = period;
            return this;
        }

        public Builder maxAttempts(int maxAttempts) {
            this.maxAttempts = maxAttempts;
            return this;
        }

        public Builder initialBackoff(Duration initialBackoff) {
            this.initialBackoff = initialBackoff;
            return this;
        }

        public Builder backoffMultiplier(double backoffMultiplier) {
            this.backoffMultiplier = backoffMultiplier;
            return this;
        }

        public Builder jitterFactor(double jitterFactor) {
            this.jitterFactor = jitterFactor;
            return this;
        }

        public Builder circuitBreakerWindow(int circuitBreakerWindow) {
            this.circuitBreakerWindow = circuitBreakerWindow;
            return this;
        }

        public Builder failureRateThresholdPercent(int failureRateThresholdPercent) {
            this.failureRateThresholdPercent = failureRateThresholdPercent;
            return this;
        }

        public Builder circuitOpenDuration(Duration circuitOpenDuration) {
            this.circuitOpenDuration = circuitOpenDuration;
            return this;
        }

        public Builder permittedCallsInHalfOpenState(int permittedCallsInHalfOpenState) {
            this.permittedCallsInHalfOpenState = permittedCallsInHalfOpenState;
            return this;
        }

        public ExternalApiGuardSettings build() {
            return new ExternalApiGuardSettings(
                    requestsPerPeriod, period, maxAttempts, initialBackoff, backoffMultiplier, jitterFactor,
                    circuitBreakerWindow, failureRateThresholdPercent, circuitOpenDuration,
                    permittedCallsInHalfOpenState);
        }
    }
}
