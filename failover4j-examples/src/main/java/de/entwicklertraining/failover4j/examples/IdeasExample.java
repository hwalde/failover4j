package de.entwicklertraining.failover4j.examples;

import de.entwicklertraining.failover4j.Failover;
import de.entwicklertraining.failover4j.Result;
import de.entwicklertraining.openrouter4j.OpenRouterClient;
import org.json.JSONArray;
import org.json.JSONObject;

import java.util.List;

import static de.entwicklertraining.failover4j.UnusableAnswerException.throwIf;

/** Repair what you can, reject what you cannot use, and tell the next model what was wrong. */
public class IdeasExample {

    public static void main(String[] args) {
        OpenRouterClient client = new OpenRouterClient();
        Failover<String> models = Failover.of("deepseek/deepseek-v4-flash-0731", "openai/gpt-6-luna");

        Result<List<String>> result = models.callForResult((model, attempt) -> {
            String prompt = "Name exactly 3 names for a flower shop. Answer with JSON: {\"ideas\": [\"...\"]}"
                    + attempt.feedback().map(reason -> "\nThe last answer was rejected: " + reason).orElse("");
            return parse(client.chat().completion().model(model).addMessage("user", prompt).execute().assistantMessage());
        });

        System.out.println(result.value() + " by " + result.route());
        result.failures().forEach(System.out::println);
    }

    static List<String> parse(String answer) {
        String json = answer.replaceAll("(?s)^.*?(\\{.*}).*$", "$1");      // cut off ```json, no new call needed
        JSONArray ideas = new JSONObject(json).optJSONArray("ideas");      // broken JSON counts as unusable, too
        throwIf(ideas == null || ideas.length() != 3, "expected 3 ideas, got " + (ideas == null ? 0 : ideas.length()));
        return ideas.toList().stream().map(String::valueOf).toList();
    }
}
