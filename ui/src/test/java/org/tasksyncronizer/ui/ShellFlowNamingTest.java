package org.tasksyncronizer.ui;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Как оболочка называет поток (UI-22): заданным человеком именем, а там, где
 * имени нет, — производным из документа ярлыком, рядом с которым всегда стоит
 * идентификатор потока.
 *
 * <p>Главное, что здесь проверяется, — <b>ярлык вычисляется при показе и не
 * хранится нигде</b>. Материализовать его «для удобства» — правка в одну
 * строку, она компилируется, не ломает ни одного другого теста и возвращает
 * ровно тот дефект, из-за которого от проставляемого по умолчанию имени
 * отказались: ярлык, разошедшийся с документом и молчащий об этом. Отсюда
 * сцена «документ изменился»: она не про показ, она про хранение.
 */
class ShellFlowNamingTest {

    private static final String NAMED = "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa";
    private static final String UNNAMED = "bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb";
    private static final String ACTIVE = "cccccccc-cccc-cccc-cccc-cccccccccccc";

    private static final String DOCUMENT = """
            {"sides":{"A":{"connector":"sferaTasks","own":true},"B":{"connector":"msTfs"}},\
"selections":{"products":{}}}""";

    /** Тот же поток после правки сторон и добавления выборки. */
    private static final String EDITED_DOCUMENT = """
            {"sides":{"A":{"connector":"sferaTasks","own":true},"B":{"connector":"jira"}},\
"selections":{"products":{},"defects":{}}}""";

    private static final String LABEL = "sferaTasks ↔ msTfs · products";
    private static final String EDITED_LABEL = "sferaTasks ↔ jira · products, defects";

    @Test
    @DisplayName("UI-22.1: названный поток показан именем, а рядом — его идентификатор")
    void aNamedFlowIsShownByItsNameWithItsIdentifierAlongside() {
        try (BrowserlessShell shell = threeFlows().loaded().loggedIn()) {
            assertThat(shell.rowText("flows-tbody", 0))
                    .contains("Продукты")
                    .as("идентификатор — единственный мост между оболочкой и psql: представления"
                            + " PostgreSQL (OPS-13) и runbook имени не знают")
                    .contains(NAMED);
            assertThat(shell.rowText("flows-tbody", 0))
                    .as("у названного потока ярлыка не показывают: имя задано")
                    .doesNotContain(LABEL)
                    .doesNotContain("имя не задано");
        }
    }

    @Test
    @DisplayName("UI-22.1: идентификатор потока доступен для копирования")
    void theFlowsIdentifierIsAvailableToCopy() {
        try (BrowserlessShell shell = threeFlows().loaded().loggedIn()) {
            shell.clickInRow("flows-tbody", 0, "Копировать");

            assertThat(shell.copiedTexts())
                    .as("идентификаторы руками не переписывают")
                    .containsExactly(NAMED);
        }
    }

    @Test
    @DisplayName("UI-22.2: у безымянного потока показан ярлык из документа и сказано, что имя не задано")
    void anUnnamedFlowIsShownByADerivedLabelSaidToBeDerived() {
        try (BrowserlessShell shell = threeFlows().loaded().loggedIn()) {
            assertThat(shell.rowText("flows-tbody", 1))
                    .contains(LABEL)
                    .as("без этой строки два потока, выводящие одинаковый ярлык, читаются как дефект")
                    .contains("имя не задано");
        }
    }

    @Test
    @DisplayName("UI-22.3: изменился документ — изменился и ярлык, потому что он вычисляется при показе")
    void theLabelFollowsTheDocumentBecauseItIsComputedAtDisplayTime() {
        try (BrowserlessShell shell = threeFlows().loaded().loggedIn()) {
            assertThat(shell.rowText("flows-tbody", 1)).contains(LABEL);

            shell.answeringInstead("GET", "/api/console/health", 200,
                    "[" + health(NAMED, "\"Продукты\"", "\"products\"")
                            + ",{\"flowId\":\"" + UNNAMED + "\",\"name\":null"
                            + ",\"sideConnectors\":[\"sferaTasks\",\"jira\"]"
                            + ",\"selectionKeys\":[\"products\",\"defects\"]"
                            + ",\"desiredState\":\"STOPPED\",\"configVersion\":8"
                            + ",\"incidentsOpen\":0,\"incidentsOpenFlowLevel\":0,\"causesOpen\":0"
                            + ",\"worstCausePairs\":0,\"thresholdPairsPerCause\":null"
                            + ",\"decisionsPending\":0,\"pairs\":0"
                            + ",\"pairsByState\":{},\"recordsRead\":0,\"recordsWritten\":0"
                            + ",\"sidesDrained\":0,\"sidesWithProgress\":0"
                            + ",\"oldestWatermark\":null,\"lastPolledAt\":null"
                            + ",\"stoppedByPlatform\":false}"
                            + "," + health(ACTIVE, "null", null) + "]");
            shell.click("refresh-health-button");

            assertThat(shell.rowText("flows-tbody", 1))
                    .as("сохранённый ярлык перестал бы быть равным документу в момент, когда в"
                            + " документе переименовали сторону или добавили выборку, — и молчал"
                            + " бы об этом")
                    .contains(EDITED_LABEL)
                    .doesNotContain(LABEL);
        }
    }

    @Test
    @DisplayName("UI-22.3: ярлык следует и за документом, который только что сохранили")
    void theLabelFollowsTheDocumentThatWasJustSaved() {
        try (BrowserlessShell shell = threeFlows()
                .answering("PUT", "/api/admin/flows/" + UNNAMED + "/configuration", 200,
                        summary(UNNAMED, "STOPPED", "null", true), "X-Flow-Config-Version", "8")
                .loaded()
                .loggedIn()) {

            shell.clickInRow("flows-tbody", 1, "Открыть");
            assertThat(shell.text("flow-title")).contains(LABEL);

            shell.edit(EDITED_DOCUMENT);
            assertThat(shell.click("save-button")).isTrue();

            assertThat(shell.text("flow-title"))
                    .as("сохранение — второй путь, которым документ меняется на экране; не обновив"
                            + " его здесь, оболочка материализует не ярлык, а его источник, с тем"
                            + " же исходом")
                    .contains(EDITED_LABEL)
                    .doesNotContain(LABEL);
        }
    }

    @Test
    @DisplayName("UI-22.1: по обычному http идентификатор копируется запасным путём")
    void theIdentifierIsCopiedOutsideASecureContextToo() {
        try (BrowserlessShell shell = threeFlows().loaded().loggedIn().insecureContext()) {
            shell.clickInRow("flows-tbody", 0, "Копировать");

            assertThat(shell.copiedTexts())
                    .as("navigator.clipboard есть только в защищённом контексте, а развёртывание"
                            + " стоит за прокси и TLS не терминирует: http здесь — норма")
                    .containsExactly(NAMED);
            assertThat(shell.hidden("flows-error"))
                    .as("путь сработал — жаловаться не на что")
                    .isTrue();
        }
    }

    @Test
    @DisplayName("UI-22.1: копирование, которое не удалось, сказано вслух, и текст остаётся выделенным")
    void aCopyThatCouldNotBeMadeIsSaidOutLoud() {
        try (BrowserlessShell shell = threeFlows().loaded().loggedIn().refusingEveryCopy()) {
            shell.clickInRow("flows-tbody", 0, "Копировать");

            assertThat(shell.copiedTexts()).isEmpty();
            assertThat(shell.hidden("flows-error"))
                    .as("молчащая кнопка стоит ровно того, ради чего кнопка заведена: оператор"
                            + " узнаёт о неудаче, вставив в psql не то")
                    .isFalse();
            assertThat(shell.text("flows-error")).contains("буфер");
            assertThat(shell.selectedText())
                    .as("клавиатурное копирование остаётся возможным")
                    .isEqualTo(NAMED);
        }
    }

    @Test
    @DisplayName("UI-10.1: занятое имя объяснено словами, а не одним кодом причины")
    void aTakenNameIsExplainedInWords() {
        try (BrowserlessShell shell = threeFlows()
                .answering("PUT", "/api/admin/flows/" + NAMED + "/name", 409,
                        "{\"reason\":\"FLOW_NAME_TAKEN\"}")
                .loaded()
                .loggedIn()) {

            shell.clickInRow("flows-tbody", 0, "Открыть");
            shell.answerPrompts("Вехи");
            shell.click("rename-flow-button");

            assertThat(shell.text("flow-action-error"))
                    .as("«занято» отправляет искать поток с таким именем, «нечитаемо» — править"
                            + " набранное; общее «Запрос отклонён» это разведение теряет")
                    .contains("уже носит другой поток")
                    .contains("FLOW_NAME_TAKEN");
        }
    }

    @Test
    @DisplayName("UI-10.1: нечитаемое имя объяснено словами, а не одним кодом причины")
    void anUnusableNameIsExplainedInWords() {
        try (BrowserlessShell shell = threeFlows()
                .answering("PUT", "/api/admin/flows/" + NAMED + "/name", 422,
                        "{\"reason\":\"FLOW_NAME_UNUSABLE\"}")
                .loaded()
                .loggedIn()) {

            shell.clickInRow("flows-tbody", 0, "Открыть");
            // Длинное имя, а не пустое: пустое поле оболочка читает как «снять
            // имя» (FAPI-17), и до этого отказа такой ввод не доходит.
            shell.answerPrompts("В".repeat(300));
            shell.click("rename-flow-button");

            assertThat(shell.text("flow-action-error"))
                    .contains("именем быть не может")
                    .contains("FLOW_NAME_UNUSABLE");
        }
    }

    @Test
    @DisplayName("UI-22.1: экран потока назван именем, идентификатор стоит рядом и копируется")
    void theFlowScreenIsHeadedByTheNameWithACopyableIdentifier() {
        try (BrowserlessShell shell = threeFlows().loaded().loggedIn()) {
            shell.clickInRow("flows-tbody", 0, "Открыть");

            assertThat(shell.text("flow-title")).contains("Продукты");
            assertThat(shell.text("flow-id")).contains(NAMED);

            shell.click("copy-flow-id-button");
            assertThat(shell.copiedTexts()).containsExactly(NAMED);
        }
    }

    @Test
    @DisplayName("UI-22.2: экран безымянного потока назван ярлыком, и сказано, что он выведен из документа")
    void theScreenOfAnUnnamedFlowIsHeadedByTheDerivedLabel() {
        try (BrowserlessShell shell = threeFlows().loaded().loggedIn()) {
            shell.clickInRow("flows-tbody", 1, "Открыть");

            assertThat(shell.text("flow-title")).contains(LABEL);
            assertThat(shell.hidden("flow-name-derived")).isFalse();
            assertThat(shell.text("flow-name-derived")).contains("имя не задано");
        }
    }

    @Test
    @DisplayName("UI-22.4: активный поток переименовывается без остановки")
    void anActiveFlowIsRenamedWithoutBeingStoppedFirst() {
        try (BrowserlessShell shell = threeFlows()
                .answeringInstead("PUT", "/api/admin/flows/" + ACTIVE + "/name", 200,
                        summary(ACTIVE, "ACTIVE", "\"Вехи\"", true))
                .loaded()
                .loggedIn()) {

            shell.clickInRow("flows-tbody", 2, "Открыть");
            shell.answerPrompts("Вехи");

            assertThat(shell.click("rename-flow-button"))
                    .as("действие не спрятано за остановкой потока (FAPI-18)")
                    .isTrue();

            assertThat(shell.requestPaths())
                    .anySatisfy(path -> assertThat(path)
                            .contains("PUT ")
                            .contains("/api/admin/flows/" + ACTIVE + "/name"))
                    .as("переименование не проходит ни через состояние потока, ни через его документ")
                    .noneSatisfy(path -> assertThat(path).contains("PUT ")
                            .contains("/api/admin/flows/" + ACTIVE + "/state"))
                    .noneSatisfy(path -> assertThat(path).contains("PUT ")
                            .contains("/api/admin/flows/" + ACTIVE + "/configuration"));
            assertThat(shell.text("flow-title")).contains("Вехи");
        }
    }

    @Test
    @DisplayName("UI-22.2: у потока без документа ярлык выводить не из чего, и это сказано словами")
    void aFlowWithNoDocumentHasNothingToDeriveALabelFrom() {
        try (BrowserlessShell shell = threeFlows().loaded().loggedIn()) {
            assertThat(shell.rowText("flows-tbody", 2))
                    .as("ярлык собирается из документа, а у ненастроенного потока его нет")
                    .contains("имя не задано")
                    .doesNotContain("undefined");
        }
    }

    // ------------------------------------------------------------------ сцена

    /**
     * Три потока: названный, безымянный с документом и безымянный без
     * документа. Ответы поверхности объявлены полными путями, а не хвостом:
     * совпадение по хвосту одинаково отвечало бы на документ каждого из них.
     */
    private static BrowserlessShell threeFlows() {
        return BrowserlessShell.served()
                // Составные ярлыка приезжают строкой здоровья (OPS-20), а не
                // чтением документа каждого безымянного потока: экран
                // обновляется сам, и эта цена платилась бы на каждой
                // перерисовке и на каждый поток.
                .answering("GET", "/api/console/health", 200,
                        "[" + health(NAMED, "\"Продукты\"", "\"products\"")
                                + "," + health(UNNAMED, "null", "\"products\"")
                                + "," + health(ACTIVE, "null", null) + "]")
                .answering("GET", "/api/admin/flows", 200,
                        "[" + summary(NAMED, "STOPPED", "\"Продукты\"", true)
                                + "," + summary(UNNAMED, "STOPPED", "null", true)
                                + "," + summary(ACTIVE, "ACTIVE", "null", false) + "]")
                .answering("GET", "/api/admin/flows/" + NAMED, 200,
                        summary(NAMED, "STOPPED", "\"Продукты\"", true))
                .answering("GET", "/api/admin/flows/" + UNNAMED, 200,
                        summary(UNNAMED, "STOPPED", "null", true))
                .answering("GET", "/api/admin/flows/" + ACTIVE, 200,
                        summary(ACTIVE, "ACTIVE", "null", false))
                .answering("GET", "/api/admin/flows/" + NAMED + "/configuration", 200, DOCUMENT,
                        "X-Flow-Config-Version", "7")
                .answering("GET", "/api/admin/flows/" + UNNAMED + "/configuration", 200, DOCUMENT,
                        "X-Flow-Config-Version", "7")
                .answering("GET", "/api/admin/flows/" + ACTIVE + "/configuration", 404,
                        "{\"reason\":\"FLOW_NOT_CONFIGURED\"}");
    }

    /**
     * Строка здоровья — ровно те составные, из которых собирается ярлык.
     *
     * <p>Коннекторы и ключи выборок и есть то, что оболочка читала бы с
     * документа; склеенного ярлыка строка не несёт намеренно — склейка на
     * стороне чтения была бы вторым вычислением того же (D135).
     */
    private static String health(String flowId, String name, String selection) {
        return "{\"flowId\":\"" + flowId + "\",\"name\":" + name
                + ",\"sideConnectors\":" + (selection == null ? "[]" : "[\"sferaTasks\",\"msTfs\"]")
                + ",\"selectionKeys\":" + (selection == null ? "[]" : "[" + selection + "]")
                + ",\"desiredState\":\"STOPPED\",\"configVersion\":7"
                + ",\"incidentsOpen\":0,\"incidentsOpenFlowLevel\":0,\"causesOpen\":0"
                + ",\"worstCausePairs\":0,\"thresholdPairsPerCause\":null"
                + ",\"decisionsPending\":0,\"pairs\":0"
                + ",\"pairsByState\":{\"PENDING\":0,\"SYNCED\":0,\"SKIPPED\":0,\"DEFERRED\":0,"
                + "\"ERROR\":0,\"NEEDS_ATTENTION\":0,\"DELETED\":0}"
                + ",\"recordsRead\":0,\"recordsWritten\":0"
                + ",\"sidesDrained\":0,\"sidesWithProgress\":0"
                + ",\"oldestWatermark\":null,\"lastPolledAt\":null,\"stoppedByPlatform\":false}";
    }

    private static String summary(String flowId, String state, String name, boolean configured) {
        return "{\"flowId\":\"" + flowId + "\",\"name\":" + name + ",\"desiredState\":\"" + state
                + "\",\"configured\":" + configured + ",\"configVersion\":7,\"schedule\":[]}";
    }
}
