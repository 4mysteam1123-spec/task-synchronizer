package org.tasksyncronizer.app;

import org.tasksyncronizer.core.connector.AttachmentContent;
import org.tasksyncronizer.core.connector.AttachmentRef;
import org.tasksyncronizer.core.connector.AttachmentUpload;
import org.tasksyncronizer.core.connector.Connector;
import org.tasksyncronizer.core.connector.ConnectorCapabilities;
import org.tasksyncronizer.core.connector.EntityDraft;
import org.tasksyncronizer.core.connector.EntityPatch;
import org.tasksyncronizer.core.connector.ExternalEntity;
import org.tasksyncronizer.core.connector.InMemoryConnector;
import org.tasksyncronizer.core.connector.Page;
import org.tasksyncronizer.core.connector.PageCursor;
import org.tasksyncronizer.core.connector.ScopeDescriptor;
import org.tasksyncronizer.core.connector.TransientConnectorException;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The flow's external side in the end-to-end test: {@code core}'s
 * {@link InMemoryConnector} fixture — a complete {@link Connector} that stores
 * what it is given, pages deterministically and holds no credentials — with one
 * addition the test needs and the fixture has no business carrying.
 *
 * <p>That addition is a gate: reading can be made to fail from a given page
 * onward, which is how "a backfill that has partly drained" becomes a state a
 * test can actually reach. Without it, the app's batch budget (500 records)
 * drains any realistic fixture in a single batch, and there is no seam between
 * two batches to deactivate in.
 *
 * <p>A test bean, never a deployable module: nothing stub-shaped ships in the
 * JAR (N6), and the external side of the platform's first end-to-end backfill
 * is deliberately a fixture rather than a second half-built integration.
 */
final class ExternalSideConnector implements Connector {

    private final InMemoryConnector delegate;
    private final AtomicInteger listCalls = new AtomicInteger();
    private final AtomicInteger failFromCall = new AtomicInteger(Integer.MAX_VALUE);
    private final AtomicInteger holdFromCall = new AtomicInteger(Integer.MAX_VALUE);
    /** How long a held read waits for its release before failing rather than parking. */
    private static final Duration HELD_READ_LIMIT = Duration.ofSeconds(60);

    private final CountDownLatch released = new CountDownLatch(1);
    private final CountDownLatch held = new CountDownLatch(1);

    ExternalSideConnector(InMemoryConnector delegate) {
        this.delegate = delegate;
    }

    /**
     * From the {@code callNumber}-th read onward, reading fails as a
     * temporarily unavailable system would.
     *
     * <p>Counted rather than switched by the test at the right moment, because
     * there is no such moment to catch: the app's batch budget is 500 records,
     * so a batch drains any fixture a test can reasonably seed before the test
     * thread gets to look.
     */
    void failFromListCall(int callNumber) {
        failFromCall.set(callNumber);
    }

    /** How many times {@code id} was read by address (CD-23). */
    int readsOf(String id) {
        return delegate.readsOf(id);
    }

    void serveReadsAgain() {
        failFromCall.set(Integer.MAX_VALUE);
    }

    /**
     * From the {@code callNumber}-th read onward, reading blocks until
     * {@link #releaseHeldRead()} — which is how "a batch of this flow is
     * executing right now" becomes a state a test can hold still and act on.
     *
     * <p>Needed because the two things FAPI-3.4 is about — a tick in flight and
     * an edit arriving during it — are only distinguishable while the tick is
     * actually inside its batch, and no amount of waiting catches that instant
     * from the outside.
     */
    void holdReadsFromCall(int callNumber) {
        holdFromCall.set(callNumber);
    }

    /** Blocks until a read is actually being held. */
    void awaitHeldRead() throws InterruptedException {
        if (!held.await(60, TimeUnit.SECONDS)) {
            throw new IllegalStateException("no read of the external side was held within 60s");
        }
    }

    void releaseHeldRead() {
        released.countDown();
    }

    /**
     * Releases a held read whether the test reached its release or threw before
     * it — for a {@code finally}, so an assertion failure prints instead of
     * leaving the executor thread parked inside {@link #listChanged}. A no-op
     * when nothing is held, and idempotent with {@link #releaseHeldRead()}.
     */
    void releaseAnyHeldRead() {
        released.countDown();
    }

    /** How many times the load has asked this side for a page. */
    int listCalls() {
        return listCalls.get();
    }

    /** A comment a person writes on the external side, outside the platform. */
    void withComment(String id, String text, String author) {
        delegate.withComment(id, text, author);
    }

    /** What the external side holds as comments on one record, oldest first. */
    List<org.tasksyncronizer.core.connector.ExternalComment> commentsOn(String id) {
        return delegate.commentsOn(id);
    }

    /** A record the external system already holds before the flow is activated. */
    void seed(String id, Instant updatedAt, com.fasterxml.jackson.databind.JsonNode nativePayload) {
        delegate.seed(id, updatedAt, nativePayload);
    }

    @Override
    public Page<ExternalEntity> listChanged(ScopeDescriptor scope, Instant since, Optional<PageCursor> cursor) {
        int call = listCalls.incrementAndGet();
        if (call >= holdFromCall.get()) {
            held.countDown();
            try {
                // Bounded, and the bound is what keeps a failing assertion a
                // failing assertion. An unbounded await here is held by the
                // db-scheduler executor thread, and a test that throws before
                // releasing it never releases it at all: the context's close in
                // @AfterEach then queues behind this thread forever, and the
                // build hangs where it should have printed the assertion.
                if (!released.await(HELD_READ_LIMIT.toSeconds(), TimeUnit.SECONDS)) {
                    throw new IllegalStateException(
                            "a held read of the external side was never released within "
                                    + HELD_READ_LIMIT);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
        }
        if (call >= failFromCall.get()) {
            throw new TransientConnectorException("the external side is unavailable in this test");
        }
        return delegate.listChanged(scope, since, cursor);
    }

    @Override
    public Page<String> listIds(ScopeDescriptor scope, Optional<PageCursor> cursor) {
        return delegate.listIds(scope, cursor);
    }

    @Override
    public ConnectorCapabilities capabilities() {
        return delegate.capabilities();
    }

    @Override
    public void checkAccess() {
        delegate.checkAccess();
    }

    @Override
    public Optional<ExternalEntity> get(String id) {
        return delegate.get(id);
    }

    @Override
    public String create(EntityDraft draft) {
        return delegate.create(draft);
    }

    @Override
    public void update(String id, EntityPatch patch) {
        delegate.update(id, patch);
    }

    @Override
    public void delete(String id) {
        delegate.delete(id);
    }

    @Override
    public AttachmentContent downloadAttachment(String attachmentId) {
        return delegate.downloadAttachment(attachmentId);
    }

    @Override
    public org.tasksyncronizer.core.connector.CommentPresence commentPresence(
            org.tasksyncronizer.core.connector.ExternalEntity entity) {
        return delegate.commentPresence(entity);
    }

    @Override
    public java.util.List<org.tasksyncronizer.core.connector.ExternalComment> listComments(String entityId) {
        return delegate.listComments(entityId);
    }

    @Override
    public org.tasksyncronizer.core.connector.ExternalComment addComment(
            String entityId, org.tasksyncronizer.core.connector.CommentDraft draft) {
        return delegate.addComment(entityId, draft);
    }

    @Override
    public AttachmentRef uploadAttachment(String entityId, AttachmentUpload upload) {
        return delegate.uploadAttachment(entityId, upload);
    }

}
