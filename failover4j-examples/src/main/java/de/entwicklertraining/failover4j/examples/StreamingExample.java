package de.entwicklertraining.failover4j.examples;

import de.entwicklertraining.failover4j.Attempt;
import de.entwicklertraining.failover4j.Failover;
import de.entwicklertraining.failover4j.HttpFailureException;
import de.entwicklertraining.failover4j.examples.PlainJavaExample.Endpoint;
import org.json.JSONArray;
import org.json.JSONObject;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.time.Duration;
import java.util.function.Consumer;
import java.util.stream.Stream;

/*
 * THE SITUATION
 * Your chat shows the answer while the model is still writing, and you use no SDK. Until the first word another model can
 * take over. After that it is too late, because your user has already read the beginning.
 *
 * WHAT YOU WILL SEE
 * A short story, word by word.
 *
 * TRY IT (needs OPENROUTER_API_KEY, costs a fraction of a cent)
 *   mvn -q -pl failover4j-examples exec:java -Dexample=StreamingExample
 */
public class StreamingExample {

    private static final HttpClient HTTP = HttpClient.newHttpClient();
    private static final String URL = "https://openrouter.ai/api/v1/chat/completions";

    public static void main(String[] args) {
        String key = System.getenv("OPENROUTER_API_KEY");
        Failover<Endpoint> llm = Failover.<Endpoint>builder()
                .route("deepseek", new Endpoint(URL, key, "deepseek/deepseek-v4-flash-0731"))
                .route("gpt", new Endpoint(URL, key, "openai/gpt-6-luna"))
                .attemptTimeout(Duration.ofSeconds(20))     // until the first token
                .build();

        answer(llm, "Tell me a story about a lighthouse in five sentences.", System.out::print);
        System.out.println();
    }

    static String answer(Failover<Endpoint> llm, String question, Consumer<String> page) {
        return llm.call((endpoint, attempt) -> stream(endpoint, question, attempt, page));
    }

    private static String stream(Endpoint endpoint, String question, Attempt attempt, Consumer<String> page) throws Exception {
        JSONObject body = new JSONObject().put("model", endpoint.model()).put("stream", true)
                .put("messages", new JSONArray().put(new JSONObject().put("role", "user").put("content", question)));
        HttpRequest request = HttpRequest.newBuilder(URI.create(endpoint.url()))
                .header("Authorization", "Bearer " + endpoint.key())
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
                .build();

        HttpResponse<Stream<String>> response = HTTP.send(request, BodyHandlers.ofLines());
        // Every line is a small piece of JSON with the next few letters. The try closes the connection at the end.
        try (Stream<String> lines = response.body()) {
            if (response.statusCode() != 200) {
                throw new HttpFailureException(response.statusCode(), String.join("\n", lines.toList()), response.headers());
            }
            StringBuilder answer = new StringBuilder();
            for (String line : (Iterable<String>) lines::iterator) {
                if (!line.startsWith("data: ") || line.equals("data: [DONE]")) continue;
                JSONObject chunk = new JSONObject(line.substring(6));
                // The status was 200, but the provider can still fail while it is writing. Then the error is in here.
                if (chunk.has("error")) {
                    JSONObject error = chunk.getJSONObject("error");
                    throw new HttpFailureException(error.optInt("code", 500), error.toString(), null);
                }
                JSONArray choices = chunk.optJSONArray("choices");
                if (choices == null || choices.isEmpty()) continue;
                String token = choices.getJSONObject(0).getJSONObject("delta").optString("content");
                if (token.isEmpty()) continue;
                // Show it inside of commit. From now on this model has to finish the answer, and nobody else gets a word in.
                attempt.commit(() -> page.accept(token));
                answer.append(token);
            }
            return answer.toString();                       // an empty answer counts as a failure by itself
        }
    }
}
