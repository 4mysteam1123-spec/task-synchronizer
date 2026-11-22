package org.tasksyncronizer.core.mapping;

import com.fasterxml.jackson.databind.JsonNode;
import org.tasksyncronizer.core.connector.Cardinality;
import org.tasksyncronizer.core.connector.FieldKind;

import java.time.Duration;
import java.util.Objects;

/**
 * What one side declares about one canonical field, independently of direction
 * (MAP-18, D100).
 *
 * <p>{@code kind}, a link's cardinality and merge strategy, the tail of a
 * cross-flow lookup, and the resolve settings a direction may override — every
 * one of them is a property of the field, not of reading or writing it.
 * Repeating them on each directional entry would be writing the same fact
 * several times and letting the copies drift: the due date of a TFS work item
 * lives in five native fields, and {@code "kind": "scalar"} restated ten times
 * is ten chances to disagree.
 *
 * <p>It is a property of the <em>side</em> rather than of the flow, though.
 * Side A may resolve {@code state} through a table it owns while side B keeps
 * the same canonical value as a plain string (MAP-3) — legitimate, and what
 * MAP-20 checks instead is that both sides put the value in the same place of
 * the canonical model.
 *
 * <p>Parsed once from a document whose schema and section check have already
 * established the shape, so any {@code IllegalArgumentException} out of here is
 * a fault of validation, not of the author.
 */
public record CanonFieldDeclaration(
        String canonField,
        FieldKind kind,
        UnmappedPolicy onUnmapped,
        Cardinality cardinality,
        MergeStrategy mergeStrategy,
        LookupSource lookupSource) {

    public CanonFieldDeclaration {
        Objects.requireNonNull(canonField, "canonField");
        Objects.requireNonNull(kind, "kind");
    }

    static CanonFieldDeclaration of(String canonField, JsonNode declaration) {
        Objects.requireNonNull(canonField, "canonField");
        Objects.requireNonNull(declaration, "declaration");
        FieldKind kind = FieldKind.of(declaration.path(MappingKeys.KIND).asText());
        return new CanonFieldDeclaration(
                canonField,
                kind,
                UnmappedPolicy.of(declaration.get(MappingKeys.ON_UNMAPPED), defaultIncidentCode(kind)),
                kind == FieldKind.LINK
                        ? Cardinality.of(declaration.path(MappingKeys.CARDINALITY).asText())
                        : null,
                kind == FieldKind.LINK
                        ? MergeStrategy.of(declaration.path(MappingKeys.MERGE_STRATEGY).asText(null))
                        : null,
                kind == FieldKind.CROSS_FLOW_LOOKUP ? lookupSource(declaration) : null);
    }

    /**
     * The canonical form this field takes in the canonical model — what MAP-20
     * requires the two sides to agree on.
     *
     * <p>Not the {@code kind}: {@code scalar}, {@code enum}, {@code user} and
     * {@code crossFlowLookup} all put one value into {@link
     * org.tasksyncronizer.core.canon.CanonEntity#fields()} and differ only in
     * how this side obtains it, which is the side's own business (MAP-3).
     */
    public CanonForm canonForm() {
        return switch (kind) {
            case LINK -> cardinality == Cardinality.MANY ? CanonForm.LINK_SET : CanonForm.LINK;
            case ATTACHMENT_REF -> CanonForm.ATTACHMENT_REF;
            case SCALAR, ENUM, USER, CROSS_FLOW_LOOKUP -> CanonForm.VALUE;
        };
    }

    /** Where a canonical field's value lives in the canonical model (D6, D7, D16). */
    public enum CanonForm {

        /** One value in the entity's {@code fields} (D6). */
        VALUE("a value in the canonical entity's fields"),

        /** One target in the entity's {@code links} (D7). */
        LINK("a single link"),

        /** A set of targets in the entity's {@code links} (D7, D107). */
        LINK_SET("a set of links"),

        /** A reference on the separate attachment channel (D16, D17). */
        ATTACHMENT_REF("an attachment reference");

        private final String described;

        CanonForm(String described) {
            this.described = described;
        }

        @Override
        public String toString() {
            return described;
        }
    }

    private static String defaultIncidentCode(FieldKind kind) {
        return kind == FieldKind.USER ? "USER_NOT_MAPPED" : "VALUE_NOT_MAPPED";
    }

    private static LookupSource lookupSource(JsonNode declaration) {
        JsonNode interval = declaration.get(MappingKeys.RECALC_INTERVAL);
        return new LookupSource(
                declaration.path(MappingKeys.SOURCE_FLOW).asText(),
                declaration.path(MappingKeys.SOURCE_SELECTION).asText(),
                declaration.path(MappingKeys.SOURCE_PATH).asText(),
                MappingExpression.compile(declaration.path(MappingKeys.JOIN_BY).asText()),
                interval == null ? null : Duration.parse(interval.asText()));
    }
}
