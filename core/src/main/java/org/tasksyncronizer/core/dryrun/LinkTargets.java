package org.tasksyncronizer.core.dryrun;

import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.links.LinkResolver;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Where a dry run asks what a flow's pairs say about the records a link names.
 *
 * <p>A port rather than the resolver itself, for the reason {@code Connectors}
 * is one: what the dry run needs is an answer about this flow's pairs, while the
 * connection that answer is read over belongs to the deployment. It is a read
 * and takes no advisory lock — nothing here writes, so there is nothing for the
 * lock to order (DRY-1).
 *
 * <p>The answer is the resolver's own, per target, so that "waits" and "will
 * never resolve" are told apart here by the same rule that tells them apart in
 * the attachment phase (D-U3, DRY-7).
 */
@FunctionalInterface
public interface LinkTargets {

    /**
     * @param sourceSide the side the link values were read from; the targets are
     *                   that system's identifiers
     * @param links      each link field's targets, as the source system names
     *                   them
     */
    List<LinkResolver.ResolvedTarget> resolve(
            UUID flowId, SideLabel sourceSide, Map<String, List<String>> links);
}
