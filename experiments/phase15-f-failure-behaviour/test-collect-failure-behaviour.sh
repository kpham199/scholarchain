#!/usr/bin/env bash
# experiments/phase15-f-failure-behaviour/test-collect-failure-behaviour.sh: offline self-test of
# collect-failure-behaviour.sh. It runs no test, no sbt, no network and no AWS. It builds throwaway
# run directories in a fresh mktemp directory (outside the repository). The well-formed input is
# made of COPIES of the first-occurrence ScalaTest blocks of the seven suites in the committed sbt
# check log docs/agent-runs/phase-17/logs/fresh-clone-check.log (pinned by sha256 below; JUL log
# lines inside the blocks are kept), split into storage, rag and services stdout files, with
# synthetic sbt header lines and a synthetic projects.tsv. The other cases are synthetic edits.
# Checks:
#   1. well-formed input: exit 0; all 31 mapped tests found and PASSED; every behaviour
#      ALL_PASSED (10 behaviours); unmapped tests listed; NOT RUN rows for DLQ and recovery time;
#   2. a second collection is byte-identical;
#   3. a raw file that no longer matches raw/SHA256SUMS is refused (exit 1);
#   4. a failing run (services exit 1, one breaker test FAILED) is collected: circuit-breaker
#      FAILED, others ALL_PASSED, run state FAILED;
#   5. a project that exited 0 but lacks a mapped test is refused (mapping drift, exit 1);
#   6. a services build failure (no result lines, exit 1) is collected: its mapped tests NOT_FOUND,
#      behaviours of services only NO_RESULT;
#   7. a project that exited 0 with a FAILED line is refused (inconsistent, exit 1);
#   8. a raw file that SHA256SUMS does not list is refused; 9. a duplicate SHA256SUMS line is
#      refused; 10-11. exit-status.txt 0 that disagrees with raw/projects.tsv (a project rc 1, or a
#      project row missing) is refused.
# The tables made here are test artifacts, not results, and are deleted on exit.
# Usage (from the repository root): bash experiments/phase15-f-failure-behaviour/test-collect-failure-behaviour.sh
set -euo pipefail
export LC_ALL=C

COLLECT=experiments/phase15-f-failure-behaviour/collect-failure-behaviour.sh
MAP=experiments/phase15-f-failure-behaviour/behaviours.tsv
SRC=docs/agent-runs/phase-17/logs/fresh-clone-check.log
SRC_SHA_WANT=44a29e010258ea732a36525838ad2ca03218a68234995ab9f9a5e918fe17df9d
for f in "$COLLECT" "$MAP" "$SRC"; do
  [ -f "$f" ] || {
    printf '==> FAIL run from the repository root (%s missing)\n' "$f" >&2
    exit 2
  }
done
SRC_SHA="$(sha256sum "$SRC" | cut -d' ' -f1)"
[ "$SRC_SHA" = "$SRC_SHA_WANT" ] || {
  printf '==> FAIL %s has sha256 %s, expected %s; the block line numbers are pinned to that file\n' "$SRC" "$SRC_SHA" "$SRC_SHA_WANT" >&2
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
# block <start line>: the suite header at that line and its lines up to the next suite header.
block() { awk -v s="$1" 'NR < s { next } NR == s { print; next } /^\[info\] [A-Za-z0-9_]+:\r?$/ { exit } { print }' "$SRC"; }
hdr() { printf '[info] welcome to sbt 1.13.1 (Microsoft Java 17.0.21.1)\n[info] loading project definition (synthetic header)\n'; }
{
  hdr
  block 505
  block 510
  block 537
  block 1316
} >"$T/storage.txt"
{
  hdr
  block 1475
} >"$T/rag.txt"
{
  hdr
  block 3225
  block 3261
} >"$T/services.txt"
for s in "505 ObjectStoreRetryContractSpec" "510 VectorLoadContractSpec" "537 NeptuneLoadContractSpec" "1316 LoaderMainSpec" "1475 RetrievalRetrySpec" "3225 OpsAndUnitSpec" "3261 QueryApiSpec"; do
  set -- $s
  [ "$(sed -n "${1}p" "$SRC" | tr -d '\r')" = "[info] $2:" ] || {
    printf '==> FAIL line %s of %s is not the %s header\n' "$1" "$SRC" "$2" >&2
    exit 2
  }
done
mkrun() { # mkrun <dir> <storage file> <rag file> <services file> <storage rc> <rag rc> <services rc>
  mkdir -p "$1/raw"
  cp "$2" "$1/raw/storage-stdout.txt"
  cp "$3" "$1/raw/rag-stdout.txt"
  cp "$4" "$1/raw/services-stdout.txt"
  for p in storage rag services; do : >"$1/raw/$p-stderr.txt"; done
  cp "$MAP" "$1/raw/behaviours.tsv"
  printf '{"recordType":"scholarchain-experiment-provenance"}\n' >"$1/raw/provenance.json"
  printf 'storage\t%s\t1000\t61000\nrag\t%s\t62000\t92000\nservices\t%s\t93000\t153000\n' "$5" "$6" "$7" >"$1/raw/projects.tsv"
  if [ "$5$6$7" = "000" ]; then printf '0\n' >"$1/raw/exit-status.txt"; else printf '1\n' >"$1/raw/exit-status.txt"; fi
  seal "$1"
}
run_c() {
  local rc=0
  bash "$COLLECT" "$1" >"$2" 2>&1 || rc=$?
  printf '%s' "$rc"
}

printf '==> source %s sha256 %s (matches the pinned value)\n' "$SRC" "$SRC_SHA"
printf '==> collector %s sha256 %s\n' "$COLLECT" "$(sha256sum "$COLLECT" | cut -d' ' -f1)"
NMAP="$(grep -v -c '^#' "$MAP")"

# 1. well-formed
mkrun "$T/ok" "$T/storage.txt" "$T/rag.txt" "$T/services.txt" 0 0 0
RC="$(run_c "$T/ok" "$T/ok.out")"
[ "$RC" = 0 ] && pass "1 collector exit 0 on the copied suite blocks" || fail "1 exit $RC: $(cat "$T/ok.out")"
B="$T/ok/derived/behaviours.csv"
[ "$NMAP" = 31 ] && [ "$(tail -n +2 "$B" | awk -F',' '{ s += $3 } END { print s }')" = 31 ] && pass "1 all 31 mapped tests PASSED" || fail "1 mapped pass count"
[ "$(grep -c ',ALL_PASSED,' "$B")" = 10 ] && pass "1 all 10 behaviours ALL_PASSED" || fail "1 behaviour verdicts: $(cat "$B")"
has "$B" 'circuit-breaker,5,5,0,0,0,ALL_PASSED,' && has "$B" 'loader-rerun,3,3,0,0,0,ALL_PASSED,' && has "$B" 'idempotency,3,3,0,0,0,ALL_PASSED,' && pass "1 breaker 5/5, loader-rerun 3/3, idempotency 3/3" || fail "1 per-behaviour counts"
has "$T/ok/derived/tests.csv" 'services,QueryApiSpec,the API-key scheme reads X-Api-Key,PASSED,unmapped,raw/services-stdout.txt,' && pass "1 unmapped test listed as unmapped" || fail "1 unmapped row"
M="$T/ok/derived/summary.md"
has "$M" '| dead-letter queue behaviour | there is no SQS queue, worker or DLQ in the design (`infra/terraform/main.tf` lines 17-20) |' && has "$M" '| recovery time |' && has "$M" '**BEHAVIOUR EVIDENCE ONLY.**' && pass "1 NOT RUN rows and behaviour-only statement" || fail "1 NOT RUN / caveat"

# 2. determinism
RC="$(run_c "$T/ok" "$T/ok2.out")"
[ "$RC" = 0 ] && grep -q 'byte-identical' "$T/ok2.out" && pass "2 second collection byte-identical" || fail "2 second collection: $(cat "$T/ok2.out")"

# 3. tampered
mkrun "$T/mod" "$T/storage.txt" "$T/rag.txt" "$T/services.txt" 0 0 0
printf 'tampered\n' >>"$T/mod/raw/rag-stdout.txt"
RC="$(run_c "$T/mod" "$T/mod.out")"
[ "$RC" = 1 ] && [ ! -e "$T/mod/derived" ] && pass "3 raw file not matching SHA256SUMS refused" || fail "3 expected exit 1, got $RC"

# 4. failing breaker test
sed -E 's/^(\[info\] - circuit breaker: a stale success never closes an open breaker or a half-open one)(\r?)$/\1 *** FAILED ***\2/' "$T/services.txt" >"$T/services-fail.txt"
mkrun "$T/fail" "$T/storage.txt" "$T/rag.txt" "$T/services-fail.txt" 0 0 1
RC="$(run_c "$T/fail" "$T/fail.out")"
B="$T/fail/derived/behaviours.csv"
[ "$RC" = 0 ] && has "$B" 'circuit-breaker,5,4,1,0,0,FAILED,' && [ "$(grep -c ',ALL_PASSED,' "$B")" = 9 ] && pass "4 one FAILED breaker test: circuit-breaker FAILED, 9 others ALL_PASSED" || fail "4 failing run: exit $RC $(cat "$T/fail.out")"
has "$T/fail/derived/summary.md" 'Run state: **FAILED**' && has "$T/fail/derived/tests.csv" 'services,OpsAndUnitSpec,circuit breaker: a stale success never closes an open breaker or a half-open one,FAILED,circuit-breaker,' && pass "4 FAILED state and failed row kept" || fail "4 FAILED state"

# 5. mapping drift with exit 0
grep -v -F 'idempotent reload: same runId skipped; a new runId upserts by the same stable key' "$T/storage.txt" >"$T/storage-drift.txt"
mkrun "$T/drift" "$T/storage-drift.txt" "$T/rag.txt" "$T/services.txt" 0 0 0
RC="$(run_c "$T/drift" "$T/drift.out")"
[ "$RC" = 1 ] && [ ! -e "$T/drift/derived" ] && grep -q 'behaviours.tsv drift' "$T/drift.out" && pass "5 exit 0 with a missing mapped test refused" || fail "5 expected exit 1, got $RC: $(cat "$T/drift.out")"

# 6. services build failure
{
  hdr
  printf '[error] -- [E008] Not Found Error: synthetic\n[error] (services / Test / compileIncremental) Compilation failed\n'
} >"$T/services-build.txt"
mkrun "$T/build" "$T/storage.txt" "$T/rag.txt" "$T/services-build.txt" 0 0 1
RC="$(run_c "$T/build" "$T/build.out")"
B="$T/build/derived/behaviours.csv"
[ "$RC" = 0 ] && has "$B" 'circuit-breaker,5,0,0,0,5,NO_RESULT,' && has "$B" 'timeout,2,0,0,0,2,NO_RESULT,' && has "$B" 'loader-rerun,3,3,0,0,0,ALL_PASSED,' && has "$B" 'idempotency,3,1,0,0,2,INCOMPLETE,' && pass "6 services build failure: services behaviours NO_RESULT or INCOMPLETE, storage kept" || fail "6 build failure: exit $RC $(cat "$T/build.out") $(cat "$B" 2>/dev/null)"

# 7. exit 0 with a FAILED line
mkrun "$T/inc" "$T/storage.txt" "$T/rag.txt" "$T/services-fail.txt" 0 0 0
RC="$(run_c "$T/inc" "$T/inc.out")"
[ "$RC" = 1 ] && grep -q 'inconsistent raw output' "$T/inc.out" && pass "7 exit 0 with a FAILED line refused" || fail "7 expected exit 1, got $RC: $(cat "$T/inc.out")"

# 8. a file in raw/ that SHA256SUMS does not list
mkrun "$T/unl" "$T/storage.txt" "$T/rag.txt" "$T/services.txt" 0 0 0
printf 'extra\n' >"$T/unl/raw/extra.txt"
RC="$(run_c "$T/unl" "$T/unl.out")"
[ "$RC" = 1 ] && [ ! -e "$T/unl/derived" ] && grep -q 'unlisted: extra.txt' "$T/unl.out" && pass "8 unlisted raw file refused" || fail "8 expected exit 1, got $RC: $(cat "$T/unl.out")"

# 9. a duplicate SHA256SUMS line
mkrun "$T/dup" "$T/storage.txt" "$T/rag.txt" "$T/services.txt" 0 0 0
head -1 "$T/dup/raw/SHA256SUMS" >>"$T/dup/raw/SHA256SUMS"
RC="$(run_c "$T/dup" "$T/dup.out")"
[ "$RC" = 1 ] && [ ! -e "$T/dup/derived" ] && grep -q 'duplicate' "$T/dup.out" && pass "9 duplicate SHA256SUMS line refused" || fail "9 expected exit 1, got $RC: $(cat "$T/dup.out")"

# 10. exit-status.txt 0 although a project exited 1
mkrun "$T/xs" "$T/storage.txt" "$T/rag.txt" "$T/services.txt" 0 1 0
printf '0\n' >"$T/xs/raw/exit-status.txt"
seal "$T/xs"
RC="$(run_c "$T/xs" "$T/xs.out")"
[ "$RC" = 1 ] && [ ! -e "$T/xs/derived" ] && grep -q 'implies 1' "$T/xs.out" && pass "10 exit-status 0 with a project rc 1 refused" || fail "10 expected exit 1, got $RC: $(cat "$T/xs.out")"

# 11. exit-status.txt 0 with a project row missing
mkrun "$T/xr" "$T/storage.txt" "$T/rag.txt" "$T/services.txt" 0 0 0
sed -i '/^rag\t/d' "$T/xr/raw/projects.tsv"
seal "$T/xr"
RC="$(run_c "$T/xr" "$T/xr.out")"
[ "$RC" = 1 ] && [ ! -e "$T/xr/derived" ] && pass "11 exit-status 0 with a project not run refused" || fail "11 expected exit 1, got $RC: $(cat "$T/xr.out")"

if [ "$FAILS" -eq 0 ]; then
  printf '==> RESULT collector self-test PASS (%s checks)\n' "$CHECKS"
else
  printf '==> RESULT collector self-test FAIL (%s of %s checks failing)\n' "$FAILS" "$CHECKS"
  exit 1
fi
