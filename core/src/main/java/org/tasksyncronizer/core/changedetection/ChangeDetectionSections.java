package org.tasksyncronizer.core.changedetection;

import com.fasterxml.jackson.databind.JsonNode;
import org.tasksyncronizer.core.flowconfig.ConfigViolation;
import org.tasksyncronizer.core.flowconfig.JsonSchemas;
import org.tasksyncronizer.core.flowconfig.SectionDescriptor;
import org.tasksyncronizer.core.flowconfig.SectionLevel;
import org.tasksyncronizer.core.flowconfig.ValidatedFlow;

import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;

/**
 * The parts of a flow's configuration document this capability owns: the
 * overlap window Δ each poll reaches back by (D38), and the propagation delay
 * the flow is aiming at (N7).
 *
 * <p><b>Two sections rather than one</b>, because a section attaches to exactly
 * one level of the envelope and these two belong to different ones. Δ is the
 * visibility lag of one external system read under one selection, so it is
 * declared per selection (CD-3); the propagation target is one flow's business
 * requirement, so it is declared per flow (CD-17). Folded together, one of the
 * two would sit at a level its own requirement says it does not belong to — and
 * the level is not cosmetic: what a section sits at is what the platform keys
 * the setting by.
 *
 * <p><b>Neither declares the poll interval, and that is the point of closing
 * them.</b> How often a job takes a flow's advisory lock is a question about the
 * serving nodes' throughput rather than about this flow's data, and it is
 * already answered once, as a deployment property, next to the initial-load
 * interval and the deferred-work sweep. A document carrying {@code pollInterval}
 * here is refused by name (CD-13.2) rather than accepted and ignored: an ignored
 * key is a setting whose author believes it is in force.
 */
public final class ChangeDetectionSections {

    /** The selection-level key this capability reserves. */
    public static final String CHANGE_DETECTION_KEY = "changeDetection";

    /** The flow-level key this capability reserves. */
    public static final String PROPAGATION_LAG_KEY = "propagationLag";

    /**
     * Δ, per selection (D38, CD-3).
     *
     * <p>Carries a {@link org.tasksyncronizer.core.flowconfig.SectionCheck}
     * because JSON Schema can say a value is a string but not that it is a
     * duration, still less a positive one — and a Δ of zero absorbs no
     * visibility lag at all, which is the failure the window exists to prevent
     * and the one an analyst would never write deliberately.
     */
    public static final SectionDescriptor CHANGE_DETECTION = SectionDescriptor.of(
            CHANGE_DETECTION_KEY,
            SectionLevel.SELECTION,
            JsonSchemas.readResource("/changedetection/change-detection-schema.json"),
            ChangeDetectionSections::checkOverlap);

    /** The propagation target, per flow (N7, CD-17). */
    public static final SectionDescriptor PROPAGATION_LAG = SectionDescriptor.of(
            PROPAGATION_LAG_KEY,
            SectionLevel.FLOW,
            JsonSchemas.readResource("/changedetection/propagation-lag-schema.json"),
            ChangeDetectionSections::checkPropagation);

    /** Both, for a deployment registering this capability's configuration. */
    public static List<SectionDescriptor> descriptors() {
        return List.of(CHANGE_DETECTION, PROPAGATION_LAG);
    }

    private ChangeDetectionSections() {
    }

    // The document is part of the SectionCheck contract because one section's
    // rule needs the envelope (MAP-3.9); this one reads only its own subtree.
    static List<ConfigViolation> checkOverlap(
            JsonNode section, String path, JsonNode document, ValidatedFlow flow) {
        List<ConfigViolation> violations = new ArrayList<>();
        checkDuration(section, path, CHANGE_DETECTION_KEY, "overlapWindow",
                "a window of zero reaches back no further than the watermark itself, so every"
                        + " record that became visible after the last cycle's newest observation is"
                        + " lost — silently, and for good",
                violations);
        return List.copyOf(violations);
    }

    // The document is part of the SectionCheck contract because one section's
    // rule needs the envelope (MAP-3.9); this one reads only its own subtree.
    static List<ConfigViolation> checkPropagation(
            JsonNode section, String path, JsonNode document, ValidatedFlow flow) {
        List<ConfigViolation> violations = new ArrayList<>();
        checkDuration(section, path, PROPAGATION_LAG_KEY, "target",
                "a target of zero or less is a goal nothing can meet, so the observability that"
                        + " compares actual lag against it would report a miss on every cycle",
                violations);
        return List.copyOf(violations);
    }

    /**
     * Runs the reader's own rules and reports what they reject, rather than
     * restating them. Anything {@link ChangeDetectionSettings#duration} would
     * throw on at poll time is a violation at save time, by construction — two
     * independently written copies of "is this a positive ISO-8601 duration"
     * eventually disagree, and the analyst meets the disagreement as a job that
     * fails on a document the save path accepted.
     */
    private static void checkDuration(
            JsonNode section,
            String path,
            String sectionKey,
            String setting,
            String whyPositive,
            List<ConfigViolation> violations) {

        if (!section.path(setting).isTextual()) {
            // Absent, or a shape the schema already refused. Either way not
            // this check's to report a second time.
            return;
        }
        String declared = section.path(setting).asText();
        try {
            ChangeDetectionSettings.duration(section, setting);
        } catch (DateTimeParseException e) {
            violations.add(ConfigViolation.section(sectionKey, path + "/" + setting,
                    "'" + declared + "' is not an ISO-8601 duration; write it as PT5M or PT15M"));
        } catch (IllegalArgumentException e) {
            violations.add(ConfigViolation.section(sectionKey, path + "/" + setting,
                    "'" + declared + "' is not a positive duration; " + whyPositive));
        }
    }
}
