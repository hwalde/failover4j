package de.entwicklertraining.failover4j.examples.situations;

import de.entwicklertraining.failover4j.Failover;
import de.entwicklertraining.failover4j.Result;

import java.time.Duration;

/*
 * THE SITUATION
 * The worst kind of outage: no error at all. The provider accepts your request and then says nothing. The SDKs of OpenAI
 * and Anthropic wait for ten minutes by default. Your users do not, they close the page after twenty seconds.
 *
 * WHAT YOU WILL SEE
 *   claude: Hello!
 *   gpt: TIMEOUT: no answer within 1.0 s
 *
 * TRY IT (no key needed)
 *   mvn -q -pl failover4j-examples exec:java -Dexample=situations.WhenTheProviderHangs
 */
public class WhenTheProviderHangs {

    public static void main(String[] args) {
        Failover<String> llm = Failover.<String>builder()
                .route("gpt")
                .route("claude")
                // How long a single model may take. For a chat, 15 to 20 seconds are a good start. A second is only
                // for this example, and the default is 2 minutes, because long answers take their time.
                .attemptTimeout(Duration.ofSeconds(1))
                // How long your user has to wait at most, whatever happens: all attempts and pauses together.
                .totalTimeout(Duration.ofSeconds(30))
                .build();

        // Your call runs on a thread of its own. When the time is up, Failover4J interrupts it. That closes the
        // connection. Many providers then stop writing, and you do not pay for an answer that nobody reads.
        Result<String> result = llm.callForResult(model -> ask(model));

        System.out.println(result.route() + ": " + result.value());
        result.failures().forEach(failed -> System.out.println(failed.route() + ": " + failed.failure()));
    }

    // ---- Backstage: plays the providers. In your application your client is here. ----

    private static String ask(String model) throws InterruptedException {
        if (model.equals("gpt")) Thread.sleep(Duration.ofMinutes(10));
        return "Hello!";
    }
}
