package org.tasksyncronizer.core.mapping;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * Reading one value out of another flow's snapshot, in the one place both ways
 * of asking for it go through (D92, D94, D100).
 *
 * <p>A flow declares a cross-flow value two ways: as a {@code kind:
 * crossFlowLookup} field, and as a {@code $lookup()} call inside an ordinary
 * expression. They are two spellings of one operation, so the questions that
 * operation answers — what an absent join means, when a missing value is a
 * deferral and what that deferral says — are answered here rather than once per
 * spelling. Two answers would make the same declaration behave differently
 * depending on how the analyst happened to write it.
 */
final class CrossFlowLookup {

    private CrossFlowLookup() {
    }

    /**
     * @param join what identifies the source entity, already evaluated;
     *             {@link JsonNode#isMissingNode() missing} when this record
     *             references nothing
     * @return the value, {@link MappingOutcome.Absent} when there is nothing to
     * look up, or {@link MappingOutcome.Deferred} when the source flow has not
     * produced the value yet (D93)
     */
    static MappingOutcome valueOf(
            String sourceFlow, String sourceSelection, String sourcePath, JsonNode join,
            ResolutionContext context) {

        if (join.isMissingNode() || join.isNull()) {
            // This entity references nothing to look up, which is not a
            // dependency to wait for — there is simply no value for the field.
            // Deferring instead would wait forever on a source entity the
            // record never named.
            return MappingOutcome.absent();
        }
        // Reported on the way in, whatever the source flow answers (COV-5).
        // Named by the lookup rather than by a canonical field, because a join
        // produces the key a value is looked up by in another flow's snapshot
        // and belongs to no field of this one — which is also why the address
        // is cleared before it is evaluated.
        context.encountered(
                new Encounter.LookupKey(sourceFlow, sourceSelection, sourcePath, join.toString()));
        return context.lookups()
                .valueOf(sourceFlow, sourceSelection, sourcePath, join)
                .<MappingOutcome>map(value -> {
                    context.resolved(new Resolution.CrossFlowValue(
                            sourceFlow, sourceSelection, sourcePath, join));
                    return MappingOutcome.resolved(value);
                })
                .orElseGet(() -> new MappingOutcome.Deferred(
                        deferralReason(sourceFlow, sourceSelection, sourcePath, join)));
    }

    private static String deferralReason(
            String sourceFlow, String sourceSelection, String sourcePath, JsonNode join) {
        return "flow '" + sourceFlow + "' has no snapshot value at '" + sourcePath + "' of '"
                + sourceSelection + "' for " + join + " yet (D93)";
    }
}
