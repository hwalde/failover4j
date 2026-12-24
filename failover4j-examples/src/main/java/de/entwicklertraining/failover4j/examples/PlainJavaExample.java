package de.entwicklertraining.failover4j.examples;

import de.entwicklertraining.failover4j.Failover;
import de.entwicklertraining.failover4j.HttpFailureException;
import org.json.JSONArray;
import org.json.JSONObject;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse.BodyHandlers;

/*
 * THE SITUATION
 * You use no SDK, only the HTTP client that comes with Java. Or your provider is new and has no SDK yet. You want to ask
 * DeepSeek, and OpenRouter if DeepSeek does not answer.
 *
 * WHAT YOU WILL SEE
 * One sentence about the sky, and the status of both routes. Without a DEEPSEEK_API_KEY you also see what happens with a
 * wrong key: an alert, and the answer comes from OpenRouter.
 *
 * TRY IT (needs OPENROUTER_API_KEY, costs a fraction of a cent)
 *   mvn -q -pl failover4j-examples exec:java -Dexample=PlainJavaExample
 */
public class PlainJavaExample {

    /** The route. It can be whatever you need to make the call, here the address, the key and the model. */
    record Endpoint(String url, String key, String model) {
    }

    private static final HttpClient HTTP = HttpClient.newHttpClient();

    public static void main(String[] args) {
        Failover<Endpoint> llm = Failover.<Endpoint>builder()
                .route("deepseek", new Endpoint("https://api.deepseek.com/chat/completions",
                        System.getenv("DEEPSEEK_API_KEY"), "deepseek-v4-flash"))
                .route("openrouter", new Endpoint("https://openrouter.ai/api/v1/chat/completions",
                        System.getenv("OPENROUTER_API_KEY"), "openai/gpt-6-luna"))
                .onAlert(alert -> System.err.println(alert.message()))
                .build();

        // Your code asks one endpoint, the way it always did. Failover4J decides which one, and asks another if it fails.
        String answer = llm.call(endpoint -> ask(endpoint, "Why is the sky blue? One sentence."));
        System.out.println(answer);
        llm.status().forEach(System.out::println);
    }

    static String ask(Endpoint endpoint, String question) throws Exception {
        JSONObject body = new JSONObject()
                .put("model", endpoint.model())
                .put("messages", new JSONArray().put(new JSONObject().put("role", "user").put("content", question)));
        HttpRequest request = HttpRequest.newBuilder(URI.create(endpoint.url()))
                .header("Authorization", "Bearer " + endpoint.key())
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
                .build();
        // Java's HTTP client does not throw if the status is 429 or 500. check() does, and it keeps the text and the
        // headers, because the reason for the failure is in there. This is the only line you have to remember.
        String response = HttpFailureException.check(HTTP.send(request, BodyHandlers.ofString())).body();
        return new JSONObject(response).getJSONArray("choices").getJSONObject(0).getJSONObject("message")
                .optString("content");
    }
}
