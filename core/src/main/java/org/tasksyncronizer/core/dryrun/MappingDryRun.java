package org.tasksyncronizer.core.dryrun;

import com.fasterxml.jackson.databind.JsonNode;
import org.tasksyncronizer.core.connector.Connector;
import org.tasksyncronizer.core.connector.ConnectorException;
import org.tasksyncronizer.core.connector.CredentialRefusedException;
import org.tasksyncronizer.core.connector.ExternalEntity;
import org.tasksyncronizer.core.connector.FieldKind;
import org.tasksyncronizer.core.connector.PermissionDeniedException;
import org.tasksyncronizer.core.connector.RevisionRef;
import org.tasksyncronizer.core.flowconfig.Direction;
import org.tasksyncronizer.core.flowconfig.FlowConfigEnvelope;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.initialload.Connectors;
import org.tasksyncronizer.core.links.LinkResolver;
import org.tasksyncronizer.core.mapping.CanonComputation;
import org.tasksyncronizer.core.mapping.CrossFlowValueSource;
import org.tasksyncronizer.core.mapping.DraftComputation;
import org.tasksyncronizer.core.mapping.EnumDictionary;
import org.tasksyncronizer.core.mapping.EnumMappings;
import org.tasksyncronizer.core.mapping.FieldComputation;
import org.tasksyncronizer.core.mapping.MappedField;
import org.tasksyncronizer.core.mapping.MappingComputer;
import org.tasksyncronizer.core.mapping.MappingOutcome;
import org.tasksyncronizer.core.mapping.PatchComputation;
import org.tasksyncronizer.core.mapping.ResolutionContext;
import org.tasksyncronizer.core.mapping.RevisionReplay;
import org.tasksyncronizer.core.mapping.RevisionSource;
import org.tasksyncronizer.core.mapping.SelectionMapping;
import org.tasksyncronizer.core.mapping.SideMapping;
import org.tasksyncronizer.core.mapping.SkipDecision;
import org.tasksyncronizer.core.mapping.UserIdentityResolver;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Computes what a flow would do with one record, and writes nothing (DRY-1).
 *
 * <p>The prohibition is not hygiene. An incident this raised would be
 * indistinguishable from a production one, and the incident threshold counts
 * distinct pairs against a cause and stops the flow (D131, OPS-11) — so
 * checking a document would have acquired the power to stop a running flow.
 * Every outcome the transfer would have raised comes back in the answer instead.
 *
 * <p>It takes no advisory lock either (D34): the lock is held for a whole job,
 * and a dry run that queued behind a running cycle would be slowest exactly when
 * it is used most. Reading {@code entity_pair} and the identity registry past
 * the lock is safe because nothing here writes to them.
 *
 * <p><b>It has no computation of its own.</b> Canonizing, the creation draft and
 * the update patch are {@link MappingComputer}'s, which is what the transfer
 * path runs (D135, DRY-14): a second, "simplified for display" computation would
 * not diverge when someone edited it — it would diverge on the first record
 * where nobody could tell any more. What this adds is what the computation
 * cannot know: where in the submitted document each choice was written, and what
 * this flow's pairs say about the records a link names.
 */
public final class MappingDryRun {

    /**
     * A skip rule is resolved against nothing, exactly as the transfer resolves
     * it (D104, D106): a rule decides on the record as the external system holds
     * it, and resolving first would have the rule match a <em>translation</em> of
     * the record instead of the record.
     *
     * <p>Built per call and never a constant, for the reason the transfer's two
     * are: a context carries the address of the field being evaluated in a
     * mutable slot, and one instance shared by the node makes one record's
     * address visible to another record's expression (MAP-3). Guarded by
     * {@code ResolutionContextIsNeverSharedTest}.
     */
    private static ResolutionContext noResolution() {
        return ResolutionContext.of(EnumMappings.empty(), UserIdentityResolver.empty(),
                CrossFlowValueSource.noSubscriptions());
    }

    /**
     * The identity a pasted record is canonized under. It reaches the mapping
     * only as {@code ExternalEntity.id}, which no read expression addresses —
     * expressions read the native payload — and it never leaves this class.
     */
    private static final String PASTED = "(pasted)";

    private final Connectors connectors;
    private final DryRunUsers users;
    private final DryRunDictionaries dictionaries;
    private final LinkTargets links;
    private final MappingComputer computer;

    public MappingDryRun(
            Connectors connectors,
            DryRunUsers users,
            DryRunDictionaries dictionaries,
            LinkTargets links,
            CrossFlowValueSource lookups) {

        this.connectors = Objects.requireNonNull(connectors, "connectors");
        this.users = Objects.requireNonNull(users, "users");
        this.dictionaries = Objects.requireNonNull(dictionaries, "dictionaries");
        this.links = Objects.requireNonNull(links, "links");
        this.computer = MappingComputer.tracing(Objects.requireNonNull(lookups, "lookups"));
    }

    /**
     * @param request the document to compute against, which the caller has
     *                already put through the one validation path (D11,
     *                FAPI-16.2): this method does not check it a second time,
     *                because a second, weaker check is what that rule exists to
     *                prevent
     */
    public DryRunOutcome run(DryRunRequest request) {
        Objects.requireNonNull(request, "request");

        FlowConfigEnvelope envelope = FlowConfigEnvelope.of(request.document());
        if (!envelope.selections().contains(request.selection())) {
            return new DryRunOutcome.UnknownSelection(request.selection());
        }
        SideLabel side = request.side();
        SideLabel targetSide = side.other();
        // Through the envelope and nowhere else (D79, DRY-2). Written out at a
        // call site the derivation reads as a tautology, is wrong in silence,
        // and — being what a skip rule is evaluated against (D106) — lets a
        // suppressed record travel or suppresses one that should.
        Direction direction = envelope.directionFrom(side);

        String connectorName = envelope.connectorOf(side);
        Optional<Connector> source = connectors.byName(connectorName);
        if (source.isEmpty()) {
            return new DryRunOutcome.UnservedConnector(side, connectorName);
        }
        // The computation is inside the same try, and not after it, because it
        // reads the source too: the creation draft is built from the record's
        // first revision (DRY-5.2), so `listRevisions`/`getAtRevision` refuse on
        // exactly the credential the first read refused on. Classified in one
        // place, they answer as the three outcomes DRY-11 keeps apart; left
        // outside, a refusal on the history alone lost its shape entirely.
        // Safe because `compute` writes nothing — the reason it may be moved
        // under a catch at all.
        try {
            Optional<ExternalEntity> read = recordOf(source.get(), request);
            if (read.isEmpty()) {
                return new DryRunOutcome.RecordNotFound(((RecordUnderTest.ById) request.record()).id());
            }
            return compute(request, envelope, source.get(), read.get(), side, targetSide, direction);
        } catch (PermissionDeniedException | CredentialRefusedException e) {
            // Never reported as an absent record (CONN-21, DRY-11.1): it is the
            // one wrong answer the contract admits that would otherwise reach a
            // reader as a coherent "the record is gone".
            return new DryRunOutcome.AccessDenied(messageOf(e));
        } catch (ConnectorException e) {
            return new DryRunOutcome.SystemUnavailable(messageOf(e));
        }
    }

    /**
     * What walking this record's history would cost, before any of it is walked
     * (DRY-9.2).
     *
     * <p>One call, because enumerating the revisions gives the length straight
     * away — and the feed itself costs one call per revision, which is what the
     * operator is being asked to agree to.
     */
    public RevisionFeedOutcome planFeed(RevisionFeedRequest request) {
        Objects.requireNonNull(request, "request");
        return withHistory(request, (source, history) -> new RevisionFeedOutcome.Planned(
                RevisionFeedPlan.of(history.size())));
    }

    /**
     * One page of the patches a replay would apply, oldest first (DRY-8, DRY-9).
     *
     * <p>Paged rather than whole. A record with hundreds of revisions answered in
     * one response would be hundreds of calls to somebody else's system inside a
     * single request — a dry run hitting that system harder than the transfer,
     * which cuts a replay into batches precisely so that it does not.
     *
     * @param pageSize the deployment's replay batch size, so that a page is a
     *                 batch: a second number to configure could not be justified
     *                 by anything but the wish for one
     */
    public RevisionFeedOutcome feed(RevisionFeedRequest request, int pageSize) {
        Objects.requireNonNull(request, "request");
        if (pageSize < 1) {
            throw new IllegalArgumentException("a page that carries no revision never reaches the end");
        }
        return withHistory(request, (session, history) -> page(request, session, history, pageSize));
    }

    /**
     * Resolves the request down to a source that keeps history, or answers why
     * there is no feed to offer. The three unavailable answers stay apart
     * (DRY-8.1): an absent option is indistinguishable from "this record has no
     * history", and those send an analyst in different directions.
     */
    private RevisionFeedOutcome withHistory(
            RevisionFeedRequest request, java.util.function.BiFunction<Session, List<RevisionRef>,
            RevisionFeedOutcome> then) {

        FlowConfigEnvelope envelope = FlowConfigEnvelope.of(request.document());
        if (!envelope.selections().contains(request.selection())) {
            return new RevisionFeedOutcome.UnknownSelection(request.selection());
        }
        String connectorName = envelope.connectorOf(request.side());
        Optional<Connector> source = connectors.byName(connectorName);
        if (source.isEmpty()) {
            return new RevisionFeedOutcome.UnservedConnector(request.side(), connectorName);
        }
        if (!source.get().capabilities().supportsRevisions()) {
            return new RevisionFeedOutcome.Planned(
                    RevisionFeedPlan.unavailable(RevisionAvailability.SOURCE_KEEPS_NO_HISTORY));
        }
        try {
            List<RevisionRef> history = source.get().listRevisions(request.recordId(), Optional.empty());
            if (history.isEmpty()) {
                return new RevisionFeedOutcome.Planned(
                        RevisionFeedPlan.unavailable(RevisionAvailability.RECORD_HAS_NO_HISTORY));
            }
            return then.apply(sessionOf(envelope, request, source.get()), history);
        } catch (PermissionDeniedException | CredentialRefusedException e) {
            return new RevisionFeedOutcome.AccessDenied(messageOf(e));
        } catch (ConnectorException e) {
            return new RevisionFeedOutcome.SystemUnavailable(messageOf(e));
        }
    }

    /** Everything one call needs about the flow's two sides, resolved once. */
    private record Session(
            SideMapping sourceMapping,
            SideMapping targetMapping,
            UserIdentityResolver sourceUsers,
            UserIdentityResolver targetUsers,
            EnumDictionary sourceEnums,
            EnumDictionary targetEnums,
            Connector source) {
    }

    private Session sessionOf(
            FlowConfigEnvelope envelope, RevisionFeedRequest request, Connector source) {
        SelectionMapping mapping = SelectionMapping.of(envelope, request.selection());
        SideLabel side = request.side();
        return new Session(
                mapping.side(side), mapping.side(side.other()),
                users.forSide(envelope, side), users.forSide(envelope, side.other()),
                dictionaries.forSide(envelope, side), dictionaries.forSide(envelope, side.other()),
                source);
    }

    private RevisionFeedOutcome page(
            RevisionFeedRequest request, Session session, List<RevisionRef> history, int pageSize) {

        RevisionReplay replay = new RevisionReplay(computer, revisionsOf(session.source()),
                request.recordId(), session.sourceMapping(), session.targetMapping(),
                session.sourceUsers(), session.targetUsers(),
                session.sourceEnums(), session.targetEnums());

        // Without an anchor the page starts where the transfer's first batch
        // does: the record's first revision creates the counterpart, and the
        // batch has one fewer update left in it (D84).
        String baseline = request.anchor().orElseGet(() -> history.get(0).revision());
        List<RevisionRef> remaining = request.anchor().isPresent()
                ? replay.historyAfter(request.anchorRevision())
                : history.subList(1, history.size());
        int budget = request.anchor().isPresent() ? pageSize : pageSize - 1;
        List<RevisionRef> toWalk = remaining.subList(0, Math.min(budget, remaining.size()));

        // Read on its own, and not as an argument inside the walk's try: the
        // refusal here is on the state the whole page is a patch away from, and
        // the walk's catch would name it on the first revision of the walk — a
        // revision nothing was asked about — or, when the walk is empty, index
        // past the end of it and turn DRY-10's partial answer into a crash. An
        // empty walk is ordinary: a record with one revision, an anchor on the
        // last one, a first page of size one.
        CanonComputation from;
        try {
            from = replay.stateAt(baseline);
        } catch (RuntimeException e) {
            return new RevisionFeedOutcome.Computed(new RevisionFeed(
                    history.size(), List.of(), 0, baseline, true, baseline, messageOf(e)));
        }

        List<RevisionPatchReport> patches = new ArrayList<>();
        int empty = 0;
        String failedAt = null;
        String failureDetail = null;
        try {
            Iterator<RevisionReplay.Step> steps = replay.from(from, toWalk);
            while (steps.hasNext()) {
                RevisionReplay.Step step = steps.next();
                boolean isEmpty = step.patch().patch().isEmpty();
                if (isEmpty) {
                    empty++;
                }
                patches.add(new RevisionPatchReport(
                        step.revision().revision(), step.revision().changedAt(),
                        reportsOf(step.patch().computations(), request.document(),
                                request.selection(), request.side().other(), MappingDirection.WRITE),
                        isEmpty,
                        patches.size() + 1 == toWalk.size() && toWalk.size() < remaining.size()));
            }
        } catch (RuntimeException e) {
            // What was computed is kept and the refusal is named on its own
            // revision (DRY-10): the failing one is the next of the walk, since
            // the steps are produced in order and one at a time — and the walk
            // is only entered when there is one, so the index is inside it.
            failedAt = toWalk.get(patches.size()).revision();
            failureDetail = messageOf(e);
        }
        boolean exhausted = failedAt == null && toWalk.size() == remaining.size();
        // The anchor is the last revision this page actually reached, and the
        // baseline when it reached none — a page can be empty and the history
        // still go on: a page of one on the first request spends its whole
        // budget on the creating revision, and a read that refused on the first
        // patch has to be asked for again from where it started. Reported as
        // "exhausted" there, the rest of the history would simply never be
        // walked, and nothing would say so.
        String nextAnchor = exhausted
                ? null
                : (patches.isEmpty() ? baseline : patches.get(patches.size() - 1).revision());
        return new RevisionFeedOutcome.Computed(new RevisionFeed(
                history.size(), patches, empty, nextAnchor, true, failedAt, failureDetail));
    }

    /**
     * The source adapted to the two reads a replay makes and to nothing else —
     * the port offers no write, which is what keeps this side of the capability
     * unable to write even by accident (IL-19.2).
     */
    private static RevisionSource revisionsOf(Connector source) {
        return new RevisionSource() {

            @Override
            public List<RevisionRef> revisions(String entityId, Optional<String> sinceRevision) {
                return source.listRevisions(entityId, sinceRevision);
            }

            @Override
            public ExternalEntity at(String entityId, String revision) {
                return source.getAtRevision(entityId, revision);
            }
        };
    }

    /**
     * The record, read from the declared side or taken as the operator pasted
     * it. Both lead into one computation (DRY-2).
     *
     * <p>An empty answer is returned as empty rather than as a record with no
     * fields: an empty patch reads as "this mapping transfers nothing", which is
     * a defect of the document that is not there (DRY-11.2).
     */
    private Optional<ExternalEntity> recordOf(Connector source, DryRunRequest request) {
        return switch (request.record()) {
            case RecordUnderTest.ById byId -> source.get(byId.id());
            case RecordUnderTest.AsJson asJson -> Optional.of(new ExternalEntity(
                    PASTED, Instant.EPOCH, false, asJson.nativePayload()));
        };
    }

    private static String messageOf(RuntimeException failure) {
        return failure.getMessage() == null
                ? failure.getClass().getSimpleName()
                : failure.getMessage();
    }

    private DryRunOutcome compute(
            DryRunRequest request,
            FlowConfigEnvelope envelope,
            Connector source,
            ExternalEntity record,
            SideLabel side,
            SideLabel targetSide,
            Direction direction) {

        SelectionMapping mapping = SelectionMapping.of(envelope, request.selection());
        SideMapping sourceMapping = mapping.side(side);
        SideMapping targetMapping = mapping.side(targetSide);
        UserIdentityResolver sourceUsers = users.forSide(envelope, side);
        UserIdentityResolver targetUsers = users.forSide(envelope, targetSide);
        // The pair's correspondences, exactly as a tick reads them: a run that
        // resolved through the submitted document alone would report every
        // value the dictionary carries as unmapped, which is every value a
        // dictionary exists to hold (D136, DRY-14).
        EnumDictionary sourceEnums = dictionaries.forSide(envelope, side);
        EnumDictionary targetEnums = dictionaries.forSide(envelope, targetSide);
        JsonNode document = request.document();

        CanonComputation current = computer.canonOf(sourceMapping, record, sourceUsers, sourceEnums);

        // The creation draft is built from the record's *first* revision when
        // the source keeps history, because that is how the transfer builds it —
        // the rest arrives as a replay on top. Computed from the current state
        // it would be a patch that never happens (DRY-5.2).
        Creation creation = creationOf(request, source, record, sourceMapping, targetMapping,
                sourceUsers, targetUsers, sourceEnums, targetEnums, current, mapping.selection());

        PatchComputation update = computer.patchOf(
                targetMapping, Map.of(), current.values(), targetUsers, targetEnums);

        SkipDecision decision = mapping.skipRules()
                .decide(record.nativePayload(), direction, noResolution());

        return new DryRunOutcome.Computed(new DryRunReport(
                request.flowId(), request.selection(), side, direction,
                record.nativePayload(),
                reportsOf(current.computations(), document, request.selection(), side,
                        MappingDirection.READ),
                reportsOf(creation.draft().computations(), document, request.selection(), targetSide,
                        MappingDirection.WRITE),
                reportsOf(update.computations(), document, request.selection(), targetSide,
                        MappingDirection.WRITE),
                skipReportOf(decision, document, request.selection()),
                linkReportsOf(request, side, current),
                creation.revisions(),
                creation.revision(),
                declaresAnAttachmentReference(mapping, side),
                // From the submitted document, like everything else here: the
                // run answers about the text the editor holds, where the flag
                // may just have been switched (DRY-16.3).
                !envelope.polled(side)));
    }

    /**
     * Whether the side the record was read from maps an attachment reference
     * (DRY-17).
     *
     * <p>Read off the mapping rather than off the patch's absences: a field
     * missing from a patch has several reasons, and the one this note is about
     * is the only one an analyst cannot see.
     */
    private static boolean declaresAnAttachmentReference(SelectionMapping mapping, SideLabel side) {
        return mapping.side(side).declarations().stream()
                .anyMatch(declaration -> declaration.kind() == FieldKind.ATTACHMENT_REF);
    }

    /** The creation draft, the revision it was computed at, and what the history looks like. */
    private record Creation(DraftComputation draft, RevisionsReport revisions, String revision) {
    }

    private Creation creationOf(
            DryRunRequest request,
            Connector source,
            ExternalEntity record,
            SideMapping sourceMapping,
            SideMapping targetMapping,
            UserIdentityResolver sourceUsers,
            UserIdentityResolver targetUsers,
            EnumDictionary sourceEnums,
            EnumDictionary targetEnums,
            CanonComputation current,
            String selection) {

        if (!(request.record() instanceof RecordUnderTest.ById byId)) {
            return new Creation(computer.draftOf(targetMapping, selection, current, targetUsers, targetEnums),
                    RevisionsReport.of(RevisionAvailability.NOT_ASKED_FOR_A_PASTED_RECORD), null);
        }
        if (!source.capabilities().supportsRevisions()) {
            return new Creation(computer.draftOf(targetMapping, selection, current, targetUsers, targetEnums),
                    RevisionsReport.of(RevisionAvailability.SOURCE_KEEPS_NO_HISTORY), null);
        }
        List<RevisionRef> history = source.listRevisions(byId.id(), Optional.empty());
        if (history.isEmpty()) {
            // A system that keeps history and has none for this record: still an
            // entity to create, nothing to replay (D88).
            return new Creation(computer.draftOf(targetMapping, selection, current, targetUsers, targetEnums),
                    RevisionsReport.of(RevisionAvailability.RECORD_HAS_NO_HISTORY), null);
        }
        RevisionRef first = history.get(0);
        CanonComputation atFirst = computer.canonOf(
                sourceMapping, source.getAtRevision(byId.id(), first.revision()),
                sourceUsers, sourceEnums);
        return new Creation(computer.draftOf(targetMapping, selection, atFirst, targetUsers, targetEnums),
                RevisionsReport.available(history.size()), first.revision());
    }

    private static List<FieldReport> reportsOf(
            List<FieldComputation> computations,
            JsonNode document,
            String selection,
            SideLabel side,
            MappingDirection direction) {

        List<FieldReport> reports = new ArrayList<>();
        for (FieldComputation computation : computations) {
            MappedField field = computation.field();
            String pointer = DocumentPointers.mappingEntry(document, selection, side, direction,
                    field.canonField(), field.entryPosition()).orElse(null);
            reports.add(switch (computation) {
                case FieldComputation.Evaluated evaluated -> new FieldReport(
                        field.canonField(), field.kind(), nativeFieldsOf(field),
                        valueOf(evaluated.outcome()), statusOf(evaluated.outcome()),
                        detailOf(evaluated.outcome()), pointer, evaluated.resolutions());
                case FieldComputation.NotEvaluated notEvaluated -> new FieldReport(
                        field.canonField(), field.kind(), nativeFieldsOf(field),
                        null, statusOf(notEvaluated.reason()), null, pointer, List.of());
            });
        }
        return List.copyOf(reports);
    }

    private static List<String> nativeFieldsOf(MappedField field) {
        return field.entry() == null ? List.of() : field.entry().nativeFields();
    }

    private static JsonNode valueOf(MappingOutcome outcome) {
        return outcome instanceof MappingOutcome.Resolved resolved ? resolved.value() : null;
    }

    private static FieldStatus statusOf(MappingOutcome outcome) {
        return switch (outcome) {
            case MappingOutcome.Resolved ignored -> FieldStatus.VALUE;
            case MappingOutcome.Absent ignored -> FieldStatus.ABSENT;
            case MappingOutcome.Incident ignored -> FieldStatus.INCIDENT;
            case MappingOutcome.Deferred ignored -> FieldStatus.DEFERRED;
        };
    }

    private static String detailOf(MappingOutcome outcome) {
        return switch (outcome) {
            case MappingOutcome.Incident incident -> incident.code() + ": " + incident.detail();
            case MappingOutcome.Deferred deferred -> deferred.reason();
            default -> null;
        };
    }

    private static FieldStatus statusOf(FieldComputation.Reason reason) {
        return switch (reason) {
            case LINK_ATTACHED_BY_ITS_OWN_PHASE -> FieldStatus.LINK_ATTACHED_BY_ITS_OWN_PHASE;
            case NO_CANONICAL_VALUE -> FieldStatus.NO_CANONICAL_VALUE;
            case UNCHANGED_SINCE_PREVIOUS_STATE -> FieldStatus.UNCHANGED_SINCE_PREVIOUS_STATE;
        };
    }

    private static SkipReport skipReportOf(SkipDecision decision, JsonNode document, String selection) {
        List<SkipReport.RuleReport> rules = new ArrayList<>();
        for (SkipDecision.RuleVerdict verdict : decision.verdicts()) {
            rules.add(new SkipReport.RuleReport(
                    verdict.rule(), verdict.verdict(),
                    verdict.incident() == null
                            ? null
                            : verdict.incident().code() + ": " + verdict.incident().detail(),
                    DocumentPointers.skipRule(document, selection, verdict.rule()).orElse(null)));
        }
        return new SkipReport(decision.suppressed(), rules);
    }

    private List<LinkReport> linkReportsOf(
            DryRunRequest request, SideLabel side, CanonComputation current) {

        if (current.links().isEmpty()) {
            return List.of();
        }
        List<LinkReport> reports = new ArrayList<>();
        for (LinkResolver.ResolvedTarget target
                : links.resolve(request.flowId(), side, current.links())) {
            reports.add(new LinkReport(target.canonField(), target.externalId(),
                    statusOf(target.verdict()), target.counterpart(), target.selections()));
        }
        return List.copyOf(reports);
    }

    private static LinkStatus statusOf(LinkResolver.TargetVerdict verdict) {
        return switch (verdict) {
            case RESOLVED -> LinkStatus.RESOLVED;
            case AWAITING_COUNTERPART -> LinkStatus.AWAITING_COUNTERPART;
            case AWAITING_SUPPRESSED_COUNTERPART -> LinkStatus.AWAITING_SUPPRESSED_COUNTERPART;
            case PAIRED_BY_ANOTHER_FLOW -> LinkStatus.PAIRED_BY_ANOTHER_FLOW;
            case AMBIGUOUS -> LinkStatus.MATCH_AMBIGUOUS;
        };
    }
}
