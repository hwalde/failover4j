package de.entwicklertraining.failover4j.sdk;

import com.anthropic.client.okhttp.AnthropicOkHttpClient;
import com.anthropic.models.messages.MessageCreateParams;
import com.google.genai.Client;
import com.google.genai.types.HttpOptions;
import com.google.genai.types.HttpRetryOptions;
import com.openai.client.okhttp.OpenAIOkHttpClient;
import com.openai.models.chat.completions.ChatCompletionCreateParams;
import com.sun.net.httpserver.HttpServer;
import de.entwicklertraining.api.base.ApiClientSettings;
import de.entwicklertraining.api.base.ApiHttpConfiguration;
import de.entwicklertraining.failover4j.Failure;
import de.entwicklertraining.failover4j.FailureKind;
import de.entwicklertraining.openrouter4j.OpenRouterClient;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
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

        var openRouter = new OpenRouterClient(ApiClientSettings.builder().build(),
                ApiHttpConfiguration.builder().header("Authorization", "Bearer test").build(), url);
        sdks.put("openrouter4j", () -> openRouter.chat().completion().model("m").addMessage("user", "hi")
                .maxExecutionTimeInSeconds(1).execute());
        return sdks;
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
