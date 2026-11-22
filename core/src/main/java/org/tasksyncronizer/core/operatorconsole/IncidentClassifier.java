package org.tasksyncronizer.core.operatorconsole;

import java.util.Optional;
import java.util.Set;

/**
 * The one machine-readable vocabulary of causes the platform has (D70, OPS-5).
 *
 * <p>It arrives whole, including codes nothing raises today. A truncated
 * enumeration would leave {@code v_incidents_by_cause} structurally incomplete
 * for as long as the subset was truncated — precisely what centralizing a
 * vocabulary is for — and the column constraint costs one migration rather than
 * any work.
 *
 * <p>A capability that meets a genuinely new kind of failure adds its code
 * <em>here</em>, and does not start a dictionary of its own.
 */
public enum IncidentClassifier {

    /** A person named by a record has no identity in the registry (D26). */
    USER_NOT_MAPPED(DetailField.IDENTIFIER, DetailField.CANON_FIELD, DetailField.NATIVE_FIELD),

    /**
     * The external system refused a write, naming a field it does not have.
     *
     * <p>Redefined by this capability. It used to be raised by schema
     * discovery, which was removed (`drop-schema-discovery`) — and with it the
     * platform's only way to learn of a nonexistent field before writing to
     * one. The refusal on the write is now the only way this is ever found out,
     * which is also why it must not be read as transient and retried for ever.
     */
    FIELD_MISSING(DetailField.NATIVE_FIELD, DetailField.CANON_FIELD,
            DetailField.STATUS_CODE, DetailField.ERROR_TYPE),

    /**
     * A value no correspondence of the canonical field carries — neither the
     * side's inline section nor the connector pair's dictionary (D45 as
     * rewritten, D136).
     *
     * <p>It admitted {@code enumTable} until named tables were withdrawn
     * (`enum-dictionary`). The key went with the mechanism rather than being
     * left empty: a detail is hashed into the fingerprint the threshold groups
     * by, so a key nothing fills is a key the next raiser puts something else
     * under, and this vocabulary is closed exactly to prevent that. The address
     * is now the canonical field code, which {@code canonField} already carries.
     */
    VALUE_NOT_MAPPED(DetailField.VALUE, DetailField.CANON_FIELD, DetailField.NATIVE_FIELD),

    /**
     * A deletion the receiving system offers no way to perform (D14).
     *
     * <p>It stopped being a code without a raiser when {@code deletions}
     * shipped: the transfer consults
     * {@link org.tasksyncronizer.core.connector.ConnectorCapabilities#supportsDeletion()}
     * <em>before</em> it writes and files this rather than discovering the
     * limitation from a refusal (DEL-11.3). The pair stays {@code SYNCED} — the
     * record on the surviving side is alive, and a tombstone means it is gone
     * from both.
     */
    DELETE_NOT_SUPPORTED(),

    /**
     * Added by {@code deletions}. Reconciliation confirmed a record deleted on
     * one side, and the deletion is not carried because the opposite side
     * disputes it: either it has moved away from the snapshot, or the poll tick
     * observed it changed since the last successful reconciliation (DEL-7, D76).
     *
     * <p><b>The detail names why, in {@code errorType}, and neither the record
     * nor a canonical field</b> (DEL-7). Not a field, because a deletion is not
     * about one; not the record's number, because the detail is hashed whole
     * into the fingerprint the threshold groups by (OPS-4), and a number there
     * gave every pair a cause of its own — a hundred contested deletions never
     * reached a threshold. The reason is classified for the same reason:
     * {@code SurvivorMoved}, {@code SurvivorObservedChanged},
     * {@code NoMasterDeclared}, {@code RestoreNotEnabled},
     * {@code DirectionSuppressed}, {@code RecordReturned}. Not folding onto
     * {@link #BOTH_SIDES_DIVERGED}, which mechanically it could — an admitted
     * detail field is optional, and a row naming no field simply carries none.
     * The reason is the operator's work rather than the mechanics:
     * {@code v_incidents_by_cause} groups by cause, and one group holding both
     * "the two sides disagree about status" and "one side vanished" is two
     * different investigations under one threshold counting them together
     * (OPS-11).
     *
     * <p>It has no resolution action of its own, and will not until
     * {@code conflict-console} lands: an operator settles a contested deletion by
     * hand in the external system, after which the next pass finds both sides
     * gone — or declares {@code restore}, after which the D69 pull owes the
     * pair a re-read and the restore is performed (RST-2.4).
     */
    DELETE_CONTESTED(DetailField.ERROR_TYPE),

    /** A wait that outlived its flow's deferred-work TTL (D30). */
    DEPENDENCY_TIMEOUT(DetailField.IDENTIFIER, DetailField.CANON_FIELD),

    /**
     * An identifier that names more than one thing where exactly one was
     * required: a link target more than one pair claims (D121), or a directory
     * value more than one of that directory's records carries.
     */
    MATCH_AMBIGUOUS(DetailField.IDENTIFIER, DetailField.CANON_FIELD),

    /**
     * <b>Raised by nothing today.</b> Its only raiser — a match key that failed
     * to evaluate on a record — left with the keys themselves
     * (`identity-only-pairing`). The code stays in the vocabulary because D70
     * names it; the note stays because the next reader would otherwise take its
     * presence for a live channel.
     *
     * <p>Kept true by two guards rather than by this note alone:
     * {@link IncidentDetail#forDeclaredCode} refuses it as a fallback, and
     * {@code TransformErrorHasNoRaiserTest} walks the production sources — it
     * arrived here once as the default an unrecognized declared code fell to,
     * which no test of any single class would have caught.
     */
    TRANSFORM_ERROR(DetailField.CANON_FIELD),

    /** The integration account may not do what the flow asked. */
    PERMISSION_DENIED(DetailField.STATUS_CODE, DetailField.ERROR_TYPE),

    /** The external system's call budget is spent (D19). */
    RATE_LIMITED(DetailField.STATUS_CODE, DetailField.ERROR_TYPE),

    /**
     * A record was re-created under a new number on the side where it was gone
     * (RST-9, D77, D152) — raised when the creation path records that number,
     * with the side and the reason ({@code MasterRestore} or
     * {@code RecordReturned}) and never the number itself: the numbers are in
     * the row's external-id columns and in the journal of former numbers, and in
     * the detail they would give every pair a fingerprint of its own (OPS-4,
     * OPS-28).
     *
     * <p>It reports something that happened rather than something refused, so
     * a pair going through does not close it — it would live one tick, the pass
     * being exactly what follows a restore — and it owes no re-read. An
     * operator's {@code RETRY_CAUSE} reads as "taken note of" and closes every
     * row of the cause by the tick's verdict (OPS-9, OPS-10).
     */
    ENTITY_RESTORED(DetailField.ERROR_TYPE),

    /**
     * The receiving system refused a write to one record, permanently, and the
     * connector could not name why (#90, APL-9.3).
     *
     * <p>The cause of last resort on the applying path, and the reason it
     * exists is that the alternative was not «a flow-level incident» — the
     * flow-level boundary catches only the refusals it can name — but no
     * incident at all: the tick failed every interval, the watermark stood
     * still, and one record held the whole flow for as long as it stood. The
     * detail names the refusal's <b>type</b> and never the system's wording,
     * which is about the record it refused and would give every pair a cause of
     * its own (RR-7.4); the wording is in the log line that files it.
     */
    WRITE_REFUSED(DetailField.ERROR_TYPE),

    /** A third-party write landed between a connector's read and its write (D108). */
    CONCURRENT_MODIFICATION(DetailField.IDENTIFIER),

    /**
     * A per-revision replay that cannot go on, in either direction (D114).
     *
     * <p><b>{@code canonField} is admitted for the stop that names one</b>, and
     * a replay stopped by a divergence raises one row per diverged field rather
     * than one row naming the set. The detail is hashed whole into the
     * fingerprint the threshold groups by (OPS-4), and the threshold counts
     * distinct pairs <em>within</em> a fingerprint (OPS-11) — so a set in the
     * detail gives every pair a cause of its own, and a mapping that does not
     * round-trip appears in {@code v_incidents_by_cause} as a hundred single-pair
     * causes instead of the one spike it is. {@code BOTH_SIDES_DIVERGED} states
     * the same rule from the other side; a stop that names no field simply
     * carries none.
     */
    REVISION_REPLAY_BLOCKED(DetailField.REVISION, DetailField.CANON_FIELD,
            DetailField.STATUS_CODE, DetailField.ERROR_TYPE),

    /**
     * Added by this capability. A pair was reserved, {@code create} was called,
     * and the counterpart's id was never recorded: the record may exist in the
     * target system under an id nothing here knows, and the contract offers no
     * way to ask which. It does not fold onto any existing code — a
     * {@code DEPENDENCY_TIMEOUT} speaks of a wait that expired, not of a
     * creation that may have happened.
     */
    CREATE_UNCONFIRMED(),

    /**
     * Added by {@code create-refusal}. The receiving system answered a
     * {@code create} with a refusal the connector <em>named</em> — it did not
     * take the request, and wrote nothing (CONN-26, D149). The pair is in
     * {@code ERROR} carrying the refused-creation mark, and a retry creates it
     * again (IL-21).
     *
     * <p>It does not fold onto {@link #CREATE_UNCONFIRMED}, and the two send an
     * operator in opposite directions: that one to look in the target system
     * for a record that may be there, this one to fix the reason there is
     * none. In one group of {@code v_incidents_by_cause} the threshold would
     * count both against one fingerprint (OPS-11).
     *
     * <p>The detail names the refusal's <b>type</b> and never its text
     * (RR-7.4): a connector words a refusal about the request it refused, and
     * the text would make every record a cause of its own.
     */
    CREATE_REFUSED(DetailField.ERROR_TYPE),

    /**
     * Added by this capability. A link's target is suppressed by a skip rule,
     * so the wait behind it has not expired — it will never end, until the rule
     * stops matching (D69, D106). Reported when the wait is recorded rather
     * than surfacing hours later as a TTL alert naming the waiting pair.
     */
    LINK_TARGET_SUPPRESSED(DetailField.IDENTIFIER, DetailField.CANON_FIELD),

    /**
     * A link target another flow of this deployment pairs, which this flow
     * never will (LINK-23).
     *
     * <p>Not a wait and not a defect of the identifier: the record is
     * synchronized, only by a different flow — so an operator has nowhere to go
     * and nothing to correct, and the way such a link travels is {@code
     * cross-flow-dependencies}' (F19, D95, XF-2). Filed rather than left silent
     * because the alternative is a link that never travels and never says so.
     */
    LINK_TARGET_IN_ANOTHER_FLOW(DetailField.IDENTIFIER, DetailField.CANON_FIELD),

    /** Re-evaluating a suppressed pair raised, and the sweep stepped over it (CD-5.4). */
    SKIP_REEVALUATION_FAILED(DetailField.EXCEPTION),

    /** A suppressed pair whose record the source no longer serves (CD-5.3). */
    SKIP_REEVALUATION_RECORD_ABSENT(),

    /** A suppressed pair whose selection the flow's document no longer carries (CD-5.3). */
    SKIP_REEVALUATION_SELECTION_ABSENT(DetailField.SELECTION),

    /**
     * Added by {@code change-application}. Both sides of a paired record moved
     * away from the pair's snapshot on the same field, and there is nothing to
     * choose between them: the tie-break is a declared master, which
     * {@code conflict-resolution} owns and which does not exist yet (APL-5).
     *
     * <p>Not folded onto {@link #CONCURRENT_MODIFICATION}. That one is about a
     * third-party write landing between a connector's read and its write
     * (D108) — two writes — and this one is about two people; the only thing
     * they share is the word "concurrent", and one code for both would lose
     * each of the two meanings.
     *
     * <p><b>One row per diverged field, and the detail names that one field.</b>
     * The detail is hashed into the fingerprint the threshold groups by, and the
     * threshold counts distinct pairs <em>within</em> a fingerprint (OPS-4,
     * OPS-11) — so a row naming the whole set gives every pair a cause of its
     * own and no threshold is ever reached. A row per field costs nothing in
     * that count, since one pair contributes one to each of its causes; it is
     * {@code DEPENDENCY_TIMEOUT}'s shape, and for the same reason.
     */
    BOTH_SIDES_DIVERGED(DetailField.CANON_FIELD, DetailField.ERROR_TYPE),

    /**
     * A mapping declares an attachment reference that carries nested content:
     * the bytes took the field channel, which the separate attachment channel
     * exists to prevent (D16, D17).
     *
     * <p>Not folded onto {@code TRANSFORM_ERROR}. That code is deliberately
     * without a raiser (see above), and giving it one here would erase the very
     * distinction the note is there to keep.
     */
    ATTACHMENT_CONTENT_INLINE(DetailField.CANON_FIELD, DetailField.NATIVE_FIELD),

    /**
     * An attachment is larger than the limit this deployment declared, so its
     * bytes are not spilled onto a node's disk (LINK-30.1, OPS-22).
     *
     * <p>Where an operator goes with it: the deployment's limit, or the author
     * of the record. The outcome is <b>fixed</b> — the file will not get
     * smaller and a retry will not carry it — which is why this is the one of
     * the three that closes the carrier's row rather than cutting the pair out
     * of the transfer: cutting the pair would stop the record's healthy
     * attachments too, over a file the limit is about and they are not. The row
     * comes back into work by itself once the current limit admits its observed
     * size (LINK-30.6).
     */
    ATTACHMENT_TOO_LARGE(DetailField.CANON_FIELD, DetailField.ERROR_TYPE),

    /**
     * A reference is there and the content behind it is not (LINK-30.2,
     * OPS-22).
     *
     * <p>Measured rather than supposed: sferaTasks accepts a {@code storageId}
     * it does not hold with {@code 200}, and the {@code 404} arrives only on
     * the download. Where an operator goes with it: the source system, where
     * the dangling reference is — the platform did not create it and may not
     * remove it. Told apart from an attachment detached between the intake and
     * the hashing by one addressed read of the record, which the transfer makes
     * on the refusal path only.
     */
    ATTACHMENT_CONTENT_MISSING(DetailField.CANON_FIELD, DetailField.ERROR_TYPE),

    /**
     * The receiving system refused to take the bytes, permanently (LINK-30.3,
     * OPS-22).
     *
     * <p>Where an operator goes with it: the integration account's rights, or
     * what the system can do at all. A system carrying no attachment channel
     * lands here too — which is what keeps the platform from needing a declared
     * flag for that (the retired LINK-18): the refusal costs one incident per
     * pair rather than a refusal on every tick.
     */
    ATTACHMENT_TRANSFER_REFUSED(DetailField.CANON_FIELD, DetailField.ERROR_TYPE),

    /**
     * A side refused, permanently, to say what comments a record has (CMT-10).
     *
     * <p>Where an operator goes with it: the integration account's rights, or
     * what that system's API carries at all — an Azure DevOps Server whose
     * ceiling is {@code 5.0} serves no comment resource with an identifier and
     * refuses every call (measured), so a flow that turns the transfer on
     * against one raises this on every pair.
     *
     * <p>No {@code canonField}: a comment is not a field, and the detail
     * carries the side and the refusal's <b>type</b> and nothing else — never
     * an identifier, a text, or what the system said, all three of which put
     * one cause per pair into the threshold's fingerprint (OPS-4, RR-7.4).
     */
    COMMENT_READ_REFUSED(DetailField.ERROR_TYPE),

    /**
     * The receiving side refused, permanently, to take a comment (CMT-10).
     *
     * <p>Where an operator goes with it: the integration account's rights, or
     * what the system can do at all. A system carrying no comment channel lands
     * here too — which is what keeps the platform from needing a declared flag
     * for that: the refusal costs one incident per pair rather than a refusal
     * on every tick.
     *
     * <p>There is a way out of a refusal about the <em>content</em> without a
     * new kind of decision: correct the original and retry — the new text
     * travels; delete it and retry — the row stops being untransferred
     * (CMT-8.3).
     */
    COMMENT_TRANSFER_REFUSED(DetailField.ERROR_TYPE),

    /**
     * A comment was sent and the platform does not know whether it arrived
     * (CMT-9).
     *
     * <p>The reservation was written, {@code addComment} did not answer, and
     * the check on the next tick found <b>zero</b> matches or <b>more than
     * one</b>. Neither is a state the platform may resolve on its own: writing
     * again after a timeout is the duplicate CMT-1.1 forbids, and choosing one
     * of two identical texts is choosing whose comment to adopt.
     *
     * <p>While it is open, the unknown comments of that pair-side do not
     * travel — otherwise the platform's own copy would go back as somebody
     * else's comment. An operator's {@code RETRY_CAUSE} is what repeats the
     * check, and a repeat that still finds nothing is their statement that the
     * copy is not there: the reservation is dropped and the copy written again.
     */
    COMMENT_UNCONFIRMED(DetailField.ERROR_TYPE),

    /**
     * A read the platform owed a pair by an operator's verdict was refused,
     * permanently, and the connector could not say why (OPS-27, D150, CD-23).
     *
     * <p>Where an operator goes with it: the record in the system the side
     * names — it could not be read, and nothing was written. Not folded onto
     * {@link #WRITE_REFUSED}, which sends them to the receiving system about a
     * write; and a refusal the connector <em>names</em> as a missing right is
     * {@link #PERMISSION_DENIED}, not this.
     *
     * <p>The detail carries the side and the refusal's <b>type</b> and never
     * what the system said: a refusal is worded about the request it refused,
     * and one outage would read as a hundred causes of one pair each (RR-7.4,
     * OPS-4). An ordinary pair cause: a pair going through closes it (OPS-9)
     * and a retry of it owes the read again (OPS-10).
     */
    REREAD_FAILED(DetailField.ERROR_TYPE);

    /**
     * The causes a pair going through says <b>nothing</b> about (LINK-33.1,
     * read from the other end).
     *
     * <p>{@link PairIncidentClosing} closes on one piece of evidence — the pair
     * reached a healthy state in this job's own execution — and that evidence is
     * about the pair's state machine. The attachment job moves no pair state, by
     * the third condition of ORCH-3, so nothing it reports is ever reflected
     * there; closed on a pair going through, a permanently refused attachment is
     * un-blocked by <em>somebody editing the record's description</em>, and the
     * next attachment tick downloads the whole file again and is refused again,
     * on every edit for ever. That is the opposite of what LINK-30.3 promises —
     * one incident per pair rather than a refusal every tick.
     *
     * <p>They are closed by the job that raised them, for that pair and that
     * cause, and by an operator's verdict; both are evidence, and a field change
     * carried elsewhere is not. A cause belonging to a future capability that
     * likewise moves no pair state belongs in this set.
     */
    private static final Set<IncidentClassifier> NOT_EVIDENCED_BY_A_PAIR_GOING_THROUGH = Set.of(
            ATTACHMENT_TOO_LARGE, ATTACHMENT_CONTENT_MISSING, ATTACHMENT_TRANSFER_REFUSED,
            // The comment job is the second that moves no pair state (CMT-8):
            // it reads a pair-side, writes the carrier's rows and nothing of
            // the state machine. Closed on a pair going through, a permanently
            // refused comment would be un-blocked by somebody editing the
            // record's description, and the next comment tick would read the
            // side and be refused again — on every edit, for ever, against a
            // promise of one incident per pair (CMT-10).
            COMMENT_READ_REFUSED, COMMENT_TRANSFER_REFUSED, COMMENT_UNCONFIRMED,
            // Not a refusal at all but a report that a restore happened (RST-9):
            // the pair going through is exactly what follows it, so closed that
            // way it would live one tick and be read by nobody. Being here also
            // puts it among the causes that owe no re-read — there is nothing
            // to carry out.
            ENTITY_RESTORED);

    /**
     * The pair causes a verdict closes outright, every row of the cause at once
     * — the one pair-level exception to "closed by the pair going through",
     * beside the flow-level incident that has no pair to go through (OPS-9.3).
     *
     * <p>{@link #ENTITY_RESTORED} alone: it reports something that happened, and
     * an operator's {@code RETRY_CAUSE} on it means "taken note of" (OPS-10,
     * RST-9.3). The pull does not offer it — an edit of the document is not
     * somebody reading about the new numbers.
     */
    private static final Set<IncidentClassifier> CLOSED_BY_A_VERDICT = Set.of(ENTITY_RESTORED);

    /**
     * The causes a retry cannot fix by construction (OPS-26).
     *
     * <p>One list, read by both places a verdict about a retry is reached — an
     * operator's decision being submitted, and D69's pull — because a list
     * written at one of them does not hold at the other. {@link #CREATE_UNCONFIRMED}
     * is the first: a second {@code create} after an unknown outcome may be a
     * duplicate (IL-8.2), and the way out of one is an operator's word about
     * the external system, which the platform has no form for yet.
     */
    private static final Set<IncidentClassifier> NOT_FIXED_BY_A_RETRY = Set.of(CREATE_UNCONFIRMED);

    /**
     * The causes whose retry has an executor of its own, so a verdict on them
     * owes no re-read (OPS-10, D150).
     *
     * <p>A refused creation is created again by the load's own pass (IL-21);
     * the attachment and comment jobs ask their question again themselves
     * (LINK-33, CMT-10). Every other pair cause waits for its record to pass
     * through the applying half — which a poll tick delivers only inside its
     * overlap window — and so is carried out by a re-read. That includes a
     * steady-state {@link #REVISION_REPLAY_BLOCKED}: the batch resumes when the
     * source record arrives again (RR-5), which is the same delivery.
     */
    private static final Set<IncidentClassifier> WITH_AN_EXECUTOR_OF_THEIR_OWN =
            java.util.stream.Stream.concat(
                            java.util.stream.Stream.of(CREATE_REFUSED),
                            NOT_EVIDENCED_BY_A_PAIR_GOING_THROUGH.stream())
                    .collect(java.util.stream.Collectors.toUnmodifiableSet());

    private final Set<DetailField> detailFields;

    IncidentClassifier(DetailField... detailFields) {
        this.detailFields = Set.of(detailFields);
    }

    /**
     * The codes a pair's own success may not close, as the column spells them.
     *
     * @see #NOT_EVIDENCED_BY_A_PAIR_GOING_THROUGH
     */
    static Set<String> notEvidencedByAPairGoingThrough() {
        return NOT_EVIDENCED_BY_A_PAIR_GOING_THROUGH.stream()
                .map(Enum::name)
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
    }

    /**
     * Whether a verdict on this cause is carried out by re-reading the pair's
     * record, rather than by an executor the cause has of its own (D150).
     *
     * @see #WITH_AN_EXECUTOR_OF_THEIR_OWN
     */
    public boolean carriedOutByAReread() {
        return !WITH_AN_EXECUTOR_OF_THEIR_OWN.contains(this);
    }

    /** Whether a verdict on this cause closes every row of it, rather than a pair going through (RST-9). */
    public boolean closedByAVerdict() {
        return CLOSED_BY_A_VERDICT.contains(this);
    }

    /**
     * The codes D69's pull does not offer: those a retry cannot fix (OPS-26)
     * and those only a person's reading closes (RST-9), as the column spells
     * them.
     */
    static Set<String> notOfferedByThePull() {
        return java.util.stream.Stream.concat(NOT_FIXED_BY_A_RETRY.stream(), CLOSED_BY_A_VERDICT.stream())
                .map(Enum::name)
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
    }

    /** Whether a {@code RETRY_CAUSE} can do anything about this cause (OPS-26). */
    public boolean retryable() {
        return !NOT_FIXED_BY_A_RETRY.contains(this);
    }

    /**
     * The codes a retry cannot fix, as the column spells them.
     *
     * @see #NOT_FIXED_BY_A_RETRY
     */
    static Set<String> notFixedByARetry() {
        return NOT_FIXED_BY_A_RETRY.stream()
                .map(Enum::name)
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
    }

    /**
     * What a cause detail of this classifier may carry, beyond the two fields
     * every classifier admits ({@link DetailField#SIDE} and
     * {@link DetailField#MESSAGE}).
     */
    Set<DetailField> detailFields() {
        return detailFields;
    }

    boolean admits(DetailField field) {
        return field.universal() || detailFields.contains(field);
    }

    /**
     * Whether a detail written under this classifier may carry {@code key}.
     *
     * <p>For a raiser assembling a detail out of values it may or may not have
     * — asking beforehand rather than being refused, which would turn a report
     * into a second failure.
     */
    public boolean admitsField(String key) {
        return DetailField.byKey(key).filter(this::admits).isPresent();
    }

    /**
     * The classifier this code names, or empty if the vocabulary has no such
     * code.
     *
     * <p>Empty is reachable from exactly one place: an {@code onUnmapped}
     * policy's declared {@code code}, which is text an operator wrote in a flow
     * document. Nothing constrains that key to this vocabulary — {@code
     * mappings-schema.json} asks only for a non-empty string — so a raiser must
     * assume an unrecognized answer rather than treat one as impossible, which
     * is what {@link IncidentDetail#forDeclaredCode} is for.
     */
    public static Optional<IncidentClassifier> of(String code) {
        for (IncidentClassifier classifier : values()) {
            if (classifier.name().equals(code)) {
                return Optional.of(classifier);
            }
        }
        return Optional.empty();
    }
}
