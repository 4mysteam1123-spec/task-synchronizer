package org.tasksyncronizer.core.mapping;

import java.util.Objects;

/**
 * One native value a resolve function was asked about, at the address it was
 * asked under — whether or not anything had an answer (COV-5).
 *
 * <p>Not {@link Resolution}, and the difference is the whole point of both.
 * A resolution is <em>provenance</em>: it says how a value that came out came
 * out, and there is nothing to record when nothing resolved. An encounter is
 * the question rather than the answer, so it is recorded on the way in — which
 * is what lets a reader decide the verdict later, against the dictionary and
 * the registry as they stand at the moment the answer is read rather than as
 * they stood on whichever page of an enumeration the value happened to fall on
 * (ENM-9, ENM-7).
 *
 * <p>Addressed the way {@code $mapEnum()} addresses correspondences: by the
 * canonical field being evaluated and the direction it travels in (MAP-3). A
 * cross-flow key is the exception and names no canonical field, because a join
 * produces the key a value is looked up by in <em>another</em> flow's snapshot
 * and belongs to no field of this one — the same reason the address is cleared
 * before one is evaluated.
 */
public sealed interface Encounter {

    /**
     * A value offered to a canonical field's correspondences (D45, D136).
     *
     * @param reversed whether it was offered in the write direction, where the
     *                 canonical value is the key and the native one the answer
     */
    record EnumValue(String canonField, String value, boolean reversed) implements Encounter {

        public EnumValue {
            Objects.requireNonNull(canonField, "canonField");
            Objects.requireNonNull(value, "value");
        }
    }

    /**
     * An identifier offered to the user identity registry (D26, F10).
     *
     * @param matchType which identity the field matches on, as its expression
     *                  declares it — part of the address, because a registry
     *                  that records a person's e-mail says nothing about
     *                  whether it records their login
     */
    record UserIdentifier(String canonField, String matchType, String value, boolean reversed)
            implements Encounter {

        public UserIdentifier {
            Objects.requireNonNull(canonField, "canonField");
            Objects.requireNonNull(matchType, "matchType");
            Objects.requireNonNull(value, "value");
        }
    }

    /**
     * A key offered to another flow's snapshot, by either spelling of the
     * operation — a {@code kind: crossFlowLookup} field or a {@code $lookup()}
     * call (D92, D94).
     *
     * @param join the key as JSON, so that a number and the string of its
     *             digits stay two keys rather than one
     */
    record LookupKey(String flow, String selection, String path, String join) implements Encounter {

        public LookupKey {
            Objects.requireNonNull(flow, "flow");
            Objects.requireNonNull(selection, "selection");
            Objects.requireNonNull(path, "path");
            Objects.requireNonNull(join, "join");
        }
    }
}
