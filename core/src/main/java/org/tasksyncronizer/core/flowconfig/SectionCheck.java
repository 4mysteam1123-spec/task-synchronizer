package org.tasksyncronizer.core.flowconfig;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.List;

/**
 * A rule about a section that its JSON Schema cannot state, supplied by the
 * capability that owns the section (D11).
 *
 * <p>JSON Schema describes one subtree's shape. It cannot say that a value
 * table must be reversible — distinct native values mapping to distinct
 * canonical ones, because the same table is read backwards on write (D44) — nor
 * that a field naming a table must name one the same section declares. Such
 * rules exist in every section that is more than a bag of settings, and they
 * are the section owner's to state, because the shape being reasoned about is
 * the owner's.
 *
 * <p>Registered next to the schema rather than run from a second entry point,
 * so a rule cannot pass at one moment and fail at another — the property that
 * makes save-time and startup validation two halves of one check rather than
 * two checks.
 *
 * <p>Written against the shape the registered schema guarantees: a subtree that
 * schema rejected is never handed to the check, so a check may read the members
 * its schema made required without testing for them first.
 */
@FunctionalInterface
public interface SectionCheck {

    /** Checks nothing — the default for a section whose schema says everything about it. */
    SectionCheck NONE = (section, path, document, flow) -> List.of();

    /**
     * @param section  the section's own subtree, already accepted by its schema
     * @param path     JSON pointer of that subtree within the document, so a
     *                 violation locates itself where the author wrote it
     * @param document the whole document the subtree was taken from. A rule
     *                 sometimes has to read the envelope: which connectors the
     *                 flow's two sides name decides which pair dictionary an
     *                 {@code enum} field addresses (MAP-3.9), and that is not in
     *                 the section's own subtree. Given to every check rather
     *                 than to the one that needs it, because the alternative is
     *                 a second entry point into validation — and a rule reachable
     *                 from two places is a rule an operator can save around.
     * @param flow     the flow this document is being saved for, where the
     *                 caller knows it. A rule about the document alone never
     *                 reads it; a rule about a <em>change</em> cannot be
     *                 stated without it, because what the change is measured
     *                 against is that flow's stored document and its pairs
     *                 (CR-10). Carried as an argument rather than bound into
     *                 the check at registration, because a descriptor is a
     *                 constant of the deployment and this is a property of
     *                 one call
     * @return every violation found, not the first — a document is corrected in
     * one pass (D11)
     */
    List<ConfigViolation> check(
            JsonNode section, String path, JsonNode document, ValidatedFlow flow);
}
