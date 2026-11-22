package org.tasksyncronizer.core.connector;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * The {@code supportsPartialUpdate: false} path, written once (D108).
 *
 * <p>Some external APIs only accept a whole-resource write. D99 still holds for
 * everything it can — the core still sends a patch, and the connector still
 * never invents a value — but the connector has to reconstitute the full
 * resource itself, which means reading it first. That read-to-write window is a
 * race: a third party writing inside it has its change overwritten.
 *
 * <p>This template makes the safe version the easy one:
 * <ol>
 *   <li>read the entity <em>and its version token</em>;</li>
 *   <li>merge the patch into what was read — from the patch alone, never from a
 *       second read;</li>
 *   <li>write the whole resource with the version as a precondition;</li>
 *   <li>surface a rejected precondition as
 *       {@link ConcurrentModificationIncident} — never retry over the top of it,
 *       which would do exactly the clobbering the precondition just prevented.</li>
 * </ol>
 *
 * <p>Where the external system offers no version token at all, steps 3 and 4
 * degrade to an ordinary write and the race is undetectable. That is a
 * documented limitation (requirements doc §12), declared through
 * {@link OptimisticConcurrency#NONE} so it can be reported rather than
 * discovered — see {@link ConnectorLimitations}.
 *
 * <p><b>A connector whose API supports partial writes must not use this.</b>
 * It declares {@code supportsPartialUpdate: true} and translates the patch
 * directly, with no read at all — the contract suite checks exactly that.
 */
public abstract class ReadModifyWriteUpdater {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /**
     * Fetches the entity and its concurrency token.
     *
     * @return empty if the external system no longer has it
     */
    protected abstract Optional<VersionedEntity> read(String id);

    /**
     * Writes the whole resource back.
     *
     * @param expectedVersion the token from {@link #read}, to be sent as the
     *                        write's precondition ({@code If-Match} or the
     *                        API's equivalent)
     * @throws ConcurrentModificationIncident if the external system rejects the
     *                                        precondition
     */
    protected abstract void write(String id, JsonNode wholeEntity, String expectedVersion);

    /**
     * Runs the guarded read-modify-write for one patch.
     *
     * @throws TargetMissingException         if the entity is gone — a
     *                                        different situation from a
     *                                        conflict, and one the deletion
     *                                        flow rather than an incident acts
     *                                        on (CONN-23, DEL-8)
     * @throws ConcurrentModificationIncident if a third party wrote inside the
     *                                        window and the external system
     *                                        noticed
     */
    public final void apply(String id, EntityPatch patch) {
        // The named refusal of CONN-23 and not a plain failure: the core turns
        // it into one addressed read of the pair in the same tick and reaches
        // its own verdict about a deletion from the answer (DEL-8). It says
        // "there is no target" and never "the target was deleted" — this
        // template cannot tell the two apart, and neither can the systems it
        // was written for.
        VersionedEntity current = read(id).orElseThrow(() -> new TargetMissingException(id,
                "Cannot update " + id + ": the external system no longer has it"));

        ObjectNode merged = current.nativePayload().deepCopy();
        for (CanonFieldChange change : patch.changes()) {
            // The address comes with the change, checked against the discovered
            // schema when the flow's document was saved (D11, CONN-10.3). This
            // template used to ask its implementor for it, which made every
            // connector responsible for a table nothing verified.
            String nativeName = change.nativeField();
            switch (change) {
                case CanonFieldChange.ResolvedValue value -> merged.set(nativeName, value.nativeValue());
                case CanonFieldChange.LinkSetChange links ->
                        merged.set(nativeName, mergeLinks(merged.get(nativeName), links));
            }
        }

        // Deliberately no retry loop. Re-reading and rewriting on conflict is
        // the intuitive next line and it is wrong: it re-applies this patch on
        // top of a change nobody has looked at, which is the silent overwrite
        // the precondition just stopped.
        write(id, merged, current.version());
    }

    /**
     * Applies {@code added}/{@code removed} to the link array that was read
     * (D117), addressed by the field's <em>native</em> name. The current state
     * comes from the read this path already had to do — never from an extra
     * call, which would widen the race window for no gain.
     */
    private static ArrayNode mergeLinks(JsonNode currentLinks, CanonFieldChange.LinkSetChange change) {
        List<JsonNode> retained = new ArrayList<>();
        if (currentLinks != null && currentLinks.isArray()) {
            currentLinks.forEach(element -> {
                if (!change.removed().contains(element)) {
                    retained.add(element);
                }
            });
        }
        change.added().forEach(added -> {
            if (!retained.contains(added)) {
                retained.add(added);
            }
        });

        ArrayNode result = MAPPER.createArrayNode();
        retained.forEach(result::add);
        return result;
    }
}
