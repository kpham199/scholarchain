#!/usr/bin/env bash
# experiments/phase16-g4-answer-benchmark/test-collect-answer-benchmark.sh: offline self-test of
# collect-answer-benchmark.sh. It runs no test, no sbt, no network, no AWS and no model. It builds
# throwaway run directories in a fresh mktemp directory (outside the repository). The well-formed
# input is a COPY of the CollabBenchmarkSpec block (lines 1437-1474: header, metadata test, 18
# BENCHMARK lines and 18 result lines) of the committed sbt check log
# docs/agent-runs/phase-17/logs/fresh-clone-check.log (pinned by sha256 below), wrapped in
# synthetic sbt header and footer lines. The other cases are synthetic edits of that copy. Checks:
#   1. well-formed input: exit 0; 161 claims, all VERIFIED, claim-support rate 1.000, 0
#      CONFLICTING, expected facts 48/48, 5 correct abstentions, 0 false or missed, accuracy
#      1.000, 18 tests passed; the fake-backed, no-human-ratings and independence caveats;
#   2. a second collection is byte-identical;
#   3. a raw file that no longer matches raw/SHA256SUMS is refused (exit 1);
#   4. a failing run (Q16 answered instead of abstaining, 2 CONFLICTING claims, test FAILED, exit 1)
#      is collected: MISSED_ABSTAIN, contradiction count 2, 1 failed test, run state FAILED;
#   5. exit 0 with a BENCHMARK line missing is refused (exit 1);
#   6. exit 1 with a BENCHMARK line missing keeps the question as MISSING;
#   7. a build failure (no BENCHMARK line, exit 1) is collected as FAILED, NO RESULT;
#   8. a benchmark file that is not the pinned version is refused (exit 1);
#   9. a BENCHMARK line in an unknown format is refused (exit 1);
#  10. an unlisted raw file, 11. a duplicate SHA256SUMS line, 12. a required file listed only under
#      a longer name are refused; 13-15. exit 0 with a missing or (14, any exit) repeated ScalaTest
#      result line, or without the metadata test line, is refused; 16. summary.md states
#      UNVERIFIED against the real services.
# The tables made here are test artifacts, not results, and are deleted on exit.
# Usage (from the repository root): bash experiments/phase16-g4-answer-benchmark/test-collect-answer-benchmark.sh
set -euo pipefail
export LC_ALL=C

COLLECT=experiments/phase16-g4-answer-benchmark/collect-answer-benchmark.sh
SRC=docs/agent-runs/phase-17/logs/fresh-clone-check.log
BENCH=modules/rag/src/test/resources/benchmark/collab-benchmark-v1.json
SRC_SHA_WANT=44a29e010258ea732a36525838ad2ca03218a68234995ab9f9a5e918fe17df9d
for f in "$COLLECT" "$SRC" "$BENCH"; do
  [ -f "$f" ] || {
    printf '==> FAIL run from the repository root (%s missing)\n' "$f" >&2
    exit 2
  }
done
SRC_SHA="$(sha256sum "$SRC" | cut -d' ' -f1)"
[ "$SRC_SHA" = "$SRC_SHA_WANT" ] || {
  printf '==> FAIL %s has sha256 %s, expected %s; the expected values are pinned to that file\n' "$SRC" "$SRC_SHA" "$SRC_SHA_WANT" >&2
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
sed -n '1437,1474p' "$SRC" >"$T/block.txt"
[ "$(grep -c '^BENCHMARK collab-benchmark-v1' "$T/block.txt")" = 18 ] && [ "$(grep -c '^\[info\] - benchmark' "$T/block.txt")" = 19 ] || {
  printf '==> FAIL lines 1437-1474 of %s are not the CollabBenchmarkSpec block\n' "$SRC" >&2
  exit 2
}
mkrun() { # mkrun <dir> <stdout body file> <exit status>
  mkdir -p "$1/raw"
  {
    printf '[info] welcome to sbt 1.13.1 (Microsoft Java 17.0.21.1)\n[info] compiling (synthetic header)\n'
    cat "$2"
    printf '[info] Run completed in 9 seconds, 0 milliseconds (synthetic footer).\n'
  } >"$1/raw/sbt-stdout.txt"
  : >"$1/raw/sbt-stderr.txt"
  cp "$BENCH" "$1/raw/collab-benchmark-v1.json"
  printf '{"recordType":"scholarchain-experiment-provenance"}\n' >"$1/raw/provenance.json"
  printf '%s\n' "$3" >"$1/raw/exit-status.txt"
  seal "$1"
}
run_c() {
  local rc=0
  bash "$COLLECT" "$1" >"$2" 2>&1 || rc=$?
  printf '%s' "$rc"
}

printf '==> source %s sha256 %s (matches the pinned value)\n' "$SRC" "$SRC_SHA"
printf '==> collector %s sha256 %s\n' "$COLLECT" "$(sha256sum "$COLLECT" | cut -d' ' -f1)"

# 1. well-formed
mkrun "$T/ok" "$T/block.txt" 0
RC="$(run_c "$T/ok" "$T/ok.out")"
[ "$RC" = 0 ] && pass "1 collector exit 0 on the copied CollabBenchmarkSpec block" || fail "1 exit $RC: $(cat "$T/ok.out")"
S="$T/ok/derived/summary.csv"
has "$S" 'claims_total,161,' && has "$S" 'claims_verified,161,' && pass "1 161 claims, 161 VERIFIED" || fail "1 claim totals"
has "$S" 'claim_support_rate,1.000,' && has "$S" 'contradiction_count,0,' && pass "1 claim-support rate 1.000, 0 CONFLICTING" || fail "1 support rate / contradictions"
has "$S" 'expected_facts_verified,48,' && has "$S" 'expected_facts_total,48,' && has "$S" 'expected_fact_rate,1.000,' && pass "1 expected facts 48/48" || fail "1 expected facts"
has "$S" 'correct_abstain,5,' && has "$S" 'false_abstain,0,' && has "$S" 'missed_abstain,0,' && has "$S" 'abstention_correctness,1.000,' && pass "1 5 correct abstentions, accuracy 1.000" || fail "1 abstention"
has "$S" 'tests_passed,18,' && has "$S" 'metadata_test,PASSED,' && pass "1 18 question tests and metadata test passed" || fail "1 test counts"
has "$T/ok/derived/questions.csv" 'Q13,ambiguous_name,abstained,abstained,yes,identity_ambiguous,identity_ambiguous,CORRECT_ABSTAIN,0,0,0,0,0,0,' && pass "1 Q13 row CORRECT_ABSTAIN" || fail "1 Q13 row"
M="$T/ok/derived/summary.md"
has "$M" '**FAKE MODEL, FAKE STORES, FIXTURE DATA.**' && has "$M" 'No human ratings' && has "$M" 'Independence threat' && pass "1 fake-backed, human-rating and independence caveats" || fail "1 caveats"

# 2. determinism
RC="$(run_c "$T/ok" "$T/ok2.out")"
[ "$RC" = 0 ] && grep -q 'byte-identical' "$T/ok2.out" && pass "2 second collection byte-identical" || fail "2 second collection: $(cat "$T/ok2.out")"

# 3. tampered
mkrun "$T/mod" "$T/block.txt" 0
printf 'tampered\n' >>"$T/mod/raw/sbt-stdout.txt"
RC="$(run_c "$T/mod" "$T/mod.out")"
[ "$RC" = 1 ] && [ ! -e "$T/mod/derived" ] && pass "3 raw file not matching SHA256SUMS refused" || fail "3 expected exit 1, got $RC"

# 4. failing run
sed -E '/ Q16 abstention_global_ranking: /s/status=abstained (.*)\(CONFLICTING,0\)\} abstain=global_ranking_unsupported/status=answered \1(CONFLICTING,2)} abstain=/; s/^(\[info\] - benchmark Q16 .*\])\r?$/\1 *** FAILED ***/' "$T/block.txt" >"$T/fail.txt"
mkrun "$T/fail" "$T/fail.txt" 1
RC="$(run_c "$T/fail" "$T/fail.out")"
Q="$T/fail/derived/questions.csv"
[ "$RC" = 0 ] && has "$Q" 'Q16,abstention_global_ranking,abstained,answered,no,global_ranking_unsupported,,MISSED_ABSTAIN,' && has "$Q" ',FAILED,' && pass "4 failing Q16 collected as MISSED_ABSTAIN, test FAILED" || fail "4 failing run: exit $RC $(cat "$T/fail.out")"
has "$T/fail/derived/summary.csv" 'contradiction_count,2,' && has "$T/fail/derived/summary.csv" 'tests_failed,1,' && has "$T/fail/derived/summary.md" 'Run state: **FAILED** (sbt exit status 1' && pass "4 contradiction count 2, 1 failed test, FAILED state" || fail "4 failing run summary"

# 5 / 6. missing line
grep -v ' Q07 community_comparison: ' "$T/block.txt" >"$T/miss.txt"
mkrun "$T/miss0" "$T/miss.txt" 0
RC="$(run_c "$T/miss0" "$T/miss0.out")"
[ "$RC" = 1 ] && [ ! -e "$T/miss0/derived" ] && pass "5 exit 0 with a missing BENCHMARK line refused" || fail "5 expected exit 1, got $RC"
mkrun "$T/miss1" "$T/miss.txt" 1
RC="$(run_c "$T/miss1" "$T/miss1.out")"
[ "$RC" = 0 ] && has "$T/miss1/derived/questions.csv" 'Q07,community_comparison,answered,MISSING,,,,MISSING,' && has "$T/miss1/derived/summary.csv" 'missing,1,' && pass "6 exit 1 with a missing line keeps Q07 as MISSING" || fail "6 missing kept: exit $RC $(cat "$T/miss1.out")"

# 7. build failure
printf '[error] -- [E007] Type Mismatch Error: synthetic\n[error] (rag / Test / compileIncremental) Compilation failed\n' >"$T/build.txt"
mkrun "$T/build" "$T/build.txt" 1
RC="$(run_c "$T/build" "$T/build.out")"
[ "$RC" = 0 ] && has "$T/build/derived/summary.md" 'Run state: **FAILED, NO RESULT**' && has "$T/build/derived/summary.csv" 'missing,18,' && pass "7 build failure collected as FAILED, NO RESULT, 18 MISSING" || fail "7 build failure: exit $RC $(cat "$T/build.out")"

# 8. benchmark not the pinned version
mkrun "$T/ver" "$T/block.txt" 0
printf ' ' >>"$T/ver/raw/collab-benchmark-v1.json"
seal "$T/ver"
RC="$(run_c "$T/ver" "$T/ver.out")"
[ "$RC" = 1 ] && grep -q 'not the pinned benchmark version' "$T/ver.out" && pass "8 unpinned benchmark version refused" || fail "8 expected exit 1, got $RC"

# 9. malformed BENCHMARK line
sed -E '/ Q03 direct_collaborators: /s/claims\{/claims[/' "$T/block.txt" >"$T/bad.txt"
mkrun "$T/bad" "$T/bad.txt" 0
RC="$(run_c "$T/bad" "$T/bad.out")"
[ "$RC" = 1 ] && grep -q 'unknown format' "$T/bad.out" && pass "9 malformed BENCHMARK line refused" || fail "9 expected exit 1, got $RC: $(cat "$T/bad.out")"

# 10. a file in raw/ that SHA256SUMS does not list
mkrun "$T/unl" "$T/block.txt" 0
printf 'extra\n' >"$T/unl/raw/extra.txt"
RC="$(run_c "$T/unl" "$T/unl.out")"
[ "$RC" = 1 ] && [ ! -e "$T/unl/derived" ] && grep -q 'unlisted: extra.txt' "$T/unl.out" && pass "10 unlisted raw file refused" || fail "10 expected exit 1, got $RC: $(cat "$T/unl.out")"

# 11. a duplicate SHA256SUMS line
mkrun "$T/dup" "$T/block.txt" 0
L1="$(grep '  sbt-stdout.txt$' "$T/dup/raw/SHA256SUMS")"
printf '%s\n' "$L1" >>"$T/dup/raw/SHA256SUMS"
RC="$(run_c "$T/dup" "$T/dup.out")"
[ "$RC" = 1 ] && [ ! -e "$T/dup/derived" ] && grep -q 'duplicate' "$T/dup.out" && pass "11 duplicate SHA256SUMS line refused" || fail "11 expected exit 1, got $RC: $(cat "$T/dup.out")"

# 12. a required file listed only under a longer name (the old substring check would accept it)
mkrun "$T/sub" "$T/block.txt" 0
mv "$T/sub/raw/exit-status.txt" "$T/sub/raw/old-exit-status.txt"
seal "$T/sub"
printf '0\n' >"$T/sub/raw/exit-status.txt"
RC="$(run_c "$T/sub" "$T/sub.out")"
[ "$RC" = 1 ] && [ ! -e "$T/sub/derived" ] && pass "12 exit-status.txt listed only as old-exit-status.txt refused" || fail "12 expected exit 1, got $RC: $(cat "$T/sub.out")"

# 13. exit 0 with a ScalaTest result line missing
grep -v -F '[info] - benchmark Q05 components_no_path' "$T/block.txt" >"$T/nores.txt"
mkrun "$T/nores" "$T/nores.txt" 0
RC="$(run_c "$T/nores" "$T/nores.out")"
[ "$RC" = 1 ] && [ ! -e "$T/nores/derived" ] && grep -q 'no ScalaTest result line for question(s) Q05' "$T/nores.out" && pass "13 exit 0 with a missing result line refused" || fail "13 expected exit 1, got $RC: $(cat "$T/nores.out")"

# 14. a repeated ScalaTest result line
{
  cat "$T/block.txt"
  grep -F '[info] - benchmark Q05 components_no_path' "$T/block.txt"
} >"$T/rep.txt"
mkrun "$T/rep" "$T/rep.txt" 0
RC="$(run_c "$T/rep" "$T/rep.out")"
[ "$RC" = 1 ] && [ ! -e "$T/rep/derived" ] && grep -q 'repeated for Q05' "$T/rep.out" && pass "14 repeated result line refused" || fail "14 expected exit 1, got $RC: $(cat "$T/rep.out")"

# 15. exit 0 without the metadata test line
grep -v -F '[info] - benchmark file is versioned' "$T/block.txt" >"$T/nometa.txt"
mkrun "$T/nometa" "$T/nometa.txt" 0
RC="$(run_c "$T/nometa" "$T/nometa.out")"
[ "$RC" = 1 ] && [ ! -e "$T/nometa/derived" ] && grep -q 'metadata test result line' "$T/nometa.out" && pass "15 exit 0 without the metadata line refused" || fail "15 expected exit 1, got $RC: $(cat "$T/nometa.out")"

# 16. the UNVERIFIED statement
has "$T/ok/derived/summary.md" '**UNVERIFIED against the real services** (Phase 11 condition 6)' && pass "16 summary states UNVERIFIED against the real services" || fail "16 UNVERIFIED statement"

if [ "$FAILS" -eq 0 ]; then
  printf '==> RESULT collector self-test PASS (%s checks)\n' "$CHECKS"
else
  printf '==> RESULT collector self-test FAIL (%s of %s checks failing)\n' "$FAILS" "$CHECKS"
  exit 1
fi
