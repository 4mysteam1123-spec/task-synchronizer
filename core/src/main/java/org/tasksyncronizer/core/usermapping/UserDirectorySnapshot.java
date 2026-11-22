package org.tasksyncronizer.core.usermapping;

import java.util.List;
import java.util.Objects;

/**
 * One system's user directory as of one export (UM-6).
 *
 * <p>A snapshot rather than a live read, because the connector contract (D8)
 * has no method that lists users and none of the existing connectors serves
 * one. Adding that method is {@code connector-contract}'s work — a capability
 * flag, a contract-test check, and an implementation per connector — and until
 * it exists the platform knows exactly what it was handed rather than
 * pretending to read a directory.
 *
 * @param connector the system, named as a flow's side names it
 */
public record UserDirectorySnapshot(String connector, List<UserDirectoryRecord> records) {

    public UserDirectorySnapshot {
        Objects.requireNonNull(connector, "connector");
        records = List.copyOf(Objects.requireNonNull(records, "records"));
    }
}
