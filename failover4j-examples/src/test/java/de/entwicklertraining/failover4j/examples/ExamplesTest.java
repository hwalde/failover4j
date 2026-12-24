package de.entwicklertraining.failover4j.examples;

import com.sun.net.httpserver.HttpServer;
import de.entwicklertraining.failover4j.Failover;
import de.entwicklertraining.failover4j.Failure;
import de.entwicklertraining.failover4j.FailureKind;
import de.entwicklertraining.failover4j.examples.PlainJavaExample.Endpoint;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchException;

/** People copy examples. So they have to be right on bad days, too. */
class ExamplesTest {

    @Test
    void streamingSwitchesIfTheErrorComesInsideOfTheStream() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            boolean good = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8).contains("good");
            byte[] body = (good ? "data: {\"choices\": [{\"delta\": {\"content\": \"Hello\"}}]}\n\ndata: [DONE]\n\n"
                    : "data: {\"error\": {\"code\": 502, \"message\": \"Upstream failed\"}}\n\n").getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        try {
            String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/";
            Failover<Endpoint> llm = Failover.<Endpoint>builder().retries(0)
                    .route("bad", new Endpoint(url, "key", "bad")).route("good", new Endpoint(url, "key", "good")).build();
            StringBuilder page = new StringBuilder();
            assertThat(StreamingExample.answer(llm, "Hi", page::append)).isEqualTo("Hello");
            assertThat(page).hasToString("Hello");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void noAnswerAndCutOffJsonAreTheModelsFault() {
        for (String answer : new String[]{null, "", "{\"ideas\": [\"Chatb", "{\"ideas\": [\"one\"]}"}) {
            assertThat(Failure.of(catchException(() -> IdeasExample.parse(answer))).kind()).as(answer).isEqualTo(FailureKind.UNUSABLE);
        }
    }
}
