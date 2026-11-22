package org.tasksyncronizer.core.enumdictionary;

import java.util.Objects;

/**
 * The two systems a dictionary belongs to, named in normalized order (ENM-6,
 * D136).
 *
 * <p>Connector <em>names</em>, never side labels. {@code A} and {@code B}
 * belong to a flow (D79), and two flows over one pair of systems may put the
 * same connector under different labels; a half addressed by the label would
 * come apart between them without a single failure — nothing would compare the
 * two flows' readings, and the dictionary would quietly hold one system's
 * values in both columns.
 *
 * <p>Ordered lexicographically so one pair of systems has one address. The
 * order is also a storage constraint, because the realistic way a dictionary is
 * filled is a script, and an ordering enforced only here is not enforced on
 * that path at all (ENM-10).
 *
 * @param first  the lexicographically smaller connector name
 * @param second the larger one
 */
public record ConnectorPair(String first, String second) {

    public ConnectorPair {
        Objects.requireNonNull(first, "first");
        Objects.requireNonNull(second, "second");
        if (first.compareTo(second) >= 0) {
            throw new IllegalArgumentException(
                    "a connector pair is stored in normalized order; use ConnectorPair.of");
        }
    }

    /**
     * The pair these two connectors form, whichever way round they were named.
     *
     * @throws IllegalArgumentException if both names are the same. Such a flow
     * has no addressable halves — the half is chosen by connector name, and one
     * name cannot choose between two columns — so a pair dictionary cannot
     * serve it and its enum values are declared inline instead.
     */
    public static ConnectorPair of(String one, String other) {
        Objects.requireNonNull(one, "one");
        Objects.requireNonNull(other, "other");
        int order = one.compareTo(other);
        if (order == 0) {
            throw new IllegalArgumentException(
                    "both sides name connector '" + one + "', so a dictionary row would carry that"
                            + " system's values in both halves and nothing could tell them apart"
                            + " (ENM-6). Declare such a flow's enum values inline.");
        }
        return order < 0 ? new ConnectorPair(one, other) : new ConnectorPair(other, one);
    }

    /** Whether {@code connector} is the half this pair stores in its first columns. */
    public boolean isFirst(String connector) {
        if (first.equals(connector)) {
            return true;
        }
        if (second.equals(connector)) {
            return false;
        }
        throw new IllegalArgumentException(
                "connector '" + connector + "' is not part of the pair " + this);
    }

    @Override
    public String toString() {
        return first + "↔" + second;
    }
}
