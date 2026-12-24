package de.entwicklertraining.failover4j.examples.situations;

import de.entwicklertraining.failover4j.AllRoutesFailedException;
import de.entwicklertraining.failover4j.Attempt;
import de.entwicklertraining.failover4j.Failover;
import de.entwicklertraining.failover4j.HttpFailureException;

import java.io.IOException;
import java.util.List;

/*
 * THE SITUATION
 * Your chat shows the answer word by word, and in the middle of it the connection breaks.
 *
 * Before the first word: no problem, another model takes over, and your user has seen nothing. After the first word:
 * too late. Two models never write the same sentence, so the second one cannot finish what the first one has begun.
 * You have to decide what your user gets to see.
 *
 * WHAT YOU WILL SEE
 *   breaks before the first word:
 *   [Roses are red]
 *   breaks after two words:
 *   [Roses are] ... sorry, the connection broke. Shall I start again?
 *
 * TRY IT (no key needed)
 *   mvn -q -pl failover4j-examples exec:java -Dexample=situations.WhenTheStreamBreaks
 */
public class WhenTheStreamBreaks {

    public static void main(String[] args) {
        System.out.println("breaks before the first word:");
        show(0);
        System.out.println("breaks after two words:");
        show(2);
    }

    private static void show(int breaksAfter) {
        Failover<String> llm = Failover.<String>builder().route("gpt").route("claude").retries(0).build();
        StringBuilder page = new StringBuilder();       // what your user sees

        try {
            llm.call((model, attempt) -> stream(model, attempt, page, breaksAfter));
            System.out.println("[" + page + "]");
        } catch (AllRoutesFailedException e) {
            // Nobody has said a word. That is the usual case "nobody answered", see WhenNobodyAnswers.
            throw e;
        } catch (RuntimeException e) {
            // Any other exception: the answer had already begun, and this is what the connection said. Keep what is there and offer to start again.
            System.out.println("[" + page + "] ... sorry, the connection broke. Shall I start again?");
        }
    }

    private static String stream(String model, Attempt attempt, StringBuilder page, int breaksAfter) throws IOException {
        List<String> words = List.of("Roses", " are", " red");
        for (int i = 0; i < words.size(); i++) {
            if (model.equals("gpt") && i == breaksAfter) throw new IOException("Connection reset");     // backstage
            String word = words.get(i);
            // Show every piece inside of commit. Nothing to do with Git or a database: "commit" means that you are tied to
            // this model now, because your user has seen something of it. Only the first call decides that.
            // It also protects you against a model that was given up because it was too slow and starts to talk now.
            attempt.commit(() -> page.append(word));
        }
        return String.join("", words);                  // return when the stream has ended, not before
    }
}
