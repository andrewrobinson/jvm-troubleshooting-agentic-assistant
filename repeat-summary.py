"""Summarises a repeat-runs.sh folder: how much the runs of each question differ, and whether they are right.

Usage: python3 repeat-summary.py target/repeat/<time>
"""
import json
import re
import statistics
import sys
from pathlib import Path

CODE = re.compile(r"\b[A-Z]+-\d{4}\b")
HEADING = re.compile(r"^\d{4}-\d\d-\d\d [\d:.]+  ([A-Z][A-Z ]+[A-Z])  (.*)$")


def read_questions(folder):
    questions = []
    for line in (folder / "repeat-questions.txt").read_text().splitlines():
        if line.strip() and not line.startswith("#"):
            expected, source, question = (part.strip() for part in line.split("|", 2))
            questions.append({"expected": set() if expected == "none" else set(expected.split()),
                              "source": source, "question": question})
    return questions


def read_run(txt, log):
    """The path the run took, its answer, and the codes each kind of tool output contained."""
    path, log_codes, tool_codes, finished = [], set(), set(), False
    tool, output = None, []
    for line in (log.read_text().splitlines() if log.exists() else []):
        heading = HEADING.match(line)
        if heading:
            tool = None
            kind, rest = heading.groups()
            if kind == "JAVA TOOL OUTPUT":
                name, arguments = rest.split(" | ")[0], rest.split(" | ")[1].removeprefix("arguments: ")
                path.append(f"{name} {arguments}")
                tool = name
            continue
        choice = re.match(r"^  LLM   chose the next step: (.*)$", line)
        if choice:
            try:
                agent = json.loads(choice.group(1)).get("agentName", "?")
            except ValueError:
                agent = "unreadable choice"
            agent = re.sub(r"\$\d+$", "", agent)
            finished = agent == "done"
            path.append("-> " + agent)
        elif tool:
            codes = set(CODE.findall(line))
            tool_codes |= codes
            if tool == "searchLogs":
                log_codes |= codes
    text = txt.read_text() if txt.exists() else ""
    answer = text.split("\nAnswer:\n", 1)[1].strip() if "\nAnswer:\n" in text else ""
    return {"path": tuple(path), "answer": answer, "log_codes": log_codes, "tool_codes": tool_codes,
            "finished": finished, "failed": not answer}


def main(folder):
    questions = read_questions(folder)
    label = (folder / "label.txt").read_text().strip()
    print(f"{label}\n")
    rows = []
    for model_folder in sorted(p for p in folder.iterdir() if p.is_dir()):
        totals = {"paths": 0, "answers": 0, "right": 0, "unsupported": 0, "finished": 0, "failed": 0, "runs": 0}
        seconds = []
        print(f"== {model_folder.name} ==")
        for number, q in enumerate(questions, start=1):
            runs = []
            for txt in sorted(model_folder.glob(f"q{number}-*.txt"), key=lambda p: int(p.stem.split("-")[1])):
                run = read_run(txt, txt.with_suffix(".log"))
                seconds_file = txt.with_suffix(".seconds")
                if seconds_file.exists():
                    seconds.append(int(seconds_file.read_text()))
                runs.append(run)
            if not runs:
                continue
            allowed_from_tools = (lambda r: r["log_codes"]) if q["source"] == "log" else (lambda r: r["tool_codes"])
            question_codes = set(CODE.findall(q["question"])) if q["source"] == "any" else set()
            right = unsupported = 0
            for run in runs:
                named = set(CODE.findall(run["answer"]))
                right += (named >= q["expected"]) if q["expected"] else (not named and not run["failed"])
                extra = named - allowed_from_tools(run) - question_codes
                unsupported += bool(extra)
                run["extra"] = extra
            paths = len({r["path"] for r in runs})
            answers = len({r["answer"] for r in runs})
            finished = sum(r["finished"] for r in runs)
            failed = sum(r["failed"] for r in runs)
            print(f"Q{number} {q['question']}")
            print(f"   {len(runs)} runs: {paths} paths, {answers} answers, {right} right, "
                  f"{unsupported} with unsupported codes, {finished} finished, {failed} failed")
            for path, count in sorted(_count(r["path"] for r in runs).items(), key=lambda item: -item[1]):
                print(f"   {count}x  " + " | ".join(path))
            for run_number, run in enumerate(runs, start=1):
                if run["extra"]:
                    print(f"   run {run_number} named codes it had no support for: {', '.join(sorted(run['extra']))}")
            totals["paths"] += paths
            totals["answers"] += answers
            totals["right"] += right
            totals["unsupported"] += unsupported
            totals["finished"] += finished
            totals["failed"] += failed
            totals["runs"] += len(runs)
        median = statistics.median(seconds) if seconds else 0
        rows.append(f"| {label} | {model_folder.name} | {totals['paths']} | {totals['answers']} | "
                    f"{totals['right']}/{totals['runs']} | {totals['unsupported']} | "
                    f"{totals['finished']}/{totals['runs']} | {median:g} s |")
        print()
    print("Rows for the results table in REPEATABILITY_PLAN.md (paths and answers are added up over the questions):")
    print("\n".join(rows))


def _count(items):
    counts = {}
    for item in items:
        counts[item] = counts.get(item, 0) + 1
    return counts


if __name__ == "__main__":
    main(Path(sys.argv[1]))
