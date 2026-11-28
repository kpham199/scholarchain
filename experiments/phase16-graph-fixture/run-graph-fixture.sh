#!/usr/bin/env bash
# experiments/phase16-graph-fixture/run-graph-fixture.sh: Phase 16 group 2, graph correctness. Runs
# the UNCHANGED Spark pipeline (scholarchain.spark.Main, local mode) on the small hand-checkable
# fixture of modules/spark/src/test/scala/PipelineSpec.scala and compares the result with the
# hand-derived experiments/phase16-graph-fixture/expected.tsv (derivation.md).
#
# STATUS: BLOCKED until spark-engineer provides the fixture hook (README.md, "Requested hook"). The
# fixture exists only as test code, so there are no input files to point the pipeline at yet. This
# script names the hook only through its arguments and fails closed if it is missing.
#
# Run ONLY through the approved runner (docs/agents.md section 7):
#   scripts/experiment/run-experiment.sh local experiments/phase16-graph-fixture/manifest.txt \
#     --approved-sha256 <sha256 of the manifest> --approval-ref docs/agent-runs/<phase>/human-gate.md
# Manifest script_args: {{RUN_DIR}} {{RUN_ID}} {{CODE_VERSION}} --fixture-writer <class>
#   [--table-dumper <class>]
#   --fixture-writer <class>  sparkAnalytics Test-scope main that writes the PipelineSpec default
#                             fixture: `<class> --out <dir>` writes <dir>/teams/{authorPaper,pair},
#                             <dir>/ingest/{work,mention,venue,institution,link},
#                             <dir>/er/{researcherCluster,workCluster,researcherDecision} and
#                             <dir>/labels.tsv (label<TAB>canonical researcher ID, from the fixture
#                             definition)
#   --table-dumper <class>    optional sparkAnalytics Test-scope main: `<class> --run <pipeline run
#                             dir> --out <file>` writes the edge/node dump compare-graph.sh reads
#
# Writes inside the fresh run directory only: fixture-input/, pipeline-out/, checkpoints/ (working
# files) and raw/ (immutable: logs, _RUN.json copy, labels.tsv, graph-dump.tsv, fixture hashes,
# provenance.json, exit-status.txt, SHA256SUMS), then derived/ via compare-graph.sh.
# No live calls: local Spark only, Coursier offline, no AWS (the runner removes credentials).
set -euo pipefail
export LC_ALL=C

die() {
  printf '==> FAIL %s\n' "$*" >&2
  exit 1
}

[ $# -ge 5 ] || die "usage: run-graph-fixture.sh <run dir> <run id> <code version> --fixture-writer <class> [--table-dumper <class>]"
RUN_DIR="$1"
RUN_ID="$2"
CODE_VERSION="$3"
shift 3
WRITER=""
DUMPER=""
while [ $# -gt 0 ]; do
  case "$1" in
    --fixture-writer)
      [ $# -ge 2 ] || die "--fixture-writer needs a value"
      WRITER="$2"
      shift 2
      ;;
    --table-dumper)
      [ $# -ge 2 ] || die "--table-dumper needs a value"
      DUMPER="$2"
      shift 2
      ;;
    *) die "unknown argument: $1" ;;
  esac
done
CLASS_RE='^[a-z][A-Za-z0-9_]*(\.[A-Za-z_][A-Za-z0-9_]*)+$'
[[ "$WRITER" =~ $CLASS_RE ]] || die "--fixture-writer must be a fully qualified class name"
[ -z "$DUMPER" ] || [[ "$DUMPER" =~ $CLASS_RE ]] || die "--table-dumper must be a fully qualified class name"
[ "${SCHOLARCHAIN_RUN_DIR:-}" = "$RUN_DIR" ] && [ "${SCHOLARCHAIN_RUN_ID:-}" = "$RUN_ID" ] &&
  [ "${SCHOLARCHAIN_CODE_VERSION:-}" = "$CODE_VERSION" ] ||
  die "not started by scripts/experiment/run-experiment.sh (SCHOLARCHAIN_RUN_* do not match the arguments)"
[ -d "$RUN_DIR" ] || die "run directory $RUN_DIR does not exist"

EXP=experiments/phase16-graph-fixture
CONFIG=modules/spark/config/spark-values.PROVISIONAL.json
CONFIG_SHA_PINNED=c5313f1eee33d88397d416ac149b9af26a52d391f829186a44f147993e5648da
NONCE=11111111-2222-4333-8444-555555555555
RAW="$RUN_DIR/raw"
FIX="$RUN_DIR/fixture-input"
POUT="$RUN_DIR/pipeline-out"
CKPT="$RUN_DIR/checkpoints"
for d in "$RAW" "$FIX" "$POUT" "$CKPT"; do [ ! -e "$d" ] || die "$d already exists; run outputs are never overwritten"; done
mkdir "$RAW" "$CKPT"

CONFIG_SHA="$(sha256sum "$CONFIG" | cut -d' ' -f1)"
[ "$CONFIG_SHA" = "$CONFIG_SHA_PINNED" ] || die "$CONFIG has sha256 $CONFIG_SHA, pinned $CONFIG_SHA_PINNED"

SBT=(sbt -batch -Dsbt.color=false -Dsbt.supershell=false -Dcoursier.mode=offline
  'set sparkAnalytics / Test / run / fork := true'
  'set sparkAnalytics / Test / run / javaOptions ++= Seq("--add-opens=java.base/java.lang=ALL-UNNAMED", "--add-opens=java.base/java.nio=ALL-UNNAMED", "--add-opens=java.base/java.util=ALL-UNNAMED", "--add-opens=java.base/sun.nio.ch=ALL-UNNAMED")')
PIPE_TASK="sparkAnalytics/Test/runMain scholarchain.spark.Main --local --teams $FIX/teams --ingest $FIX/ingest --er $FIX/er --out $POUT --checkpoint-dir $CKPT --code-version $CODE_VERSION --nonce $NONCE --partitions 2 --config-file $CONFIG"

STARTED="$(date -u +%Y-%m-%dT%H:%M:%SZ)"
cat >"$RAW/provenance.json" <<EOF
{
  "recordType": "scholarchain-experiment-provenance",
  "experimentGroup": "phase16-graph-fixture",
  "runId": "$RUN_ID",
  "codeVersion": "$CODE_VERSION",
  "gitHead": "$(git rev-parse HEAD)",
  "startedAtUtc": "$STARTED",
  "inputs": {
    "fixture": "PipelineSpec default fixture (FixtureOpts()), written by $WRITER at this commit",
    "fixtureFileHashes": "raw/fixture-input.sha256",
    "config": "$CONFIG",
    "configSha256": "$CONFIG_SHA",
    "expected": "$EXP/expected.tsv",
    "expectedSha256": "$(sha256sum "$EXP/expected.tsv" | cut -d' ' -f1)"
  },
  "parameters": { "mode": "local", "partitions": 2, "nonce": "$NONCE", "window": "from config (2020-2021) plus yearly slices", "fixtureWriter": "$WRITER", "tableDumper": "${DUMPER:-none}" },
  "code": {
    "experimentScript": "$EXP/run-graph-fixture.sh",
    "experimentScriptSha256": "$(sha256sum "$EXP/run-graph-fixture.sh" | cut -d' ' -f1)",
    "comparator": "$EXP/compare-graph.sh",
    "comparatorSha256": "$(sha256sum "$EXP/compare-graph.sh" | cut -d' ' -f1)"
  },
  "pipelineCommand": "$PIPE_TASK",
  "outputLocation": "$RUN_DIR"
}
EOF

RC=0
finish() {
  printf '%s\n' "$RC" >"$RAW/exit-status.txt"
  (cd "$RAW" && find . -maxdepth 1 -type f ! -name SHA256SUMS -printf '%f\n' | sort | xargs sha256sum -- | sed 's/ \*/  /' >SHA256SUMS)
  chmod a-w "$RAW"/* 2>/dev/null || true
}

# ---- 1. fixture inputs from the owner's hook ---------------------------------------------------
"${SBT[@]}" "sparkAnalytics/Test/runMain $WRITER --out $FIX" >"$RAW/fixture-writer.log" 2>&1 </dev/null || RC=$?
if [ "$RC" -ne 0 ] || [ ! -f "$FIX/labels.tsv" ]; then
  [ "$RC" -ne 0 ] || RC=1
  finish
  die "fixture writer $WRITER failed or wrote no labels.tsv (log $RAW/fixture-writer.log)"
fi
(cd "$FIX" && find . -type f | sort | xargs sha256sum -- | sed 's/ \*/  /') >"$RAW/fixture-input.sha256"
cp -- "$FIX/labels.tsv" "$RAW/labels.tsv"

# ---- 2. the unchanged pipeline -----------------------------------------------------------------
"${SBT[@]}" "$PIPE_TASK" >"$RAW/pipeline-stdout.txt" 2>"$RAW/pipeline-stderr.txt" </dev/null || RC=$?
mapfile -t REPORTS < <(find "$POUT" -name _RUN.json -type f 2>/dev/null | sort)
if [ "$RC" -ne 0 ] || [ "${#REPORTS[@]}" -ne 1 ]; then
  [ "$RC" -ne 0 ] || RC=1
  finish
  die "pipeline failed (exit $RC) or did not write exactly one _RUN.json (found ${#REPORTS[@]}); raw logs kept in $RAW"
fi
cp -- "${REPORTS[0]}" "$RAW/_RUN.json"

# ---- 3. optional table dump (owner's hook) -----------------------------------------------------
if [ -n "$DUMPER" ]; then
  "${SBT[@]}" "sparkAnalytics/Test/runMain $DUMPER --run $(dirname "${REPORTS[0]}") --out $RAW/graph-dump.tsv" \
    >"$RAW/table-dumper.log" 2>&1 </dev/null || RC=$?
  if [ "$RC" -ne 0 ]; then
    finish
    die "table dumper $DUMPER failed (log $RAW/table-dumper.log)"
  fi
fi
finish

# ---- 4. comparison (separate, re-runnable script) ----------------------------------------------
bash experiments/phase16-graph-fixture/compare-graph.sh "$RUN_DIR"
printf '==> RESULT phase16-graph-fixture run %s: raw %s, derived %s/derived\n' "$RUN_ID" "$RAW" "$RUN_DIR"
