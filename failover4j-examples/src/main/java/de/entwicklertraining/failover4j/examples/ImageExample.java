package de.entwicklertraining.failover4j.examples;

import de.entwicklertraining.failover4j.Failover;
import de.entwicklertraining.failover4j.HttpFailureException;
import de.entwicklertraining.failover4j.Result;
import org.json.JSONArray;
import org.json.JSONObject;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Font;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse.BodyHandlers;
import java.util.Base64;

/*
 * THE SITUATION
 * Some of your users send pictures. Your cheap favourite model cannot see. You do not want to pay for the expensive one
 * every time, only when there is something to look at.
 *
 * You could keep a list of who can do what. Or you just ask: the provider says no, and the next model takes over. The
 * first one is not blocked for that, the next question without a picture goes to it again.
 *
 * WHAT YOU WILL SEE
 * That the first model did not support it (NOT_SUPPORTED), the number 4711 from the second one, and both available.
 *
 * TRY IT (needs OPENROUTER_API_KEY, costs a fraction of a cent)
 *   mvn -q -pl failover4j-examples exec:java -Dexample=ImageExample
 */
public class ImageExample {

    private static final HttpClient HTTP = HttpClient.newHttpClient();

    public static void main(String[] args) throws IOException {
        Failover<String> models = Failover.of("deepseek/deepseek-v4-flash-0731", "openai/gpt-6-luna");

        Result<String> result = read(models, picture("4711"));

        result.failures().forEach(System.out::println);     // NOT_SUPPORTED
        System.out.println(result.route() + ": " + result.value());
        models.status().forEach(System.out::println);       // both available
    }

    static Result<String> read(Failover<String> models, byte[] png) {
        String url = "data:image/png;base64," + Base64.getEncoder().encodeToString(png);
        JSONArray content = new JSONArray()
                .put(new JSONObject().put("type", "text").put("text", "Which number is in the picture? Only the number."))
                .put(new JSONObject().put("type", "image_url").put("image_url", new JSONObject().put("url", url)));
        return models.callForResult(model -> ask(model, content));
    }

    private static String ask(String model, JSONArray content) throws Exception {
        JSONObject body = new JSONObject().put("model", model)
                .put("messages", new JSONArray().put(new JSONObject().put("role", "user").put("content", content)));
        HttpRequest request = HttpRequest.newBuilder(URI.create("https://openrouter.ai/api/v1/chat/completions"))
                .header("Authorization", "Bearer " + System.getenv("OPENROUTER_API_KEY"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
                .build();
        String response = HttpFailureException.check(HTTP.send(request, BodyHandlers.ofString())).body();
        return new JSONObject(response).getJSONArray("choices").getJSONObject(0).getJSONObject("message").optString("content");
    }

    static byte[] picture(String text) throws IOException {
        BufferedImage image = new BufferedImage(300, 120, BufferedImage.TYPE_INT_RGB);
        var graphics = image.createGraphics();
        graphics.setColor(Color.WHITE);
        graphics.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 80));
        graphics.drawString(text, 40, 90);
        graphics.dispose();
        ByteArrayOutputStream png = new ByteArrayOutputStream();
        ImageIO.write(image, "png", png);
        return png.toByteArray();
    }
}
