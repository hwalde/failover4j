package de.entwicklertraining.failover4j.langchain4j;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;

/**
 * Speaks the protocols of OpenAI and Anthropic and misbehaves on command, so that the real SDKs can be tested without
 * a network and without costs. Every provider gets its own path: {@code url("a")}, {@code url("b")}.
 */
class FakeProvider implements AutoCloseable {

    /** A response: status, body, and one header. Status -1 hangs, -2 breaks off in the middle of a stream. */
    record Reply(int status, String body, String header, String value) {
        static Reply ok(String text) { return new Reply(200, text, null, null); }
        static Reply error(int status, String body) { return new Reply(status, body, null, null); }
        static Reply hanging() { return new Reply(-1, "", null, null); }
        static Reply brokenAfter(String text) { return new Reply(-2, text, null, null); }
    }

    final List<String> asked = new CopyOnWriteArrayList<>();
    final Map<String, String> requests = new ConcurrentHashMap<>();
    private final Map<String, Reply> replies = new ConcurrentHashMap<>();
    private final HttpServer server;

    FakeProvider() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/", this::handle);
        server.start();
    }

    String url(String provider) {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/" + provider;
    }

    void reply(String provider, Reply reply) {
        replies.put(provider, reply);
    }

    @Override
    public void close() {
        server.stop(0);
    }

    private void handle(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        String provider = path.split("/")[1];
        String request = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        asked.add(provider);
        requests.put(provider, request);
        Reply reply = replies.getOrDefault(provider, Reply.ok("answer from " + provider));
        try (exchange) {
            if (reply.status() == -1) {
                Thread.sleep(30_000);
            } else if (reply.status() >= 400) {
                if (reply.header() != null) exchange.getResponseHeaders().add(reply.header(), reply.value());
                send(exchange, reply.status(), "application/json", reply.body());
            } else {
                boolean anthropic = path.endsWith("/messages");
                boolean stream = request.replace(" ", "").contains("\"stream\":true");
                String body = stream ? stream(reply, anthropic) : complete(reply.body(), anthropic);
                send(exchange, 200, stream ? "text/event-stream" : "application/json", body);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void send(HttpExchange exchange, int status, String type, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", type);
        exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
        exchange.getResponseBody().write(bytes);
    }

    private static String complete(String text, boolean anthropic) {
        return anthropic
                ? """
                {"id":"1","type":"message","role":"assistant","model":"m","stop_reason":"end_turn","stop_sequence":null,
                 "content":[{"type":"text","text":"%s"}],"usage":{"input_tokens":5,"output_tokens":7}}""".formatted(text)
                : """
                {"id":"1","object":"chat.completion","created":1,"model":"m",
                 "choices":[{"index":0,"finish_reason":"%s","message":{"role":"assistant","content":"%s"}}],
                 "usage":{"prompt_tokens":5,"completion_tokens":7,"total_tokens":12}}"""
                .formatted(text.isEmpty() ? "length" : "stop", text);
    }

    /** One token per word. */
    private static String stream(Reply reply, boolean anthropic) {
        StringBuilder events = new StringBuilder();
        if (anthropic) {
            events.append("""
                    event: message_start
                    data: {"type":"message_start","message":{"id":"1","type":"message","role":"assistant","model":"m","content":[],"stop_reason":null,"stop_sequence":null,"usage":{"input_tokens":5,"output_tokens":1}}}

                    event: content_block_start
                    data: {"type":"content_block_start","index":0,"content_block":{"type":"text","text":""}}

                    """);
        } else {
            events.append(openAiChunk("\"role\":\"assistant\",\"content\":\"\"", "null"));
        }
        if (!reply.body().isEmpty()) {
            for (String word : reply.body().split("(?<= )")) {
                events.append(anthropic
                        ? "event: content_block_delta\ndata: {\"type\":\"content_block_delta\",\"index\":0,"
                        + "\"delta\":{\"type\":\"text_delta\",\"text\":\"" + word + "\"}}\n\n"
                        : openAiChunk("\"content\":\"" + word + "\"", "null"));
            }
        }
        if (reply.status() == -2) {
            return events + (anthropic
                    ? "event: error\ndata: {\"type\":\"error\",\"error\":{\"type\":\"overloaded_error\",\"message\":\"Overloaded\"}}\n\n"
                    : "data: {\"error\":{\"message\":\"The server had an error\",\"type\":\"server_error\",\"code\":\"server_error\"}}\n\n");
        }
        return events + (anthropic
                ? """
                event: content_block_stop
                data: {"type":"content_block_stop","index":0}

                event: message_delta
                data: {"type":"message_delta","delta":{"stop_reason":"end_turn","stop_sequence":null},"usage":{"output_tokens":7}}

                event: message_stop
                data: {"type":"message_stop"}

                """
                : openAiChunk("", "\"stop\"") + "data: [DONE]\n\n");
    }

    private static String openAiChunk(String delta, String finishReason) {
        return "data: {\"id\":\"1\",\"object\":\"chat.completion.chunk\",\"created\":1,\"model\":\"m\",\"choices\":[{\"index\":0,"
                + "\"delta\":{" + delta + "},\"finish_reason\":" + finishReason + "}]}\n\n";
    }
}
