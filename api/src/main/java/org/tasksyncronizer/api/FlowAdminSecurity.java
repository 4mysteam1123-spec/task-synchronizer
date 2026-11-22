package org.tasksyncronizer.api;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.util.StringUtils;
import org.tasksyncronizer.api.publicapi.PublicApi;

import java.io.IOException;
import java.util.Set;

/**
 * Аутентификация поверхности управления: одна учётная запись, без значений по
 * умолчанию, пароль — хешем (FAPI-11).
 *
 * <p>Аутентификация нужна не «для порядка»: поверхность останавливает
 * синхронизацию и заменяет маппинги, а порт при неверном развёртывании
 * оказывается там, где его не ждут. Учётных записей одна — роли различали бы
 * тех, кого пока некого различать.
 *
 * <p><b>При включённой поверхности и незаданных учётных данных сервис не
 * стартует.</b> Подняться с известным паролем — тот же класс дефекта, ради
 * которого поверхность выключена по умолчанию, и «отказать в старте» — это
 * единственный отказ, который оператор не может не заметить.
 *
 * <p>TLS платформа не настраивает: он терминируется обратным прокси. Следствие
 * названо в {@code docs/deployment.md} прямо — basic поверх plain HTTP есть
 * пароль открытым текстом на всём пути, — а не заменено рекомендацией.
 */
public final class FlowAdminSecurity {

    /**
     * Префиксы статических ресурсов браузерной оболочки (FAPI-11.4): её
     * собственные файлы и редактор, которым она правит документ (Р2). Ни один
     * из них не несёт факта о потоке — оба отданы этим же процессом статикой,
     * без бина и без своей цепочки фильтров (Р1, Р6), — поэтому оба отдаются
     * анонимно.
     */
    private static final String[] SHELL_RESOURCE_PREFIXES = {"/ui/**", "/webjars/**"};

    /**
     * Идентификаторы кодировщиков {@code DelegatingPasswordEncoder}, которые
     * ничего не хешируют: значение после префикса и есть пароль.
     */
    private static final Set<String> PLAIN_TEXT_ENCODERS = Set.of("noop");

    private FlowAdminSecurity() {
    }

    /** Идентификатор алгоритма из префикса {@code {id}} — то, по чему кодировщик выбирается. */
    private static String encoderIdOf(String hash) {
        return hash.substring(1, hash.indexOf('}'));
    }

    /**
     * Единственная учётная запись развёртывания.
     *
     * @throws IllegalStateException если поверхность включена, а учётные данные
     *         не заданы или пароль передан не хешем — то есть в тех случаях,
     *         когда сервис обязан не стартовать (FAPI-11.2)
     */
    public static UserDetailsService singleAccount(FlowAdminProperties properties) {
        if (!StringUtils.hasText(properties.username())) {
            throw new IllegalStateException(
                    "The flow-admin surface is enabled but tasksyncronizer.admin-api.username is not set."
                            + " The surface has no default account: set the username and password hash,"
                            + " or turn the surface off with "
                            + FlowAdminProperties.ENABLED_PROPERTY + "=false");
        }
        String hash = properties.passwordHash();
        if (!StringUtils.hasText(hash)) {
            throw new IllegalStateException(
                    "The flow-admin surface is enabled but tasksyncronizer.admin-api.password-hash is"
                            + " not set. The surface has no default password: starting with a known one"
                            + " is the very defect it is disabled by default to avoid");
        }
        if (!hash.startsWith("{") || !hash.contains("}")) {
            throw new IllegalStateException(
                    "tasksyncronizer.admin-api.password-hash must be a hash carrying its algorithm"
                            + " prefix, e.g. {bcrypt}$2a$10$… — a value without one is either a plain"
                            + " text password in the deployment's configuration or a hash no encoder"
                            + " can read, and both are found only when a request is refused");
        }
        if (PLAIN_TEXT_ENCODERS.contains(encoderIdOf(hash))) {
            // Иначе проверка выше пропускает ровно то, что отказывается
            // принимать: {noop}пароль несёт префикс алгоритма, а алгоритм этот
            // — NoOpPasswordEncoder, то есть сравнение с паролем открытым
            // текстом прямо из конфигурации развёртывания (FAPI-11.2). По
            // имени кодировщика, а не списком разрешённых: набор идентификаторов
            // DelegatingPasswordEncoder пополняется, и белый список отказывал бы
            // развёртыванию, назвавшему настоящий алгоритм, которого мы не
            // перечислили.
            throw new IllegalStateException(
                    "tasksyncronizer.admin-api.password-hash names the '" + encoderIdOf(hash)
                            + "' encoder, which does not hash anything: the value after the prefix is"
                            + " the password itself, in the deployment's configuration. Use a real"
                            + " hash, e.g. {bcrypt}$2a$10$…");
        }
        return new InMemoryUserDetailsManager(User.withUsername(properties.username())
                .password(hash)
                .roles("FLOW_ADMIN")
                .build());
    }

    /**
     * Читает пароль по префиксу алгоритма, который несёт сам хеш, — так
     * развёртывание может сменить алгоритм, не меняя кода, и старый хеш
     * продолжает читаться.
     */
    public static PasswordEncoder passwordEncoder() {
        return PasswordEncoderFactories.createDelegatingPasswordEncoder();
    }

    /**
     * Каждый путь, несущий факт о потоке — включая чтение и описание
     * контракта — требует аутентификации (FAPI-11.1); статические ресурсы
     * браузерной оболочки не несут ни одного такого факта и отдаются
     * анонимно (FAPI-11.4).
     *
     * <p>Сессии нет: каждый запрос предъявляет учётные данные сам. Отказ в
     * аутентификации не несёт вызов {@code WWW-Authenticate} (FAPI-11.3):
     * браузер, ответивший на такой вызов, запомнил бы учётные данные и
     * прикладывал бы их к любому запросу к этому развёртыванию сам — включая
     * запрос, вызванный чужой страницей, — то есть «окружающие» учётные
     * данные того же класса, что cookie. Клиент, предъявляющий их упреждающе
     * (в том числе {@code curl -u}), при этом продолжает работать без
     * изменений: заголовок убран из <em>отказа</em>, а не из механизма
     * проверки предъявленных учётных данных.
     *
     * <p>Отсюда же держится отключение CSRF: раньше оно опиралось на то, что
     * среди клиентов нет браузера, — теперь браузерная оболочка есть, но
     * учётные данные она предъявляет сама через собственную форму входа
     * (Р5), и убранный вызов выше — то, что не даёт браузеру закешировать их
     * как окружающие. Перезагрузку страницы они переживают в {@code
     * sessionStorage} вкладки (UI-3.3), и довод от этого не слабеет: это
     * хранилище браузер к запросам не прикладывает, его читает только сама
     * оболочка. Защищать по-прежнему нечего: ни cookie, ни сессии,
     * которые браузер мог бы приложить к чужому запросу, нет, а включённый
     * CSRF на машинном API отвергал бы всякий {@code PUT} без токена, за
     * которым некуда сходить.
     */
    public static SecurityFilterChain chain(HttpSecurity http) throws Exception {
        return http
                .authorizeHttpRequests(requests -> requests
                        .requestMatchers(SHELL_RESOURCE_PREFIXES).permitAll()
                        .anyRequest().authenticated())
                .httpBasic(basic -> basic.authenticationEntryPoint(FlowAdminSecurity::refuseWithoutChallenge))
                .sessionManagement(sessions ->
                        sessions.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .csrf(csrf -> csrf.disable())
                .build();
    }

    /**
     * Публичная группа (D148, PUB-2): её пути и описание её контракта —
     * анонимно, при любой комбинации включённых поверхностей.
     *
     * <p><b>Отдельной цепочкой, а не {@code permitAll} в {@link #chain}.</b>
     * Базовый фильтр стоит раньше проверки доступа и на заголовке
     * {@code Authorization: Basic} с неверными данными отвечает {@code 401},
     * не доходя до {@code permitAll} (измерено, design Р3). Открытость
     * зависела бы тогда от того, прикладывает ли шлюз вызывающего свои
     * учётные данные, — и проявлялась бы только в развёртывании с закрытыми
     * поверхностями, то есть там, где её не проверяют руками. В этой цепочке
     * ни одного фильтра аутентификации нет, поэтому заголовок любой схемы
     * здесь не читается вовсе.
     *
     * <p>Бин этой цепочки обязан стоять раньше {@link #chain} и {@link
     * #denyAllChain}: цепочка без {@code securityMatcher} забирает всё.
     */
    public static SecurityFilterChain publicChain(HttpSecurity http) throws Exception {
        return http
                .securityMatcher(PublicApi.ROOT + "/**", PublicApi.DESCRIPTION)
                .authorizeHttpRequests(requests -> requests.anyRequest().permitAll())
                .sessionManagement(sessions ->
                        sessions.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .csrf(csrf -> csrf.disable())
                .build();
    }

    /**
     * Развёртывание, включившее только публичную группу (PUB-1.2): всё, что не
     * забрала {@link #publicChain}, отклоняется — включая статику оболочки,
     * которой без её поверхностей нечего показывать.
     *
     * <p>Без учётной записи и без механизма аутентификации: закрытых
     * поверхностей здесь нет, и заводить ради отказа учётную запись — ровно
     * то, чего требование не допускает.
     */
    public static SecurityFilterChain denyAllChain(HttpSecurity http) throws Exception {
        return http
                .authorizeHttpRequests(requests -> requests.anyRequest().denyAll())
                .sessionManagement(sessions ->
                        sessions.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .csrf(csrf -> csrf.disable())
                .build();
    }

    /**
     * 401 без {@code WWW-Authenticate} (FAPI-11.3) — в отличие от {@link
     * org.springframework.security.web.authentication.www.BasicAuthenticationEntryPoint},
     * который заголовок как раз ставит. Проверка предъявленных учётных
     * данных этим не затрагивается: точка входа вызывается только на отказе.
     */
    private static void refuseWithoutChallenge(
            HttpServletRequest request, HttpServletResponse response, AuthenticationException authException)
            throws IOException {
        response.sendError(HttpServletResponse.SC_UNAUTHORIZED);
    }
}
