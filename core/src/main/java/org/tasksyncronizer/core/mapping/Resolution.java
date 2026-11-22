package org.tasksyncronizer.core.mapping;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.Objects;

/**
 * One thing a resolve function resolved while a field was being evaluated, kept
 * so that a reader can be told <em>how</em> a value came out, not only what it
 * came out as (D100, DRY-4).
 *
 * <p>Recorded by the resolution itself rather than derived afterwards from the
 * document, and the reason has already been paid out: correspondences now live
 * in an object of the <em>pair of systems</em> as well as inline in a document
 * ({@code enum-dictionary}, D136), so provenance that read the document
 * directly would name a row that is not there — silently, and only for the
 * values that moved.
 */
public sealed interface Resolution {

    /**
     * A correspondence of one canonical field (D45 as rewritten, D136).
     *
     * <p>Named by the <em>canonical field code</em>, not by a table: named
     * tables were withdrawn with {@code enum-dictionary}, and the address a
     * value resolved through is now the field being evaluated. Which is the
     * move this interface's own javadoc anticipated — provenance read off the
     * document would by now be naming a row that is no longer there.
     *
     * @param reversed whether the correspondence was read in the write
     *                 direction, where the canonical value is the key and the
     *                 native one the answer
     */
    record EnumRow(String canonField, String from, String to, boolean reversed) implements Resolution {

        public EnumRow {
            Objects.requireNonNull(canonField, "canonField");
            Objects.requireNonNull(from, "from");
            Objects.requireNonNull(to, "to");
        }
    }

    /** An entry of the user identity registry (D26, F10). */
    record UserIdentity(String matchType, String from, String to, boolean reversed)
            implements Resolution {

        public UserIdentity {
            Objects.requireNonNull(matchType, "matchType");
            Objects.requireNonNull(from, "from");
            Objects.requireNonNull(to, "to");
        }
    }

    /** A value taken from another flow's snapshot through a join (D92, D94). */
    record CrossFlowValue(String flow, String selection, String path, JsonNode join)
            implements Resolution {

        public CrossFlowValue {
            Objects.requireNonNull(flow, "flow");
            Objects.requireNonNull(selection, "selection");
            Objects.requireNonNull(path, "path");
            Objects.requireNonNull(join, "join");
        }
    }
}
