#!/bin/zsh
# Runs the support bot once with model logging on, and takes a thread dump of the
# app every 30 seconds until it exits. Use it to see what the app is waiting on.
#
# Usage: ./run-and-dump.sh [model] [question]
#   model     Ollama model, default llama3.2
#   question  what to ask, default "Why are requests to orders-service failing?"
#
# Output, in target/dumps/:
#   timeline.txt  when the run started and ended, and when each dump was taken
#   dump-N.txt    thread dumps from jcmd <pid> Thread.print
#   model.log     every model request and response (JTROUBLESHOOT_MODEL_LOG)
#   run.txt       the steps and the answer
set -u
cd "${0:A:h}"

model=${1:-llama3.2}
question=${2:-Why are requests to orders-service failing?}
out=target/dumps
interval=30

export JAVA_HOME=$(/usr/libexec/java_home -v 25)
export JTROUBLESHOOT_MODEL_LOG=true JTROUBLESHOOT_MODEL_LOG_FILE=$out/model.log

mkdir -p $out
rm -f $out/model.log $out/model.log.lck $out/dump-*.txt

echo "start $(date -u +%H:%M:%S) model $model question $question" > $out/timeline.txt
./bin/jtroubleshoot --model "$model" "$question" > $out/run.txt 2>&1 &
launcher=$!

n=0
while kill -0 $launcher 2>/dev/null; do
  sleep $interval
  pid=$(pgrep -f 'jtroubleshoot-1.0.jar' | head -1)
  [[ -z "$pid" ]] && continue
  n=$((n + 1))
  echo "dump $n $(date -u +%H:%M:%S) pid $pid" >> $out/timeline.txt
  $JAVA_HOME/bin/jcmd $pid Thread.print > $out/dump-$n.txt 2>&1
done
wait $launcher
echo "end $(date -u +%H:%M:%S) exit $?" >> $out/timeline.txt

cat $out/timeline.txt
echo "Exchanges:"
grep -E '  (SENDING TO LLM|RECEIVED FROM LLM|FAILED)  |^tool call:' $out/model.log
