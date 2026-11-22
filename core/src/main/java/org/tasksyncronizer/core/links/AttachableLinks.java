package org.tasksyncronizer.core.links;

import java.util.Objects;

/**
 * One row the attachment phase can act on: the links an entity was created
 * without, and the record on the other side they are to be written to.
 *
 * <p>The counterpart id travels with the row rather than being looked up per
 * row. The query that finds these rows already joins {@code entity_pair} — it
 * filters on the pair's state — so reading the id column there costs nothing,
 * while a second point lookup costs one round trip per attachable entity, taken
 * while the flow's advisory lock is held (D34).
 *
 * @param rowId         the carrier row this came from, which is what closing
 *                      it names: a pair may owe links from its load and from a
 *                      later change at once, and closing by pair would close
 *                      both because one was written (LINK-24)
 * @param pending       what to write
 * @param counterpartId the record to write it to, or {@code null} while the
 *                      pair names none — a creation whose id was never
 *                      recorded, which this phase refuses to guess at
 */
public record AttachableLinks(java.util.UUID rowId, PendingLinks pending, String counterpartId) {

    public AttachableLinks {
        Objects.requireNonNull(rowId, "rowId");
        Objects.requireNonNull(pending, "pending");
    }
}
