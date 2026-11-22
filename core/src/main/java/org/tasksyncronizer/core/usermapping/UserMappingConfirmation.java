package org.tasksyncronizer.core.usermapping;

import java.util.Objects;

/**
 * What an operator states when they confirm that two systems are describing one
 * person (D25, UM-2).
 *
 * <p>Two-sided because that is what a correspondence is, and because a
 * one-sided assertion would have nothing to correct: the case this exists for
 * is inference having connected the wrong two records, and an operator naming
 * the right pair.
 *
 * <p>The kind is stated per side. The systems need not identify people the same
 * way — a contractor may be a personal address in one and a corporate login in
 * the other — and forcing one kind onto both would leave exactly the case that
 * inference cannot settle unsettleable by hand as well.
 */
public record UserMappingConfirmation(
        String connectorA,
        UserMatchType matchTypeA,
        String identifierA,
        String connectorB,
        UserMatchType matchTypeB,
        String identifierB) {

    public UserMappingConfirmation {
        Objects.requireNonNull(connectorA, "connectorA");
        Objects.requireNonNull(matchTypeA, "matchTypeA");
        Objects.requireNonNull(identifierA, "identifierA");
        Objects.requireNonNull(connectorB, "connectorB");
        Objects.requireNonNull(matchTypeB, "matchTypeB");
        Objects.requireNonNull(identifierB, "identifierB");
        if (connectorA.equals(connectorB)) {
            throw new IllegalArgumentException(
                    "A mapping joins two systems; '" + connectorA + "' is one system");
        }
    }
}
