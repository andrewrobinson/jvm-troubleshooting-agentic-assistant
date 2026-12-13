# Plan: making the support bot more repeatable

The bot on the `hello` branch gives different runs for the same question: the coordinator words its questions
differently, agents pick different tools, and small models invent error codes. This plan tries several changes, each
of which keeps the LLMs and tool calling, and measures how much each one helps.

## The rule for every experiment

Each change is a setting in `jtroubleshoot.env`, off by default, so all of them live in the same code and any
combination can be run. Nothing is compared across branches.

## Step 0: a way to measure

`compare-models.sh` runs each model once, which says nothing about repeatability. `repeat-runs.sh` asks each question
several times with the current settings:

```
./repeat-runs.sh <label> [runs] [model ...]     # default 5 runs, qwen3:8b and llama3.2
```

It writes `target/repeat/<time>/`, with each run's `.txt`, `.log` and time, and `summary.txt`, which
`repeat-summary.py` works out from the logs. For each question it lists every path the runs took, and it ends with a
row for the results table below.

| Measure | How it's worked out |
|---|---|
| Paths | How many different sequences of agent choices and tool calls (with arguments) the runs of a question took, added up over the questions. 4 means every question went the same way every time; 20 means no two runs did |
| Answers | The same for the final answers' exact text |
| Right | Runs whose answer names every expected code. For a question that expects none, runs that name no code |
| Unsupported codes | Runs whose answer names a code no tool showed it. For question 1, only codes `searchLogs` returned count, since a catalogue entry is not evidence that a code happened |
| Finished | Runs where the coordinator said "done", rather than hitting the five-agent limit |
| Median time | Seconds per run |

### Questions

They're in `repeat-questions.txt`, with the codes a right answer names. Each one tests something different:

| | Question | Right answer names | Tests |
|---|---|---|---|
| 1 | Why are requests to orders-service failing? | ORD-5031 and DB-2104, from the log | Log, codes and metrics together |
| 2 | What does DB-2104 mean and how do I fix it? | DB-2104 | A known code |
| 3 | Requests hang and nobody closes their database connections. Which error code is that? | DB-2104 | A description with no code |
| 4 | Is the CPU overloaded? | no code | Metrics only; the log is a distraction |

### Models

qwen3:8b and llama3.2, 5 runs each. That's 40 runs per experiment, roughly 25 minutes.

## The experiments

Run the baseline first, then each experiment on its own against the baseline, then the best ones together.

### E0. Baseline

The code as it is at `67b4de6`. Every later result is compared with this one.

Run on 2026-12-12, in `target/repeat/20261212-221355/` (not committed: `target/` is ignored).

- **qwen3:8b is already fairly repeatable.** Questions 2, 3 and 4 took the same path all 5 times, and question 1 took
  one of two paths that differ only in the search pattern. The answers' wording varies (11 different texts in 20
  runs) but their substance doesn't. The 2 wrong answers out of 20 are both question 1: they name ORD-5031 but miss
  DB-2104, the leak behind it.
- **llama3.2 is not.** 18 paths in 20 runs, 8 right, and it finished by itself only 7 times out of 20; the other
  runs used up the five-agent limit. In question 1 it always started with the catalogue search instead of the log,
  never got the right pair of codes, and twice named codes no tool had shown it (ORD-5040 once, and ORD-5031 once
  when it had not searched the log).
- **llama3.2 makes up tool arguments.** It called `searchErrorCodes` with `{"code": ..., "word": ...}` instead of
  `description`. LangChain4j passed null, and the tool searched the catalogue for "null". It also asked for a metric
  called `heap_dump`, and gave `searchLogs` arguments it doesn't have (`limit`, `ignoreCase`).
- **Two llama3.2 runs failed in Java.** In one, the coordinator named an agent called "orders-service", which doesn't
  exist; in the other, the log agent's call failed after a search found nothing.
- **Question 4 shows the coordinator wandering.** llama3.2 read the CPU metric, then in most runs went on to search
  the catalogue for "CPU overload", look up JVM-9001 and read heap metrics, until the limit stopped it.

A fix the baseline points to, outside these experiments: a tool should refuse a missing argument with a message
the LLM can act on, rather than run with null.

### E1. Model settings

| Setting | Now | Experiment |
|---|---|---|
| `temperature` | 0.2, or 0.1 for small models | 0 |
| `seed` | none | a fixed number, such as 42 |
| `topK` | Ollama's default, 40 | 1 |

Where: `OllamaChatModelProvider.createChatModel`. Settings: `OLLAMA_TEMPERATURE`, `OLLAMA_SEED`, `OLLAMA_TOP_K`.

Expect: far fewer distinct paths, maybe one. It won't make the answers more correct, only the same each time:
a model that invents a code may now invent it on every run.

Run on 2026-12-12 with temperature 0, seed 42 and topK 1, in `target/repeat/20261212-224727/`.

- **Both models became fully repeatable.** Every question took one path in all 5 runs, and the answers were word
  for word the same (llama3.2 differed once, in question 4).
- **qwen3:8b also got 20 out of 20 right.** Its most likely path happens to be the right one, including DB-2104 in
  question 1, which it missed twice in the baseline.
- **llama3.2 is now wrong the same way every time.** Question 1 named ORD-5040, a code from the catalogue that never
  happened, in all 5 runs. Question 4 blamed the CPU on ORD-5031, ORD-3002 and JVM-9001 in all 5.
- **llama3.2 failed question 2 every time, in a loop.** It sent the same `searchLogs` call, with a regex that matches
  nothing, 100 times in a row, until LangChain4j's limit of 100 tool calls stopped it with an error. The agent's
  memory keeps the last 20 messages, so the model kept seeing the same window, and with temperature 0 the same window
  always gives the same call. Some randomness had been getting it out of such loops.
- **llama3.2 copies examples from tool descriptions.** Most of its `searchErrorCodes` calls, in E0 too, used
  "requests time out waiting for the database", which is the example in the parameter's description.

The times are lower than E0's in both E1 and E2, though E2 changes nothing about sampling, so the difference is more
likely Ollama's state (which models were loaded) than the settings. Compare times only within one session.

### E2. No chat memory between agent calls

Now each agent keeps the last 20 messages, so its second call includes its first answer and an earlier mistake is
carried forward.

Where: the `@ChatMemoryProviderSupplier` methods in `LogAgent` and `MetricsAgent`. Setting: `JTROUBLESHOOT_AGENT_MEMORY=false`.

Expect: fewer "quoting an earlier LLM interpretation" lines in WHO DID WHAT. The coordinator may ask the same
thing twice, because the agent no longer remembers answering it.

Run on 2026-12-12, with the default sampling settings, in `target/repeat/20261212-231157/`.

- **Memory makes no difference to qwen3:8b**, because it calls each agent only once per question, so there is never
  an earlier answer to remember. Its results differ from E0 only by chance: question 1 was right 1 time in 5 here
  and 3 in E0, with the same path every time. That is the spread of answers sampling alone gives.
- **For llama3.2 it changed little:** 17 paths instead of 18, 8 right as before, and 1 run with an unsupported code
  instead of 2. It still calls the same agents again and again; without memory, each call starts afresh but the
  coordinator's questions still pile up.
- Memory matters only to a model that calls one agent several times. It still makes sense to turn it off in E6
  if it's needed to break loops like E1's, since a loop needs the model to see the same messages each time.

### E3. Fewer tool choices

Three variants. Try each on its own.

- **E3a. No `searchErrorCodes` for the log agent.** Keeps `searchLogs` and `lookupErrorCode`. Removes the "searched the
  catalogue instead of the log" path. Question 3 then can't be answered from the catalogue, which is the price.
  Setting: `JTROUBLESHOOT_SEARCH_ERROR_CODES=false`.
- **E3b. `searchLogs` explains its codes.** After the lines, the result includes each code's meaning from the
  catalogue, so the LLM can't skip the lookup or give a code the wrong meaning. `lookupErrorCode` stays for codes the user types.
  Setting: `JTROUBLESHOOT_EXPLAIN_CODES_IN_LOG=true`.
- **E3c. A coarse `findProblems()` tool.** One tool, no arguments, that runs the fixed procedure: search WARN|ERROR,
  look up each code, and read the metrics that matter (latency, error rate, connections in use and maximum). It returns
  the facts as a list. The LLM decides whether to call it and explains the result; the other tools stay available.
  Setting: `JTROUBLESHOOT_FIND_PROBLEMS_TOOL=true`.

Expect: fewer invented codes, most of all with E3c. Check question 4 doesn't get worse: the CPU question shouldn't
pull in the whole procedure.

Where: `SupportBot.coordinator` picks the log agent's tools and `SupportBot.logAgentInstructions` writes its system
message, which names only the tools it has (it was an annotation on `LogAgent`; with the default settings the text is
unchanged). E3a uses `ErrorCodeTools.lookupOnly()`, E3b a `LogTools` built with the catalogue, E3c a new `ProblemFinder`.

Run on 2026-12-13, each variant on its own with the default sampling settings, in `target/repeat/20261213-105319/`
(E3a), `20261213-111051/` (E3b) and `20261213-112703/` (E3c).

- **E3a helped llama3.2 most of anything so far: 13 right out of 20, and no invented codes.** Without
  `searchErrorCodes` it can't fetch codes that never happened from the catalogue and then repeat them. It still
  guesses codes, such as `lookupErrorCode` ORD-5032 and ORD-5033 after seeing ORD-5031, but Java answers "there is
  no error code", so the guess goes no further. It still ping-pongs between the agents: 5 of 20 runs finished.
  For qwen3:8b it changed little (18 right, as in E0). Question 3, the one that needs the catalogue search, stayed
  right for qwen: it found DB-2104 by searching the log for the words instead.
- **E3b shortened qwen3:8b's path but didn't make it more repeatable.** It stopped calling `lookupErrorCode`, since
  `searchLogs` already says what the codes mean: question 1 is now one search and three metrics. Still 7 paths and
  15 answers, and 16 right. llama3.2 is no better (8 right).
- **E3c: qwen3:8b never called `findProblems`, and llama3.2 called it 3 times in 80 runs.** The coordinator splits
  the question, asking the log agent about the log and the metrics agent about metrics, so a tool that checks the whole
  service doesn't fit the question the log agent gets. One of llama3.2's 3 calls was for the CPU question, which is
  what to watch for. A tool the LLM may call is not a step that always happens: to make the procedure fixed, the
  workflow has to run it (E4), not offer it.
- **Most of qwen3:8b's misses are in the coordinator's final answer, not the tools.** In question 1 its log agent saw
  both codes every time, but the coordinator's summary often names only ORD-5031, or describes DB-2104 ("connections
  not being closed") without its code. Fewer tool choices can't fix that; E4's writer and E5's fixed fields might.

So far: E3a is worth keeping, and E3b is cheap and harmless. E3c makes little difference as a tool the LLM may
choose.

### E4. Fixed workflow instead of the supervisor

Replace `supervisorBuilder()` with `sequenceBuilder()`: always the log agent, then the metrics agent, then a writer
agent that writes the answer from their two answers. Each agent still uses its LLM and its tools. No LLM picks the
order or words the questions to the agents; each agent gets the user's question.

Where: `SupportBot.coordinator`, and a new `WriterAgent`. Setting: `JTROUBLESHOOT_WORKFLOW=sequence` (default `supervisor`).

Expect: the biggest drop in distinct paths, because the coordinator's choices are the main source of different runs.
Questions 2 and 4 cost more, because both agents always run.

### E5. Structured answers

Agents return JSON with fixed fields instead of text, for example `{"codesSeen": [...], "cause": "...", "evidence": [...]}`,
using LangChain4j's structured output (a record as the agent method's return type) and Ollama's `responseFormat`.
Java then checks `codesSeen` against the `searchLogs` results and marks the answer when they differ.

Where: `LogAgent`, `MetricsAgent` and `SupportBot`. Setting: `JTROUBLESHOOT_STRUCTURED=true`.

Expect: invented codes are caught, not prevented. Small models may produce JSON that doesn't parse; count those as
failed runs.

### E6. The best ones together

Once E1 to E5 are measured, combine the ones that helped and don't cost too much, and run the full set again.

## Results

Fill in one row per experiment and model, totalled over the four questions (20 runs each).

| Experiment | Model | Distinct paths | Distinct answers | Right codes | Invented codes | Finished | Median time |
|---|---|---|---|---|---|---|---|
| E0 baseline | qwen3:8b | 5 | 11 | 18/20 | 0 | 20/20 | 35.5 s |
| E0 baseline | llama3.2 | 18 | 20 | 8/20 | 2 | 7/20 | 34 s |
| E1 settings | qwen3:8b | 4 | 4 | 20/20 | 0 | 20/20 | 22 s |
| E1 settings | llama3.2 | 4 | 5 | 5/20 | 5 | 15/20 | 23 s |
| E2 no memory | qwen3:8b | 4 | 11 | 16/20 | 0 | 20/20 | 24.5 s |
| E2 no memory | llama3.2 | 17 | 19 | 8/20 | 1 | 7/20 | 21.5 s |
| E3a no catalogue search | qwen3:8b | 9 | 12 | 18/20 | 0 | 20/20 | 27 s |
| E3a no catalogue search | llama3.2 | 18 | 18 | 13/20 | 0 | 5/20 | 20.5 s |
| E3b codes explained in log results | qwen3:8b | 7 | 15 | 16/20 | 0 | 20/20 | 23.5 s |
| E3b codes explained in log results | llama3.2 | 18 | 18 | 8/20 | 1 | 9/20 | 20.5 s |
| E3c findProblems tool | qwen3:8b | 6 | 13 | 16/20 | 0 | 20/20 | 24 s |
| E3c findProblems tool | llama3.2 | 19 | 20 | 6/20 | 1 | 13/20 | 23 s |
| E4 fixed workflow | qwen3:8b | | | | | | |
| E4 fixed workflow | llama3.2 | | | | | | |
| E5 structured answers | qwen3:8b | | | | | | |
| E5 structured answers | llama3.2 | | | | | | |
| E6 combined | qwen3:8b | | | | | | |
| E6 combined | llama3.2 | | | | | | |

## Order of work

1. `repeat-runs.sh` and its summary, then run E0.
2. E1 and E2: settings only, quick to build.
3. E3a, E3b, E3c.
4. E4.
5. E5.
6. E6, then write up what each change was worth and where it moved the line between code and LLM.

Each step gets its own commit on `hello`, with its results added to the table above.

Where it stands (2026-12-13): steps 1 to 3 are done (E0 to E3). Next is E4, the fixed workflow, put on hold for now.
Its job, from E3's findings: make the procedure always run, since `findProblems` as an optional tool was almost
never called, and give the final answer to a writer agent, since the coordinator's summary is where most of qwen3:8b's
missed codes are lost.

## Things to watch

- With E1 on, five runs that agree only show the runs are the same, not that they're right. Look at the right and
  invented code columns too.
- Ollama must not run anything else during a measurement, so the timings are comparable.
- The sample data is small and made up. A result here suggests which change helps; it doesn't prove it would on real
  logs.
