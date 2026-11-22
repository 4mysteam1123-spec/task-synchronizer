package org.tasksyncronizer.ui;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.w3c.dom.Document;

import javax.xml.parsers.DocumentBuilderFactory;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Значок вкладки браузера. Оба дефекта, от которых этот тест стоит, молчаливы:
 * значок, объявленный от корня сервера или не разбирающийся как SVG, не роняет
 * ни страницу, ни консоль — вкладка просто остаётся с безликим значком.
 */
class ShellTabIconTest {

    private static final Pattern ICON_LINK =
            Pattern.compile("<link\\s+rel=\"icon\"[^>]*\\shref=\"([^\"]+)\"");

    @Test
    @DisplayName("Р13: значок объявлен адресом относительно страницы и лежит рядом с ней")
    void theIconIsDeclaredRelativeToThePage() {
        String href = declaredIconHref();

        assertThat(href)
                .as("адрес от корня сервера уходит мимо префикса, под которым прокси смонтировал"
                        + " развёртывание")
                .doesNotStartWith("/")
                .doesNotContain("://");
        assertThat(BrowserlessShell.shellSource(href))
                .as("значок отдаётся из каталога оболочки, то есть под /ui/** и без учётных данных")
                .isNotBlank();
    }

    @Test
    @DisplayName("значок — разбирающийся XML с корнем svg: битый файл браузер не показывает молча")
    void theIconIsWellFormedSvg() throws Exception {
        String source = BrowserlessShell.shellSource(declaredIconHref());

        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        Document svg = factory.newDocumentBuilder()
                .parse(new ByteArrayInputStream(source.getBytes(StandardCharsets.UTF_8)));

        assertThat(svg.getDocumentElement().getLocalName()).isEqualTo("svg");
        assertThat(svg.getDocumentElement().getNamespaceURI()).isEqualTo("http://www.w3.org/2000/svg");
    }

    private static String declaredIconHref() {
        Matcher link = ICON_LINK.matcher(BrowserlessShell.shellSource("index.html"));
        assertThat(link.find()).as("index.html объявляет значок вкладки").isTrue();
        return link.group(1);
    }
}
