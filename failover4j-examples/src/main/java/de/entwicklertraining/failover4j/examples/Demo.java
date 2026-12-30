package de.entwicklertraining.failover4j.examples;

import de.entwicklertraining.failover4j.AllRoutesFailedException;
import de.entwicklertraining.failover4j.Failover;
import de.entwicklertraining.failover4j.FailoverEvent;
import de.entwicklertraining.failover4j.HttpFailureException;
import de.entwicklertraining.failover4j.UnusableAnswerException;

import java.net.http.HttpHeaders;
import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * Every kind of failure in half a minute, without a network, a key or costs: {@code mvn -pl failover4j-examples exec:java}
 */
public class Demo {   // the code behind every scene is explained in situations/

    private static final String RED = "\u001B[31m", GREEN = "\u001B[32m", YELLOW = "\u001B[33m", GREY = "\u001B[90m",
            BOLD = "\u001B[1m", RESET = "\u001B[0m";

    public static void main(String[] args) throws InterruptedException {
        java.util.logging.Logger.getLogger("de.entwicklertraining.failover4j").setLevel(java.util.logging.Level.OFF);

        title("1. The provider is down: wait, ask again, then switch");
        ask(route -> route.equals("deepseek") ? fail(503, "Service unavailable") : answer(route));

        title("2. Rate limit with \"come back in 20 seconds\": nobody waits that long if somebody else is free");
        ask(route -> route.equals("deepseek") ? fail(429, "Rate limit reached", "retry-after", "20") : answer(route));

        title("3. Also a 429, but the money is gone: waiting is pointless, a human has to know");
        ask(route -> route.equals("deepseek") ? fail(429, "You have no credits remaining.") : answer(route));

        title("4. The provider hangs: stop it, ask the next one");
        ask(route -> {
            if (route.equals("deepseek")) Thread.sleep(60_000);
            return answer(route);
        });

        title("5. Status 200, but the answer is no good: tell the next model what was wrong");
        Failover<String> llm = models();
        show(llm.call((route, attempt) -> {
            attempt.feedback().ifPresent(reason -> System.out.println(GREY + "     prompt for " + route
                    + " now says: Not like this: " + reason + RESET));
            UnusableAnswerException.throwIf(route.equals("deepseek"), "expected 3 ideas, got 2");
            return answer(route);
        }));

        title("6. Your own request is wrong: stop at once, block nobody");
        ask(route -> fail(400, "Unknown parameter: 'temprature'"));

        title("7. Nobody answers: say so, and never pretend it was a \"no\"");
        ask(route -> fail(route.equals("claude") ? 401 : 500, route.equals("claude") ? "invalid x-api-key" : "Internal error"));
    }

    private static Failover<String> models() {
        return Failover.<String>builder()
                .route("deepseek")
                .route("claude")
                .route("gpt")
                .attemptTimeout(Duration.ofSeconds(2))
                .retries(1)
                .onEvent(Demo::print)
                .onAlert(alert -> System.out.println(RED + "  ✉  mail to you: " + alert.message() + RESET))
                .build();
    }

    private static void ask(Failover.Call<String, String> call) throws InterruptedException {
        try {
            show(models().call(call));
        } catch (AllRoutesFailedException e) {
            System.out.println(RED + "  ■  " + e.getMessage().replace("\n", "\n     ") + RESET);
        } catch (HttpFailureException e) {
            System.out.println(RED + "  ■  your original exception: " + e.getMessage() + RESET);
        }
        Thread.sleep(700);
    }

    private static void print(FailoverEvent event) {
        switch (event) {
            case FailoverEvent.Failed failed -> System.out.println(YELLOW + "  ✗  " + pad(failed.route()) + failed.failure()
                    + RESET + GREY + (failed.retryIn() == null ? "" : "  → again in " + failed.retryIn().toMillis() + " ms") + RESET);
            case FailoverEvent.Blocked blocked -> System.out.println(GREY + "  ⏸  " + pad(blocked.route()) + "left out for "
                    + (Duration.between(java.time.Instant.now(), blocked.until()).toSeconds() + 1) + " s" + RESET);
            case FailoverEvent.Succeeded ok -> System.out.println(GREEN + "  ✓  " + pad(ok.route()) + "answered" + RESET);
            case FailoverEvent.Recovered ignored -> { }
            case FailoverEvent.NobodyAnswered ignored -> { }      // the exception says the same
        }
    }

    private static void show(String answer) {
        System.out.println("     " + answer);
    }

    private static void title(String text) {
        System.out.println("\n" + BOLD + text + RESET);
    }

    private static String pad(String route) {
        return String.format("%-10s", route);
    }

    private static String answer(String route) {
        return "\"There are three flights to Munich today.\" (" + route + ")";
    }

    private static String fail(int status, String body, String... header) {
        Map<String, List<String>> headers = header.length == 0 ? Map.of() : Map.of(header[0], List.of(header[1]));
        throw new HttpFailureException(status, body, HttpHeaders.of(headers, (name, value) -> true));
    }
}
