package org.tasksyncronizer.core.connector;

import java.util.Objects;

/**
 * The mapping facts patch computation needs about one canonical field: the
 * native field it is written to (D104), its {@code kind} (D100) and, for a
 * link, its cardinality (D107).
 *
 * <p>A deliberately thin projection of the flow's mapping entry rather than the
 * entry itself — mapping-config owns that document, and this capability should
 * not need to change every time the document grows a setting.
 *
 * <p>The list of specs also decides <em>which</em> fields are eligible at all:
 * a canonical field with no spec is not mapped for this flow, so a change to it
 * never reaches the external system.
 *
 * @param canonField  canonical field name
 * @param nativeField the native field this canonical field is written to on
 *                    this side, as the flow's configuration declares it. One
 *                    spec per canonical field per write, because the applicable
 *                    entry has already been selected for the record at hand
 *                    (MAP-19) — the selection happens above this class, which is
 *                    why it can still refuse two specs sharing a canonical name
 * @param kind        the field's mapping-config {@code kind}
 * @param cardinality meaningful for {@link FieldKind#LINK}; {@link
 *                    Cardinality#ONE} for everything else, which is what makes
 *                    non-link fields take the single-value shape
 */
public record PatchFieldSpec(
        String canonField, String nativeField, FieldKind kind, Cardinality cardinality) {

    public PatchFieldSpec {
        Objects.requireNonNull(canonField, "canonField");
        Objects.requireNonNull(nativeField, "nativeField");
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(cardinality, "cardinality");
        if (cardinality == Cardinality.MANY && kind != FieldKind.LINK) {
            throw new IllegalArgumentException(
                    "Only link fields have many cardinality (D107); '" + canonField + "' is " + kind);
        }
    }

    public static PatchFieldSpec scalar(String canonField, String nativeField) {
        return new PatchFieldSpec(canonField, nativeField, FieldKind.SCALAR, Cardinality.ONE);
    }

    public static PatchFieldSpec oneLink(String canonField, String nativeField) {
        return new PatchFieldSpec(canonField, nativeField, FieldKind.LINK, Cardinality.ONE);
    }

    public static PatchFieldSpec manyLink(String canonField, String nativeField) {
        return new PatchFieldSpec(canonField, nativeField, FieldKind.LINK, Cardinality.MANY);
    }

    /** Whether this field takes the structural {@code added}/{@code removed} shape (D117). */
    public boolean isManyLink() {
        return kind == FieldKind.LINK && cardinality == Cardinality.MANY;
    }
}
