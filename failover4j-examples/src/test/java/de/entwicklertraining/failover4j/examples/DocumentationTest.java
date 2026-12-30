package de.entwicklertraining.failover4j.examples;

import de.entwicklertraining.cancellation.CancellationToken;
import de.entwicklertraining.cancellation.CancellationTokenSource;
import de.entwicklertraining.failover4j.AllRoutesFailedException;
import de.entwicklertraining.failover4j.Failover;
import de.entwicklertraining.failover4j.FailoverEvent;
import de.entwicklertraining.failover4j.Failure;
import de.entwicklertraining.failover4j.FailureKind;
import de.entwicklertraining.failover4j.HttpFailureException;
import de.entwicklertraining.failover4j.Reaction;
import de.entwicklertraining.failover4j.UnusableAnswerException;
import de.entwicklertraining.failover4j.springai.FailoverChatModel;
import de.entwicklertraining.openrouter4j.OpenRouterClient;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Supplier;

import static de.entwicklertraining.failover4j.UnusableAnswerException.throwIf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertEquals;

/** The code from the READMEs and from docs/. If it does not compile here, it is wrong there. */
class DocumentationTest {

    private final Failover<String> models = Failover.of("a", "b");
    private final String prompt = "Three ideas, please";
    private final List<String> sent = new ArrayList<>();

    private String ask(String model, String question) {
        sent.add(model + ": " + question);
        return model.equals("a") ? "one, two" : "one, two, three";
    }

    @Test
    void readme() {
        assertThat(models.<String>call(model -> ask(model, "Which flights leave for Munich today?"))).isEqualTo("one, two");

        List<String> ideas = models.call((model, attempt) -> {
            var answer = List.of(ask(model, prompt + attempt.feedback().map(why -> "\nNot like this: " + why).orElse("")).split(", "));
            UnusableAnswerException.throwIf(answer.size() != 3, "expected 3 ideas, got " + answer.size());
            return answer;
        });
        assertThat(ideas).hasSize(3);
        assertThat(sent.get(2)).endsWith("Not like this: expected 3 ideas, got 2");
    }

    /** Compiled, not run: needs real models. */
    static Failover<ChatModel> readmeBuilder(ChatModel deepseek, ChatModel haiku, ChatModel claude, Consumer<String> mail) {
        return Failover.<ChatModel>builder()
                .route("deepseek", deepseek, o -> o.account("openrouter"))
                .route("haiku", haiku, o -> o.account("openrouter"))
                .route("claude", claude)
                .attemptTimeout(Duration.ofSeconds(20))
                .totalTimeout(Duration.ofSeconds(45))
                .onAlert(alert -> mail.accept(alert.message()))
                .build();
    }

    static void springAi(ChatModel openAi, ChatModel anthropic) {
        ChatModel model = FailoverChatModel.of(Failover.<ChatModel>builder()
                        .route("gpt", openAi)
                        .route("claude", anthropic)
                        .attemptTimeout(Duration.ofSeconds(30))
                        .build())
                .withCheck(response -> UnusableAnswerException.throwIf(isNonsense(response), "nonsense"));
        model.call("hi");

        Failover<ChatClient> clients = Failover.of(ChatClient.create(openAi), ChatClient.create(anthropic));
        Ideas ideas = clients.call(chat -> chat.prompt("Three ideas, please").call().entity(Ideas.class));
        ideas.ideas();
    }

    record Ideas(List<String> ideas) {
    }

    private static boolean isNonsense(ChatResponse response) {
        return response.getResults().isEmpty();
    }

    interface Llm {
        String ask(String prompt);
    }

    @Test
    void routesCanBeInterfacesOfYourOwn() {
        Failover<Llm> llm = Failover.<Llm>builder()
                .route("gpt", question -> "")
                .route("claude", question -> "Because of the air")
                .build();
        String answer = llm.call(model -> model.ask("Why is the sky blue?"));
        assertThat(answer).isEqualTo("Because of the air");

        Failover<Supplier<String>> suppliers = Failover.<Supplier<String>>builder()
                .route("gpt", () -> "x")
                .route("claude", () -> "y")
                .build();
        assertThat(suppliers.<String>call(Supplier::get)).isEqualTo("x");
    }

    @Test
    void rules() {
        class MaintenanceException extends RuntimeException { }
        Failover<String> llm = Failover.<String>builder().route("a").route("b")
                .classify(MaintenanceException.class, FailureKind.UNAVAILABLE)
                .classify(e -> String.valueOf(e.getMessage()).contains("tenant suspended") ? FailureKind.ACCOUNT : null)
                .on(FailureKind.REFUSED, Reaction.ABORT)
                .on(FailureKind.UNUSABLE, Reaction.RETRY)
                .build();
        llm.call(route -> {
            if (route.equals("a")) throw new RuntimeException("tenant suspended");
            return route;
        });
        assertThat(llm.status().get(0).block().kind()).isEqualTo(FailureKind.ACCOUNT);
        assertThat(Failure.of(new RuntimeException("429 - Rate limit reached for requests, try again in 20s")))
                .hasToString("RATE_LIMITED: 429 - Rate limit reached for requests, try again in 20s (retry after 20.0 s)");
    }

    private boolean isShop(String website, Consumer<Duration> tryAgainLater) {
        try {
            return models.call(model -> {
                throw new HttpFailureException(401, "wrong key", null);
            });
        } catch (AllRoutesFailedException e) {
            tryAgainLater.accept(e.retryAfter().orElse(Duration.ofMinutes(5)));
            throw e;
        }
    }

    @Test
    void noAnswerIsNotNo() {
        List<Duration> later = new ArrayList<>();
        assertThatThrownBy(() -> isShop("example.com", later::add)).isInstanceOf(AllRoutesFailedException.class);
        assertThat(later).containsExactly(Duration.ofMinutes(5));
    }

    static boolean onlyThisInput(AllRoutesFailedException e) {
        return e.failures().stream().allMatch(failed -> switch (failed.failure().kind()) {
            case UNUSABLE, REFUSED, CONTEXT_TOO_LONG, NOT_SUPPORTED -> true;
            default -> false;
        });
    }

    @Test
    void skipTheInputOrStopTheBatch() {
        Failover<String> llm = Failover.<String>builder().route("a").route("b").retries(0).build();
        AllRoutesFailedException input = org.junit.jupiter.api.Assertions.assertThrows(AllRoutesFailedException.class,
                () -> llm.call(route -> ""));
        AllRoutesFailedException outage = org.junit.jupiter.api.Assertions.assertThrows(AllRoutesFailedException.class,
                () -> llm.call(route -> {
                    if (route.equals("a")) return "";
                    throw new HttpFailureException(503, "down", null);
                }));
        assertThat(onlyThisInput(input)).isTrue();
        assertThat(onlyThisInput(outage)).isFalse();

        List<String> skipped = new ArrayList<>();
        batch(llm, List.of("good", "strange", "good"), skipped);
        assertThat(skipped).containsExactly("strange");
        assertThatThrownBy(() -> batch(llm, java.util.Collections.nCopies(9, "strange"), skipped))
                .isInstanceOf(AllRoutesFailedException.class);
        assertThat(skipped).hasSize(1 + 4);
    }

    private static void batch(Failover<String> llm, List<String> websites, List<String> skipped) {
        int inARow = 0;
        for (String website : websites) {
            try {
                llm.call(model -> website.equals("strange") ? "" : "yes");
                inARow = 0;
            } catch (AllRoutesFailedException e) {
                if (!onlyThisInput(e) || ++inARow == 5) throw e;
                skipped.add(website);
            }
        }
    }

    @Test
    void tellTheUserThatYouAreSwitching() {
        List<String> hints = new ArrayList<>();
        Failover<String> llm = Failover.<String>builder().route("a").route("b").retries(0).build();
        String answer = llm.call((model, attempt) -> {
            if (attempt.number() > 1) hints.add("That did not work, now asking " + attempt.route() + " …");
            return model.equals("a") ? "" : "ok";
        });
        assertThat(answer).isEqualTo("ok");
        assertThat(hints).containsExactly("That did not work, now asking b …");
    }

    /** Compiled, not run: needs a real model. */
    static String withToken(Failover<String> models, CancellationToken token, OpenRouterClient client, String question) {
        CompletableFuture<String> answer = models.callAsync(model -> client.chat().completion()
                .model(model).addMessage("user", question).execute().assistantMessage());
        token.onCancelled(t -> answer.cancel(true));
        return answer.join();
    }

    @Test
    void cancelledFromOutside() throws Exception {
        CountDownLatch asked = new CountDownLatch(1);
        CountDownLatch stopped = new CountDownLatch(1);
        CancellationTokenSource source = CancellationTokenSource.create();
        CompletableFuture<String> answer = models.callAsync(model -> {
            asked.countDown();
            try {
                Thread.sleep(10_000);
            } finally {
                stopped.countDown();
            }
            return model;
        });
        source.getToken().onCancelled(t -> answer.cancel(true));
        assertThat(asked.await(5, TimeUnit.SECONDS)).isTrue();
        source.cancel();
        assertThatThrownBy(answer::join).isInstanceOf(CancellationException.class);
        assertThat(stopped.await(5, TimeUnit.SECONDS)).isTrue();
    }

    static List<String> parse(String answer) {
        String json = answer.replaceAll("(?s)^.*?(\\{.*}).*$", "$1");
        JSONArray ideas = new JSONObject(json).optJSONArray("ideas");
        throwIf(ideas == null || ideas.length() < 3, "expected 3 ideas, got " + (ideas == null ? 0 : ideas.length()));
        return ideas.toList().stream().map(String::valueOf).limit(3).toList();
    }

    @Test
    void repairAcceptReject() {
        assertThat(parse("Sure!\n```json\n{\"ideas\": [\"1\", \"2\", \"3\", \"4\"]}\n```")).hasSize(3);
        assertThatThrownBy(() -> parse("{\"ideas\": [\"1\"]}")).isInstanceOf(UnusableAnswerException.class);
        assertThat(Failure.of(org.junit.jupiter.api.Assertions.assertThrows(RuntimeException.class, () -> parse("{\"ideas\": [\"Chatb"))).kind())
                .isEqualTo(FailureKind.UNUSABLE);
    }

    @Test
    void streaming() {
        StringBuilder page = new StringBuilder();
        String answer = models.call((model, attempt) -> {
            StringBuilder text = new StringBuilder();
            Consumer<String> onToken = token -> {
                attempt.commit(() -> page.append(token));
                text.append(token);
            };
            onToken.accept("Hel");
            onToken.accept("lo");
            return text.toString();
        });
        assertThat(answer).isEqualTo(page.toString()).isEqualTo("Hello");
    }

    @Test
    void contextAndEvents() {
        List<String> metrics = new ArrayList<>();
        Failover<String> llm = Failover.<String>builder().route("a").route("b")
                .propagateContext(work -> {
                    Map<String, String> mdc = MDC.getCopyOfContextMap();
                    return () -> {
                        MDC.setContextMap(mdc == null ? Map.of() : mdc);
                        work.run();
                    };
                })
                .onEvent(event -> {
                    switch (event) {
                        case FailoverEvent.Succeeded e -> metrics.add(e.route() + e.duration());
                        case FailoverEvent.Failed e -> metrics.add(e.route() + e.failure().kind().name());
                        case FailoverEvent.Blocked e -> metrics.add(e.route());
                        case FailoverEvent.Recovered e -> { }
                        case FailoverEvent.NobodyAnswered e -> metrics.add("nobody");
                    }
                })
                .build();
        llm.call(route -> route);
        assertThat(metrics).hasSize(1);
    }

    @Test
    void answersEvenIfTheFirstProviderIsDown() {
        var llm = Failover.<String>builder().route("a").route("b").retries(0).build();
        String answer = llm.call(route -> {
            if (route.equals("a")) throw new HttpFailureException(503, "down", null);
            return "ok";
        });
        assertEquals("ok", answer);
    }
}
