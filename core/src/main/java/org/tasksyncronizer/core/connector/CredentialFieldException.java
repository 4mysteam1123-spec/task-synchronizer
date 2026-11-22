package org.tasksyncronizer.core.connector;

import java.util.List;

/**
 * A field that looks like a credential was about to enter a core-owned
 * artifact (D91).
 *
 * <p>Carries field <em>names</em> only. Including the offending value would
 * write the secret into the very logs and incident records this exception
 * exists to keep it out of.
 */
public class CredentialFieldException extends ConnectorException {

    private final List<String> fieldNames;

    public CredentialFieldException(String context, List<String> fieldNames) {
        super("Field(s) " + fieldNames + " in " + context + " look like credentials and must not be mapped"
                + " into canonical fields — they would reach snapshots, operation_log and sync_incident (D91)."
                + " Rename them, drop them from the mapping, or allow-list them explicitly if the name is"
                + " a false positive.");
        this.fieldNames = List.copyOf(fieldNames);
    }

    public List<String> fieldNames() {
        return fieldNames;
    }
}
