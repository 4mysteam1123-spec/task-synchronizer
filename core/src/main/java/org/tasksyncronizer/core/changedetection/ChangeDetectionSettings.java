package org.tasksyncronizer.core.changedetection;

import com.fasterxml.jackson.databind.JsonNode;
import org.tasksyncronizer.core.flowconfig.FlowConfigEnvelope;

import java.time.Duration;
import java.time.format.DateTimeParseException;
import java.util.Objects;
import java.util.Optional;

/**
 * What one selection of one flow declares about its polling: how far back each
 * cycle reaches, and what delay the flow is aiming at (D38, D62, N7).
 *
 * <p><b>The poll interval is not here, and cannot be.</b> It is a deployment
 * property (CD-13) read where the job is scheduled, and Δ is independent of it
 * (D62): the interval says how often the engine looks, Δ says how far back each
 * look reaches. Deriving one from the other would make widening either silently
 * change the other's effective behavior.
 *
 * @param overlapWindow    Δ — every cycle queries from {@code watermark − Δ},
 *                         never from the watermark itself, so a record
 *                         committed before the last cycle's newest observation
 *                         and visible only afterwards is still picked up
 * @param propagationTarget the delay this flow is aiming at, read by
 *                         observability and by nothing else. A target, not a
 *                         lever: declaring a tighter one does not make this flow
 *                         poll more often, it makes falling short visible
 */
public record ChangeDetectionSettings(Duration overlapWindow, Duration propagationTarget) {

    /**
     * What a flow that declares neither section gets.
     *
     * <p>Δ defaults to five minutes: wide enough to cover the whole of D38's
     * "direct REST" class (1–2 minutes) with margin, and the honest direction to
     * err in — widening Δ costs re-delivery, which idempotency makes always safe
     * (D4), while narrowing it past the real lag loses records with nothing
     * raising. A connector behind a search index owes a wider one, and nothing
     * here can derive it: the lag belongs to that external system.
     *
     * <p>The target defaults to fifteen minutes, which is N7's own figure rather
     * than a number chosen here.
     */
    public static final ChangeDetectionSettings DEFAULTS =
            new ChangeDetectionSettings(Duration.ofMinutes(5), Duration.ofMinutes(15));

    public ChangeDetectionSettings {
        requirePositive(overlapWindow, "overlapWindow");
        requirePositive(propagationTarget, "propagationTarget");
    }

    /**
     * Reads what one selection of {@code flow} declares, falling back to
     * {@link #DEFAULTS} for each setting independently — a flow that declares a
     * target but no Δ gets its target and the default window, rather than
     * neither.
     *
     * @throws IllegalArgumentException if the flow does not synchronize
     *                                  {@code selection}, or a declared value is
     *                                  not a positive duration
     */
    public static ChangeDetectionSettings of(FlowConfigEnvelope flow, String selection) {
        Objects.requireNonNull(flow, "flow");
        Objects.requireNonNull(selection, "selection");
        // Through the envelope's own accessor, which refuses a selection this
        // flow does not synchronize — the same refusal FlowSelection gets, from
        // the same place, so "does this flow have that selection" has one answer.
        JsonNode perSelection = flow.section(selection, ChangeDetectionSections.CHANGE_DETECTION_KEY);
        JsonNode perFlow = flow.section(ChangeDetectionSections.PROPAGATION_LAG_KEY);

        return new ChangeDetectionSettings(
                setting(perSelection, "overlapWindow").orElse(DEFAULTS.overlapWindow()),
                setting(perFlow, "target").orElse(DEFAULTS.propagationTarget()));
    }

    private static Optional<Duration> setting(JsonNode section, String name) {
        if (section == null || !section.isObject()) {
            return Optional.empty();
        }
        return duration(section, name);
    }

    /**
     * Reads one declared setting, applying the same two rules the record's own
     * constructor applies. The single place either rule is written: the
     * sections' save-time checks ({@link ChangeDetectionSections}) call this too
     * and turn what it throws into a violation, so what an analyst is told at
     * save time and what a cycle will accept cannot drift apart.
     *
     * @return the declared duration, or empty when the setting is absent
     * @throws DateTimeParseException   if it is present but not a duration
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
