package de.entwicklertraining.failover4j.sdk;

import com.anthropic.client.okhttp.AnthropicOkHttpClient;
import com.anthropic.models.messages.MessageCreateParams;
import com.google.genai.Client;
import com.google.genai.types.HttpOptions;
import com.google.genai.types.HttpRetryOptions;
import com.openai.client.okhttp.OpenAIOkHttpClient;
import com.openai.models.chat.completions.ChatCompletionCreateParams;
import com.sun.net.httpserver.HttpServer;
import de.entwicklertraining.api.base.ApiClient;
import de.entwicklertraining.api.base.ApiClientSettings;
import de.entwicklertraining.api.base.ApiHttpConfiguration;
import de.entwicklertraining.cancellation.CancellationException;
import de.entwicklertraining.cancellation.CancellationTokenSource;
import de.entwicklertraining.failover4j.Failover;
import de.entwicklertraining.failover4j.Failure;
import de.entwicklertraining.failover4j.FailureKind;
import de.entwicklertraining.api.base.streaming.StreamingResponseHandler;
import de.entwicklertraining.openrouter4j.OpenRouterClient;
import de.entwicklertraining.openrouter4j.OpenRouterToolDefinition;
import de.entwicklertraining.openrouter4j.OpenRouterToolResult;
import de.entwicklertraining.openrouter4j.chat.completion.OpenRouterChatCompletionResponse;
import org.json.JSONObject;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.bedrockruntime.BedrockRuntimeClient;

import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The core knows none of these SDKs. It has to understand their exceptions all the same. */
class SdkTest {

    private static final int HANGS = -1;
    private static final Duration SECOND = Duration.ofSeconds(1);
    /** These keep the headers, so a Retry-After must arrive. */
    private static final Set<String> KEEPS_HEADERS = Set.of("openai-java", "anthropic-java");

    private static HttpServer server;
    private static volatile int status;
    private static volatile String body;

    @BeforeAll
    static void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/", exchange -> {
            try (exchange) {
                exchange.getRequestBody().readAllBytes();
                if (status == HANGS) Thread.sleep(5_000);
                byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Retry-After", "7");
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(status == HANGS ? 200 : status, bytes.length);
                exchange.getResponseBody().write(bytes);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        server.start();
    }

    @AfterAll
    static void stop() {
        server.stop(0);
    }

    private static Map<String, Callable<?>> sdks() {
        String url = "http://127.0.0.1:" + server.getAddress().getPort();
        Map<String, Callable<?>> sdks = new LinkedHashMap<>();

        var openAi = OpenAIOkHttpClient.builder().baseUrl(url).apiKey("test").timeout(SECOND).maxRetries(0).build();
        sdks.put("openai-java", () -> openAi.chat().completions().create(
                ChatCompletionCreateParams.builder().model("m").addUserMessage("hi").build()));

        var anthropic = AnthropicOkHttpClient.builder().baseUrl(url).apiKey("test").timeout(SECOND).maxRetries(0).build();
        sdks.put("anthropic-java", () -> anthropic.messages().create(
                MessageCreateParams.builder().model("m").maxTokens(5).addUserMessage("hi").build()));

        var gemini = Client.builder().apiKey("test").httpOptions(HttpOptions.builder().baseUrl(url).timeout(1000)
                .retryOptions(HttpRetryOptions.builder().attempts(1)).build()).build();
        sdks.put("google-genai", () -> gemini.models.generateContent("m", "hi", null));

        var bedrock = BedrockRuntimeClient.builder().endpointOverride(URI.create(url)).region(Region.US_EAST_1)
                .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create("test", "test")))
                .overrideConfiguration(c -> c.retryStrategy(r -> r.maxAttempts(1)).apiCallTimeout(SECOND)).build();
        sdks.put("bedrock", () -> bedrock.converse(c -> c.modelId("m")
                .messages(m -> m.role("user").content(x -> x.text("hi")))));

        var openRouter = openRouter();
        sdks.put("openrouter4j", () -> openRouter.chat().completion().model("m").addMessage("user", "hi")
                .maxExecutionTimeInSeconds(1).execute());
        return sdks;
    }

    private static OpenRouterClient openRouter() {
        return new OpenRouterClient(ApiClientSettings.builder().build(), ApiHttpConfiguration.builder()
                .header("Authorization", "Bearer test").build(), "http://127.0.0.1:" + server.getAddress().getPort());
    }

    @Test
    void knowsTheExceptionsOfApiBase() {
        assertThat(Failure.of(new CancellationException("Request was canceled")).kind()).isEqualTo(FailureKind.CANCELLED);
        assertThat(Failure.of(new ApiClient.ApiResponseUnusableException("Unknown tool requested: x")).kind())
                .isEqualTo(FailureKind.UNUSABLE);
        assertThat(Failure.of(new ApiClient.ApiResponseUnusableException("Model refused to comply: I cannot help with that")).kind())
                .isEqualTo(FailureKind.REFUSED);
        var limit = new ApiClient.HTTP_429_RateLimitOrQuotaException("slow down");
        assertThat(Failure.of(limit).kind()).isEqualTo(FailureKind.RATE_LIMITED);
        limit.setType(ApiClient.HTTP_429_RateLimitOrQuotaException.ExceptionType.Quota);
        assertThat(Failure.of(limit).kind()).isEqualTo(FailureKind.ACCOUNT);
    }

    /** An error of the provider can arrive with status 200. */
    @ParameterizedTest
    @CsvSource({"429, Rate limit exceeded, RATE_LIMITED", "502, Provider returned error, UNAVAILABLE",
            "402, Insufficient credits, ACCOUNT", "400, maximum context length is 8 tokens, CONTEXT_TOO_LONG",
            "504, Upstream idle timeout exceeded, TIMEOUT"})
    void readsErrorsInsideOfAResponseWithStatus200(int code, String message, FailureKind expected) {
        status = 200;
        String error = "\"error\":{\"code\":" + code + ",\"message\":\"" + message + "\"}";
        body = "{" + error + "}";
        assertThatThrownBy(() -> openRouter().chat().completion().model("m").addMessage("user", "hi").execute())
                .satisfies(e -> assertThat(Failure.of(e).kind()).as("%s", e).isEqualTo(expected));

        // After a stream with tools it is throwOnError() that says so, with the same exception as for a useless answer.
        var streamed = new OpenRouterChatCompletionResponse(new JSONObject(body), null);
        assertThatThrownBy(streamed::throwOnError)
                .isInstanceOf(ApiClient.ApiResponseUnusableException.class)
                .satisfies(e -> assertThat(Failure.of(e).kind()).as("%s", e).isEqualTo(expected));
    }

    /** Two kinds of 402: the credit is only tied up in running requests, or it does not suffice. */
    @ParameterizedTest
    @CsvSource({"in_flight_budget_exhausted, openrouter_in_flight_budget, RATE_LIMITED",
            "weight_exceeds_budget, openrouter_credits, ACCOUNT", "key_limit, openrouter_key_limit, ACCOUNT"})
    void tellsTheTwoKindsOf402Apart(String reason, String source, FailureKind expected) {
        status = 402;
        body = "{\"error\":{\"code\":402,\"message\":\"This request requires more credits.\",\"metadata\":{\"reason\":\""
                + reason + "\",\"limit_source\":\"" + source + "\"}}}";
        for (String sdk : List.of("openrouter4j", "openai-java")) {
            assertThatThrownBy(() -> sdks().get(sdk).call()).satisfies(e -> {
                Failure failure = Failure.of(e);
                assertThat(failure.kind()).as("%s: %s", sdk, e).isEqualTo(expected);
                assertThat(failure.retryAfter()).isEqualTo(Duration.ofSeconds(7));
            });
        }
    }

    /** What docs/integrations.md says about streams with OpenRouter4J. If one of these fails, that advice is outdated. */
    @Test
    void openRouter4JReportsABrokenStreamOnlyToTheHandler() {
        var heard = new Heard();
        stream("Hel", "", false, heard);   // no [DONE]
        assertThat(heard.errors).singleElement()
                .satisfies(e -> assertThat(Failure.of(e).kind()).as("%s", e).isEqualTo(FailureKind.UNAVAILABLE));
    }

    @ParameterizedTest
    @ValueSource(strings = {"Hel", ""})   // the error can come before the first token, too
    void openRouter4JReportsAnErrorInsideTheStreamOnlyWithTools(String before) {
        String error = "data: {\"error\":{\"code\":429,\"message\":\"Rate limit exceeded\"},"
                + "\"choices\":[{\"index\":0,\"delta\":{\"content\":\"\"},\"finish_reason\":\"error\"}]}\n\ndata: [DONE]\n\n";
        var heard = new Heard();
        assertThatThrownBy(() -> stream(before, error, true, heard).throwOnError())
                .satisfies(e -> assertThat(Failure.of(e).kind()).as("%s", e).isEqualTo(FailureKind.RATE_LIMITED));
        assertThat(stream(before, error, false, heard).hasError()).isFalse();
        assertThat(heard.errors).isEmpty();
    }

    private static OpenRouterChatCompletionResponse stream(String token, String rest, boolean tools, Heard heard) {
        status = 200;
        body = (token.isEmpty() ? "" : "data: {\"choices\":[{\"index\":0,\"delta\":{\"content\":\"" + token + "\"}}]}\n\n") + rest;
        var request = openRouter().chat().completion().model("m").addMessage("user", "hi");
        if (tools) {
            request.addTool(OpenRouterToolDefinition.builder("clock").description("Says the time")
                    .callback(context -> OpenRouterToolResult.of(new JSONObject().put("time", "noon"))).build());
        }
        return request.stream(heard).execute();
    }

    private static class Heard implements StreamingResponseHandler<String> {

        final List<Throwable> errors = new ArrayList<>();

        @Override
        public void onData(String data) {
        }

        @Override
        public void onComplete() {
        }

        @Override
        public void onError(Throwable error) {
            errors.add(error);
        }
    }

    @RepeatedTest(5)
    void aCancelledTokenDoesNotAskTheNextModel() {
        status = HANGS;
        body = "";
        List<String> asked = new ArrayList<>();
        try (var source = CancellationTokenSource.create(Duration.ofMillis(300))) {
            assertThatThrownBy(() -> Failover.of("a", "b").call(model -> {
                asked.add(model);
                return openRouter().chat().completion().model(model).addMessage("user", "hi")
                        .setCancelToken(source.getToken()).execute().assistantMessage();
            })).satisfies(e -> assertThat(Failure.of(e).kind()).as("%s", e).isEqualTo(FailureKind.CANCELLED));   // the class depends on who notices first
        }
        assertThat(asked).containsExactly("a");
    }

    private record Case(int status, String message, FailureKind expected) {
    }

    static List<Arguments> cases() {
        List<Case> cases = List.of(
                new Case(429, "Rate limit reached for requests", FailureKind.RATE_LIMITED),
                new Case(429, "insufficient_quota", FailureKind.ACCOUNT),
                new Case(401, "Unauthorized", FailureKind.ACCOUNT),
                new Case(403, "Key limit exceeded", FailureKind.ACCOUNT),
                new Case(404, "model_not_found", FailureKind.MODEL_NOT_FOUND),
                new Case(400, "prompt is too long: 9 tokens > 8 maximum", FailureKind.CONTEXT_TOO_LONG),
                new Case(400, "Unknown parameter: 'foo'", FailureKind.BAD_REQUEST),
                new Case(400, "Provider returned error", FailureKind.NOT_SUPPORTED),
                new Case(500, "Internal server error", FailureKind.UNAVAILABLE),
                new Case(503, "The model is overloaded", FailureKind.UNAVAILABLE),
                new Case(HANGS, "", FailureKind.TIMEOUT));
        List<Arguments> arguments = new ArrayList<>();
        sdks().forEach((name, call) -> cases.forEach(c -> arguments.add(
                Arguments.of(name, c.status(), c.message(), c.expected(), call))));
        return arguments;
    }

    @ParameterizedTest(name = "{0}: {1} {2} -> {3}")
    @MethodSource("cases")
    void understands(String sdk, int httpStatus, String message, FailureKind expected, Callable<?> call) {
        status = httpStatus;
        body = "{\"type\":\"error\",\"message\":\"" + message + "\",\"error\":{\"message\":\"" + message
                + "\",\"type\":\"some_error\",\"code\":" + Math.max(httpStatus, 200) + ",\"status\":\"SOME\"}}";
        Failure failure = null;
        try {
            call.call();
        } catch (Exception e) {
            failure = Failure.of(e);
        }
        assertThat(failure).as("the SDK threw something").isNotNull();
        assertThat(failure.kind()).as(failure.toString()).isEqualTo(expected);
        if (KEEPS_HEADERS.contains(sdk) && httpStatus != HANGS) {
            assertThat(failure.retryAfter()).isEqualTo(Duration.ofSeconds(7));
        }
    }
}
