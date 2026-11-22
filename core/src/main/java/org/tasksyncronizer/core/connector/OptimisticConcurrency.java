package org.tasksyncronizer.core.connector;

/**
 * The native optimistic-concurrency primitive an external system offers, if
 * any — the thing a {@code supportsPartialUpdate: false} connector must guard
 * its read-modify-write window with (D108).
 */
public enum OptimisticConcurrency {

    /** HTTP {@code ETag} + {@code If-Match}. */
    ETAG,

    /** A version/revision number the write must echo back. */
    VERSION_NUMBER,

    /**
     * The external system offers nothing. The race window between the
     * connector's read and its write is then a documented limitation
     * (requirements doc §12), not a defect to be engineered around at any
     * cost — but it must be declared here rather than left implicit.
     */
    NONE
}
