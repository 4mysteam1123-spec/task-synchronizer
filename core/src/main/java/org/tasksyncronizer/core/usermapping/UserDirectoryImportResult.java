package org.tasksyncronizer.core.usermapping;

import java.util.List;
import java.util.Objects;

/**
 * What one import did, in the terms an operator needs before trusting it.
 *
 * <p>{@code rowsWritten} being zero on a re-run of unchanged data is the
 * observable form of UM-10: the run is a reconciliation, not a rebuild, so
 * nothing moves when nothing changed.
 *
 * @param recordsRead      how many directory records the snapshot carried
 * @param rowsWritten      registry rows inserted or rewritten by this run
 * @param identitiesCreated people this run met for the first time
 */
public record UserDirectoryImportResult(
        String connector,
        int recordsRead,
        int rowsWritten,
        int identitiesCreated,
        List<UserMappingIncident> incidents) {

    public UserDirectoryImportResult {
        Objects.requireNonNull(connector, "connector");
        incidents = List.copyOf(Objects.requireNonNull(incidents, "incidents"));
    }
}
