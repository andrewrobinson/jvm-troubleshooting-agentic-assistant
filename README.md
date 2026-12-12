# Support bot (hello world)

One coordinator, two agents, four tools, built with LangChain4j and Ollama. Ask a question, and the LLM decides
what to look at.

| Who | What it does |
|---|---|
| Coordinator (LangChain4j supervisor) | The LLM picks the next agent and what to ask it, then writes the answer |
| `LogAgent` | The LLM calls `searchLogs(pattern)` on `samples/app.log`, with a regular expression, and looks up the error codes it finds with `lookupErrorCode(code)`, or finds codes by description with `searchErrorCodes(words)`, in `samples/error-codes.json` |
| `MetricsAgent` | The LLM calls `getMetric(name)` on `samples/metrics.csv` |

The sample data is made up: a new job leaks database connections until requests fail.

`searchErrorCodes` is the smallest form of retrieval (RAG): Java picks the catalogue entries that share the most words
with the description, and the LLM reads them. Embeddings could replace the word matching later; the tool would stay
the same for the LLM.

## Run

Needs Java 25, Maven 3.8+ and [Ollama](https://ollama.com) with the model pulled (`ollama pull qwen3:8b`).

```bash
mvn -q package -DskipTests
./bin/jtroubleshoot
./bin/jtroubleshoot --model llama3.2 "Is the CPU overloaded?"
./bin/jtroubleshoot "What does DB-2104 mean and how do I fix it?"
```

The coordinator may call at most five agents. `llama3.2` tends to use them all without writing a final answer, and
then the last agent's reply is shown instead, so the default is `qwen3:8b`.

Each step is printed: lines starting `LLM` are the model's decisions and text, lines starting `JAVA` are tool output.

Start reading at `SupportBot.coordinator`, which wires everything together.

## See the traffic

`./compare-models.sh` asks several models the same question and logs every request and reply, including the raw HTTP,
with a WHO DID WHAT list after each agent's answer. `./run-and-dump.sh` adds a thread dump every 30 seconds.

Settings go in `jtroubleshoot.env`; see `jtroubleshoot.env.example`.

Other branches: `slim` analyzes one GC log, and `main` is the full JVM troubleshooter.
