#!/usr/bin/env bash
# experiments/phase15-a-local-baseline/collect-local-baseline.sh: derive the tables of one Exp A
# local-baseline run from its raw files. Reads only <run dir>/raw/; never changes it.
#
# Usage: bash experiments/phase15-a-local-baseline/collect-local-baseline.sh <run dir> [--out <dir>]
#   <run dir>   a run directory written by run-local-baseline.sh (it must hold raw/SHA256SUMS)
#   --out <dir> where to write the tables (default <run dir>/derived). If the directory already
#               holds tables, the new ones must be byte-identical or the script fails (exit 1);
#               existing tables are never overwritten.
#
# Output:
#   stages.csv    one row per stage in fixed order (compile, hadoop, er, spark): status OK, FAILED
#                 or NOT_RUN, exit status, start time, wall time in ms (endEpochMs - startEpochMs of
#                 raw/stages.tsv; includes sbt and JVM start-up), and sbt's own "Total time" values
#                 as printed (one per sbt command, joined with +).
#   counters.csv  every record count the run produced, copied as printed: the project counters of
#                 each Hadoop job (raw/hadoop-RUN-<job>.json), the entity-resolution output line
#                 counts (raw/er-output-counts.tsv) and summary lines (raw/er-stdout.txt), the Spark
#                 counters (raw/spark-RUN.json) and TABLE row counts (raw/spark-stdout.txt). Each row
#                 names its raw file.
#   summary.md    the stage table, the per-dataset ingest counts, the reject/violation/failure
#                 counters (zero values included), the failed or partial state, and the caveats and
#                 measurement gaps (local substitute, not EMR; no task or shuffle counters).
# A failed or partial run is collected as it is: stages after the failing one are NOT_RUN, counts
# exist only for the stages that wrote them, and summary.md says FAILED. Nothing is dropped.
# Determinism: LC_ALL=C, no clock reads, no absolute paths, fixed order. Running it twice on the
# same raw files gives byte-identical tables.
set -euo pipefail
export LC_ALL=C

die() {
  printf '==> FAIL %s\n' "$*" >&2
  exit 1
}

[ $# -ge 1 ] || die "usage: collect-local-baseline.sh <run dir> [--out <dir>]"
RUN_DIR="${1%/}"
shift
OUT="$RUN_DIR/derived"
while [ $# -gt 0 ]; do
  case "$1" in
    --out)
      [ $# -ge 2 ] || die "--out needs a value"
      OUT="${2%/}"
      shift 2
      ;;
    *) die "unknown argument: $1" ;;
  esac
done
RAW="$RUN_DIR/raw"
[ -f "$RAW/SHA256SUMS" ] || die "$RAW/SHA256SUMS is missing (not a run directory of run-local-baseline.sh)"
(cd "$RAW" && sha256sum -c --strict --quiet SHA256SUMS) || die "raw files differ from $RAW/SHA256SUMS; refusing to derive tables from modified raw output"
# Coverage (code-reviewer MAJOR, as in experiments/phase16-graph-fixture/compare-graph.sh lines
# 80-92): sha256sum -c checks only the files it lists. Every entry of raw/ other than SHA256SUMS
# must be a regular file listed exactly once, and every listed name must be a plain file name.
COV="$(mktemp -d)"
awk '{ sub(/\r$/, "") } $0 == "" { next }
  !/^[0-9a-f]{64}  [A-Za-z0-9._-]+$/ { bad++; next }
  { n = substr($0, 67); if (n in seen || n == "SHA256SUMS") bad++; seen[n] = 1; print n }
  END { exit (bad ? 1 : 0) }' "$RAW/SHA256SUMS" >"$COV/listed.txt" ||
  { rm -rf "$COV"; die "$RAW/SHA256SUMS has malformed, duplicate or path-like lines"; }
sort -o "$COV/listed.txt" "$COV/listed.txt"
(cd "$RAW" && find . -mindepth 1 -maxdepth 1 ! -name SHA256SUMS -printf '%f\n') | sort >"$COV/present.txt"
(cd "$RAW" && find . -mindepth 1 -maxdepth 1 ! -name SHA256SUMS ! -type f -printf '%f\n') >"$COV/nonfile.txt"
[ ! -s "$COV/nonfile.txt" ] || { rm -rf "$COV"; die "$RAW holds entries that are not regular files"; }
if ! cmp -s "$COV/listed.txt" "$COV/present.txt"; then
  UNL="$(comm -13 "$COV/listed.txt" "$COV/present.txt" | tr '\n' ' ')"
  rm -rf "$COV"
  die "$RAW/SHA256SUMS does not list exactly the files in $RAW (unlisted: $UNL); refusing to derive tables from unhashed raw output"
fi
rm -rf "$COV"
[ -f "$RAW/exit-status.txt" ] || die "$RAW/exit-status.txt is missing"
RUN_RC="$(tr -d '\r\n' <"$RAW/exit-status.txt")"
[[ "$RUN_RC" =~ ^[0-9]+$ ]] || die "exit-status.txt does not hold a number"
if [ ! -f "$RAW/stages.tsv" ]; then
  [ "$RUN_RC" != "0" ] || die "raw/stages.tsv is missing although exit-status.txt is 0"
fi
# A run recorded as exit 0 must be complete: every raw file a complete run writes, exactly one
# stages.tsv row per stage, every stage exit 0 (code-reviewer MAJOR: never print COMPLETE for a
# run that is not). A nonzero run is collected as FAILED or partial instead.
if [ "$RUN_RC" = "0" ]; then
  for f in input-check.txt provenance.json stages.tsv er-output-counts.tsv spark-RUN.json \
    hadoop-RUN-ingest-normalize.json hadoop-RUN-exact-identifiers.json hadoop-RUN-teams-and-pairs.json \
    hadoop-RUN-blocking-candidates.json hadoop-RUN-candidate-consolidation.json \
    compile-stdout.txt hadoop-stdout.txt er-stdout.txt spark-stdout.txt; do
    [ -f "$RAW/$f" ] || die "exit-status.txt is 0 but raw/$f is missing; refusing to report an incomplete run as COMPLETE"
  done
  awk -F'\t' '{ sub(/\r$/, "") } $0 == "" { next } { n++; if ($5 != "0") bad++; seen[$1]++ }
    END { if (n != 4 || seen["compile"] != 1 || seen["hadoop"] != 1 || seen["er"] != 1 || seen["spark"] != 1 || bad) exit 1 }' "$RAW/stages.tsv" ||
    die "exit-status.txt is 0 but raw/stages.tsv does not hold exactly one exit-0 row for each of compile, hadoop, er, spark"
fi

TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
STAGES=(compile hadoop er spark)
HJOBS=(ingest-normalize exact-identifiers teams-and-pairs blocking-candidates candidate-consolidation)

# ---- stages.csv --------------------------------------------------------------------------------
printf 'stage,status,exit_status,start_utc,wall_ms,sbt_total_time_s,raw_stdout\n' >"$TMP/stages.csv"
FAILED_STAGE=""
for s in "${STAGES[@]}"; do
  line=""
  if [ -f "$RAW/stages.tsv" ]; then
    line="$(awk -F'\t' -v s="$s" '{ sub(/\r$/, "") } $1 == s { print; n++ } END { if (n > 1) exit 3 }' "$RAW/stages.tsv")" ||
      die "stage $s appears more than once in raw/stages.tsv"
  fi
  if [ -z "$line" ]; then
    printf '%s,NOT_RUN,,,,,\n' "$s" >>"$TMP/stages.csv"
    continue
  fi
  IFS=$'\t' read -r _ u0 t0 t1 rc <<<"$line"
  [[ "$t0" =~ ^[0-9]+$ && "$t1" =~ ^[0-9]+$ && "$rc" =~ ^[0-9]+$ ]] || die "malformed raw/stages.tsv line for stage $s"
  st=OK
  if [ "$rc" != "0" ]; then
    st=FAILED
    [ -n "$FAILED_STAGE" ] || FAILED_STAGE="$s"
  fi
  tt=""
  [ -f "$RAW/$s-stdout.txt" ] && tt="$(sed 's/\r$//' "$RAW/$s-stdout.txt" | sed -n -E 's/^\[(success|error)\] Total time: ([0-9]+) s.*/\2/p' | paste -sd+ -)"
  printf '%s,%s,%s,%s,%s,%s,raw/%s-stdout.txt\n' "$s" "$st" "$rc" "$u0" "$((t1 - t0))" "$tt" "$s" >>"$TMP/stages.csv"
done
if [ "$RUN_RC" != "0" ] && [ -z "$FAILED_STAGE" ]; then
  # Failure outside an sbt process: pinned inputs, a missing _RUN.json, or a missing output.
  if [ ! -f "$RAW/stages.tsv" ]; then FAILED_STAGE="inputs (see raw/input-check.txt)"; else FAILED_STAGE="after the last OK stage (output check in run-local-baseline.sh)"; fi
fi

# ---- counters.csv ------------------------------------------------------------------------------
printf 'stage,job,group,name,value,raw_file\n' >"$TMP/counters.csv"
json_counters() { # json_counters <stage> <job> <raw file name>
  tr -d '\r\n' <"$RAW/$3" | grep -o '{"group":"[^"]*","name":"[^"]*","value":-\{0,1\}[0-9]*}' |
    sed -E 's/^\{"group":"([^"]*)","name":"([^"]*)","value":(-?[0-9]+)\}$/\1,\2,\3/' |
    awk -v st="$1" -v job="$2" -v f="raw/$3" '{ print st "," job "," $0 "," f }' >>"$TMP/counters.csv"
}
for j in "${HJOBS[@]}"; do
  [ -f "$RAW/hadoop-RUN-$j.json" ] && json_counters hadoop "$j" "hadoop-RUN-$j.json"
done
for f in "$RAW"/hadoop-RUN-*.json; do
  [ -e "$f" ] || continue
  j="${f##*/hadoop-RUN-}"
  j="${j%.json}"
  case " ${HJOBS[*]} " in *" $j "*) ;; *) json_counters hadoop "$j" "hadoop-RUN-$j.json" ;; esac
done
if [ -f "$RAW/er-output-counts.tsv" ]; then
  awk -F'\t' '{ sub(/\r$/, ""); print "er,LocalEr,output," $1 ".files," $2 ",raw/er-output-counts.tsv"; print "er,LocalEr,output," $1 ".ndjsonLines," $3 ",raw/er-output-counts.tsv" }' "$RAW/er-output-counts.tsv" >>"$TMP/counters.csv"
fi
if [ -f "$RAW/er-stdout.txt" ]; then
  sed 's/\r$//; s/^\[info\] //' "$RAW/er-stdout.txt" | awk '
    /^researcher pairs: [0-9]+$/ { print "er,LocalEr,stdout,researcherPairs," $3 ",raw/er-stdout.txt" }
    /^work pairs: [0-9]+$/ { print "er,LocalEr,stdout,workPairs," $3 ",raw/er-stdout.txt" }
    /^clusters: researcher [0-9]+ \([0-9]+ with >1 member\), work [0-9]+ \([0-9]+ with >1 member\)$/ {
      gsub(/[(),]/, ""); print "er,LocalEr,stdout,researcherClusters," $3 ",raw/er-stdout.txt"
      print "er,LocalEr,stdout,researcherMultiClusters," $4 ",raw/er-stdout.txt"
      print "er,LocalEr,stdout,workClusters," $9 ",raw/er-stdout.txt"
      print "er,LocalEr,stdout,workMultiClusters," $10 ",raw/er-stdout.txt"
    }' >>"$TMP/counters.csv"
fi
if [ -f "$RAW/spark-RUN.json" ]; then
  SJOB="$(tr -d '\r\n' <"$RAW/spark-RUN.json" | grep -o '"jobName":"[^"]*"' | head -1 | sed 's/^"jobName":"//; s/"$//')"
  json_counters spark "${SJOB:-UNKNOWN}" spark-RUN.json
fi
if [ -f "$RAW/spark-stdout.txt" ]; then
  sed 's/\r$//; s/^\[info\] //' "$RAW/spark-stdout.txt" |
    sed -n -E 's/^TABLE ([A-Za-z0-9_]+) rows=([0-9]+) partitions=([0-9]+) files=([0-9]+)$/spark,TABLE,table,\1.rows,\2,raw\/spark-stdout.txt/p' >>"$TMP/counters.csv"
fi
grep -q '^hadoop,ingest-normalize,' "$TMP/counters.csv" || [ "$RUN_RC" != "0" ] || die "exit status 0 but no ingest-normalize counters were found (format changed?)"
grep -q '^spark,TABLE,' "$TMP/counters.csv" || [ "$RUN_RC" != "0" ] || die "exit status 0 but no Spark TABLE lines were found in raw/spark-stdout.txt (format changed?)"

# ---- summary.md --------------------------------------------------------------------------------
{
  printf '# Phase 15 Experiment A, local-mode substitute (derived tables)\n\n'
  printf 'Generated by `experiments/phase15-a-local-baseline/collect-local-baseline.sh` from `raw/` of this run directory. Every count is copied from the raw file named in `counters.csv`; wall times are differences of the epoch milliseconds in `raw/stages.tsv`. Raw file hashes: `raw/SHA256SUMS`. Provenance: `raw/provenance.json`.\n\n'
  printf '**THIS IS NOT THE EMR BASELINE.** It is one run on one local Windows machine: Hadoop MapReduce in LocalJobRunner mode, Spark in local[2] mode, on the 50-file bounded sample corpus. It gives no evidence about cluster throughput, node counts, scaling or cost.\n\n'
  if [ "$RUN_RC" = "0" ]; then
    printf 'Run state: COMPLETE (raw/exit-status.txt is 0).\n\n'
  else
    printf 'Run state: **FAILED** (raw/exit-status.txt is %s). Failing step: %s. Stages after it were not run; the counts below cover only the stages that wrote raw files. This run is reported as it is, not dropped.\n\n' "$RUN_RC" "$FAILED_STAGE"
  fi
  printf '## Stages\n\n| stage | status | exit | start (UTC) | wall time (ms) | sbt Total time (s) |\n|---|---|---|---|---|---|\n'
  tail -n +2 "$TMP/stages.csv" | awk -F',' '{ printf("| %s | %s | %s | %s | %s | %s |\n", $1, $2, $3, $4, $5, $6) }'
  printf '\nWall time is the whole sbt process (sbt boot, project load and JVM start included). The sbt Total time is the task time sbt prints itself. Stage `compile` is timed separately so that the later stages do not include compilation. The five Hadoop jobs run inside the one `hadoop` sbt process, so there is no wall time per MapReduce job.\n\n'
  printf '## Ingest counts per dataset (Hadoop job ingest-normalize)\n\n| group | input | accepted | rejected |\n|---|---|---|---|\n'
  awk -F',' '$1 == "hadoop" && $2 == "ingest-normalize" && ($3 ~ /^dataset\./ || $3 == "scholarchain") && ($4 == "input" || $4 == "accepted" || $4 == "rejected") {
      if (!($3 in seen)) { seen[$3] = 1; order[++n] = $3 }
      v[$3 SUBSEP $4] = $5
    }
    END { for (i = 1; i <= n; i++) { g = order[i]; printf("| %s | %s | %s | %s |\n", g, v[g SUBSEP "input"], v[g SUBSEP "accepted"], v[g SUBSEP "rejected"]) } }' "$TMP/counters.csv"
  printf '\n## Output record counts\n\n| stage | job | count | value | raw file |\n|---|---|---|---|---|\n'
  awk -F',' '($1 == "er") || ($1 == "spark" && $2 == "TABLE") { printf("| %s | %s | %s | %s | %s |\n", $1, $2, $4, $5, $6) }' "$TMP/counters.csv"
  printf '\nHadoop record counts per job are the project counters in `counters.csv` (stage `hadoop`).\n\n'
  printf '## Rejects, violations and failures\n\nEvery counter whose name contains reject, violation, invariantFailure, failed, dropped or conflict, zero values included.\n\n| stage | job | group | name | value |\n|---|---|---|---|---|\n'
  awk -F',' 'NR > 1 && ($3 "." $4) ~ /[Rr]eject|[Vv]iolation|invariantFailure|[Ff]ailed|[Dd]ropped|[Cc]onflict/ { printf("| %s | %s | %s | %s | %s |\n", $1, $2, $3, $4, $5) }' "$TMP/counters.csv"
  printf '\n## Caveats and measurement gaps\n\n'
  printf -- '- Local-mode substitute, not EMR. One machine, one repetition, one corpus of 50 sample files. Times depend on this machine and on sbt start-up; they are not a cluster baseline and must not be compared with an EMR run as if they were.\n'
  printf -- '- No MapReduce task, spill or shuffle counters: the Hadoop driver keeps only the `scholarchain*` and `dataset.*` counter groups (`modules/hadoop/src/main/scala/Pipeline.scala` lines 108-111). Getting them needs a change in modules/hadoop (owner hadoop-engineer).\n'
  printf -- '- No Spark stage, task or shuffle metrics: local sessions set `spark.ui.enabled` to false (`modules/spark/src/main/scala/LocalCompat.scala` line 60) and no event log is written. Getting them needs a change in modules/spark (owner spark-engineer).\n'
  printf -- '- The entity-resolution stage is the existing `LocalEr` driver, run between the Hadoop and Spark stages because Spark needs its output. Its PROVISIONAL thresholds come from the pinned values file.\n'
  printf -- '- The orcid input is SYNTHETIC (derived from the dblp sample). Results are exploratory.\n'
} >"$TMP/summary.md"

if [ -e "$OUT" ]; then
  for f in stages.csv counters.csv summary.md; do
    [ -f "$OUT/$f" ] || die "$OUT exists but has no $f; refusing to write into it"
    cmp -s "$TMP/$f" "$OUT/$f" || die "$OUT/$f differs from a fresh derivation (tables are never overwritten)"
  done
  printf '==> RESULT tables in %s are byte-identical to a fresh derivation\n' "$OUT"
else
  mkdir -p "$OUT"
  cp "$TMP/stages.csv" "$TMP/counters.csv" "$TMP/summary.md" "$OUT/"
  printf '==> RESULT tables written to %s\n' "$OUT"
fi
