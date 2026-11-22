package org.tasksyncronizer.core.flowconfig;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.List;

import static org.tasksyncronizer.core.flowconfig.FlowConfigEnvelope.SELECTIONS;
import static org.tasksyncronizer.core.flowconfig.FlowConfigEnvelope.SIDES;

/**
 * Walks a document's section positions and validates each against the schema
 * its owner registered — and only against that one.
 *
 * <p>A key matching no registered section is rejected, never ignored. The
 * failure that rejection prevents is silent: a typo'd section name that is
 * ignored means a flow runs with a rule its author believes is in force, and
 * nothing anywhere reports it — exactly the drift D11 exists to catch at save
 * time. Being unable to configure a capability that is not deployed is correct,
 * not a limitation.
 *
 * <p>A section whose own schema rejected it is not then shown to that section's
 * registered rule check: the check is written against the shape its schema
 * guarantees. That ordering lives in {@link SectionDescriptor}; this class only
 * decides which subtree belongs to which owner.
 */
final class SectionValidator {

    private SectionValidator() {
    }

    static List<ConfigViolation> validate(
            SectionSchemaRegistry registry, JsonNode document, ValidatedFlow flow) {
        List<ConfigViolation> violations = new ArrayList<>();
        validateLevel(registry, document, SectionLevel.FLOW, "", document, flow, violations);

        JsonNode selections = document.get(SELECTIONS);
        if (selections != null && selections.isObject()) {
            selections.properties().forEach(selection -> validateLevel(
                    registry,
                    selection.getValue(),
                    SectionLevel.SELECTION,
                    "/" + SELECTIONS + "/" + selection.getKey(),
                    document,
                    flow,
                    violations));
        }
        return List.copyOf(violations);
    }

    private static void validateLevel(
            SectionSchemaRegistry registry,
            JsonNode level,
            SectionLevel expected,
            String pathPrefix,
            JsonNode document,
            ValidatedFlow flow,
            List<ConfigViolation> violations) {

        if (level == null || !level.isObject()) {
            return;
        }

        level.properties().forEach(entry -> {
            String key = entry.getKey();
            if (expected == SectionLevel.FLOW && (SIDES.equals(key) || SELECTIONS.equals(key))) {
                return; // the envelope's own structure, not a section
            }

            String path = pathPrefix + "/" + key;
            SectionDescriptor descriptor = registry.find(key).orElse(null);
            if (descriptor == null) {
                violations.add(ConfigViolation.envelope(path,
                        "'" + key + "' matches no registered configuration section. A section is registered"
                                + " by the capability that owns it; configuring behavior no deployed"
                                + " capability implements is rejected rather than ignored."));
                return;
            }
            if (descriptor.level() != expected) {
                violations.add(ConfigViolation.envelope(path,
                        "'" + key + "' is a " + descriptor.level() + "-level section and cannot be configured"
                                + " at " + expected + " level."));
                return;
            }
            violations.addAll(descriptor.validate(entry.getValue(), path, document, flow));
        });
        checkSectionsTheDocumentDoesNotDeclare(registry, level, expected, pathPrefix, document,
                flow, violations);
    }

    /**
     * The rules of the sections this level does <em>not</em> carry.
     *
     * <p>Only the ones that asked for it
     * ({@link SectionDescriptor#ofCheckedEvenWhenAbsent}), and today that is one
     * section: {@code master}, whose rule is about a change and for which
     * dropping the section is a change like any other (CR-10.1). Every other
     * section's rule is about the subtree its author wrote, and a document that
     * wrote none has broken nothing.
     */
    private static void checkSectionsTheDocumentDoesNotDeclare(
            SectionSchemaRegistry registry,
            JsonNode level,
            SectionLevel expected,
            String pathPrefix,
            JsonNode document,
            ValidatedFlow flow,
            List<ConfigViolation> violations) {

        for (SectionDescriptor descriptor : registry.descriptors()) {
            if (!descriptor.checkedWhenAbsent() || descriptor.level() != expected
                    || level.has(descriptor.key())) {
                continue;
            }
            violations.addAll(descriptor.validateAbsence(
                    pathPrefix + "/" + descriptor.key(), document, flow));
        }
    }
}
