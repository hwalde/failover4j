package de.entwicklertraining.failover4j.examples.situations;

import de.entwicklertraining.failover4j.Failover;
import de.entwicklertraining.failover4j.HttpFailureException;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/*
 * THE SITUATION
 * You use two models of the same provider, with the same key, and a third one somewhere else. Then the credit is used up.
 *
 * The nasty part: many providers report this with the status 429, the same number as "too many requests". Whoever waits
 * now, waits in vain. And the second model of the same provider cannot answer either, because it is the same wallet.
 *
 * WHAT YOU WILL SEE
 *   answer from claude
 *   asked: [deepseek, claude]
 *
 * TRY IT (no key needed)
 *   mvn -q -pl failover4j-examples exec:java -Dexample=situations.WhenTheCreditIsGone
 */
public class WhenTheCreditIsGone {

    public static void main(String[] args) {
        Failover<String> llm = Failover.<String>builder()
                // Both of these use the same key. Tell Failover4J, by giving them the same account name.
                // First a name for your log, then what your lambda gets (here the name again, it could be a client or a
                // record), then the options of this route.
                .route("deepseek", "deepseek", options -> options.account("openrouter"))
                .route("gpt", "gpt", options -> options.account("openrouter"))
                // This one has a wallet of its own. Without such a route you have no real failover.
                .route("claude", "claude")
                .build();

        String answer = llm.call(model -> ask(model));

        System.out.println(answer);
        // gpt is missing in the list. It was not asked, because it would have failed for the same reason.
        System.out.println("asked: " + ASKED);
    }

    // ---- Backstage: plays the providers. In your application your client is here. ----

    private static final List<String> ASKED = new CopyOnWriteArrayList<>();

    private static String ask(String model) {
        ASKED.add(model);
        // The status says "slow down", the text says "pay". Failover4J reads the text.
        if (!model.equals("claude")) throw new HttpFailureException(429, "You have no credits remaining.", null);
        return "answer from " + model;
    }
}
