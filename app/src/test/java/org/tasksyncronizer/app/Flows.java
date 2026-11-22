package org.tasksyncronizer.app;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.context.ApplicationContext;
import org.tasksyncronizer.core.flowadmin.FlowAdminOutcome;
import org.tasksyncronizer.core.flowadmin.FlowLifecycleService;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Заведение потока в тестах — тремя обращениями, которыми его заводит
 * поверхность: создать, подать документ, запустить (FAPI-2, FAPI-3, FAPI-4).
 *
 * <p>Здесь, а не в каждом тесте по-своему: активация больше не принимает
 * документ (FA-1), и порядок этих трёх шагов — свойство, а не удобство. Тест,
 * повторяющий его руками, повторил бы и ошибку в нём.
 */
final class Flows {

    private Flows() {
    }

    /** Пустой поток: строка есть, конфигурации нет, в расписании ничего нет. */
    static UUID create(ApplicationContext context) {
        FlowAdminOutcome outcome = lifecycle(context).create();
        assertThat(outcome).isInstanceOf(FlowAdminOutcome.Created.class);
        return ((FlowAdminOutcome.Created) outcome).flowId();
    }

    /** Подача документа через валидирующий путь сохранения; исход возвращается как есть. */
    static FlowAdminOutcome configure(ApplicationContext context, UUID flowId, JsonNode document) {
        return lifecycle(context).saveConfiguration(flowId, document);
    }

    static FlowAdminOutcome start(ApplicationContext context, UUID flowId) {
        return lifecycle(context).start(flowId);
    }

    static FlowAdminOutcome stop(ApplicationContext context, UUID flowId) {
        return lifecycle(context).stop(flowId);
    }

    /**
     * Три шага разом, для теста, которому нужен работающий поток, а не путь к
     * нему. Оба исхода проверяются: поток, чей документ отвергли, дальше не
     * запускается, и тест не должен узнавать об этом по пустому расписанию.
     */
    static UUID started(ApplicationContext context, JsonNode document) {
        UUID flowId = create(context);
        assertThat(configure(context, flowId, document))
                .isInstanceOf(FlowAdminOutcome.ConfigurationSaved.class);
        assertThat(start(context, flowId)).isInstanceOf(FlowAdminOutcome.Started.class);
        return flowId;
    }

    private static FlowLifecycleService lifecycle(ApplicationContext context) {
        return context.getBean(FlowLifecycleService.class);
    }
}
