package org.tasksyncronizer.core.connector;

import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.core.IntervalFunction;
import io.github.resilience4j.ratelimiter.RateLimiter;
import io.github.resilience4j.ratelimiter.RateLimiterConfig;
import io.github.resilience4j.ratelimiter.RequestNotPermitted;
import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * The three protections D19 requires around an external API — request
 * throttling, backoff with jitter, and a circuit breaker — as one call
 * connectors wrap their HTTP client in.
 *
 * <p>Reusable rather than per-connector because "we are the bottleneck's
 * cause" is the failure mode D19 names, and it is not one each connector
 * author should be re-deriving. A connector's own code stays about its API's
 * shape; how hard to push it is configuration.
 *
 * <p><b>Decorator order is load-bearing:</b> retry outermost, then circuit
 * breaker, then rate limiter. Each retry attempt is therefore a fresh
 * rate-limited, breaker-observed call, rather than several attempts riding one
 * permit and one breaker observation. The breaker sits inside the retry so that
 * once it opens, {@link CircuitOpenException} propagates straight out — retry
 * explicitly does not retry it, since retrying inside the open window is
 * precisely what the breaker exists to stop.
 *
 * <p>Thread-safe and meant to be shared: one guard per external API, not per
 * call, or the rate limit is per-caller and therefore not a limit at all.
 */
public final class ExternalApiGuard {

    private static final Logger log = LoggerFactory.getLogger(ExternalApiGuard.class);

    private final String name;
    private final RateLimiter rateLimiter;
    private final CircuitBreaker circuitBreaker;
    private final Retry retry;

    private ExternalApiGuard(String name, RateLimiter rateLimiter, CircuitBreaker circuitBreaker, Retry retry) {
        this.name = name;
        this.rateLimiter = rateLimiter;
        this.circuitBreaker = circuitBreaker;
        this.retry = retry;
    }

    /**
     * @param name identifies the external API in logs and metrics — the
     *             connector's name, not a flow's, since the limit belongs to
     *             the API and is shared by every flow that talks to it
     */
    public static ExternalApiGuard of(String name, ExternalApiGuardSettings settings) {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(settings, "settings");

        RateLimiter rateLimiter = RateLimiter.of(name, RateLimiterConfig.custom()
                .limitForPeriod(settings.requestsPerPeriod())
                .limitRefreshPeriod(settings.period())
                // Wait for a permit rather than failing: a poll cycle that is
                // slow is fine, one that fails because it was too eager is not.
                .timeoutDuration(settings.period().multipliedBy(2))
                .build());

        CircuitBreaker circuitBreaker = CircuitBreaker.of(name, CircuitBreakerConfig.custom()
                .slidingWindowType(CircuitBreakerConfig.SlidingWindowType.COUNT_BASED)
                .slidingWindowSize(settings.circuitBreakerWindow())
                .minimumNumberOfCalls(settings.circuitBreakerWindow())
                .failureRateThreshold(settings.failureRateThresholdPercent())
                .waitDurationInOpenState(settings.circuitOpenDuration())
                .permittedNumberOfCallsInHalfOpenState(settings.permittedCallsInHalfOpenState())
                .automaticTransitionFromOpenToHalfOpenEnabled(true)
                // A 400 says the request was wrong, not the API. Counting it
                // would let a misconfigured flow open the breaker for every
                // other flow sharing this connector.
                .ignoreExceptions(ConcurrentModificationIncident.class)
                .recordException(throwable -> throwable instanceof TransientConnectorException)
                .build());

        Retry retry = Retry.of(name, RetryConfig.custom()
                .maxAttempts(settings.maxAttempts())
                .intervalFunction(jitteredBackoff(name, settings))
                .retryOnException(throwable ->
                        throwable instanceof TransientConnectorException
                                && !(throwable instanceof CircuitOpenException))
                .build());

        report(name, circuitBreaker, retry);
        return new ExternalApiGuard(name, rateLimiter, circuitBreaker, retry);
    }

    /**
     * Makes the three protections say what they are doing (D19).
     *
     * <p>Until this existed the breaker was silent: a connector that had
     * stopped being called at all — the loudest thing that can happen to a
     * flow short of being stopped — reached an operator only as
     * {@link CircuitOpenException} on some job, indistinguishable in the log
     * from the transport failures that opened it. The transition is the event
     * worth a line, not each refused call: a breaker that opens refuses
     * thousands of them, and a line each would bury the one that says why.
     *
     * <p>Subscribed once per guard, at construction, because a guard is built
     * once per external API and shared by every flow that talks to it — which
     * is also why the lines name the <em>API</em> and never a flow. The flow
     * is in the MDC of whichever tick met the refusal
     * ({@code FlowJobLogging}), so the two read together without this having
     * to know anything about flows.
     */
    private static void report(String name, CircuitBreaker circuitBreaker, Retry retry) {
        circuitBreaker.getEventPublisher()
                // WARN and not ERROR: nothing is lost and nothing needs a
                // person tonight — the flow's records are re-read on the cycle
                // after the breaker closes. What it does need is to be visible
                // without anybody having turned DEBUG on first, because "the
                // flow stopped making progress" is asked about a window that
                // has usually already passed.
                .onStateTransition(event -> {
                    CircuitBreaker.State to = event.getStateTransition().getToState();
                    if (to == CircuitBreaker.State.OPEN || to == CircuitBreaker.State.FORCED_OPEN) {
                        log.warn("Circuit for external API '{}' is {}: calls to it are refused"
                                        + " without being made, and every flow reaching that system"
                                        + " makes no progress until it closes",
                                name, to);
                    } else {
                        log.info("Circuit for external API '{}' moved {} -> {}", name,
                                event.getStateTransition().getFromState(), to);
                    }
                })
                // The one call that is allowed through an open breaker, and the
                // moment an operator watching a recovery wants to see.
                .onCallNotPermitted(event -> log.debug(
                        "Circuit for external API '{}' refused a call without making it", name));

        retry.getEventPublisher()
                // A retried call that then succeeded is invisible in every
                // other line of this platform: the caller got its answer and
                // has nothing to report. It is also the first sign of a system
                // going bad, which is why it is said at all.
                .onSuccess(event -> log.debug("Call to external API '{}' succeeded after {} retry(ies)",
                        name, event.getNumberOfRetryAttempts()))
                // The attempts are spent and the failure is about to travel to
                // the caller — which will file it, stop a pair, or fail the
                // tick. Said here because this is the only place that knows
                // how many attempts it took.
                .onError(event -> log.warn(
                        "Call to external API '{}' failed after {} attempt(s) and is not retried"
                                + " again in this process; it travels to the caller as {}",
                        name, event.getNumberOfRetryAttempts(),
                        event.getLastThrowable() == null
                                ? "a failure" : event.getLastThrowable().getClass().getSimpleName()));
    }

    /**
     * A guard that enforces nothing — for tests and for local runs against a
     * throwaway system. Never for a real integration: an unprotected connector
     * is how a sync job gets an organization's API token rate-limited.
     */
    public static ExternalApiGuard unrestricted(String name) {
        return of(name, ExternalApiGuardSettings.builder()
                .requestsPerPeriod(Integer.MAX_VALUE)
                .maxAttempts(1)
                // The breaker cannot be switched off, only made unreachable in
                // practice: it opens on a window of nothing but failures, which
                // a test exercising the happy path will not produce.
                .circuitBreakerWindow(1_000)
                .failureRateThresholdPercent(100)
                .build());
    }

    /** Runs {@code apiCall} under the rate limiter, breaker, and retry policy. */
    public <T> T call(Supplier<T> apiCall) {
        Objects.requireNonNull(apiCall, "apiCall");

        Supplier<T> guarded = Retry.decorateSupplier(retry,
                CircuitBreaker.decorateSupplier(circuitBreaker,
                        RateLimiter.decorateSupplier(rateLimiter, apiCall)));
        return guardedAgainstItsOwnRefusals(guarded);
    }

    /**
     * Turns the two refusals this deployment makes of itself — an open breaker
     * and an unsatisfiable throttle — into the platform's own failures.
     *
     * <p>Shared by {@link #call} and {@link #callOnce} rather than written
     * twice: a second copy would be a second answer to «what does an open
     * circuit look like to a connector», and the one that got edited would be
     * whichever the next reader happened to open.
     */
    private <T> T guardedAgainstItsOwnRefusals(Supplier<T> guarded) {
        try {
            return guarded.get();
        } catch (CallNotPermittedException e) {
            throw new CircuitOpenException(
                    "Circuit for external API '" + name + "' is open; not calling it", e);
        } catch (RequestNotPermitted e) {
            // The throttle this platform imposes on *itself*, not one the
            // external system imposed (that arrives as RateLimitedException
            // from the connector). Told apart in the log because the remedy is
            // opposite: this one is a setting of this deployment, and reading
            // it as the API's budget sends an operator to ask for a quota they
            // already have.
            //
            // The wait read out of the limiter's own configuration, never
            // derived a second time here: `period × 2` happens to be what
            // `of(...)` passes as the timeout today, and the day somebody makes
            // that a fixed five seconds this line goes on reporting a wait the
            // call never made — sending an operator to tune the throttle by a
            // number that is not the throttle's. Nothing would fail, and no
            // test covers it.
            log.warn("Rate limit this deployment sets for external API '{}' could not be satisfied"
                            + " within {}; the call was not made",
                    name, rateLimiter.getRateLimiterConfig().getTimeoutDuration());
            throw new TransientConnectorException(
                    "Rate limit for external API '" + name + "' could not be satisfied in time", e);
        }
    }

    /**
     * Runs {@code apiCall} under the rate limiter and the breaker, and
     * <b>without the retry</b> — for a write whose repetition the receiving
     * system cannot tell from a second request (CMT-9).
     *
     * <p>{@code addComment} was the first caller, and the reason is measured
     * rather than assumed: neither system here gives a comment an identity of
     * its own, so the same text posted twice is two comments. A response
     * timeout retried inside the call therefore writes the second one
     * <em>before</em> the reservation that exists to settle the first has
     * looked — the duplicate CMT-1.1 forbids, arrived at by the mechanism meant
     * to be harmless.
     *
     * <p>The test a caller has to pass is that one, and not "this write is
     * important": a repeat of the request has to be a second <em>thing</em>
     * rather than the same thing again, and the caller has to say what settles
     * the lost answer instead. sferaTasks' link write is the second caller and
     * says both — its body is a list the system appends to what the entity
     * holds, and what settles it is the read the next tick makes before writing
     * (SFERA-22).
     *
     * <p><b>What is given up is the retry and nothing else.</b> A second guard
     * instance configured with one attempt was the obvious alternative and is
     * worse: a second breaker over the same API opens and closes on its own
     * observations and never sees the first one's failures, so the write path
     * would go on calling a system every other call had already given up on.
     *
     * <p>A failure out of here travels to the caller as it is. There is no
     * tier above this one for such a write: the platform's answer to "the
     * response never came" is the reservation, not another request.
     */
    public <T> T callOnce(Supplier<T> apiCall) {
        Objects.requireNonNull(apiCall, "apiCall");

        Supplier<T> guarded = CircuitBreaker.decorateSupplier(circuitBreaker,
                RateLimiter.decorateSupplier(rateLimiter, apiCall));
        return guardedAgainstItsOwnRefusals(guarded);
    }

    /**
     * Whether a failure happened <b>before</b> the request left this process —
     * CMT-9's closed list, as far as this class and the transport can see it.
     *
     * <p>Three refusals qualify, and nothing else does: this guard's own open
     * breaker, this guard's own throttle, and a connection that was never
     * established. Every other failure — a timeout, a reset, a {@code 5xx} —
     * counts as sent, because the system may well have done the write, and a
     * write with no identity of its own that is repeated after one is a second
     * comment nothing can tell from a person's.
     *
     * <p>Here rather than at the caller, because two of the three are this
     * class's own refusals and are recognized by what it made them out of; a
     * caller testing for them would be reading this class's internals.
     */
    public static boolean neverLeftThisProcess(Throwable failure) {
        if (failure instanceof CircuitOpenException) {
            return true;
        }
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof RequestNotPermitted
                    || cause instanceof CallNotPermittedException
                    || cause instanceof java.net.ConnectException
                    || cause instanceof java.net.http.HttpConnectTimeoutException
                    || cause instanceof java.net.UnknownHostException) {
                return true;
            }
            if (cause.getCause() == cause) {
                break;
            }
        }
        return false;
    }

    /** {@link #call(Supplier)} for a call with no return value. */
    public void run(Runnable apiCall) {
        Objects.requireNonNull(apiCall, "apiCall");
        call(() -> {
            apiCall.run();
            return null;
        });
    }

    /** Whether the breaker is currently refusing calls (D19); for health reporting. */
    public boolean circuitOpen() {
        CircuitBreaker.State state = circuitBreaker.getState();
        return state == CircuitBreaker.State.OPEN || state == CircuitBreaker.State.FORCED_OPEN;
    }

    private static IntervalFunction jitteredBackoff(String name, ExternalApiGuardSettings settings) {
        // Delegating to the settings keeps one definition of the interval: the
        // value asserted in tests is the value the retry actually waits.
        return attempt -> {
            long wait = settings.backoffIntervalMillis(attempt);
            // The API is named. Without it the line said only that *something*
            // was backing off, which in a deployment serving two connectors —
            // the ordinary case — answers neither "which system is struggling"
            // nor "is this one flow or all of them".
            log.debug("Backing off {} ms before attempt {} against external API '{}'",
                    wait, attempt + 1, name);
            return wait;
        };
    }

    /** The configured throttle, for a connector that wants to report it. */
    public Duration rateLimitPeriod() {
        return rateLimiter.getRateLimiterConfig().getLimitRefreshPeriod();
    }
}
