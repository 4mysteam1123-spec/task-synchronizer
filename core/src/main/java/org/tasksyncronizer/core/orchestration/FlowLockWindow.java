package org.tasksyncronizer.core.orchestration;

import java.util.function.Supplier;

/**
 * The means to put a flow's advisory lock down while an external system is
 * worked, and take it up again (D145, ORCH-3).
 *
 * <p><b>An exception by form, not by substance.</b> D34 says the lock is held
 * for the whole job; D16 says attachment handling must not block field
 * synchronization. With the bytes moving under the lock those two cannot both
 * hold — a hundred-megabyte upload delays that flow's poll tick by exactly its
 * own duration. So the lock covers reading «what is to be carried» and writing
 * the result, and is down in between. Every platform write is still under it,
 * and D34 loses none.
 *
 * <p>Three conditions, and a job kind that does not meet all three must not
 * release the lock:
 *
 * <ol>
 *   <li><b>Nothing of the platform's is written while it is down</b> — not
 *       {@code entity_pair}, not {@code pending_operation}, not {@code
 *       sync_incident}, not this capability's own carrier. An external system
 *       is written, and that is not a platform row.</li>
 *   <li><b>What was read under the lock is re-read before the write.</b>
 *       Between the two grabs the flow may have been stopped, its document
 *       replaced, the pair deleted and its tombstone cleaned up; a write
 *       applied to the state read earlier would resurrect what is no longer
 *       there (LINK-9.3).</li>
 *   <li><b>The job kind moves no pair state.</b> Otherwise the exception
 *       smuggles a pair write outside the lock by another road — which is why a
 *       refused attachment is an incident and not a transition (LINK-30).</li>
 * </ol>
 *
 * <p>A second job kind on the same ground should be as hard to justify as the
 * first: this is the one point where two platform requirements would otherwise
 * contradict each other, not a general licence to call an external system
 * without the lock.
 */
@FunctionalInterface
public interface FlowLockWindow {

    /**
     * Releases the flow's lock, runs {@code work}, and takes the lock again
     * before returning — whether the work returned or threw.
     *
     * <p>Taking it again <b>waits</b> rather than giving up: the job has to
     * record what it did to somebody else's system, and a tick that abandoned
     * the attempt would leave uploaded bytes with no reference recorded for
     * them. That state is recoverable — the next tick identifies the content by
     * its hash rather than uploading it again (LINK-29.2) — but paying for it
     * routinely, rather than only after a crash, would be a choice.
     */
    <T> T outsideTheLock(Supplier<T> work);

    /**
     * A window that never lets go — for a caller that has no lock to release,
     * and for a test asserting on something other than the release.
     *
     * <p>Named for what it does. A job kind that took this in production would
     * move bytes under the flow's lock, which is the very thing ORCH-3's
     * exception exists to avoid, and nothing would report it.
     */
    static FlowLockWindow neverReleased() {
        return new FlowLockWindow() {
            @Override
            public <T> T outsideTheLock(Supplier<T> work) {
                return work.get();
            }
        };
    }
}
