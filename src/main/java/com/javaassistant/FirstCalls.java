package com.javaassistant;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.mcp.client.DefaultMcpClient;
import dev.langchain4j.mcp.client.McpClient;
import dev.langchain4j.mcp.client.transport.stdio.StdioMcpTransport;
import dev.langchain4j.service.tool.ToolExecutionResult;
import java.io.PrintStream;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * The MCP tool calls Java makes at the start of every run, in order, before any LLM is called. Their results go to
 * the coordinator and the log agent as facts. No LLM decides whether these calls happen or what they ask.
 *
 * <p>To add a step, such as a DQL query, add a {@link Call} to {@link #calls}. Each MCP server is started once, as a
 * child process speaking MCP over its stdin and stdout, and stopped when all the calls are done.
 */
public final class FirstCalls {

    /** The official reference MCP server for the time. uvx downloads it from PyPI on first use. */
    static final String TIME_SERVER = EnvConfig.getOrDefault("JTROUBLESHOOT_MCP_TIME_COMMAND", "uvx mcp-server-time").strip();

    /**
     * One MCP tool call.
     *
     * @param name      what it finds out, in a few words, shown to the LLMs with its result
     * @param server    the command that starts the MCP server
     * @param tool      the server's tool to call
     * @param arguments the tool's arguments, as JSON
     */
    public record Call(String name, String server, String tool, String arguments) {
    }

    /** A call and the text its tool returned. */
    public record Result(Call call, String text) {
    }

    private FirstCalls() {
    }

    /** The calls, in the order they run. */
    static List<Call> calls(ZoneId zone) {
        return List.of(
            // 0: the time, which an LLM cannot know, so that the answer can say how long ago things happened.
            new Call("current time", TIME_SERVER, "get_current_time", "{\"timezone\": \"" + zone.getId() + "\"}")
            // Add more here. A DQL query would name the Dynatrace MCP server's command, its query tool and the query.
        );
    }

    /**
     * Makes the calls in order and prints each one as a step.
     *
     * @param connect starts the MCP server for a command; each command is started once
     * @throws IllegalStateException if a tool reports an error
     */
    static List<Result> run(List<Call> calls, Function<String, McpClient> connect, PrintStream steps) throws Exception {
        Map<String, McpClient> clients = new LinkedHashMap<>();
        List<Result> results = new ArrayList<>();
        try {
            for (Call call : calls) {
                McpClient client = clients.computeIfAbsent(call.server(), connect);
                ToolExecutionResult result = client.executeTool(
                    ToolExecutionRequest.builder().name(call.tool()).arguments(call.arguments()).build()
                );
                if (result.isError()) {
                    throw new IllegalStateException("MCP call " + results.size() + " (" + call.name() + ") failed: "
                        + result.resultText());
                }
                steps.println("JAVA  MCP call " + results.size() + ", " + call.name() + ": " + call.tool() + " "
                    + call.arguments() + "\n      returned " + result.resultText());
                results.add(new Result(call, result.resultText()));
            }
        } finally {
            for (McpClient client : clients.values()) {
                client.close();
            }
        }
        steps.println();
        return results;
    }

    /** The results as numbered facts for a system message, or "" when there are none. */
    static String asFacts(List<Result> results) {
        if (results.isEmpty()) {
            return "";
        }
        StringBuilder facts = new StringBuilder("Facts Java gathered before you started, from MCP servers:\n");
        for (int i = 0; i < results.size(); i++) {
            facts.append(i).append(". ").append(results.get(i).call().name()).append(": ")
                .append(results.get(i).text().strip()).append("\n");
        }
        return facts.append("Use the current time to say how long ago things in the log happened and whether they may ")
            .append("still be happening.\n").toString();
    }

    /** The "datetime" in the time server's answer, such as {"timezone": "Europe/London", "datetime": "2026-12-13T11:40:12+00:00"}. */
    static OffsetDateTime datetime(Result timeServerAnswer) {
        try {
            return OffsetDateTime.parse(new ObjectMapper().readTree(timeServerAnswer.text()).path("datetime").asText());
        } catch (Exception unreadable) {
            throw new IllegalStateException("The time server's answer has no readable datetime: " + timeServerAnswer.text(), unreadable);
        }
    }

    /** Starts an MCP server with a command such as "uvx mcp-server-time". */
    static McpClient connect(String command) {
        return new DefaultMcpClient.Builder()
            .transport(new StdioMcpTransport.Builder().command(List.of(command.split("\\s+"))).logEvents(false).build())
            .clientName("jtroubleshoot")
            .initializationTimeout(Duration.ofSeconds(120))
            .toolExecutionTimeout(Duration.ofSeconds(60))
            .build();
    }
}
