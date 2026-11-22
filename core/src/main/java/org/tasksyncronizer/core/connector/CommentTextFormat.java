package org.tasksyncronizer.core.connector;

/**
 * The markup a system stores a comment's text in (CMT-6).
 *
 * <p><b>A closed set, like {@link FieldKind}.</b> A connector declares the
 * format its system holds text in and translates nothing (D104); the core
 * translates between the two, in one place. A system storing markdown extends
 * this set in its own change — never by declaring the nearest of these two,
 * which would be a connector reporting text as something it is not and the
 * damage arriving as mangled text in somebody else's system rather than as a
 * refusal.
 *
 * <p>Both values are measured against a real system rather than chosen for
 * symmetry: sferaTasks stores the text verbatim and says nothing about its
 * markup, TFS stores and returns HTML, and the difference is not cosmetic —
 * plain text sent to TFS unescaped is read as markup and silently truncated at
 * the first {@code <}, answered {@code 200}.
 */
public enum CommentTextFormat {

    /** Text as written: no markup, and nothing in it is a tag. */
    PLAIN,

    /** An HTML fragment — what TFS serves and what it reads a written comment as. */
    HTML
}
