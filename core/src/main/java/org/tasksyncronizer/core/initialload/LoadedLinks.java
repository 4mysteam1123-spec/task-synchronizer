package org.tasksyncronizer.core.initialload;

import org.jooq.DSLContext;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.links.PendingLinks;

import java.util.UUID;

/**
 * The two things a load tells the link machinery as it goes: what an entity was
 * created without, and which record has just become linkable.
 *
 * <p>An interface rather than a direct call into links-attachments' repository
 * because a load can run without either — a flow whose mapping declares no link
 * field has nothing to record — and because the tables behind it belong to that
 * capability, not to this one.
 */
public interface LoadedLinks {

    /** Remembers the links an entity was created without (D29). */
    void recordPending(DSLContext lockedContext, PendingLinks pending);

    /**
     * Ends every wait on this record: it now has a counterpart, so a link
     * naming it can be written (F11, D28).
     */
    void recordLoaded(DSLContext lockedContext, UUID flowId, SideLabel side, String externalId);

    /**
     * What a deployment gets when links-attachments' tables are not there.
     *
     * <p>Raises rather than recording nothing, for the reason
     * {@code CounterpartCreator.unavailable} does. Recording nothing is not a
     * degraded load, it is a silently wrong one: entities are created without
     * their links, no row remembers that, no wait is ever ended, and completion
     * reports the selection finished because there is nothing outstanding to
     * count. A load that cannot record what it created must not run at all.
     */
    static LoadedLinks unavailable() {
        return new LoadedLinks() {

            @Override
            public void recordPending(DSLContext lockedContext, PendingLinks pending) {
                throw unsupported();
            }

            @Override
            public void recordLoaded(
                    DSLContext lockedContext, UUID flowId, SideLabel side, String externalId) {
                throw unsupported();
            }

            private UnsupportedOperationException unsupported() {
                return new UnsupportedOperationException(
                        "no link store is deployed: link_attachment and pending_operation belong to"
                                + " links-attachments, and a load that cannot record what it created"
                                + " without would lose those links with nothing to say so");
            }
        };
    }

    /**
     * A load that records nothing — for a test that asserts on something else.
     * Never a deployment's fallback: see {@link #unavailable()}.
     */
    static LoadedLinks none() {
        return new LoadedLinks() {

            @Override
            public void recordPending(DSLContext lockedContext, PendingLinks pending) {
                // Nothing to record into.
            }

            @Override
            public void recordLoaded(
                    DSLContext lockedContext, UUID flowId, SideLabel side, String externalId) {
                // Nothing waits on it.
            }
        };
    }
}
