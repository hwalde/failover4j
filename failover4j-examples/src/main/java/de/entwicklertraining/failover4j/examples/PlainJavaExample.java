package de.entwicklertraining.failover4j.examples;

import de.entwicklertraining.failover4j.Failover;
import de.entwicklertraining.failover4j.HttpFailureException;
import org.json.JSONArray;
import org.json.JSONObject;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse.BodyHandlers;

/** No SDK at all: two providers with an OpenAI-compatible API, and Java's own HTTP client. */
public class PlainJavaExample {

    /** A route can be whatever you need to make the call. */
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

        System.out.println(llm.<String>call(endpoint -> ask(endpoint, "Why is the sky blue? One sentence.")));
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
        String response = HttpFailureException.check(HTTP.send(request, BodyHandlers.ofString())).body();
        return new JSONObject(response).getJSONArray("choices").getJSONObject(0).getJSONObject("message")
                .optString("content");
    }
}
