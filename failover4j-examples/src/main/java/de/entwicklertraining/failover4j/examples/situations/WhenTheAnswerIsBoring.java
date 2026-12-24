package de.entwicklertraining.failover4j.examples.situations;

import de.entwicklertraining.failover4j.AllRoutesFailedException;
import de.entwicklertraining.failover4j.Failover;
import de.entwicklertraining.failover4j.UnusableAnswerException;

/*
 * THE SITUATION
 * The slogan has eight words, no typo, no forbidden word, and it is still boring. You cannot count boredom.
 *
 * Let a second model be the judge. It reads the answer, says yes or no, and if it says no, it says why. This costs one
 * more call for every answer, so take a small, fast model, and do it only where quality matters.
 *
 * WHAT YOU WILL SEE
 *   gpt wrote: Beautiful flowers for every occasion.
 *   the judge said: NO. Every flower shop could say that.
 *   claude wrote: Say it with thorns.
 *   the judge said: YES
 *   result: Say it with thorns.
 *
 * TRY IT (no key needed)
 *   mvn -q -pl failover4j-examples exec:java -Dexample=situations.WhenTheAnswerIsBoring
 */
public class WhenTheAnswerIsBoring {

    public static void main(String[] args) {
        Failover<String> writers = Failover.of("gpt", "claude");
        // The judge is a call to a model like any other. So it gets a failover, too.
        Failover<String> judges = Failover.of("small-gpt", "small-claude");

        String slogan = writers.call((model, attempt) -> {
            String answer = write(model, "A slogan for a flower shop. " + attempt.feedback().orElse(""));
            System.out.println(model + " wrote: " + answer);

            // Ask for a clear YES or NO first, that is easy to check. And give the judge a rule, not just "is it good?".
            String verdict = verdict(judges, answer);
            System.out.println("the judge said: " + verdict);

            // The reason of the judge is the feedback for the next writer.
            if (!verdict.startsWith("YES")) throw new UnusableAnswerException("The last slogan was rejected: " + verdict);
            return answer;
        });

        System.out.println("result: " + slogan);
        // Do not be too strict. If the judge always says no, you pay for every model and have nothing in the end.
    }

    private static String verdict(Failover<String> judges, String slogan) {
        try {
            return judges.call(judge -> judge(judge,
                    "Could any other flower shop use this slogan as well? Then say NO and why, otherwise YES: " + slogan));
        } catch (AllRoutesFailedException e) {
            // No judge is there. That is not the writer's fault, so do not let this exception out: the writer would be
            // blocked for it, and you would pay for one slogan after the other. An unchecked slogan is better than none.
            return "YES, but only because no judge is there";
        }
    }

    // ---- Backstage: plays the models. In your application your client is here. ----

    private static String write(String model, String prompt) {
        return model.equals("gpt") ? "Beautiful flowers for every occasion." : "Say it with thorns.";
    }

    private static String judge(String model, String prompt) {
        return prompt.contains("every occasion") ? "NO. Every flower shop could say that." : "YES";
    }
}
