package de.entwicklertraining.failover4j.examples.situations;

import de.entwicklertraining.failover4j.Attempt;
import de.entwicklertraining.failover4j.Failover;
import de.entwicklertraining.failover4j.Result;

import static de.entwicklertraining.failover4j.UnusableAnswerException.throwIf;

/*
 * THE SITUATION
 * The call works, status 200, and the answer is no good. You asked for a slogan with eight words at most, and you get
 * a whole paragraph. Or the word "unlock", which you cannot stand. For every HTTP client this is a success.
 *
 * Only you know what a good answer is. So you check it, and if you do not like it, you say why. The next model gets
 * your reason and can do better than the first one.
 *
 * WHAT YOU WILL SEE
 *   prompt for gpt: A slogan for a flower shop, 8 words at most.
 *   prompt for claude: A slogan for a flower shop, 8 words at most. Your colleague's answer was rejected: 11 words, 8 are allowed
 *   claude: Flowers say it better.
 *   gpt was rejected: 11 words, 8 are allowed
 *
 * TRY IT (no key needed)
 *   mvn -q -pl failover4j-examples exec:java -Dexample=situations.WhenYouDoNotLikeTheAnswer
 */
public class WhenYouDoNotLikeTheAnswer {

    public static void main(String[] args) {
        Failover<String> llm = Failover.of("gpt", "claude");

        // The lambda has a second parameter here, the attempt. It knows why the answer before was rejected.
        Result<String> result = llm.callForResult((model, attempt) -> slogan(model, attempt));

        System.out.println(result.route() + ": " + result.value());
        result.failures().forEach(f -> System.out.println(f.route() + " was rejected: " + f.failure().message()));
    }

    private static String slogan(String model, Attempt attempt) {
        // Step 1: the prompt. If an answer has been rejected before, tell this model why. feedback() is an Optional:
        // empty at the first attempt, after that it has the text from step 3.
        String prompt = "A slogan for a flower shop, 8 words at most."
                + attempt.feedback().map(why -> " Your colleague's answer was rejected: " + why).orElse("");
        System.out.println("prompt for " + model + ": " + prompt);
        String answer = ask(model, prompt);

        // Step 2: repair what you can repair yourself. Quotation marks are no reason to pay for another call.
        String slogan = answer.strip().replaceAll("^\"|\"$", "");

        // Step 3: reject what you cannot use. The text is what the next model gets to read, so say what you expected
        // and what you got. "Bad answer" helps nobody.
        int words = slogan.split("\\s+").length;
        throwIf(words > 8, words + " words, 8 are allowed");
        throwIf(slogan.toLowerCase().contains("unlock"), "the word \"unlock\" is forbidden");

        // Step 4: be content with the rest. Every rejection costs another call.
        return slogan;

        // The provider is not blocked for this. It works, its answer just was not to your taste.
        // And if you reject the answers of all models? Then there is an AllRoutesFailedException with every reason in it.
        // What to do with that is shown in WhenNobodyAnswers.
    }

    // ---- Backstage: plays the models. In your application your client is here. ----

    private static String ask(String model, String prompt) {
        return model.equals("gpt")
                ? "\"Unlock the power of nature with our amazing world of flowers!\""
                : "\"Flowers say it better.\"";
    }
}
