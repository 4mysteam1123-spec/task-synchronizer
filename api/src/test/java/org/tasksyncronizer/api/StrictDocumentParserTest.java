package org.tasksyncronizer.api;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Правило разбора, стоящее за FAPI-14, в отрыве от поверхности: повторённый в
 * одном объекте ключ отклоняется с именем и местом, а обычный документ
 * разбирается ровно так же, как его разобрал бы {@link
 * com.fasterxml.jackson.databind.ObjectMapper}.
 */
class StrictDocumentParserTest {

    @Test
    @DisplayName("обычный документ разбирается как всякое другое дерево JSON")
    void anOrdinaryDocumentParsesNormally() throws Exception {
        JsonNode parsed = StrictDocumentParser.parse("""
                {"sides": {"A": {"connector": "own-system"}}, "selections": {"task": {}}}""");

        assertThat(parsed.at("/sides/A/connector").asText()).isEqualTo("own-system");
    }

    @Test
    @DisplayName("FAPI-14.1: ключ, повторённый во вложенном объекте, назван и локализован")
    void aRepeatedKeyInANestedObjectIsNamedAndLocated() {
        assertThatThrownBy(() -> StrictDocumentParser.parse("""
                {"selections": {"task": {"mappings": {"title": 1, "other": 2, "title": 3}}}}"""))
                .isInstanceOf(StrictDocumentParser.DuplicateKeyException.class)
                .satisfies(e -> {
                    StrictDocumentParser.DuplicateKeyException dup =
                            (StrictDocumentParser.DuplicateKeyException) e;
                    assertThat(dup.violation().path()).isEqualTo("/selections/task/mappings/title");
                    assertThat(dup.violation().message()).contains("title");
                });
    }

    @Test
    @DisplayName("FAPI-14.1: имя ключа берётся из места отказа, а не из формулировки сообщения")
    void theKeyIsNamedFromTheLocationRatherThanFromTheMessageWording() {
        // Ключ с апострофом внутри: сообщение Jackson звучит как Duplicate field
        // 'it's', и всякий разбор этого текста по кавычкам назовёт ключ «it».
        // Имя, взятое из указателя места, от формулировки не зависит вовсе.
        assertThatThrownBy(() -> StrictDocumentParser.parse("""
                {"selections": {"it's": 1, "it's": 2}}"""))
                .isInstanceOf(StrictDocumentParser.DuplicateKeyException.class)
                .satisfies(e -> {
                    StrictDocumentParser.DuplicateKeyException dup =
                            (StrictDocumentParser.DuplicateKeyException) e;
                    assertThat(dup.violation().path()).isEqualTo("/selections/it's");
                    assertThat(dup.violation().message())
                            .as("оператору назван ключ, который он написал, целиком")
                            .contains("'it's'");
                });
    }

    @Test
    @DisplayName("FAPI-14.1: ключ, содержащий '/', назван так, как написан в документе")
    void aKeyCarryingASlashIsNamedAsItIsWritten() {
        assertThatThrownBy(() -> StrictDocumentParser.parse("""
                {"selections": {"a/b": 1, "a/b": 2}}"""))
                .isInstanceOf(StrictDocumentParser.DuplicateKeyException.class)
                .satisfies(e -> {
                    StrictDocumentParser.DuplicateKeyException dup =
                            (StrictDocumentParser.DuplicateKeyException) e;
                    assertThat(dup.violation().path())
                            .as("в указателе '/' экранирован — это его синтаксис (RFC 6901)")
                            .isEqualTo("/selections/a~1b");
                    assertThat(dup.violation().message())
                            .as("а в сообщении оператору ключ стоит таким, каким он его написал")
                            .contains("'a/b'");
                });
    }

    @Test
    @DisplayName("тело, не являющееся JSON вовсе, даёт обычный отказ разбора")
    void aBodyThatIsNotJsonAtAllRaisesAnOrdinaryFailure() {
        assertThatThrownBy(() -> StrictDocumentParser.parse("not json"))
                .isInstanceOf(JsonProcessingException.class)
                .isNotInstanceOf(StrictDocumentParser.DuplicateKeyException.class);
    }

    @Test
    @DisplayName("документ, у которого и повтор ключа, и обрыв, — обычный отказ разбора")
    void aBodyThatIsBothDuplicatedAndTruncatedRaisesAnOrdinaryFailure() {
        assertThatThrownBy(() -> StrictDocumentParser.parse("""
                {"selections": {"task": 1, "task": 2"""))
                .as("повтор устанавливается тем, что обычный разбор тело читает; здесь не читает"
                        + " и он, поэтому отказ — про то, что документ оборван")
                .isInstanceOf(JsonProcessingException.class)
                .isNotInstanceOf(StrictDocumentParser.DuplicateKeyException.class);
    }

    @Test
    @DisplayName("пустое тело даёт обычный IOException, а не отказ по повтору ключа")
    void anEmptyBodyRaisesAnOrdinaryFailure() {
        assertThatThrownBy(() -> StrictDocumentParser.parse(""))
                .isInstanceOf(IOException.class)
                .isNotInstanceOf(StrictDocumentParser.DuplicateKeyException.class);
    }
}
