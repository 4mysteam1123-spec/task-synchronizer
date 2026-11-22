package org.tasksyncronizer.api;

/**
 * Ответ на проверку документа без сохранения, когда нарушений нет (FAPI-13.1).
 *
 * <p>Отклонённая проверка не отдаёт этот тип: она отвечает тем же телом, что и
 * отклонённое сохранение — {@link ApiError} со всеми нарушениями (FAPI-13.2) —
 * той же формой, что и обычный отказ валидации, чтобы оболочка показывала обе
 * проверки одним кодом (UI-5).
 */
public record ValidationView(boolean valid) {

    public static final ValidationView VALID = new ValidationView(true);
}
