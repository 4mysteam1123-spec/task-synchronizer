package org.tasksyncronizer.core.operatorconsole;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.erdtman.jcs.JsonCanonicalizer;
import org.tasksyncronizer.core.canon.CanonCodec;
import org.tasksyncronizer.core.connector.FieldKind;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.mapping.MappedField;
import org.tasksyncronizer.core.mapping.MappingOutcome;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.SortedMap;
import java.util.TreeMap;

/**
 * Why an incident was raised, in the closed vocabulary its classifier admits
 * (OPS-7) — and the value the idempotency key is actually built on (OPS-4).
 *
 * <p><b>Canonical, because it is part of a key.</b> Two raisers assembling the
 * same cause must reach the same row; ordinary serialization does not fix key
 * order, so the two would differ by bytes, produce two rows, and double the
 * count the threshold reads (OPS-11) — silently, since neither row is wrong on
 * its face. RFC 8785 is the one serialization this project allows before
 * hashing, and what the unique index carries is the {@link #fingerprint()}
 * rather than the detail, so the index does not grow with the detail's length.
 *
 * <p><b>Its accessors are annotated because it is answered over HTTP.</b> It is
 * a component of {@link SyncIncident}, which the console returns as JSON, and
 * Jackson finds no property on a class whose fields are private and whose
 * accessors carry no {@code get} prefix — every incident would leave the
 * surface as a 500 on an empty bean. A record would have been found; this is
 * not one, because {@link #canonicalBytes} and {@link #fingerprint} are derived
 * at construction and a record component would invite a caller to supply them.
 */
public final class IncidentDetail {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final IncidentClassifier classifier;
    private final SortedMap<String, String> fields;
    private final byte[] canonicalBytes;
    private final String fingerprint;

    private IncidentDetail(IncidentClassifier classifier, SortedMap<String, String> fields) {
        this.classifier = classifier;
        this.fields = Collections.unmodifiableSortedMap(fields);
        this.canonicalBytes = canonicalize(fields);
        this.fingerprint = CanonCodec.hash(canonicalBytes);
    }

    /**
     * @param fields keys from {@link DetailField}'s vocabulary, and only those
     *               this classifier admits
     * @throws IllegalArgumentException naming the offending key — never
     *         dropping it. A cause detail quietly shorn of the field that
     *         explains it is a row an operator reads and cannot act on, and a
     *         dropped key changes the fingerprint, so the same cause would
     *         split into two rows depending on which raiser assembled it
     */
    public static IncidentDetail of(IncidentClassifier classifier, Map<String, String> fields) {
        Objects.requireNonNull(classifier, "classifier");
        Objects.requireNonNull(fields, "fields");
        SortedMap<String, String> accepted = new TreeMap<>();
        fields.forEach((key, value) -> {
            if (value == null) {
                return;
            }
            DetailField field = DetailField.byKey(key).orElseThrow(() -> new IllegalArgumentException(
                    "'" + key + "' is not a cause-detail field. A cause detail is written in the"
                            + " closed vocabulary of DetailField, and an external system's response"
                            + " body is deliberately not spelled by any of it (D91, OPS-7)."));
            if (!classifier.admits(field)) {
                throw new IllegalArgumentException(
                        "'" + key + "' is not a cause-detail field of " + classifier + ". Each"
                                + " classifier declares what its detail may carry, so that a field"
                                + " meaning one thing under one cause cannot arrive meaning another"
                                + " under a second (OPS-7).");
            }
            accepted.put(field.key(), value);
        });
        return new IncidentDetail(classifier, accepted);
    }

    /**
     * A detail whose classifier was named by an {@code onUnmapped} policy's
     * {@code code} — text an operator wrote in a flow document, and the one
     * place a classifier is not chosen by the raiser (D26, D70).
     *
     * <p><b>Two ways such a code goes wrong, and only one of them is obvious.</b>
     * It may name no classifier at all, and then the row is filed under
     * {@code fallback} and the code is kept in the detail. Or — the case that
     * cost this method its existence — it may name a perfectly real classifier
     * that does not admit one of the fields the raiser has in hand:
     * {@code MATCH_AMBIGUOUS} and {@code nativeField}, {@code RATE_LIMITED} and
     * {@code canonField}, and five more pairs like them. Assembled through
     * {@link #of}, that raises, and the raise travels out of the mapping pass
     * that was building the report and aborts the very operation the report was
     * about: the record is never transferred, the next batch repeats it word for
     * word, and the incident that would have explained it is the thing that fell
     * over.
     *
     * <p>So here, and only here, a field the classifier does not admit is
     * <em>dropped</em> rather than refused — the opposite of {@link #of}'s rule,
     * and for the reason that rule exists: a cause detail must be readable, and
     * a report that cannot be assembled is worse than one assembled short. What
     * is never dropped is the code itself, which goes into the message.
     *
     * <p>{@code fallback} is the raiser's own default for the kind of thing it
     * was doing, and is never {@code TRANSFORM_ERROR}: OPS-5 requires that code
     * to have no raiser, and defaulting an unrecognized string onto it would
     * quietly give it one.
     *
     * @param declaredCode the {@code code} the document declared
     * @param fallback     the classifier to file under when no code matches
     * @param fields       what the raiser has, in {@link DetailField}'s keys
     */
    public static IncidentDetail forDeclaredCode(
            String declaredCode, IncidentClassifier fallback, Map<String, String> fields) {

        Objects.requireNonNull(fallback, "fallback");
        Objects.requireNonNull(fields, "fields");
        if (fallback == IncidentClassifier.TRANSFORM_ERROR) {
            throw new IllegalArgumentException(
                    "TRANSFORM_ERROR is the one classifier the vocabulary declares to have no raiser"
                            + " (OPS-5); defaulting an unrecognized declared code onto it would give"
                            + " it one, and the note that reads it as a dead channel would be false");
        }
        IncidentClassifier declared =
                declaredCode == null ? null : IncidentClassifier.of(declaredCode).orElse(null);
        IncidentClassifier classifier = declared != null ? declared : fallback;

        Map<String, String> accepted = new LinkedHashMap<>();
        fields.forEach((key, value) -> {
            if (value != null && classifier.admitsField(key)) {
                accepted.put(key, value);
            }
        });
        if (declared == null && declaredCode != null) {
            accepted.put(DetailField.MESSAGE.key(), note(fields.get(DetailField.MESSAGE.key()),
                    "the mapping declared code '" + declaredCode + "', which the platform's"
                            + " vocabulary of causes does not carry, so this is filed under "
                            + classifier));
            if (classifier.admitsField(DetailField.ERROR_TYPE.key())) {
                accepted.put(DetailField.ERROR_TYPE.key(), declaredCode);
            }
        }
        return of(classifier, accepted);
    }

    /**
     * The detail a mapping's own incident becomes, wherever a record travels
     * through a flow's mapping (OPS-5, D135).
     *
     * <p><b>One assembly, because it encodes a rule rather than four keys.</b>
     * The fallback classifier is the rule OPS-5 fixes — a {@code kind: user}
     * field falls to {@code USER_NOT_MAPPED} and everything else to
     * {@code VALUE_NOT_MAPPED}, and never to {@code TRANSFORM_ERROR}, which that
     * requirement keeps without a raiser. Written out at each caller, an edit to
     * one copy leaves the other filing the same cause under a different
     * classifier: one split row in {@code v_incidents_by_cause}, no failure
     * anywhere, and no test that would see it — {@code
     * TransformErrorHasNoRaiserTest} watches for one code's absence, not for two
     * assemblies agreeing.
     *
     * @param side the side the cause is <em>about</em>, which cannot be derived
     *             here: a read that failed is about the side the record came
     *             from and a write that failed about the side being written, so
     *             derived one way for both, half the incidents would send an
     *             operator to the wrong system
     */
    public static IncidentDetail forMappedField(
            MappedField field, SideLabel side, MappingOutcome.Incident incident) {

        Objects.requireNonNull(field, "field");
        Objects.requireNonNull(side, "side");
        Objects.requireNonNull(incident, "incident");
        Map<String, String> detail = new LinkedHashMap<>();
        detail.put(DetailField.CANON_FIELD.key(), field.canonField());
        detail.put(DetailField.NATIVE_FIELD.key(), field.nativeField());
        detail.put(DetailField.SIDE.key(), side.name());
        detail.put(DetailField.MESSAGE.key(), incident.detail());
        return forDeclaredCode(incident.code(), fallbackFor(field), detail);
    }

    /**
     * What an unrecognized declared code is filed under: the kind's own default,
     * and never {@code TRANSFORM_ERROR} — the one code OPS-5 requires to have no
     * raiser at all.
     */
    private static IncidentClassifier fallbackFor(MappedField field) {
        return field.kind() == FieldKind.USER
                ? IncidentClassifier.USER_NOT_MAPPED
                : IncidentClassifier.VALUE_NOT_MAPPED;
    }

    private static String note(String message, String addition) {
        return message == null || message.isBlank() ? addition : message + " (" + addition + ")";
    }

    /** The classifier this detail was assembled for. */
    @JsonProperty("classifier")
    public IncidentClassifier classifier() {
        return classifier;
    }

    /** The detail's fields, by their vocabulary key, in a stable order. */
    @JsonProperty("fields")
    public Map<String, String> fields() {
        return fields;
    }

    /**
     * RFC 8785 canonical JSON of {@link #fields()}.
     *
     * <p>Kept out of the JSON a reader gets: it is {@link #fields()} again, in
     * the one spelling the hash was taken over, and a surface answering the
     * same values twice invites a reader to pick the wrong copy.
     */
    @JsonIgnore
    public String canonicalJson() {
        return new String(canonicalBytes, java.nio.charset.StandardCharsets.UTF_8);
    }

    /** SHA-256 of the canonical form: what the idempotency key carries. */
    @JsonProperty("fingerprint")
    public String fingerprint() {
        return fingerprint;
    }

    /**
     * Rebuilds a detail read back out of {@code cause_detail}.
     *
     * <p>Goes through {@link #of} rather than around it, so a row written by an
     * older jar with a key this jar no longer admits fails where it is read
     * rather than travelling on as a detail nothing can account for.
     */
    static IncidentDetail fromStoredJson(IncidentClassifier classifier, String json) {
        try {
            Map<String, String> fields = new LinkedHashMap<>();
            MAPPER.readTree(json).properties()
                    .forEach(entry -> fields.put(entry.getKey(), entry.getValue().asText()));
            return of(classifier, fields);
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to read a stored cause detail: " + json, e);
        }
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof IncidentDetail detail
                && classifier == detail.classifier
                && fingerprint.equals(detail.fingerprint);
    }

    @Override
    public int hashCode() {
        return Objects.hash(classifier, fingerprint);
    }

    @Override
    public String toString() {
        return classifier + " " + canonicalJson();
    }

    private static byte[] canonicalize(Map<String, String> fields) {
        try {
            ObjectNode node = MAPPER.createObjectNode();
            fields.forEach(node::put);
            return new JsonCanonicalizer(MAPPER.writeValueAsString(node)).getEncodedUTF8();
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to canonicalize a cause detail " + fields, e);
        }
    }
}
