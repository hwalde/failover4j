package de.entwicklertraining.failover4j.langchain4j;

import dev.langchain4j.data.message.AiMessage;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.CountDownLatch;
import de.entwicklertraining.failover4j.AllRoutesFailedException;
import de.entwicklertraining.failover4j.Failover;
import de.entwicklertraining.failover4j.FailureKind;
import de.entwicklertraining.failover4j.UnusableAnswerException;
import de.entwicklertraining.failover4j.langchain4j.FakeProvider.Reply;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.anthropic.AnthropicChatModel;
import dev.langchain4j.model.anthropic.AnthropicStreamingChatModel;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.PartialResponse;
import dev.langchain4j.model.chat.response.PartialResponseContext;
import dev.langchain4j.model.chat.response.StreamingChatResponseHandler;
import dev.langchain4j.model.openai.OpenAiChatModel;
import dev.langchain4j.model.openai.OpenAiStreamingChatModel;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.logging.SimpleFormatter;
import java.util.concurrent.ExecutionException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The real OpenAI and Anthropic modules against a server that misbehaves. */
@Timeout(60)
class FailoverChatModelTest {

    private FakeProvider provider;
    private ChatModel openAi;
    private ChatModel anthropic;
    private Failover<StreamingChatModel> streaming;

    @BeforeEach
    void start() throws Exception {
        provider = new FakeProvider();
        openAi = OpenAiChatModel.builder().baseUrl(provider.url("openai") + "/v1").apiKey("test").modelName("gpt")
                .maxRetries(0).build();
        anthropic = AnthropicChatModel.builder().baseUrl(provider.url("anthropic") + "/v1").apiKey("test")
                .modelName("claude").maxRetries(0).build();
        streaming = Failover.<StreamingChatModel>builder().retries(0)
                .route("openai", OpenAiStreamingChatModel.builder().baseUrl(provider.url("openai") + "/v1").apiKey("test")
                        .modelName("gpt").build())
                .route("anthropic", AnthropicStreamingChatModel.builder().baseUrl(provider.url("anthropic") + "/v1")
                        .apiKey("test").modelName("claude").build())
                .build();
    }

    @AfterEach
    void stop() {
        provider.close();
    }

    private Failover.Builder<ChatModel> routes() {
        return Failover.<ChatModel>builder().route("openai", openAi).route("anthropic", anthropic).retries(0);
    }

    @Test
    void switchesFromOpenAiToAnthropic() {
        provider.reply("openai", Reply.error(401, "{\"error\":{\"message\":\"Incorrect API key provided\"}}"));
        FailoverChatModel llm = FailoverChatModel.of(openAi, anthropic);
        assertThat(llm.chat("hi")).isEqualTo("answer from anthropic");
        assertThat(provider.asked).containsExactly("openai", "anthropic");
        assertThat(llm.failover().status().get(0).block().kind()).isEqualTo(FailureKind.ACCOUNT);
        assertThat(llm).hasToString("FailoverChatModel[gpt, claude]");
    }

    @Test
    void recognisesWhatLangChain4jThrows() {
        assertThat(kindFor(429, "{\"error\":{\"message\":\"Rate limit reached\"}}")).isEqualTo(FailureKind.RATE_LIMITED);
        assertThat(kindFor(429, "{\"error\":{\"code\":\"insufficient_quota\"}}")).isEqualTo(FailureKind.ACCOUNT);
        assertThat(kindFor(402, "{\"error\":{\"message\":\"Insufficient credits\"}}")).isEqualTo(FailureKind.ACCOUNT);
        assertThat(kindFor(404, "{\"error\":{\"code\":\"model_not_found\"}}")).isEqualTo(FailureKind.MODEL_NOT_FOUND);
        assertThat(kindFor(400, "{\"error\":{\"code\":\"context_length_exceeded\"}}")).isEqualTo(FailureKind.CONTEXT_TOO_LONG);
        assertThat(kindFor(500, "")).isEqualTo(FailureKind.UNAVAILABLE);
    }

    private FailureKind kindFor(int status, String body) {
        provider.reply("openai", Reply.error(status, body));
        try {
            FailoverChatModel.of(routes().build().withRoutes("openai")).chat("hi");
            throw new AssertionError("should have failed");
        } catch (AllRoutesFailedException e) {
            return e.failures().get(0).failure().kind();
        }
    }

    @Test
    void anUnreachableServerIsUnavailable() {
        ChatModel nobody = OpenAiChatModel.builder().baseUrl("http://127.0.0.1:1/v1").apiKey("test").modelName("x").maxRetries(0).build();
        assertThatThrownBy(() -> FailoverChatModel.of(Failover.<ChatModel>builder().route(nobody).retries(0).build()).chat("hi"))
                .hasMessageContaining("UNAVAILABLE");
    }

    @Test
    void stopsAHangingProvider() {
        provider.reply("openai", Reply.hanging());
        assertThat(FailoverChatModel.of(routes().attemptTimeout(Duration.ofMillis(500)).build()).chat("hi"))
                .isEqualTo("answer from anthropic");
    }

    @Test
    void theRouteDecidesAboutTheModel() {
        provider.reply("openai", Reply.error(503, ""));
        FailoverChatModel.of(routes().build()).chat(ChatRequest.builder().messages(UserMessage.from("hi"))
                .modelName("gpt-something").temperature(0.3).build());
        assertThat(provider.requests.get("openai")).contains("\"gpt\"").doesNotContain("gpt-something");
        assertThat(provider.requests.get("anthropic")).contains("\"claude\"", "0.3").doesNotContain("gpt-something");
    }

    @Test
    void warnsOnceIfARequestWantsAnotherModel() {
        FailoverChatModel llm = FailoverChatModel.of(openAi, anthropic);
        ChatRequest.Builder request = ChatRequest.builder().messages(UserMessage.from("hi"));
        assertThat(warningsDuring(() -> {
            llm.chat("hi");
            llm.chat(request.temperature(0.1).build());
            llm.chat(request.modelName("gpt").build());
        })).as("nobody asked for another model").isEmpty();
        assertThat(warningsDuring(() -> {
            llm.chat(request.modelName("cheap").build());
            llm.chatAsync(request.build()).join();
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
    void emptyAndRejectedAnswersGoToTheNextModel() {
        provider.reply("openai", Reply.ok(""));
        assertThat(FailoverChatModel.of(openAi, anthropic).chat("hi")).isEqualTo("answer from anthropic");
        provider.reply("openai", Reply.ok("I would rather not"));
        assertThat(FailoverChatModel.of(openAi, anthropic).withCheck(response -> UnusableAnswerException
                .throwIf(response.aiMessage().text().contains("rather not"), "an excuse")).chat("hi"))
                .isEqualTo("answer from anthropic");
    }

    @Test
    void asyncWorksToo() throws Exception {
        provider.reply("openai", Reply.error(503, ""));
        assertThat(FailoverChatModel.of(routes().build()).chatAsync("hi").get()).isEqualTo("answer from anthropic");
    }

    // ---- streaming ----

    private final List<String> tokens = new CopyOnWriteArrayList<>();

    private ChatResponse stream(StreamingChatModel model) throws Exception {
        CompletableFuture<ChatResponse> end = new CompletableFuture<>();
        model.chat("hi", new StreamingChatResponseHandler() {
            @Override
            public void onPartialResponse(String token) {
                tokens.add(token);
            }

            @Override
            public void onCompleteResponse(ChatResponse response) {
                end.complete(response);
            }

            @Override
            public void onError(Throwable error) {
                end.completeExceptionally(error);
            }
        });
        try {
            return end.get();
        } catch (ExecutionException e) {
            throw (Exception) e.getCause();
        }
    }

    @Test
    void streamsFromTheNextModelIfTheFirstFails() throws Exception {
        provider.reply("openai", Reply.error(503, ""));
        ChatResponse response = stream(FailoverStreamingChatModel.of(streaming));
        assertThat(String.join("", tokens)).isEqualTo("answer from anthropic");
        assertThat(tokens).hasSizeGreaterThan(2);
        assertThat(response.aiMessage().text()).isEqualTo("answer from anthropic");
    }

    @Test
    void switchesIfTheStreamBreaksBeforeTheFirstToken() throws Exception {
        provider.reply("openai", Reply.brokenAfter(""));
        stream(FailoverStreamingChatModel.of(streaming));
        assertThat(String.join("", tokens)).isEqualTo("answer from anthropic");
    }

    @Test
    void doesNotMixTwoAnswersIfTheStreamBreaksLater() {
        provider.reply("openai", Reply.brokenAfter("Hello my dear"));
        assertThatThrownBy(() -> stream(FailoverStreamingChatModel.of(streaming))).isNotInstanceOf(AllRoutesFailedException.class);
        assertThat(String.join("", tokens)).isEqualTo("Hello my dear");
        assertThat(provider.asked).containsExactly("openai");
        assertThat(streaming.status().get(0).available()).isFalse();
    }

    @Test
    void tellsTheHandlerIfNobodyAnswers() {
        provider.reply("openai", Reply.error(503, ""));
        provider.reply("anthropic", Reply.error(529, "overloaded"));
        assertThatThrownBy(() -> stream(FailoverStreamingChatModel.of(streaming))).isInstanceOf(AllRoutesFailedException.class);
    }

    // ---- the user's handler ----

    @Test
    void cancellingFromTheHandlerEndsTheCallAndReleasesTheRoute() throws Exception {
        Failover<StreamingChatModel> llm = Failover.<StreamingChatModel>builder().retries(0)
                .cooldown(Duration.ofMillis(50), Duration.ofMillis(50))
                .route("openai", streaming.routes().get(0)).route("anthropic", streaming.routes().get(1)).build();
        provider.reply("openai", Reply.error(503, ""));
        stream(FailoverStreamingChatModel.of(llm));
        provider.reply("openai", Reply.ok("hello again"));
        Thread.sleep(100);   // the cooldown is over, the next call is the probe

        CompletableFuture<Void> cancelled = new CompletableFuture<>();
        List<Object> unexpected = new CopyOnWriteArrayList<>();
        FailoverStreamingChatModel.of(llm).chat("hi", new StreamingChatResponseHandler() {
            @Override
            public void onPartialResponse(PartialResponse partial, PartialResponseContext context) {
                context.streamingHandle().cancel();
                cancelled.complete(null);
            }

            @Override
            public void onCompleteResponse(ChatResponse response) {
                unexpected.add(response);
            }

            @Override
            public void onError(Throwable error) {
                unexpected.add(error);
            }
        });
        cancelled.get();
        Thread.sleep(200);
        assertThat(unexpected).isEmpty();
        assertThat(llm.status()).allMatch(status -> status.available());
        provider.asked.clear();
        stream(FailoverStreamingChatModel.of(llm));
        assertThat(provider.asked).as("the cancelled call was the probe and has released the route").containsExactly("openai");
    }

    @Test
    void aHandlerThatFailsAtTheEndHearsAboutIt() throws Exception {
        CompletableFuture<Throwable> heard = new CompletableFuture<>();
        FailoverStreamingChatModel.of(streaming).chat("hi", new StreamingChatResponseHandler() {
            @Override
            public void onCompleteResponse(ChatResponse response) {
                throw new IllegalStateException("could not save");
            }

            @Override
            public void onError(Throwable error) {
                heard.complete(error);
            }
        });
        assertThat(heard.get()).hasMessage("could not save");
    }

    @Test
    void aHandlerThatFailsInBetweenBlocksNobody() throws Exception {
        CompletableFuture<Throwable> heard = new CompletableFuture<>();
        FailoverStreamingChatModel.of(streaming).chat("hi", new StreamingChatResponseHandler() {
            @Override
            public void onPartialResponse(String token) {
                throw new java.io.UncheckedIOException(new java.io.IOException("Broken pipe"));
            }

            @Override
            public void onCompleteResponse(ChatResponse response) {
            }

            @Override
            public void onError(Throwable error) {
                heard.complete(error);
            }
        });
        assertThat(heard.get()).isInstanceOf(java.io.UncheckedIOException.class);
        assertThat(streaming.status()).allMatch(status -> status.available());
    }

    @Test
    void theNextModelHearsWhyTheFirstAnswerWasRejected() {
        FailoverChatModel llm = FailoverChatModel.of(openAi, anthropic).withCheck(response -> UnusableAnswerException
                .throwIf(response.aiMessage().text().contains("openai"), "expected 3 ideas, got 2"));
        llm.chat("hi");
        assertThat(provider.requests.get("openai")).doesNotContain("expected 3 ideas");
        assertThat(provider.requests.get("anthropic")).contains("hi", "answer from openai", "expected 3 ideas, got 2");
    }

    @Test
    void nothingOfAnAbandonedModelReachesTheHandler() throws Exception {
        CountDownLatch lateIsDone = new CountDownLatch(1);
        StreamingChatModel slow = new StreamingChatModel() {
            @Override
            public void doChat(ChatRequest request, StreamingChatResponseHandler handler) {
                Thread.ofPlatform().daemon().start(() -> {
                    try {
                        Thread.sleep(300);
                        handler.onPartialResponse("late");
                    } catch (InterruptedException | RuntimeException tooLate) {
                        handler.onUnmappedRawEvent("late");
                    } finally {
                        lateIsDone.countDown();
                    }
                });
            }
        };
        StreamingChatModel good = new StreamingChatModel() {
            @Override
            public void doChat(ChatRequest request, StreamingChatResponseHandler handler) {
                handler.onPartialResponse("good");
                handler.onUnmappedRawEvent("good raw");
                handler.onCompleteResponse(ChatResponse.builder().aiMessage(AiMessage.from("good")).build());
            }
        };
        List<Object> seen = new CopyOnWriteArrayList<>();
        FailoverStreamingChatModel.of(Failover.<StreamingChatModel>builder().route("slow", slow).route("good", good)
                .attemptTimeout(Duration.ofMillis(100)).build()).chat("hi", new StreamingChatResponseHandler() {
            @Override
            public void onPartialResponse(String text) {
                seen.add(text);
            }

            @Override
            public void onUnmappedRawEvent(Object event) {
                seen.add(event);
            }

            @Override
            public void onCompleteResponse(ChatResponse response) {
            }

            @Override
            public void onError(Throwable error) {
                seen.add(error);
            }
        });
        assertThat(lateIsDone.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(seen).containsExactly("good", "good raw");
    }

    @Test
    void countsTokensByItself() {
        FailoverChatModel llm = FailoverChatModel.of(Failover.<ChatModel>builder()
                .route("openai", openAi, o -> o.tokensPerMinute(600)).route("anthropic", anthropic).build());
        llm.chat("hi");   // reserves about 500, then learns that it was much less
        llm.chat("hi");
        assertThat(provider.asked).containsExactly("openai", "openai");
        llm.failover().call((model, attempt) -> {
            attempt.usedTokens(550);
            return "somebody else used a lot";
        });
        llm.chat("hi");
        assertThat(provider.asked).last().isEqualTo("anthropic");
    }
}
