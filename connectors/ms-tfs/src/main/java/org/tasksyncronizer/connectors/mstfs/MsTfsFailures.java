package org.tasksyncronizer.connectors.mstfs;

import org.tasksyncronizer.core.connector.ConnectorException;
import org.tasksyncronizer.core.connector.CredentialRefusedException;
import org.tasksyncronizer.core.connector.TransientConnectorException;

import java.io.IOException;
import java.util.List;
import java.util.Locale;

/**
 * Which failures a retry could plausibly fix, and which it could not (D19, D35,
 * D-T13).
 *
 * <p><b>Classification is on the error type the server named and on the cause,
 * never on an HTTP status</b> — the client library does not keep one.
 * {@code AzDException}'s constructors take strings only: what reaches this
 * class is the {@code typeKey} TFS put in the error body, its message, or the
 * message of whatever transport exception the request died on. That makes this
 * the code in the module that breaks quietly — an unrecognized error type goes
 * down the wrong branch and nobody notices until a validation failure is being
 * retried forever. Two things follow, and both are deliberate:
 *
 * <ul>
 *   <li>every branch is covered by a test carrying a real error body
 *       ({@code MsTfsFailureTest}), and</li>
 *   <li><b>the unrecognized default is non-transient.</b> Retrying something
 *       that will not get better costs the rate budget and reports nothing;
 *       reporting something a retry would have fixed costs one operator
 *       glance.</li>
 * </ul>
 *
 * <p>A work item that is simply <em>absent</em> is not a failure at all: it is
 * an empty {@code get} and a quiet {@code delete} (D4, TFS-7, TFS-13).
 */
final class MsTfsFailures {

    /**
     * Error types TFS uses for its own unavailability and throttling — matched
     * as substrings of the {@code typeKey}, since the family is spelled
     * {@code Vss…Exception} in some places and bare in others.
     */
    private static final List<String> TRANSIENT_MARKERS = List.of(
            "serviceunavailable",
            "requestthrottled",
            "toomanyrequests",
            "temporarilyunavailable",
            "servertoobusy",
            "databaseconnectionexception",
            "sqlexception");

    /**
     * Error types that mean "no such work item". Matched by TFS's own error
     * code as well as by the type name, because the two travel together and
     * either alone is a narrower net than the situation deserves.
     *
     * <p><b>Narrow on purpose, and it has already been too wide once.</b> This
     * list used to carry {@code tf400813}, which is not an absence at all: it is
     * what the server answers to a request it read as <em>unauthenticated</em>,
     * and it answers it to every request whatever was asked for. With it here, a
     * deployment whose secret had been truncated read the whole collection as
     * having vanished — {@code get} empty on every work item, no exception, no
     * retry spent, nothing in any report (D-T17, TFS-15.5).
     *
     * <p>Two refusals this list must therefore keep out, both observed: access
     * to the collection refused (above), and a refusal naming a <b>team
     * project</b> that no longer exists. The second shares its status code with
     * "no such work item" and differs only in the error type TFS named — and the
     * work item it refuses still comes back in every listing and hydrates in
     * every batch read (TFS-21).
     */
    private static final List<String> ABSENCE_MARKERS = List.of(
            "resourcenotfoundexception",
            "tf401232");

    /**
     * Error types the server answers a request it did not accept as
     * authenticated with.
     *
     * <p>Matched from <b>how the server read the request</b> rather than from
     * what went wrong with the credential, because those are different
     * situations with different answers. A token of the right shape that the
     * server parsed and rejected — expired, revoked — comes back with an
     * <em>empty</em> body naming nothing at all, and reaches the unrecognized
     * default, which is already non-transient. What lands here is the other
     * case: a secret truncated or mangled on its way out of a store, or an
     * authentication header that never arrived. The server answers that in one
     * of two bodies depending on what the request asked for — its ordinary JSON
     * error envelope, or a 20 KB HTML sign-in page carrying the same code — and
     * both are in the recorded set.
     */
    private static final List<String> UNAUTHENTICATED_MARKERS = List.of(
            "tf400813",
            "unauthorizedrequestexception",
            "resource not available for anonymous access",
            // The client library's own name for a 401. It answers a 401 by
            // building this and discarding the server's body, so on that status
            // the codes above never arrive — matching its name is what makes the
            // ordinary case say what happened rather than fall to "unrecognized".
            // No collision with absence: TFS spells "no such work item"
            // WorkItemUnauthorizedAccess*Exception*, which does not contain this.
            "unauthorizedexception");

    /**
     * How much of a failure's own text a message this class builds carries.
     *
     * <p><b>A refusal is not always a sentence.</b> Behind a gateway that
     * answers an unauthenticated request with a sign-in page, the client
     * library builds its exception out of the body — the recorded one is 20 089
     * bytes of HTML — and carried whole it lands in the message D111 and D114
     * report on and in one log line per failing pair. On a batch of failing
     * pairs that is megabytes of markup where a sentence was intended; the
     * message already says what happened, and the body adds nothing to it.
     *
     * <p>Only the <em>message</em> is cut. Classification still reads the whole
     * text, or a marker sitting past the cut would stop being recognized —
     * which is the defect this class exists to have fixed, arrived at from the
     * other side.
     */
    private static final int DESCRIPTION_LIMIT = 512;

    private MsTfsFailures() {
    }

    /**
     * The failure to raise for {@code what}.
     *
     * @param cause whatever the library threw — an {@code AzDException} it
     *              built from the error body, or the transport exception the
     *              request died on before there was a body at all
     */
    static ConnectorException classify(String what, Throwable cause) {
        String text = lowered(cause);
        if (isTransient(cause, text)) {
            return new TransientConnectorException(what + " failed: " + summarize(cause), cause);
        }
        if (isUnauthenticated(cause, text)) {
            // Non-transient, and naming itself. A retry does not mend a
            // credential, and the place this has to be seen is an operator's
            // report rather than an attempt counter — so it says what happened
            // instead of arriving as one more unrecognized refusal.
            // Its own type since operator-console: the core reports it as an
            // incident about the flow's credential rather than about whatever
            // record happened to be in flight (OPS-3, CONN-21). A plain
            // ConnectorException here said the same thing in prose, which
            // nothing could branch on.
            return new CredentialRefusedException(
                    what + " failed: TFS refused the request as unauthenticated — its authentication was"
                            + " not accepted, or none reached the server. No work item is missing from"
                            + " the collection: " + summarize(cause), cause);
        }
        return new ConnectorException(what + " failed: " + summarize(cause), cause);
    }

    /**
     * Whether the server answered because it did not accept the request as
     * authenticated (TFS-15.5, CONN-21).
     *
     * <p>Kept separate from {@link #isAbsence} rather than folded into it, and
     * the separation is the whole point: this refusal arrives identically for a
     * work item that exists and one that does not, so reading it as "not there"
     * reports every record of the side as deleted.
     */
    static boolean isUnauthenticated(Throwable cause) {
        return isUnauthenticated(cause, lowered(cause));
    }

    private static boolean isUnauthenticated(Throwable cause, String text) {
        return !isTransient(cause, text) && UNAUTHENTICATED_MARKERS.stream().anyMatch(text::contains);
    }

    /**
     * Whether this failure is one TFS may recover from on its own.
     *
     * <p>A transport failure is judged by type rather than by text: a dropped
     * connection and a connect timeout both arrive as {@link IOException}
     * subclasses, and those are the one part of this classification that does
     * not depend on a string the server chose.
     */
    static boolean isTransient(Throwable cause) {
        return isTransient(cause, lowered(cause));
    }

    private static boolean isTransient(Throwable cause, String text) {
        for (Throwable current = cause; current != null; current = current.getCause()) {
            if (current instanceof IOException || current instanceof InterruptedException) {
                return true;
            }
        }
        String unspaced = text.replace(" ", "");
        return TRANSIENT_MARKERS.stream().anyMatch(unspaced::contains);
    }

    /**
     * Whether the failure says the work item is not there — the one outcome
     * that is not a failure: {@code get} answers empty and {@code delete}
     * finishes quietly, because a retried tick will do exactly that (D4).
     *
     * <p>Matched narrowly on purpose. A blanket "any refusal means gone" would
     * report a deletion that never happened, and the next reconciliation would
     * read that as a deletion on the other side of the flow (TFS-13.2).
     *
     * <p>A refusal to an unauthenticated request is ruled out ahead of the
     * markers rather than merely left out of them. Leaving it out is all that
     * was needed to be correct, and it was correct by one list entry: the next
     * edit widening the markers for some unrelated reason would have brought the
     * defect back with no test noticing (D-T17).
     */
    /**
     * Whether TFS refused a <b>creation</b> by its own rules, and so wrote
     * nothing (TFS-24, CONN-26).
     *
     * <p><b>Transcribed from the documentation, not observed</b>: the live run
     * only read (TFS-19). Matched on the error type TFS named — a rule of the
     * work item type ({@code RuleValidationException}, {@code TF401320}) or a
     * value it would not take ({@code …Invalid…}, {@code …Validation…}) — and
     * never on a failure without one, which may have happened after the
     * request was taken. Asked only of a failure already classified as neither
     * transient nor unauthenticated.
     */
    static boolean isCreationRefusal(Throwable cause) {
        String text = lowered(cause);
        return CREATION_REFUSAL_MARKERS.stream().anyMatch(text::contains);
    }

    /** Error types TFS answers a creation it did not take with (TFS-24). */
    private static final List<String> CREATION_REFUSAL_MARKERS = List.of(
            "rulevalidationexception",
            "tf401320",
            "validationexception",
            "invalidexception",
            "invalidargumentvalueexception");

    static boolean isAbsence(Throwable cause) {
        String text = lowered(cause);
        if (isTransient(cause, text) || isUnauthenticated(cause, text)) {
            return false;
        }
        return ABSENCE_MARKERS.stream().anyMatch(text::contains);
    }

    /**
     * The failure's whole text, folded once for matching.
     *
     * <p>Built once per entry point rather than per predicate: each of the
     * three used to rebuild it, and {@code isAbsence} calling the other two
     * rebuilt it three times over a body that can be 20 KB.
     */
    private static String lowered(Throwable cause) {
        return describe(cause).toLowerCase(Locale.ROOT);
    }

    /**
     * What the failure said, TFS's own explanation included — that is what
     * names the field a mapping got wrong, and during a revision replay it is
     * the only report an operator gets of why the history stopped where it did
     * (D111, D114, TFS-15.2).
     *
     * <p>Never the credential: the library's own 401 message names the request
     * URI, and no message this connector builds carries the token (D90).
     */
    /**
     * {@link #describe} for a message a human reads, cut at
     * {@link #DESCRIPTION_LIMIT} and saying by how much.
     */
    static String summarize(Throwable cause) {
        String description = describe(cause);
        if (description.length() <= DESCRIPTION_LIMIT) {
            return description;
        }
        return description.substring(0, DESCRIPTION_LIMIT)
                + "… [" + (description.length() - DESCRIPTION_LIMIT) + " more characters, elided]";
    }

    static String describe(Throwable cause) {
        StringBuilder description = new StringBuilder();
        for (Throwable current = cause; current != null; current = current.getCause()) {
            String message = current.getMessage();
            if (message != null && !message.isBlank() && description.indexOf(message) < 0) {
                if (description.length() > 0) {
                    description.append("; ");
                }
                description.append(message);
            }
            if (current.getCause() == current) {
                break;
            }
        }
        return description.length() == 0 ? cause.getClass().getSimpleName() : description.toString();
    }
}
