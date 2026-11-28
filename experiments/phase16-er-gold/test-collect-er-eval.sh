#!/usr/bin/env bash
# experiments/phase16-er-gold/test-collect-er-eval.sh: offline self-test of collect-er-eval.sh.
# It runs no evaluator, no sbt, no network and no AWS. It builds throwaway run directories in a
# fresh mktemp directory (outside the repository) from a COPY of the committed Phase 5 evaluator
# output docs/agent-runs/phase-05/evaluation-raw.txt (same gold file sha256 dab52323...), runs the
# collector on them, and checks:
#   1. a well-formed raw file gives exit 0 and the base-size caveat with the counts read from the
#      raw lines (306 rows, 127 unsure, 179 usable, TEST 93 pairs, 18 different);
#   2. a second collection into the same directory is byte-identical (exit 0);
#   3. a raw file whose TEST work confusion line is missing is refused (exit 1, no tables);
#   4. a raw file that no longer matches raw/SHA256SUMS is refused (exit 1).
# The tables made here are test artifacts, not results, and are deleted on exit.
# Usage (from the repository root): bash experiments/phase16-er-gold/test-collect-er-eval.sh
set -euo pipefail
export LC_ALL=C

COLLECT=experiments/phase16-er-gold/collect-er-eval.sh
SRC=docs/agent-runs/phase-05/evaluation-raw.txt
[ -f "$COLLECT" ] && [ -f "$SRC" ] || {
  printf '==> FAIL run from the repository root (%s or %s missing)\n' "$COLLECT" "$SRC" >&2
  exit 2
}
SRC_SHA_WANT=9a74934829e2e20e766f8d831fc772ebfc4967e94f5b5de6bc436f1b0d246cb2
SRC_SHA="$(sha256sum "$SRC" | cut -d' ' -f1)"
[ "$SRC_SHA" = "$SRC_SHA_WANT" ] || {
  printf '==> FAIL %s has sha256 %s, expected %s; the expected caveat values are pinned to that file, so the self-test stops\n' "$SRC" "$SRC_SHA" "$SRC_SHA_WANT" >&2
  exit 2
}
T="$(mktemp -d)"
trap 'rm -rf "$T"' EXIT
FAILS=0
pass() { printf 'PASS %s\n' "$*"; }
fail() {
  printf 'FAIL %s\n' "$*"
  FAILS=$((FAILS + 1))
}
mkrun() { # mkrun <dir> <raw source file>
  mkdir -p "$1/raw"
  cp "$2" "$1/raw/evaluation-raw.txt"
  printf '0\n' >"$1/raw/exit-status.txt"
  (cd "$1/raw" && sha256sum evaluation-raw.txt exit-status.txt | sed 's/ \*/  /' >SHA256SUMS)
}

printf '==> source %s sha256 %s (matches the pinned value)\n' "$SRC" "$SRC_SHA"
printf '==> collector %s sha256 %s\n' "$COLLECT" "$(sha256sum "$COLLECT" | cut -d' ' -f1)"

# 1. well-formed input
mkrun "$T/ok" "$SRC"
if bash "$COLLECT" "$T/ok" >"$T/ok.out" 2>&1; then pass "1 collector exit 0 on the Phase 5 raw copy"; else fail "1 collector failed: $(cat "$T/ok.out")"; fi
WANT='127 of the 306 gold rows are labeled `unsure` and are excluded, so these metrics describe only the 179 usable pairs (142 same, 37 different) (raw line 11).'
if grep -q -F -- "$WANT" "$T/ok/derived/summary.md" 2>/dev/null; then pass "1 caveat states 127 of 306 unsure, 179 usable"; else fail "1 caveat sentence on unsure/usable not found"; fi
WANT2='The held-out TEST part has 93 pairs (raw line 12), and only 18 of them are labeled `different` (13 researcher, raw line 16; 5 work, raw line 54)'
if grep -q -F -- "$WANT2" "$T/ok/derived/summary.md" 2>/dev/null; then pass "1 caveat states TEST 93 pairs, 18 different"; else fail "1 caveat sentence on TEST size not found"; fi
if grep -q -F 'That is a hypothesis, not something this run measured' "$T/ok/derived/summary.md" 2>/dev/null; then pass "1 harder-cases statement marked as a hypothesis"; else fail "1 hypothesis marking not found"; fi
if grep -q -F '37 `different` rows in total (raw line 11)' "$T/ok/derived/summary.md" 2>/dev/null; then pass "1 total different count read from raw line 11"; else fail "1 total different count with raw line not found"; fi
if grep -q -F 'Treat these results as exploratory.' "$T/ok/derived/summary.md" 2>/dev/null; then pass "1 results marked exploratory"; else fail "1 exploratory marking not found"; fi

# 2. determinism / no overwrite
if bash "$COLLECT" "$T/ok" >"$T/ok2.out" 2>&1 && grep -q 'byte-identical' "$T/ok2.out"; then pass "2 second collection byte-identical"; else fail "2 second collection: $(cat "$T/ok2.out")"; fi

# 3. missing TEST work confusion line (line 54 of the source) is refused
awk 'NR != 54' "$SRC" >"$T/cut.txt"
mkrun "$T/cut" "$T/cut.txt"
RC=0
bash "$COLLECT" "$T/cut" >"$T/cut.out" 2>&1 || RC=$?
if [ "$RC" -eq 1 ] && [ ! -e "$T/cut/derived" ] && grep -q 'testDifferent_work' "$T/cut.out"; then pass "3 missing TEST work confusion line refused (exit 1, no tables)"; else fail "3 expected exit 1 and no tables, got exit $RC: $(cat "$T/cut.out")"; fi

# 4. modified raw file is refused
mkrun "$T/mod" "$SRC"
printf 'tampered\n' >>"$T/mod/raw/evaluation-raw.txt"
RC=0
bash "$COLLECT" "$T/mod" >"$T/mod.out" 2>&1 || RC=$?
if [ "$RC" -eq 1 ] && [ ! -e "$T/mod/derived" ]; then pass "4 raw file not matching SHA256SUMS refused (exit 1)"; else fail "4 expected exit 1, got exit $RC"; fi

if [ "$FAILS" -eq 0 ]; then
  printf '==> RESULT collector self-test PASS (9 checks)\n'
else
  printf '==> RESULT collector self-test FAIL (%s failing check(s))\n' "$FAILS"
  exit 1
fi
