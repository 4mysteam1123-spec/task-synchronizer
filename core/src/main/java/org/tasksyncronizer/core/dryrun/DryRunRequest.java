package org.tasksyncronizer.core.dryrun;

import com.fasterxml.jackson.databind.JsonNode;
import org.tasksyncronizer.core.flowconfig.SideLabel;

import java.util.Objects;
import java.util.UUID;

/**
 * What a dry run is asked (DRY-2, DRY-3).
 *
 * <p>The document comes with the request and is not read from the flow: the
 * answer is about the text an analyst has in the editor, and computing over the
 * stored document would leave the authoring cycle where it was — to run it,
 * save it; to save it, stop the flow (FAPI-3, D127).
 *
 * <p>The flow's id is still required, and not out of habit: {@code $lookup}, a
 * {@code crossFlowLookup} and link resolution all read <em>that flow's</em>
 * pairs.
 *
 * @param selection which of the flow's selections the record belongs to. Named
 *                  by the caller because nothing else can name it: a selection
 *                  is the flow's own label, its membership is declared per side
 *                  in a query language only that system's connector parses
 *                  (D98), and the record itself does not say
 * @param side      the side the record was taken from, {@code A} or {@code B}
 *                  (D79). The direction of travel is derived from it through
 *                  the envelope and nowhere else
 */
public record DryRunRequest(
        UUID flowId, JsonNode document, String selection, SideLabel side, RecordUnderTest record) {

    public DryRunRequest {
        Objects.requireNonNull(flowId, "flowId");
        Objects.requireNonNull(document, "document");
        Objects.requireNonNull(selection, "selection");
        Objects.requireNonNull(side, "side");
        Objects.requireNonNull(record, "record");
    }
}
