package org.tasksyncronizer.core.coverage;

import org.tasksyncronizer.core.flowconfig.SideLabel;

import java.util.Objects;

/**
 * One row of what a pass accumulated — a value met, an absence counted, or a
 * place in the document that fired (COV-5, COV-7, COV-9).
 *
 * <p><b>No verdict.</b> Whether the value is covered is answered when the
 * report is read, against the dictionary and the registry as they stand then:
 * the dictionary a tick loads does not outlive that tick (ENM-9), so a verdict
 * accumulated over many pages would be several dictionaries' answers mixed
 * together with nothing to tell them apart — and a correction made to the
 * dictionary would need a whole new enumeration to be seen, which is the very
 * cycle this capability exists for (ENM-7).
 *
 * @param reversed whether the address was read in the write direction, where
 *                 the canonical value is the key and the native one the answer.
 *                 Derivable from the side a pass reads, and named anyway: an
 *                 expression that derives it reads as a tautology and is wrong
 *                 in silence — the reason {@code $mapEnum()} stopped taking a
 *                 direction flag at all (MAP-3)
 * @param detail   what else addresses the row: the match type for an identity,
 *                 {@code flow/selection/path} for a cross-flow key, empty
 *                 otherwise
 * @param records  how many <b>records</b> it was met on, never how many times:
 *                 a record naming one value twice is one record
 */
public record CoverageRow(
        CoverageForm form,
        SideLabel side,
        String canonField,
        boolean reversed,
        String detail,
        String nativeValue,
        String pointer,
        long records,
        String exampleExternalId) {

    /**
     * The longest accumulated value the store keeps, <b>in bytes</b>.
     *
     * <p>Not a requirement, and taken from a property of the store: the
     * accumulation is addressed by a btree key, and a btree key has a size —
     * which Postgres measures in bytes. Counted in characters, as it was, the
     * limit protected against nothing it was written for: five hundred and
     * twelve Cyrillic characters are a kilobyte.
     *
     * <p>An enum value half a kilobyte long is pathological, and the truncation
     * is named here rather than being a silent property of an index — two
     * values agreeing for their first half-kilobyte would otherwise become one
     * row and nothing would say so.
     */
    public static final int MAX_VALUE_BYTES = 512;

    public CoverageRow {
        Objects.requireNonNull(form, "form");
        Objects.requireNonNull(side, "side");
        canonField = canonField == null ? "" : canonField;
        detail = detail == null ? "" : detail;
        nativeValue = nativeValue == null ? "" : truncated(nativeValue);
        pointer = pointer == null ? "" : pointer;
        if (records < 0) {
            throw new IllegalArgumentException("a row met on a negative number of records is not a row");
        }
    }

    /** A value met at a canonical field's address on one side. */
    public static CoverageRow encounteredValue(
            CoverageForm form,
            SideLabel side,
            String canonField,
            boolean reversed,
            String detail,
            String nativeValue,
            long records,
            String exampleExternalId) {

        return new CoverageRow(form, side, canonField, reversed, detail, nativeValue, "",
                records, exampleExternalId);
    }

    /** Records in which the address carried no value at all (COV-7). */
    public static CoverageRow absence(
            SideLabel side, String canonField, boolean reversed, long records, String exampleExternalId) {
        return new CoverageRow(CoverageForm.FIELD_ABSENT, side, canonField, reversed, "", "", "",
                records, exampleExternalId);
    }

    /**
     * A place in the document and how often it fired (COV-9).
     *
     * <p>Seeded at zero when the pass begins, so that a conditional entry which
     * never fires is a row rather than a silence — which is the half of this
     * form nothing else in the platform could answer.
     */
    public static CoverageRow documentSite(
            SideLabel side, String pointer, long records, String exampleExternalId) {
        Objects.requireNonNull(pointer, "pointer");
        return new CoverageRow(CoverageForm.DOCUMENT_SITE, side, "", false, "", "", pointer,
                records, exampleExternalId);
    }

    /** The same row met on {@code more} further records. */
    public CoverageRow plus(long more) {
        return new CoverageRow(form, side, canonField, reversed, detail, nativeValue, pointer,
                records + more, exampleExternalId);
    }

    /**
     * Whether a value reaches the store whole.
     *
     * <p>Asked before a {@code LOOKUP_KEY} is accumulated, because that form's
     * value is not text for a reader but <b>JSON</b> that the report has to
     * parse back to ask another flow's snapshot about it: cut, it stops being
     * JSON, and the report that reads it answers 500 — every time, for the life
     * of the pass, with cancelling it the only way out.
     */
    public static boolean fits(String value) {
        return utf8Length(value) <= MAX_VALUE_BYTES;
    }

    /**
     * Cut on a character boundary and counted in bytes, so the result is both
     * shorter than the index's limit and still a string.
     */
    private static String truncated(String value) {
        if (fits(value)) {
            return value;
        }
        int bytes = 0;
        for (int at = 0; at < value.length(); ) {
            int codePoint = value.codePointAt(at);
            int width = utf8Width(codePoint);
            if (bytes + width > MAX_VALUE_BYTES) {
                return value.substring(0, at);
            }
            bytes += width;
            at += Character.charCount(codePoint);
        }
        return value;
    }

    private static int utf8Length(String value) {
        int bytes = 0;
        for (int at = 0; at < value.length(); ) {
            int codePoint = value.codePointAt(at);
            bytes += utf8Width(codePoint);
            at += Character.charCount(codePoint);
        }
        return bytes;
    }

    private static int utf8Width(int codePoint) {
        if (codePoint < 0x80) {
            return 1;
        }
        if (codePoint < 0x800) {
            return 2;
        }
        return codePoint < 0x10000 ? 3 : 4;
    }
}
