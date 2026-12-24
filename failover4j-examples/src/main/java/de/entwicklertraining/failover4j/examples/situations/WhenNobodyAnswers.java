package de.entwicklertraining.failover4j.examples.situations;

import de.entwicklertraining.failover4j.AllRoutesFailedException;
import de.entwicklertraining.failover4j.Failover;
import de.entwicklertraining.failover4j.HttpFailureException;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/*
 * THE SITUATION
 * Your application asks a model for every mail: "Is this a complaint?" Then your own network goes down, and no provider
 * can be reached.
 *
 * The most expensive bug of all hides here: catch (Exception e) { return false; }. With that, your database says "not a
 * complaint", nobody ever reads the mail again, and an angry customer is waiting. "Nobody answered" is not a "no".
 *
 * WHAT YOU WILL SEE
 *   not answered, asked again later: Where is my money?!
 *   gpt: UNAVAILABLE: HTTP 503 down
 *   claude: UNAVAILABLE: HTTP 503 down
 *   next try in 1 minute(s)
 *   ... the network is back ...
 *   complaint: true
 *   still waiting: 0
 *
 * TRY IT (no key needed)
 *   mvn -q -pl failover4j-examples exec:java -Dexample=situations.WhenNobodyAnswers
 */
public class WhenNobodyAnswers {

    /** Mails that nobody has looked at yet. In your application a table, a queue, a flag. */
    private static final List<String> LATER = new ArrayList<>();

    public static void main(String[] args) {
        Failover<String> llm = Failover.<String>builder().route("gpt").route("claude").retries(0).build();
        String mail = "Where is my money?!";

        try {
            save(mail, isComplaint(llm, mail));
        } catch (AllRoutesFailedException e) {
            // Do not guess. Remember that the question is still open.
            LATER.add(mail);
            System.out.println("not answered, asked again later: " + mail);
            // The exception knows what every route said. e.getMessage() has all of it in one text, for your log.
            e.failures().forEach(f -> System.out.println(f.route() + ": " + f.failure()));
            // e.retryAfter() tells you when it is worth trying again, if somebody knows.
            Duration wait = e.retryAfter().orElse(Duration.ofMinutes(5)).plusSeconds(30);     // no need to be in a hurry
            System.out.println("next try in " + wait.toMinutes() + " minute(s)");
        }

        System.out.println("... the network is back ...");
        networkIsDown = false;
        for (String open : List.copyOf(LATER)) {
            save(open, isComplaint(llm, open));
            LATER.remove(open);
        }
        System.out.println("still waiting: " + LATER.size());

        // For a job at night there is something simpler: .patience(Duration.ofHours(1)) keeps trying for that long.
    }

    private static boolean isComplaint(Failover<String> llm, String mail) {
        return llm.call(model -> ask(model, mail));     // no catch in here, let the exception pass
    }

    private static void save(String mail, boolean complaint) {
        System.out.println("complaint: " + complaint);
    }

    // ---- Backstage: plays the providers. In your application your client is here. ----

    private static volatile boolean networkIsDown = true;

    private static boolean ask(String model, String mail) {
        if (networkIsDown) throw new HttpFailureException(503, "down", null);
        return mail.contains("!");
    }
}
