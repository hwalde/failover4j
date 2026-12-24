package de.entwicklertraining.failover4j.examples;

import de.entwicklertraining.failover4j.springai.FailoverChatModel;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

/*
 * THE SITUATION
 * Your agent can do things: here it orders flowers. What if the model fails after the order has been placed? If you
 * started the whole agent again, you would get the flowers twice.
 *
 * So put the failover around the model, not around the agent. Then the next model continues where the first one stopped,
 * with the result of the tool in front of it.
 *
 * WHAT YOU WILL SEE
 * tool: 12 x red roses
 * and an answer with the order number 4711.
 *
 * TRY IT (needs OPENROUTER_API_KEY, costs a fraction of a cent)
 *   mvn -q -pl failover4j-examples exec:java -Dexample=SpringAiToolsExample
 */
public class SpringAiToolsExample {

    static class Shop {
        int orders;

        @Tool(description = "Orders flowers and returns the order number")
        String order(@ToolParam(description = "kind of flower") String flower, @ToolParam(description = "how many") int count) {
            orders++;
            System.out.println("  tool: " + count + " x " + flower);
            return "order number 4711";
        }
    }

    public static void main(String[] args) {
        // Around the model. Not: failover.call(... -> the whole order ...)
        ChatModel model = FailoverChatModel.of(
                SpringAiExample.model("deepseek/deepseek-v4-flash-0731"),
                SpringAiExample.model("openai/gpt-6-luna"));

        System.out.println(order(model, new Shop()));
    }

    static String order(ChatModel model, Shop shop) {
        return ChatClient.create(model)
                .prompt("Order 12 red roses, then tell me the order number.")
                .tools(shop)
                .call().content();
    }
}
