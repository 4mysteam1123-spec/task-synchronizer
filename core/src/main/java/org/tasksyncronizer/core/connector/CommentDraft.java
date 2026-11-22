package org.tasksyncronizer.core.connector;

import java.util.Objects;

/**
 * A comment to write, in the format the receiving side declared (CMT-6).
 *
 * <p><b>It carries no author and no time</b>, deliberately, because neither
 * system accepts one: sferaTasks ignores {@code author} and {@code createDate}
 * in the request and stamps the integration account and «now», and the TFS
 * comment resource takes neither field at all — both measured. Fields that
 * would be accepted and discarded are worse than absent ones: a connector
 * author would fill them and an analyst would believe them. What the platform
 * can say about authorship, it says inside the text, and only when the flow
 * declared it (CMT-5).
 *
 * @param text       the text to write, already in {@code textFormat} — the core
 *                   translated it if the two sides differ, and escaping is part
 *                   of that translation rather than tidiness: TFS reads an
 *                   unescaped {@code <} as markup and drops the rest, silently
 * @param textFormat the markup {@code text} is in, which is the receiving
 *                   side's own declared format
 */
public record CommentDraft(String text, CommentTextFormat textFormat) {

    public CommentDraft {
        Objects.requireNonNull(text, "text");
        Objects.requireNonNull(textFormat, "textFormat");
    }
}
