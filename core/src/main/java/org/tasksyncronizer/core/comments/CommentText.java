package org.tasksyncronizer.core.comments;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.TextNode;
import org.jsoup.parser.Parser;
import org.tasksyncronizer.core.connector.CommentTextFormat;

import java.util.Objects;
import java.util.Set;

/**
 * The one place a comment's text crosses between {@code PLAIN} and
 * {@code HTML} (CMT-6).
 *
 * <p><b>In the core, and in one place.</b> A connector translates nothing
 * (D104) — it declares the markup its system stores text in and hands the text
 * over as it found it. Two connectors translating would be two answers to one
 * question, and the one that got fixed would be whichever the next author
 * happened to open; the damage of the other is not a failed build but mangled
 * text in somebody's comment feed.
 *
 * <p><b>Escaping is not tidiness.</b> Plain text written into TFS unescaped is
 * read as markup and everything from the first {@code <} is dropped — measured,
 * answered {@code 200}. So the translation into HTML escapes, and the
 * translation out of it decodes; a text that makes the round trip comes back
 * as itself.
 *
 * <p>A parser rather than regular expressions, for the same reason: what
 * arrives is a real system's stored markup, with attributes, entities and
 * nesting somebody's editor produced, and a pattern that is nearly right
 * produces text that is nearly right.
 */
public final class CommentText {

    /**
     * Elements after which a plain reading starts a new line.
     *
     * <p>A closed list rather than jsoup's own block/inline notion, because the
     * question here is narrower than CSS display: what a person reading the
     * result needs is the line structure the writer saw.
     */
    private static final Set<String> LINE_AFTER = Set.of(
            "div", "li", "tr", "h1", "h2", "h3", "h4", "h5", "h6", "pre", "table", "hr");

    /** Elements after which a plain reading leaves a blank line. */
    private static final Set<String> BLANK_LINE_AFTER = Set.of("p", "blockquote");

    private CommentText() {
    }

    /**
     * {@code text}, read as {@code from} and rendered as {@code to}.
     *
     * <p>Where the two formats agree the text is returned untouched — not
     * re-parsed and re-rendered, which would quietly rewrite a system's own
     * markup into jsoup's idea of it and make every comment differ from the one
     * that was written.
     */
    public static String translate(String text, CommentTextFormat from, CommentTextFormat to) {
        Objects.requireNonNull(text, "text");
        Objects.requireNonNull(from, "from");
        Objects.requireNonNull(to, "to");
        if (from == to) {
            return text;
        }
        return from == CommentTextFormat.HTML ? toPlain(text) : toHtml(text);
    }

    /**
     * The form one reservation is checked against (CMT-9): the plain reading
     * with every run of whitespace collapsed to one space and the ends trimmed.
     *
     * <p>Whitespace-insensitive because the receiving system re-renders what it
     * was given: a line break sent as {@code \n} comes back as {@code <br>},
     * an indent comes back as nothing, and a comparison that insisted on the
     * bytes would report the platform's own copy missing and write it a second
     * time.
     *
     * <p><b>Not a deduplication</b>, and it may not become one: it is one text,
     * against one reservation, inside one window. Two people legitimately write
     * «+1», and a comparison let loose over a whole record would make them one.
     */
    public static String comparable(String text, CommentTextFormat format) {
        Objects.requireNonNull(text, "text");
        Objects.requireNonNull(format, "format");
        String plain = format == CommentTextFormat.HTML ? toPlain(text) : text;
        return plain.replaceAll("\\s+", " ").trim();
    }

    /**
     * Plain text as an HTML fragment: everything escaped, and a line break as
     * {@code <br>}.
     */
    private static String toHtml(String text) {
        StringBuilder html = new StringBuilder(text.length() + 16);
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            switch (c) {
                case '&' -> html.append("&amp;");
                case '<' -> html.append("&lt;");
                case '>' -> html.append("&gt;");
                case '"' -> html.append("&quot;");
                case '\r' -> {
                    // A CRLF is one break, not two: counted twice it doubles
                    // every line of a comment written on Windows.
                    if (i + 1 < text.length() && text.charAt(i + 1) == '\n') {
                        i++;
                    }
                    html.append("<br>");
                }
                case '\n' -> html.append("<br>");
                default -> html.append(c);
            }
        }
        return html.toString();
    }

    /** An HTML fragment as text: no tag survives, and the line structure does. */
    private static String toPlain(String html) {
        Document document = Jsoup.parse(html, "", Parser.htmlParser());
        StringBuilder plain = new StringBuilder();
        append(document.body(), plain, false);
        // Trailing whitespace is nobody's, and a leading line break is a block
        // separator with nothing before it. Leading spaces are left alone: in
        // ordinary text none reach here (see `append`), and in a preformatted
        // block the first line's indent is as much the comment as any other.
        return plain.toString().stripTrailing().replaceFirst("^\n+", "");
    }

    /**
     * @param preformatted whether {@code node} sits inside an element whose
     *                     whitespace is content — {@code <pre>} above all
     */
    private static void append(Node node, StringBuilder into, boolean preformatted) {
        for (Node child : node.childNodes()) {
            if (child instanceof TextNode text) {
                if (preformatted) {
                    // In `<pre>` a line break and an indent are what somebody
                    // wrote — a stack trace, a snippet of code — and collapsed
                    // they deliver the whole block as one line, with nothing
                    // saying so: the reservation check normalizes whitespace
                    // anyway, so only the copy would be damaged.
                    into.append(text.getWholeText());
                    continue;
                }
                // `text()` rather than `getWholeText()` everywhere else: HTML
                // collapses whitespace when it is rendered, so the newlines and
                // indents a stored fragment carries are formatting of the markup
                // and not of the comment. Kept, they arrive as blank lines and
                // stray spaces nobody wrote.
                String collapsed = text.text();
                into.append(atLineStart(into) ? collapsed.stripLeading() : collapsed);
                continue;
            }
            if (!(child instanceof Element element)) {
                continue;
            }
            String tag = element.normalName();
            if ("br".equals(tag)) {
                // An explicit break is the writer's, so it is never merged with
                // its neighbours the way a block's separator is.
                into.append('\n');
                continue;
            }
            boolean inside = preformatted || element.tag().preserveWhitespace();
            if ("a".equals(tag)) {
                appendLink(element, into, inside);
                continue;
            }
            append(element, into, inside);
            if (BLANK_LINE_AFTER.contains(tag)) {
                endBlock(into, 2);
            } else if (LINE_AFTER.contains(tag)) {
                endBlock(into, 1);
            }
        }
    }

    /**
     * A link as its text and its address.
     *
     * <p>The address is the half a plain-text reader cannot recover: dropped,
     * the comment says «see the ticket» and names none. Said once where the
     * text already <em>is</em> the address, which is what a system that
     * auto-links a pasted URL produces.
     */
    private static void appendLink(Element link, StringBuilder into, boolean preformatted) {
        StringBuilder text = new StringBuilder();
        append(link, text, preformatted);
        String label = text.toString().trim();
        String href = link.attr("href").trim();
        if (href.isEmpty() || href.equals(label)) {
            into.append(label.isEmpty() ? href : label);
            return;
        }
        if (label.isEmpty()) {
            into.append(href);
            return;
        }
        into.append(label).append(" (").append(href).append(')');
    }

    /**
     * Ends a block with at least {@code lines} line breaks, adding none that
     * are already there.
     *
     * <p>«At least» rather than «append», because nesting ends several blocks
     * at once: a {@code <p>} inside a {@code <div>} closes both, and counted
     * separately a comment gains a blank line per level of markup every time
     * it crosses. Merging here, rather than cutting runs down afterwards, is
     * what leaves the runs a writer made — a {@code <pre>} holding blank lines,
     * three {@code <br>} in a row — exactly as they were.
     *
     * <p>Spaces standing before the break go: a line's trailing whitespace is
     * not visible to anybody who wrote or reads it.
     */
    private static void endBlock(StringBuilder into, int lines) {
        int end = into.length();
        while (end > 0 && (into.charAt(end - 1) == ' ' || into.charAt(end - 1) == '\t')) {
            end--;
        }
        into.setLength(end);
        if (end == 0) {
            return;
        }
        int present = 0;
        while (present < end && into.charAt(end - 1 - present) == '\n') {
            present++;
        }
        for (int i = present; i < lines; i++) {
            into.append('\n');
        }
    }

    /** Whether the next text written starts a line — where rendered HTML shows no leading space. */
    private static boolean atLineStart(StringBuilder into) {
        return into.isEmpty() || into.charAt(into.length() - 1) == '\n';
    }
}
