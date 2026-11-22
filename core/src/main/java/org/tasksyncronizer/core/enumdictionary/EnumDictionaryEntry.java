package org.tasksyncronizer.core.enumdictionary;

import java.util.Objects;

/**
 * One value of one canonical field, as both systems of a pair spell it and as
 * the canon holds it (ENM-2).
 *
 * <p>All three, and none of them optional (ENM-4). "The value exists in the
 * external system and nothing corresponds to it yet" is a real state and is
 * expressed by the <em>absence</em> of an entry: a half-filled row would make
 * "the operator has not got to it" and "there will never be a correspondence"
 * the same thing to every reader.
 *
 * <p><b>Not a record, and its halves are not constructed positionally.</b> The
 * two native halves are stored in the pair's normalized order — lexicographic by
 * connector name — which is an order nobody writing an edit has in mind: an
 * operator holds a value and the system it came from. Naming the halves in the
 * order the pair was written down instead of the order it is stored in is a
 * mistake every check in the platform passes — both strings are non-empty, the
 * check constraint is about the connector columns, and all three unique indexes
 * are satisfied — and it is undetectable afterwards: each side then reads the
 * other's value, so one side reports every record {@code VALUE_NOT_MAPPED} and
 * the other writes the wrong value, which is indistinguishable from a
 * correspondence nobody entered. {@link #of} therefore takes the connector the
 * value belongs to and puts the halves in order itself, and it is the only way
 * in from outside this package; the ordered form is reachable only through
 * {@link #fromRow}, whose caller is the repository reading the two columns back.
 */
public final class EnumDictionaryEntry {

    private final String nativeFirst;
    private final String nativeSecond;
    private final String canonValue;

    private EnumDictionaryEntry(String nativeFirst, String nativeSecond, String canonValue) {
        this.nativeFirst = requireFilled(nativeFirst, "nativeFirst");
        this.nativeSecond = requireFilled(nativeSecond, "nativeSecond");
        this.canonValue = requireFilled(canonValue, "canonValue");
    }

    /**
     * The value as one named system spells it, the value the other one spells,
     * and what the canon holds — put into the pair's stored order here rather
     * than by the caller.
     *
     * @param pair       the two systems this correspondence belongs to
     * @param connector  the system {@code nativeValue} was read from; it has to
     *                   be one of the pair's two, and naming the wrong one is
     *                   refused rather than stored the wrong way round
     * @param nativeValue      the value as {@code connector}'s system spells it
     * @param otherNativeValue the value as the pair's other system spells it
     * @param canonValue       the value the canonical model holds
     */
    public static EnumDictionaryEntry of(
            ConnectorPair pair, String connector, String nativeValue,
            String otherNativeValue, String canonValue) {

        Objects.requireNonNull(pair, "pair");
        Objects.requireNonNull(connector, "connector");
        return pair.isFirst(connector)
                ? new EnumDictionaryEntry(nativeValue, otherNativeValue, canonValue)
                : new EnumDictionaryEntry(otherNativeValue, nativeValue, canonValue);
    }

    /**
     * The halves in the order the table stores them — for the repository
     * reading a row back, and for nothing else. Package-private on purpose:
     * outside this package the order is not knowable without repeating the
     * pair's normalization by hand, which is the mistake {@link #of} exists to
     * make unexpressible.
     */
    static EnumDictionaryEntry fromRow(String nativeFirst, String nativeSecond, String canonValue) {
        return new EnumDictionaryEntry(nativeFirst, nativeSecond, canonValue);
    }

    /** The value as {@link ConnectorPair#first()}'s system spells it. */
    public String nativeFirst() {
        return nativeFirst;
    }

    /** The value as {@link ConnectorPair#second()}'s system spells it. */
    public String nativeSecond() {
        return nativeSecond;
    }

    /** The value the canonical model holds. */
    public String canonValue() {
        return canonValue;
    }

    /** The half {@code connector}'s system spells this value with. */
    public String nativeFor(ConnectorPair pair, String connector) {
        return pair.isFirst(connector) ? nativeFirst : nativeSecond;
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof EnumDictionaryEntry entry
                && nativeFirst.equals(entry.nativeFirst)
                && nativeSecond.equals(entry.nativeSecond)
                && canonValue.equals(entry.canonValue);
    }

    @Override
    public int hashCode() {
        return Objects.hash(nativeFirst, nativeSecond, canonValue);
    }

    @Override
    public String toString() {
        return "EnumDictionaryEntry[nativeFirst=" + nativeFirst + ", nativeSecond=" + nativeSecond
                + ", canonValue=" + canonValue + "]";
    }

    private static String requireFilled(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isEmpty()) {
            throw new IllegalArgumentException(
                    name + " is empty; an entry with an unfilled half does not exist (ENM-4)");
        }
        return value;
    }
}
