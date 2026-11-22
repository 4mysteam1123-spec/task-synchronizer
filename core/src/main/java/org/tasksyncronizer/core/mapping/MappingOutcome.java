package org.tasksyncronizer.core.mapping;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.Objects;

/**
 * What evaluating one mapped field produced.
 *
 * <p>Four answers rather than a value-or-null, because the platform treats them
 * differently and no two are interchangeable: a resolved value enters the canon,
 * an absent one leaves the field out of this cycle (D10), an incident waits for
 * a person (D26, D70), and a deferral waits for a dependency (D93). Collapsing
 * any pair of them into a null is exactly how a flow ends up writing a wrong
 * value confidently.
 */
public sealed interface MappingOutcome {

    /** The mapping produced a value for the canon or for an external system. */
    record Resolved(JsonNode value) implements MappingOutcome {
        public Resolved {
            Objects.requireNonNull(value, "value");
        }
    }

    /**
     * The expression produced nothing — the field is not in this record, which
     * is how a vanished field reads on the cycle after it disappeared (D10).
     */
    record Absent() implements MappingOutcome {
    }

    /**
     * A value nobody has mapped, raised for an operator with the cause identity
     * a retry is keyed by (D69, D70, D26).
     */
    record Incident(String code, String detail) implements MappingOutcome {
        public Incident {
            Objects.requireNonNull(code, "code");
            Objects.requireNonNull(detail, "detail");
        }
    }

    /**
     * The value depends on something that does not exist yet — the source
     * flow's snapshot, above all (D93). Resumed by the event that supplies it,
     * never by a timeout.
     */
    record Deferred(String reason) implements MappingOutcome {
        public Deferred {
            Objects.requireNonNull(reason, "reason");
        }
    }

    static MappingOutcome resolved(JsonNode value) {
        return new Resolved(value);
    }

    static MappingOutcome absent() {
        return new Absent();
    }
}
