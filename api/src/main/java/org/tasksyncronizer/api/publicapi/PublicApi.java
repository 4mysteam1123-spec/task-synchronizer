package org.tasksyncronizer.api.publicapi;

import io.swagger.v3.oas.models.info.Info;
import org.springdoc.core.models.GroupedOpenApi;

/**
 * Адреса публичной группы (PUB-7): версия контракта — часть пути, и следующая
 * версия отдаётся рядом с прежней, а не вместо неё.
 */
public final class PublicApi {

    /** Корень всех версий группы — то, что открывает цепочка фильтров. */
    public static final String ROOT = "/api/public";

    /** Пути версии {@code v1}. */
    public static final String PREFIX = ROOT + "/v1";

    /** Имя группы springdoc и последний сегмент адреса её описания. */
    public static final String GROUP = "public";

    /** Машиночитаемое описание контракта группы (PUB-2.4). */
    public static final String DESCRIPTION = "/v3/api-docs/" + GROUP;

    /**
     * Правила совместимости версии — в описании контракта, потому что по нему
     * потребитель пишет клиента (PUB-7).
     */
    static final String COMPATIBILITY = "Публичная группа: чтения для других сервисов организации,"
            + " без аутентификации. Номер версии — часть пути.\n\n"
            + "**Совместимость `v1`.** В пределах версии появляются только изменения, которые клиент,"
            + " написанный по этому описанию, обязан переносить: новое поле ответа и новое значение"
            + " закрытого множества состояний (`pairState`, `flowState`). Клиент обязан терпеть"
            + " незнакомые поля и незнакомые значения состояний. Удаление или переименование поля,"
            + " смена его типа или смысла, смена смысла параметра и новый обязательный параметр"
            + " выходят только новой версией — путём `/api/public/v2/…`, отдаваемым рядом с `v1`,"
            + " а не правкой `v1`.";

    private PublicApi() {
    }

    /**
     * Описание контракта одной группы — отдельно от описания закрытых
     * поверхностей, и без их путей (PUB-2.4).
     */
    public static GroupedOpenApi description() {
        return GroupedOpenApi.builder()
                .group(GROUP)
                .pathsToMatch(ROOT + "/**")
                .addOpenApiCustomizer(openApi -> openApi.info(new Info()
                        .title("Task Syncronizer — публичный API")
                        .version("v1")
                        .description(COMPATIBILITY)))
                .build();
    }
}
