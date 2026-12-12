#!/bin/zsh
# Asks the same questions several times with the current settings, to see how much the runs differ.
#
# Usage: ./repeat-runs.sh <label> [runs] [model ...]
#   label  names this experiment in the summary, such as "E0 baseline"
#   runs   how many times to ask each question, default 5
#   model  one or more Ollama models, default qwen3:8b llama3.2
#
# The questions, and the codes a right answer names, are in repeat-questions.txt.
# Settings come from jtroubleshoot.env and the environment, as for a normal run.
#
# Output, in target/repeat/<time>/:
#   <model>/q<question>-<run>.txt, .log, .seconds   each run's steps and answer, model log, and time taken
#   summary.txt                                      what repeat-summary.py worked out from them
set -u
cd "${0:A:h}"

if (( $# == 0 )); then
  echo "Usage: ./repeat-runs.sh <label> [runs] [model ...]" >&2
  exit 2
fi
label=$1
runs=${2:-5}
shift $(( $# > 1 ? 2 : 1 ))
models=("$@")
(( ${#models} == 0 )) && models=(qwen3:8b llama3.2)

questions=("${(@f)$(grep -v '^#' repeat-questions.txt | sed 's/.*| *//')}")
out=target/repeat/$(date -u +%Y%m%d-%H%M%S)
mkdir -p $out
echo "$label" > $out/label.txt
cp repeat-questions.txt $out/
export JAVA_HOME=$(/usr/libexec/java_home -v 25)
export JTROUBLESHOOT_MODEL_LOG=true
export JTROUBLESHOOT_HTTP_LOG=false

for model in $models; do
  name=${model//[:\/]/-}
  mkdir -p $out/$name
  for (( q = 1; q <= ${#questions}; q++ )); do
    for (( r = 1; r <= runs; r++ )); do
      echo "$model, question $q, run $r of $runs"
      SECONDS=0
      JTROUBLESHOOT_MODEL_LOG_FILE=$out/$name/q$q-$r.log \
        ./bin/jtroubleshoot --model "$model" "${questions[$q]}" > $out/$name/q$q-$r.txt 2>&1
      echo $SECONDS > $out/$name/q$q-$r.seconds
    done
  done
done

python3 repeat-summary.py $out | tee $out/summary.txt
echo
echo "Runs and summary are in $out/"
