package shop;

import de.entwicklertraining.failover4j.AllRoutesFailedException;
import de.entwicklertraining.failover4j.Failover;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Flux;

import java.time.Duration;
import java.util.List;

@RestController
class ChatController {

    private final ChatClient chat;
    private final Failover<ChatModel> llm;

    ChatController(ChatClient.Builder builder, Failover<ChatModel> llm) {
        this.chat = builder.defaultSystem("You work in a flower shop. Answer in two sentences at most.").build();
        this.llm = llm;
    }

    /** Plain Spring AI. Nothing in here knows about a failover. */
    @GetMapping("/ask")
    String ask(@RequestParam String question) {
        return chat.prompt(question).call().content();
    }

    /** Word by word. Another model can take over until the first word has been sent. */
    @GetMapping(value = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    Flux<String> stream(@RequestParam String question) {
        return chat.prompt(question).stream().content();
    }

    record Provider(String name, boolean available, String problem) {
    }

    /** For your monitoring. Do not show it to everybody. */
    @GetMapping("/llm")
    List<Provider> status() {
        return llm.status().stream().map(route -> new Provider(route.name(), route.available(),
                route.available() ? null : route.block().kind() + ": " + route.block().reason())).toList();
    }

    /** Nobody answered. Be honest about it, and say when it is worth trying again. */
    @ExceptionHandler
    ResponseEntity<String> nobodyAnswered(AllRoutesFailedException e) {
        Duration wait = e.retryAfter().orElse(Duration.ofMinutes(1));
        return ResponseEntity.status(503)
                .header(HttpHeaders.RETRY_AFTER, String.valueOf(Math.max(1, wait.toSeconds())))
                .body("Our assistant is taking a short break. Please try again in a moment.");
    }
}
