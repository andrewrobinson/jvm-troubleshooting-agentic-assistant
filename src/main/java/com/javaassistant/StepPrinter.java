package com.javaassistant;

import com.javaassistant.ai.LoggingChatModel;
import dev.langchain4j.agentic.observability.AgentListener;
import dev.langchain4j.agentic.observability.AgentRequest;
import dev.langchain4j.agentic.observability.AgentResponse;
import dev.langchain4j.service.tool.ToolExecution;
import java.io.PrintStream;

/** Prints each step, so you can see what the LLM decided and what Java returned. Passes tool output to the model log. */
class StepPrinter implements AgentListener {

    private final PrintStream out;
    private final LoggingChatModel modelLog;

    /** modelLog may be null, when logging is off. */
    StepPrinter(PrintStream out, LoggingChatModel modelLog) {
        this.out = out;
        this.modelLog = modelLog;
    }

    @Override
    public void beforeAgentInvocation(AgentRequest request) {
        out.println("LLM   calls agent " + request.agentName() + " " + request.inputs());
    }

    @Override
    public void afterToolExecution(ToolExecution execution) {
        if (modelLog != null) {
            modelLog.toolRan(execution.request().name(), execution.request().arguments(), execution.result());
        }
        out.println("LLM   calls tool " + execution.request().name() + " " + execution.request().arguments());
        out.println("JAVA  returns\n" + execution.result().indent(8).stripTrailing());
    }

    @Override
    public void afterAgentInvocation(AgentResponse response) {
        out.println("LLM   " + response.agentName() + " answers\n" + String.valueOf(response.output()).indent(8).stripTrailing() + "\n");
    }
}
