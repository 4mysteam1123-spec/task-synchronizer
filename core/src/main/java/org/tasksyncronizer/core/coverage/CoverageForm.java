package org.tasksyncronizer.core.coverage;

/**
 * The forms a row of a pass's accumulation takes (COV-5, COV-7, COV-9).
 *
 * <p>Two of them and a third that is neither. A <b>value</b> — an enum value, a
 * user identifier, a cross-flow key — is accumulated at the address it was
 * offered under, with the number of records it was met on and one of them as an
 * example. A <b>document site</b> is accumulated by JSON Pointer, because what
 * a conditional mapping entry or a skip rule covers is not expressible as a
 * value. And an <b>absence</b> is a counter of its own at a value's address: a
 * field empty on almost the whole selection almost always means a declared read
 * of the wrong native field, and nothing else in this platform catches that.
 *
 * <p>Closed, and mirrored by a {@code check} constraint on the column (V32): a
 * form the reader does not know is a row nothing would ever render.
 */
public enum CoverageForm {

    /** A value offered to a canonical field's correspondences (D45, D136). */
    ENUM_VALUE,

    /** An identifier offered to the user identity registry (D26, F10). */
    USER_IDENTIFIER,

    /** A key offered to another flow's snapshot (D92, D94). */
    LOOKUP_KEY,

    /** Records in which the address carried no value at all (COV-7). */
    FIELD_ABSENT,

    /** How often a place in the document fired; zero is a fact too (COV-9). */
    DOCUMENT_SITE
}
