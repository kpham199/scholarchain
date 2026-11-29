#!/usr/bin/env bash
# experiments/phase15-f-failure-behaviour/collect-failure-behaviour.sh: derive the Exp F behaviour
# tables of one run from its raw files. Reads only <run dir>/raw/; never changes it.
#
# Usage: bash experiments/phase15-f-failure-behaviour/collect-failure-behaviour.sh <run dir> [--out <dir>]
#   <run dir>   a run directory written by run-failure-behaviour.sh (it must hold raw/SHA256SUMS)
#   --out <dir> where to write the tables (default <run dir>/derived). Existing tables are never
#               overwritten: new ones must be byte-identical or the script fails (exit 1).
#
# Reads raw/behaviours.tsv (project, suite, behaviour, exact test name), raw/projects.tsv and
# raw/<project>-stdout.txt. In the ScalaTest output it reads the suite headers "[info] <Suite>:"
# and the result lines "[info] - <test name>", with " *** FAILED ***", " !!! IGNORED !!!",
# " !!! CANCELED !!!" or " (pending)" appended for the non-passing results.
# Output:
#   tests.csv       one row per test result line of the run (mapped to a behaviour or "unmapped"),
#                   plus one NOT_FOUND row per mapped test that has no result line; raw file and line
#   behaviours.csv  one row per behaviour: tests mapped, passed, failed, other, not found, verdict
#   summary.md      projects (exit status, wall time), behaviours, the NOT RUN items and caveats
# Refusals: modified raw files; a project that exited 0 but lacks a mapped test (mapping drift) or
# shows a FAILED test (inconsistent); a duplicated suite/test pair; a malformed mapping.
# Determinism: LC_ALL=C, no clock reads, no absolute paths, fixed order: byte-identical reruns.
set -euo pipefail
export LC_ALL=C

die() {
  printf '==> FAIL %s\n' "$*" >&2
  exit 1
}

[ $# -ge 1 ] || die "usage: collect-failure-behaviour.sh <run dir> [--out <dir>]"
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
PROJECTS=(storage rag services)
[ -f "$RAW/SHA256SUMS" ] || die "$RAW/SHA256SUMS is missing (not a run directory of run-failure-behaviour.sh)"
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
[ -f "$RAW/exit-status.txt" ] || die "raw/exit-status.txt is missing"
RUN_RC="$(tr -d '\r\n' <"$RAW/exit-status.txt")"
[[ "$RUN_RC" =~ ^[0-9]+$ ]] || die "exit-status.txt does not hold a number"
[ -f "$RAW/behaviours.tsv" ] || die "raw/behaviours.tsv is missing"
if [ ! -f "$RAW/projects.tsv" ]; then
  [ "$RUN_RC" != "0" ] || die "raw/projects.tsv is missing although exit-status.txt is 0"
fi

TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
grep -v '^#' "$RAW/behaviours.tsv" | sed 's/\r$//' | awk -F'\t' 'NF != 4 || $1 !~ /^(storage|rag|services)$/ || $2 !~ /^[A-Za-z0-9_]+$/ || $3 !~ /^[a-z-]+$/ || $4 == "" { bad = 1 } END { exit bad }' ||
  die "raw/behaviours.tsv has a malformed line"
grep -v '^#' "$RAW/behaviours.tsv" | sed 's/\r$//' >"$TMP/map.tsv"

# Project exit status and wall time.
: >"$TMP/proj.tsv"
for p in "${PROJECTS[@]}"; do
  line=""
  [ ! -f "$RAW/projects.tsv" ] || line="$(awk -F'\t' -v p="$p" '{ sub(/\r$/, "") } $1 == p' "$RAW/projects.tsv")"
  if [ -z "$line" ]; then
    printf '%s\tNOT_RUN\t\n' "$p" >>"$TMP/proj.tsv"
  else
    IFS=$'\t' read -r _ rc t0 t1 <<<"$line"
    [[ "$rc" =~ ^[0-9]+$ && "$t0" =~ ^[0-9]+$ && "$t1" =~ ^[0-9]+$ ]] || die "malformed raw/projects.tsv line for $p"
    printf '%s\t%s\t%s\n' "$p" "$rc" "$((t1 - t0))" >>"$TMP/proj.tsv"
  fi
done

# exit-status.txt must agree with the per-project exit statuses (run-failure-behaviour.sh writes 0
# only if all three projects ran and exited 0, else 1).
if [ -f "$RAW/projects.tsv" ]; then
  awk -F'\t' '{ sub(/\r$/, "") } $0 != "" { n[$1]++ } END { for (p in n) if (n[p] > 1) exit 1 }' "$RAW/projects.tsv" ||
    die "a project appears more than once in raw/projects.tsv"
  WANT="$(awk -F'\t' '$2 == "NOT_RUN" || $2 != "0" { bad = 1 } END { print (bad ? 1 : 0) }' "$TMP/proj.tsv")"
  [ "$RUN_RC" = "$WANT" ] || die "exit-status.txt is $RUN_RC but raw/projects.tsv implies $WANT (inconsistent raw output)"
fi

# Parsed results: project, suite, name, result, raw line.
: >"$TMP/results.tsv"
for p in "${PROJECTS[@]}"; do
  [ -f "$RAW/$p-stdout.txt" ] || continue
  sed 's/\r$//' "$RAW/$p-stdout.txt" | awk -v p="$p" '
    /^\[info\] [A-Za-z0-9_]+:$/ { suite = substr($0, 8, length($0) - 8); next }
    /^\[info\] - / {
      name = substr($0, 10); r = "PASSED"
      if (sub(/ \*\*\* FAILED \*\*\*$/, "", name)) r = "FAILED"
      else if (sub(/ !!! IGNORED !!!$/, "", name)) r = "IGNORED"
      else if (sub(/ !!! CANCELED !!!$/, "", name)) r = "CANCELED"
      else if (sub(/ \(pending\)$/, "", name)) r = "PENDING"
      print p "\t" (suite == "" ? "UNKNOWN" : suite) "\t" name "\t" r "\t" NR
    }' >>"$TMP/results.tsv"
done
DUP="$(cut -f1-3 "$TMP/results.tsv" | sort | uniq -d | head -1)"
[ -z "$DUP" ] || die "a suite/test pair appears twice in the raw output: $DUP"

# Join: every result line, then the mapped tests without a result line.
awk -F'\t' -v OFS='\t' '
  NR == FNR { b[$1 FS $2 FS $4] = $3; next }
  { k = $1 FS $2 FS $3; print $1, $2, $3, $4, (k in b ? b[k] : "unmapped"), "raw/" $1 "-stdout.txt", $5; seen[k] = 1 }
  END { }' "$TMP/map.tsv" "$TMP/results.tsv" >"$TMP/joined.tsv"
awk -F'\t' -v OFS='\t' 'NR == FNR { seen[$1 FS $2 FS $3] = 1; next } !(($1 FS $2 FS $4) in seen) { print $1, $2, $4, "NOT_FOUND", $3, "", "" }' "$TMP/results.tsv" "$TMP/map.tsv" >>"$TMP/joined.tsv"

# Consistency with the exit status of each project.
while IFS=$'\t' read -r p rc _; do
  [ "$rc" = "0" ] || continue
  nf="$(awk -F'\t' -v p="$p" '$1 == p && $4 == "NOT_FOUND"' "$TMP/joined.tsv" | wc -l | tr -d ' ')"
  [ "$nf" = "0" ] || die "project $p exited 0 but $nf mapped test(s) have no result line (behaviours.tsv drift: $(awk -F'\t' -v p="$p" '$1 == p && $4 == "NOT_FOUND" { print $2 " / " $3; exit }' "$TMP/joined.tsv"))"
  ff="$(awk -F'\t' -v p="$p" '$1 == p && $4 == "FAILED"' "$TMP/joined.tsv" | wc -l | tr -d ' ')"
  [ "$ff" = "0" ] || die "project $p exited 0 but shows $ff FAILED test(s) (inconsistent raw output)"
done <"$TMP/proj.tsv"

csvq() { awk -F'\t' -v OFS=',' '{ $1 = $1; for (i = 1; i <= NF; i++) { gsub(/"/, "\"\"", $i); if ($i ~ /[",]/) $i = "\"" $i "\"" } print }'; }
{
  printf 'project,suite,test,result,behaviour,raw_file,raw_line\n'
  csvq <"$TMP/joined.tsv"
} >"$TMP/tests.csv"

BEHAVIOURS=(store-retry retrieval-retry retry-backoff-and-deadline circuit-breaker idempotency timeout downstream-failure load-shedding loader-rerun loader-stage-failure)
declare -A DESC=(
  [store-retry]="storage object-store retry: bounded attempts, exponential backoff with jitter, only retryable failures retried"
  [retrieval-retry]="rag retrieval: throttles retried within storage.retry.maxAttempts; fatal errors never retried"
  [retry-backoff-and-deadline]="rag retrieval: full-jitter backoff within bounds, one shared budget, no sleep past the request deadline"
  [circuit-breaker]="services CircuitBreaker (Resilience.scala): closed, open, half-open trial; HTTP sheds with 503 when open"
  [idempotency]="storage object puts (same content idempotent, other content conflicts); services idempotency store and Idempotency-Key replay"
  [timeout]="services sync and async query timeouts end as upstream_timeout"
  [downstream-failure]="services downstream failure is 502 downstream_failure without internal detail"
  [load-shedding]="services saturated query workers shed a new query with 503 overloaded"
  [loader-rerun]="storage Neptune and S3 Vectors loaders: same runId skipped, new runId upserts, conflicting rerun refused"
  [loader-stage-failure]="storage LoaderMain: a refused or failing stage stops later stages with exit 1 (bounded polling, spend cap)"
)
{
  printf 'behaviour,tests_mapped,passed,failed,other,not_found,verdict,description\n'
  for b in "${BEHAVIOURS[@]}"; do
    awk -F'\t' -v b="$b" -v d="${DESC[$b]}" '
      $5 == b { n++; if ($4 == "PASSED") ok++; else if ($4 == "FAILED") f++; else if ($4 == "NOT_FOUND") nf++; else o++ }
      END {
        v = (n == 0 ? "NO_TESTS" : (f > 0 ? "FAILED" : (nf == n ? "NO_RESULT" : (ok == n ? "ALL_PASSED" : "INCOMPLETE"))))
        printf("%s,%d,%d,%d,%d,%d,%s,\"%s\"\n", b, n, ok, f, o, nf, v, d)
      }' "$TMP/joined.tsv"
  done
} >"$TMP/behaviours.csv"
MAPPED_N="$(wc -l <"$TMP/map.tsv" | tr -d ' ')"
MAPPED_IN_TABLE="$(tail -n +2 "$TMP/behaviours.csv" | awk -F',' '{ s += $2 } END { print s + 0 }')"
[ "$MAPPED_N" = "$MAPPED_IN_TABLE" ] || die "behaviours.tsv names a behaviour this collector does not know ($MAPPED_N mapped, $MAPPED_IN_TABLE tabulated)"

{
  printf '# Phase 15 Experiment F: failure behaviour from existing tests (derived tables)\n\n'
  printf 'Generated by `experiments/phase15-f-failure-behaviour/collect-failure-behaviour.sh` from `raw/` of this run directory. Every result is copied from the ScalaTest line cited in `tests.csv`. Raw file hashes: `raw/SHA256SUMS`. Provenance: `raw/provenance.json`.\n\n'
  printf '**BEHAVIOUR EVIDENCE ONLY.** These are unit and contract tests whose faults come from fakes (throttling stubs, failing fake engines, fake clocks). No failure was injected into a deployed system, and no recovery time was measured.\n\n'
  if [ "$RUN_RC" = "0" ]; then
    printf 'Run state: COMPLETE (every sbt process exited 0).\n\n'
  else
    printf 'Run state: **FAILED** (raw/exit-status.txt is %s). Failed, missing and not-run items are kept in the tables below.\n\n' "$RUN_RC"
  fi
  printf '## Projects\n\n| project | sbt exit status | wall time (ms) |\n|---|---|---|\n'
  awk -F'\t' '{ printf("| %s | %s | %s |\n", $1, $2, $3) }' "$TMP/proj.tsv"
  printf '\nWall time is the whole sbt process (start-up and test compilation included); it is not a recovery time.\n\n'
  printf '## Behaviours\n\n| behaviour | tests | passed | failed | other | not found | verdict | what the tests check |\n|---|---|---|---|---|---|---|---|\n'
  for b in "${BEHAVIOURS[@]}"; do
    grep "^$b," "$TMP/behaviours.csv" | awk -F',' -v d="${DESC[$b]}" '{ printf("| %s | %s | %s | %s | %s | %s | %s | %s |\n", $1, $2, $3, $4, $5, $6, $7, d) }'
  done
  printf '\nUnmapped tests of the same suites (for example authentication and schema tests) are listed in `tests.csv` as `unmapped`; they are not counted above.\n\n'
  printf '## NOT RUN\n\n| item | reason |\n|---|---|\n'
  printf '| dead-letter queue behaviour | there is no SQS queue, worker or DLQ in the design (`infra/terraform/main.tf` lines 17-20) |\n'
  printf '| recovery time | no failure was injected into a running system and no clock was read across a recovery |\n'
  printf '| failure injected into the deployed system | not designed or approved; a cloud run needs human approval and deploy-engineer |\n'
  printf '\n## Caveats (results are exploratory)\n\n'
  printf -- '- A passing test shows that the code behaves as the test asserts against its fake. It does not show how the deployed system behaves under real AWS throttling, network faults or load.\n'
  printf -- '- The mapping of tests to behaviours (`raw/behaviours.tsv`) was written by experiment-engineer from the test names and sources; the tests themselves were written by the module owners.\n'
  printf -- '- One repetition. The tests are deterministic (fake clocks and stubs), so a repeat is a reproducibility check, not a new sample.\n'
} >"$TMP/summary.md"

if [ -e "$OUT" ]; then
  for f in tests.csv behaviours.csv summary.md; do
    [ -f "$OUT/$f" ] || die "$OUT exists but has no $f; refusing to write into it"
    cmp -s "$TMP/$f" "$OUT/$f" || die "$OUT/$f differs from a fresh derivation (tables are never overwritten)"
  done
  printf '==> RESULT tables in %s are byte-identical to a fresh derivation\n' "$OUT"
else
  mkdir -p "$OUT"
  cp "$TMP/tests.csv" "$TMP/behaviours.csv" "$TMP/summary.md" "$OUT/"
  printf '==> RESULT tables written to %s\n' "$OUT"
fi
