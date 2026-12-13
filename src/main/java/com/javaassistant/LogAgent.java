package com.javaassistant;

import dev.langchain4j.agentic.Agent;
import dev.langchain4j.service.UserMessage;
import dev.langchain4j.service.V;

/**
 * Answers questions about the application log and its error codes. Its LLM decides what to search for.
 * Its system message depends on which tools are switched on, so SupportBot gives it.
 */
public interface LogAgent {

    @Agent(name = "logAgent", description = "Finds errors, warnings and events in the application log, and explains error codes such as ORD-5031")
    @UserMessage("{{logQuestion}}")
    String askLog(@V("logQuestion") String logQuestion);
}
