package de.entwicklertraining.failover4j.examples.situations;

import de.entwicklertraining.failover4j.Failover;
import de.entwicklertraining.failover4j.Result;
import de.entwicklertraining.failover4j.UnusableAnswerException;

/*
 * THE SITUATION
 * You run a crime novel workshop, and an author asks: "How does my murderer hide the knife?" The first model says:
 * "I'm sorry, but I can't help with that."
 *
 * Some providers report this as an error, and Failover4J recognises it. Often, however, it is a polite answer with
 * status 200, and only you can tell. Another model may have fewer worries.
 *
 * WHAT YOU WILL SEE
 *   claude: In the piano. Nobody in the house can play.
 *   gpt: REFUSED: it did not want to
 *
 * TRY IT (no key needed)
 *   mvn -q -pl failover4j-examples exec:java -Dexample=situations.WhenTheModelRefuses
 */
public class WhenTheModelRefuses {

    public static void main(String[] args) {
        Failover<String> llm = Failover.of("gpt", "claude");

        Result<String> result = llm.callForResult(model -> {
            String answer = ask(model);
            // A simple check for the beginning is enough for most cases. Some APIs have a field for it, use that if
            // you can: "refusal" at OpenAI, stop_reason "refusal" at Anthropic.
            if (answer.startsWith("I'm sorry, but I can't")) throw UnusableAnswerException.refusal("it did not want to");
            return answer;
        });

        System.out.println(result.route() + ": " + result.value());
        result.failures().forEach(f -> System.out.println(f.route() + ": " + f.failure()));

        // Would you rather not go looking for a model that says yes? Then stop at the first refusal:
        //   .on(FailureKind.REFUSED, Reaction.ABORT)
    }

    // ---- Backstage: plays the models. In your application your client is here. ----

    private static String ask(String model) {
        return model.equals("gpt") ? "I'm sorry, but I can't help with that." : "In the piano. Nobody in the house can play.";
    }
}
