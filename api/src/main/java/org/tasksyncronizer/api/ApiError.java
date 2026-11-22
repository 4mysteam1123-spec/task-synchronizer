package org.tasksyncronizer.api;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;
import org.tasksyncronizer.core.flowadmin.FlowAdminOutcome;
import org.tasksyncronizer.core.flowconfig.ConfigViolation;

import java.util.List;

import static io.swagger.v3.oas.annotations.media.Schema.RequiredMode.REQUIRED;

/**
 * Отказ в машиночитаемом виде (FAPI-6).
 *
 * <p>{@code reason} — код, по которому вызывающий отличает «исправить документ»
 * от «остановить поток», «починить развёртывание» и «повторить позже», не
 * разбирая текст сообщения. Код приходит из {@link FlowAdminOutcome.Refusal} и
 * здесь не изобретается: одно отображение исходов в коды, а не одно на
 * операцию.
 *
 * @param message человекочитаемое пояснение — для журнала и для человека, а не
 *                для ветвления
 * @param violations все нарушения валидации, а не первое из них (FAPI-3.3);
 *                отсутствует у отказов, к валидации не относящихся
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ApiError(
        @Schema(requiredMode = REQUIRED,
                description = "Код причины отказа — то, по чему вызывающий ветвится")
        String reason,
        @Schema(requiredMode = REQUIRED,
                description = "Пояснение для человека и журнала; ветвиться по нему не следует")
        String message,
        @Schema(description = "Все нарушения валидации документа потока; у отказов, к валидации"
                + " не относящихся, поле отсутствует")
        List<Violation> violations) {

    /**
     * Публично, а не по-пакетному: тело ошибки принадлежит веб-слою целиком, а
     * не одной поверхности (OPS-17.1), и способность, живущая в своём пакете —
     * каталог полей, пробный прогон, — отвечает тем же телом, а не своим
     * похожим.
     */
    public static ApiError of(String reason, String message) {
        return new ApiError(reason, message, null);
    }

    public static ApiError ofViolations(
            String reason, String message, List<ConfigViolation> violations) {
        return new ApiError(reason, message,
                violations.stream().map(Violation::of).toList());
    }

    /**
     * Одно нарушение валидации: где именно в документе и что не так.
     *
     * <p>Собственный тип, а не {@link ConfigViolation} напрямую: форма
     * нарушения на проводе — часть контракта поверхности, и переименование поля
     * во внутреннем типе не должно молча менять то, что читает вызывающий.
     *
     * @param source откуда нарушение — конверт документа или ключ секции
     */
    public record Violation(String source, String path, String message) {

        static Violation of(ConfigViolation violation) {
            return new Violation(violation.source(), violation.path(), violation.message());
        }
    }
}
