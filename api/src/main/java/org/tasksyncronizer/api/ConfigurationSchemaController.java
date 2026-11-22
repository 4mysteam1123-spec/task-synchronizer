package org.tasksyncronizer.api;

import io.swagger.v3.oas.annotations.Operation;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.tasksyncronizer.core.flowconfig.FlowConfigDescription;
import org.tasksyncronizer.core.flowconfig.SectionSchemaRegistry;

import java.util.Objects;

/**
 * Описание конфигурационного документа этого развёртывания (FAPI-15): конверт
 * со вставленными в него схемами всех зарегистрированных секций — как одна
 * JSON Schema документа целиком — и перечень мест, где ожидается нативное имя
 * поля внешней системы.
 *
 * <p><b>Не проверка.</b> Чтение описания ничего не валидирует и ничего не
 * меняет; отданная схема ни к одному документу не применяется — ни здесь, ни у
 * того, кто её получил. Вердикт о документе по-прежнему выносит один путь
 * сохранения и проверки (FAPI-3, FAPI-13), и только он.
 *
 * <p>Относится к развёртыванию, а не к потоку: путь не называет потока, а
 * контроллер не знает службы жизненного цикла вовсе — зависеть от сохранённого
 * документа ему не на чем.
 *
 * <p>Поверхность знает про секции ровно одно: что они есть в реестре.
 * Способность, зарегистрировавшая свою секцию, попадает в описание, не правя
 * этот файл (FAPI-15.2).
 */
@RestController
public class ConfigurationSchemaController {

    static final String CONFIGURATION_SCHEMA = "/api/admin/configuration-schema";

    private final SectionSchemaRegistry registry;

    public ConfigurationSchemaController(SectionSchemaRegistry registry) {
        this.registry = Objects.requireNonNull(registry, "registry");
    }

    /**
     * Собирается на каждый запрос, а не один раз при старте: описание читают
     * редко (открытие редактора), а закешированное на поле было бы вторым
     * представлением реестра, живущим своей жизнью.
     */
    @Operation(summary = "The shape of a flow's configuration document in this deployment",
            description = "One JSON Schema of the whole document, assembled from the same section"
                    + " registry validation goes through. It is a description, not a check: nothing"
                    + " is validated against it.")
    @GetMapping(value = CONFIGURATION_SCHEMA, produces = MediaType.APPLICATION_JSON_VALUE)
    public DocumentDescriptionView read() {
        FlowConfigDescription description = FlowConfigDescription.of(registry);
        return new DocumentDescriptionView(description.schema(), description.nativeFieldLocations());
    }
}
