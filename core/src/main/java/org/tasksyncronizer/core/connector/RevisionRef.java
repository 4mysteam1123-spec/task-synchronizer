package org.tasksyncronizer.core.connector;

import java.time.Instant;
import java.util.Objects;

/**
 * One revision in an entity's history, as {@link Connector#listRevisions}
 * enumerates it (D83).
 *
 * <p>The {@code revision} is <b>opaque</b>: the core passes it back to
 * {@link Connector#getAtRevision} and persists it as
 * {@code revision_replay_progress.last_applied_revision}, and never parses or
 * compares it. Order comes from the sequence {@code listRevisions} returns,
 * which is why a connector whose system numbers revisions {@code 1, 2, 3} and
 * one whose system names them by hash are equally conforming.
 *
 * @param revision  the external system's identifier for this revision, stable
 *                  across calls
 * @param changedAt when the external system records this revision as having
 *                  been made — its clock, not the connector's, as
 *                  {@code ExternalEntity.updatedAt} is
 */
public record RevisionRef(String revision, Instant changedAt) {

    public RevisionRef {
        Objects.requireNonNull(revision, "revision");
        Objects.requireNonNull(changedAt, "changedAt");
    }
}
