#!/usr/bin/env bash
# load-tests/experiment-d/selftest/selftest-load-d.sh: OFFLINE self-test of run-load-d.sh and
# collect-load-d.sh. No network: a stub curl (selftest/bin/curl, copied into the work directory)
# is first on PATH, and every target is a loopback URL the stub never connects to.
#
# Usage (from the repository root): bash load-tests/experiment-d/selftest/selftest-load-d.sh [work dir]
#   work dir: a NEW directory for test output (default: a mktemp -d directory). Nothing is written
#   inside the repository.
#
# Covers: cap refusal; overwrite refusal; percentile computation against known values; secret
# non-echo; summary computed from raw lines (including refusal of altered or unlisted raw files);
# readiness refusal; target URL refusal; read-only raw files.
set -uo pipefail
export LC_ALL=C

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd -P)"
D="$(cd "$HERE/.." && pwd -P)"
RUNNER="$D/run-load-d.sh"
COLLECTOR="$D/collect-load-d.sh"
W="${1:-$(mktemp -d)}"
[[ -e "$W" && -n "$(ls -A "$W" 2>/dev/null)" ]] && { echo "work dir not empty: $W" >&2; exit 2; }
mkdir -p "$W/bin" "$W/logs"
cp "$HERE/bin/curl" "$W/bin/curl"; chmod +x "$W/bin/curl"
export PATH="$W/bin:$PATH" STUB_LOG_DIR="$W/logs"
: > "$W/logs/argv.log"; : > "$W/logs/auth.log"

SECRET="SelfTestSecret-7f3a9c2e1b5d"
export STUB_EXPECT_TOKEN="$SECRET"
PASS=0; FAIL=0
ok()   { PASS=$((PASS + 1)); echo "PASS: $*"; }
bad()  { FAIL=$((FAIL + 1)); echo "FAIL: $*"; }
check() { local d="$1"; shift; if "$@"; then ok "$d"; else bad "$d"; fi; }
T="http://127.0.0.1:9"
[[ "$(command -v curl)" == "$W/bin/curl" ]] || { echo "stub curl is not first on PATH" >&2; exit 2; }

# ---- 1. Cap refusal ---------------------------------------------------------------------------
OR="$W/runs-cap"
SELFTEST_TOKEN="$SECRET" bash "$RUNNER" --target "$T" --token-env SELFTEST_TOKEN --out-root "$OR" \
  >"$W/cap1.out" 2>"$W/cap1.err"; rc=$?
check "cap: default plan 1+10+25+50 = 86 > default cap 84 refused with exit 4 (got $rc)" test "$rc" -eq 4
check "cap: refusal message states the planned total and cap" grep -q 'planned total 1 + 10 + 25 + 50 = 86 requests exceeds --max-total-requests 84. Raising the cap is a human decision (load-tests/README.md, "Default cap").$' "$W/cap1.err"
check "cap: nothing created on refusal" test ! -e "$OR"
SELFTEST_TOKEN="$SECRET" bash "$RUNNER" --target "$T" --token-env SELFTEST_TOKEN --out-root "$OR" \
  --levels 1,10 --requests 1,10 --max-total-requests 10 >"$W/cap2.out" 2>"$W/cap2.err"; rc=$?
check "cap: 1+10 = 11 > 10 refused with exit 4 (got $rc)" test "$rc" -eq 4
SELFTEST_TOKEN="$SECRET" bash "$RUNNER" --target "$T" --token-env SELFTEST_TOKEN --out-root "$OR" \
  --levels 1,10 --duration-s 30 --requests 5,40 --max-total-requests 44 >"$W/cap3.out" 2>"$W/cap3.err"; rc=$?
check "cap: duration mode is still bounded by the per-level counts (5+40 = 45 > 44, exit 4; got $rc)" test "$rc" -eq 4
SELFTEST_TOKEN="$SECRET" bash "$RUNNER" --target "$T" --token-env SELFTEST_TOKEN --out-root "$OR" \
  --levels 10 --requests 5 --max-total-requests 84 >"$W/cap4.out" 2>"$W/cap4.err"; rc=$?
check "cap: a level with fewer requests than its concurrency is refused (exit 2; got $rc)" test "$rc" -eq 2
check "cap: no request was sent by any refused plan" test ! -s "$W/logs/argv.log"

# ---- 2. Dry run --------------------------------------------------------------------------------
SELFTEST_TOKEN="$SECRET" bash "$RUNNER" --target "$T" --token-env SELFTEST_TOKEN --out-root "$OR" \
  --max-total-requests 86 --dry-run >"$W/dry.out" 2>"$W/dry.err"; rc=$?
check "dry-run: exit 0 (got $rc), nothing created, nothing sent" test "$rc" -eq 0 -a ! -e "$OR" -a ! -s "$W/logs/argv.log"
check "dry-run: prints the INFERRED cost arithmetic" grep -q 'generation input  86 x 17700 tokens' "$W/dry.out"

# ---- 3. Target and token refusals ---------------------------------------------------------------
SELFTEST_TOKEN="$SECRET" bash "$RUNNER" --target "https://user:pw@example.invalid" --token-env SELFTEST_TOKEN \
  --out-root "$OR" --levels 1 >"$W/url.out" 2>"$W/url.err"; rc=$?
check "target: a URL with user info is refused (exit 2; got $rc)" test "$rc" -eq 2
env -u SELFTEST_TOKEN bash "$RUNNER" --target "$T" --token-env SELFTEST_TOKEN --out-root "$OR" --levels 1 \
  >"$W/tok1.out" 2>"$W/tok1.err"; rc=$?
check "token: unset variable refused (exit 2; got $rc) and named" grep -q 'SELFTEST_TOKEN is not set' "$W/tok1.err"
SELFTEST_TOKEN="short-tok" bash "$RUNNER" --target "$T" --token-env SELFTEST_TOKEN --out-root "$OR" --levels 1 \
  >"$W/tok2.out" 2>"$W/tok2.err"; rc=$?
check "token: short value refused (exit 2; got $rc) without echoing it" test "$rc" -eq 2
check "token: the short value is not in the refusal output" bash -c '! grep -q "short-tok" "$0" "$1"' "$W/tok2.out" "$W/tok2.err"

# ---- 4. Overwrite refusal -----------------------------------------------------------------------
OW="$W/runs-ow"; mkdir -p "$OW/d-20261128T000000Z-ow"; echo "prior run" > "$OW/d-20261128T000000Z-ow/marker"
before="$(cd "$OW" && find . -type f | sort | xargs sha256sum)"
SELFTEST_TOKEN="$SECRET" bash "$RUNNER" --target "$T" --token-env SELFTEST_TOKEN --out-root "$OW" \
  --levels 1 --pause-s 0 --run-id d-20261128T000000Z-ow >"$W/ow.out" 2>"$W/ow.err"; rc=$?
after="$(cd "$OW" && find . -type f | sort | xargs sha256sum)"
check "overwrite: existing run directory refused with exit 5 (got $rc)" test "$rc" -eq 5
check "overwrite: existing directory content unchanged" test "$before" == "$after"
check "overwrite: no request sent" test ! -s "$W/logs/argv.log"

# ---- 5. Readiness refusal is recorded, not hidden ------------------------------------------------
NR="$W/runs-nr"
STUB_READYZ_CODE=503 SELFTEST_TOKEN="$SECRET" bash "$RUNNER" --target "$T" --token-env SELFTEST_TOKEN \
  --out-root "$NR" --levels 1 --run-id d-20261128T000001Z-nr >"$W/nr.out" 2>"$W/nr.err"; rc=$?
check "readyz 503: refused with exit 6 (got $rc)" test "$rc" -eq 6
check "readyz 503: preflight recorded with status refused-not-ready" bash -c \
  'grep -q "	503	" "$0/raw/preflight.tsv" && grep -q "refused-not-ready" "$0/run-end.json" && (cd "$0/raw" && sha256sum -c --quiet SHA256SUMS)' "$NR/d-20261128T000001Z-nr"
check "readyz 503: no query sent" test ! -s "$W/logs/auth.log"

# ---- 6. End-to-end run against the stub ---------------------------------------------------------
E="$W/runs-e2e"; RID="d-20261128T000002Z-e2e"; R="$E/$RID"
SELFTEST_TOKEN="$SECRET" bash "$RUNNER" --target "$T" --token-env SELFTEST_TOKEN --out-root "$E" \
  --levels 1,3 --requests 6,9 --max-total-requests 15 --pause-s 0 --run-id "$RID" >"$W/e2e.out" 2>"$W/e2e.err"; rc=$?
check "e2e: exit 0 (got $rc)" test "$rc" -eq 0
check "e2e: raw SHA256SUMS verifies" bash -c 'cd "$0/raw" && sha256sum -c --quiet --strict SHA256SUMS' "$R"
check "e2e: RECORD-SHA256SUMS verifies" bash -c 'cd "$0" && sha256sum -c --quiet --strict RECORD-SHA256SUMS' "$R"
check "e2e: 15 raw request lines (6 + 9)" test "$(cat "$R"/raw/requests-*.tsv | grep -vc '^#')" -eq 15
check "e2e: every raw line has UTC start and end timestamps" bash -c \
  '! cat "$0"/raw/requests-*.tsv | grep -v "^#" | awk -F"\t" "\$6 !~ /^[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9:.]+Z\$/ || \$7 !~ /Z\$/" | grep -q .' "$R"
check "e2e: run record has commit, question sha256 and levels" bash -c \
  'grep -q "\"gitCommit\": \"[0-9a-f]\{40\}\"" "$0" && grep -q "\"questionSetSha256\": \"[0-9a-f]\{64\}\"" "$0" && grep -q "\"levels\": \[1,3\]" "$0"' "$R/run-record.json"
if [[ ! -f "$R/raw/levels.tsv" ]]; then bad "e2e: raw files read-only (raw/levels.tsv missing)"
elif [[ -w "$R/raw/levels.tsv" ]] || ls "$R"/raw/requests-*.tsv | while read -r f; do [[ -w "$f" ]] && echo w; done | grep -q w; then
  bad "e2e: raw files read-only (platform did not honour chmod a-w)"
else ok "e2e: raw files read-only (levels.tsv and every requests file not writable)"; fi
# Expected from the stub's rule: level 1 s=0..5 -> 503 at s=3; ok 10,20,30,50,60 ms.
#                                level 3 s=0..8 -> timeout s=6; 503 s=3,8; ok 10,20,30,50,60,80 ms.
row() { awk -F'\t' -v L="$1" 'NR > 1 && $1 == L { print $3, $4, $5, $6, $7, $11, $12, $13 }' "$R/derived/summary.tsv"; }
check "e2e summary level 1: sent 6 ok 5 errors 1 rate 0.1667 timeouts 0 p50 30 p95 60 p99 60 (got: $(row 1))" \
  test "$(row 1)" == "6 5 1 0.1667 0 30.0 60.0 60.0"
check "e2e summary level 3: sent 9 ok 6 errors 3 rate 0.3333 timeouts 1 p50 30 p95 80 p99 80 (got: $(row 3))" \
  test "$(row 3)" == "9 6 3 0.3333 1 30.0 80.0 80.0"
check "e2e errors: level 3 http_503 x2 and timeout x1" bash -c \
  'grep -q "^3	http_503	2	0.2222$" "$0" && grep -q "^3	timeout	1	0.1111$" "$0" && grep -q "^1	http_503	1	0.1667$" "$0"' "$R/derived/errors.tsv"
check "e2e: error code token kept from the 503 body" bash -c 'cat "$0"/raw/requests-*.tsv | grep -q "	503	0.002	overloaded$"' "$R"

# ---- 7. Secret non-echo ------------------------------------------------------------------------
check "secret: auth header delivered on stdin config for all 15 queries" \
  test "$(grep -c '^yes$' "$W/logs/auth.log")" -eq 15 -a "$(grep -c '^no$' "$W/logs/auth.log")" -eq 0
check "secret: token not on any curl command line" bash -c '! grep -qF "$0" "$1"' "$SECRET" "$W/logs/argv.log"
check "secret: token in no file anywhere under the work dir (run dirs, raw, records, logs)" bash -c '! grep -rqF "$0" "$1"' "$SECRET" "$W"
check "secret: token not in runner stdout or stderr" bash -c '! grep -qF "$0" "$1"/*.out "$1"/*.err' "$SECRET" "$W"

# ---- 8. Percentiles and summary from hand-written raw lines --------------------------------------
P="$W/pct/run"; mkdir -p "$P/raw"
{
  printf '#level\tplanned\tduration_s\tstart_utc\tend_utc\tstart_ms\tend_ms\tstatus\n'
  printf '7\t105\t-\t2026-11-28T00:00:00.000Z\t2026-11-28T00:00:10.000Z\t1000000\t1010000\tcomplete\n'
  printf '2\t10\t-\t2026-11-28T00:01:00.000Z\t2026-11-28T00:01:04.000Z\t2000000\t2004000\tcomplete\n'
  printf '9\t3\t-\t2026-11-28T00:02:00.000Z\t2026-11-28T00:02:01.000Z\t3000000\t3001000\tinterrupted\n'
} > "$P/raw/levels.tsv"
line() { printf '%s\t0\t%s\t0\tr-%s\t2026-11-28T00:00:00.000Z\t2026-11-28T00:00:00.100Z\t1\t2\t%s\t%s\t%s\t%s\n' "$1" "$2" "$2" "$3" "$4" "$5" "$6"; }
{
  printf '#header\n'
  for i in $(seq 0 99); do v=$(( (i * 37) % 100 + 1 )); line 7 "$i" 0 200 "$(awk -v v="$v" 'BEGIN { printf "%.3f", v / 1000 }')" -; done
  line 7 100 28 000 35.000 -; line 7 101 28 000 35.000 -
  line 7 102 0 503 0.001 overloaded; line 7 103 0 503 0.001 overloaded; line 7 104 0 503 0.001 overloaded
  for v in 100 30 90 10 80 20 70 40 60 50; do line 2 "$v" 0 200 "$(awk -v v="$v" 'BEGIN { printf "%.3f", v / 1000 }')" -; done
  line 9 0 7 000 0.000 -; line 9 1 0 504 30.001 upstream_timeout; line 9 2 0 502 0.5 downstream_failure
} > "$P/raw/requests-c7-w0.tsv"
(cd "$P/raw" && sha256sum levels.tsv requests-c7-w0.tsv > SHA256SUMS)
bash "$COLLECTOR" "$P" >"$W/pct.out" 2>&1; rc=$?
check "collector: exit 0 on hand-written raw (got $rc)" test "$rc" -eq 0
prow() { awk -F'\t' -v L="$1" 'NR > 1 && $1 == L { print $3, $4, $5, $6, $7, $8, $9, $10, $11, $12, $13, $14, $15, $16 }' "$P/derived/summary.tsv"; }
# All responses = the 100 ok values plus three 503s at 1 ms: n = 103, sorted 1,1,1,1,2,...,100, so
# rank k >= 4 holds k - 3: p50 rank 52 -> 49, p95 rank 98 -> 95, p99 rank 102 -> 99.
check "percentiles 1..100 ms (nearest rank): p50 50 p95 95 p99 99; all-responses p50 49 p95 95 p99 99; sent 105 ok 100 rate 0.0476 timeouts 2 wall 10 s 10.000/s 10.300/s (got: $(prow 7))" \
  test "$(prow 7)" == "105 100 5 0.0476 2 10.000 10.000 10.300 50.0 95.0 99.0 49.0 95.0 99.0"
check "percentiles 10..100 ms step 10: p50 50 p95 100 p99 100 (got: $(prow 2))" \
  test "$(prow 2)" == "10 10 0 0.0000 0 4.000 2.500 2.500 50.0 100.0 100.0 50.0 100.0 100.0"
check "no ok request: ok percentiles are '-' (NO RESULT), interrupted level kept (got: $(prow 9))" \
  test "$(prow 9)" == "3 0 3 1.0000 0 1.000 0.000 2.000 - - - 500.0 30001.0 30001.0"
check "summary.md marks NO RESULT and the interrupted status" bash -c 'grep -q "NO RESULT" "$0" && grep -q "interrupted" "$0"' "$P/derived/summary.md"
check "errors: level 9 broken down as curl_exit_7, http_502, http_504" bash -c \
  'grep -q "^9	curl_exit_7	1	0.3333$" "$0" && grep -q "^9	http_502	1	0.3333$" "$0" && grep -q "^9	http_504	1	0.3333$" "$0" && grep -q "^7	timeout	2	0.0190$" "$0" && grep -q "^7	http_503	3	0.0286$" "$0"' "$P/derived/errors.tsv"
bash "$COLLECTOR" "$P" >"$W/pct2.out" 2>&1; rc=$?
check "collector: refuses to overwrite derived/ (exit 3; got $rc)" test "$rc" -eq 3
bash "$COLLECTOR" "$P" --out "$W/pct/rederived" >/dev/null 2>&1
check "collector: re-derivation into a fresh directory is byte-identical" bash -c \
  'for f in summary.tsv errors.tsv summary.md; do cmp -s "$0/derived/$f" "$1/$f" || exit 1; done' "$P" "$W/pct/rederived"
# Tampered raw: same files, one latency changed after hashing.
cp -r "$P" "$W/pct/tampered"; rm -rf "$W/pct/tampered/derived"; chmod -R u+w "$W/pct/tampered"
sed -i 's/\t0\.050\t-$/\t0.051\t-/' "$W/pct/tampered/raw/requests-c7-w0.tsv"
bash "$COLLECTOR" "$W/pct/tampered" >"$W/tamper.out" 2>&1; rc=$?
check "collector: altered raw line refused (exit 3; got $rc)" test "$rc" -eq 3 -a ! -e "$W/pct/tampered/derived"
cp -r "$P" "$W/pct/extra"; rm -rf "$W/pct/extra/derived"; chmod -R u+w "$W/pct/extra"
printf '#x\n7\t0\t999\t0\tr\ta\tb\t1\t2\t0\t200\t0.001\t-\n' > "$W/pct/extra/raw/requests-c7-w1.tsv"
bash "$COLLECTOR" "$W/pct/extra" >"$W/extra.out" 2>&1; rc=$?
check "collector: unlisted raw requests file refused (exit 3; got $rc)" test "$rc" -eq 3
# The e2e summary equals an independent count over its raw lines.
indep="$(cat "$R"/raw/requests-*.tsv | grep -v '^#' | awk -F'\t' '{ s[$1]++; if ($10 == 0 && $11 == 200) o[$1]++ } END { for (l in s) print l, s[l], o[l] + 0 }' | sort)"
fromsum="$(awk -F'\t' 'NR > 1 { print $1, $3, $4 }' "$R/derived/summary.tsv" | sort)"
check "e2e: summary sent/ok equal an independent count of the raw lines" test "$indep" == "$fromsum"

echo
echo "selftest-load-d: $PASS passed, $FAIL failed (work dir: $W)"
(( FAIL == 0 ))
