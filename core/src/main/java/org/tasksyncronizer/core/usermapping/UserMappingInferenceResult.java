package org.tasksyncronizer.core.usermapping;

import java.util.List;
import java.util.Objects;

/**
 * What one inference run over two systems' directories concluded.
 *
 * <p>{@code identitiesLinked} counts people the run newly recognized as one
 * across the two systems — zero on a re-run over unchanged data, which is the
 * observable form of UM-10.
 */
public record UserMappingInferenceResult(
        String connectorA,
        String connectorB,
        int identitiesLinked,
        List<UserMappingIncident> incidents) {

    public UserMappingInferenceResult {
        Objects.requireNonNull(connectorA, "connectorA");
        Objects.requireNonNull(connectorB, "connectorB");
        incidents = List.copyOf(Objects.requireNonNull(incidents, "incidents"));
    }
}
