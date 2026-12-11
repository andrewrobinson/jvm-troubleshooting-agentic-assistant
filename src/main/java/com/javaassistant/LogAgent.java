package com.javaassistant;

import dev.langchain4j.agentic.Agent;
import dev.langchain4j.agentic.declarative.ChatMemoryProviderSupplier;
import dev.langchain4j.memory.ChatMemory;
import dev.langchain4j.memory.chat.MessageWindowChatMemory;
import dev.langchain4j.service.SystemMessage;
import dev.langchain4j.service.UserMessage;
import dev.langchain4j.service.V;

/** Answers questions about the application log. Its LLM decides what to search for. */
public interface LogAgent {

    @ChatMemoryProviderSupplier
    static ChatMemory chatMemory(Object memoryId) {
        return MessageWindowChatMemory.withMaxMessages(20);
    }

    @Agent(name = "logAgent", description = "Finds errors, warnings and events in the application log")
    @SystemMessage("""
        You investigate an application log. Use the searchLogs tool to read it; never guess what it says.
        Answer in at most three sentences and quote the log lines that matter.
        """)
    @UserMessage("{{logQuestion}}")
    String askLog(@V("logQuestion") String logQuestion);
}
