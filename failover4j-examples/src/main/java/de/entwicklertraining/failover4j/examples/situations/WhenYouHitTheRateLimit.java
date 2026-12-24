package de.entwicklertraining.failover4j.examples.situations;

import de.entwicklertraining.failover4j.Failover;
import de.entwicklertraining.failover4j.HttpFailureException;
import de.entwicklertraining.failover4j.Result;

import java.net.http.HttpHeaders;
import java.util.List;
import java.util.Map;

/*
 * THE SITUATION
 * Your application is a success, and suddenly you send more requests than your provider allows: "429 Too Many Requests".
 * Polite providers say how long you should wait, in the header Retry-After.
 *
 * Is it worth waiting? That depends. One second: yes, the first model is your favourite for a reason. One minute: no,
 * not while another provider has time for you.
 *
 * WHAT YOU WILL SEE
 *   "come back in 1 second": gpt answered, 1 failed attempt before
 *   "come back in 60 seconds": claude answered, 1 failed attempt before
 *
 * TRY IT (no key needed)
 *   mvn -q -pl failover4j-examples exec:java -Dexample=situations.WhenYouHitTheRateLimit
 */
public class WhenYouHitTheRateLimit {

    public static void main(String[] args) {
        // There is nothing to configure here. That is the point.
        askWith("1", "\"come back in 1 second\"");      // waits, asks gpt again
        askWith("60", "\"come back in 60 seconds\"");   // goes to claude at once, and leaves gpt alone for 60 seconds
    }

    private static void askWith(String retryAfter, String title) {
        Failover<String> llm = Failover.of("gpt", "claude");
        boolean[] first = {true};
        Result<String> result = llm.callForResult(model -> {
            if (first[0]) {
                first[0] = false;
                throw tooManyRequests(retryAfter);
            }
            return "answer from " + model;
        });
        System.out.println(title + ": " + result.route() + " answered, " + result.failures().size() + " failed attempt before");
    }

    // ---- Backstage: this is what the provider sends. ----

    private static HttpFailureException tooManyRequests(String retryAfter) {
        HttpHeaders headers = HttpHeaders.of(Map.of("Retry-After", List.of(retryAfter)), (name, value) -> true);
        return new HttpFailureException(429, "Too Many Requests", headers);
    }
}
