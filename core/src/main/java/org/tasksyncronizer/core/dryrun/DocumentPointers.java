package org.tasksyncronizer.core.dryrun;

import com.fasterxml.jackson.databind.JsonNode;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.mapping.MappedField;
import org.tasksyncronizer.core.mapping.MappingSections;

import java.util.Objects;
import java.util.Optional;

/**
 * Where in the submitted document a line of a dry run's answer came from
 * (DRY-4), as an RFC 6901 JSON Pointer.
 *
 * <p>Built from the position the computation returned, never by walking the
 * document again to re-decide which entry applies. A second decision is a
 * second answer, and it would point at the wrong line precisely on the records
 * where the first one surprised the author — which is the only case anybody
 * follows a pointer for.
 *
 * <p>Into the document that was <em>sent</em>: a dry run computes over the text
 * in the editor, and a pointer resolved against anything else would address a
 * different document than the one on screen.
 *
 * <p>Nothing here is a mark on the document. The pointer travels in the answer
 * so that a reader can navigate to a place; putting a marker there would be a
 * verdict about the document, which only the save path renders (D133, UI-5).
 */
public final class DocumentPointers {

    private static final String SELECTIONS = "selections";

    private DocumentPointers() {
    }

    /**
     * The entry that applied for one field in one direction.
     *
     * <p>A field's entries are written either as a list or as the single string
     * of MAP-18.6, and the two are addressed differently: the shortcut has no
     * index, and {@code /title/0} against it would address a character of the
     * string. The shape is read out of the document rather than assumed, which
     * is why this takes the document at all.
     *
     * @param entryPosition the position the selection returned, or {@link
     *                      MappedField#NO_ENTRY} for a field with no entry in
     *                      this direction
     * @return empty when the document has no such place — a pointer to a place
     * that is not there sends a reader to an arbitrary line, which is worse
     * than sending them nowhere
     */
    public static Optional<String> mappingEntry(
            JsonNode document,
            String selection,
            SideLabel side,
            MappingDirection direction,
            String canonField,
            int entryPosition) {

        Objects.requireNonNull(document, "document");
        Objects.requireNonNull(side, "side");
        Objects.requireNonNull(direction, "direction");
        if (entryPosition == MappedField.NO_ENTRY) {
            return Optional.empty();
        }
        JsonNode entries = document.path(SELECTIONS).path(selection)
                .path(MappingSections.MAPPINGS_KEY).path(side.name())
                .path(direction.section()).path(canonField);
        if (entries.isMissingNode()) {
            return Optional.empty();
        }
        String field = "/" + escaped(SELECTIONS) + "/" + escaped(selection)
                + "/" + escaped(MappingSections.MAPPINGS_KEY) + "/" + escaped(side.name())
                + "/" + escaped(direction.section()) + "/" + escaped(canonField);
        if (!entries.isArray()) {
            return Optional.of(field);
        }
        return entryPosition < entries.size()
                ? Optional.of(field + "/" + entryPosition)
                : Optional.empty();
    }

    /**
     * One rule of a selection's {@code skipRules}, by its position.
     *
     * <p>By position because a rule has no name in the document: it is declared
     * by a condition and an applicability, and giving it a name would mean
     * editing the section's schema — the work of the capability that owns the
     * section (DRY-6).
     */
    public static Optional<String> skipRule(JsonNode document, String selection, int rule) {
        Objects.requireNonNull(document, "document");
        JsonNode rules = document.path(SELECTIONS).path(selection)
                .path(MappingSections.SKIP_RULES_KEY);
        if (!rules.isArray() || rule < 0 || rule >= rules.size()) {
            return Optional.empty();
        }
        return Optional.of("/" + escaped(SELECTIONS) + "/" + escaped(selection)
                + "/" + escaped(MappingSections.SKIP_RULES_KEY) + "/" + rule);
    }

    /**
     * RFC 6901's two escapes. A selection is the flow's own label and a
     * canonical field name is the analyst's, so neither is constrained away
     * from the two characters that mean something here — and left unescaped,
     * a name carrying a slash addresses another place entirely.
     */
    private static String escaped(String segment) {
        return segment.replace("~", "~0").replace("/", "~1");
    }
}
