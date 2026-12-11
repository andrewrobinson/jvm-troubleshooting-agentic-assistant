# jtroubleshoot (slim)

Analyzes one G1 GC log with an LLM running in Ollama. This branch keeps only what is needed to analyze
`samples/g1_21_smallheap_fullgcs.log`. The full version is on `main`.

## How it works

1. Java parses the log, applies its rules and builds the prompt.
2. One LangChain4j agent (`GCLogAgent`) gets the prompt. The LLM can call two tools, `fetchGcContext` and `computeGcView`.
3. The LLM writes its interpretation.
4. Java's quality gates decide whether the answer is shown or held back.

`DiagnosticAgentOrchestrator.analyze` runs these steps in order.

## Requirements

- Java 25 and Maven 3.8+
- [Ollama](https://ollama.com), with the model pulled: `ollama pull llama3.2`

## Build and run

```bash
mvn -q package -DskipTests
./bin/jtroubleshoot analyze samples/g1_21_smallheap_fullgcs.log
./bin/jtroubleshoot --model qwen3:8b analyze samples/g1_21_smallheap_fullgcs.log
```

The default model is `llama3.2`, or `OLLAMA_MODEL_NAME` if it is set. An answer that is shown is also saved as
`report.json` in `target/analysis-reports/`.

Settings go in `jtroubleshoot.env`; see `jtroubleshoot.env.example`.

## Scripts

- `./compare-models.sh` runs the analysis with several models and logs every model call.
- `./run-and-dump.sh` runs it once and takes a thread dump every 30 seconds.

## Limits

Code for other collectors, older log formats and other file types was removed. Another GC log may load, but its
facts can be incomplete.
