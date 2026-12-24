package de.entwicklertraining.failover4j.examples.situations;

import de.entwicklertraining.failover4j.Failover;
import de.entwicklertraining.failover4j.HttpFailureException;
import de.entwicklertraining.failover4j.RouteStatus;

import java.util.concurrent.atomic.AtomicReference;

/*
 * THE SITUATION
 * Your API key expires at midnight, and nobody thought of it. Every request comes back with "401 Unauthorized".
 *
 * Your users notice nothing, because the second provider answers. That is nice, and it is a trap: if nobody tells you,
 * you find out weeks later, from the invoice of the second provider. So you want two things: go on answering, and
 * tell a human. Once, not once per request.
 *
 * WHAT YOU WILL SEE
 *   MAIL TO YOU: LLM route "gpt" needs you. ACCOUNT: HTTP 401 Your API key has expired. Check the API key, the credit and the limits of the account.
 *   1: claude answers
 *   2: claude answers
 *   3: claude answers
 *   gpt is left out because of ACCOUNT
 *   ... you put a new key into the configuration ...
 *   4: gpt answers
 *
 * TRY IT (no key needed)
 *   mvn -q -pl failover4j-examples exec:java -Dexample=situations.WhenYourApiKeyExpired
 */
public class WhenYourApiKeyExpired {

    /** Your configuration. The key can be changed while the application is running. */
    private static final AtomicReference<String> KEY = new AtomicReference<>("old-key");

    public static void main(String[] args) throws InterruptedException {
        Failover<String> llm = Failover.<String>builder()
                .route("gpt")
                .route("claude")
                // This is the important line. Send a mail, a Slack message, whatever you really read.
                // Without it the message is still in your log, as an ERROR.
                .onAlert(alert -> System.out.println("MAIL TO YOU: " + alert.message()))
                .build();

        // The lambda is your code. Failover4J calls it with "gpt", and if that fails, with "claude".
        String first = llm.call(model -> ask(model));
        System.out.println("1: " + first);
        Thread.sleep(200);      // alerts are sent in the background, so that no user has to wait for your mail server

        // gpt is not asked any more. Nobody waits for a request that is bound to fail, and there is no second mail.
        String second = llm.call(model -> ask(model));
        System.out.println("2: " + second);
        String third = llm.call(model -> ask(model));
        System.out.println("3: " + third);

        // Your health page can show what is wrong.
        RouteStatus gpt = llm.status().get(0);
        System.out.println(gpt.name() + " is left out because of " + gpt.block().kind());

        System.out.println("... you put a new key into the configuration ...");
        KEY.set("new-key");

        // Failover4J looks every 15 minutes whether the problem is solved. If you do not want to wait, say so.
        llm.reset("gpt");
        String fourth = llm.call(model -> ask(model));
        System.out.println("4: " + fourth);
    }

    // ---- Backstage: plays the providers. In your application your client is here. ----

    private static String ask(String model) {
        // Read the key for every call, not once at the start. Otherwise a new key needs a restart.
        if (model.equals("gpt") && KEY.get().equals("old-key")) {
            // You do not have to throw this yourself. Spring AI, LangChain4j and the SDKs throw an exception of their own,
            // and Failover4J understands it. Only for Java's HttpClient you need HttpFailureException.check(response).
            throw new HttpFailureException(401, "Your API key has expired.", null);
        }
        return model + " answers";
    }
}
