package com.javaassistant;

import dev.langchain4j.agentic.Agent;
import dev.langchain4j.agentic.declarative.ChatMemoryProviderSupplier;
import dev.langchain4j.memory.ChatMemory;
import dev.langchain4j.memory.chat.MessageWindowChatMemory;
import dev.langchain4j.service.SystemMessage;
import dev.langchain4j.service.UserMessage;
import dev.langchain4j.service.V;

/** Answers questions about the application log and its error codes. Its LLM decides what to search for. */
public interface LogAgent {

    @ChatMemoryProviderSupplier
    static ChatMemory chatMemory(Object memoryId) {
        return MessageWindowChatMemory.withMaxMessages(20);
    }

    @Agent(name = "logAgent", description = "Finds errors, warnings and events in the application log, and explains error codes such as ORD-5031")
    @SystemMessage("""
        You investigate the log of orders-service. Use the searchLogs tool to read it; never guess what it says.
        The lines do not repeat the service name, so search for levels or words, such as WARN|ERROR.
        When the log shows error codes, use lookupErrorCode to find out what they mean. When you do not know
        the code, use searchErrorCodes with a few words about the problem.
        Answer in at most four sentences: quote the log lines that matter and explain their error codes.
        """)
    @UserMessage("{{logQuestion}}")
    String askLog(@V("logQuestion") String logQuestion);
}
