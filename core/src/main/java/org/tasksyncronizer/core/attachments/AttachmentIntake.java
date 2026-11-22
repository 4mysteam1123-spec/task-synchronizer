package org.tasksyncronizer.core.attachments;

import com.fasterxml.jackson.databind.JsonNode;
import org.jooq.DSLContext;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.mapping.SelectionMapping;

import java.util.Map;
import java.util.UUID;

/**
 * Where the platform learns that a record has attachments (LINK-32).
 *
 * <p><b>Every tick that read the record</b> hands its references here: the poll
 * tick and the initial load alike, through one implementation called from both.
 * Intake by the poll tick alone would be a silent hole rather than a
 * simplification — polling delivers what changed after the watermark (CD-2), so
 * a record created by the backfill and never edited since is never delivered,
 * and its attachments never travel. Nothing could be shown for it either: no
 * row would exist, so there would be nothing to report as not carried.
 *
 * <p>It runs under the lock the calling tick already holds, and records the
 * references of <b>the side the record was read from</b> and only that side —
 * the other side will have its own tick, and a conclusion about it drawn from
 * this reading is a conclusion about a system nobody asked.
 *
 * <p>The consequence has to be stated rather than derived: a side this flow
 * does not poll gives no references, so a flow that reads one side carries
 * attachments <b>one way</b>, and what appears on the unpolled side neither
 * travels nor is called a divergence.
 */
public interface AttachmentIntake {

    /**
     * Records what this side's reading of the record says it has attached.
     *
     * @param lockedContext the calling tick's context — the connection holding
     *                      the flow's advisory lock (D34)
     * @param canonValues   the canonical values this side's mapping produced;
     *                      the {@code kind: attachmentRef} ones among them are
     *                      what this reads
     */
    void record(
            DSLContext lockedContext,
            UUID flowId,
            UUID pairId,
            SideLabel side,
            Map<String, JsonNode> canonValues,
            SelectionMapping mapping);

    /**
     * An intake that records nothing — for a deployment that does not carry
     * attachments, and for a test asserting on something else.
     *
     * <p>Recording nothing is a supported shape here, unlike {@code
     * LoadedLinks.unavailable()}: a flow that declares no transfer gets no
     * attachment job either (LINK-31), so nothing is later found missing. What
     * is <em>not</em> supported is a deployment whose flows declare the
     * transfer and whose intake is this one — then references are never
     * recorded, the job finds nothing and reports that everything has arrived.
     */
    static AttachmentIntake none() {
        return (lockedContext, flowId, pairId, side, canonValues, mapping) -> {
            // Nothing carries attachments here.
        };
    }
}
