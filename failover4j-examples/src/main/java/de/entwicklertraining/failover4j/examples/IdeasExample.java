package de.entwicklertraining.failover4j.examples;

import de.entwicklertraining.failover4j.Failover;
import de.entwicklertraining.failover4j.Result;
import de.entwicklertraining.openrouter4j.OpenRouterClient;
import org.json.JSONArray;
import org.json.JSONObject;

import java.util.List;

import static de.entwicklertraining.failover4j.UnusableAnswerException.throwIf;

/*
 * THE SITUATION
 * You want exactly three ideas, as JSON. Models like to wrap JSON in a code block, to write two ideas or four, or to
 * stop in the middle.
 *
 * WHAT YOU WILL SEE
 * Three names for a flower shop, and which model they are from. If a model did not do as it was told, also why.
 *
 * TRY IT (needs OPENROUTER_API_KEY, costs a fraction of a cent)
 *   mvn -q -pl failover4j-examples exec:java -Dexample=IdeasExample
 */
public class IdeasExample {

    public static void main(String[] args) {
        OpenRouterClient client = new OpenRouterClient();
        Failover<String> models = Failover.of("deepseek/deepseek-v4-flash-0731", "openai/gpt-6-luna");

        Result<List<String>> result = models.callForResult((model, attempt) -> {
            // feedback() is empty at first. If an answer has been rejected, it says why.
            String prompt = "Name exactly 3 names for a flower shop. Answer with JSON: {\"ideas\": [\"...\"]}"
                    + attempt.feedback().map(reason -> "\nThe last answer was rejected: " + reason).orElse("");
            return parse(client.chat().completion().model(model).addMessage("user", prompt).execute().assistantMessage());
        });

        System.out.println(result.value() + " by " + result.route());
        result.failures().forEach(System.out::println);
    }

    /**
     * Repair what you can, reject what you cannot use. Broken JSON is rejected by itself, the rest is up to throwIf.
     * Look out for null: a NullPointerException counts as a bug in your code, and then nobody switches.
     */
    static List<String> parse(String answer) {
        throwIf(answer == null, "the answer was empty");
        String json = answer.replaceAll("(?s)^.*?(\\{.*}).*$", "$1");      // cut off ```json, no new call needed
        JSONArray ideas = new JSONObject(json).optJSONArray("ideas");      // broken JSON counts as unusable, too
        throwIf(ideas == null || ideas.length() != 3, "expected 3 ideas, got " + (ideas == null ? 0 : ideas.length()));
        return ideas.toList().stream().map(String::valueOf).toList();
    }
}
