package de.entwicklertraining.failover4j.examples;

import de.entwicklertraining.failover4j.AllRoutesFailedException;
import de.entwicklertraining.failover4j.Failover;
import de.entwicklertraining.failover4j.FailureKind;
import de.entwicklertraining.failover4j.Result;
import de.entwicklertraining.failover4j.examples.PlainJavaExample.Endpoint;
import de.entwicklertraining.failover4j.langchain4j.FailoverChatModel;
import de.entwicklertraining.failover4j.langchain4j.FailoverStreamingChatModel;
import de.entwicklertraining.openrouter4j.OpenRouterClient;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.StreamingChatResponseHandler;
import dev.langchain4j.model.openai.OpenAiStreamingChatModel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Real calls to real models, for less than a cent per run. Needs OPENROUTER_API_KEY:
 * {@code FAILOVER4J_LIVE=true mvn verify}
 */
@EnabledIfEnvironmentVariable(named = "FAILOVER4J_LIVE", matches = "true")
class LiveTest {

    private static final String KEY = System.getenv("OPENROUTER_API_KEY");
    private static final String URL = "https://openrouter.ai/api/v1/chat/completions";
    private static final String GOOD = "deepseek/deepseek-v4-flash-0731";
    private static final String GONE = "openai/gpt-3-does-not-exist";
    private static final String QUESTION = "What is the capital of France? One word.";

    private static Failover<Endpoint> endpoints(Endpoint first) {
        return Failover.<Endpoint>builder().route("first", first).route("good", new Endpoint(URL, KEY, GOOD)).build();
    }

    private static FailureKind failureOf(Endpoint first) {
        Result<String> result = endpoints(first).callForResult(endpoint -> PlainJavaExample.ask(endpoint, QUESTION));
        assertThat(result.value()).contains("Paris");
        assertThat(result.route()).isEqualTo("good");
        System.out.println(result.failures());
        return result.failures().get(0).failure().kind();
    }

    @Test
    void plainJavaWithARealWrongKey() {
        assertThat(failureOf(new Endpoint(URL, "sk-or-v1-wrong", GOOD))).isEqualTo(FailureKind.ACCOUNT);
    }

    @Test
    void plainJavaWithARealUnknownModel() {
        assertThat(failureOf(new Endpoint(URL, KEY, GONE))).isEqualTo(FailureKind.MODEL_NOT_FOUND);
    }

    @Test
    void plainJavaWithAnUnreachableHost() {
        assertThat(failureOf(new Endpoint("https://llm.invalid/v1", KEY, GOOD))).isEqualTo(FailureKind.UNAVAILABLE);
    }

    @Test
    void otherRealProvidersRejectWrongKeysInTheirOwnWords() {
        for (String url : List.of("https://api.openai.com/v1/chat/completions", "https://api.deepseek.com/chat/completions",
                "https://api.mistral.ai/v1/chat/completions",
                "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions")) {
            assertThat(failureOf(new Endpoint(url, "wrong", "whatever"))).as(url).isEqualTo(FailureKind.ACCOUNT);
        }
    }

    @Test
    void aRealTimeout() {
        Failover<String> llm = Failover.<String>builder().route(GOOD).attemptTimeout(Duration.ofMillis(50)).build();
        assertThatThrownBy(() -> llm.call(model -> PlainJavaExample.ask(new Endpoint(URL, KEY, model), QUESTION)))
                .isInstanceOf(AllRoutesFailedException.class).hasMessageContaining("TIMEOUT");
    }

    @Test
    void openRouter4J() {
        OpenRouterClient client = new OpenRouterClient();
        Result<String> result = Failover.of(GONE, GOOD).callForResult(model -> client.chat().completion().model(model)
                .addMessage("user", QUESTION).execute().assistantMessage());
        assertThat(result.value()).contains("Paris");
        assertThat(result.failures().get(0).failure().kind()).isEqualTo(FailureKind.MODEL_NOT_FOUND);
    }

    @Test
    void springAi() {
        var llm = de.entwicklertraining.failover4j.springai.FailoverChatModel.of(SpringAiExample.model(GONE), SpringAiExample.model(GOOD));
        assertThat(llm.call(QUESTION)).contains("Paris");
        llm.failover().resetAll();
        assertThat(String.join("", llm.stream(QUESTION).collectList().block())).contains("Paris");
        assertThat(llm.failover().status().get(0).block().kind()).isEqualTo(FailureKind.MODEL_NOT_FOUND);
    }

    @Test
    void langChain4j() throws Exception {
        assertThat(FailoverChatModel.of(LangChain4jExample.model(GONE), LangChain4jExample.model(GOOD)).chat(QUESTION))
                .contains("Paris");

        CompletableFuture<String> streamed = new CompletableFuture<>();
        FailoverStreamingChatModel.of(streaming(GONE), streaming(GOOD)).chat(QUESTION, new StreamingChatResponseHandler() {
            @Override
            public void onCompleteResponse(ChatResponse response) {
                streamed.complete(response.aiMessage().text());
            }

            @Override
            public void onError(Throwable error) {
                streamed.completeExceptionally(error);
            }
        });
        assertThat(streamed.get()).contains("Paris");
    }

    private static StreamingChatModel streaming(String model) {
        return OpenAiStreamingChatModel.builder().baseUrl("https://openrouter.ai/api/v1").apiKey(KEY).modelName(model).build();
    }

    /** The first model fails for real, the second one is another provider with another SDK. */
    @Test
    void officialSdks() {
        Result<String> result = Failover.<OfficialSdksExample.Llm>builder()
                .route("gone", OfficialSdksExample.gpt(GONE))
                .route("claude", OfficialSdksExample.claude("anthropic/claude-haiku-5.5")).build()
                .callForResult(model -> model.ask(QUESTION));
        assertThat(result.route()).isEqualTo("claude");
        assertThat(result.value()).contains("Paris");
        assertThat(result.failures().get(0).failure().kind()).isEqualTo(FailureKind.MODEL_NOT_FOUND);
    }

    @Test
    void toolsRunOnceWithSpringAi() {
        SpringAiToolsExample.Shop shop = new SpringAiToolsExample.Shop();
        assertThat(SpringAiToolsExample.order(de.entwicklertraining.failover4j.springai.FailoverChatModel.of(
                SpringAiExample.model(GONE), SpringAiExample.model(GOOD)), shop)).contains("4711");
        assertThat(shop.orders).isEqualTo(1);
    }

    @Test
    void toolsRunOnceWithLangChain4j() {
        LangChain4jAgentExample.Calendar calendar = new LangChain4jAgentExample.Calendar();
        var assistant = LangChain4jAgentExample.assistant(calendar, LangChain4jExample.model(GONE), LangChain4jExample.model(GOOD));
        assistant.chat("I am Emma. Add 'dentist' on 1 March 2027 at 3 pm.");
        assertThat(assistant.chat("What is my name?")).contains("Emma");
        assertThat(calendar.entries).isEqualTo(1);
    }

    @Test
    void aModelThatCannotSeePassesThePictureOn() throws Exception {
        Result<String> result = ImageExample.read(Failover.of(GOOD, "openai/gpt-6-luna"), ImageExample.picture("4711"));
        assertThat(result.value()).contains("4711");
        assertThat(result.failures().get(0).failure().kind()).isEqualTo(FailureKind.NOT_SUPPORTED);
    }

    @Test
    void streamsWithoutAnSdk() {
        StringBuilder page = new StringBuilder();
        String answer = StreamingExample.answer(endpoints(new Endpoint(URL, KEY, GONE)), QUESTION, page::append);
        assertThat(answer).contains("Paris").isEqualTo(page.toString());
    }

    @Test
    void structuredAnswers() {
        IdeasExample.main(new String[0]);
    }
}
