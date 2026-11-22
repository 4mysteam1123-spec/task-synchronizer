package org.tasksyncronizer.core.pair;

import com.fasterxml.jackson.databind.JsonNode;

import java.time.Duration;
import java.time.format.DateTimeParseException;
import java.util.Objects;
import java.util.Optional;

/**
 * A flow's deferred-work parameters, read from this capability's section of its
 * configuration document (D30).
 *
 * @param ttl           how long a pair may wait on a dependency before the wait
 *                      is abandoned and the pair moves to {@code ERROR}. One
 *                      value for the pair and for the {@code pending_operation}
 *                      rows behind it — links-attachments reads this same
 *                      parameter rather than declaring its own
 * @param sweepInterval how often the expiry job runs. A schedule, not a second
 *                      TTL: it bounds how late an expiry is noticed, never how
 *                      long a wait is allowed to last. Declared, validated and
 *                      readable here, and deliberately not honoured by anything
 *                      yet: {@code DEFERRED_TTL_EXPIRY} ships registered but
 *                      unscheduled, because calling
 *                      {@code FlowJobScheduler.schedule} for a flow is flow
 *                      activation's, which is nobody's change today. Whichever
 *                      change lands that owes reading this value rather than
 *                      picking an interval of its own
 */
public record DeferredWorkSettings(Duration ttl, Duration sweepInterval) {

    /**
     * What a flow that declares no section gets.
     *
     * <p>A default rather than a required setting, because a wait that never
     * ends is the worse failure: an unconfigured flow whose dependency never
     * arrives would accumulate pairs stuck in {@code DEFERRED} with nothing
     * ever moving them to {@code ERROR}, and nobody would learn of it.
     */
    public static final DeferredWorkSettings DEFAULTS =
            new DeferredWorkSettings(Duration.ofHours(24), Duration.ofMinutes(15));

    public DeferredWorkSettings {
        requirePositive(ttl, "ttl");
        requirePositive(sweepInterval, "sweepInterval");
    }

    /** Reads the settings out of a whole flow configuration document. */
    public static DeferredWorkSettings from(JsonNode document) {
        Objects.requireNonNull(document, "document");
        JsonNode section = document.path(PairLifecycleSections.DEFERRED_WORK_KEY);
        if (!section.isObject()) {
            return DEFAULTS;
        }
        return new DeferredWorkSettings(
                duration(section, "ttl").orElse(DEFAULTS.ttl()),
                duration(section, "sweepInterval").orElse(DEFAULTS.sweepInterval()));
    }

    /**
     * Reads one declared setting, applying the same two rules the record's own
     * constructor applies. The single place either rule is written: the
     * section's save-time check ({@link PairLifecycleSections}) calls this too
     * and turns what it throws into a violation, so what an analyst is told at
     * save time and what the sweep will accept cannot drift apart.
     *
     * @return the declared duration, or empty when the setting is absent
     * @throws DateTimeParseException if it is present but not a duration
     * @throws IllegalArgumentException if it is a duration but not a positive one
     */
    static Optional<Duration> duration(JsonNode section, String setting) {
        JsonNode value = section.path(setting);
        if (!value.isTextual()) {
            return Optional.empty();
        }
        Duration duration = Duration.parse(value.asText());
        requirePositive(duration, setting);
        return Optional.of(duration);
    }

    private static void requirePositive(Duration value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isZero() || value.isNegative()) {
            throw new IllegalArgumentException(name + " must be positive: " + value);
        }
    }
}
