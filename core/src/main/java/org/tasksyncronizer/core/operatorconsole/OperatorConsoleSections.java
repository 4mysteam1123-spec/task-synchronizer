package org.tasksyncronizer.core.operatorconsole;

import com.fasterxml.jackson.databind.JsonNode;
import org.tasksyncronizer.core.flowconfig.ConfigViolation;
import org.tasksyncronizer.core.flowconfig.JsonSchemas;
import org.tasksyncronizer.core.flowconfig.SectionDescriptor;
import org.tasksyncronizer.core.flowconfig.SectionLevel;
import org.tasksyncronizer.core.flowconfig.ValidatedFlow;
import org.tasksyncronizer.core.flowconfig.SideLabel;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;

/**
 * The parts of a flow's configuration document this capability owns: the
 * incident threshold at which the flow stops itself (OPS-11), and where a
 * record of each side can be opened (OPS-2).
 *
 * <p>Flow level, because stopping is a flow's. A threshold declared per
 * selection would have to answer what stopping one selection means, and the
 * answer is nothing good: an active flow whose work is quietly extinguished is
 * indistinguishable from a healthy one, while a divergence between desired state
 * and schedule is what the platform presents elsewhere as a fault and must not
 * manufacture itself.
 *
 * <p>No {@code SectionCheck}: what the schema can say is all there is to say
 * here. "A positive integer" is expressible in JSON Schema, unlike "a positive
 * ISO-8601 duration", which is what obliges the neighbouring sections to carry
 * a check of their own.
 */
public final class OperatorConsoleSections {

    /** The flow-level key this capability reserves. */
    public static final String INCIDENT_THRESHOLD_KEY =
            IncidentThresholdSettings.INCIDENT_THRESHOLD_KEY;

    public static final SectionDescriptor INCIDENT_THRESHOLD = SectionDescriptor.of(
            INCIDENT_THRESHOLD_KEY,
            SectionLevel.FLOW,
            JsonSchemas.readResource("/operatorconsole/incident-threshold-schema.json"));

    /** The flow-level key the record addresses are declared under. */
    public static final String RECORD_URLS_KEY = "recordUrls";

    /**
     * Where a record of each side lives (D67, OPS-2).
     *
     * <p><b>Flow level with the sides as keys inside it, because the
     * configuration has no "side" level.</b> There are two — flow and
     * selection — and a section that is configured per side is declared at one
     * of them and keeps the sides as keys of its own subtree. {@code scope} is
     * built that way, and for the same reason: a subtree attached to no side
     * gives nothing away by itself.
     *
     * <p>The cost of that mistake here is an address that leads somewhere else,
     * noticed only by the operator who has already gone to fix the wrong record
     * — which is why this carries the check rather than trusting the schema's
     * {@code additionalProperties}.
     */
    public static final SectionDescriptor RECORD_URLS = SectionDescriptor.of(
            RECORD_URLS_KEY,
            SectionLevel.FLOW,
            JsonSchemas.readResource("/operatorconsole/record-urls-schema.json"),
            OperatorConsoleSections::checkSides);

    /** For a deployment registering this capability's configuration. */
    public static List<SectionDescriptor> descriptors() {
        return List.of(INCIDENT_THRESHOLD, RECORD_URLS);
    }

    private OperatorConsoleSections() {
    }

    /**
     * Refuses a subtree keyed by anything that is not one of the flow's sides,
     * naming it — the same check {@code scope} carries, for the same reason.
     */
    // The document is part of the SectionCheck contract because one section's
    // rule needs the envelope (MAP-3.9); this one reads only its own subtree.
    static List<ConfigViolation> checkSides(
            JsonNode section, String path, JsonNode document, ValidatedFlow flow) {
        List<ConfigViolation> violations = new ArrayList<>();
        Iterator<String> keys = section.fieldNames();
        while (keys.hasNext()) {
            String key = keys.next();
            if (!isSideLabel(key)) {
                violations.add(ConfigViolation.section(RECORD_URLS_KEY, path + "/" + key,
                        "'" + key + "' is not a side of this flow. A record address attaches to one"
                                + " of the flow's declared sides " + Arrays.toString(SideLabel.values())
                                + " (D79); attached to anything else it addresses nothing, and the"
                                + " incidents of the side its author meant to address carry no link"
                                + " at all"));
            }
        }
        return List.copyOf(violations);
    }

    private static boolean isSideLabel(String key) {
        for (SideLabel side : SideLabel.values()) {
            if (side.name().equals(key)) {
                return true;
            }
        }
        return false;
    }
}
