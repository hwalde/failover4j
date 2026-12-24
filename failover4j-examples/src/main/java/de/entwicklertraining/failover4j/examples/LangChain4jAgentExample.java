package de.entwicklertraining.failover4j.examples;

import de.entwicklertraining.failover4j.langchain4j.FailoverChatModel;
import dev.langchain4j.agent.tool.P;
import dev.langchain4j.agent.tool.Tool;
import dev.langchain4j.memory.chat.MessageWindowChatMemory;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.service.AiServices;

/*
 * THE SITUATION
 * Your assistant remembers the conversation and has a tool. If the model changes in the middle of the conversation, the
 * new one must know what has been said, and no appointment may be entered twice.
 *
 * Both work by themselves, as long as the failover sits around the model: LangChain4j keeps the memory outside of it.
 *
 * WHAT YOU WILL SEE
 * tool: ... at 2027-03-01 15:00
 * and that the assistant still knows Emma's name in the second answer.
 *
 * TRY IT (needs OPENROUTER_API_KEY, costs a fraction of a cent)
 *   mvn -q -pl failover4j-examples exec:java -Dexample=LangChain4jAgentExample
 */
public class LangChain4jAgentExample {

    interface Assistant {
        String chat(String message);
    }

    static class Calendar {
        int entries;

        @Tool("Adds an appointment to the calendar")
        String add(@P("what") String title, @P("when, like 2027-03-01 15:00") String time) {
            entries++;
            System.out.println("  tool: " + title + " at " + time);
            return "added";
        }
    }

    public static void main(String[] args) {
        Assistant assistant = assistant(new Calendar(),
                LangChain4jExample.model("deepseek/deepseek-v4-flash-0731"),
                LangChain4jExample.model("openai/gpt-6-luna"));

        System.out.println(assistant.chat("I am Emma. Add 'dentist' on 1 March 2027 at 3 pm."));
        System.out.println(assistant.chat("What is my name, and what is on 1 March?"));
    }

    static Assistant assistant(Calendar calendar, ChatModel first, ChatModel second) {
        return AiServices.builder(Assistant.class)
                .chatModel(FailoverChatModel.of(first, second))
                .chatMemory(MessageWindowChatMemory.withMaxMessages(20))
                .tools(calendar)
                .build();
    }
}
