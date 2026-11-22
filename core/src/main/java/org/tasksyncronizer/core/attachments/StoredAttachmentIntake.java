package org.tasksyncronizer.core.attachments;

import com.fasterxml.jackson.databind.JsonNode;
import org.jooq.DSLContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.tasksyncronizer.core.connector.FieldKind;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.mapping.CanonFieldDeclaration;
import org.tasksyncronizer.core.mapping.SelectionMapping;

import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * The one implementation of {@link AttachmentIntake}, called by the poll tick
 * and by the backfill (LINK-32, IL-20).
 *
 * <p><b>Insertion and only insertion.</b> A reference missing from what was
 * just read means the attachment was detached, and a detachment does not travel
 * (LINK-19) — in sferaTasks it is not even observable, since detaching does not
 * move {@code updateDate}. Removing the row instead would have the anti-join
 * see «present on the opposite side, absent here» and carry the file
 * <b>back</b>, on every tick, however many times a person removes it
 * (LINK-28.5).
 */
public final class StoredAttachmentIntake implements AttachmentIntake {

    private static final Logger LOG = LoggerFactory.getLogger(StoredAttachmentIntake.class);

    private final AttachmentRefRepository carrier;
    private final Clock clock;

    public StoredAttachmentIntake(AttachmentRefRepository carrier, Clock clock) {
        this.carrier = Objects.requireNonNull(carrier, "carrier");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    public void record(
            DSLContext lockedContext,
            UUID flowId,
            UUID pairId,
            SideLabel side,
            Map<String, JsonNode> canonValues,
            SelectionMapping mapping) {

        Objects.requireNonNull(lockedContext, "lockedContext");
        Objects.requireNonNull(side, "side");
        int recorded = 0;
        for (CanonFieldDeclaration declaration : mapping.side(side).declarations()) {
            if (declaration.kind() != FieldKind.ATTACHMENT_REF) {
                continue;
            }
            List<AttachmentReference> references =
                    AttachmentReference.in(canonValues.get(declaration.canonField()));
            for (AttachmentReference reference : references) {
                carrier.record(lockedContext, flowId, pairId, side, reference, clock.instant());
                recorded++;
            }
        }
        if (recorded > 0) {
            // The field names, never what is in them: a canonical value is
            // business data and is not logged at any level.
            LOG.debug("Flow {} pair {} side {}: {} attachment reference(s) taken in",
                    flowId, pairId, side, recorded);
        }
    }
}
