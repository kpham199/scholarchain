#!/usr/bin/env bash
# experiments/phase16-g4-answer-benchmark/run-answer-benchmark.sh: Phase 16 G4 (answer quality),
# FAKE-BACKED. Runs the EXISTING test scholarchain.rag.CollabBenchmarkSpec
# (modules/rag/src/test/scala/CollabBenchmarkSpec.scala) on the versioned benchmark
# modules/rag/src/test/resources/benchmark/collab-benchmark-v1.json (18 questions). Nothing in
# modules/** is changed.
#
# WHAT THIS MEASURES: the Graph-RAG runtime's planning, bounded graph reads, evidence bundling,
# claim verification and abstention, with FakeLlm (a rule-based planner and an evidence-copying
# synthesizer) and FAKE stores (CollabFixture: 11 synthetic researchers, 10 synthetic works).
# It does NOT measure a model's answer quality: no real model is called, no human rated any answer,
# and the questions and expected facts were written by this project (independence threat).
#
# Run ONLY through the approved runner (docs/agents.md section 7):
#   scripts/experiment/run-experiment.sh local experiments/phase16-g4-answer-benchmark/manifest.txt \
#     --approved-sha256 <sha256 of the manifest> --approval-ref docs/agent-runs/<phase>/human-gate.md
# The runner passes (manifest script_args): {{RUN_DIR}} {{RUN_ID}} {{CODE_VERSION}}
#
# Writes, inside the fresh run directory only:
#   raw/input-check.txt             sha256sum -c of inputs.sha256
#   raw/provenance.json             inputs, hashes, code version, command, output location
#   raw/collab-benchmark-v1.json    copy of the benchmark file (expected statuses and abstentions)
#   raw/sbt-stdout.txt, raw/sbt-stderr.txt   the sbt process, byte for byte
#   raw/exit-status.txt             sbt exit status (nonzero when any benchmark test fails)
#   raw/SHA256SUMS                  SHA-256 of every raw file above
#   derived/                        tables made by collect-answer-benchmark.sh (re-creatable)
# raw/ is made read-only. A failing test is a result, not an error: the collector still derives
# the tables and marks the failed questions. Nothing is retried, filtered or dropped.
#
# No live calls: Coursier offline, no AWS (the runner removes credentials), no model provider
# (FakeLlm only; the spec wires no HTTP client).
set -euo pipefail
export LC_ALL=C

die() {
  printf '==> FAIL %s\n' "$*" >&2
  exit 1
}

[ $# -eq 3 ] || die "usage: run-answer-benchmark.sh <run dir> <run id> <code version> (called by run-experiment.sh)"
RUN_DIR="$1"
RUN_ID="$2"
CODE_VERSION="$3"
[ "${SCHOLARCHAIN_RUN_DIR:-}" = "$RUN_DIR" ] && [ "${SCHOLARCHAIN_RUN_ID:-}" = "$RUN_ID" ] &&
  [ "${SCHOLARCHAIN_CODE_VERSION:-}" = "$CODE_VERSION" ] ||
  die "not started by scripts/experiment/run-experiment.sh (SCHOLARCHAIN_RUN_* do not match the arguments)"
[ -d "$RUN_DIR" ] || die "run directory $RUN_DIR does not exist"

EXP=experiments/phase16-g4-answer-benchmark
BENCH=modules/rag/src/test/resources/benchmark/collab-benchmark-v1.json
RAW="$RUN_DIR/raw"
[ ! -e "$RAW" ] || die "$RAW already exists; raw outputs are never overwritten"
mkdir "$RAW"

finish() {
  (cd "$RAW" && find . -maxdepth 1 -type f ! -name SHA256SUMS -printf '%f\n' | sort | xargs sha256sum -- | sed 's/ \*/  /' >SHA256SUMS)
  chmod a-w "$RAW"/* 2>/dev/null || true
}

if grep -v '^#' "$EXP/inputs.sha256" | sha256sum -c --strict >"$RAW/input-check.txt" 2>&1; then
  printf 'RESULT all pinned inputs match\n' >>"$RAW/input-check.txt"
else
  printf 'RESULT pinned inputs DO NOT match; the benchmark was not run\n' >>"$RAW/input-check.txt"
  printf '1\n' >"$RAW/exit-status.txt"
  finish
  die "pinned inputs do not match (see $RAW/input-check.txt)"
fi
cp -- "$BENCH" "$RAW/collab-benchmark-v1.json"

SBT_TASK="rag/testOnly scholarchain.rag.CollabBenchmarkSpec"
cat >"$RAW/provenance.json" <<EOF
{
  "recordType": "scholarchain-experiment-provenance",
  "experimentGroup": "phase16-g4-answer-benchmark",
  "fakeBacked": "FakeLlm (rule-based planner, evidence-copying synthesizer) and fake stores (CollabFixture); no real model, no real store, no human ratings",
  "runId": "$RUN_ID",
  "codeVersion": "$CODE_VERSION",
  "gitHead": "$(git rev-parse HEAD)",
  "startedAtUtc": "$(date -u +%Y-%m-%dT%H:%M:%SZ)",
  "inputs": {
    "benchmark": "$BENCH",
    "benchmarkSha256": "$(sha256sum "$BENCH" | cut -d' ' -f1)",
    "pinnedInputsFile": "$EXP/inputs.sha256",
    "pinnedInputsFileSha256": "$(sha256sum "$EXP/inputs.sha256" | cut -d' ' -f1)"
  },
  "parameters": { "spec": "scholarchain.rag.CollabBenchmarkSpec (unchanged)", "questions": "all questions of the benchmark file; none selected or skipped here" },
  "code": {
    "experimentScript": "$EXP/run-answer-benchmark.sh",
    "experimentScriptSha256": "$(sha256sum "$EXP/run-answer-benchmark.sh" | cut -d' ' -f1)",
    "collector": "$EXP/collect-answer-benchmark.sh",
    "collectorSha256": "$(sha256sum "$EXP/collect-answer-benchmark.sh" | cut -d' ' -f1)"
  },
  "command": "sbt -batch -Dsbt.color=false -Dsbt.supershell=false -Dcoursier.mode=offline \"$SBT_TASK\"",
  "outputLocation": "$RUN_DIR"
}
EOF

printf '==> benchmark: %s\n' "$SBT_TASK"
RC=0
COURSIER_MODE=offline sbt -batch -Dsbt.color=false -Dsbt.supershell=false -Dcoursier.mode=offline \
  "$SBT_TASK" >"$RAW/sbt-stdout.txt" 2>"$RAW/sbt-stderr.txt" </dev/null || RC=$?
printf '%s\n' "$RC" >"$RAW/exit-status.txt"
finish

# The collector runs on failing runs too (a failed question is a result).
CRC=0
bash "$EXP/collect-answer-benchmark.sh" "$RUN_DIR" || CRC=$?
[ "$CRC" -eq 0 ] || die "collector failed (exit $CRC); raw output kept in $RAW"
[ "$RC" -eq 0 ] || die "sbt exited with status $RC (failed benchmark tests or a build error); raw output and derived tables kept in $RUN_DIR"
printf '==> RESULT phase16-g4-answer-benchmark run %s: raw %s, derived %s/derived\n' "$RUN_ID" "$RAW" "$RUN_DIR"
