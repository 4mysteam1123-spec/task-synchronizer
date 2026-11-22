package org.tasksyncronizer.core.pairinspection;

import com.fasterxml.jackson.annotation.JsonProperty;
import org.tasksyncronizer.core.flowconfig.SideLabel;

import java.util.Objects;

/**
 * Одна сторона пары, как её показывает карточка (INSP-5, INSP-11).
 *
 * @param externalId    запись, которую пара называет на этой стороне, или
 *                      {@code null}, пока двойника нет: пустота этой половины —
 *                      предмет части разборов, а не изъян показа
 * @param url           адрес, отрисованный по <b>текущему</b> документу потока,
 *                      или {@code null}, когда шаблона для этой стороны нет
 * @param urlAtIncident адрес, замороженный в строке инцидента при её поднятии, и
 *                      только когда он <b>отличается</b> от текущего. Совпавший
 *                      адрес вторым не показывается: две одинаковые ссылки на
 *                      одну запись — вопрос, на который оператор потратит время
 *                      и не получит ответа. Расхождение, наоборот, полезно: оно
 *                      означает, что шаблон правили после поднятия инцидента, и
 *                      старая ссылка могла перестать работать
 */
public record InspectedSide(SideLabel side, String externalId, String url, String urlAtIncident) {

    public InspectedSide {
        Objects.requireNonNull(side, "side");
    }

    /**
     * Названа ли эта сторона вовсе — то есть создан ли двойник (INSP-8.2).
     *
     * <p>Помечено, потому что производное у record'а иначе до браузера не
     * доезжает; здесь имя вида {@code isX} подхватилось бы и автоопределением,
     * но правило одно на все производные этого пакета — иначе оно держится на
     * том, как метод назван.
     */
    @JsonProperty("named")
    public boolean isNamed() {
        return externalId != null;
    }
}
