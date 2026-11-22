package org.tasksyncronizer.core.initialload;

import org.jooq.DSLContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.links.LinkAttachmentRepository;
import org.tasksyncronizer.core.links.LinkDependency;
import org.tasksyncronizer.core.links.LinkOrigin;
import org.tasksyncronizer.core.links.PendingLinks;
import org.tasksyncronizer.core.links.PendingOperations;

import java.time.Clock;
import java.util.Objects;
import java.util.UUID;

/**
 * What a load writes into links-attachments' two tables as it creates entities.
 *
 * <p>Both writes go through the caller's {@link DSLContext}, in the same unit of
 * work as the creation that caused them (D34): a recorded link that outlived its
 * pair would be attached to nothing, and a wait ended for a record whose pair
 * was rolled back would resume a pair into writing a link to an entity that does
 * not exist.
 */
public final class LinkBookkeeping implements LoadedLinks {

    private static final Logger LOG = LoggerFactory.getLogger(LinkBookkeeping.class);

    private final LinkAttachmentRepository attachments;
    private final PendingOperations operations;
    private final Clock clock;

    public LinkBookkeeping(
            LinkAttachmentRepository attachments, PendingOperations operations, Clock clock) {
        this.attachments = Objects.requireNonNull(attachments, "attachments");
        this.operations = Objects.requireNonNull(operations, "operations");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    public void recordPending(DSLContext lockedContext, PendingLinks pending) {
        if (pending.isEmpty()) {
            // An entity with no links has nothing for the attachment phase to
            // do, and a row for it would be a row that phase reads and skips
            // on every batch until the load ends.
            return;
        }
        attachments.record(lockedContext, pending, LinkOrigin.LOAD);
    }

    @Override
    public void recordLoaded(
            DSLContext lockedContext, UUID flowId, SideLabel side, String externalId) {

        // Built exactly as link resolution built it when the wait was recorded,
        // which is why neither side names a selection: resolution never knew
        // one, and a key the two sides spell differently is a wait that ends
        // only when the deferred-work TTL gives up on it (D-U4).
        int ended = operations.resolveDependency(
                lockedContext, flowId, LinkDependency.on(side, externalId), clock.instant());
        if (ended > 0) {
            LOG.debug("Loading '{}' on side {} ended {} wait(s)", externalId, side, ended);
        }
    }
}
