package org.tasksyncronizer.core.mapping;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;

import static org.tasksyncronizer.core.flowconfig.FlowConfigEnvelope.SELECTIONS;

/**
 * What a stored configuration document says about {@code enum} fields, read
 * from outside the save path.
 *
 * <p>Here rather than in {@code enum-dictionary}, because the shape being read
 * is this capability's: {@code mappings.<selection>.<side>.enumMap} and
 * {@code .canonFields}. The dictionary's write path has to consult it — a value
 * may not be recorded for a code some document declares inline (MAP-3.9), and a
 * whole code may not be cleared while a document still takes its values from
 * here (ENM-8.2) — and a second reader of that shape would be a second thing to
 * keep in step with it.
 *
 * <p>Written against a document that may be anything: these are stored
 * documents read for a decision, not subtrees a schema has just accepted, so
 * every step is a {@code path} and an unexpected shape yields nothing rather
 * than throwing.
 */
public final class EnumDeclarations {

    private EnumDeclarations() {
    }

    /** The canonical field codes some side of some selection declares inline. */
    public static Set<String> declaredInline(JsonNode document) {
        return collect(document, MappingKeys.ENUM_MAP, null);
    }

    /**
     * The canonical field codes some side of some selection declares as
     * {@code kind: enum} — the fields that resolve through correspondences at
     * all, wherever those are written down.
     */
    public static Set<String> enumFields(JsonNode document) {
        return collect(document, MappingKeys.CANON_FIELDS, "enum");
    }

    private static Set<String> collect(JsonNode document, String subtree, String requiredKind) {
        Objects.requireNonNull(document, "document");
        Set<String> found = new LinkedHashSet<>();
        document.path(SELECTIONS).forEach(selection ->
                selection.path(MappingSections.MAPPINGS_KEY).forEach(side ->
                        side.path(subtree).properties().forEach(declared -> {
                            if (requiredKind == null
                                    || requiredKind.equals(
                                            declared.getValue().path(MappingKeys.KIND).asText())) {
                                found.add(declared.getKey());
                            }
                        })));
        return Set.copyOf(found);
    }
}
