package de.entwicklertraining.failover4j;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse.BodyHandlers;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

/** Two hundred calls at once, real HTTP, and a provider that has a very bad day. */
@Timeout(60)
class CrowdTest {

    private static final int CALLS = 200;

    @Test
    void everybodyGetsAnAnswerAndNobodyPanics() throws Exception {
        Map<String, AtomicInteger> requests = new ConcurrentHashMap<>(Map.of("bad", new AtomicInteger(), "good", new AtomicInteger()));
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 500);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/", exchange -> {
            String name = exchange.getRequestURI().getPath().substring(1);
            int n = requests.get(name).incrementAndGet();
            int kind = name.equals("good") ? -1 : n % 4;
            try (exchange) {
                if (kind == 0) Thread.sleep(10_000);
                if (kind == 1) exchange.getResponseHeaders().add("Retry-After", "2");
                byte[] body = (kind == 3 ? "{ broken" : "fine").getBytes();
                exchange.sendResponseHeaders(kind == 1 ? 429 : kind == 2 ? 503 : 200, body.length);
                exchange.getResponseBody().write(body);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        server.start();

        List<Alert> alerts = new CopyOnWriteArrayList<>();
        List<FailoverEvent.Blocked> blocks = new CopyOnWriteArrayList<>();
        try (HttpClient client = HttpClient.newHttpClient()) {
            Failover<String> llm = Failover.<String>builder().route("bad").route("good")
                    .attemptTimeout(Duration.ofSeconds(2))
                    .onAlert(alerts::add)
                    .onEvent(event -> { if (event instanceof FailoverEvent.Blocked blocked) blocks.add(blocked); })
                    .build();
            String base = "http://127.0.0.1:" + server.getAddress().getPort() + "/";
            List<CompletableFuture<String>> answers = IntStream.range(0, CALLS).mapToObj(i -> llm.<String>callAsync(route -> {
                String body = HttpFailureException.check(client.send(
                        HttpRequest.newBuilder(URI.create(base + route)).build(), BodyHandlers.ofString())).body();
                UnusableAnswerException.throwIf(body.startsWith("{"), "broken JSON");
                return body;
            })).toList();

            assertThat(answers).allSatisfy(answer -> assertThat(answer.join()).isEqualTo("fine"));
            assertThat(requests.get("good").get()).as("nobody asks the good one twice").isEqualTo(CALLS);
            assertThat(requests.get("bad").get()).as("calls stop knocking as soon as one has learned better").isLessThan(CALLS * 2);
            assertThat(alerts.size()).as("one incident, one alert").isLessThanOrEqualTo(1);
            assertThat(blocks.size()).as("a handful of log lines, not hundreds").isLessThan(20);
        } finally {
            server.stop(0);
        }
    }
}
