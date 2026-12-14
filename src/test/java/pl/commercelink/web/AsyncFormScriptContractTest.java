package pl.commercelink.web;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

class AsyncFormScriptContractTest {

    private static String read() throws Exception {
        return Files.readString(Path.of("src/main/resources/static/js/async-form.js"), StandardCharsets.UTF_8);
    }

    /**
     * "Linked" shown after a reload must not stay beside a refusal drawn by the next answer of a form on the same page:
     * every swapped answer, 422 included, clears the earlier outcomes, except one the answer draws inside the form.
     */
    @Test
    void everyAnswerOfAFormClearsTheOutcomeOfAnEarlierActionOutsideIt() throws Exception {
        // given
        String js = read();
        String clear = js.substring(js.indexOf("function clearEarlierOutcomes("), js.indexOf("function body("));
        String answer = js.substring(js.indexOf("var next = result.status"));

        // when / then
        assertThat(clear).contains("'[data-cl-saved-alert]'").contains("!next.contains(alert)").contains(".remove()");
        assertThat(answer.indexOf("clearEarlierOutcomes(next)")).isPositive()
                .isLessThan(answer.indexOf("if (result.status === 422)"))
                .isLessThan(answer.indexOf("data-cl-redirect"));
        assertThat(js.split("\\[data-cl-saved-alert]", -1)).hasSize(2);
    }
}
