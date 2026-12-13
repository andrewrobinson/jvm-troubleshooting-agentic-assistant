# Intent and architecture (draft from the "interrogate me" session, 2026-12-13)

> Status: **agreed draft.** Nothing here is built yet. Each step below gets agreed before any code.
> **Next session:** Andrew brings back error code information as JSON, and we build the step 1 MVP (section 7).

## 1. What the tool is for

**Who:** an on-call engineer, running it from a work laptop in WSL.

**The problem:** errors appear in Dynatrace dashboards as bare codes (such as 5010). The team knows about 80% of the
usual causes, but people still look codes up on Confluence, and what a *cluster* of codes means lives in people's
heads. Dynatrace alerts and problems don't group or explain any of it well.

### Three reasons to look, three ways in

**1. The SLA dashboard: the main check.**
- It gives counts for the query's time period, typically **`true: 21000, false: 4`**: 21,000 transactions
  processed OK, and 4 **in flight or delayed**.
- For each outstanding transaction, DQL gives the **time it arrived**. The longer it has been outstanding, the
  worse: **after 4 minutes it's an SLA violation.**
- The tool should make this **easy to check often**: the counts, then the outstanding transactions, oldest
  first, with their age and whether they've passed 4 minutes.

**2. Error codes in the logs: supporting information.**
- All of them can be pulled out with DQL.
- They might explain **why** an outstanding transaction hasn't gone through yet. Or they might describe a
  **passing problem that has already cleared**, where the transactions completed anyway.
- So codes are read **against the SLA picture**: codes for a transaction that completed are "explain, not
  urgent"; codes for one that's still outstanding are "urgent".

**3. An incoming INC, Dynatrace Problem or Dynatrace Alert: something to close or explain.**
- It arrives in Teams or email. A check of the SLA results says whether it's **still a problem**.
- Usually each alert or problem is raised **because of one error code**, and Dynatrace is weak at **removing
  duplicates and linking them**. For example, there may be **20 error codes but only 4 distinct transactionIds**,
  and **3, 6 or 0** alerts or problems for them.
- Alerts are sometimes **wrong in both directions**: some fire when nothing needed doing, and sometimes nothing
  fires when something should have.
- The tool has to **group, count and explain**: these alerts → these codes → these transactions → complete or
  not → known issue or not.

### What "done" means, in priority order

1. **Is anything outstanding, and for how long?** From the SLA results: outstanding transactions, oldest first,
   with SLA violations flagged. If any are outstanding, the clock is ticking: say so first, and list the ways to
   check and what manual action may be needed.
2. **What do the error codes mean, and which transactions do they belong to?** Name and full explanation for each
   code, without a trip to Confluence, grouped by transaction, with each marked complete or outstanding.
3. **What do the incoming alerts, problems or INCs come down to?** Many alerts → a few transactions → one
   explanation. Note alerts that look unnecessary, and problems that had no alert.
4. **Is this a known issue or behaviour?** For example, the FK-retry case (below). If so, explain it, and say that
   this may be all that is needed to close an INC or dismiss an alert.
5. **What would fix it properly?** A suggestion only, often hard to act on in the organisation.

### Why not do all this in Dynatrace?

Dynatrace doesn't seem able to hold all this knowledge and linking logic. Dynatrace **workflows** have been
discussed as a way to improve it, and they may still have a place (for example running the SLA query on a
schedule). This tool is where the grouping, the explanations and the team's knowledge live.

### Alert thresholds: a problem the tool may help with later

The team struggles to say what alert thresholds should be. Often the feeling is "we want to be informed", but
nobody actually acts on the alert. Once the tool groups alerts by transaction and outcome, its history could show
**which alerts led to action and which never did**: evidence for tuning thresholds, or for downgrading some alerts
to information only. Not a goal for now; worth keeping in mind.

**The answer informs a person and is not gospel.** The tool never closes or raises incidents, never changes data
and never deploys anything.

**Spreading team knowledge is a goal in itself.** Some people check through Dynatrace, others through production
SQL, others through third-party admin consoles and websites. The tool should remind everyone of *all* the ways to
check. The known-issues files written for the tool may end up being the most valuable part.

### The example that shaped this

1. System A calls system B. B takes more than 10 seconds, so A times out, but **B did succeed**.
2. A retries every minute. Each retry gets a **foreign key violation**, because the data already exists.
3. This goes on until A gives up, or someone tells it to stop.

The codes on their own (timeouts, FK violations) are misleading. **The sequence for one transaction** explains it.

## 2. Constraints

- **Local LLMs only, for now.** There's no budget or mandate, and it's a private learning project. Later, there
  should be evidence comparing local and frontier models.
- **Work laptop:** about 16 GB, with maybe 8 GB for WSL. Ollama inside WSL is probably acceptable; Ollama on
  Windows probably isn't. Realistic models are 3–4B, maybe 8B at 4-bit, probably CPU only. **Speed may be the
  first limit, before quality.**
- **Home is the workshop:** development with Claude happens at home, on a representative sample of scenarios and
  codes that Andrew chooses to bring back (anonymised by hand).
- **Useful with no LLM at all.** The deterministic part has to work on its own, because a local model may be slow,
  blocked or not good enough.
- **Small steps, real data, measured.** This is mainly about learning what local LLMs can do.

## 3. Inputs

### Dynatrace query results

Three kinds of query result, matching the three ways in:

| Query | Gives | Used for |
|---|---|---|
| **SLA** | Counts (`true` / `false`) for the period, and for each outstanding transaction its id and arrival time | Way in 1: what's outstanding and for how long |
| **Error codes** | Each logged code with time, transactionId (usually), service and message | Way in 2: why, and which transactions |
| **Alerts and problems** | The Dynatrace alerts or problems in the period, each with its error code | Way in 3: what to close or explain. Problems can probably be queried in DQL too (`dt.davis.problems`); an INC from the ticket system would be pasted by hand |

- There are **one or more timestamps** and usually a **transactionId**. When it's missing, events are linked by time
  or other fields, or Andrew writes DQL that joins them.
- Andrew can write DQL that finds error codes **and joins "later evidence of success" for the same transaction**.
  The **SLA dashboard** already says whether a transaction went through in the end.
- **Format:** Grail returns query results as JSON with `records` (one object per row, fields named after the
  query's columns), `types` (the type of each field) and `metadata` (timeframe, query id and so on). A notebook can
  show this as a "raw response", and the query API and MCP server return the same shape. CSV downloads exist, but
  people have reported them containing display values rather than the underlying data.
  **Proposal:** treat the Grail JSON (`records`) as the main format and keep CSV/TSV pasting (already in
  `PastedInput`) as a fallback. **One parser then serves both pasted exports and live MCP results.**
- Two ways in, in this order:
  1. **Paste:** Andrew runs DQL and pastes or saves the export. Works at home on samples.
  2. **Live:** the tool runs DQL itself through the Dynatrace MCP server with an access token.

### Knowledge

| Knowledge | Where it is today | Proposed home in this repo |
|---|---|---|
| Error codes: name and explanation | A definitive list, in Java and on Confluence | A generated catalogue file (like `samples/error-codes.json`), imported from the definitive list rather than retyped |
| Known issues: causes, clusters, what's normal | People's heads | One **plain-English Markdown file per known issue**, written the way Andrew described the FK-retry case |
| How to verify "went through in the end" | Spread across the team | A section in each known-issue file, plus a general checklist |

**Format of a known-issue file: deliberately light.** Mostly plain English, plus a few lines at the top that code
can read, such as the codes involved, so Java can find *candidate* issues without an LLM. How much more structure
is needed is **an experiment, not a decision** (see section 5).

## 4. Architecture: four layers, each optional above the first

| Layer | What it does | LLM? |
|---|---|---|
| **a) Deterministic core** | Read the exports; **SLA first**: counts, outstanding transactions oldest first, 4-minute violations flagged; group codes **and alerts** by transaction (20 codes → 4 transactions); mark each complete or outstanding; explain every code from the catalogue; list candidate known issues by code; print the verification checklist | No |
| **b) Tool calling** | The LLM reads the facts from (a), asks for more (codes, a known-issue file, log lines for one transaction) and writes the explanation | Yes |
| **c) MCP / DQL** | Run Andrew's DQL queries live instead of pasting | Optional |
| **d) RAG** | Find known issues by **meaning** when the codes don't point to one (embeddings over the known-issue files, as `searchErrorCodes` does for codes) | Yes (embeddings) |

The existing code already has parts of this: `PastedInput` (reading pasted tiles, first and last time a code was
seen), `ErrorCodeTools` (exact lookup and a search by meaning) and the "MCP calls first" ordering.

**Things to check in the current code against real data:**

- The code pattern expects codes like `ORD-5031`. Real codes may be **bare numbers like 5010**, or need a system to
  make them unique.
- `PastedInput` has no idea of a **transaction** yet. Grouping by `transactionId` would be the main new idea.

## 5. What the experiments should find out

1. **RAG or reasoning?** Is an LLM more useful for *finding* the right code or issue text, or for *reasoning*:
   linking events and spotting a sequence like FK-retry?
2. **Loose text or structure?** Give a local model the same known issues as plain English and as structured fields:
   how much does structure help, and at what model size?
3. **Size and speed on the work laptop:** which models fit in about 8 GB, how long does one incident take, and
   where does quality drop off?
4. **Local compared with frontier:** run the same scenarios at home with a frontier model to measure the gap.

## 6. Regression suite

A set of scenarios that grows as incidents happen (5 to start, maybe 20 later). For **each known issue**:

- a **real case** (anonymised export), where the tool should name the issue;
- **modified cases** (different times, extra noise, a transaction that did complete, one that didn't), where it
  should still be right;
- **misleading cases** (the same codes but a different story, or one step missing), where it **should not match**,
  and the right answer is **"I don't know"** or "this doesn't look like issue X".

The suite runs the deterministic core on its own and then each LLM setup, so every experiment in section 5 gets a
score. The existing `repeat-runs.sh` habit (several runs, count different answers) carries over.

**Capture habit:** when a real incident happens, Andrew writes or updates the known-issue file and saves the export
as a scenario. Claude can suggest additions, but the file is Andrew's.

## 7. Proposed small steps (to agree one at a time)

**Build order follows value, not the urgency order in section 1.** Checking the SLA dashboard by hand is easy;
looking codes up on Confluence is the real pain. So code lookup comes first, and everything else is secondary.

1. **Type a code, get its full text and any known explanation, no LLM.** For example `jtroubleshoot code 5010`
   (the command name is to be decided) prints the code's name and full text from the definitive list, plus the
   team's notes on it: known causes, the known issues it's part of, how to check. Several codes at once should
   work too. An unknown code says so plainly.
   Needs: the definitive list, imported into a catalogue file (re-run the import when the list changes), and a
   place for the team's notes per code that starts empty and grows.
   *This alone stops the Confluence lookups.*

   **MVP for step 1 (agreed 2026-12-13):** Andrew brings home some error code information as **JSON**. A **REPL**:
   type **all or part of an error code** (`5010`, or `501`) and it prints **the matching rows from the JSON**, as
   they are. Nothing else: no team notes, no exports, no LLM. Those come after.
1b. **Explain every code in a pasted export, no LLM.** The same lookup, run on every code found in a pasted error-code
   export, with a count and first/last time for each. Needs: one anonymised export.
2. **Read the SLA result, no LLM.** Lower priority: the dashboard is easy to check by hand. From a pasted SLA export: the true/false counts, then outstanding transactions
   oldest first, with age and the 4-minute violation flagged.
3. **Link codes to transactions.** Group the codes by transactionId, mark each transaction complete or outstanding
   from the SLA result, and print a checklist for those outstanding.
4. **Link alerts and problems to transactions.** From a pasted list of alerts or problems: many alerts → few
   transactions → one summary to close or explain them.
5. **Write the first known issue (FK-retry)** in plain English, with its codes at the top, plus 3–5 scenarios:
   real, modified, misleading.
6. **Regression harness:** run every scenario and score the deterministic answer.
7. **Add the LLM layer** and run the experiments in section 5 against the same scenarios.
8. **Go live with MCP** once the pasted version is trusted, starting with the SLA query, since that's the one to
   check most often.

Step 1 needs only the definitive code list. Step 1b needs one export as well.

## 8. Open questions

- In what form can the definitive code list come home: a Java enum, a Confluence table export, or something else?
  Are codes unique across systems?
- Can the main DQL query return a **completed / not completed** column per transaction (from the SLA data), so
  linking codes to transactions doesn't need a second export?
- Does the SLA query return the outstanding transactions' ids and arrival times in the same result as the counts,
  or in a separate query?
- Is the 4-minute SLA the same for every kind of transaction?
- How do alerts and problems arrive in a form the tool can read: a DQL query, an email or Teams message pasted in,
  or an INC copied from the ticket system? Does each one carry the transactionId, or only the code and time?
- What does one anonymised export look like? One example decides the parser.
- How will scenarios be anonymised consistently, so a transaction keeps the same made-up ID across files?

## Sources

- Grail query API: [query:execute](https://docs.dynatrace.com/docs/dynatrace-api/platform-api/platform-storage-query-v1/query-execute-post),
  [DQL query workflow action (records, types, metadata)](https://docs.dynatrace.com/latest/operate/default-workflow-actions/dql-query-workflow-action)
- Notebook "raw response" JSON view: [Dynatrace community thread](https://community.dynatrace.com/t5/DQL/Formatting-DQL-Notebook-Query-into-JSON-for-Dynatrace-WebUI/m-p/263647)
- CSV download showing display values: [Dynatrace community thread](https://community.dynatrace.com/t5/DQL/Saving-output-to-csv-from-DQL-different-behaviour-this-week/m-p/276934)
