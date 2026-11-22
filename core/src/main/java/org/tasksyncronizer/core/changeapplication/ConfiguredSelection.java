package org.tasksyncronizer.core.changeapplication;

import org.tasksyncronizer.core.flowconfig.FlowConfigEnvelope;
import org.tasksyncronizer.core.flowconfig.StoredFlowConfig;
import org.tasksyncronizer.core.mapping.SelectionMapping;

import java.util.Objects;

/**
 * The flow's document as the tick read it, resolved once for one selection.
 *
 * <p><b>Handed down rather than re-read, and the reason is not the cost.</b>
 * A second read of {@code flow_config} inside a tick can return a newer
 * document than the one the tick started on — the save path deliberately holds
 * no flow lock (D127) — so records of one tick would be reasoned about, and
 * stamped with, different configuration versions. {@code PollMergeCycle}
 * documents exactly that hazard for its own sweep; this carries the same read
 * to the applier.
 *
 * <p>The cost is the second reason, and it is not small either. {@link
 * FlowConfigEnvelope#of} validates the whole document and {@link
 * SelectionMapping#of} compiles every JSONata expression both sides declare —
 * nine hundred of them for the flows in this repository. Built per record, that
 * is a validation and nine hundred compilations for every changed record of
 * every cycle, under the flow's advisory lock.
 *
 * @param stored   the document and the version the tick is running under
 * @param envelope that document's envelope, validated once
 * @param mapping  the mapping of the one selection this covers — per selection
 *                 and not per flow, because that is the level {@code mappings}
 *                 is declared at (D78)
 */
public record ConfiguredSelection(
        StoredFlowConfig stored, FlowConfigEnvelope envelope, SelectionMapping mapping) {

    public ConfiguredSelection {
        Objects.requireNonNull(stored, "stored");
        Objects.requireNonNull(envelope, "envelope");
        Objects.requireNonNull(mapping, "mapping");
    }

    public static ConfiguredSelection of(StoredFlowConfig stored, String selection) {
        Objects.requireNonNull(stored, "stored");
        FlowConfigEnvelope envelope = FlowConfigEnvelope.of(stored.document());
        return new ConfiguredSelection(stored, envelope, SelectionMapping.of(envelope, selection));
    }

    /**
     * The same, on an envelope the caller has already built — so a tick that
     * needs the envelope for its own work validates the document once.
     */
    public static ConfiguredSelection of(
            StoredFlowConfig stored, FlowConfigEnvelope envelope, String selection) {
        return new ConfiguredSelection(stored, envelope, SelectionMapping.of(envelope, selection));
    }
}
