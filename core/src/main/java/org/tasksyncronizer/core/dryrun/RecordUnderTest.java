package org.tasksyncronizer.core.dryrun;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.Objects;

/**
 * The record a dry run is about, in the two forms it may arrive in (DRY-2).
 *
 * <p>Both lead into one computation. The difference between them is only where
 * the native record came from — the system, or the operator's clipboard — and
 * that difference has exactly one consequence downstream: a pasted body may
 * differ from what the system stores, so the system is not asked for its
 * history (DRY-8).
 */
public sealed interface RecordUnderTest {

    /** Read from the declared side's system by {@code get} (D8). */
    record ById(String id) implements RecordUnderTest {

        public ById {
            Objects.requireNonNull(id, "id");
            if (id.isBlank()) {
                throw new IllegalArgumentException("a record is named by an identifier, not by nothing");
            }
        }
    }

    /** Native JSON the operator supplied, taken as the system's own answer would be. */
    record AsJson(JsonNode nativePayload) implements RecordUnderTest {

        public AsJson {
            Objects.requireNonNull(nativePayload, "nativePayload");
        }
    }

    static RecordUnderTest byId(String id) {
        return new ById(id);
    }

    static RecordUnderTest asJson(JsonNode nativePayload) {
        return new AsJson(nativePayload);
    }
}
