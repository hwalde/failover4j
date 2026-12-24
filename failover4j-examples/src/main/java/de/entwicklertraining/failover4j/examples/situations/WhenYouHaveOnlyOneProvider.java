package de.entwicklertraining.failover4j.examples.situations;

import de.entwicklertraining.failover4j.Failover;
import de.entwicklertraining.failover4j.FailureKind;
import de.entwicklertraining.failover4j.HttpFailureException;
import de.entwicklertraining.failover4j.Reaction;

import static de.entwicklertraining.failover4j.UnusableAnswerException.throwIf;

/*
 * THE SITUATION
 * You have one provider and one key, and it will stay like that for now. Is a failover library any use to you?
 *
 * Yes. A short outage is over after the second try, a wrong key still sends you a mail, and a bad answer can be written
 * again. Only a long outage you cannot survive without somebody else.
 *
 * WHAT YOU WILL SEE
 *   after an outage of a moment: Flowers say it better.
 *   after an answer that was too long: Flowers say it better.
 *
 * TRY IT (no key needed)
 *   mvn -q -pl failover4j-examples exec:java -Dexample=situations.WhenYouHaveOnlyOneProvider
 */
public class WhenYouHaveOnlyOneProvider {

    public static void main(String[] args) {
        Failover<String> llm = Failover.<String>builder()
                .route("gpt")
                // If you reject an answer, the next MODEL is asked by default. There is none here, so ask the same one
                // once more. It hears why, and that is often enough.
                .on(FailureKind.UNUSABLE, Reaction.RETRY)
                .build();

        attempts = 0;
        String first = llm.call(model -> failsOnce(model));
        System.out.println("after an outage of a moment: " + first);

        attempts = 0;
        String second = llm.call((model, attempt) -> {
            String slogan = isTooLongAtFirst(model, "A slogan, 8 words at most. " + attempt.feedback().orElse(""));
            throwIf(slogan.split(" ").length > 8, "that was too long");
            return slogan;
        });
        System.out.println("after an answer that was too long: " + second);

        // The cheapest second route: another model of the same provider. Better: another provider. An account with
        // a few dollars on it is enough, you only pay when you need it.
    }

    // ---- Backstage: plays the provider. In your application your client is here. ----

    private static int attempts;

    private static String failsOnce(String model) {
        if (++attempts == 1) throw new HttpFailureException(503, "Service Unavailable", null);
        return "Flowers say it better.";
    }

    private static String isTooLongAtFirst(String model, String prompt) {
        return ++attempts == 1 ? "Our flowers are so beautiful that you will want to buy them all" : "Flowers say it better.";
    }
}
