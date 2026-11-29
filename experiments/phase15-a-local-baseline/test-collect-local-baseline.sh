#!/usr/bin/env bash
# experiments/phase15-a-local-baseline/test-collect-local-baseline.sh: offline self-test of
# collect-local-baseline.sh. It runs no pipeline, no sbt, no network and no AWS. It builds
# throwaway run directories in a fresh mktemp directory (outside the repository) holding SYNTHETIC
# raw files in the captured shapes (Hadoop and Spark _RUN.json counter objects, `[info] TABLE`
# lines and `[success] Total time` lines as in docs/agent-runs/phase-07/f-b-rerun/logs/real-run-fb-3.log,
# LocalEr summary lines as printed by Run.scala), runs the collector on them, and checks:
#   1. a complete run gives exit 0, four OK stages with wall times from stages.tsv, the ingest
#      table, output counts, reject rows, the NOT-EMR statement and both measurement gaps;
#   2. a second collection into the same directory is byte-identical;
#   3. a raw file that no longer matches raw/SHA256SUMS is refused (exit 1, no tables);
#   4. a partial run (spark stage exit 1, no spark _RUN.json) is collected as FAILED, with spark
#      FAILED, earlier counts kept;
#   5. a run that failed before any stage (no stages.tsv, exit 1) is collected, all stages NOT_RUN;
#   6. exit status 0 without Spark TABLE lines is refused (exit 1, no tables);
#   7. exit status 0 without raw/stages.tsv is refused (exit 1);
#   8. a raw file that SHA256SUMS does not list is refused; 9. a duplicate SHA256SUMS line is
#      refused; 10-13. exit status 0 without spark-RUN.json, without a Hadoop job _RUN.json, with
#      only 3 stage rows, or with a stage row of exit 1 is refused (never reported COMPLETE).
# The numbers are synthetic test values, not results. Everything is deleted on exit.
# Usage (from the repository root): bash experiments/phase15-a-local-baseline/test-collect-local-baseline.sh
set -euo pipefail
export LC_ALL=C

COLLECT=experiments/phase15-a-local-baseline/collect-local-baseline.sh
[ -f "$COLLECT" ] || {
  printf '==> FAIL run from the repository root (%s missing)\n' "$COLLECT" >&2
  exit 2
}
T="$(mktemp -d)"
trap 'rm -rf "$T"' EXIT
FAILS=0
CHECKS=0
pass() {
  CHECKS=$((CHECKS + 1))
  printf 'PASS %s\n' "$*"
}
fail() {
  CHECKS=$((CHECKS + 1))
  printf 'FAIL %s\n' "$*"
  FAILS=$((FAILS + 1))
}
has() { grep -q -F -- "$2" "$1" 2>/dev/null; }
seal() { (cd "$1/raw" && find . -maxdepth 1 -type f ! -name SHA256SUMS -printf '%f\n' | sort | xargs sha256sum -- | sed 's/ \*/  /' >SHA256SUMS); }
cnt() { printf '{"group":"%s","name":"%s","value":%s}' "$1" "$2" "$3"; }
hrun() { # hrun <file> <job> <counter objects...>
  local f="$1" job="$2" body
  shift 2
  body="$(
    IFS=,
    printf '%s' "$*"
  )"
  printf '{"schemaVersion":1,"manifest":{"schemaVersion":1,"runId":"run:00","runNonce":"aaaaaaaa-1111-4222-8333-444444444444","jobName":"%s","provenance":{"schemaVersion":1}},"counters":[%s],"inputs":["C:/x/a.json"],"outputs":["C:/x/out"]}\n' "$job" "$body" >"$f"
}
mkcomplete() { # mkcomplete <dir>: a complete synthetic run
  local R="$1/raw"
  mkdir -p "$R"
  printf 'x: OK\nRESULT all pinned inputs match\n' >"$R/input-check.txt"
  printf '{"recordType":"scholarchain-experiment-provenance"}\n' >"$R/provenance.json"
  printf 'compile\t2026-11-28T10:00:00Z\t1000\t4500\t0\nhadoop\t2026-11-28T10:00:04Z\t5000\t65000\t0\ner\t2026-11-28T10:01:05Z\t66000\t96000\t0\nspark\t2026-11-28T10:01:36Z\t97000\t497000\t0\n' >"$R/stages.tsv"
  printf '[info] welcome to sbt 1.13.1\n[success] Total time: 2 s, completed Nov 28, 2026\n[success] Total time: 1 s, completed Nov 28, 2026\n' >"$R/compile-stdout.txt"
  printf '[info] JOB ingest-normalize run:00\n[success] Total time: 55 s (0:00:55.0), completed Nov 28, 2026\n' >"$R/hadoop-stdout.txt"
  printf 'researcher pairs: 17669\n    accepted / rule = 10\nwork pairs: 300\nclusters: researcher 1015 (300 with >1 member), work 223 (90 with >1 member)\n[success] Total time: 25 s, completed Nov 28, 2026\n' >"$R/er-stdout.txt"
  printf '[info] run run:11 written to C:/x\n[info] TABLE nodes_researcher rows=1015 partitions=4 files=4\n[info] TABLE rejects rows=0 partitions=0 files=0\n[success] Total time: 395 s (0:06:35.0), completed Nov 28, 2026\n' >"$R/spark-stdout.txt"
  : >"$R/compile-stderr.txt"
  : >"$R/hadoop-stderr.txt"
  : >"$R/er-stderr.txt"
  : >"$R/spark-stderr.txt"
  hrun "$R/hadoop-RUN-ingest-normalize.json" ingest-normalize "$(cnt dataset.crossref accepted 213)" "$(cnt dataset.crossref input 215)" "$(cnt dataset.crossref rejected 2)" "$(cnt scholarchain accepted 640)" "$(cnt scholarchain input 642)" "$(cnt scholarchain rejected 2)"
  hrun "$R/hadoop-RUN-exact-identifiers.json" exact-identifiers "$(cnt scholarchain conflict 0)"
  hrun "$R/hadoop-RUN-teams-and-pairs.json" teams-and-pairs "$(cnt scholarchain emitted_pair 6904)"
  hrun "$R/hadoop-RUN-blocking-candidates.json" blocking-candidates "$(cnt scholarchain emitted_candidate 22072)"
  hrun "$R/hadoop-RUN-candidate-consolidation.json" candidate-consolidation "$(cnt scholarchain merged_candidate 20605)"
  printf 'researcherDecision\t1\t17669\nworkDecision\t1\t300\nresearcherCluster\t1\t1015\nworkCluster\t1\t223\n' >"$R/er-output-counts.tsv"
  hrun "$R/spark-RUN.json" spark-collaboration-analysis "$(cnt scholarchain.spark authored.edges.rejected 0)" "$(cnt scholarchain.spark violation.input.pair.invalidId 0)"
  printf '0\n' >"$R/exit-status.txt"
  seal "$1"
}
run_c() { # run_c <dir> <out file>; echoes exit status
  local rc=0
  bash "$COLLECT" "$1" >"$2" 2>&1 || rc=$?
  printf '%s' "$rc"
}

printf '==> collector %s sha256 %s\n' "$COLLECT" "$(sha256sum "$COLLECT" | cut -d' ' -f1)"

# 1. complete run
mkcomplete "$T/ok"
RC="$(run_c "$T/ok" "$T/ok.out")"
[ "$RC" = 0 ] && pass "1 collector exit 0 on a complete synthetic run" || fail "1 exit $RC: $(cat "$T/ok.out")"
D="$T/ok/derived"
has "$D/stages.csv" 'compile,OK,0,2026-11-28T10:00:00Z,3500,2+1,raw/compile-stdout.txt' && pass "1 compile wall 3500 ms, two sbt Total times" || fail "1 compile stage row"
has "$D/stages.csv" 'spark,OK,0,2026-11-28T10:01:36Z,400000,395,raw/spark-stdout.txt' && pass "1 spark wall 400000 ms, sbt 395 s" || fail "1 spark stage row"
has "$D/summary.md" '| dataset.crossref | 215 | 213 | 2 |' && pass "1 ingest row dataset.crossref 215/213/2" || fail "1 ingest row"
has "$D/counters.csv" 'spark,TABLE,table,nodes_researcher.rows,1015,raw/spark-stdout.txt' && pass "1 Spark TABLE row count copied" || fail "1 Spark TABLE row"
has "$D/counters.csv" 'er,LocalEr,stdout,workMultiClusters,90,raw/er-stdout.txt' && pass "1 LocalEr cluster line parsed" || fail "1 LocalEr cluster line"
has "$D/counters.csv" 'er,LocalEr,output,researcherCluster.ndjsonLines,1015,raw/er-output-counts.tsv' && pass "1 ER output line count copied" || fail "1 ER output count"
has "$D/counters.csv" 'hadoop,candidate-consolidation,scholarchain,merged_candidate,20605,raw/hadoop-RUN-candidate-consolidation.json' && pass "1 Hadoop job counter copied with raw file" || fail "1 Hadoop counter"
has "$D/summary.md" '| hadoop | ingest-normalize | scholarchain | rejected | 2 |' && has "$D/summary.md" '| spark | spark-collaboration-analysis | scholarchain.spark | authored.edges.rejected | 0 |' && pass "1 reject rows listed, zero included" || fail "1 reject rows"
has "$D/summary.md" '**THIS IS NOT THE EMR BASELINE.**' && pass "1 NOT-EMR statement" || fail "1 NOT-EMR statement"
has "$D/summary.md" 'Pipeline.scala` lines 108-111' && has "$D/summary.md" 'LocalCompat.scala` line 60' && pass "1 both measurement gaps cited" || fail "1 gaps"
has "$D/summary.md" 'Run state: COMPLETE' && pass "1 run state COMPLETE" || fail "1 run state"

# 2. determinism / no overwrite
RC="$(run_c "$T/ok" "$T/ok2.out")"
[ "$RC" = 0 ] && grep -q 'byte-identical' "$T/ok2.out" && pass "2 second collection byte-identical" || fail "2 second collection: $(cat "$T/ok2.out")"

# 3. tampered raw file
mkcomplete "$T/mod"
printf 'tampered\n' >>"$T/mod/raw/spark-stdout.txt"
RC="$(run_c "$T/mod" "$T/mod.out")"
[ "$RC" = 1 ] && [ ! -e "$T/mod/derived" ] && pass "3 raw file not matching SHA256SUMS refused (exit 1)" || fail "3 expected exit 1, got $RC"

# 4. partial run: spark failed
mkcomplete "$T/part"
rm -f "$T/part/raw/spark-RUN.json"
printf '[error] Exception in thread "main" java.lang.RuntimeException: synthetic\n[error] Total time: 30 s, completed Nov 28, 2026\n' >"$T/part/raw/spark-stdout.txt"
sed -i 's/\t497000\t0$/\t127000\t1/' "$T/part/raw/stages.tsv"
printf '1\n' >"$T/part/raw/exit-status.txt"
seal "$T/part"
RC="$(run_c "$T/part" "$T/part.out")"
[ "$RC" = 0 ] && has "$T/part/derived/stages.csv" 'spark,FAILED,1,2026-11-28T10:01:36Z,30000,30,raw/spark-stdout.txt' && pass "4 partial run collected, spark FAILED" || fail "4 partial: exit $RC $(cat "$T/part.out")"
has "$T/part/derived/summary.md" 'Run state: **FAILED** (raw/exit-status.txt is 1). Failing step: spark.' && has "$T/part/derived/counters.csv" 'hadoop,ingest-normalize,dataset.crossref,input,215' && pass "4 FAILED stated, earlier counts kept" || fail "4 FAILED statement or kept counts"

# 5. failed before any stage
mkdir -p "$T/early/raw"
printf 'RESULT pinned inputs DO NOT match; nothing was run\n' >"$T/early/raw/input-check.txt"
printf '1\n' >"$T/early/raw/exit-status.txt"
seal "$T/early"
RC="$(run_c "$T/early" "$T/early.out")"
[ "$RC" = 0 ] && [ "$(grep -c ',NOT_RUN,' "$T/early/derived/stages.csv")" = 4 ] && has "$T/early/derived/summary.md" 'Failing step: inputs (see raw/input-check.txt).' && pass "5 input failure collected, 4 stages NOT_RUN" || fail "5 early failure: exit $RC $(cat "$T/early.out")"

# 6. exit 0 but no TABLE lines
mkcomplete "$T/notab"
sed -i '/TABLE/d' "$T/notab/raw/spark-stdout.txt"
seal "$T/notab"
RC="$(run_c "$T/notab" "$T/notab.out")"
[ "$RC" = 1 ] && [ ! -e "$T/notab/derived" ] && grep -q 'no Spark TABLE lines' "$T/notab.out" && pass "6 exit 0 without TABLE lines refused" || fail "6 expected exit 1, got $RC"

# 7. exit 0 but no stages.tsv
mkcomplete "$T/nost"
rm -f "$T/nost/raw/stages.tsv"
seal "$T/nost"
RC="$(run_c "$T/nost" "$T/nost.out")"
[ "$RC" = 1 ] && [ ! -e "$T/nost/derived" ] && pass "7 exit 0 without stages.tsv refused" || fail "7 expected exit 1, got $RC"

# 8. a file in raw/ that SHA256SUMS does not list
mkcomplete "$T/unl"
printf 'extra\n' >"$T/unl/raw/extra.txt"
RC="$(run_c "$T/unl" "$T/unl.out")"
[ "$RC" = 1 ] && [ ! -e "$T/unl/derived" ] && grep -q 'unlisted: extra.txt' "$T/unl.out" && pass "8 unlisted raw file refused" || fail "8 expected exit 1, got $RC: $(cat "$T/unl.out")"

# 9. a duplicate SHA256SUMS line
mkcomplete "$T/dup"
head -1 "$T/dup/raw/SHA256SUMS" >>"$T/dup/raw/SHA256SUMS"
RC="$(run_c "$T/dup" "$T/dup.out")"
[ "$RC" = 1 ] && [ ! -e "$T/dup/derived" ] && grep -q 'duplicate' "$T/dup.out" && pass "9 duplicate SHA256SUMS line refused" || fail "9 expected exit 1, got $RC: $(cat "$T/dup.out")"

# 10. exit 0 but spark-RUN.json missing
mkcomplete "$T/nosr"
rm -f "$T/nosr/raw/spark-RUN.json"
seal "$T/nosr"
RC="$(run_c "$T/nosr" "$T/nosr.out")"
[ "$RC" = 1 ] && [ ! -e "$T/nosr/derived" ] && grep -q 'raw/spark-RUN.json is missing' "$T/nosr.out" && pass "10 exit 0 without spark-RUN.json refused" || fail "10 expected exit 1, got $RC: $(cat "$T/nosr.out")"

# 11. exit 0 but a hadoop job _RUN.json missing
mkcomplete "$T/nobc"
rm -f "$T/nobc/raw/hadoop-RUN-blocking-candidates.json"
seal "$T/nobc"
RC="$(run_c "$T/nobc" "$T/nobc.out")"
[ "$RC" = 1 ] && [ ! -e "$T/nobc/derived" ] && pass "11 exit 0 without the blocking-candidates _RUN.json refused" || fail "11 expected exit 1, got $RC"

# 12. exit 0 but only 3 stage rows
mkcomplete "$T/st3"
sed -i '/^spark\t/d' "$T/st3/raw/stages.tsv"
seal "$T/st3"
RC="$(run_c "$T/st3" "$T/st3.out")"
[ "$RC" = 1 ] && [ ! -e "$T/st3/derived" ] && grep -q 'exactly one exit-0 row' "$T/st3.out" && pass "12 exit 0 with 3 stage rows refused" || fail "12 expected exit 1, got $RC: $(cat "$T/st3.out")"

# 13. exit 0 but a stage row with exit 1
mkcomplete "$T/st1"
sed -i 's/\t497000\t0$/\t497000\t1/' "$T/st1/raw/stages.tsv"
seal "$T/st1"
RC="$(run_c "$T/st1" "$T/st1.out")"
[ "$RC" = 1 ] && [ ! -e "$T/st1/derived" ] && pass "13 exit 0 with a failed stage row refused" || fail "13 expected exit 1, got $RC"

if [ "$FAILS" -eq 0 ]; then
  printf '==> RESULT collector self-test PASS (%s checks)\n' "$CHECKS"
else
  printf '==> RESULT collector self-test FAIL (%s of %s checks failing)\n' "$FAILS" "$CHECKS"
  exit 1
fi
