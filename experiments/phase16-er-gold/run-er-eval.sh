#!/usr/bin/env bash
# experiments/phase16-er-gold/run-er-eval.sh: Phase 16 group 1, entity-resolution metrics on the
# human-labeled gold set, by invoking the EXISTING evaluator scholarchain.er.eval.EvalRunner
# (modules/entity-resolution/src/main/scala/Runners.scala) with the Phase 5 arguments. Nothing in
# modules/** is changed; no threshold, seed, split or weight is passed or overridden here.
#
# Run ONLY through the approved runner (docs/agents.md section 7):
#   scripts/experiment/run-experiment.sh local experiments/phase16-er-gold/manifest.txt \
#     --approved-sha256 <sha256 of the manifest> --approval-ref docs/agent-runs/<phase>/human-gate.md
# The runner passes (manifest script_args): {{RUN_DIR}} {{RUN_ID}} {{CODE_VERSION}}
#
# Writes, inside the fresh run directory the runner created (never anywhere else):
#   raw/input-check.txt        result of sha256sum -c against inputs.sha256 (pinned inputs)
#   raw/provenance.json        inputs, hashes, code version, parameters, command, output location
#   raw/evaluation-raw.txt     EvalRunner stdout, byte for byte (sbt [info] lines included)
#   raw/evaluation-stderr.txt  stderr of the same sbt process
#   raw/exit-status.txt        sbt exit status
#   raw/SHA256SUMS             SHA-256 of every raw file above (the collector checks it)
#   derived/                   tables made by collect-er-eval.sh from raw/ (re-creatable)
# The raw files are made read-only after writing. Nothing is retried, filtered or dropped: a
# failing evaluator run still leaves its raw output and a nonzero exit.
#
# No live calls: no AWS (the runner removes credentials), no network (Coursier is put in offline
# mode, so a missing dependency fails the run instead of downloading), no embedding or LLM call
# (the evaluator has no adjudicator wired: match.adjudication.enabled is false in the config).
set -euo pipefail
export LC_ALL=C

die() {
  printf '==> FAIL %s\n' "$*" >&2
  exit 1
}

[ $# -eq 3 ] || die "usage: run-er-eval.sh <run dir> <run id> <code version> (called by run-experiment.sh)"
RUN_DIR="$1"
RUN_ID="$2"
CODE_VERSION="$3"
# Refuse a direct call: the runner exports these and they must agree with the arguments.
[ "${SCHOLARCHAIN_RUN_DIR:-}" = "$RUN_DIR" ] && [ "${SCHOLARCHAIN_RUN_ID:-}" = "$RUN_ID" ] &&
  [ "${SCHOLARCHAIN_CODE_VERSION:-}" = "$CODE_VERSION" ] ||
  die "not started by scripts/experiment/run-experiment.sh (SCHOLARCHAIN_RUN_* do not match the arguments)"
[ -d "$RUN_DIR" ] || die "run directory $RUN_DIR does not exist"

EXP=experiments/phase16-er-gold
RAW="$RUN_DIR/raw"
[ ! -e "$RAW" ] || die "$RAW already exists; raw outputs are never overwritten"
mkdir "$RAW"

# ---- inputs: pinned hashes ---------------------------------------------------------------------
GOLD=modules/entity-resolution/gold/review-queue-v2.csv
META=modules/entity-resolution/gold/review-queue-v2.meta.json
VALUES=modules/entity-resolution/config/er-values.PROVISIONAL.json
HB=modules/hadoop/target/local-run-both
CANDIDATES=$HB/run-7686a7edd1802f507ecca7f20ed9960c3e166f535b8ee9367f35c68110abdb86/crossref-dblp-openalex-orcid-e66777f4/matchCandidate
WORKS=$HB/run-38a63da66be02c579cee3cf5df9ff562555f7deb7d543bf4e5a737c4dc9f05d8/crossref-dblp-openalex-orcid-e66777f4/work
MENTIONS=$HB/run-38a63da66be02c579cee3cf5df9ff562555f7deb7d543bf4e5a737c4dc9f05d8/crossref-dblp-openalex-orcid-e66777f4/mention
EXACT=$HB/run-6bf13505da89afbb64b651d4b19831417f71f929cb0212b591f50a31e65416dc/crossref-dblp-openalex-orcid-e66777f4/exactIdGroup
SAMPLES=datasets/samples

if grep -v '^#' "$EXP/inputs.sha256" | sha256sum -c --strict >"$RAW/input-check.txt" 2>&1; then
  printf 'RESULT all pinned inputs match\n' >>"$RAW/input-check.txt"
else
  printf 'RESULT pinned inputs DO NOT match; the evaluator was not run\n' >>"$RAW/input-check.txt"
  printf '1\n' >"$RAW/exit-status.txt"
  (cd "$RAW" && sha256sum -- input-check.txt exit-status.txt >SHA256SUMS)
  die "pinned inputs do not match (see $RAW/input-check.txt)"
fi

# The samples tree is checked by the evaluator itself against the queue meta; its digest is
# recorded here (sorted file list of committed files, sha256 of the sha256sum listing).
SAMPLES_DIGEST="$(git ls-files -- "$SAMPLES" | sort | xargs sha256sum | sed 's/ \*/  /' | sha256sum | cut -d' ' -f1)"
GOLD_SHA="$(sha256sum "$GOLD" | cut -d' ' -f1)"
PINS_SHA="$(sha256sum "$EXP/inputs.sha256" | cut -d' ' -f1)"
SCRIPT_SHA="$(sha256sum "$EXP/run-er-eval.sh" | cut -d' ' -f1)"
COLLECT_SHA="$(sha256sum "$EXP/collect-er-eval.sh" | cut -d' ' -f1)"
HEAD_SHA="$(git rev-parse HEAD)"

EVAL_ARGS="--gold $GOLD --values $VALUES --candidates $CANDIDATES --works $WORKS --mentions $MENTIONS --exact-groups $EXACT --strata-meta $META --samples $SAMPLES"
SBT_TASK="entityResolution/runMain scholarchain.er.eval.EvalRunner $EVAL_ARGS"
STARTED="$(date -u +%Y-%m-%dT%H:%M:%SZ)"

cat >"$RAW/provenance.json" <<EOF
{
  "recordType": "scholarchain-experiment-provenance",
  "experimentGroup": "phase16-er-gold",
  "runId": "$RUN_ID",
  "codeVersion": "$CODE_VERSION",
  "gitHead": "$HEAD_SHA",
  "startedAtUtc": "$STARTED",
  "inputs": {
    "goldFile": "$GOLD",
    "goldSha256": "$GOLD_SHA",
    "goldNote": "labeled review queue v2 (human labels 2026-11-21); usable base is same/different rows with reviewer and date, unsure rows excluded by GoldVerification.usable",
    "queueMeta": "$META",
    "values": "$VALUES",
    "hadoopCandidates": "$CANDIDATES",
    "hadoopWorks": "$WORKS",
    "hadoopMentions": "$MENTIONS",
    "hadoopExactGroups": "$EXACT",
    "samplesDir": "$SAMPLES",
    "samplesDigest": "$SAMPLES_DIGEST",
    "pinnedInputsFile": "$EXP/inputs.sha256",
    "pinnedInputsFileSha256": "$PINS_SHA",
    "datasetSources": "crossref, dblp, openalex, orcid samples (datasets/dataset-manifest.yaml); Hadoop run identity crossref-dblp-openalex-orcid-e66777f4"
  },
  "parameters": {
    "evaluator": "scholarchain.er.eval.EvalRunner (unchanged)",
    "splitSeed": "fixed in the evaluator (Phase 5: 20261121); the value used is printed in evaluation-raw.txt",
    "split": "50/50 clustered by work group (fixed in the evaluator)",
    "thresholdSelection": "researcher accept/review chosen by the evaluator on the DEV part only; work thresholds not tuned",
    "configuredThresholds": "from $VALUES (not overridden)",
    "llmAdjudication": "disabled in config; the evaluator reports it NOT EVALUATED"
  },
  "code": {
    "experimentScript": "$EXP/run-er-eval.sh",
    "experimentScriptSha256": "$SCRIPT_SHA",
    "collector": "$EXP/collect-er-eval.sh",
    "collectorSha256": "$COLLECT_SHA"
  },
  "command": "sbt -batch -Dsbt.color=false -Dsbt.supershell=false -Dcoursier.mode=offline \"$SBT_TASK\"",
  "outputLocation": "$RUN_DIR"
}
EOF

# ---- run the evaluator -------------------------------------------------------------------------
printf '==> evaluator: %s\n' "$SBT_TASK"
RC=0
COURSIER_MODE=offline sbt -batch -Dsbt.color=false -Dsbt.supershell=false -Dcoursier.mode=offline \
  "$SBT_TASK" >"$RAW/evaluation-raw.txt" 2>"$RAW/evaluation-stderr.txt" </dev/null || RC=$?
printf '%s\n' "$RC" >"$RAW/exit-status.txt"

(cd "$RAW" && sha256sum -- evaluation-raw.txt evaluation-stderr.txt exit-status.txt input-check.txt provenance.json | sed 's/ \*/  /' >SHA256SUMS)
chmod a-w "$RAW"/* 2>/dev/null || true

if [ "$RC" -ne 0 ]; then
  die "the evaluator exited with status $RC; raw output kept in $RAW (no derived tables)"
fi

# ---- derived tables (separate, re-runnable script) ---------------------------------------------
bash experiments/phase16-er-gold/collect-er-eval.sh "$RUN_DIR"
printf '==> RESULT phase16-er-gold run %s: raw %s, derived %s/derived\n' "$RUN_ID" "$RAW" "$RUN_DIR"
