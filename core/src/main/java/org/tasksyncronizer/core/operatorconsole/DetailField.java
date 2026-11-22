package org.tasksyncronizer.core.operatorconsole;

import java.util.Map;
import java.util.Optional;

/**
 * The closed vocabulary a cause detail is written in (OPS-7).
 *
 * <p>Closed because D91 names {@code sync_incident} among the places a secret
 * must not reach, and the tempting thing to store — the external system's
 * response body — is exactly where an echoed authorization header, a service
 * parameter or a URL carrying a token arrives. The name heuristic
 * {@code connector-contract} already carries catches {@code token} and does not
 * catch {@code Basic ZG9j…}, and "passed the heuristic" reads as "safe", which
 * nobody checked.
 *
 * <p>The price is that a connector must <em>classify</em> its refusal rather
 * than forward it — which the contract already requires of it: it tells a
 * transient refusal from a permanent one, and CONN-21 forbids reading a
 * credential refusal as absent data.
 */
enum DetailField {

    /** The status code the external system answered with. */
    STATUS_CODE("statusCode"),
    /** The error type or code that system named, as it named it. */
    ERROR_TYPE("errorType"),
    /** A native field name — the one the flow's document wrote by hand. */
    NATIVE_FIELD("nativeField"),
    /** The canonical field a mapping declared. */
    CANON_FIELD("canonField"),
    /** An external identifier the cause names: a link target, a person, a record. */
    IDENTIFIER("identifier"),
    /** A selection of this flow. */
    SELECTION("selection"),
    /** The value nothing corresponded to. */
    VALUE("value"),
    /** A revision reference, as the source system spells one. */
    REVISION("revision"),
    /** The simple name of an exception the platform itself caught. */
    EXCEPTION("exception"),

    /** The side the cause is about. Admitted by every classifier. */
    SIDE("side", true),
    /**
     * Free text, admitted by every classifier — and only ever text the
     * <em>platform</em> produced. What must not travel here is an external
     * system's response body, which is why no key spells one.
     */
    MESSAGE("message", true);

    private static final Map<String, DetailField> BY_KEY = byKey();

    private final String key;
    private final boolean universal;

    DetailField(String key) {
        this(key, false);
    }

    DetailField(String key, boolean universal) {
        this.key = key;
        this.universal = universal;
    }

    String key() {
        return key;
    }

    boolean universal() {
        return universal;
    }

    static Optional<DetailField> byKey(String key) {
        return Optional.ofNullable(BY_KEY.get(key));
    }

    private static Map<String, DetailField> byKey() {
        return Map.ofEntries(java.util.Arrays.stream(values())
                .map(field -> Map.entry(field.key, field))
                .toArray(Map.Entry[]::new));
    }
}
