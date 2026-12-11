#!/bin/zsh
# Runs the same jtroubleshoot analysis with several models, one after another, and keeps
# each model's answer and its full log of model calls, so the results can be compared.
#
# Usage: ./compare-models.sh [artifact] [model ...]
#   artifact  file or folder to analyse, default samples/g1_21_smallheap_fullgcs.log
#   model     one or more Ollama models, default llama3.2 qwen3:8b
#
# Output, in target/compare/<time>/ (one folder per run of this script):
#   <model>.txt   the model's analysis
#   <model>.log   every request to and response from the model (JTROUBLESHOOT_MODEL_LOG),
#                 with the raw HTTP traffic in between (JTROUBLESHOOT_HTTP_LOG)
#   summary.txt   time taken, model calls and tool calls for each model
set -u
cd "${0:A:h}"

artifact=${1:-samples/g1_21_smallheap_fullgcs.log}
shift $(( $# > 0 ? 1 : 0 ))
models=("$@")
(( ${#models} == 0 )) && models=(llama3.2 qwen3:8b)

out=target/compare/$(date -u +%Y%m%d-%H%M%S)
mkdir -p $out
export JAVA_HOME=$(/usr/libexec/java_home -v 25)
export JTROUBLESHOOT_MODEL_LOG=true
# Raw HTTP requests and responses too; run with JTROUBLESHOOT_HTTP_LOG=false to leave them out.
export JTROUBLESHOOT_HTTP_LOG=${JTROUBLESHOOT_HTTP_LOG:-true}

# Prints each "RECEIVED FROM LLM" or "FAILED" line, the tool calls in that reply, and the
# "WHO DID WHAT" block that separates Java's tool output from the LLM's interpretation.
summarise_log() {
  awk '
    /  (RECEIVED FROM LLM|FAILED)  / { print; in_reply = 1; next }
    /  (SENDING TO LLM|JAVA TOOL OUTPUT)  / { in_reply = 0; in_steps = 0 }
    /  WHO DID WHAT  / { print; in_reply = 0; in_steps = 1; next }
    in_steps && /^  / { print; next }
    { in_steps = 0 }
    in_reply && /^tool call:/ { print "  " $0 }
  ' "$1"
}

echo "Artifact: $artifact" > $out/summary.txt
for model in $models; do
  name=${model//[:\/]/-}
  echo "Running $model..."
  SECONDS=0
  JTROUBLESHOOT_MODEL_LOG_FILE=$out/$name.log \
    ./bin/jtroubleshoot --model "$model" analyze "$artifact" > $out/$name.txt 2>&1
  exit_code=$?
  {
    echo
    echo "== $model: ${SECONDS}s, exit $exit_code =="
    summarise_log $out/$name.log
    grep -q 'analysis is unavailable' $out/$name.txt && echo "Answer held back: $(grep 'Why it was held back' $out/$name.txt | sed 's/^ *Why it was held back: *//')"
  } >> $out/summary.txt
done

echo
cat $out/summary.txt
echo
echo "Answers and logs are in $out/"
