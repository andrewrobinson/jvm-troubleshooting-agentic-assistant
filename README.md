# Support bot (hello world)

One coordinator, two agents, four tools, built with LangChain4j and Ollama. Ask a question, and the LLM decides
what to look at.

| Who | What it does |
|---|---|
| Coordinator (LangChain4j supervisor) | The LLM picks the next agent and what to ask it, then writes the answer |
| `LogAgent` | The LLM calls `searchLogs(pattern)` on `samples/app.log`, with a regular expression, and looks up the error codes it finds with `lookupErrorCode(code)`, or finds codes by description with `searchErrorCodes(words)`, in `samples/error-codes.json` |
| `MetricsAgent` | The LLM calls `getMetric(name)` on `samples/metrics.csv` |

The sample data is made up: a new job leaks database connections until requests fail.

Two ways to find an error code:

- `lookupErrorCode` is for a known code. A regex finds the code in whatever the LLM sends, and the match is exact.
- `searchErrorCodes` is retrieval (RAG) for when only the problem is known. An Ollama embedding model turns each
  catalogue entry and the description into vectors, and Java returns the entries closest in meaning, even when they
  share no words. Entries scoring below `ERROR_CODE_MIN_SCORE` (default 0.78) are left out.

## Run

Needs Java 25, Maven 3.8+ and [Ollama](https://ollama.com) with the chat model and the embedding model pulled:
`ollama pull qwen3:8b` and `ollama pull nomic-embed-text`. Without the embedding model, only `searchErrorCodes`
stops working, and it tells the LLM so.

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

## Pasted dashboard tiles

For a morning report on the last 24 hours, paste each dashboard tile into a text file, one file per tile, in one
folder per report, and point `JTROUBLESHOOT_INPUT` at the folder. The log agent then searches the pasted logs and
the metrics agent reads the pasted metrics, instead of the files in `samples/`. Without a question, the bot asks what
went wrong in the report window, overnight problems first.

```bash
JTROUBLESHOOT_INPUT=samples/pasted/2026-12-11 JTROUBLESHOOT_NOW=2026-12-11T07:00 ./bin/jtroubleshoot
```

Java works out what an LLM should not have to, and gives it to all three LLMs as facts:

- the report window: from 24 hours before now (`JTROUBLESHOOT_LOOK_BACK_HOURS`), with the overnight part from 17:00
  the day before (`JTROUBLESHOOT_OVERNIGHT_FROM`), in `JTROUBLESHOOT_TIMEZONE` (default: this computer's);
- what each file covers, what was left out as outside the window, and gaps in the metrics;
- each error code's count, first and last time, whether it happened overnight, and how long before now it was last seen.

Now is `JTROUBLESHOOT_NOW` when set, so tests and repeat runs see the same window; otherwise the MCP time server's
answer when the first calls run; otherwise this computer's clock.

The format of a paste is a guess until real ones are seen, and it is all in `PastedInput`: a table, tab-separated
(copied) or comma-separated (downloaded), with a header row and a time column; a tile whose other columns are all
numbers is metrics, otherwise logs; a file whose lines start with a time is raw log text. The sample in
`samples/pasted/2026-12-11/` has a 2pm problem on Thursday, then slow queries, payment timeouts and a short database
outage overnight, with payment timeouts still happening at 07:00 and no metrics from 03:30 to 06:00.

## First calls over MCP

With `JTROUBLESHOOT_FIRST_CALLS=true`, Java makes a fixed list of MCP tool calls at the start of every run, before
any LLM is called, and gives their results to the coordinator and the log agent as numbered facts. No LLM decides
whether they happen. The list is `FirstCalls.calls`. Call 0, for now the only one, asks the official MCP time server
(`uvx mcp-server-time`) for the current time, which an LLM cannot know, so the answer can say how long ago things
happened. To add a step, such as a DQL query, add a `Call` with its MCP server's command, the tool and its arguments.
Each server is started once as a child process, speaking MCP over stdin and stdout, and stopped when the list is done.

```bash
JTROUBLESHOOT_FIRST_CALLS=true ./bin/jtroubleshoot "Is orders-service still failing?"
```

It needs [uv](https://docs.astral.sh/uv/); the first run downloads the time server. `JTROUBLESHOOT_MCP_TIME_COMMAND`
starts it another way.

## See the traffic

`./compare-models.sh` asks several models the same question and logs every request and reply, including the raw HTTP,
with a WHO DID WHAT list after each agent's answer. `./run-and-dump.sh` adds a thread dump every 30 seconds.

## Measure how repeatable it is

`./repeat-runs.sh` asks each question in `repeat-questions.txt` several times, then sums up how much the runs
differed and whether they were right:

```bash
./repeat-runs.sh <label> [runs] [model ...]     # default 5 runs, qwen3:8b and llama3.2
./repeat-runs.sh "qwen against a smaller one" 5 qwen3:8b qwen3:4b
```

Settings come from `jtroubleshoot.env` and the environment as usual, so set one in front of the command to measure
it, for example `OLLAMA_TEMPERATURE=0 ./repeat-runs.sh "temperature 0"`. Each question in `repeat-questions.txt` also
lists the error codes a right answer names. The results go to `target/repeat/<time>/`: each run's output and model
log, and `summary.txt`, made by `repeat-summary.py`. For each question it lists the distinct paths (agents and tool
calls) and answers, how many runs named the right codes, and any codes that no tool showed. It ends with a row for
the results table. `REPEATABILITY_PLAN.md` explains the measures and records the experiments run so far.

Settings go in `jtroubleshoot.env`; see `jtroubleshoot.env.example`.

Other branches: `slim` analyzes one GC log, and `main` is the full JVM troubleshooter.
