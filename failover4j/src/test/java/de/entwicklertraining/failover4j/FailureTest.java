package de.entwicklertraining.failover4j;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.List;
import java.io.IOException;
import java.net.ConnectException;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Map;
import java.util.concurrent.CompletionException;

import static de.entwicklertraining.failover4j.FailoverTest.http;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** What the providers really say, and what it means. */
class FailureTest {

    @ParameterizedTest(name = "{0} {1}")
    @CsvSource(quoteCharacter = '`', delimiter = '|', textBlock = """
            # OpenAI
            429 | Rate limit reached for requests                                                     | RATE_LIMITED
            429 | {"error":{"message":"You exceeded your current quota","code":"insufficient_quota"}} | ACCOUNT
            429 | {"error":{"code":"organization_usage_limit_exceeded"}}                              | ACCOUNT
            429 | {"error":{"type":"insufficient_quota","code":"credit_balance_exhausted"}}           | ACCOUNT
            429 | {"error":{"code":"organization_spend_limit_exceeded"}}                              | ACCOUNT
            429 | {"error":{"code":"project_spend_limit_exceeded"}}                                   | ACCOUNT
            429 | {"error":{"code":"api_key_spend_limit_exceeded"}}                                   | ACCOUNT
            429 | {"error":{"type":"rate_limit_error","code":"slow_down"}}                            | RATE_LIMITED
            429 | You have no credits remaining.                                                       | ACCOUNT
            401 | Incorrect API key provided                                                          | ACCOUNT
            403 | {"error":{"code":"unsupported_country_region_territory"}}                           | ACCOUNT
            404 | {"error":{"code":"model_not_found"}}                                                | MODEL_NOT_FOUND
            400 | {"error":{"code":"context_length_exceeded"}}                                        | CONTEXT_TOO_LONG
            400 | {"error":{"code":"content_policy_violation"}}                                       | REFUSED
            400 | Unsupported parameter: 'max_tokens' is not supported with this model                | BAD_REQUEST
            503 | {"error":{"code":"server_is_overloaded"}}                                           | UNAVAILABLE
            # Anthropic
            429 | {"type":"error","error":{"type":"rate_limit_error"}}                                | RATE_LIMITED
            429 | {"error":{"type":"rate_limit_error","details":{"error_code":"enforced_spend_limit_reached"}}} | ACCOUNT
            429 | {"error":{"type":"rate_limit_error","details":{"error_code":"ramp_limit_exceeded"}}} | RATE_LIMITED
            402 | {"error":{"type":"billing_error"}}                                                  | ACCOUNT
            400 | Your credit balance is too low to access the Anthropic API                          | ACCOUNT
            400 | You have reached your specified API usage limits                                    | ACCOUNT
            404 | {"error":{"type":"not_found_error","message":"model: claude-3 was not found"}}      | MODEL_NOT_FOUND
            400 | prompt is too long: 210000 tokens > 200000 maximum                                  | CONTEXT_TOO_LONG
            413 | {"error":{"type":"request_too_large"}}                                              | CONTEXT_TOO_LONG
            400 | Output blocked by content filtering policy                                          | REFUSED
            529 | {"error":{"type":"overloaded_error"}}                                               | UNAVAILABLE
            # Gemini: the limit per minute sounds like an empty wallet, but is none
            429 | You exceeded your current quota, please check your plan and billing details. Please retry in 30.5s. RESOURCE_EXHAUSTED | RATE_LIMITED
            402 | Your prepayment credits are depleted                                                | ACCOUNT
            403 | Org member budget limit exceeded (weekly limit)                                     | ACCOUNT
            400 | API key not valid. Please pass a valid API key.                                     | ACCOUNT
            400 | Please pass a valid API key                                                         | ACCOUNT
            400 | User location is not supported for the API use                                      | ACCOUNT
            400 | The input token count (2000000) exceeds the maximum number of tokens allowed (1048576). | CONTEXT_TOO_LONG
            503 | The model is overloaded. UNAVAILABLE                                                | UNAVAILABLE
            # Mistral
            400 | {"object":"error","message":"Invalid model: x","type":"invalid_model","code":"1500"} | MODEL_NOT_FOUND
            400 | {"object":"error","type":"invalid_request_prompt_too_long","code":"3059"}           | CONTEXT_TOO_LONG
            # DeepSeek
            402 | Insufficient Balance                                                                | ACCOUNT
            422 | Invalid parameters                                                                  | BAD_REQUEST
            # OpenRouter
            400 | foo/bar is not a valid model ID                                                     | MODEL_NOT_FOUND
            404 | No endpoints found supporting your data region                                      | MODEL_NOT_FOUND
            404 | No endpoints found that support tool use                                            | NOT_SUPPORTED
            403 | Key limit exceeded (monthly limit)                                                  | ACCOUNT
            403 | {"error":{"code":403,"metadata":{"error_type":"refusal"}}}                          | REFUSED
            429 | Rate limit exceeded: free-models-per-day                                            | RATE_LIMITED
            502 | Provider returned error                                                             | UNAVAILABLE
            429 | {"error":{"message":"Provider returned error","metadata":{"raw":"temporarily rate-limited upstream"}}} | RATE_LIMITED
            400 | {"error":{"message":"Provider returned error","code":400,"metadata":{"raw":"{\"message\":\"Could not process image\"}"}}} | NOT_SUPPORTED
            422 | {"error":{"message":"Provider returned error","code":422}}                          | NOT_SUPPORTED
            400 | {"error":{"message":"Provider returned error","metadata":{"raw":"prompt is too long: 9 tokens > 8 maximum"}}} | CONTEXT_TOO_LONG
            400 | {"error":{"message":"Input required: specify prompt or messages","code":400}}       | BAD_REQUEST
            # Azure and Bedrock
            404 | {"error":{"code":"DeploymentNotFound"}}                                             | MODEL_NOT_FOUND
            400 | {"error":{"innererror":{"code":"ResponsibleAIPolicyViolation"}}}                    | REFUSED
            429 | Too many tokens, please wait before trying again                                    | RATE_LIMITED
            400 | Input is too long for requested model                                               | CONTEXT_TOO_LONG
            403 | You don't have access to the model with the specified model ID.                     | MODEL_NOT_FOUND
            424 | The model returned an error                                                         | UNAVAILABLE
            """)
    void understandsTheProviders(int status, String body, FailureKind expected) {
        assertThat(Failure.of(http(status, body)).kind()).isEqualTo(expected);
        // Many libraries only keep the text: Spring AI's retry handler, api-base, and everybody's own HTTP client.
        assertThat(Failure.of(new RuntimeException(status + " - " + body)).kind()).isEqualTo(expected);
        assertThat(Failure.of(new RuntimeException("Unexpected HTTP status " + status + " - " + body)).kind()).isEqualTo(expected);
    }

    @Test
    void understandsWhatHappensWithoutAResponse() {
        assertThat(kind(new ConnectException("Connection refused"))).isEqualTo(FailureKind.UNAVAILABLE);
        assertThat(kind(new HttpConnectTimeoutException("HTTP connect timed out"))).isEqualTo(FailureKind.UNAVAILABLE);
        assertThat(kind(new SocketTimeoutException("Read timed out"))).isEqualTo(FailureKind.TIMEOUT);
        assertThat(kind(new CompletionException(new RuntimeException("Request failed", new SocketTimeoutException("timeout")))))
                .isEqualTo(FailureKind.TIMEOUT);
        assertThat(kind(new SocketTimeoutException("Connect timed out"))).isEqualTo(FailureKind.UNAVAILABLE);
        assertThat(kind(new RuntimeException("Request timed out after 60s", new java.net.SocketException("Socket closed"))))
                .isEqualTo(FailureKind.TIMEOUT);
        assertThat(kind(new IOException("Connection reset"))).isEqualTo(FailureKind.UNAVAILABLE);
        ConnectException unknownHost = new ConnectException();
        unknownHost.initCause(new java.nio.channels.UnresolvedAddressException());   // an IllegalArgumentException!
        assertThat(kind(unknownHost)).isEqualTo(FailureKind.UNAVAILABLE);
        assertThat(kind(new java.util.concurrent.CancellationException())).isEqualTo(FailureKind.CANCELLED);
        assertThat(kind(new RuntimeException("Maximum retries exhausted", http(429, "Rate limit")))).isEqualTo(FailureKind.RATE_LIMITED);
    }

    @Test
    void yourOwnBugsAreNotTheProvidersFault() {
        assertThat(kind(new NullPointerException())).isEqualTo(FailureKind.BAD_REQUEST);
        assertThat(kind(new IllegalArgumentException("temperature must be positive"))).isEqualTo(FailureKind.BAD_REQUEST);
        assertThat(kind(new RuntimeException("something strange"))).isEqualTo(FailureKind.UNKNOWN);
    }

    @Test
    void aStatusInYourOwnMessagesIsNotTheOneOfTheProvider() {
        assertThat(kind(new IllegalStateException("order service: status 404 for order 17"))).isEqualTo(FailureKind.BAD_REQUEST);
        assertThat(kind(new IllegalStateException("HTTP 503"))).as("a home-made client").isEqualTo(FailureKind.UNAVAILABLE);
    }

    @Test
    void anAnswerThatCannotBeReadIsUnusable() {
        assertThat(kind(new NumberFormatException("For input string: \"about 5\""))).isEqualTo(FailureKind.UNUSABLE);
        assertThat(kind(new java.time.format.DateTimeParseException("no date", "soon", 0))).isEqualTo(FailureKind.UNUSABLE);
        assertThat(kind(org.assertj.core.api.Assertions.catchThrowable(() -> FailureKind.valueOf("MAYBE")))).isEqualTo(FailureKind.UNUSABLE);
    }

    /** Same name as the one of the JDK, but not related to it. So does CancellationToken4J. */
    static class CancellationException extends RuntimeException {
        CancellationException(Throwable cause) { super("stopped", cause); }
    }

    static class ApiResponseUnusableException extends RuntimeException {
        ApiResponseUnusableException(String message, Throwable cause) { super(message, cause); }
    }

    static class SubscriptionCancellationException extends RuntimeException { }

    static class ConnectionUnusableException extends RuntimeException { }

    @Test
    void recognisesCancellationsAndUselessAnswersOfOthersByName() {
        assertThat(kind(new CancellationException(null))).isEqualTo(FailureKind.CANCELLED);
        assertThat(kind(new RuntimeException("Request failed", new CancellationException(null)))).isEqualTo(FailureKind.CANCELLED);
        for (String text : List.of("Unknown tool requested: rate limit", "Unknown tool requested: check_timeout",
                "Unknown or missing tool name: get_rate_limit", "Failed to parse tool call arguments for check_timeout: ...",
                "No content to parse")) {
            assertThat(kind(new ApiResponseUnusableException(text, null))).as(text).isEqualTo(FailureKind.UNUSABLE);
        }
        assertThat(kind(new ApiResponseUnusableException("Cannot be read", new IOException("Connection reset"))))
                .as("the connection is to blame").isEqualTo(FailureKind.UNAVAILABLE);
        assertThat(kind(new ApiResponseUnusableException("Error inside the response: Provider returned error", null)))
                .as("the provider is to blame").isEqualTo(FailureKind.UNAVAILABLE);

        assertThat(kind(new SubscriptionCancellationException())).isEqualTo(FailureKind.UNKNOWN);
        assertThat(kind(new ConnectionUnusableException())).isEqualTo(FailureKind.UNKNOWN);
    }

    public enum LimitType { RATE_LIMIT, QUOTA }

    /** One exception for every 429, and a type that tells them apart. */
    public static class TypedLimitException extends RuntimeException {
        private final Object type;

        TypedLimitException(int status, Object type) {
            super("HTTP " + status);
            this.type = type;
        }

        public Object getType() { return type; }
    }

    @Test
    void aTypeCanSayThatTheQuotaIsUsedUp() {
        assertThat(kind(new TypedLimitException(429, LimitType.QUOTA))).isEqualTo(FailureKind.ACCOUNT);
        assertThat(kind(new TypedLimitException(429, LimitType.RATE_LIMIT))).isEqualTo(FailureKind.RATE_LIMITED);
        assertThat(kind(new TypedLimitException(429, null))).isEqualTo(FailureKind.RATE_LIMITED);
        assertThat(kind(new TypedLimitException(429, "quota"))).as("a text can mean both").isEqualTo(FailureKind.RATE_LIMITED);
        assertThat(kind(new TypedLimitException(503, LimitType.QUOTA))).isEqualTo(FailureKind.UNAVAILABLE);
    }

    @Test
    void survivesStrangeTexts() {
        assertThat(Failure.of(new RuntimeException("retry in " + "1s".repeat(9000))).kind()).isNotNull();
    }

    @Test
    void doesNotRepeatKeys() {
        assertThat(Failure.of(http(400, "GET /v1?key=AIzaSyFAKEFAKE&x=1, Authorization: Bearer sk-or-v1-123456789")).message())
                .doesNotContain("FAKE", "123456789").contains("x=1");
    }

    private static FailureKind kind(Throwable error) {
        return Failure.of(error).kind();
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', textBlock = """
            Retry-After    | 20    | 20000
            retry-after    | 1.5   | 1500
            retry-after-ms | 250   | 250
            Retry-After    | soon  |
            Retry-After    | 0     |
            """)
    void readsHowLongToWaitFromHeaders(String header, String value, Long millis) {
        assertThat(Failure.of(http(429, "", header, value)).retryAfter())
                .isEqualTo(millis == null ? null : Duration.ofMillis(millis));
    }

    @Test
    void readsDatesToo() {
        String date = DateTimeFormatter.RFC_1123_DATE_TIME.format(ZonedDateTime.now(ZoneOffset.UTC).plusSeconds(60));
        assertThat(Failure.of(http(503, "", "Retry-After", date)).retryAfter())
                .isBetween(Duration.ofSeconds(55), Duration.ofSeconds(61));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', textBlock = """
            {"error":{"details":[{"@type":"type.googleapis.com/google.rpc.RetryInfo","retryDelay":"37s"}]}} | 37000
            Rate limit reached. Please try again in 6m0s.    | 360000
            Rate limit reached. Please try again in 1.5s.    | 1500
            Rate limit reached. Please try again in 20ms.    | 20
            Please retry in 30.5s.                           | 30500
            Please retry after 7 seconds.                    | 7000
            Please try again in 20 seconds.                  | 20000
            Please try again in 20 milliseconds.             |
            Rate limit reached.                              |
            """)
    void readsHowLongToWaitFromTheText(String body, Long millis) {
        assertThat(Failure.of(http(429, body)).retryAfter()).isEqualTo(millis == null ? null : Duration.ofMillis(millis));
    }

    /** The shapes of other people's exceptions. */
    public static class SpringLike extends RuntimeException {
        public record Status(int value) { }

        public Status getStatusCode() { return new Status(429); }

        public String getResponseBodyAsString() { return "{\"error\":{\"code\":\"insufficient_quota\"}}"; }

        public Map<String, java.util.List<String>> getResponseHeaders() {
            return Map.of("retry-after", java.util.List.of("3"));
        }
    }

    @Test
    void readsExceptionsItHasNeverSeen() {
        Failure failure = Failure.of(new RuntimeException("Request failed", new SpringLike()));
        assertThat(failure.kind()).isEqualTo(FailureKind.ACCOUNT);
        assertThat(failure.status()).isEqualTo(429);
        assertThat(failure.retryAfter()).isEqualTo(Duration.ofSeconds(3));
    }

    @Test
    void theMessageIsShortAndSaysWhatHappened() {
        Failure failure = Failure.of(new RuntimeException("Request failed", new SocketTimeoutException("Read timed out")));
        assertThat(failure).hasToString("TIMEOUT: Request failed: Read timed out");
        assertThat(Failure.of(http(500, "<html>" + "x".repeat(5000))).message()).hasSizeLessThanOrEqualTo(300);
    }

    @Test
    void checksResponsesOfThePlainHttpClient() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        Map<String, String> bodies = Map.of(
                "/200/fine", "{\"choices\":[{\"finish_reason\":\"stop\",\"message\":{\"content\":\"an \\\"error\\\":{\"}}]}",
                "/200/top", "{\"error\":{\"code\":502,\"message\":\"Provider returned error\"},\"user_id\":\"u\"}",
                "/200/choice", "{\"id\":\"1\",\"choices\":[{\"finish_reason\":\"error\",\"error\":{\"code\":502,\"message\":\"x\"}}]}",
                "/429/limit", "slow down");
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            byte[] body = bodies.get(path).getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Retry-After", "5");
            exchange.sendResponseHeaders(Integer.parseInt(path.substring(1, 4)), body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        try (HttpClient client = HttpClient.newHttpClient()) {
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            HttpRequest.Builder request = HttpRequest.newBuilder();
            assertThat(HttpFailureException.check(client.send(request.uri(URI.create(base + "/200/fine")).build(),
                    HttpResponse.BodyHandlers.ofString())).statusCode()).isEqualTo(200);
            for (String path : new String[]{"/200/top", "/200/choice"}) {
                var response = client.send(request.uri(URI.create(base + path)).build(), HttpResponse.BodyHandlers.ofString());
                assertThatThrownBy(() -> HttpFailureException.check(response))
                        .satisfies(e -> assertThat(kind(e)).isEqualTo(FailureKind.UNAVAILABLE));
            }
            var limit = client.send(request.uri(URI.create(base + "/429/limit")).build(), HttpResponse.BodyHandlers.ofString());
            assertThatThrownBy(() -> HttpFailureException.check(limit)).satisfies(e -> assertThat(Failure.of(e))
                    .extracting(Failure::kind, Failure::retryAfter)
                    .containsExactly(FailureKind.RATE_LIMITED, Duration.ofSeconds(5)));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void keysInHeadersAndJsonAreMasked() {
        for (String text : new String[]{"GET /v1?x=1&api_key=abcdef123456", "x-api-key: abcdef123456", "{\"api_key\":\"abcdef123456\"}"}) {
            assertThat(Failure.of(new RuntimeException(text)).message()).doesNotContain("abcdef123456").contains("***");
        }
    }

    @Test
    void anUnwelcomeQuestionIsNotAnAccountProblem() {
        for (String text : List.of("Your request violates our usage policies", "Rejected by our safety system",
                "This content is against our acceptable use policy",
                "Your prompt was flagged as violating our usage policy. Repeated violations may result in your account being suspended.")) {
            for (int status : new int[]{400, 403}) {
                assertThat(Failure.of(new HttpFailureException(status, text, null)).kind()).as(text).isEqualTo(FailureKind.REFUSED);
            }
        }
        for (String text : List.of("Your account has been suspended for a violation of our usage policy",
                "This organization has been disabled.", "This account has been disabled and can no longer be used", "Access to the API was revoked because it violates our terms")) {
            assertThat(Failure.of(new HttpFailureException(403, text, null)).kind()).as(text).isEqualTo(FailureKind.ACCOUNT);
        }
    }
}
