package org.tasksyncronizer.api;

import org.apache.commons.logging.Log;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.logging.DeferredLogFactory;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.tasksyncronizer.api.publicapi.PublicApiProperties;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * FAPI-10: условия, на которых веб-слой вообще поднимается, и то, что каждый
 * отказ его поднять слышен.
 *
 * <p>Над самим постпроцессором, а не над собранным приложением: инициализация
 * логирования Spring Boot сбрасывает контекст logback, поэтому appender,
 * повешенный тестом до запуска, к моменту проигрывания отложенных записей уже
 * отцеплен — «проверка» записи в собранном приложении была бы проверкой
 * ничего. Здесь фабрика логов передаётся тем же конструктором, которым её
 * передаёт Spring Boot.
 */
class WebLayerToggleTest {

    private static final String WEB_APPLICATION_TYPE = "spring.main.web-application-type";

    private final List<String> warnings = new ArrayList<>();

    @Test
    @DisplayName("FAPI-10: поверхность включена, источник данных не задан — веб-слой выключен, и это сказано")
    void anEnabledSurfaceWithNoDatasourceIsRefusedOutLoud() {
        ConfigurableEnvironment environment = environmentWith(Map.of(
                FlowAdminProperties.ENABLED_PROPERTY, "true"));

        toggle().postProcessEnvironment(environment, new SpringApplication());

        assertThat(environment.getProperty(WEB_APPLICATION_TYPE)).isEqualTo("none");
        assertThat(warnings)
                .as("сервис стартует чисто, ничего не слушает и ничего не пишет о поверхности,"
                        + " которую его просили поднять; незаданные учётные данные при этом тоже"
                        + " остаются неназванными — бина, чей отказ и составляет FAPI-11.2, при"
                        + " выключенном веб-слое не создаётся вовсе")
                .anySatisfy(warning -> assertThat(warning)
                        .contains("spring.datasource.url")
                        .contains(FlowAdminProperties.ENABLED_PROPERTY));
    }

    /**
     * FAPI-10.3, OPS-17.1: условие звучит как «его просит **любая** развёрнутая
     * способность». Пока HTTP-ресурс был один, это совпадало с «его просит
     * управление потоками»; со вторым ресурсом жёсткая привязка к первому
     * означала бы, что второй не может подняться, выставив собственную
     * настройку.
     */
    @Test
    @DisplayName("FAPI-10.3: веб-слой поднимается по просьбе консоли, без управления потоками")
    void anotherCapabilitysSurfaceBringsTheWebLayerUpOnItsOwn() {
        ConfigurableEnvironment environment = environmentWith(Map.of(
                ConsoleProperties.ENABLED_PROPERTY, "true",
                "spring.datasource.url", "jdbc:postgresql://localhost/x"));

        toggle().postProcessEnvironment(environment, new SpringApplication());

        assertThat(environment.getProperty(WEB_APPLICATION_TYPE))
                .as("не 'none': поверхность, которую попросили, обязана подняться")
                .isNotEqualTo("none");
    }

    @Test
    @DisplayName("PUB-1: веб-слой поднимается по просьбе одной публичной группы")
    void thePublicGroupBringsTheWebLayerUpOnItsOwn() {
        ConfigurableEnvironment environment = environmentWith(Map.of(
                PublicApiProperties.ENABLED_PROPERTY, "true",
                "spring.datasource.url", "jdbc:postgresql://localhost/x"));

        toggle().postProcessEnvironment(environment, new SpringApplication());

        assertThat(environment.getProperty(WEB_APPLICATION_TYPE))
                .as("развёртывание, включающее только публичную группу, поднимает порт")
                .isNotEqualTo("none");
    }

    @Test
    @DisplayName("FAPI-10: явно выставленный тип приложения перебивается, и молча это не делается")
    void anExplicitWebApplicationTypeIsOverriddenWithAWordAboutIt() {
        ConfigurableEnvironment environment = environmentWith(Map.of(
                WEB_APPLICATION_TYPE, "servlet"));

        toggle().postProcessEnvironment(environment, new SpringApplication());

        assertThat(environment.getProperty(WEB_APPLICATION_TYPE))
                .as("это не значение по умолчанию, а запрет: порт, которому нечего обслуживать,"
                        + " и есть то, ради чего поверхность выключена по умолчанию")
                .isEqualTo("none");
        assertThat(warnings)
                .as("отменять явную настройку развёртывания молча — хуже, чем отменять её")
                .anySatisfy(warning -> assertThat(warning).contains(WEB_APPLICATION_TYPE));
    }

    @Test
    @DisplayName("FAPI-10: включённая поверхность с базой данных веб-слой не трогает")
    void anEnabledSurfaceWithADatabaseIsLeftAlone() {
        ConfigurableEnvironment environment = environmentWith(Map.of(
                FlowAdminProperties.ENABLED_PROPERTY, "true",
                "spring.datasource.url", "jdbc:postgresql://localhost:5432/tasksyncronizer"));

        toggle().postProcessEnvironment(environment, new SpringApplication());

        assertThat(environment.getProperty(WEB_APPLICATION_TYPE)).isNull();
        assertThat(warnings).isEmpty();
    }

    @Test
    @DisplayName("FAPI-10.1: обычный запуск без настроек порт не открывает и шума не поднимает")
    void anOrdinaryStartOpensNoPortAndSaysNothing() {
        ConfigurableEnvironment environment = environmentWith(Map.of());

        toggle().postProcessEnvironment(environment, new SpringApplication());

        assertThat(environment.getProperty(WEB_APPLICATION_TYPE)).isEqualTo("none");
        assertThat(warnings)
                .as("никто ничего не просил, поэтому и сообщать не о чем: предупреждение на каждом"
                        + " java -jar app.jar перестало бы читаться первым же днём")
                .isEmpty();
    }

    private WebLayerToggle toggle() {
        return new WebLayerToggle(recordingLogs());
    }

    private static ConfigurableEnvironment environmentWith(Map<String, Object> properties) {
        StandardEnvironment environment = new StandardEnvironment();
        environment.getPropertySources().addFirst(new MapPropertySource("test", properties));
        return environment;
    }

    /** Фабрика логов той же формы, что передаёт Spring Boot, — записывающая WARN'ы в список. */
    private DeferredLogFactory recordingLogs() {
        Log recording = (Log) Proxy.newProxyInstance(
                getClass().getClassLoader(),
                new Class<?>[] {Log.class},
                (proxy, method, args) -> {
                    if ("warn".equals(method.getName()) && args != null && args.length > 0) {
                        warnings.add(String.valueOf(args[0]));
                    }
                    return method.getReturnType() == boolean.class ? Boolean.TRUE : null;
                });
        return destination -> recording;
    }
}
