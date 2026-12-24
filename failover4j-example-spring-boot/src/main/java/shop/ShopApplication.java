package shop;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/*
 * THE SITUATION
 * The website of a flower shop with a chat. It asks GPT, and Claude if GPT does not answer.
 *
 * TRY IT (needs OPENROUTER_API_KEY, costs a fraction of a cent). Start it in the folder of the project:
 *   mvn -q -pl failover4j-example-spring-boot -am install -DskipTests
 *   mvn -q -pl failover4j-example-spring-boot spring-boot:run
 * and in a second window:
 *   curl "localhost:8080/ask?question=Which+flowers+for+a+wedding?"
 *   curl -N "localhost:8080/stream?question=A+poem+about+tulips"
 *   curl localhost:8080/llm
 *
 * SEE IT SWITCH. Start it with a wrong key for GPT and ask again. Claude answers, and the log has an alert for you:
 *   mvn -q -pl failover4j-example-spring-boot spring-boot:run -Dspring-boot.run.arguments=--spring.ai.openai.api-key=wrong
 *
 * READ ON in LlmConfiguration, that is where the failover is. The controller does not know that there is one.
 */
@SpringBootApplication
public class ShopApplication {

    public static void main(String[] args) {
        SpringApplication.run(ShopApplication.class, args);
    }
}
