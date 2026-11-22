package org.tasksyncronizer.core.flowconfig;

import org.jooq.DSLContext;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Which flow a document is being validated for, and in which unit of work,
 * where that is known (D11).
 *
 * <p><b>Why validation needs it at all.</b> Almost every rule a section states
 * is about the document in front of it, and for those this carries nothing they
 * need. One rule is not: a master may not be moved to the other side once the
 * flow has paired records (CR-10), which is a rule about a <em>change</em> — it
 * compares the document being saved against the one already stored, and that
 * comparison has no subject until somebody names the flow.
 *
 * <p><b>Not derived from the document, because nothing in a document names its
 * flow.</b> The envelope carries the two sides and the selections and nothing
 * else the core interprets; a flow identifier put inside it would be a second
 * place a flow is named, disagreeing with the row on the first copy-paste.
 *
 * <p><b>And the context travels with it, because a rule that reads a store
 * reads it on the caller's connection.</b> The save path validates
 * <em>inside</em> its own transaction (D11), so a rule reaching for the pooled
 * {@code DSLContext} would take a second connection while holding the first: at
 * as many concurrent saves as the pool is wide, every one of them waits for a
 * connection no one will release. It is also the weaker read — the stored
 * document a rule about a change is measured against is exactly the row that
 * transaction is about to replace. So the context is handed down, as every
 * writer on a job's path is handed one, and a rule about a change is never
 * asked without one.
 *
 * <p>{@link #unattached()} is a document nobody has attached to a flow yet —
 * the shape a caller with no flow in hand passes, and the one where a rule
 * about a change has no subject and no store to read. Every production caller
 * is attached: the save path, the surface's dry validation (FAPI-13) and
 * startup validation (FC-6) all know which flow they are about and which
 * context they are running on, and each is pinned by a test of its own rather
 * than by a grep, because what would go wrong if one stopped passing it is a
 * rule that silently stops firing.
 */
public record ValidatedFlow(Optional<Attached> attached) {

    private static final ValidatedFlow UNATTACHED = new ValidatedFlow(Optional.empty());

    /**
     * The flow a rule about a change is measured against, together with the
     * unit of work it is measured in.
     *
     * <p>One record rather than two optional members, so that "a flow is named"
     * and "there is a connection to read it on" cannot come apart: a rule
     * holding the first without the second has nothing it could do with it.
     */
    public record Attached(UUID id, DSLContext context) {

        public Attached {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(context, "context");
        }
    }

    public ValidatedFlow {
        Objects.requireNonNull(attached, "attached");
    }

    /**
     * @param context the caller's own unit of work — the save path's
     *                transaction, or the pool where the caller has no
     *                transaction of its own
     */
    public static ValidatedFlow of(UUID flowId, DSLContext context) {
        return new ValidatedFlow(Optional.of(new Attached(flowId, context)));
    }

    /** A document that belongs to no flow — a rule about a change has no subject. */
    public static ValidatedFlow unattached() {
        return UNATTACHED;
    }

}
