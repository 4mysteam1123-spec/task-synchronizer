package org.tasksyncronizer.core.comments;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.connector.CommentTextFormat;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The one place a comment's text crosses between the two formats the contract
 * knows (CMT-6).
 *
 * <p>In the core rather than in a connector, because a connector translates
 * nothing (D104) and because two connectors translating would be two answers to
 * one question — the one that got edited being whichever the next author
 * happened to open.
 */
class CommentTextTest {

    @Test
    @DisplayName("CMT-6: the same format is not a translation")
    void aTextStaysItselfWhenBothSidesAgree() {
        assertThat(CommentText.translate("a<b & c", CommentTextFormat.PLAIN, CommentTextFormat.PLAIN))
                .isEqualTo("a<b & c");
        assertThat(CommentText.translate("<p>one</p>", CommentTextFormat.HTML, CommentTextFormat.HTML))
                .isEqualTo("<p>one</p>");
    }

    /**
     * The measured case, and the reason escaping is a matter of losing text
     * rather than of tidiness: TFS reads what it is given as markup and drops
     * everything from the first unescaped {@code <}, answering {@code 200}
     * (CMT-6.4).
     */
    @Test
    @DisplayName("CMT-6.4: plain text going into an HTML system keeps every character")
    void plainTextIsEscapedOnItsWayIntoAnHtmlSystem() {
        String written = CommentText.translate("a<b & c", CommentTextFormat.PLAIN, CommentTextFormat.HTML);

        assertThat(written).doesNotContain("a<b");
        assertThat(CommentText.translate(written, CommentTextFormat.HTML, CommentTextFormat.PLAIN))
                .isEqualTo("a<b & c");
    }

    @Test
    @DisplayName("CMT-6.4: a line break survives as one")
    void lineBreaksBecomeMarkupAndComeBack() {
        String written = CommentText.translate("first\nsecond", CommentTextFormat.PLAIN, CommentTextFormat.HTML);

        assertThat(written).contains("<br>");
        assertThat(CommentText.translate(written, CommentTextFormat.HTML, CommentTextFormat.PLAIN))
                .isEqualTo("first\nsecond");
    }

    @Test
    @DisplayName("CMT-6.3: no tag reaches a plain-text system, and paragraphs become line breaks")
    void htmlBecomesPlainTextWithItsStructureAsLineBreaks() {
        String plain = CommentText.translate(
                "<p>first paragraph</p><p>second<br>line</p>",
                CommentTextFormat.HTML, CommentTextFormat.PLAIN);

        assertThat(plain).doesNotContain("<").doesNotContain(">");
        assertThat(plain).isEqualTo("first paragraph\n\nsecond\nline");
    }

    /**
     * In {@code <pre>} the line breaks and the indents are what somebody wrote —
     * a stack trace, a snippet of code — and not formatting of the markup. A
     * reading that collapsed them delivers the whole block as one line, and
     * nothing afterwards says so: the reservation check normalizes whitespace
     * anyway, so only the copy is damaged.
     */
    @Test
    @DisplayName("CMT-6.5: preformatted text keeps its line breaks and its indents")
    void preformattedTextKeepsItsWhitespace() {
        assertThat(CommentText.translate(
                "<p>the trace:</p><pre>at one\n  at two\n    at three</pre><p>after it</p>",
                CommentTextFormat.HTML, CommentTextFormat.PLAIN))
                .isEqualTo("the trace:\n\nat one\n  at two\n    at three\nafter it");
    }

    @Test
    @DisplayName("CMT-6.5: code inside a pre block keeps its layout, blank lines and the first indent included")
    void codeInsidePreKeepsItsLayout() {
        assertThat(CommentText.translate(
                "<pre><code>    int x = 1;\n\n\n    int y = 2;</code></pre>",
                CommentTextFormat.HTML, CommentTextFormat.PLAIN))
                .isEqualTo("    int x = 1;\n\n\n    int y = 2;");
    }

    @Test
    @DisplayName("CMT-6.5: outside a pre block the markup's own whitespace is still not the comment's")
    void markupWhitespaceOutsidePreIsStillCollapsed() {
        assertThat(CommentText.translate(
                "<div>\n  <p>\n    first\n  </p>\n  <p>second</p>\n</div>",
                CommentTextFormat.HTML, CommentTextFormat.PLAIN))
                .isEqualTo("first\n\nsecond");
    }

    @Test
    @DisplayName("CMT-6.3: an entity is decoded rather than carried as its escape")
    void entitiesAreDecoded() {
        assertThat(CommentText.translate("a &lt;tag&gt; &amp; more",
                CommentTextFormat.HTML, CommentTextFormat.PLAIN))
                .isEqualTo("a <tag> & more");
    }

    /**
     * A link's address is the half a plain-text reader cannot recover: dropped,
     * the comment says «see the ticket» and names none.
     */
    @Test
    @DisplayName("CMT-6.3: a link arrives as its text and its address")
    void aLinkKeepsItsAddress() {
        assertThat(CommentText.translate(
                "see <a href=\"https://example.test/a\">the ticket</a> please",
                CommentTextFormat.HTML, CommentTextFormat.PLAIN))
                .isEqualTo("see the ticket (https://example.test/a) please");
    }

    @Test
    @DisplayName("CMT-6.3: a link whose text is its address is not said twice")
    void aBareLinkIsNotRepeated() {
        assertThat(CommentText.translate(
                "<a href=\"https://example.test/a\">https://example.test/a</a>",
                CommentTextFormat.HTML, CommentTextFormat.PLAIN))
                .isEqualTo("https://example.test/a");
    }

    /**
     * What the reservation check compares (CMT-9): the plain view with runs of
     * whitespace collapsed.
     *
     * <p>Not a deduplication and not an identity — it is one text, against one
     * reservation, inside one window. What it has to survive is the receiving
     * system's own re-rendering: a text sent as plain and read back as HTML
     * comes with tags, a line break becomes {@code <br>}, and an indent becomes
     * nothing at all.
     */
    @Test
    @DisplayName("CMT-9: the form the reservation is checked against ignores how the system re-rendered it")
    void theComparableFormIsWhitespaceInsensitive() {
        String sent = "first line\nsecond line";
        String asTheSystemHoldsIt = "<p>first line<br>  second   line</p>";

        assertThat(CommentText.comparable(asTheSystemHoldsIt, CommentTextFormat.HTML))
                .isEqualTo(CommentText.comparable(sent, CommentTextFormat.PLAIN));
    }

    @Test
    @DisplayName("CMT-9: two different texts do not compare equal")
    void theComparableFormStillTellsTwoTextsApart() {
        assertThat(CommentText.comparable("first line", CommentTextFormat.PLAIN))
                .isNotEqualTo(CommentText.comparable("second line", CommentTextFormat.PLAIN));
    }
}
