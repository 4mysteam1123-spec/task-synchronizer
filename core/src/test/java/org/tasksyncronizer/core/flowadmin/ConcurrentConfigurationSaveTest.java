package org.tasksyncronizer.core.flowadmin;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.jooq.DSLContext;
import org.jooq.ExecuteContext;
import org.jooq.ExecuteListener;
import org.jooq.ExecuteType;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.activation.FlowActivation;
import org.tasksyncronizer.core.connector.InMemoryConnector;
import org.tasksyncronizer.core.flowconfig.AbstractFlowConfigPostgresTest;
import org.tasksyncronizer.core.flowconfig.DeployedConnectors;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.flowconfig.FlowConfigService;
import org.tasksyncronizer.core.flowconfig.FlowConfigValidator;
import org.tasksyncronizer.core.flowconfig.SectionSchemaRegistry;
import org.tasksyncronizer.core.initialload.Connectors;
import org.tasksyncronizer.core.orchestration.FlowJobKind;
import org.tasksyncronizer.core.orchestration.FlowJobScheduler;
import org.tasksyncronizer.core.pair.EntityPairRepository;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Clock;
import java.time.Duration;
import java.time.ZoneOffset;
import java.util.EnumMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.InstanceOfAssertFactories.type;

/**
 * FAPI-7.1: настоящая гонка двух сохранений одного потока — второе началось до
 * фиксации первого.
 *
 * <p>Гонка построена, а не выиграна ожиданием: проигрывающее сохранение
 * останавливается ровно перед своей записью, победитель проходит целиком и
 * фиксируется, и только потом запись выполняется — против версии, которой уже
 * нет. Так проверяется именно упорядочивание по версии, а не то, кому повезло
 * с планировщиком потоков ОС.
 */
class ConcurrentConfigurationSaveTest extends AbstractFlowConfigPostgresTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private DSLContext dsl;
    private FlowJobScheduler scheduler;

    @BeforeEach
    void setUp() {
        dsl = DSL.using(dataSource(), SQLDialect.POSTGRES);
        scheduler = FlowJobScheduler.create(dataSource(), new EnumMap<>(FlowJobKind.class));
    }

    @AfterEach
    void close() {
        scheduler.close();
    }

    @Test
    @DisplayName("FAPI-7.1: одно сохранение принято, второе отклонено с указанием на конкурентную запись")
    void theSaveThatStartedBeforeTheOtherCommittedIsRefusedRatherThanLost() {
        FlowLifecycleService loser = lifecycleOver(dsl);
        UUID flowId = ((FlowAdminOutcome.Created) loser.create()).flowId();

        AtomicBoolean raced = new AtomicBoolean();
        // Проигрывающее сохранение уже прочитало версию 0 и вот-вот запишет.
        // Победитель проходит здесь целиком — его транзакция независима, и
        // строка ещё никем не заперта, потому что до этого места выполнялись
        // только чтения.
        DSLContext losing = DSL.using(dsl.configuration().derive(new ExecuteListener() {
            @Override
            public void executeStart(ExecuteContext ctx) {
                // Первая запись проигрывающей транзакции и есть её
                // сравнение-с-присвоением по версии: до неё выполнялись только
                // чтения. Тип операции, а не текст SQL, — чтобы условие не
                // зависело от того, как jOOQ отрендерит имя таблицы.
                if (ctx.type() == ExecuteType.WRITE && raced.compareAndSet(false, true)) {
                    assertThat(lifecycleOver(dsl).saveConfiguration(flowId, document(winner())))
                            .isInstanceOf(FlowAdminOutcome.ConfigurationSaved.class);
                }
            }
        }));

        FlowAdminOutcome refused = lifecycleOver(losing).saveConfiguration(flowId, document(loserDoc()));

        assertThat(raced).as("гонка построена: победитель зафиксировался внутри чужой транзакции").isTrue();
        assertThat(refused)
                .asInstanceOf(type(FlowAdminOutcome.ConcurrentSave.class))
                .satisfies(conflict -> {
                    assertThat(conflict.reason()).isEqualTo("CONCURRENT_SAVE");
                    assertThat(conflict.currentVersion()).isEqualTo(1L);
                });
        assertThat(lifecycleOver(dsl).configurationOf(flowId))
                .as("ни один из документов не теряется беззвучно: сохранён победитель, и его версия"
                        + " названа проигравшему")
                .hasValueSatisfying(stored -> {
                    assertThat(stored.document()).isEqualTo(document(winner()));
                    assertThat(stored.version()).isEqualTo(1L);
                });
        assertThat(lifecycleOver(dsl).revisionsOf(flowId))
                .as("история пополняется принятыми сохранениями, и только ими")
                .hasSize(1);
    }

    private FlowLifecycleService lifecycleOver(DSLContext context) {
        FlowConfigRepository configs = new FlowConfigRepository();
        FlowConfigValidator validator =
                new FlowConfigValidator(SectionSchemaRegistry.empty(), DeployedConnectors.unknown());
        return new FlowLifecycleService(
                context,
                configs,
                new FlowConfigService(context, configs, validator),
                new FlowStateRepository(),
                new FlowConfigRevisionRepository(Clock.system(ZoneOffset.UTC)),
                new EntityPairRepository(),
                new FlowActivation(
                        context,
                        configs,
                        scheduler,
                        Connectors.of(Map.of("sferaTasks", InMemoryConnector.builder().build())),
                        Duration.ofMinutes(3),
                        Duration.ofMinutes(1)),
                scheduler);
    }

    private static String winner() {
        return """
                {"sides": {"A": {"connector": "sferaTasks", "own": true},
                           "B": {"connector": "someTracker"}},
                 "selections": {"won": {}}}""";
    }

    private static String loserDoc() {
        return """
                {"sides": {"A": {"connector": "sferaTasks", "own": true},
                           "B": {"connector": "someTracker"}},
                 "selections": {"lost": {}}}""";
    }

    private static JsonNode document(String json) {
        try {
            return MAPPER.readTree(json);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
