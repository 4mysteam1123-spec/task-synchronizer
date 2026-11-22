package org.tasksyncronizer.core.operatorconsole;

import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.guardrail.ProductionSources;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * OPS-5: {@code TRANSFORM_ERROR} is the one classifier the vocabulary declares
 * to have no raiser, and the declaration has to stay true.
 *
 * <p>It arrived in the tree once as the default an unrecognized {@code
 * onUnmapped.code} fell to — one word at one call site, indistinguishable from
 * any other classifier there. What it cost was more than the code: the same
 * cause reached three different classifiers depending on which pass met it, so
 * {@code v_incidents_by_cause} split one problem into three, and the note that
 * lets a reader treat the code as a dead channel — repeated in AGENTS.md as a
 * fact other capabilities may lean on — was quietly false.
 *
 * <p>Checked by walking the tree, for the reason every guard of this shape
 * exists here: no test of any single class would have caught it.
 */
class TransformErrorHasNoRaiserTest {

    /**
     * The two files allowed to name it in code: the vocabulary that declares
     * it, and the one factory that refuses it as a fallback.
     */
    private static final List<String> DECLARED_AND_REFUSED =
            List.of("IncidentClassifier.java", "IncidentDetail.java");

    private static final Pattern NAMED = Pattern.compile("\\bTRANSFORM_ERROR\\b");

    /** Comments may discuss it freely; what is guarded is the name used as a value. */
    private static final Pattern COMMENTS =
            Pattern.compile("//[^\\n]*|/\\*.*?\\*/", Pattern.DOTALL);

    @Test
    void nothingInTheTreeRaisesTransformError() {
        List<Path> raisers = ProductionSources.all()
                .filter(path -> NAMED.matcher(codeOf(path)).find())
                .toList();

        assertThat(raisers)
                .as("a classifier documented as having no raiser, and given one, is a note that"
                        + " reads true and is not")
                .allSatisfy(path ->
                        assertThat(path.getFileName().toString()).isIn(DECLARED_AND_REFUSED));
    }

    private static String codeOf(Path path) {
        try {
            return COMMENTS.matcher(Files.readString(path)).replaceAll(" ");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * And the one place an unrecognized code chooses a classifier refuses it
     * outright, so the next default is not written by hand at a fourth call
     * site.
     */
    @Test
    void anUnrecognizedCodeCannotBeDefaultedOntoIt() {
        assertThatThrownBy(() -> IncidentDetail.forDeclaredCode(
                "NO_SUCH_CODE", IncidentClassifier.TRANSFORM_ERROR, Map.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("TRANSFORM_ERROR");
    }

    /** The vocabulary is still asked, so a code that names a real classifier is honoured. */
    @Test
    void aRecognizedCodeIsStillTheClassifierItNames() {
        IncidentDetail detail = IncidentDetail.forDeclaredCode(
                "USER_NOT_MAPPED", IncidentClassifier.VALUE_NOT_MAPPED,
                Map.of("identifier", "ivanov", "message", "no identity for this login"));

        assertThat(detail.classifier()).isEqualTo(IncidentClassifier.USER_NOT_MAPPED);
        assertThat(detail.fields()).containsEntry("identifier", "ivanov");
    }

    /**
     * An unrecognized one is filed under the raiser's default, and what the
     * document actually said survives in the message — the operator wrote that
     * string, and a row that drops it leaves them nothing to search their own
     * document by.
     */
    @Test
    void anUnrecognizedCodeIsFiledUnderTheDefaultAndKeptInTheMessage() {
        IncidentDetail detail = IncidentDetail.forDeclaredCode(
                "ENUM_MISSING", IncidentClassifier.VALUE_NOT_MAPPED,
                Map.of("message", "a skip rule could not be evaluated"));

        assertThat(detail.classifier()).isEqualTo(IncidentClassifier.VALUE_NOT_MAPPED);
        assertThat(detail.fields().get("message"))
                .contains("a skip rule could not be evaluated")
                .contains("ENUM_MISSING");
    }
}
