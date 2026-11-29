#!/usr/bin/env bash
# experiments/phase15-a-local-baseline/run-local-baseline.sh: Phase 15 Experiment A, LOCAL-MODE
# SUBSTITUTE. It is NOT the EMR baseline: everything runs on one Windows machine, Hadoop in
# LocalJobRunner mode and Spark in local[2] mode. It runs the UNCHANGED entry points, in order:
#   stage compile  sbt compile of the three modules (timed separately so later stages measure runs)
#   stage hadoop   scholarchain.hadoop.LocalPipeline (modules/hadoop Pipeline.scala), from the test
#                  classpath (`hadoop/Test/runMain`), because the Windows DiskChecker shim is
#                  test-only (docs/agent-runs/phase-04/human-gate.md disclosure 8). The human order
#                  named `hadoop/runMain`; on Windows that classpath lacks the shim.
#   stage er       scholarchain.er.run.LocalEr (modules/entity-resolution Run.scala). Spark Main
#                  needs --er <dir> (researcherCluster, workCluster, researcherDecision), so the
#                  existing entity-resolution driver is the bridge between the two named stages,
#                  with the same argument shape as Phase 6 (docs/agent-runs/phase-06).
#   stage spark    scholarchain.spark.Main --local (modules/spark Main.scala), forked, with the same
#                  sbt settings as experiments/phase16-graph-fixture/run-graph-fixture.sh.
# Nothing in modules/**, build files or scripts is changed; no threshold, weight or policy is
# passed. Fixed values passed: --code-version, a fixed nonce per stage, --partitions 4 for Spark
# (equal to its local default, made explicit).
#
# Run ONLY through the approved runner (docs/agents.md section 7):
#   scripts/experiment/run-experiment.sh local experiments/phase15-a-local-baseline/manifest.txt \
#     --approved-sha256 <sha256 of the manifest> --approval-ref docs/agent-runs/<phase>/human-gate.md
# The runner passes (manifest script_args): {{RUN_DIR}} {{RUN_ID}} {{CODE_VERSION}}
#
# Writes inside the fresh run directory only:
#   hadoop-out/, er-out/, spark-out/, checkpoints/   working outputs (not hashed; large)
#   raw/input-check.txt          sha256sum -c of inputs.sha256
#   raw/provenance.json          inputs, hashes, code version, parameters, commands, output location
#   raw/stages.tsv               stage<TAB>startUtc<TAB>startEpochMs<TAB>endEpochMs<TAB>exitStatus,
#                                one line per stage STARTED (a stage not started has no line)
#   raw/<stage>-stdout.txt, raw/<stage>-stderr.txt   each sbt process, byte for byte
#   raw/hadoop-RUN-<jobName>.json   copy of each Hadoop job's _RUN.json (project counters)
#   raw/er-output-counts.tsv     kind<TAB>files<TAB>ndjsonLines of each er-out kind directory
#   raw/spark-RUN.json           copy of the Spark run's _RUN.json (counters)
#   raw/exit-status.txt          0, or the exit status of the first failing stage
#   raw/SHA256SUMS               SHA-256 of every raw file above (the collector checks it)
#   derived/                     tables made by collect-local-baseline.sh (re-creatable)
# raw/ is made read-only. A failing stage stops the run; its raw logs and every earlier stage's
# raw files are kept and the collector still reports the partial run. Nothing is retried.
#
# GAPS, by construction (stated again in derived/summary.md): no MapReduce task, spill or shuffle
# counters (Pipeline.scala:108-111 keeps only the `scholarchain*` and `dataset.*` counter groups),
# no Spark stage, task or shuffle metrics (LocalCompat.scala:60 sets spark.ui.enabled=false and no
# event log is written), and no per-MapReduce-job wall time (the five jobs run inside one sbt
# process). Stage wall times include sbt and JVM start-up.
#
# No live calls: local only, Coursier offline, no AWS (the runner removes credentials), no
# embedding or LLM call (match.adjudication.enabled is false in the ER values file).
set -euo pipefail
export LC_ALL=C
export MSYS_NO_PATHCONV=1

die() {
  printf '==> FAIL %s\n' "$*" >&2
  exit 1
}

[ $# -eq 3 ] || die "usage: run-local-baseline.sh <run dir> <run id> <code version> (called by run-experiment.sh)"
RUN_DIR="$1"
RUN_ID="$2"
CODE_VERSION="$3"
[ "${SCHOLARCHAIN_RUN_DIR:-}" = "$RUN_DIR" ] && [ "${SCHOLARCHAIN_RUN_ID:-}" = "$RUN_ID" ] &&
  [ "${SCHOLARCHAIN_CODE_VERSION:-}" = "$CODE_VERSION" ] ||
  die "not started by scripts/experiment/run-experiment.sh (SCHOLARCHAIN_RUN_* do not match the arguments)"
[ -d "$RUN_DIR" ] || die "run directory $RUN_DIR does not exist"

EXP=experiments/phase15-a-local-baseline
PINS=$EXP/inputs.sha256
DMANIFEST=datasets/dataset-manifest.yaml
HCONF=modules/hadoop/src/test/resources/hadoop-local-values.PROVISIONAL.json
ERVALUES=modules/entity-resolution/config/er-values.PROVISIONAL.json
SCONF=modules/spark/config/spark-values.PROVISIONAL.json
SAMPLES=datasets/samples
HADOOP_NONCE=aaaaaaaa-1111-4222-8333-444444444444
SPARK_NONCE=bbbbbbbb-1111-4222-8333-444444444444
RAW="$RUN_DIR/raw"
HOUT="$RUN_DIR/hadoop-out"
EROUT="$RUN_DIR/er-out"
SOUT="$RUN_DIR/spark-out"
CKPT="$RUN_DIR/checkpoints"
for d in "$RAW" "$HOUT" "$EROUT" "$SOUT" "$CKPT"; do [ ! -e "$d" ] || die "$d already exists; run outputs are never overwritten"; done
mkdir "$RAW" "$HOUT" "$CKPT"

RC=0
finish() {
  printf '%s\n' "$RC" >"$RAW/exit-status.txt"
  (cd "$RAW" && find . -maxdepth 1 -type f ! -name SHA256SUMS -printf '%f\n' | sort | xargs sha256sum -- | sed 's/ \*/  /' >SHA256SUMS)
  chmod a-w "$RAW"/* 2>/dev/null || true
}

# ---- inputs: pinned hashes ---------------------------------------------------------------------
if grep -v '^#' "$PINS" | sha256sum -c --strict >"$RAW/input-check.txt" 2>&1; then
  printf 'RESULT all pinned inputs match\n' >>"$RAW/input-check.txt"
else
  printf 'RESULT pinned inputs DO NOT match; nothing was run\n' >>"$RAW/input-check.txt"
  RC=1
  finish
  die "pinned inputs do not match (see $RAW/input-check.txt)"
fi
# LocalEr hashes every file under datasets/samples (Run.scala line 169), so the directory must hold
# exactly the pinned files: an extra, unpinned file would change the ER input identity.
CHK="$(mktemp -d)"
grep -v '^#' "$PINS" | awk -v pre="$SAMPLES/" 'index($2, pre) == 1 { print $2 }' | sort >"$CHK/pinned"
find "$SAMPLES" -type f | sort >"$CHK/present"
if cmp -s "$CHK/pinned" "$CHK/present"; then
  printf 'RESULT %s holds exactly the pinned files\n' "$SAMPLES" >>"$RAW/input-check.txt"
  rm -rf "$CHK"
else
  {
    printf 'RESULT %s does not hold exactly the pinned files; nothing was run\n' "$SAMPLES"
    comm -3 "$CHK/pinned" "$CHK/present" | sed 's/^/  pinned-only|present-only: /'
  } >>"$RAW/input-check.txt"
  rm -rf "$CHK"
  RC=1
  finish
  die "$SAMPLES differs from the pinned file set (see $RAW/input-check.txt)"
fi

# jvm_path <path>: absolute path in the form the Windows JVM reads (C:/Users/...) when cygpath is
# available; otherwise the absolute POSIX path. Refuses whitespace (sbt splits commands on blanks).
jvm_path() {
  local p="$1" out
  case "$p" in /*) ;; *) p="$(pwd -P)/$p" ;; esac
  if command -v cygpath >/dev/null 2>&1; then out="$(cygpath -m -- "$p")"; else out="$p"; fi
  [[ "$out" =~ [[:space:]] ]] && die "path '$out' contains whitespace; sbt would split it"
  printf '%s' "$out"
}
# corpus_list <dataset>: comma-separated JVM paths of the datasets/samples/<dataset>/ files of
# corpus.list (pinned in inputs.sha256, so each listed file was hash-checked above).
corpus_list() {
  local f out=""
  while IFS= read -r f; do
    grep -q -F -x -- "$f" <(grep -v '^#' "$PINS" | awk '{ print $2 }') || die "corpus.list names $f, which inputs.sha256 does not pin"
    out="${out:+$out,}$(jvm_path "$f")"
  done < <(grep -v '^#' "$EXP/corpus.list" | sed 's/\r$//' | awk -v pre="$SAMPLES/$1/" 'index($0, pre) == 1' | sort)
  [ -n "$out" ] || die "no pinned sample files for dataset $1"
  printf '%s' "$out"
}
DBLP_L="$(corpus_list dblp)"
OPENALEX_L="$(corpus_list openalex)"
CROSSREF_L="$(corpus_list crossref)"
ORCID_L="$(corpus_list orcid)"
HOUT_J="$(jvm_path "$HOUT")"
EROUT_J="$(jvm_path "$EROUT")"
SOUT_J="$(jvm_path "$SOUT")"
CKPT_J="$(jvm_path "$CKPT")"

SBT=(sbt -batch -Dsbt.color=false -Dsbt.supershell=false -Dcoursier.mode=offline)
SPARK_SET=('set sparkAnalytics / Test / run / fork := true'
  'set sparkAnalytics / Test / run / javaOptions ++= Seq("--add-opens=java.base/java.lang=ALL-UNNAMED", "--add-opens=java.base/java.nio=ALL-UNNAMED", "--add-opens=java.base/java.util=ALL-UNNAMED", "--add-opens=java.base/sun.nio.ch=ALL-UNNAMED")')
COMPILE_TASKS=(hadoop/Test/compile entityResolution/compile sparkAnalytics/Test/compile)
HADOOP_TASK="hadoop/Test/runMain scholarchain.hadoop.LocalPipeline --manifest $(jvm_path "$DMANIFEST") --config $(jvm_path "$HCONF") --output-root $HOUT_J --code-version $CODE_VERSION --nonce $HADOOP_NONCE --dblp $DBLP_L --openalex $OPENALEX_L --crossref $CROSSREF_L --orcid $ORCID_L"

STARTED="$(date -u +%Y-%m-%dT%H:%M:%SZ)"
cat >"$RAW/provenance.json" <<EOF
{
  "recordType": "scholarchain-experiment-provenance",
  "experimentGroup": "phase15-a-local-baseline",
  "substituteFor": "Phase 15 Experiment A (EMR baseline); this is a LOCAL-MODE substitute, not EMR",
  "runId": "$RUN_ID",
  "codeVersion": "$CODE_VERSION",
  "gitHead": "$(git rev-parse HEAD)",
  "startedAtUtc": "$STARTED",
  "inputs": {
    "pinnedInputsFile": "$PINS",
    "pinnedInputsFileSha256": "$(sha256sum "$PINS" | cut -d' ' -f1)",
    "corpus": "50 committed sample files under $SAMPLES (crossref 20, dblp 2, openalex 27, orcid 1 SYNTHETIC), listed in $EXP/corpus.list; all 105 files of $SAMPLES hashed in $PINS (LocalEr hashes the whole directory)",
    "datasetManifest": "$DMANIFEST",
    "hadoopValues": "$HCONF",
    "erValues": "$ERVALUES",
    "sparkValues": "$SCONF"
  },
  "parameters": {
    "hadoopMode": "LocalJobRunner (LocalPipeline forces mapreduce.framework.name=local)",
    "hadoopNonce": "$HADOOP_NONCE",
    "erDriver": "scholarchain.er.run.LocalEr (unchanged; no --author-paper, as in Phase 6)",
    "sparkMode": "local[2] (Main --local)",
    "sparkPartitions": 4,
    "sparkNonce": "$SPARK_NONCE",
    "thresholdsAndWeights": "from the pinned values files, not overridden"
  },
  "code": {
    "experimentScript": "$EXP/run-local-baseline.sh",
    "experimentScriptSha256": "$(sha256sum "$EXP/run-local-baseline.sh" | cut -d' ' -f1)",
    "collector": "$EXP/collect-local-baseline.sh",
    "collectorSha256": "$(sha256sum "$EXP/collect-local-baseline.sh" | cut -d' ' -f1)"
  },
  "commands": {
    "compile": "${SBT[*]} ${COMPILE_TASKS[*]}",
    "hadoop": "${SBT[*]} \"$HADOOP_TASK\"",
    "er": "computed after the hadoop stage from its _RUN.json files; recorded in raw/er-stdout.txt by sbt's [info] running line",
    "spark": "computed after the er stage; recorded in raw/spark-stdout.txt by sbt's [info] running (fork) line"
  },
  "outputLocation": "$RUN_DIR"
}
EOF

# run_sbt: MSYS_NO_PATHCONV alone is exported above; MSYS2_ARG_CONV_EXCL=* is added for the sbt call only.
run_sbt() { MSYS_NO_PATHCONV=1 MSYS2_ARG_CONV_EXCL='*' "${SBT[@]}" "$@"; }
now_ms() { date +%s%3N; }
# stage <name> <sbt args...>: runs one sbt process, appends its line to raw/stages.tsv.
stage() {
  local name="$1" rc=0 t0 t1 u0
  shift
  u0="$(date -u +%Y-%m-%dT%H:%M:%SZ)"
  t0="$(now_ms)"
  printf '==> stage %s\n' "$name"
  run_sbt "$@" >"$RAW/$name-stdout.txt" 2>"$RAW/$name-stderr.txt" </dev/null || rc=$?
  t1="$(now_ms)"
  printf '%s\t%s\t%s\t%s\t%s\n' "$name" "$u0" "$t0" "$t1" "$rc" >>"$RAW/stages.tsv"
  return "$rc"
}
fail_stage() { # fail_stage <rc> <message>
  RC="$1"
  [ "$RC" -ne 0 ] || RC=1
  finish
  die "$2; raw logs kept in $RAW"
}

# ---- stage compile -----------------------------------------------------------------------------
stage compile "${COMPILE_TASKS[@]}" || fail_stage $? "compile stage failed"

# ---- stage hadoop ------------------------------------------------------------------------------
# The _RUN.json of every job that finished is copied even when a later job failed, so a partial
# run still reports the counters it has.
HRC=0
stage hadoop "$HADOOP_TASK" || HRC=$?
declare -A JOBDIR=()
while IFS= read -r f; do
  job="$(grep -o '"jobName":"[^"]*"' "$f" | head -1 | sed 's/^"jobName":"//; s/"$//')"
  [[ "$job" =~ ^[a-z][a-z-]*$ ]] || fail_stage 1 "cannot read jobName from $f"
  [ -z "${JOBDIR[$job]:-}" ] || fail_stage 1 "two _RUN.json files for job $job"
  JOBDIR[$job]="$(dirname "$f")"
  cp -- "$f" "$RAW/hadoop-RUN-$job.json"
done < <(find "$HOUT" -name _RUN.json -type f | sort)
[ "$HRC" -eq 0 ] || fail_stage "$HRC" "hadoop stage failed"
# Pipeline.scala lines 145-163: jobs 1-4 always run; candidate-consolidation runs only when
# blocking produced candidates. It is still required here, because LocalEr reads its
# matchCandidate output: a run without it stops before the er stage, with this reason.
for j in ingest-normalize exact-identifiers teams-and-pairs blocking-candidates; do
  [ -n "${JOBDIR[$j]:-}" ] || fail_stage 1 "hadoop job $j wrote no _RUN.json although the driver exited 0"
done
[ -n "${JOBDIR[candidate-consolidation]:-}" ] ||
  fail_stage 1 "hadoop produced no candidates, so candidate-consolidation did not run (Pipeline.scala lines 154-162) and LocalEr has no matchCandidate input"
ING="${JOBDIR[ingest-normalize]}"
EXI="${JOBDIR[exact-identifiers]}"
TEA="${JOBDIR[teams-and-pairs]}"
CON="${JOBDIR[candidate-consolidation]}"

# ---- stage er ----------------------------------------------------------------------------------
ER_TASK="entityResolution/runMain scholarchain.er.run.LocalEr --candidates $(jvm_path "$CON/matchCandidate") --works $(jvm_path "$ING/work") --mentions $(jvm_path "$ING/mention") --exact-groups $(jvm_path "$EXI/exactIdGroup") --values $(jvm_path "$ERVALUES") --samples $(jvm_path "$SAMPLES") --out $EROUT_J --code-version $CODE_VERSION"
stage er "$ER_TASK" || fail_stage $? "er stage failed"
{
  for k in researcherDecision workDecision researcherCluster workCluster; do
    if [ -d "$EROUT/$k" ]; then
      n_files="$(find "$EROUT/$k" -type f -name '*.gz' | wc -l | tr -d ' ')"
      n_lines="$(find "$EROUT/$k" -type f -name '*.gz' -print0 | sort -z | xargs -0 -r gzip -dc | wc -l | tr -d ' ')"
      printf '%s\t%s\t%s\n' "$k" "$n_files" "$n_lines"
    else
      printf '%s\tMISSING\tMISSING\n' "$k"
    fi
  done
} >"$RAW/er-output-counts.tsv"

# ---- stage spark -------------------------------------------------------------------------------
SPARK_TASK="sparkAnalytics/Test/runMain scholarchain.spark.Main --local --teams $(jvm_path "$TEA") --ingest $(jvm_path "$ING") --er $EROUT_J --out $SOUT_J --checkpoint-dir $CKPT_J --code-version $CODE_VERSION --nonce $SPARK_NONCE --partitions 4 --config-file $(jvm_path "$SCONF")"
stage spark "${SPARK_SET[@]}" "$SPARK_TASK" || fail_stage $? "spark stage failed"
mapfile -t REPORTS < <(find "$SOUT" -name _RUN.json -type f 2>/dev/null | sort)
[ "${#REPORTS[@]}" -eq 1 ] || fail_stage 1 "spark stage did not write exactly one _RUN.json (found ${#REPORTS[@]})"
cp -- "${REPORTS[0]}" "$RAW/spark-RUN.json"
finish

# ---- derived tables (separate, re-runnable script) ---------------------------------------------
bash "$EXP/collect-local-baseline.sh" "$RUN_DIR"
printf '==> RESULT phase15-a-local-baseline run %s: raw %s, derived %s/derived\n' "$RUN_ID" "$RAW" "$RUN_DIR"
