package de.entwicklertraining.failover4j.examples;

import de.entwicklertraining.failover4j.AllRoutesFailedException;
import de.entwicklertraining.failover4j.Failover;
import de.entwicklertraining.openrouter4j.OpenRouterClient;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;

import static de.entwicklertraining.failover4j.UnusableAnswerException.throwIf;

/*
 * THE SITUATION
 * A job at night goes through all mails of the day and looks for complaints. There are three rules:
 * 1. Many at once, but not too many. Limit yourself before the provider does.
 * 2. Nobody is waiting, so have patience. If every provider is at its limit, try again later.
 * 3. What nobody could answer stays open. It is not a "no".
 *
 * WHAT YOU WILL SEE
 * Five mails, two of them marked as COMPLAINT, and nothing left for later.
 *
 * TRY IT (needs OPENROUTER_API_KEY, costs a fraction of a cent)
 *   mvn -q -pl failover4j-examples exec:java -Dexample=BatchExample
 */
public class BatchExample {

    record Outcome(Map<String, Boolean> complaints, Queue<String> later) {
    }

    public static void main(String[] args) {
        OpenRouterClient client = new OpenRouterClient();
        Failover<String> models = Failover.<String>builder()
                .route("deepseek/deepseek-v4-flash-0731")
                .route("openai/gpt-6-luna")
                // Rule 2. Without this a call gives up as soon as every model has said no.
                .patience(Duration.ofMinutes(30))
                .build();

        Outcome outcome = sort(models, client, List.of(
                "The parcel arrived broken, and nobody answers the phone.",
                "Thank you, the roses were beautiful!",
                "Do you deliver on Sundays?",
                "This is the third time that my order is late. I want my money back.",
                "My grandmother was so happy."));

        outcome.complaints().forEach((mail, complaint) -> System.out.println((complaint ? "COMPLAINT  " : "           ") + mail));
        System.out.println("for later: " + outcome.later());
    }

    static Outcome sort(Failover<String> models, OpenRouterClient client, List<String> mails) {
        Outcome outcome = new Outcome(new ConcurrentHashMap<>(), new ConcurrentLinkedQueue<>());
        Semaphore atOnce = new Semaphore(10);               // rule 1
        try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            for (String mail : mails) {
                threads.submit(() -> {
                    atOnce.acquire();
                    try {
                        boolean complaint = models.call(model -> isComplaint(client, model, mail));
                        outcome.complaints().put(mail, complaint);
                    } catch (RuntimeException e) {
                        // Usually an AllRoutesFailedException. Anything else is a bug, so make sure that you hear of it:
                        // nobody looks at what a thread throws.
                        if (!(e instanceof AllRoutesFailedException)) System.err.println("BUG: " + e);
                        outcome.later().add(mail);          // rule 3, never: put(mail, false)
                    } finally {
                        atOnce.release();
                    }
                    return null;
                });
            }
        }                                                   // waits for all of them
        return outcome;
    }

    private static boolean isComplaint(OpenRouterClient client, String model, String mail) {
        String text = client.chat().completion().model(model)
                .addMessage("user", "Is this a complaint? Answer YES or NO, nothing else.\n\n" + mail)
                .execute().assistantMessage();
        throwIf(text == null, "the answer was empty");      // a NullPointerException would look like a bug of yours
        String answer = text.strip().toUpperCase();
        throwIf(!answer.startsWith("YES") && !answer.startsWith("NO"), "expected YES or NO, got " + answer);
        return answer.startsWith("YES");
    }
}
