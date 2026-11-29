#!/usr/bin/env bash
# experiments/phase15-f-failure-behaviour/run-failure-behaviour.sh: Phase 15 Experiment F as
# BEHAVIOUR EVIDENCE ONLY. Runs the EXISTING retry, circuit-breaker, idempotency, timeout,
# load-shedding and loader-rerun tests, unchanged, one sbt process per project:
#   storage   scholarchain.storage.ObjectStoreRetryContractSpec, NeptuneLoadContractSpec,
#             VectorLoadContractSpec, LoaderMainSpec
#   rag       scholarchain.rag.RetrievalRetrySpec
#   services  scholarchain.services.OpsAndUnitSpec (CircuitBreaker of Resilience.scala, idempotency
#             store), scholarchain.services.QueryApiSpec (HTTP-level breaker, idempotency key,
#             timeouts, downstream failure, shedding)
# Separate sbt processes, so that a failure in one project does not stop the others (sbt -batch
# stops at the first failing command). Which test evidences which behaviour is fixed in
# behaviours.tsv (pinned in inputs.sha256).
#
# WHAT THIS IS NOT: no failure is injected into a deployed system; the faults are the tests' own
# fakes (throttling stubs, failing fake engines, fake clocks). No recovery time is measured. There
# is no dead-letter queue to test: the design has no SQS queue, worker or DLQ
# (infra/terraform/main.tf lines 17-20), so dead-letter behaviour is NOT RUN.
#
# Run ONLY through the approved runner (docs/agents.md section 7):
#   scripts/experiment/run-experiment.sh local experiments/phase15-f-failure-behaviour/manifest.txt \
#     --approved-sha256 <sha256 of the manifest> --approval-ref docs/agent-runs/<phase>/human-gate.md
# The runner passes (manifest script_args): {{RUN_DIR}} {{RUN_ID}} {{CODE_VERSION}}
#
# Writes, inside the fresh run directory only:
#   raw/input-check.txt          sha256sum -c of inputs.sha256
#   raw/provenance.json          inputs, hashes, code version, commands, output location
#   raw/behaviours.tsv           copy of the behaviour mapping
#   raw/<project>-stdout.txt, raw/<project>-stderr.txt   each sbt process, byte for byte
#   raw/projects.tsv             project<TAB>exitStatus<TAB>startEpochMs<TAB>endEpochMs
#   raw/exit-status.txt          0 if every project exited 0, else 1
#   raw/SHA256SUMS               SHA-256 of every raw file above
#   derived/                     tables made by collect-failure-behaviour.sh (re-creatable)
# raw/ is made read-only. A failing test is a result: the collector still derives the tables.
# No live calls: Coursier offline, no AWS (the runner removes credentials; the tests use fakes),
# no model provider (the services tests use a fake engine; no HTTP call leaves the machine).
set -euo pipefail
export LC_ALL=C

die() {
  printf '==> FAIL %s\n' "$*" >&2
  exit 1
}

[ $# -eq 3 ] || die "usage: run-failure-behaviour.sh <run dir> <run id> <code version> (called by run-experiment.sh)"
RUN_DIR="$1"
RUN_ID="$2"
CODE_VERSION="$3"
[ "${SCHOLARCHAIN_RUN_DIR:-}" = "$RUN_DIR" ] && [ "${SCHOLARCHAIN_RUN_ID:-}" = "$RUN_ID" ] &&
  [ "${SCHOLARCHAIN_CODE_VERSION:-}" = "$CODE_VERSION" ] ||
  die "not started by scripts/experiment/run-experiment.sh (SCHOLARCHAIN_RUN_* do not match the arguments)"
[ -d "$RUN_DIR" ] || die "run directory $RUN_DIR does not exist"

EXP=experiments/phase15-f-failure-behaviour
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
  printf 'RESULT pinned inputs DO NOT match; no test was run\n' >>"$RAW/input-check.txt"
  printf '1\n' >"$RAW/exit-status.txt"
  finish
  die "pinned inputs do not match (see $RAW/input-check.txt)"
fi
cp -- "$EXP/behaviours.tsv" "$RAW/behaviours.tsv"

PROJECTS=(storage rag services)
declare -A TASK=(
  [storage]="storage/testOnly scholarchain.storage.ObjectStoreRetryContractSpec scholarchain.storage.NeptuneLoadContractSpec scholarchain.storage.VectorLoadContractSpec scholarchain.storage.LoaderMainSpec"
  [rag]="rag/testOnly scholarchain.rag.RetrievalRetrySpec"
  [services]="services/testOnly scholarchain.services.OpsAndUnitSpec scholarchain.services.QueryApiSpec"
)
SBT=(sbt -batch -Dsbt.color=false -Dsbt.supershell=false -Dcoursier.mode=offline)

cat >"$RAW/provenance.json" <<EOF
{
  "recordType": "scholarchain-experiment-provenance",
  "experimentGroup": "phase15-f-failure-behaviour",
  "scope": "behaviour evidence from existing unit and contract tests with fakes; no failure injected into a deployed system; no recovery time; no DLQ (none exists)",
  "runId": "$RUN_ID",
  "codeVersion": "$CODE_VERSION",
  "gitHead": "$(git rev-parse HEAD)",
  "startedAtUtc": "$(date -u +%Y-%m-%dT%H:%M:%SZ)",
  "inputs": {
    "pinnedInputsFile": "$EXP/inputs.sha256",
    "pinnedInputsFileSha256": "$(sha256sum "$EXP/inputs.sha256" | cut -d' ' -f1)",
    "behaviourMapping": "$EXP/behaviours.tsv",
    "behaviourMappingSha256": "$(sha256sum "$EXP/behaviours.tsv" | cut -d' ' -f1)"
  },
  "parameters": { "suites": "fixed in this script; tests unchanged; none selected or skipped inside a suite" },
  "code": {
    "experimentScript": "$EXP/run-failure-behaviour.sh",
    "experimentScriptSha256": "$(sha256sum "$EXP/run-failure-behaviour.sh" | cut -d' ' -f1)",
    "collector": "$EXP/collect-failure-behaviour.sh",
    "collectorSha256": "$(sha256sum "$EXP/collect-failure-behaviour.sh" | cut -d' ' -f1)"
  },
  "commands": {
    "storage": "${SBT[*]} \"${TASK[storage]}\"",
    "rag": "${SBT[*]} \"${TASK[rag]}\"",
    "services": "${SBT[*]} \"${TASK[services]}\""
  },
  "outputLocation": "$RUN_DIR"
}
EOF

ALL=0
for p in "${PROJECTS[@]}"; do
  printf '==> %s: %s\n' "$p" "${TASK[$p]}"
  rc=0
  t0="$(date +%s%3N)"
  COURSIER_MODE=offline "${SBT[@]}" "${TASK[$p]}" >"$RAW/$p-stdout.txt" 2>"$RAW/$p-stderr.txt" </dev/null || rc=$?
  t1="$(date +%s%3N)"
  printf '%s\t%s\t%s\t%s\n' "$p" "$rc" "$t0" "$t1" >>"$RAW/projects.tsv"
  [ "$rc" -eq 0 ] || ALL=1
done
printf '%s\n' "$ALL" >"$RAW/exit-status.txt"
finish

CRC=0
bash "$EXP/collect-failure-behaviour.sh" "$RUN_DIR" || CRC=$?
[ "$CRC" -eq 0 ] || die "collector failed (exit $CRC); raw output kept in $RAW"
[ "$ALL" -eq 0 ] || die "at least one sbt process exited nonzero (see raw/projects.tsv); raw output and derived tables kept in $RUN_DIR"
printf '==> RESULT phase15-f-failure-behaviour run %s: raw %s, derived %s/derived\n' "$RUN_ID" "$RAW" "$RUN_DIR"
