package org.tasksyncronizer.api;

import org.apache.commons.logging.Log;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.env.EnvironmentPostProcessor;
import org.springframework.boot.logging.DeferredLogFactory;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;
import org.springframework.util.StringUtils;

import org.springframework.core.io.support.SpringFactoriesLoader;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Держит веб-слой выключенным, пока развёртывание явно не включило хотя бы одну
 * HTTP-поверхность <b>и</b> не настроило базу данных (FAPI-10).
 *
 * <p><b>Любую поверхность, а не именно управление потоками.</b> Пока
 * HTTP-ресурс в артефакте был один, «его просит управление потоками» и «его
 * просит любая развёрнутая способность» совпадали; со вторым ресурсом они
 * расходятся, и жёсткая привязка к одной способности означала бы, что вторая
 * не может подняться, выставив собственную настройку. Список читается из
 * {@code spring.factories} через {@link DeployedHttpSurface}: постпроцессор окружения
 * отрабатывает раньше, чем существует контекст, поэтому бином такой список
 * быть не может.
 *
 * <p>Нужно, потому что тип приложения Spring Boot выводит из classpath: как
 * только этот модуль приносит сервлет-контейнер, всякий запуск артефакта
 * поднимал бы порт и оставался бы ждать запросов. Тогда {@code java -jar
 * app.jar} перестал бы быть смоук-проверкой N6, а обновление версии сервиса
 * само по себе открывало бы порт — то самое, чего FAPI-10 не допускает.
 *
 * <p>Живёт в этом модуле, а не в проводке: модуль, приносящий веб-слой, и
 * обязан отвечать за то, чтобы он не поднялся сам собой. Свойство
 * {@code spring.main.web-application-type} связывается со {@link
 * SpringApplication} уже <em>после</em> того, как отработали все
 * {@code EnvironmentPostProcessor}-ы, — поэтому запись отсюда успевает решить
 * тип приложения, а низший приоритет гарантирует, что к этому моменту
 * {@code application.properties} и переменные окружения уже прочитаны.
 *
 * <p>Условие на базу данных — то же, на котором стоит вся остальная проводка
 * ({@code OrchestrationConfiguration}, {@code FlowActivationConfiguration}):
 * поверхность без таблицы потоков управлять нечем, и подняться, чтобы отвечать
 * отказом на каждый запрос, хуже, чем не подниматься.
 */
public class WebLayerToggle implements EnvironmentPostProcessor, Ordered {

    private static final String WEB_APPLICATION_TYPE = "spring.main.web-application-type";
    private static final String DATASOURCE_URL = "spring.datasource.url";

    private final Log log;

    /**
     * Логгер берётся отложенным, а не статическим полем: постпроцессоры
     * окружения отрабатывают до того, как поднята система логирования, и
     * обычная строка отсюда пропала бы. {@link DeferredLogFactory} —
     * поддерживаемый для этого механизм: записи проигрываются, как только
     * логирование настроено.
     */
    public WebLayerToggle(DeferredLogFactory logs) {
        this.log = logs.getLog(WebLayerToggle.class);
    }

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        List<DeployedHttpSurface> wanted = surfacesAskedFor(environment);
        if (!wanted.isEmpty() && StringUtils.hasText(environment.getProperty(DATASOURCE_URL))) {
            return;
        }
        // Ровно один случай, в котором молчание было бы дефектом: оператор
        // попросил поверхность подняться, а она не поднимется. Сервис при этом
        // стартует чисто и ничего не слушает, так что без этой строки просьба
        // не оставляет следа нигде — и отказ старта из-за незаданных учётных
        // данных (FAPI-11.2), который оператор ожидал бы увидеть, тоже не
        // случится: бина, который его поднимает, при выключенном веб-слое нет.
        if (!wanted.isEmpty()) {
            log.warn(describe(wanted) + " enabled but " + DATASOURCE_URL + " is not set, so no web"
                    + " layer is started and no port is opened: a surface with no flow table has"
                    + " nothing to show and nothing to manage. Set the datasource, or turn the"
                    + " surface off with " + properties(wanted) + "=false");
        } else if (StringUtils.hasText(environment.getProperty(WEB_APPLICATION_TYPE))) {
            // Второй случай, в котором молчание стоило бы дорого: развёртывание
            // выставило тип приложения руками, и запись ниже это отменяет.
            log.warn(WEB_APPLICATION_TYPE + " is set to '"
                    + environment.getProperty(WEB_APPLICATION_TYPE) + "' but no HTTP surface of"
                    + " this artifact is enabled, so no web layer is started: a port with nothing"
                    + " behind it is what these settings exist to keep shut. Enable one of "
                    + everyProperty());
        }
        // addFirst, а не addLast: это не значение по умолчанию, а запрет.
        // Развёртывание, выставившее web-application-type руками и не
        // включившее поверхность, всё равно не поднимет порт, которому нечего
        // обслуживать, — но теперь узнаёт об этом из строки выше, а не по
        // отсутствию порта.
        environment.getPropertySources().addFirst(new MapPropertySource(
                "no-http-surface-enabled", Map.of(WEB_APPLICATION_TYPE, "none")));
    }

    /**
     * Поверхности, которых развёртывание попросило — по одной настройке на
     * способность, приносящую HTTP-ресурс.
     */
    private static List<DeployedHttpSurface> surfacesAskedFor(ConfigurableEnvironment environment) {
        return surfaces().stream()
                .filter(surface ->
                        environment.getProperty(surface.enabledProperty(), Boolean.class, false))
                .toList();
    }

    /**
     * Читается из {@code spring.factories}, а не собирается списком здесь:
     * способность, приносящая HTTP-ресурс, объявляет себя рядом со своим кодом,
     * иначе этот класс становится вторым местом, где перечислены поверхности, —
     * и расходится с первым ровно тогда, когда появляется третья.
     */
    private static List<DeployedHttpSurface> surfaces() {
        return SpringFactoriesLoader.forDefaultResourceLocation(WebLayerToggle.class.getClassLoader())
                .load(DeployedHttpSurface.class);
    }

    private static String describe(List<DeployedHttpSurface> surfaces) {
        return surfaces.stream().map(DeployedHttpSurface::describe)
                .collect(Collectors.joining(" and ")) + (surfaces.size() > 1 ? " are" : " is");
    }

    private static String everyProperty() {
        return properties(surfaces());
    }

    private static String properties(List<DeployedHttpSurface> surfaces) {
        return surfaces.stream().map(DeployedHttpSurface::enabledProperty)
                .collect(Collectors.joining(", "));
    }

    @Override
    public int getOrder() {
        // После загрузки конфигурации: решение принимается по тем же
        // значениям, которые увидит приложение, а не по одним лишь аргументам
        // командной строки.
        return Ordered.LOWEST_PRECEDENCE;
    }
}
