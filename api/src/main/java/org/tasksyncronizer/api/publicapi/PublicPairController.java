package org.tasksyncronizer.api.publicapi;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.tasksyncronizer.api.ApiError;
import org.tasksyncronizer.core.flowconfig.DeployedConnectors;
import org.tasksyncronizer.core.pairinspection.PublicPairLookup;

import java.util.Objects;

/**
 * Поиск пары для других сервисов организации (PUB-3 — PUB-6).
 *
 * <p><b>Открыт без аутентификации</b> (D148, PUB-2), но собственной цепочки
 * фильтров не приносит: какие пути анонимны, объявляет только модуль, владеющий
 * цепочкой, — {@code FlowAdminSecurity}.
 *
 * <p>Оба отказа проверяются до чтения: неизвестное имя системы — через тот же
 * порт, по которому путь сохранения узнаёт развёрнутые коннекторы, и пустой
 * ответ на опечатку в имени читался бы как «такой записи нет» (PUB-3.2).
 *
 * <p><b>Оба параметра обязательны, хотя {@code @RequestParam} их таковыми не
 * объявляет.</b> Отсутствующий параметр отклоняет сам метод, своим кодом
 * причины, — иначе его отклонил бы Spring, и {@code ApiErrors} вывел бы код
 * из статуса: {@code BAD_REQUEST} вместо {@code UNKNOWN_SYSTEM} или
 * {@code EMPTY_IDENTIFIER} (PUB-3.2, PUB-3.3). Контракт поэтому
 * объявляет обязательность отдельно, через {@code @Parameter}: описание,
 * порождённое из {@code required = false}, разрешало бы клиенту не слать то,
 * без чего ответ всегда {@code 400} (PUB-3).
 *
 * <p><b>Тела ответов объявлены так же — отдельно от сигнатуры.</b> Метод
 * возвращает {@code ResponseEntity<?>}, потому что {@code 200} и {@code 400}
 * несут разные тела, и из такого типа springdoc выводит голый {@code object}:
 * описание, по которому структуру ответа не узнать.
 */
@RestController
public class PublicPairController {

    static final String PAIRS = PublicApi.PREFIX + "/pairs";

    private final PublicPairLookup lookup;
    private final DeployedConnectors deployed;

    public PublicPairController(PublicPairLookup lookup, DeployedConnectors deployed) {
        this.lookup = Objects.requireNonNull(lookup, "lookup");
        this.deployed = Objects.requireNonNull(deployed, "deployed");
    }

    @Operation(summary = "Найти пары записи по системе и её идентификатору в этой системе",
            description = "Ищет идентификатор только на той стороне потока, которую обслуживает"
                    + " коннектор `system`, во всех потоках развёртывания. Ответ всегда `200`,"
                    + " в том числе пустой: одна запись законно спарена в нескольких потоках."
                    + " Каждый элемент — поток, его желаемое состояние (`ACTIVE`/`STOPPED`),"
                    + " состояние пары и момент входа в него, и номера записи по системам;"
                    + " система без номера отдаётся с `id: null`. Имя системы в `ids` не обязано"
                    + " быть уникальным: поток, у которого обе стороны обслуживает один коннектор,"
                    + " отдаёт два номера под одним именем.\n\n"
                    + "Клиент обязан принимать значение `pairState` и `flowState`, которого не"
                    + " знает: множества закрыты в каждой версии платформы, но расширяются, и это"
                    + " совместимость версии не ломает. Пара, ставшая надгробием, отдаётся как"
                    + " `DELETED`, пока её строка существует, и пропадает из ответа после очистки"
                    + " надгробия.\n\n"
                    + "**Пустой ответ не означает отсутствия проблемы.** Запись без пары может"
                    + " стоять за открытым инцидентом — неоднозначным сопоставлением,"
                    + " неподтверждённым созданием, отказом в правах, — которого этот метод не"
                    + " показывает: разбор инцидентов — за консолью оператора.\n\n"
                    + "`400 UNKNOWN_SYSTEM` — имя системы не известно развёртыванию;"
                    + " `400 EMPTY_IDENTIFIER` — идентификатор пуст или не задан.")
    @ApiResponse(responseCode = "200",
            description = "Найденные пары записи; пустой список, если пары нет ни в одном потоке",
            content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                    schema = @Schema(implementation = PublicPairsView.class)))
    @ApiResponse(responseCode = "400",
            description = "Вопрос задан неправильно; `reason` — `UNKNOWN_SYSTEM`, если имя системы"
                    + " не известно развёртыванию или не задано, и `EMPTY_IDENTIFIER`, если"
                    + " идентификатор пуст или не задан",
            content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                    schema = @Schema(implementation = ApiError.class)))
    @GetMapping(PAIRS)
    public ResponseEntity<?> find(
            @Parameter(required = true,
                    description = "Имя коннектора, под которым развёртывание обслуживает систему")
            @RequestParam(required = false) String system,
            @Parameter(required = true,
                    description = "Идентификатор записи в этой системе; пробелы по краям отбрасываются")
            @RequestParam(required = false) String identifier) {

        if (identifier == null || identifier.isBlank()) {
            return ResponseEntity.badRequest().body(ApiError.of("EMPTY_IDENTIFIER",
                    "The identifier of the record to look up is empty"));
        }
        if (system == null || !deployed.knows(system)) {
            return ResponseEntity.badRequest().body(ApiError.of("UNKNOWN_SYSTEM",
                    "No connector named '" + system + "' is deployed here; name the system by the"
                            + " connector name this deployment serves it under"));
        }
        return ResponseEntity.ok(PublicPairsView.of(lookup.find(system, identifier).stream()
                .map(PublicPairView::of)
                .toList()));
    }
}
