package org.tasksyncronizer.core.pair;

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
 * The part of a flow's configuration document this capability owns: the
 * deferred-work TTL and the interval its expiry is swept at (D30, F3).
 *
 * <p>Registered as a section rather than added to the envelope schema, which is
 * the rule every capability follows: the envelope is the structure the core
 * itself interprets, and a setting only this capability reads ships next to the
 * code that reads it.
 *
 * <p>Flow level, not selection. D30 collapses the pair's wait and its
 * operations' wait into one value precisely so the two cannot disagree; a
 * per-selection TTL would reintroduce the same disagreement one level down,
 * since a pair's dependency frequently is an entity of another type.
 */
public final class PairLifecycleSections {

    /** The key this capability reserves in the configuration document. */
    public static final String DEFERRED_WORK_KEY = "deferredWork";

    /**
     * The flow's deferred-work TTL and expiry sweep interval (D30).
     *
     * <p>Carries a {@link org.tasksyncronizer.core.flowconfig.SectionCheck}
     * because JSON Schema can say a value is a string but not that it is a
     * duration, still less a positive one — and a TTL of zero would abandon
     * every wait on the first sweep, which is a configuration an analyst would
     * only ever write by mistake.
     */
    public static final SectionDescriptor DEFERRED_WORK = SectionDescriptor.of(
            DEFERRED_WORK_KEY,
            SectionLevel.FLOW,
            JsonSchemas.readResource("/pair/deferred-work-schema.json"),
            PairLifecycleSections::check);

    private PairLifecycleSections() {
    }

    // The document is part of the SectionCheck contract because one section's
    // rule needs the envelope (MAP-3.9); this one reads only its own subtree.
    static List<ConfigViolation> check(
            JsonNode section, String path, JsonNode document, ValidatedFlow flow) {
        List<ConfigViolation> violations = new ArrayList<>();
        checkDuration(section, path, "ttl", violations);
        checkDuration(section, path, "sweepInterval", violations);
        return List.copyOf(violations);
    }

    /**
     * Runs the reader's own rules and reports what they reject, rather than
     * restating them. Anything {@link DeferredWorkSettings#duration} would
     * throw on at sweep time is a violation at save time, by construction —
     * two independently written copies of "is this a positive ISO-8601
     * duration" would eventually disagree, and the analyst would meet the
     * disagreement as a job that fails on a document the save path accepted.
     */
    private static void checkDuration(
            JsonNode section, String path, String setting, List<ConfigViolation> violations) {

        if (!section.path(setting).isTextual()) {
            // Absent, or a shape the schema already refused. Either way not
            // this check's to report a second time.
            return;
        }
        String declared = section.path(setting).asText();
        try {
            DeferredWorkSettings.duration(section, setting);
        } catch (DateTimeParseException e) {
            violations.add(violation(path, setting,
                    "'" + declared + "' is not an ISO-8601 duration; write it as PT36H or PT15M"));
        } catch (IllegalArgumentException e) {
            violations.add(violation(path, setting,
                    "'" + declared + "' is not a positive duration; a wait bounded by zero"
                            + " would be abandoned on the first sweep"));
        }
    }

    private static ConfigViolation violation(String path, String setting, String message) {
        return ConfigViolation.section(DEFERRED_WORK_KEY, path + "/" + setting, message);
    }
}
