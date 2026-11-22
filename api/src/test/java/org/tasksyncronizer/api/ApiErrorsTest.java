package org.tasksyncronizer.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.tasksyncronizer.core.flowadmin.ConcurrentFlowStateChangeException;
import org.tasksyncronizer.core.flowadmin.FlowState;
import org.tasksyncronizer.core.orchestration.UnknownFlowException;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/**
 * FAPI-6: код причины есть свойство отказа, а не того, каким способом отказ
 * добрался до транспорта.
 *
 * <p>Без этого отображения всё, что не прошло через {@code FlowAdminOutcome},
 * уходило бы наружу ответом Spring по умолчанию — голым 500 без поля {@code
 * reason} на проигранной гонке за состоянием, — и вызывающему пришлось бы
 * разбирать текст.
 */
class ApiErrorsTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final MockMvc mvc = MockMvcBuilders
            .standaloneSetup(new Raising())
            .setControllerAdvice(new ApiErrors())
            .build();

    @Test
    @DisplayName("FAPI-6.2: повтор, проигравший гонку за состоянием, отвечает 409 с кодом причины")
    void aLostRaceForTheDesiredStateIsNamedRatherThanAnsweredWithABare500() throws Exception {
        MvcResult refused = mvc.perform(get("/probe/concurrent")).andReturn();

        assertThat(refused.getResponse().getStatus())
                .as("запрошенное состояние достигнуто — тем, кто выиграл гонку; вызывающему надо"
                        + " перечитать поток и повторить, а не считать это дефектом сервиса")
                .isEqualTo(409);
        assertThat(reason(refused)).isEqualTo("CONCURRENT_STATE_CHANGE");
    }

    @Test
    @DisplayName("FAPI-6.2: исчезнувший поток называется тем же кодом, что и не существовавший")
    void aFlowThatVanishedMidRequestCarriesTheSameReasonAsOneThatNeverExisted() throws Exception {
        MvcResult refused = mvc.perform(get("/probe/unknown")).andReturn();

        assertThat(refused.getResponse().getStatus()).isEqualTo(404);
        assertThat(reason(refused))
                .as("вызывающему важно, что потока нет, а не то, на каком шаге это выяснилось")
                .isEqualTo("UNKNOWN_FLOW");
    }

    @Test
    @DisplayName("FAPI-6.2: тело, которое не разобрать, отвергается кодом причины, а не эхом тела")
    void anUnreadableBodyIsRefusedByNameAndNotEchoedBack() throws Exception {
        MvcResult refused = mvc.perform(put("/probe/body")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"secret\": ")).andReturn();

        assertThat(refused.getResponse().getStatus()).isEqualTo(400);
        assertThat(reason(refused)).isEqualTo("MALFORMED_REQUEST");
        assertThat(refused.getResponse().getContentAsString())
                .as("сообщение разборщика несёт кусок присланного тела, и поверхность не отражает"
                        + " его обратно")
                .doesNotContain("secret");
    }

    @Test
    @DisplayName("FAPI-6.2: неклассифицированный отказ отвечает телом той же формы и без текста"
            + " исключения")
    void anUnclassifiedFailureStillAnswersWithAReasonAndWithoutTheExceptionText() throws Exception {
        MvcResult failed = mvc.perform(get("/probe/defect")).andReturn();

        assertThat(failed.getResponse().getStatus()).isEqualTo(500);
        assertThat(reason(failed)).isEqualTo("INTERNAL_ERROR");
        assertThat(failed.getResponse().getContentAsString())
                .as("текст исключения строится из того, что сказала внешняя система или драйвер"
                        + " базы, и в тело ответа не идёт (N10, D90–D91)")
                .doesNotContain("https://tracker.example/api?token=");
    }

    private static String reason(MvcResult result) throws Exception {
        JsonNode body = MAPPER.readTree(result.getResponse().getContentAsString());
        return body.get("reason").asText();
    }

    /** Пути, каждый из которых поднимает ровно то исключение, что проверяется. */
    @RestController
    static final class Raising {

        @GetMapping("/probe/concurrent")
        void concurrent() {
            throw new ConcurrentFlowStateChangeException(UUID.randomUUID(), FlowState.ACTIVE);
        }

        @GetMapping("/probe/unknown")
        void unknown() {
            throw new UnknownFlowException(UUID.randomUUID());
        }

        @PutMapping("/probe/body")
        void body(@RequestBody FlowStateChange ignored) {
        }

        @GetMapping("/probe/defect")
        void defect() {
            throw new IllegalStateException(
                    "GET https://tracker.example/api?token=hunter2 failed");
        }
    }
}
