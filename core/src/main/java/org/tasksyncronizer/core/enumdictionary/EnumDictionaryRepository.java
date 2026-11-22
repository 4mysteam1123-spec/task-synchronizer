package org.tasksyncronizer.core.enumdictionary;

import org.jooq.DSLContext;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import static org.tasksyncronizer.core.jooq.tables.EnumDictionary.ENUM_DICTIONARY;

/**
 * The dictionary's rows (ENM-1), read and written over the caller's
 * {@link DSLContext}.
 *
 * <p>The context is taken per call rather than bound at construction, exactly
 * as the user registry's is: a dictionary belongs to a pair of systems and not
 * to a flow, so its writes deliberately travel outside any flow's advisory lock
 * (D34), while its reads happen on whatever connection the reading pass already
 * holds.
 *
 * <p><b>There is no read of a single value.</b> One address is read whole,
 * because the alternative is a query per value per record: a poll cycle
 * touching a few hundred records across a few dozen {@code enum} fields would
 * issue thousands of point queries while holding the flow's advisory lock.
 */
public final class EnumDictionaryRepository {

    /** Every value this pair records for one canonical field. */
    public List<EnumDictionaryEntry> entriesOf(DSLContext dsl, ConnectorPair pair, String canonField) {
        Objects.requireNonNull(dsl, "dsl");
        Objects.requireNonNull(pair, "pair");
        Objects.requireNonNull(canonField, "canonField");
        return dsl.select(ENUM_DICTIONARY.NATIVE_FIRST,
                        ENUM_DICTIONARY.NATIVE_SECOND,
                        ENUM_DICTIONARY.CANON_VALUE)
                .from(ENUM_DICTIONARY)
                .where(address(pair, canonField))
                .fetch(record -> EnumDictionaryEntry.fromRow(
                        record.value1(), record.value2(), record.value3()));
    }

    /**
     * The canonical field codes this pair carries any value for — what the
     * save path's collision rule (MAP-3.9) and the deletion rule (ENM-8.2) both
     * ask, and what neither can ask field by field: the save path has a whole
     * document's declarations in hand and one question about all of them.
     */
    public Set<String> canonFieldsOf(DSLContext dsl, ConnectorPair pair) {
        Objects.requireNonNull(dsl, "dsl");
        Objects.requireNonNull(pair, "pair");
        return Set.copyOf(dsl.selectDistinct(ENUM_DICTIONARY.CANON_FIELD)
                .from(ENUM_DICTIONARY)
                .where(ENUM_DICTIONARY.CONNECTOR_FIRST.eq(pair.first()))
                .and(ENUM_DICTIONARY.CONNECTOR_SECOND.eq(pair.second()))
                .fetch(ENUM_DICTIONARY.CANON_FIELD));
    }

    /**
     * Records one value, failing loudly if any of the three unique indexes
     * already holds one of its halves (ENM-3).
     */
    public void insert(
            DSLContext dsl, ConnectorPair pair, String canonField,
            EnumDictionaryEntry entry, Instant at) {

        Objects.requireNonNull(dsl, "dsl");
        Objects.requireNonNull(entry, "entry");
        OffsetDateTime stamp = at.atOffset(ZoneOffset.UTC);
        dsl.insertInto(ENUM_DICTIONARY)
                .set(ENUM_DICTIONARY.ID, UUID.randomUUID())
                .set(ENUM_DICTIONARY.CONNECTOR_FIRST, pair.first())
                .set(ENUM_DICTIONARY.CONNECTOR_SECOND, pair.second())
                .set(ENUM_DICTIONARY.CANON_FIELD, canonField)
                .set(ENUM_DICTIONARY.NATIVE_FIRST, entry.nativeFirst())
                .set(ENUM_DICTIONARY.NATIVE_SECOND, entry.nativeSecond())
                .set(ENUM_DICTIONARY.CANON_VALUE, entry.canonValue())
                .set(ENUM_DICTIONARY.CREATED_AT, stamp)
                .set(ENUM_DICTIONARY.UPDATED_AT, stamp)
                .execute();
    }

    /**
     * Rewrites the value one system's {@code nativeValue} stands for — the
     * other half and the canonical value both.
     *
     * @param connector which system {@code nativeValue} belongs to, so the row
     *                  is found by the half an operator actually has in hand
     * @return how many rows were rewritten; zero means there was none
     */
    public int update(
            DSLContext dsl, ConnectorPair pair, String canonField,
            String nativeValue, String connector, EnumDictionaryEntry replacement, Instant at) {

        Objects.requireNonNull(dsl, "dsl");
        return dsl.update(ENUM_DICTIONARY)
                .set(ENUM_DICTIONARY.NATIVE_FIRST, replacement.nativeFirst())
                .set(ENUM_DICTIONARY.NATIVE_SECOND, replacement.nativeSecond())
                .set(ENUM_DICTIONARY.CANON_VALUE, replacement.canonValue())
                .set(ENUM_DICTIONARY.UPDATED_AT, at.atOffset(ZoneOffset.UTC))
                .where(address(pair, canonField))
                .and(half(pair, connector).eq(nativeValue))
                .execute();
    }

    /** Removes the value one system spells {@code nativeValue}. */
    public int delete(
            DSLContext dsl, ConnectorPair pair, String canonField,
            String nativeValue, String connector) {

        Objects.requireNonNull(dsl, "dsl");
        return dsl.deleteFrom(ENUM_DICTIONARY)
                .where(address(pair, canonField))
                .and(half(pair, connector).eq(nativeValue))
                .execute();
    }

    /** Removes every value this pair records for one canonical field. */
    public int deleteField(DSLContext dsl, ConnectorPair pair, String canonField) {
        Objects.requireNonNull(dsl, "dsl");
        return dsl.deleteFrom(ENUM_DICTIONARY)
                .where(address(pair, canonField))
                .execute();
    }

    private static org.jooq.Condition address(ConnectorPair pair, String canonField) {
        return ENUM_DICTIONARY.CONNECTOR_FIRST.eq(pair.first())
                .and(ENUM_DICTIONARY.CONNECTOR_SECOND.eq(pair.second()))
                .and(ENUM_DICTIONARY.CANON_FIELD.eq(canonField));
    }

    private static org.jooq.Field<String> half(ConnectorPair pair, String connector) {
        return pair.isFirst(connector) ? ENUM_DICTIONARY.NATIVE_FIRST : ENUM_DICTIONARY.NATIVE_SECOND;
    }
}
