package org.tasksyncronizer.core.comments;

import org.tasksyncronizer.core.flowconfig.JsonSchemas;
import org.tasksyncronizer.core.flowconfig.SectionDescriptor;
import org.tasksyncronizer.core.flowconfig.SectionLevel;

import java.util.List;

/**
 * The part of a flow's configuration document this capability owns: that this
 * flow carries comments, and what becomes of their authorship (CMT-4).
 *
 * <p><b>Registered here rather than in {@code mapping-config}</b>, because a
 * section is registered by whoever <em>reads</em> it, next to the code that
 * reads it — a shared schema file is not extended with another capability's
 * settings.
 *
 * <p><b>Off unless declared</b>, the same form the transfer of attachments
 * (LINK-31) and of deletions (DEL-13) takes, and for a reason of its own on top
 * of theirs: turning this on over existing pairs transfers their whole history,
 * and over systems whose comments somebody already copied by hand it doubles
 * them — there is no identity by content to recognize a copy with.
 *
 * <p><b>The rule that {@code attribution} is required is JSON Schema's own</b>
 * — an {@code if}/{@code then} inside the section's schema — and not a
 * {@link org.tasksyncronizer.core.flowconfig.SectionCheck}: it reads nothing
 * outside this subtree, and a check would put a rule the schema can state
 * somewhere a reader of the schema would not find it.
 */
public final class CommentSections {

    /** The flow-level key this capability reserves. */
    public static final String COMMENTS_KEY = "comments";

    /** The declaration, per flow (CMT-4). */
    public static final SectionDescriptor COMMENTS = SectionDescriptor.of(
            COMMENTS_KEY,
            SectionLevel.FLOW,
            JsonSchemas.readResource("/comments/comments-schema.json"));

    /** For a deployment registering this capability's configuration. */
    public static List<SectionDescriptor> descriptors() {
        return List.of(COMMENTS);
    }

    private CommentSections() {
    }
}
