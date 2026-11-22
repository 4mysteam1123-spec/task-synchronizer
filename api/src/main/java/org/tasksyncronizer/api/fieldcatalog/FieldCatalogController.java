package org.tasksyncronizer.api.fieldcatalog;

import io.swagger.v3.oas.annotations.Operation;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import java.util.Objects;

/**
 * Каталог нативных полей одной системы, на чтение и только на чтение (FLD-5).
 *
 * <p>Поднимается вместе с остальной поверхностью, по её флагу (FAPI-10), и
 * закрыт её же аутентификацией (FAPI-11): второго флага веб-слоя эта
 * способность не заводит, поэтому записанный долг об обобщении FAPI-10 остаётся
 * нетронутым.
 *
 * <p><b>Записи нет.</b> Каталог объявляется развёртыванием и кладётся на узел
 * тем же способом, что и артефакт; путь, которым его можно было бы подменить по
 * HTTP, был бы способом подсунуть аналитику чужой перечень имён. Отсутствие
 * метода записи — и есть отказ (405), никакого отдельного отказа для этого
 * писать не нужно.
 *
 * <p>Вердикта каталог не выносит ни о каком документе (FLD-4): ответ несёт
 * признак того, что перечень против живой системы не проверялся, а сохранение и
 * проверка о каталоге не знают вовсе.
 */
@RestController
public class FieldCatalogController {

    static final String FIELD_CATALOGS = "/api/admin/field-catalogs";

    private final FieldCatalogs catalogs;

    public FieldCatalogController(FieldCatalogs catalogs) {
        this.catalogs = Objects.requireNonNull(catalogs, "catalogs");
    }

    /**
     * Три исхода в теле, а не в коде ответа: «каталога нет» — нормальное
     * состояние развёртывания, а не отказ, и отвечать на него 404 значило бы
     * сообщать вызывающему, что запрос не выполнен.
     */
    @Operation(summary = "The native field names declared for one system, with the catalog's signature",
            description = "Three outcomes, all of them answers: READ, NOT_DECLARED, UNREADABLE."
                    + " The list is never checked against the live system — the platform reads no"
                    + " external schema — and the answer says so.")
    @GetMapping(value = FIELD_CATALOGS + "/{connector}", produces = MediaType.APPLICATION_JSON_VALUE)
    public FieldCatalogView read(@PathVariable String connector) {
        return FieldCatalogView.of(connector, catalogs.outcomeFor(connector));
    }
}
