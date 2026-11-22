package org.tasksyncronizer.core.dryrun;

import com.fasterxml.jackson.databind.JsonNode;
import org.tasksyncronizer.core.flowconfig.Direction;
import org.tasksyncronizer.core.flowconfig.SideLabel;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * What one record would become, and how (DRY-4, DRY-5, DRY-6, DRY-7).
 *
 * <p>Three lists rather than one, because the three stages answer different
 * questions and a field can be present in one and absent from another. {@link
 * #canon()} is the record turned into canonical values through the source
 * side's {@code read} section; {@link #create()} is the draft a {@code create}
 * would carry, which holds no {@code crossFlowLookup} (D118) and no link at all
 * (D29); {@link #update()} is the patch an {@code update} would carry. The
 * difference is not cosmetic — an {@code onUnmapped: incident} policy throws a
 * field out of the record being created, so a field the receiving system
 * requires at creation means there will be no record, and that is visible on the
 * draft alone.
 *
 * <p><b>Nothing here was written anywhere</b> (DRY-1). Every outcome the
 * transfer would have raised as an incident is in these lists instead.
 *
 * @param createdFromRevision the revision the creation draft was computed at,
 *                            when the source keeps history: the transfer builds
 *                            the draft from the record's <em>first</em>
 *                            revision and replays the rest on top, so a draft
 *                            computed from the current state would be a patch
 *                            that never happens. Empty when there is no history
 *                            to compute it at
 * @param attachmentsTravelSeparately whether this flow maps an attachment
 *                            reference at all, and so whether the run has
 *                            anything to say about the channel (DRY-17). Said
 *                            <b>once per answer</b>, the way the replay feed
 *                            says it about links (DRY-12), and as a statement
 *                            about the mechanism rather than a verdict about
 *                            the document (D133): nothing is marked in the text
 *                            and nothing is reported as a violation. Without it
 *                            a correct attachment mapping reads as broken — the
 *                            analyst sees every field in the patch except the
 *                            {@code attachments} they declared, and goes and
 *                            edits what works
 * @param sourceUnpolled      whether the <em>submitted</em> document declares
 *                            the side the record was read from
 *                            {@code polled: false} (DRY-16, FC-10): the flow
 *                            then carries nothing out of that side, and what is
 *                            shown is what would travel once polling is back.
 *                            The run is computed in full all the same — the
 *                            closed direction is a property of the flow, not of
 *                            the mapping, and an empty patch would answer a
 *                            question nobody asked. Said once per answer and
 *                            marking nothing in the text (D133), for the reason
 *                            {@code attachmentsTravelSeparately} is: repeated
 *                            per field it reads as a defect of the computation
 */
public record DryRunReport(
        UUID flowId,
        String selection,
        SideLabel side,
        Direction direction,
        JsonNode nativeRecord,
        List<FieldReport> canon,
        List<FieldReport> create,
        List<FieldReport> update,
        SkipReport skip,
        List<LinkReport> links,
        RevisionsReport revisions,
        String createdFromRevision,
        boolean attachmentsTravelSeparately,
        boolean sourceUnpolled) {

    public DryRunReport {
        Objects.requireNonNull(flowId, "flowId");
        Objects.requireNonNull(selection, "selection");
        Objects.requireNonNull(side, "side");
        Objects.requireNonNull(direction, "direction");
        Objects.requireNonNull(nativeRecord, "nativeRecord");
        Objects.requireNonNull(skip, "skip");
        Objects.requireNonNull(revisions, "revisions");
        canon = List.copyOf(Objects.requireNonNull(canon, "canon"));
        create = List.copyOf(Objects.requireNonNull(create, "create"));
        update = List.copyOf(Objects.requireNonNull(update, "update"));
        links = List.copyOf(Objects.requireNonNull(links, "links"));
    }

    public Optional<String> createdFromRevisionIfKnown() {
        return Optional.ofNullable(createdFromRevision);
    }
}
