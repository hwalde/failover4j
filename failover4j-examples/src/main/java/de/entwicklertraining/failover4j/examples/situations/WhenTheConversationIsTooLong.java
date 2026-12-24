package de.entwicklertraining.failover4j.examples.situations;

import de.entwicklertraining.failover4j.AllRoutesFailedException;
import de.entwicklertraining.failover4j.Failover;
import de.entwicklertraining.failover4j.FailureKind;
import de.entwicklertraining.failover4j.HttpFailureException;

/*
 * THE SITUATION
 * Your user has been chatting for two hours. Now the whole conversation no longer fits into the model: "400, maximum
 * context length exceeded". Every model has such a limit, but not every model has the same.
 *
 * First help: a model that can read more. Second help: a shorter conversation. The provider is not to blame, so nobody
 * is blocked, and the next user with a short question gets the favourite model again.
 *
 * WHAT YOU WILL SEE
 *   5,000 words: small answers
 *   50,000 words: large answers
 *   500,000 words: too long for everybody, so shorten it
 *   after shortening: small answers
 *
 * TRY IT (no key needed)
 *   mvn -q -pl failover4j-examples exec:java -Dexample=situations.WhenTheConversationIsTooLong
 */
public class WhenTheConversationIsTooLong {

    public static void main(String[] args) {
        // Put a model with a large context window last. It is more expensive, but only the long conversations need it.
        Failover<String> llm = Failover.of("small", "large");

        System.out.println("5,000 words: " + answer(llm, 5_000));
        System.out.println("50,000 words: " + answer(llm, 50_000));

        try {
            answer(llm, 500_000);
        } catch (AllRoutesFailedException e) {
            // Nobody could read that much. Look at the reason before you decide what to do.
            boolean tooLong = e.failures().stream().allMatch(f -> f.failure().kind() == FailureKind.CONTEXT_TOO_LONG);
            if (!tooLong) throw e;
            System.out.println("500,000 words: too long for everybody, so shorten it");
            // Leave out the oldest messages, or let a model write a summary of them. Then ask again.
            System.out.println("after shortening: " + answer(llm, 5_000));
        }
    }

    private static String answer(Failover<String> llm, int words) {
        return llm.call(model -> ask(model, words));
    }

    // ---- Backstage: plays the models. In your application your client is here. ----

    private static String ask(String model, int words) {
        int limit = model.equals("small") ? 10_000 : 100_000;
        if (words > limit) throw new HttpFailureException(400, "This model's maximum context length is " + limit + " tokens", null);
        return model + " answers";
    }
}
