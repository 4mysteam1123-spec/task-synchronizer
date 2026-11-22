package org.tasksyncronizer.core.mapping;

import org.tasksyncronizer.core.connector.ExternalEntity;
import org.tasksyncronizer.core.connector.RevisionRef;

import java.util.List;
import java.util.Optional;

/**
 * The two reads a replay makes of the system that keeps the history (D83).
 *
 * <p>A port rather than a {@link org.tasksyncronizer.core.connector.Connector}:
 * a replay reads history and nothing else, and a component that took the whole
 * contract would be a component that could write. What it cannot do is what
 * makes {@link MappingComputer}'s promise checkable (IL-19.2).
 */
public interface RevisionSource {

    /**
     * @param sinceRevision the anchor a resumed replay continues after — a
     *                      connector that filters server-side answers with what
     *                      follows it, one that cannot answers with the whole
     *                      history, and the core truncates (D110)
     */
    List<RevisionRef> revisions(String entityId, Optional<String> sinceRevision);

    /** The entity as it stood at one revision. */
    ExternalEntity at(String entityId, String revision);
}
