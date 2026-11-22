package org.tasksyncronizer.core.connector;

import java.util.Objects;

/**
 * The external system refused a write, naming a field it does not have (D70,
 * {@code FIELD_MISSING}).
 *
 * <p>Since schema discovery was removed (D9, D10 withdrawn), this refusal is
 * the platform's <b>only</b> way of learning that a {@code nativeField} written
 * by hand in a flow's document does not exist. It is therefore permanent and
 * must not be read as transient: retried, it fails on the same record every
 * tick of the flow, for ever, and the only trace is the log.
 *
 * <p>Carries the field, so the incident names what to correct rather than
 * making an operator read it out of a message. A connector that cannot tell
 * which field its system refused throws a plain {@link ConnectorException}
 * instead of guessing: a wrong field name in an incident sends the analyst to
 * edit a mapping that was right.
 *
 * @param nativeField the field the external system named, as it named it
 */
public class FieldRefusedException extends ConnectorException {

    private final transient String nativeField;

    public FieldRefusedException(String nativeField, String message) {
        super(message);
        this.nativeField = Objects.requireNonNull(nativeField, "nativeField");
    }

    public String nativeField() {
        return nativeField;
    }
}
