package org.tasksyncronizer.core.comments;

/**
 * What becomes of a comment's author and time when it is copied (CMT-5).
 *
 * <p><b>No default, and the absence is the decision.</b> Both values lose
 * something — the first the cleanliness of the text, the second authorship —
 * and a platform that chose for a flow would be imposing one of those losses
 * silently on every integration. A document that turns the transfer on without
 * saying which is refused at save time.
 *
 * <p>The loss under {@link #NONE} is measured rather than feared: sferaTasks
 * ignores {@code author} and {@code createDate} in a request and stamps the
 * integration account and «now», and the TFS comment resource takes neither
 * field at all. There is no third value in which the copy keeps its author.
 */
public enum CommentAttribution {

    /**
     * The copy's text begins with a line naming the author as the source
     * system labels them, the time, and the source connector.
     *
     * <p>Rendered <b>once</b>, when the copy is written, and never rewritten: a
     * deployment that changes its time zone changes what future copies say and
     * nothing about the ones that stand.
     */
    HEADER,

    /**
     * The copy carries the original's text and nothing else — a declared loss.
     *
     * <p>For a flow whose author is known anyway: a one-way transfer into an
     * archive, a pair of systems one team writes in.
     */
    NONE;

    /** The spelling the configuration document uses. */
    public String configured() {
        return name().toLowerCase(java.util.Locale.ROOT);
    }

    static CommentAttribution ofConfigured(String declared) {
        for (CommentAttribution value : values()) {
            if (value.configured().equals(declared)) {
                return value;
            }
        }
        return null;
    }
}
