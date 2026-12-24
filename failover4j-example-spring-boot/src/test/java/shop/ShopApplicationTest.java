package shop;

import com.sun.net.httpserver.HttpServer;
import de.entwicklertraining.failover4j.Failover;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

/** Test your failover, too. A small server plays both providers, so it costs nothing and fails on command. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ShopApplicationTest {

    private static final HttpServer PROVIDERS = start();
    private static volatile boolean claudeIsDown;

    @LocalServerPort
    int port;
    @Autowired
    Failover<ChatModel> llm;

    @DynamicPropertySource
    static void useThePretendProviders(DynamicPropertyRegistry registry) {
        String url = "http://localhost:" + PROVIDERS.getAddress().getPort();
        registry.add("spring.ai.openai.base-url", () -> url + "/gpt");
        registry.add("spring.ai.openai.api-key", () -> "expired");
        registry.add("spring.ai.anthropic.base-url", () -> url + "/claude");
        registry.add("spring.ai.anthropic.api-key", () -> "good");
    }

    @BeforeEach
    void everybodyIsWellAgain() {
        claudeIsDown = false;
        llm.resetAll();
    }

    @AfterAll
    static void stop() {
        PROVIDERS.stop(0);
    }

    @Test
    void claudeAnswersIfTheKeyOfGptHasExpired() throws Exception {
        assertThat(get("/ask?question=Hi").body()).isEqualTo("Hello from Claude");
        assertThat(get("/llm").body()).contains("\"name\":\"gpt\",\"available\":false", "ACCOUNT", "\"name\":\"claude\",\"available\":true");
    }

    @Test
    void theVisitorGetsAnHonestAnswerIfNobodyIsThere() throws Exception {
        claudeIsDown = true;
        HttpResponse<String> response = get("/ask?question=Hi");
        assertThat(response.statusCode()).isEqualTo(503);
        assertThat(response.headers().firstValue("Retry-After")).isPresent();
        assertThat(response.body()).contains("short break");
    }

    private HttpResponse<String> get(String path) throws Exception {
        return HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static HttpServer start() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
            server.createContext("/", exchange -> {
                exchange.getRequestBody().readAllBytes();
                boolean gpt = exchange.getRequestURI().getPath().startsWith("/gpt");
                int status = gpt ? 401 : claudeIsDown ? 529 : 200;
                byte[] body = (gpt ? "{\"error\": {\"message\": \"Your key has expired\", \"code\": \"invalid_api_key\"}}"
                        : claudeIsDown ? "{\"type\": \"error\", \"error\": {\"type\": \"overloaded_error\", \"message\": \"Overloaded\"}}"
                        : """
                        {"id": "1", "type": "message", "role": "assistant", "model": "claude", "stop_reason": "end_turn",
                         "content": [{"type": "text", "text": "Hello from Claude"}],
                         "usage": {"input_tokens": 1, "output_tokens": 4}}""").getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(status, body.length);
                exchange.getResponseBody().write(body);
                exchange.close();
            });
            server.start();
            return server;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
