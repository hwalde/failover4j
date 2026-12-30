package de.entwicklertraining.failover4j.examples.situations;

import de.entwicklertraining.failover4j.Failover;

/*
 * THE SITUATION
 * You make very many calls. Your provider allows 50 requests and 50,000 tokens per minute, and you know that you will
 * need more. You could wait for the "429 Too Many Requests". But every one of them costs time, and some providers count
 * the rejected requests as well.
 *
 * So count yourself, in three steps: reserve, call, settle. What does not fit any more goes to the next provider, and
 * the first one never has to say no.
 *
 * WHAT YOU WILL SEE
 *   1: claude
 *   2: claude
 *   3: gpt
 *   claude still available: true
 *
 * TRY IT (no key needed)
 *   mvn -q -pl failover4j-examples exec:java -Dexample=situations.WhenYouMakeVeryManyCalls
 */
public class WhenYouMakeVeryManyCalls {

    private record Answer(String text, int tokens) {
    }

    public static void main(String[] args) {
        Failover<String> llm = Failover.<String>builder()
                // Stay a little below what your provider allows. Here it is very little, so that you see something.
                .route("claude", "claude", options -> options.requestsPerMinute(45).tokensPerMinute(3_000))
                .route("gpt")
                .build();

        for (int i = 1; i <= 3; i++) {
            String prompt = "Sum up this contract in ten sentences: " + "blah ".repeat(500);

            String answer = llm.call((model, attempt) -> {
                // 1. Reserve. You do not know the real number yet, so estimate: a token is about three to four letters,
                //    and the answer needs some, too. If it does not fit, this line ends the attempt, and the next
                //    model is asked. If there is no other one, the call waits for the next minute.
                attempt.reserveTokens(prompt.length() / 3 + 500);

                // 2. Call.
                Answer result = ask(model, prompt);

                // 3. Settle. Now you know the real number, every API reports it under "usage".
                attempt.usedTokens(result.tokens());
                return result.text();
            });
            System.out.println(i + ": " + answer);
        }

        // Your own limit is nobody's fault. In the next minute claude is asked again.
        System.out.println("claude still available: " + llm.status().get(0).available());

        // Does your application run several times? The limit of the provider applies to all of them together. Then count
        // in a shared place: .usageStore(...), a few lines with Redis. With Spring AI and LangChain4j you do not need any
        // of the three steps, the adapters do them for you.
    }

    // ---- Backstage: plays the models. In your application your client is here. ----

    private static Answer ask(String model, String prompt) {
        return new Answer(model, 900);
    }
}
