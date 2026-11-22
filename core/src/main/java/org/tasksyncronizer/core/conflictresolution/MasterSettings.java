package org.tasksyncronizer.core.conflictresolution;

import com.fasterxml.jackson.databind.JsonNode;
import org.tasksyncronizer.core.flowconfig.FlowConfigEnvelope;
import org.tasksyncronizer.core.flowconfig.SideLabel;

import java.time.Duration;
import java.time.format.DateTimeParseException;
import java.util.Objects;
import java.util.Optional;

/**
 * Which side a flow declares master, read off its document and nowhere else
 * (CR-10).
 *
 * <p><b>The document decides, never the wiring.</b> Read off "is the component
 * deployed", "the platform resolves conflicts" would be a property of the build
 * — and a flow whose author declared a master would silently resolve nothing,
 * because somebody left a bean out of an artifact. It is the same rule the
 * transfer of deletions follows, and for the same reason: what the flow does
 * with somebody's edit must be answerable from the flow's own document.
 *
 * <p>Absence is a declaration and not an oversight: a flow with no section
 * declares no master, and a divergence of both sides behaves exactly as it did
 * before this capability existed (CR-10.3, APL-5).
 */
public final class MasterSettings {

    private MasterSettings() {
    }

    /** What {@code flow} declares — empty where it declares no master. */
    public static Optional<SideLabel> of(FlowConfigEnvelope flow) {
        Objects.requireNonNull(flow, "flow");
        return inSection(flow.section(MasterSections.MASTER_KEY));
    }

    /**
     * The same, read straight off a stored document.
     *
     * <p>For the callers that have a document and no envelope: the port in front
     * of the applying half, which is handed the document the tick read, and the
     * immutability check, which compares two documents one of which may not
     * satisfy the envelope at all.
     */
    public static Optional<SideLabel> from(JsonNode document) {
        Objects.requireNonNull(document, "document");
        return inSection(document.path(MasterSections.MASTER_KEY));
    }

    /**
     * The threshold {@code master.alert} declares, read straight off a stored
     * document — empty where the document declares none, which is no threshold
     * and not a default one (D131, OCC-2.2).
     *
     * <p>Lenient like {@link #from}: a malformed alert is refused by the section's
     * schema and check, so here it can only be met in a document nothing
     * validated, and it reads as "no threshold" rather than taking the tick down.
     */
    public static Optional<MasterAlert> alertOf(JsonNode document) {
        Objects.requireNonNull(document, "document");
        JsonNode alert = document.path(MasterSections.MASTER_KEY).path("alert");
        JsonNode events = alert.path("eventsPerField");
        JsonNode window = alert.path("window");
        if (!events.canConvertToInt() || !events.isIntegralNumber() || events.intValue() < 1
                || !window.isTextual()) {
            return Optional.empty();
        }
        return windowOf(window.textValue()).map(duration -> new MasterAlert(events.intValue(), duration));
    }

    /**
     * An alert window: an ISO-8601 duration of days and time, positive.
     *
     * <p>Months and years are not taken: {@link Duration} has no length for them,
     * and Postgres' {@code interval}, which {@code v_flow_health} reads the same
     * text with, gives a month thirty days — two readers of one key answering two
     * numbers. Each component takes at most six digits, as the section's schema
     * says: the view subtracts the window from {@code now()}, and a longer one
     * would fall out of a timestamp's range and take every flow's health row down.
     */
    static Optional<Duration> windowOf(String text) {
        if (text == null || !text.matches("P(\\d{1,6}D)?(T(\\d{1,6}H)?(\\d{1,6}M)?(\\d{1,6}S)?)?")) {
            return Optional.empty();
        }
        try {
            Duration duration = Duration.parse(text);
            return duration.isPositive() ? Optional.of(duration) : Optional.empty();
        } catch (DateTimeParseException e) {
            return Optional.empty();
        }
    }

    private static Optional<SideLabel> inSection(JsonNode section) {
        if (section == null || !section.isObject()) {
            return Optional.empty();
        }
        JsonNode side = section.path("side");
        if (!side.isTextual()) {
            return Optional.empty();
        }
        for (SideLabel label : SideLabel.values()) {
            if (label.name().equals(side.asText())) {
                return Optional.of(label);
            }
        }
        // A side outside the flow's two is refused by the section's schema, so
        // this is only reachable from `from(document)` over a document nothing
        // validated. Read as "no master" rather than raised: the readers of this
        // method are on the tick's path, where a throw would take a whole poll
        // of a (selection, side) down over a document the save path cannot have
        // accepted.
        return Optional.empty();
    }
}
