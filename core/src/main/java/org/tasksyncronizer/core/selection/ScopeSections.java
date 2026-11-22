package org.tasksyncronizer.core.selection;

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
 * The part of a flow's configuration document this capability owns: the scope
 * that addresses a selection on each side (F16, D78, D98).
 *
 * <p>Selection level, because a selection is what a scope narrows. A key under
 * {@code selections} names a selection this flow addresses, and the whole
 * reason a flow declares more than one is that they cover different records; a
 * flow-level scope would leave every selection reading the same listing, which
 * is the defect this capability exists to close.
 *
 * <p>The core reads nothing inside a side's subtree. A scope is written in the
 * external system's own query language and only that system's connector can
 * parse it — the same opacity a {@link
 * org.tasksyncronizer.core.connector.ScopeDescriptor} has carried since the
 * contract shipped (D98, D104).
 */
public final class ScopeSections {

    /**
     * The key this capability reserves in the configuration document.
     *
     * <p>Singular, and it stays singular: when {@code multi-scope} gives a
     * selection several <em>named</em> scopes, they grow inside this section
     * rather than arriving as a sibling {@code scopes} key. One section already
     * says what a side covers, and a second beside it would be a second place
     * saying it — differing from this one by a single letter, in the document
     * and in the violation messages that name the key.
     */
    public static final String SCOPE_KEY = "scope";

    /**
     * One opaque subtree per side.
     *
     * <p>Carries a {@link org.tasksyncronizer.core.flowconfig.SectionCheck}
     * because the one thing the core does know about a scope — which sides
     * this flow has — is the envelope's, not this schema's. A schema naming
     * {@code A} and {@code B} would be this section holding a copy of the
     * envelope's own side declaration, and the copy is what goes stale.
     *
     * <p>It names no native field either. A scope is a query, and what a query
     * mentions is the external system's business to accept or refuse — reading
     * field names out of one would mean parsing it, which is precisely what
     * D98 forbids the core to do.
     */
    public static final SectionDescriptor SCOPE = SectionDescriptor.of(
            SCOPE_KEY,
            SectionLevel.SELECTION,
            JsonSchemas.readResource("/selection/scope-schema.json"),
            ScopeSections::check);

    private ScopeSections() {
    }

    /**
     * Refuses a subtree keyed by a label that is not one of the flow's sides,
     * naming it.
     *
     * <p>Never ignored, and never accepted: a scope silently attached to no
     * side is a flow that reads everything while its author believes it reads
     * one project, and nothing about the result says which of the two happened.
     *
     * <p>The valid keys are the two labels of D79, which is exactly what the
     * envelope's own schema admits under {@code sides} — closed to {@code A}
     * and {@code B}, so "a side this flow declares" and "a side label" are the
     * same set. Should a flow ever declare a subset, this check is where that
     * is read, and the schema stays where it is.
     */
    // The document is part of the SectionCheck contract because one section's
    // rule needs the envelope (MAP-3.9); this one reads only its own subtree.
    static List<ConfigViolation> check(
            JsonNode section, String path, JsonNode document, ValidatedFlow flow) {
        List<ConfigViolation> violations = new ArrayList<>();
        Iterator<String> keys = section.fieldNames();
        while (keys.hasNext()) {
            String key = keys.next();
            if (!isSideLabel(key)) {
                violations.add(ConfigViolation.section(SCOPE_KEY, path + "/" + key,
                        "'" + key + "' is not a side of this flow. A scope attaches to one of the"
                                + " flow's declared sides " + Arrays.toString(SideLabel.values())
                                + " (D79); attached to anything else it selects nothing, and the side"
                                + " its author meant to narrow is read in full."));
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
