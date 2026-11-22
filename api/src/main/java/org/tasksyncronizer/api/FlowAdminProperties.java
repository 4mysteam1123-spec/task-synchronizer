package org.tasksyncronizer.api;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Настройки развёртывания для поверхности управления потоком.
 *
 * <p><b>Ни у одного из трёх свойств нет значения по умолчанию, кроме
 * выключенности.</b> Поверхность останавливает синхронизацию и заменяет
 * маппинги, а порт при неверном развёртывании оказывается там, где его не ждут:
 * обновление версии сервиса не должно само по себе открывать сетевой порт
 * (FAPI-10), а подняться с известным паролем — тот же класс дефекта, ради
 * которого поверхность выключена по умолчанию (FAPI-11).
 *
 * <p>Учётные данные здесь — <b>первый и единственный секрет, который носит
 * ядро</b>, и это именованное исключение из N10/D90–D91, а не их отмена:
 * никаких иных учётных данных ядро не несёт, и учётные данные коннекторов
 * по-прежнему принадлежат коннекторам.
 *
 * @param enabled      поднимать ли поверхность вообще
 * @param username     единственная учётная запись; ролей нет — различать пока
 *                     некого
 * @param passwordHash пароль в виде хеша с префиксом алгоритма
 *                     ({@code {bcrypt}$2a$…}), чтобы конфигурация развёртывания
 *                     не содержала его открытым текстом
 */
@ConfigurationProperties("tasksyncronizer.admin-api")
public record FlowAdminProperties(
        @DefaultValue("false") boolean enabled,
        String username,
        String passwordHash) {

    /** Ключ, которым поверхность включают. Написан один раз — его читают три места. */
    public static final String ENABLED_PROPERTY = "tasksyncronizer.admin-api.enabled";
}
