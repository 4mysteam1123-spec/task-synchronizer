package org.tasksyncronizer.core.usermapping;

import org.jooq.DSLContext;
import org.jooq.Record;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

import static org.tasksyncronizer.core.jooq.tables.UserMapping.USER_MAPPING;

/**
 * The registry's rows (§8.3), read and written over the caller's
 * {@link DSLContext}.
 *
 * <p>The context is taken per call rather than bound at construction: this
 * table is not a flow's, so its writes deliberately travel outside any flow's
 * advisory lock (D34's third stated exception), while its reads happen on
 * whatever connection the reading pass already holds.
 */
public final class UserMappingRepository {

    /** Records {@code row}, failing loudly if either unique index already holds it. */
    public void insert(DSLContext dsl, UserMappingRow row, Instant at) {
        Objects.requireNonNull(dsl, "dsl");
        Objects.requireNonNull(row, "row");
        OffsetDateTime stamp = at.atOffset(ZoneOffset.UTC);
        dsl.insertInto(USER_MAPPING)
                .set(USER_MAPPING.ID, UUID.randomUUID())
                .set(USER_MAPPING.IDENTITY, row.identity())
                .set(USER_MAPPING.CONNECTOR, row.connector())
                .set(USER_MAPPING.MATCH_TYPE, row.matchType().literal())
                .set(USER_MAPPING.IDENTIFIER, row.identifier())
                .set(USER_MAPPING.IDENTIFIER_NORMALIZED, row.identifierNormalized())
                .set(USER_MAPPING.SOURCE, row.source().name())
                .set(USER_MAPPING.CREATED_AT, stamp)
                .set(USER_MAPPING.UPDATED_AT, stamp)
                .execute();
    }

    /**
     * Replaces the identifier this identity is known by in this system, under
     * this kind — the update UM-12.2 calls for when a person's address changes
     * and their login still identifies them.
     *
     * @return how many rows were rewritten: zero when there was none to replace
     */
    public int replaceIdentifier(DSLContext dsl, UserMappingRow row, Instant at) {
        Objects.requireNonNull(dsl, "dsl");
        return dsl.update(USER_MAPPING)
                .set(USER_MAPPING.IDENTIFIER, row.identifier())
                .set(USER_MAPPING.IDENTIFIER_NORMALIZED, row.identifierNormalized())
                .set(USER_MAPPING.SOURCE, row.source().name())
                .set(USER_MAPPING.UPDATED_AT, at.atOffset(ZoneOffset.UTC))
                .where(USER_MAPPING.IDENTITY.eq(row.identity()))
                .and(USER_MAPPING.CONNECTOR.eq(row.connector()))
                .and(USER_MAPPING.MATCH_TYPE.eq(row.matchType().literal()))
                .execute();
    }

    /**
     * Moves every row of {@code from} to {@code to} — how an inference run
     * records that two directories describe one person.
     */
    public int reassign(DSLContext dsl, UUID from, UUID to, Instant at) {
        Objects.requireNonNull(dsl, "dsl");
        return dsl.update(USER_MAPPING)
                .set(USER_MAPPING.IDENTITY, to)
                .set(USER_MAPPING.UPDATED_AT, at.atOffset(ZoneOffset.UTC))
                .where(USER_MAPPING.IDENTITY.eq(from))
                .execute();
    }

    /** Removes one system's row for one identity and kind. */
    public int delete(DSLContext dsl, UUID identity, String connector, UserMatchType matchType) {
        Objects.requireNonNull(dsl, "dsl");
        return dsl.deleteFrom(USER_MAPPING)
                .where(USER_MAPPING.IDENTITY.eq(identity))
                .and(USER_MAPPING.CONNECTOR.eq(connector))
                .and(USER_MAPPING.MATCH_TYPE.eq(matchType.literal()))
                .execute();
    }

    /** Removes the row a system holds under one normalized identifier. */
    public int deleteByIdentifier(
            DSLContext dsl, String connector, UserMatchType matchType, String normalized) {
        Objects.requireNonNull(dsl, "dsl");
        return dsl.deleteFrom(USER_MAPPING)
                .where(USER_MAPPING.CONNECTOR.eq(connector))
                .and(USER_MAPPING.MATCH_TYPE.eq(matchType.literal()))
                .and(USER_MAPPING.IDENTIFIER_NORMALIZED.eq(normalized))
                .execute();
    }

    /** The row a system holds under one normalized identifier, whoever it belongs to. */
    public Optional<UserMappingRow> findByIdentifier(
            DSLContext dsl, String connector, UserMatchType matchType, String normalized) {
        Objects.requireNonNull(dsl, "dsl");
        return dsl.selectFrom(USER_MAPPING)
                .where(USER_MAPPING.CONNECTOR.eq(connector))
                .and(USER_MAPPING.MATCH_TYPE.eq(matchType.literal()))
                .and(USER_MAPPING.IDENTIFIER_NORMALIZED.eq(normalized))
                .fetchOptional(UserMappingRepository::toRow);
    }

    /** The identity {@code normalized} belongs to in {@code connector}'s system. */
    public Optional<UUID> findIdentity(
            DSLContext dsl, String connector, UserMatchType matchType, String normalized) {
        Objects.requireNonNull(dsl, "dsl");
        return dsl.select(USER_MAPPING.IDENTITY)
                .from(USER_MAPPING)
                .where(USER_MAPPING.CONNECTOR.eq(connector))
                .and(USER_MAPPING.MATCH_TYPE.eq(matchType.literal()))
                .and(USER_MAPPING.IDENTIFIER_NORMALIZED.eq(normalized))
                .fetchOptional(USER_MAPPING.IDENTITY);
    }

    /** The identifier {@code connector}'s system knows {@code identity} by, as it spells it. */
    public Optional<String> findIdentifier(
            DSLContext dsl, UUID identity, String connector, UserMatchType matchType) {
        Objects.requireNonNull(dsl, "dsl");
        return dsl.select(USER_MAPPING.IDENTIFIER)
                .from(USER_MAPPING)
                .where(USER_MAPPING.IDENTITY.eq(identity))
                .and(USER_MAPPING.CONNECTOR.eq(connector))
                .and(USER_MAPPING.MATCH_TYPE.eq(matchType.literal()))
                .fetchOptional(USER_MAPPING.IDENTIFIER);
    }

    /** One system's rows in full — what the resolve cache loads (UM-11). */
    public List<UserMappingRow> allFor(DSLContext dsl, String connector) {
        Objects.requireNonNull(dsl, "dsl");
        return dsl.selectFrom(USER_MAPPING)
                .where(USER_MAPPING.CONNECTOR.eq(connector))
                .fetch(UserMappingRepository::toRow);
    }

    /** Every row of one identity, across the systems that know the person. */
    public List<UserMappingRow> findByIdentity(DSLContext dsl, UUID identity) {
        Objects.requireNonNull(dsl, "dsl");
        return dsl.selectFrom(USER_MAPPING)
                .where(USER_MAPPING.IDENTITY.eq(identity))
                .fetch(UserMappingRepository::toRow);
    }

    private static UserMappingRow toRow(Record row) {
        return new UserMappingRow(
                row.get(USER_MAPPING.IDENTITY),
                row.get(USER_MAPPING.CONNECTOR),
                UserMatchType.of(row.get(USER_MAPPING.MATCH_TYPE)).orElseThrow(() ->
                        new IllegalStateException("Stored match type '" + row.get(USER_MAPPING.MATCH_TYPE)
                                + "' is not one this build knows")),
                row.get(USER_MAPPING.IDENTIFIER),
                row.get(USER_MAPPING.IDENTIFIER_NORMALIZED),
                UserMappingSource.valueOf(row.get(USER_MAPPING.SOURCE)));
    }
}
