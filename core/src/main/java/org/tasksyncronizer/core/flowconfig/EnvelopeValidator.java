package org.tasksyncronizer.core.flowconfig;

import com.fasterxml.jackson.databind.JsonNode;
import com.networknt.schema.Schema;
import org.tasksyncronizer.core.connector.SecretFieldGuard;

import java.util.ArrayList;
import java.util.List;

import static org.tasksyncronizer.core.flowconfig.FlowConfigEnvelope.CONNECTOR;
import static org.tasksyncronizer.core.flowconfig.FlowConfigEnvelope.OWN;
import static org.tasksyncronizer.core.flowconfig.FlowConfigEnvelope.POLLED;
import static org.tasksyncronizer.core.flowconfig.FlowConfigEnvelope.SIDES;

/**
 * Validates the envelope — and only the envelope. Section keys are none of its
 * business: it neither recognizes nor rejects them, because whether a key is
 * recognized is the {@link SectionSchemaRegistry}'s answer to give.
 */
final class EnvelopeValidator {

    /**
     * Единственное место, где записан путь к конверту: его же читает сборка
     * описания документа (FAPI-15), и два имени одного файла разошлись бы
     * молча — описание собиралось бы по одному конверту, а валидация шла по
     * другому.
     */
    static final String SCHEMA_RESOURCE = "/flowconfig/envelope-schema.json";

    private static final Schema SCHEMA =
            JsonSchemas.compile(JsonSchemas.readResource(SCHEMA_RESOURCE));

    private EnvelopeValidator() {
    }

    /** @return every violation, in no particular order; empty means valid */
    static List<ConfigViolation> validate(JsonNode document) {
        List<ConfigViolation> violations = new ArrayList<>(structureViolations(document));
        violations.addAll(ownSystemViolations(document));
        violations.addAll(sourceViolations(document));
        return List.copyOf(violations);
    }

    /**
     * The levels and the side declarations alone — what has to hold before the
     * document can be read at all. Kept separate from the own-system rule so
     * that a document which is merely missing its designation can still be
     * checked against the discovered schemas: which connector serves side A is
     * answerable without knowing which side is own, and reporting both faults
     * at once is what lets an author fix the document in one pass.
     */
    static List<ConfigViolation> structureViolations(JsonNode document) {
        List<ConfigViolation> violations =
                new ArrayList<>(JsonSchemas.validate(SCHEMA, document, ConfigViolation.ENVELOPE, ""));
        violations.addAll(credentialViolations(document));
        return List.copyOf(violations);
    }

    /**
     * "Exactly one own system" is checked here rather than in the schema: a
     * {@code oneOf} expressing it would report "does not match exactly one
     * subschema", and the author of a document that designates neither side —
     * or both — needs to be told which of the two mistakes they made.
     */
    private static List<ConfigViolation> ownSystemViolations(JsonNode document) {
        JsonNode sides = document.get(SIDES);
        if (sides == null || !sides.isObject()) {
            return List.of();
        }

        List<String> designated = new ArrayList<>();
        for (SideLabel label : SideLabel.values()) {
            JsonNode side = sides.get(label.name());
            if (side != null && side.path(OWN).asBoolean(false)) {
                designated.add(label.name());
            }
        }

        if (designated.size() == 1) {
            return List.of();
        }
        if (designated.isEmpty()) {
            return List.of(ConfigViolation.envelope("/" + SIDES,
                    "No side is designated as the own system ('own': true). F14's master choice, D106's"
                            + " toOwn/toExternal and D104's write side all resolve through that designation."));
        }
        return List.of(ConfigViolation.envelope("/" + SIDES,
                "Sides " + designated + " both declare 'own': true — a flow has exactly one own system"
                        + " and one external system (F13)."));
    }

    /**
     * FC-11: the external side may not be declared unpolled, because then the
     * flow has no source at all.
     *
     * <p>The initial load always enumerates the external side, by the same
     * {@code listChanged} the poll cycle uses, and steady state opens on
     * whether that side has been read through. A document declaring it
     * {@code polled: false} would be accepted into a flow that loads nothing,
     * never reaches steady state and says so in no line — so it is refused
     * here instead of being met by that silence.
     *
     * <p>Beside the own-system rule because both are about a side as such and
     * read nothing but the envelope, and like it this runs on the save path
     * and at startup alike. Nothing is said while the own system is not
     * designated exactly once: which side is external is then the question
     * that rule is already asking, and answering it here by guessing would
     * report a fault on a side the author may be about to make the own one.
     *
     * <p>A flow pushing from the own system to the external one is thereby
     * declared unsupported rather than deferred: telling being polled apart from
     * being the initial load's source is owed, with a second flag, by whichever
     * change first needs such a flow.
     */
    private static List<ConfigViolation> sourceViolations(JsonNode document) {
        JsonNode sides = document.get(SIDES);
        if (sides == null || !sides.isObject()) {
            return List.of();
        }
        SideLabel own = null;
        for (SideLabel label : SideLabel.values()) {
            JsonNode side = sides.get(label.name());
            if (side != null && side.path(OWN).asBoolean(false)) {
                if (own != null) {
                    return List.of();
                }
                own = label;
            }
        }
        if (own == null || FlowConfigEnvelope.polled(document, own.other())) {
            return List.of();
        }
        SideLabel external = own.other();
        return List.of(ConfigViolation.envelope("/" + SIDES + "/" + external.name() + "/" + POLLED,
                "Side " + external.name() + " is the external system and cannot be declared"
                        + " '" + POLLED + "': false — it is the flow's only source: the initial load"
                        + " enumerates it, and steady state begins once it is read through, so the"
                        + " flow would load nothing and never say so (FC-11). Only the own system's"
                        + " side may stop being polled."));
    }

    /**
     * The schema already closes a side declaration to {@code connector},
     * {@code own} and {@code polled}, so a credential cannot be stored there structurally (N10,
     * D90, D91). This adds the reason: the same guard connector-contract uses
     * at the mapping boundary names the offending key as credential-shaped, so
     * an author who tried to put a token next to the connector is told why the
     * document has no place for one rather than only that the key is unknown.
     */
    private static List<ConfigViolation> credentialViolations(JsonNode document) {
        JsonNode sides = document.get(SIDES);
        if (sides == null || !sides.isObject()) {
            return List.of();
        }

        List<ConfigViolation> violations = new ArrayList<>();
        sides.properties().forEach(side -> {
            if (!side.getValue().isObject()) {
                return;
            }
            List<String> extraKeys = new ArrayList<>();
            side.getValue().fieldNames().forEachRemaining(key -> {
                if (!CONNECTOR.equals(key) && !OWN.equals(key) && !POLLED.equals(key)) {
                    extraKeys.add(key);
                }
            });
            for (String suspect : SecretFieldGuard.suspectFieldNames(extraKeys)) {
                violations.add(ConfigViolation.envelope(
                        "/" + SIDES + "/" + side.getKey() + "/" + suspect,
                        "'" + suspect + "' looks like a credential. A side names its connector and nothing"
                                + " it authenticates with: credentials are the connector's own, and never"
                                + " pass through the core (N10, D90, D91)."));
            }
        });
        return violations;
    }
}
