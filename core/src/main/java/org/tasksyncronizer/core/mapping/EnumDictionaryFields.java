package org.tasksyncronizer.core.mapping;

import java.util.Set;

/**
 * Which canonical field codes a pair of connectors already holds dictionary
 * values for — what the save path asks before accepting an inline
 * {@code enumMap} for the same code (MAP-3.9).
 *
 * <p>Declared here and implemented elsewhere, exactly as
 * {@link UserIdentityResolver} and {@link CrossFlowValueSource} are: this
 * capability owns {@code $mapEnum()} and the rule that correspondences are
 * declared in exactly one of two places; the dictionary's rows, their
 * invariants and the service that writes them belong to {@code enum-dictionary}.
 *
 * <p>The rule needs both halves, and this is only one of them. A document saved
 * before an operator adds the first dictionary value passes this check
 * truthfully; what stops the collision arising from the other direction is the
 * mirror check on the write path (ENM-8), which reads the pair's stored
 * documents. Neither half alone is the rule.
 */
@FunctionalInterface
public interface EnumDictionaryFields {

    /**
     * A deployment whose dictionary is empty — or one where the capability is
     * not wired at all. The specified answer for a pair nobody has recorded a
     * value for, not a stand-in: an inline section is then the only declaration
     * there is, and no collision exists to report.
     */
    static EnumDictionaryFields none() {
        return (connector, other) -> Set.of();
    }

    /**
     * @param connector one side's connector name
     * @param other     the other side's connector name; the order of the two is
     *                  the caller's, never the dictionary's — a pair is
     *                  normalized where it is stored (ENM-6)
     * @return the canonical field codes this pair records any value for
     */
    Set<String> withValues(String connector, String other);
}
