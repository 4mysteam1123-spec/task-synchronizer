package org.tasksyncronizer.core.flowconfig;

import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.guardrail.ProductionSources;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Р2: сборка описания документа (FAPI-15) — отдельная функция чтения, не
 * входящая в валидацию. Путь валидации остаётся ровно тем же (FC-5, одна точка
 * входа), а собранная схема не применяется ни к одному документу.
 *
 * <p>Проверяется поиском по дереву, потому что нарушение выглядит безобидной
 * строкой и ни в одном другом тесте не проявляется: собранная схема
 * <em>слабее</em> той, по которой идёт валидация (она ничего не знает о
 * правилах секций сверх их схем, {@link SectionCheck}), и применённая где-то
 * ещё она зеленила бы документ, который сохранение отвергнет, — ровно то, чего
 * запрет собственных правил проверки в оболочке (UI-5) существует, чтобы не
 * допустить.
 */
class DescriptionIsNotAValidationPathTest {

    /** Классы, через которые документ проходит по пути к сохранению и к старту. */
    private static final List<String> VALIDATION_PATH = List.of(
            "FlowConfigValidator.java",
            "SectionValidator.java",
            "EnvelopeValidator.java",
            "SectionDescriptor.java",
            "FlowConfigService.java",
            "FlowConfigStartupValidation.java");

    @Test
    void noStepOfTheValidationPathReachesForTheAssembledDescription() {
        List<Path> reaching = ProductionSources.matching(
                ProductionSources.all()
                        .filter(path -> VALIDATION_PATH.contains(path.getFileName().toString())),
                Pattern.compile("\\bFlowConfigDescription\\b"));

        assertThat(reaching)
                .as("the validation path must not consult the assembled description: it is a weaker"
                        + " description of the same document, and a second entry point is what FC-5"
                        + " exists to refuse")
                .isEmpty();
    }

    /**
     * И обратное: сама сборка ничего не проверяет. Она не компилирует схему и
     * никого ни к чему не применяет — иначе «описание» стало бы вторым местом,
     * где документ признаётся годным, на сервере.
     */
    @Test
    void theAssemblyValidatesNothing() throws Exception {
        String source = Files.readString(ProductionSources.repositoryRoot().resolve(
                "core/src/main/java/org/tasksyncronizer/core/flowconfig/FlowConfigDescription.java"));

        assertThat(source)
                .as("the assembly must not reach the validator library")
                .doesNotContain("com.networknt")
                .as("the assembly must not compile a schema — compiling one is what validation does")
                .doesNotContain("JsonSchemas.compile")
                .as("the assembly must apply no schema to any document")
                .doesNotContain("JsonSchemas.validate");
    }
}
