package org.tasksyncronizer.core.connector;

import java.util.Objects;

/**
 * Whether a connector can apply an {@code update} patch without reading the
 * entity's current state first (D108).
 *
 * <p>Sealed rather than a bare {@code boolean} because the {@code false} case
 * carries an obligation the {@code true} case does not: a connector that must
 * read-modify-write has to say <em>what it guards that window with</em>. As a
 * boolean, "no partial update, and no concurrency primitive either" is
 * indistinguishable from "no partial update, guarded by ETag" — and D108
 * treats the first as a limitation that has to be written down (§12) and the
 * second as fully specified behavior. Modelled this way the distinction is a
 * value the platform can query and report on, and a {@code switch} over it is
 * exhaustive at compile time, so a future third case cannot be silently
 * ignored by existing call sites.
 *
 * @see ConnectorCapabilities#hasUnguardedWriteRaceWindow()
 */
public sealed interface PartialUpdateSupport {

    /**
     * The connector translates a patch straight into a partial call (PATCH,
     * partial PUT, or targeted calls) and never reads before writing.
     */
    record Supported() implements PartialUpdateSupport {
    }

    /**
     * The external API only accepts whole-resource writes, so the connector
     * performs its own read-modify-write.
     *
     * @param concurrencyControl what the connector guards the read-to-write
     *                           window with; {@link OptimisticConcurrency#NONE}
     *                           declares an unguarded window (§12)
     */
    record Unsupported(OptimisticConcurrency concurrencyControl) implements PartialUpdateSupport {
        public Unsupported {
            Objects.requireNonNull(concurrencyControl, "concurrencyControl");
        }
    }

    static PartialUpdateSupport supported() {
        return new Supported();
    }

    static PartialUpdateSupport unsupported(OptimisticConcurrency concurrencyControl) {
        return new Unsupported(concurrencyControl);
    }
}
