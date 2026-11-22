package org.tasksyncronizer.core.comments;

import org.tasksyncronizer.core.connector.CommentTextFormat;
import org.tasksyncronizer.core.connector.ExternalComment;

import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Objects;

/**
 * The line a copy begins with under {@code attribution: header} (CMT-5).
 *
 * <p>Exactly {@code {author}, {dd.MM.yyyy HH:mm} ({zone}), {connector}:} — the
 * author as the <b>source</b> system labels them, verbatim and never resolved
 * through the identity registry; the time in the deployment's zone, with the
 * zone named so nobody has to guess what clock it was read off; and the source
 * side's connector, as the flow's own document names it.
 *
 * <p>Rendered once, when the copy is written, and never rewritten. It is text
 * for a person and nothing else: nothing reads it back, so a copy's header is
 * never what recognizes a copy — the carrier's {@code origin_id} does that
 * (CMT-2).
 */
final class AttributionHeader {

    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm");

    /**
     * What stands in for a value the source system did not give. A dash rather
     * than an omission, so the line keeps its shape and a reader can see that
     * something is missing rather than wonder whether the format changed.
     */
    private static final String ABSENT = "—";

    private AttributionHeader() {
    }

    /**
     * {@code text} — already in the receiving side's format — with the header
     * in front of it, in that same format.
     */
    static String prepend(
            String text,
            CommentTextFormat format,
            ExternalComment original,
            String sourceConnector,
            ZoneId zone) {

        Objects.requireNonNull(text, "text");
        Objects.requireNonNull(format, "format");
        String line = line(original, sourceConnector, zone);
        return switch (format) {
            // A blank line, so the header reads as a header and the author's
            // first line does not run on from it.
            case PLAIN -> line + "\n\n" + text;
            // A paragraph of its own, and the author escaped as any text is:
            // a login carrying `<` would otherwise truncate the whole comment
            // in a system that reads text as markup — the measured TFS defect.
            case HTML -> "<p>" + CommentText.translate(line, CommentTextFormat.PLAIN, CommentTextFormat.HTML)
                    + "</p>" + text;
        };
    }

    private static String line(ExternalComment original, String sourceConnector, ZoneId zone) {
        String author = original.authorLabel() == null || original.authorLabel().isBlank()
                ? ABSENT : original.authorLabel();
        String when = original.createdAt() == null
                ? ABSENT : STAMP.format(original.createdAt().atZone(zone));
        return author + ", " + when + " (" + zone.getId() + "), " + sourceConnector + ":";
    }
}
