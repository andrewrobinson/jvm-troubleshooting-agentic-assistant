package com.javaassistant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.mcp.client.McpClient;
import dev.langchain4j.service.tool.ToolExecutionResult;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.lang.reflect.Proxy;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class FirstCallsTest {

    @Test
    void theTimeIsCallZero() {
        List<FirstCalls.Call> calls = FirstCalls.calls(ZoneId.of("Europe/London"));
        assertEquals("get_current_time", calls.getFirst().tool());
        assertEquals("{\"timezone\": \"Europe/London\"}", calls.getFirst().arguments());
    }

    @Test
    void readsTheTimeFromTheTimeServersAnswer() {
        FirstCalls.Call call = FirstCalls.calls(ZoneId.of("Europe/London")).getFirst();
        FirstCalls.Result answer = new FirstCalls.Result(call,
            "{\"timezone\":\"Europe/London\",\"datetime\":\"2026-12-11T07:00:00+00:00\",\"is_dst\":false}");
        assertEquals(java.time.OffsetDateTime.parse("2026-12-11T07:00:00Z"), FirstCalls.datetime(answer));
    }

    /** Calls run in order; each server starts once and is stopped at the end. */
    @Test
    void runsTheCallsInOrderStartingEachServerOnce() throws Exception {
        List<String> log = new ArrayList<>();
        List<FirstCalls.Call> calls = List.of(
            new FirstCalls.Call("current time", "time-server", "get_current_time", "{}"),
            new FirstCalls.Call("errors in the last hour", "dynatrace", "query", "{\"q\": \"errors\"}"),
            new FirstCalls.Call("slow requests", "dynatrace", "query", "{\"q\": \"slow\"}")
        );
        ByteArrayOutputStream steps = new ByteArrayOutputStream();

        List<FirstCalls.Result> results = FirstCalls.run(calls, server -> fakeServer(server, log, false), new PrintStream(steps));

        assertEquals(List.of("start time-server", "time-server get_current_time {}", "start dynatrace",
            "dynatrace query {\"q\": \"errors\"}", "dynatrace query {\"q\": \"slow\"}", "close time-server", "close dynatrace"), log);
        assertEquals("answer from dynatrace", results.get(2).text());
        assertTrue(steps.toString().contains("JAVA  MCP call 2, slow requests: query {\"q\": \"slow\"}"), steps.toString());
        assertEquals("""
            Facts Java gathered before you started, from MCP servers:
            0. current time: answer from time-server
            1. errors in the last hour: answer from dynatrace
            2. slow requests: answer from dynatrace
            Use the current time to say how long ago things in the log happened and whether they may still be happening.
            """, FirstCalls.asFacts(results));
        assertEquals("", FirstCalls.asFacts(List.of()));
    }

    @Test
    void aFailedCallStopsTheRunAndStillStopsTheServers() {
        List<String> log = new ArrayList<>();
        List<FirstCalls.Call> calls = List.of(new FirstCalls.Call("current time", "time-server", "get_current_time", "{}"));
        IllegalStateException failure = assertThrows(IllegalStateException.class,
            () -> FirstCalls.run(calls, server -> fakeServer(server, log, true), new PrintStream(new ByteArrayOutputStream())));
        assertEquals("MCP call 0 (current time) failed: Invalid timezone", failure.getMessage());
        assertEquals("close time-server", log.getLast());
    }

    /** An MCP client that records what it is asked and answers "answer from <server>", or an error. */
    private static McpClient fakeServer(String server, List<String> log, boolean fails) {
        log.add("start " + server);
        return (McpClient) Proxy.newProxyInstance(McpClient.class.getClassLoader(), new Class<?>[] {McpClient.class},
            (proxy, method, arguments) -> switch (method.getName()) {
                case "executeTool" -> {
                    ToolExecutionRequest request = (ToolExecutionRequest) arguments[0];
                    log.add(server + " " + request.name() + " " + request.arguments());
                    yield ToolExecutionResult.builder().isError(fails)
                        .resultText(fails ? "Invalid timezone" : "answer from " + server).build();
                }
                case "close" -> {
                    log.add("close " + server);
                    yield null;
                }
                default -> throw new UnsupportedOperationException(method.getName());
            });
    }
}
