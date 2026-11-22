package org.tasksyncronizer.ui;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Вход, переживающий перезагрузку страницы (UI-3.3…UI-3.5): где оболочка
 * помнит принятые учётные данные, когда забывает их и чего при этом не делает.
 *
 * <p>Дефект здесь тих в обе стороны. Вход, записанный не туда — в
 * {@code localStorage} или в cookie, — работает так же, и отличается только
 * тем, что переживает закрытие вкладки или прикладывается браузером к чужим
 * запросам сам (FAPI-11.3). А вход, не забытый выходом, виден лишь тому, кто
 * после «Выйти» нажмёт F5.
 */
class ShellSignInTest {

    private static final String FLOWS = "[{\"flowId\":\"aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa\","
            + "\"desiredState\":\"STOPPED\",\"configured\":true,\"configVersion\":7,\"schedule\":[]}]";

    private static final String BASIC = "Basic " + Base64.getEncoder()
            .encodeToString("operator:test-only-password".getBytes(StandardCharsets.UTF_8));

    @Test
    @DisplayName("UI-3.3: перезагрузка страницы открывает стартовый экран без формы входа и с теми же учётными данными")
    void reloadingThePageKeepsTheOperatorSignedIn() {
        try (BrowserlessShell before = aDeployment().loaded().loggedIn();
             BrowserlessShell after = before.reloaded()) {

            assertThat(after.hidden("view-login")).as("форма входа не показана").isTrue();
            assertThat(after.hidden("view-health")).isFalse();
            assertThat(after.hidden("topbar")).isFalse();
            assertThat(after.text("topbar-user")).isEqualTo("operator");
            assertThat(after.rowCount("flows-tbody"))
                    .as("стартовый экран прочитан заново, а не показан пустым")
                    .isEqualTo(1);
            assertThat(after.requests())
                    .as("каждый запрос по-прежнему подписан явно, самой оболочкой")
                    .contains("\"Authorization\":\"" + BASIC + "\"");
        }
    }

    @Test
    @DisplayName("UI-3.3: учётные данные лежат в хранилище вкладки под префиксом развёртывания, и нигде больше")
    void credentialsLiveInTheTabsSessionStorageKeyedByTheDeployment() {
        try (BrowserlessShell shell = BrowserlessShell.servedUnder("/sync")
                .answering("GET", "/api/admin/flows", 200, FLOWS)
                .loaded()
                .loggedIn()) {

            assertThat(shell.sessionStorageEntries())
                    .as("хранилище делится по origin, а не по пути: без префикса два развёртывания"
                            + " под одним хостом подменяли бы друг другу вход (Р13)")
                    .contains("https://ops.example.com/sync")
                    .contains("operator");
        }
        assertThat(BrowserlessShell.shellSource("app.js"))
                .as("localStorage пережил бы закрытие вкладки и оставил бы пароль в профиле браузера;"
                        + " cookie браузер прикладывал бы к запросам сам — окружающие учётные данные,"
                        + " на отсутствии которых стоит отключённая защита от CSRF (FAPI-11.3)")
                // Обращения, а не упоминания: комментарий, объясняющий выбор, слово называет.
                .doesNotContainPattern("localStorage\\s*[.\\[]")
                .doesNotContain("document.cookie");
    }

    @Test
    @DisplayName("UI-3.4: выход забывает учётные данные — перезагрузка после него показывает форму и ничего не запрашивает")
    void signingOutForgetsTheCredentials() {
        try (BrowserlessShell before = aDeployment().loaded().loggedIn()) {
            before.click("logout-button");

            assertThat(before.sessionStorageEntries()).isEqualTo("{}");
            try (BrowserlessShell after = before.reloaded()) {
                assertThat(after.hidden("view-login")).isFalse();
                assertThat(after.hidden("view-health")).isTrue();
                assertThat(after.requestPaths())
                        .as("запрос без учётных данных — то, что вход после выхода и означал бы")
                        .isEmpty();
            }
        }
    }

    @Test
    @DisplayName("UI-3.5: запомненные учётные данные, которые поверхность больше не принимает, забываются, и оболочка возвращается к форме")
    void rememberedCredentialsTheSurfaceNoLongerAcceptsAreForgotten() {
        try (BrowserlessShell before = aDeployment().loaded().loggedIn()) {
            // Пароль сменили, пока вкладка была открыта.
            before.answeringInstead("GET", "/api/admin/flows", 401, "");

            try (BrowserlessShell after = before.reloaded()) {
                assertThat(after.hidden("view-login")).isFalse();
                assertThat(after.hidden("login-error")).isFalse();
                assertThat(after.text("login-error")).contains("больше не принимаются");
                assertThat(after.hidden("view-health")).isTrue();
                assertThat(after.rowCount("flows-tbody")).as("ни одного факта о потоке").isZero();
                assertThat(after.sessionStorageEntries())
                        .as("иначе каждая следующая перезагрузка предъявляла бы отвергнутое снова")
                        .isEqualTo("{}");
            }
        }
    }

    @Test
    @DisplayName("UI-3.5: недоступная поверхность — не отказ: запомненное остаётся, и причина названа недоступностью")
    void anUnreachableSurfaceIsNotARefusal() {
        try (BrowserlessShell before = aDeployment().loaded().loggedIn()) {
            // Сервис перезапускается за обратным прокси — ровно тогда страницу и перезагружают.
            before.answeringInstead("GET", "/api/admin/flows", 502, "");

            try (BrowserlessShell after = before.reloaded()) {
                assertThat(after.hidden("view-login")).isFalse();
                assertThat(after.text("login-error"))
                        .contains("Не удалось обратиться к поверхности")
                        .contains("502")
                        .doesNotContain("Неверные");
                assertThat(after.hidden("view-health")).isTrue();
                assertThat(after.sessionStorageEntries())
                        .as("502 об учётных данных не говорит ничего")
                        .contains("operator");

                after.answeringInstead("GET", "/api/admin/flows", 200, FLOWS);
                try (BrowserlessShell recovered = after.reloaded()) {
                    assertThat(recovered.hidden("view-health"))
                            .as("сервис поднялся — следующая перезагрузка входит без формы")
                            .isFalse();
                }
            }
        }
    }

    @Test
    @DisplayName("UI-3.3: закрытое хранилище не ломает вход — он просто не переживает перезагрузку")
    void aRefusedStorageLeavesSignInWorkingForThePageItself() {
        try (BrowserlessShell before = aDeployment().storageRefused().loaded().loggedIn()) {
            assertThat(before.hidden("view-health")).as("вход состоялся").isFalse();

            try (BrowserlessShell after = before.reloaded()) {
                assertThat(after.hidden("view-login")).isFalse();
                assertThat(after.hidden("login-error"))
                        .as("это не отказ, а обычная форма входа")
                        .isTrue();
            }
        }
    }

    private static BrowserlessShell aDeployment() {
        return BrowserlessShell.served().answering("GET", "/api/admin/flows", 200, FLOWS);
    }
}
