package org.tasksyncronizer.core.flowconfig;

import com.fasterxml.jackson.databind.JsonNode;
import com.networknt.schema.Schema;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Objects;

/**
 * What a capability registers to own a part of the configuration document: the
 * key it reserves, the level that key sits at, and the JSON Schema its subtree
 * is validated against (D11).
 *
 * <p>The schema is supplied as JSON text rather than as a compiled validator
 * object, so registering a section does not put the validator library on the
 * registering capability's compile path — a section owner declares a shape, it
 * does not perform validation.
 */
public final class SectionDescriptor {

    private static final Logger LOG = LoggerFactory.getLogger(SectionDescriptor.class);

    private final String key;
    private final SectionLevel level;
    private final String schemaJson;
    private final Schema schema;
    private final SectionCheck check;
    private final boolean checkedWhenAbsent;
    private final List<String> nativeFieldPointerPatterns;

    private SectionDescriptor(
            String key, SectionLevel level, String schemaJson, SectionCheck check,
            boolean checkedWhenAbsent) {
        this.checkedWhenAbsent = checkedWhenAbsent;
        this.key = Objects.requireNonNull(key, "key");
        this.level = Objects.requireNonNull(level, "level");
        this.schemaJson = Objects.requireNonNull(schemaJson, "schemaJson");
        this.check = Objects.requireNonNull(check, "check");
        // Compiled at registration: a capability shipping an unusable schema
        // fails at startup, not on whichever document first exercises it.
        this.schema = JsonSchemas.compile(schemaJson);
        this.nativeFieldPointerPatterns = NativeFieldMarks.in(schemaJson);
    }

    public static SectionDescriptor of(String key, SectionLevel level, String schemaJson) {
        return new SectionDescriptor(key, level, schemaJson, SectionCheck.NONE, false);
    }

    /**
     * A section carrying a rule its schema cannot state — a value table's
     * reversibility (D44), a reference from one part of the section to another.
     */
    public static SectionDescriptor of(
            String key, SectionLevel level, String schemaJson, SectionCheck check) {
        return new SectionDescriptor(key, level, schemaJson, check, false);
    }

    /**
     * A section whose <em>absence</em> is one of the things it declares, and
     * whose rule therefore has to be applied to a document that does not carry
     * it.
     *
     * <p>There is one such section, and the reason is worth stating because the
     * ordinary shape is the right one everywhere else. A rule is normally about
     * the subtree an author wrote, so a document that wrote none has broken
     * nothing. {@code master} is a rule about a <em>change</em> (CR-10.1): a
     * flow that drops the section has moved its master exactly as one that
     * names the other side has, and checked only where the key is present the
     * rule would be walked round in two saves — drop it, then declare the other
     * side, which the second save reads as a first declaration.
     *
     * <p>The check is then handed {@code null} for its subtree, and is the one
     * kind of check that must test for it.
     */
    public static SectionDescriptor ofCheckedEvenWhenAbsent(
            String key, SectionLevel level, String schemaJson, SectionCheck check) {
        return new SectionDescriptor(key, level, schemaJson, check, true);
    }

    /** Whether this section's rule applies to a document that does not declare it. */
    boolean checkedWhenAbsent() {
        return checkedWhenAbsent;
    }

    /** The rule, applied where the author wrote no such section. */
    List<ConfigViolation> validateAbsence(String pathPrefix, JsonNode document, ValidatedFlow flow) {
        return runCheck(null, pathPrefix, document, flow);
    }

    public String key() {
        return key;
    }

    public SectionLevel level() {
        return level;
    }

    /** The registered schema as text, for documentation and diagnostics. */
    public String schemaJson() {
        return schemaJson;
    }

    /**
     * Где в этой секции ожидается нативное имя поля внешней системы (FC-9) —
     * образцами указателей относительно корня секции, с {@code {side}} на
     * положении метки стороны потока и {@code *} на положении, имя которого
     * заранее не известно.
     *
     * <p>Читается из схемы самой секции и ниоткуда больше: форму секции знает
     * её владелец. Секция, ничего не пометившая, отвечает пустым перечнем и
     * остаётся полноправной секцией (FC-9.3) — пометка ничего не требует и ни
     * на что в валидации не влияет (FC-9.1).
     */
    public List<String> nativeFieldPointerPatterns() {
        return nativeFieldPointerPatterns;
    }

    /**
     * @param pathPrefix JSON pointer of this section within the document, so a
     *                   violation locates itself in the document the author
     *                   wrote rather than in the section alone
     * @return what this section's own validation found
     */
    List<ConfigViolation> validate(
            JsonNode section, String pathPrefix, JsonNode document, ValidatedFlow flow) {
        List<ConfigViolation> schemaViolations = JsonSchemas.validate(schema, section, key, pathPrefix);
        if (!schemaViolations.isEmpty()) {
            // The check is written against the shape the schema guarantees, so
            // running it over a subtree that schema rejected would report the
            // author's own malformed input as a broken rule — or throw.
            return schemaViolations;
        }
        return runCheck(section, pathPrefix, document, flow);
    }

    /**
     * A check is the section owner's code, and {@code save} promises a
     * rejection carrying every reason — not an exception the caller cannot
     * interpret, and not, at startup, an aborted pass that leaves every
     * remaining flow unvalidated. So a check that throws (or answers with
     * {@code null}) becomes a violation of its own section rather than an
     * exception out of the save path.
     */
    private List<ConfigViolation> runCheck(
            JsonNode section, String pathPrefix, JsonNode document, ValidatedFlow flow) {
        try {
            List<ConfigViolation> violations = check.check(section, pathPrefix, document, flow);
            if (violations == null) {
                throw new IllegalStateException("the check returned null rather than a list of violations");
            }
            return violations;
        } catch (RuntimeException e) {
            LOG.warn("Section '{}' failed to check a subtree its registered schema accepted", key, e);
            return List.of(ConfigViolation.section(key, pathPrefix,
                    "the section's own rule check failed on a subtree its registered schema accepted ("
                            + e + "), so the rules this section states outside its schema could not be"
                            + " applied to this document."));
        }
    }

    @Override
    public String toString() {
        return "section '" + key + "' (" + level + ")";
    }
}
