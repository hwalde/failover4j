package de.entwicklertraining.failover4j.springai;

import de.entwicklertraining.failover4j.AllRoutesFailedException;
import de.entwicklertraining.failover4j.Failover;
import de.entwicklertraining.failover4j.FailureKind;
import de.entwicklertraining.failover4j.UnusableAnswerException;
import de.entwicklertraining.failover4j.springai.FakeProvider.Reply;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.ai.anthropic.AnthropicChatModel;
import org.springframework.ai.anthropic.AnthropicChatOptions;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.tool.annotation.Tool;
import reactor.core.Disposable;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.logging.SimpleFormatter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The real OpenAI and Anthropic modules against a server that misbehaves. */
@Timeout(60)
class FailoverChatModelTest {

    private FakeProvider provider;
    private ChatModel openAi;
    private ChatModel anthropic;

    @BeforeEach
    void start() throws Exception {
        provider = new FakeProvider();
        openAi = OpenAiChatModel.builder().options(OpenAiChatOptions.builder()
                .baseUrl(provider.url("openai") + "/v1").apiKey("test").model("gpt").maxRetries(0).build()).build();
        anthropic = AnthropicChatModel.builder().options(AnthropicChatOptions.builder()
                .baseUrl(provider.url("anthropic")).apiKey("test").model("claude").maxTokens(100).maxRetries(0).build()).build();
    }

    @AfterEach
    void stop() {
        provider.close();
    }

    private Failover.Builder<ChatModel> routes() {
        return Failover.<ChatModel>builder().route("openai", openAi).route("anthropic", anthropic).retries(0);
    }

    // ---- call ----

    @Test
    void switchesFromOpenAiToAnthropic() {
        provider.reply("openai", new Reply(429, "{\"error\":{\"message\":\"Rate limit reached\",\"type\":\"tokens\","
                + "\"code\":\"rate_limit_exceeded\"}}", "Retry-After", "30"));
        FailoverChatModel llm = FailoverChatModel.of(openAi, anthropic);

        ChatResponse response = llm.call(new Prompt("hi"));

        assertThat(response.getResult().getOutput().getText()).isEqualTo("answer from anthropic");
        assertThat(response.getMetadata().<String>get(FailoverChatModel.ROUTE)).isEqualTo("claude");
        assertThat(provider.asked).containsExactly("openai", "anthropic");
        assertThat(llm.failover().status().get(0).block().kind()).isEqualTo(FailureKind.RATE_LIMITED);
        assertThat(llm.failover().status().get(0).block().strict()).as("Retry-After was read").isTrue();
        assertThat(llm).hasToString("FailoverChatModel[gpt, claude]");
    }

    @Test
    void recognisesWhatTheSdksThrow() {
        assertThat(kindFor("openai", 401, "{\"error\":{\"message\":\"Incorrect API key provided\",\"code\":\"invalid_api_key\"}}"))
                .isEqualTo(FailureKind.ACCOUNT);
        assertThat(kindFor("openai", 429, "{\"error\":{\"message\":\"You exceeded your current quota\",\"code\":\"insufficient_quota\"}}"))
                .isEqualTo(FailureKind.ACCOUNT);
        assertThat(kindFor("openai", 400, "{\"error\":{\"message\":\"This model's maximum context length is 8192 tokens\",\"code\":\"context_length_exceeded\"}}"))
                .isEqualTo(FailureKind.CONTEXT_TOO_LONG);
        assertThat(kindFor("openai", 503, "")).isEqualTo(FailureKind.UNAVAILABLE);
        assertThat(kindFor("anthropic", 529, "{\"type\":\"error\",\"error\":{\"type\":\"overloaded_error\",\"message\":\"Overloaded\"}}"))
                .isEqualTo(FailureKind.UNAVAILABLE);
        assertThat(kindFor("anthropic", 400, "{\"type\":\"error\",\"error\":{\"type\":\"invalid_request_error\",\"message\":\"Your credit balance is too low to access the Anthropic API.\"}}"))
                .isEqualTo(FailureKind.ACCOUNT);
        assertThat(kindFor("anthropic", 404, "{\"type\":\"error\",\"error\":{\"type\":\"not_found_error\",\"message\":\"model: claude\"}}"))
                .isEqualTo(FailureKind.MODEL_NOT_FOUND);
    }

    private FailureKind kindFor(String name, int status, String body) {
        provider.reply(name, Reply.error(status, body));
        Failover<ChatModel> only = routes().build().withRoutes(name);
        try {
            FailoverChatModel.of(only).call(new Prompt("hi"));
            throw new AssertionError("should have failed");
        } catch (AllRoutesFailedException e) {
            return e.failures().get(0).failure().kind();
        }
    }

    @Test
    void aBadRequestComesBackAsTheOriginalException() {
        provider.reply("openai", Reply.error(400, "{\"error\":{\"message\":\"Unknown parameter: 'foo'\",\"type\":\"invalid_request_error\"}}"));
        assertThatThrownBy(() -> FailoverChatModel.of(openAi, anthropic).call(new Prompt("hi")))
                .isInstanceOf(com.openai.errors.BadRequestException.class);
        assertThat(provider.asked).containsExactly("openai");
    }

    @Test
    void stopsAHangingProvider() {
        provider.reply("openai", Reply.hanging());
        FailoverChatModel llm = FailoverChatModel.of(routes().attemptTimeout(Duration.ofMillis(500)).build());
        long start = System.nanoTime();
        assertThat(llm.call("hi")).isEqualTo("answer from anthropic");
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(10));
    }

    @Test
    void anEmptyAnswerIsNoAnswer() {
        provider.reply("openai", Reply.ok(""));
        FailoverChatModel llm = FailoverChatModel.of(openAi, anthropic);
        assertThat(llm.call("hi")).isEqualTo("answer from anthropic");
        assertThatThrownBy(() -> FailoverChatModel.of(openAi).call("hi")).hasMessageContaining("used up all output tokens");
    }

    @Test
    void yourOwnCheckDecides() {
        FailoverChatModel llm = FailoverChatModel.of(openAi, anthropic).withCheck(response -> UnusableAnswerException
                .throwIf(response.getResult().getOutput().getText().contains("openai"), "do not like it"));
        assertThat(llm.call("hi")).isEqualTo("answer from anthropic");
    }

    @Test
    void everyModelGetsItsOwnOptionsPlusTheOnesOfTheRequest() {
        provider.reply("openai", Reply.error(503, ""));
        FailoverChatModel llm = FailoverChatModel.of(routes().build());
        llm.call(new Prompt("hi", ChatOptions.builder().maxTokens(77).model("something else").build()));

        assertThat(provider.requests.get("openai")).contains("\"gpt\"", "77").doesNotContain("something else");
        assertThat(provider.requests.get("anthropic")).contains("\"claude\"", "\"max_tokens\":77");
    }

    @Test
    void warnsOnceIfARequestWantsAnotherModel() {
        FailoverChatModel llm = FailoverChatModel.of(openAi, anthropic);
        assertThat(warningsDuring(() -> {
            llm.call(new Prompt("hi"));
            llm.call(new Prompt("hi", ChatOptions.builder().temperature(0.1).build()));
            llm.call(new Prompt("hi", OpenAiChatOptions.builder().temperature(0.1).build()));
            ChatClient.create(llm).prompt("hi").call().content();
            llm.call(new Prompt("hi", ChatOptions.builder().model("gpt").build()));
        })).as("nobody asked for another model").isEmpty();
        assertThat(warningsDuring(() -> {
            llm.call(new Prompt("hi", ChatOptions.builder().model("cheap").build()));
            llm.stream(new Prompt("hi", OpenAiChatOptions.builder().model("cheap").build())).blockLast();
        })).singleElement().asString().contains("\"cheap\"", "Failover[gpt, claude]");
    }

    private static List<String> warningsDuring(Runnable work) {
        List<String> warnings = new CopyOnWriteArrayList<>();
        Handler handler = new Handler() {
            @Override
            public void publish(LogRecord entry) {
                String text = new SimpleFormatter().formatMessage(entry);
                if (entry.getLevel() == Level.WARNING && text.contains("ignored")) warnings.add(text);
            }

            @Override
            public void flush() { }

            @Override
            public void close() { }
        };
        Logger logger = Logger.getLogger("de.entwicklertraining.failover4j");
        logger.addHandler(handler);
        try {
            work.run();
        } finally {
            logger.removeHandler(handler);
        }
        return warnings;
    }

    @Test
    void optionsOfOneProviderDoNotConfuseTheOther() {
        provider.reply("openai", Reply.error(503, ""));
        FailoverChatModel llm = FailoverChatModel.of(routes().build());
        llm.call(new Prompt("hi", OpenAiChatOptions.builder().reasoningEffort("low").maxTokens(77).build()));

        assertThat(provider.requests.get("openai")).contains("\"gpt\"", "low", "77");
        assertThat(provider.requests.get("anthropic")).contains("\"claude\"", "\"max_tokens\":77");
    }

    static class Clock {
        @Tool(description = "Tells the time")
        String time() {
            return "12:00";
        }
    }

    @Test
    void worksInAChatClientWithTools() {
        provider.reply("openai", Reply.error(503, ""));
        ChatClient chat = ChatClient.create(FailoverChatModel.of(routes().build()));
        assertThat(chat.prompt("What time is it?").tools(new Clock()).call().content()).isEqualTo("answer from anthropic");
        assertThat(provider.requests.get("openai")).contains("Tells the time");
        assertThat(provider.requests.get("anthropic")).contains("Tells the time");
    }

    record Ideas(List<String> ideas) {
    }

    @Test
    void brokenJsonIsAnUnusableAnswerIfTheClientsAreTheRoutes() {
        provider.reply("openai", Reply.ok("{ \\\"ideas\\\": [ \\\"Chatb"));
        provider.reply("anthropic", Reply.ok("{ \\\"ideas\\\": [ \\\"Chatbot\\\" ] }"));
        Failover<ChatClient> clients = Failover.of(ChatClient.create(openAi), ChatClient.create(anthropic));

        var result = clients.callForResult(chat -> chat.prompt("One idea").call().entity(Ideas.class));

        assertThat(result.value().ideas()).containsExactly("Chatbot");
        assertThat(result.failures().get(0).failure().kind()).isEqualTo(FailureKind.UNUSABLE);
    }

    @Test
    void theTraceGoesOn() {
        ObservationRegistry registry = ObservationRegistry.create();
        registry.observationConfig().observationHandler(context -> true);
        io.micrometer.context.ContextRegistry.getInstance();
        Observation observation = Observation.start("request", registry);
        try (Observation.Scope scope = observation.openScope()) {
            assertThat(Failover.of("a").<Boolean>call(route -> registry.getCurrentObservation() == observation)).isTrue();
        }
    }

    // ---- stream ----

    @Test
    void streamsFromTheNextModelIfTheFirstFails() {
        provider.reply("openai", Reply.error(503, ""));
        List<String> tokens = FailoverChatModel.of(routes().build()).stream("hi").collectList().block();
        assertThat(String.join("", tokens)).isEqualTo("answer from anthropic");
        assertThat(tokens.size()).as("token by token").isGreaterThan(2);
        assertThat(provider.asked).containsExactly("openai", "anthropic");
    }

    @Test
    void everyPieceOfAStreamSaysWhoAnswered() {
        provider.reply("openai", Reply.error(503, ""));
        assertThat(FailoverChatModel.of(routes().build()).stream(new Prompt("hi")).collectList().block())
                .allMatch(chunk -> "anthropic".equals(chunk.getMetadata().get(FailoverChatModel.ROUTE)));
    }

    @Test
    void switchesIfTheStreamBreaksBeforeTheFirstToken() {
        provider.reply("openai", Reply.brokenAfter(""));
        assertThat(String.join("", FailoverChatModel.of(routes().build()).stream("hi").collectList().block()))
                .isEqualTo("answer from anthropic");
    }

    @Test
    void doesNotMixTwoAnswersIfTheStreamBreaksLater() {
        provider.reply("openai", Reply.brokenAfter("Hello my dear"));
        FailoverChatModel llm = FailoverChatModel.of(routes().build());
        List<String> seen = new CopyOnWriteArrayList<>();
        assertThatThrownBy(() -> llm.stream("hi").doOnNext(seen::add).blockLast()).hasMessageContaining("error");
        assertThat(String.join("", seen)).isEqualTo("Hello my dear");
        assertThat(provider.asked).containsExactly("openai");
        assertThat(llm.failover().status().get(0).available()).as("but the next call goes elsewhere").isFalse();
    }

    @Test
    void cancellingTheStreamEndsTheCall() throws Exception {
        provider.reply("openai", Reply.hanging());
        FailoverChatModel llm = FailoverChatModel.of(routes().build());
        Disposable subscription = llm.stream("hi").subscribe();
        while (provider.asked.isEmpty()) Thread.sleep(10);
        subscription.dispose();
        Thread.sleep(300);
        assertThat(provider.asked).as("nobody else is asked").containsExactly("openai");
        assertThat(llm.failover().status()).allMatch(status -> status.available());
    }

    @Test
    void theNextModelHearsWhyTheFirstAnswerWasRejected() {
        FailoverChatModel llm = FailoverChatModel.of(openAi, anthropic).withCheck(response -> UnusableAnswerException
                .throwIf(response.getResult().getOutput().getText().contains("openai"), "expected 3 ideas, got 2"));
        llm.call("hi");
        assertThat(provider.requests.get("openai")).doesNotContain("expected 3 ideas");
        assertThat(provider.requests.get("anthropic")).contains("hi", "answer from openai", "expected 3 ideas, got 2");
    }

    @Test
    void countsTokensByItself() {
        FailoverChatModel llm = FailoverChatModel.of(Failover.<ChatModel>builder()
                .route("openai", openAi, o -> o.tokensPerMinute(600)).route("anthropic", anthropic).build());
        llm.call("hi");   // reserves about 500, then learns that it was much less
        llm.call("hi");
        assertThat(provider.asked).containsExactly("openai", "openai");
        llm.failover().call((model, attempt) -> {
            attempt.usedTokens(550);
            return "somebody else used a lot";
        });
        llm.call("hi");
        assertThat(provider.asked).last().isEqualTo("anthropic");
    }
}
