#!/usr/bin/env bash
# load-tests/experiment-d/selftest/selftest-load-d.sh: OFFLINE self-test of run-load-d.sh and
# collect-load-d.sh. No network: a stub curl (selftest/bin/curl) and a logging git wrapper
# (selftest/bin/git, which runs the real git) are copied into the work directory and put first on
# PATH, and every target is a loopback URL the stub never connects to.
#
# Usage (from the repository root): bash load-tests/experiment-d/selftest/selftest-load-d.sh [work dir]
#   work dir: a NEW empty directory for test output, outside the repository (refused, exit 2,
#   when it resolves inside it; default: a mktemp -d directory). Nothing is
#   written inside the repository.
#
# Covers: query and scale caps (burst plus idle trickle; runner and manifest bounds, INFERRED
# worst-case cost against max_cost_usd, planned run time against max_runtime_minutes); a trickle
# rate not below the target refused; the idle trickle's pacing, count, phase window and separate
# derived rows; --token-env names the runner uses itself refused;
# --graph-run-id validation and normalization; dry run; target and token refusals;
# overwrite refusal; readiness refusal; an end-to-end query + scale stub run (hashes, read-only raw
# files, UTC timestamps, run record, phase windows, summary and error breakdown against values
# derived by hand); --cacert and --connect-to (dry-run print of the pem path and sha256 and the
# spec, malformed or non-matching --connect-to and non-PEM --cacert refused, both passed to every
# curl call of a stub run and recorded in run-record.json, absent by default); a scale-only run
# without any token; /healthz carries no token; an unexpected
# failure after the run directory exists (EXIT trap: status failed, hashes written); TERM during
# the scale idle period and during a pause between levels (prompt exit 130, status interrupted);
# the token absent from every child environment (git wrapper and curl stub logs, with positive
# controls), from every argv, file and output; nearest-rank percentiles; collector refusals.
set -uo pipefail
export LC_ALL=C
unset SELFTEST_TOKEN

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd -P)"
D="$(cd "$HERE/.." && pwd -P)"
RUNNER="$D/run-load-d.sh"
COLLECTOR="$D/collect-load-d.sh"
REPO="$(cd "$D/../.." && pwd -P)"
# real_path <path>: the physical path of <path>, which need not exist yet (its nearest existing
# ancestor is resolved with pwd -P and the rest is appended). Creates nothing.
real_path() {
  local p="$1" rest=""
  [[ "$p" == /* ]] || p="$PWD/$p"
  while [[ ! -d "$p" ]]; do rest="/${p##*/}$rest"; p="${p%/*}"; [[ -n "$p" ]] || p="/"; done
  printf '%s%s\n' "$(cd "$p" && pwd -P)" "$rest"
}
if [[ -n "${1:-}" ]]; then
  # A user-supplied work dir must lie outside the repository (compared case-insensitively, for
  # Windows file systems); checked before anything is created.
  WR="$(real_path "$1")"
  case "$WR/" in */./* | */../*) echo "work dir has '.' or '..' after a component that does not exist: $1" >&2; exit 2 ;; esac
  case "${WR,,}/" in "${REPO,,}"/*) echo "work dir is inside the repository ($REPO): $1" >&2; exit 2 ;; esac
fi
[[ "${SELFTEST_LOAD_D_WORKDIR_CHECK_ONLY:-}" == 1 ]] && { echo "work dir check passed: ${1:-<mktemp>}"; exit 0; }
W="${1:-$(mktemp -d)}"
[[ -e "$W" && -n "$(ls -A "$W" 2>/dev/null)" ]] && { echo "work dir not empty: $W" >&2; exit 2; }
mkdir -p "$W/bin" "$W/logs" "$W/ctl" "$W/failbin"
W="$(cd "$W" && pwd -P)"
REAL_GIT="$(command -v git)" || { echo "git not found" >&2; exit 2; }
cp "$HERE/bin/curl" "$W/bin/curl"; cp "$HERE/bin/git" "$W/bin/git"; chmod +x "$W/bin/curl" "$W/bin/git"
printf '#!/usr/bin/env bash\necho "mktemp: injected failure (selftest)" >&2\nexit 1\n' > "$W/failbin/mktemp"
chmod +x "$W/failbin/mktemp"
export PATH="$W/bin:$PATH" STUB_LOG_DIR="$W/logs" STUB_REAL_GIT="$REAL_GIT" STUB_TOKEN_ENV_NAME="SELFTEST_TOKEN"
: > "$W/logs/argv.log"; : > "$W/logs/auth.log"; : > "$W/logs/env.log"; : > "$W/logs/git-env.log"; : > "$W/logs/healthz.log"

SECRET="SelfTestSecret-7f3a9c2e1b5d"
export STUB_EXPECT_TOKEN="$SECRET"
PASS=0; FAIL=0
ok()   { PASS=$((PASS + 1)); echo "PASS: $*"; }
bad()  { FAIL=$((FAIL + 1)); echo "FAIL: $*"; }
check() { local d="$1"; shift; if "$@"; then ok "$d"; else bad "$d"; fi; }
nlines() { cat "$@" 2>/dev/null | grep -vc '^#'; }
T="http://127.0.0.1:9"
HEX="0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
GR="run:$HEX"
rn() { bash "$RUNNER" --graph-run-id "$GR" "$@"; }
[[ "$(command -v curl)" == "$W/bin/curl" ]] || { echo "stub curl is not first on PATH" >&2; exit 2; }
[[ "$(command -v git)" == "$W/bin/git" ]] || { echo "git wrapper is not first on PATH" >&2; exit 2; }
# Manifests for the bound tests (copies of the real one with one field changed).
M="$D/manifest.txt"
sed 's/^max_cost_usd: .*/max_cost_usd: 0.01/' "$M" > "$W/m-cost.txt"
sed 's/^max_requests: .*/max_requests: 20/' "$M" > "$W/m-req.txt"
sed 's/^scale_max_requests: .*/scale_max_requests: 10/' "$M" > "$W/m-scale.txt"
grep -v '^scale_max_requests:' "$M" > "$W/m-noscale.txt"
sed 's/^max_runtime_minutes: .*/max_runtime_minutes: 2/' "$M" > "$W/m-rt.txt"
grep -v '^max_runtime_minutes:' "$M" > "$W/m-nort.txt"

# ---- 0. Positive controls: the env probes do detect a token that is present --------------------
SELFTEST_TOKEN="$SECRET" STUB_LOG_DIR="$W/ctl" "$W/bin/git" --version >/dev/null 2>&1
SELFTEST_TOKEN="$SECRET" STUB_LOG_DIR="$W/ctl" "$W/bin/curl" --version >/dev/null 2>&1
check "control: git wrapper reports 'present' when the token is in its environment" grep -qx present "$W/ctl/git-env.log"
check "control: curl stub reports 'present' when the token is in its environment" grep -qx present "$W/ctl/env.log"
rm -rf "$W/ctl"

# ---- 1. Query cap ---------------------------------------------------------------------------------
OR="$W/runs-cap"
SELFTEST_TOKEN="$SECRET" rn --target "$T" --token-env SELFTEST_TOKEN --out-root "$OR" --dry-run \
  >"$W/cap0.out" 2>"$W/cap0.err"; rc=$?
check "cap: default plan levels 1,10 x 6 + 20 = 26 fits the default cap 26 and the manifest (dry run exit 0; got $rc)" test "$rc" -eq 0
check "cap: dry run states cap 26 and the manifest max_requests" grep -q 'levels 1 10; requests 6 + 20 = 26 (cap 26, manifest max_requests 26)' "$W/cap0.out"
SELFTEST_TOKEN="$SECRET" rn --target "$T" --token-env SELFTEST_TOKEN --out-root "$OR" \
  --max-total-requests 25 >"$W/cap1.out" 2>"$W/cap1.err"; rc=$?
check "cap: 26 > --max-total-requests 25 refused with exit 4 (got $rc)" test "$rc" -eq 4
check "cap: refusal message states the planned total and cap" grep -q 'planned total 6 + 20 = 26 requests exceeds --max-total-requests 25. Raising the cap is a human decision (load-tests/README.md, "Default cap").$' "$W/cap1.err"
check "cap: nothing created on refusal" test ! -e "$OR"
SELFTEST_TOKEN="$SECRET" rn --target "$T" --token-env SELFTEST_TOKEN --out-root "$OR" \
  --max-total-requests 27 >"$W/cap1b.out" 2>"$W/cap1b.err"; rc=$?
check "cap: --max-total-requests above the hard maximum 26 (= the cost cap) refused (exit 2; got $rc)" test "$rc" -eq 2
SELFTEST_TOKEN="$SECRET" rn --target "$T" --token-env SELFTEST_TOKEN --out-root "$OR" \
  --levels 1,10 --requests 1,10 --max-total-requests 10 >"$W/cap2.out" 2>"$W/cap2.err"; rc=$?
check "cap: 1+10 = 11 > 10 refused with exit 4 (got $rc)" test "$rc" -eq 4
SELFTEST_TOKEN="$SECRET" rn --target "$T" --token-env SELFTEST_TOKEN --out-root "$OR" \
  --levels 1,10 --duration-s 30 --requests 5,20 --max-total-requests 24 >"$W/cap3.out" 2>"$W/cap3.err"; rc=$?
check "cap: duration mode is still bounded by the per-level counts (5+20 = 25 > 24, exit 4; got $rc)" test "$rc" -eq 4
SELFTEST_TOKEN="$SECRET" rn --target "$T" --token-env SELFTEST_TOKEN --out-root "$OR" \
  --levels 10 --requests 5 >"$W/cap4.out" 2>"$W/cap4.err"; rc=$?
check "cap: a level with fewer requests than its concurrency is refused (exit 2; got $rc)" test "$rc" -eq 2
SELFTEST_TOKEN="$SECRET" rn --target "$T" --token-env SELFTEST_TOKEN --out-root "$OR" \
  --levels 1,1 --requests 1,1 --dry-run >"$W/cap4b.out" 2>"$W/cap4b.err"; rc=$?
check "levels: a repeated level (raw files would be overwritten) is refused (exit 2; got $rc)" \
  bash -c '[[ $0 -eq 2 ]] && grep -q "entry 1 is repeated" "$1"' "$rc" "$W/cap4b.err"
SELFTEST_TOKEN="$SECRET" rn --target "$T" --token-env SELFTEST_TOKEN --out-root "$OR" \
  --levels 25 --dry-run >"$W/cap4c.out" 2>"$W/cap4c.err"; rc=$?
check "levels: --levels without --requests is refused, naming the rule (exit 2; got $rc)" \
  bash -c '[[ $0 -eq 2 ]] && grep -q "needs --requests" "$1"' "$rc" "$W/cap4c.err"
SELFTEST_TOKEN="$SECRET" rn --target "$T" --token-env SELFTEST_TOKEN --out-root "$OR" \
  --phases query,scale --levels 25 --requests 25 --dry-run >"$W/cap4d.out" 2>"$W/cap4d.err"; rc=$?
check "levels: the documented alternative --levels 25 --requests 25 fits the cap and the manifest (worst case 7.5070; got exit $rc)" \
  bash -c '[[ $0 -eq 0 ]] && grep -q "^WORST-CASE TOTAL    7.5070 USD; first-attempt total 0.9669 USD$" "$1"' "$rc" "$W/cap4d.out"
SELFTEST_TOKEN="$SECRET" rn --target "$T" --token-env SELFTEST_TOKEN --out-root "$OR" \
  --manifest "$W/m-req.txt" >"$W/cap5.out" 2>"$W/cap5.err"; rc=$?
check "cap: 26 > manifest max_requests 20 refused (exit 4; got $rc)" bash -c '[[ $0 -eq 4 ]] && grep -q "exceed the manifest max_requests 20" "$1"' "$rc" "$W/cap5.err"
SELFTEST_TOKEN="$SECRET" rn --target "$T" --token-env SELFTEST_TOKEN --out-root "$OR" \
  --manifest "$W/m-cost.txt" >"$W/cap6.out" 2>"$W/cap6.err"; rc=$?
check "cost: INFERRED worst case > manifest max_cost_usd 0.01 refused (exit 4; got $rc)" bash -c '[[ $0 -eq 4 ]] && grep -q "exceeds the manifest max_cost_usd 0.01" "$1"' "$rc" "$W/cap6.err"
SELFTEST_TOKEN="$SECRET" rn --target "$T" --token-env SELFTEST_TOKEN --out-root "$OR" --phases query,scale --dry-run \
  >"$W/cap7.out" 2>"$W/cap7.err"; rc=$?
check "cost: the real manifest's max_cost_usd covers the default query,scale worst case (dry run exit 0; got $rc)" test "$rc" -eq 0
check "cost: default query,scale worst case 7.8087 USD (<= 8 USD decision), first attempts 1.0071 USD" \
  grep -q '^WORST-CASE TOTAL    7.8087 USD; first-attempt total 1.0071 USD$' "$W/cap7.out"
check "cost: the manifest max_cost_usd is 7.81 and the default worst case fits under 8 USD" bash -c \
  'grep -qx "max_cost_usd: 7.81" "$0" && awk "BEGIN { exit !(7.8087 <= 7.81 && 7.81 <= 8) }"' "$M"
SELFTEST_TOKEN="$SECRET" rn --target "$T" --token-env SELFTEST_TOKEN --out-root "$OR" --levels 50 --requests 50 \
  --dry-run >"$W/cap9.out" 2>"$W/cap9.err"; rc=$?
check "cap: a level of 50 (above the hard maximum 26) is refused (exit 2; got $rc)" test "$rc" -eq 2
rn --target "$T" --out-root "$OR" --manifest "$W/m-noscale.txt" --dry-run >"$W/cap8.out" 2>"$W/cap8.err"; rc=$?
check "manifest: no scale_max_requests field refused (exit 2; got $rc)" test "$rc" -eq 2
check "runtime: dry run of the default query,scale plan states 3010 s = 51 min against max_runtime_minutes 60" \
  grep -q 'planned run time 3010 s = 51 min (preflight 10 s + query 290 s + scale 2710 s; manifest max_runtime_minutes 60)' "$W/cap7.out"
rn --target "$T" --out-root "$OR" --manifest "$W/m-rt.txt" --dry-run >"$W/rt1.out" 2>"$W/rt1.err"; rc=$?
check "runtime: default query plan 300 s = 5 min > manifest max_runtime_minutes 2 refused (exit 4; got $rc)" \
  bash -c '[[ $0 -eq 4 ]] && grep -q "planned run time 5 min exceeds the manifest max_runtime_minutes 2" "$1"' "$rc" "$W/rt1.err"
rn --target "$T" --out-root "$OR" --manifest "$W/m-nort.txt" --dry-run >"$W/rt2.out" 2>"$W/rt2.err"; rc=$?
check "manifest: no max_runtime_minutes field refused (exit 2; got $rc)" test "$rc" -eq 2
check "cap: no request was sent by any refused plan" test ! -s "$W/logs/argv.log"

# ---- 2. Scale cap --------------------------------------------------------------------------------
rn --target "$T" --out-root "$OR" --phases scale --scale-rate-per-min 600 --scale-duration-s 1800 \
  >"$W/sc1.out" 2>"$W/sc1.err"; rc=$?
check "scale cap: 18000 burst + 60 idle trickle = 18060 > --scale-max-requests 1860 refused (exit 4; got $rc)" \
  bash -c '[[ $0 -eq 4 ]] && grep -q "600/min x 1800 s = 18000 burst + 2/min x 1800 s = 60 idle = 18060 requests exceeds --scale-max-requests 1860" "$1"' "$rc" "$W/sc1.err"
rn --target "$T" --out-root "$OR" --phases scale --scale-rate-per-min 60 --scale-duration-s 30 \
  --scale-max-requests 89 >"$W/sc1b.out" 2>"$W/sc1b.err"; rc=$?
check "scale cap: the idle trickle counts toward the cap (30 burst + 60 trickle = 90 > 89, exit 4; got $rc)" \
  bash -c '[[ $0 -eq 4 ]] && grep -q "= 90 requests exceeds --scale-max-requests 89" "$1"' "$rc" "$W/sc1b.err"
rn --target "$T" --out-root "$OR" --phases scale --scale-rate-per-min 60 --scale-duration-s 30 \
  --scale-max-requests 90 --dry-run >"$W/sc1c.out" 2>"$W/sc1c.err"; rc=$?
check "scale cap: 30 burst + 60 trickle = 90 <= 90 accepted (dry run exit 0; got $rc)" test "$rc" -eq 0
rn --target "$T" --out-root "$OR" --phases scale --scale-rate-per-min 60 --scale-duration-s 20 \
  --manifest "$W/m-scale.txt" >"$W/sc2.out" 2>"$W/sc2.err"; rc=$?
check "scale cap: 20 burst + 60 trickle = 80 > manifest scale_max_requests 10 refused (exit 4; got $rc)" \
  bash -c '[[ $0 -eq 4 ]] && grep -q "planned 80 scale requests exceed the manifest scale_max_requests 10" "$1"' "$rc" "$W/sc2.err"
rn --target "$T" --out-root "$OR" --phases scale --scale-idle-rate-per-min 20 --dry-run >"$W/sc2b.out" 2>"$W/sc2b.err"; rc=$?
check "scale: an idle trickle not below the target value (20 >= 20) is refused (exit 2; got $rc)" \
  bash -c '[[ $0 -eq 2 ]] && grep -q "must be below --scale-target-value 20" "$1"' "$rc" "$W/sc2b.err"
rn --target "$T" --out-root "$OR" --phases scale --scale-max-requests 3601 >"$W/sc3.out" 2>"$W/sc3.err"; rc=$?
check "scale cap: --scale-max-requests above the hard maximum 3600 refused (exit 2; got $rc)" test "$rc" -eq 2
rn --target "$T" --out-root "$OR" --phases scale --dry-run >"$W/sc4.out" 2>"$W/sc4.err"; rc=$?
check "scale dry run: defaults burst 1800 + trickle 60 = 1860 (cap 1860, manifest 1860), 3 tasks expected (exit 0; got $rc)" \
  bash -c '[[ $0 -eq 0 ]] && grep -q "burst 120/min for 900 s = 1800 requests, 4 workers, then idle 1800 s with a 2/min trickle = 60 requests; total 1860 (cap 1860, manifest scale_max_requests 1860); target value 20/target/min; scale-out expected: true (ceil(120 / 20) capped at 3 = 3 tasks, INFERRED)" "$1"' "$rc" "$W/sc4.out"
check "scale dry run: cost line counts burst and trickle" grep -q 'scale phase, 1860 GET /healthz requests = 1800 burst + 60 idle trickle' "$W/sc4.out"
check "scale: nothing created and nothing sent by the refusals and dry runs" test ! -e "$OR" -a ! -s "$W/logs/argv.log"

# ---- 3. --graph-run-id ----------------------------------------------------------------------------
bash "$RUNNER" --target "$T" --out-root "$OR" --dry-run >"$W/g1.out" 2>"$W/g1.err"; rc=$?
check "graph run id: missing is refused (exit 2; got $rc)" bash -c '[[ $0 -eq 2 ]] && grep -q -- "--graph-run-id is required" "$1"' "$rc" "$W/g1.err"
bash "$RUNNER" --graph-run-id "run:${HEX^^}" --target "$T" --out-root "$OR" --dry-run >"$W/g2.out" 2>"$W/g2.err"; rc=$?
check "graph run id: upper-case hex refused (exit 2; got $rc)" test "$rc" -eq 2
bash "$RUNNER" --graph-run-id "run:${HEX:1}" --target "$T" --out-root "$OR" --dry-run >"$W/g3.out" 2>"$W/g3.err"; rc=$?
check "graph run id: 63 hex digits refused (exit 2; got $rc)" test "$rc" -eq 2
bash "$RUNNER" --graph-run-id "run_$HEX" --target "$T" --out-root "$OR" --dry-run >"$W/g4.out" 2>"$W/g4.err"; rc=$?
check "graph run id: a separator other than ':' or '-' refused (exit 2; got $rc)" test "$rc" -eq 2
bash "$RUNNER" --graph-run-id "run-$HEX" --target "$T" --out-root "$OR" --dry-run >"$W/g5.out" 2>"$W/g5.err"; rc=$?
check "graph run id: run-<hex> accepted (exit 0; got $rc)" bash -c '[[ $0 -eq 0 ]] && grep -q "graph run run-$1;" "$2"' "$rc" "$HEX" "$W/g5.out"
check "graph run id: nothing created by the dry runs" test ! -e "$OR"

# ---- 4. Dry run ------------------------------------------------------------------------------------
SELFTEST_TOKEN="$SECRET" rn --target "$T" --token-env SELFTEST_TOKEN --out-root "$OR" \
  --dry-run >"$W/dry.out" 2>"$W/dry.err"; rc=$?
check "dry-run: exit 0 (got $rc), nothing created, nothing sent" test "$rc" -eq 0 -a ! -e "$OR" -a ! -s "$W/logs/argv.log"
check "dry-run: prints the INFERRED cost arithmetic" grep -q 'generation input  26 x 17700 tokens' "$W/dry.out"

# ---- 5. Target and token refusals -------------------------------------------------------------------
SELFTEST_TOKEN="$SECRET" rn --target "https://user:pw@example.invalid" --token-env SELFTEST_TOKEN \
  --out-root "$OR" --levels 1 --requests 1 >"$W/url.out" 2>"$W/url.err"; rc=$?
check "target: a URL with user info is refused (exit 2; got $rc)" test "$rc" -eq 2
rn --target "$T" --token-env SELFTEST_TOKEN --out-root "$OR" --levels 1 --requests 1 \
  >"$W/tok1.out" 2>"$W/tok1.err"; rc=$?
check "token: unset variable refused (exit 2; got $rc) and named" bash -c '[[ $0 -eq 2 ]] && grep -q "SELFTEST_TOKEN is not set" "$1"' "$rc" "$W/tok1.err"
SELFTEST_TOKEN="short-tok" rn --target "$T" --token-env SELFTEST_TOKEN --out-root "$OR" --levels 1 --requests 1 \
  >"$W/tok2.out" 2>"$W/tok2.err"; rc=$?
check "token: short value refused (exit 2; got $rc) without echoing it" test "$rc" -eq 2
check "token: the short value is not in the refusal output" bash -c '! grep -q "short-tok" "$0" "$1"' "$W/tok2.out" "$W/tok2.err"
for nm in TOKEN TOKEN_ENV TOKEN_STATE TOKEN_CFG; do
  env "$nm=$SECRET" bash "$RUNNER" --graph-run-id "$GR" --target "$T" --token-env "$nm" --out-root "$OR" --levels 1 --requests 1 \
    --dry-run >"$W/tok3-$nm.out" 2>"$W/tok3-$nm.err"; rc=$?
  check "token: --token-env $nm (a name the runner uses itself) refused (exit 2; got $rc)" \
    bash -c '[[ $0 -eq 2 ]] && grep -q "is a name the runner uses itself" "$1"' "$rc" "$W/tok3-$nm.err"
done
check "token: nothing created by the token refusals" test ! -e "$OR"

# ---- 6. Overwrite refusal ---------------------------------------------------------------------------
OW="$W/runs-ow"; mkdir -p "$OW/d-20261128T000000Z-ow"; echo "prior run" > "$OW/d-20261128T000000Z-ow/marker"
before="$(cd "$OW" && find . -type f | sort | xargs sha256sum)"
SELFTEST_TOKEN="$SECRET" rn --target "$T" --token-env SELFTEST_TOKEN --out-root "$OW" \
  --levels 1 --requests 1 --pause-s 0 --run-id d-20261128T000000Z-ow >"$W/ow.out" 2>"$W/ow.err"; rc=$?
after="$(cd "$OW" && find . -type f | sort | xargs sha256sum)"
check "overwrite: existing run directory refused with exit 5 (got $rc)" test "$rc" -eq 5
check "overwrite: existing directory content unchanged" test "$before" == "$after"
check "overwrite: no request sent" test ! -s "$W/logs/argv.log"

# ---- 7. Readiness refusal is recorded, not hidden ----------------------------------------------------
NR="$W/runs-nr"
STUB_READYZ_CODE=503 SELFTEST_TOKEN="$SECRET" rn --target "$T" --token-env SELFTEST_TOKEN \
  --out-root "$NR" --levels 1 --requests 1 --run-id d-20261128T000001Z-nr >"$W/nr.out" 2>"$W/nr.err"; rc=$?
check "readyz 503: refused with exit 6 (got $rc)" test "$rc" -eq 6
check "readyz 503: preflight recorded with status refused-not-ready" bash -c \
  'grep -q "	503	" "$0/raw/preflight.tsv" && grep -q "refused-not-ready" "$0/run-end.json" && (cd "$0/raw" && sha256sum -c --quiet SHA256SUMS)' "$NR/d-20261128T000001Z-nr"
check "readyz 503: no query sent" test ! -s "$W/logs/auth.log"

# ---- 8. End-to-end run against the stub: query then scale --------------------------------------------
E="$W/runs-e2e"; RID="d-20261128T000002Z-e2e"; R="$E/$RID"
SELFTEST_TOKEN="$SECRET" bash "$RUNNER" --graph-run-id "run-$HEX" --target "$T" --token-env SELFTEST_TOKEN \
  --out-root "$E" --phases query,scale --levels 1,3 --requests 6,9 --max-total-requests 15 --pause-s 0 \
  --scale-rate-per-min 60 --scale-duration-s 4 --scale-idle-s 8 --scale-idle-rate-per-min 15 --scale-workers 2 \
  --run-id "$RID" >"$W/e2e.out" 2>"$W/e2e.err"; rc=$?
check "e2e: exit 0 (got $rc)" test "$rc" -eq 0
check "e2e: raw SHA256SUMS verifies" bash -c 'cd "$0/raw" && sha256sum -c --quiet --strict SHA256SUMS' "$R"
check "e2e: RECORD-SHA256SUMS verifies" bash -c 'cd "$0" && sha256sum -c --quiet --strict RECORD-SHA256SUMS' "$R"
check "e2e: 15 raw request lines (6 + 9)" test "$(nlines "$R"/raw/requests-*.tsv)" -eq 15
check "e2e: every raw line has UTC start and end timestamps" bash -c \
  '! cat "$0"/raw/requests-*.tsv | grep -v "^#" | awk -F"\t" "\$6 !~ /^[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9:.]+Z\$/ || \$7 !~ /Z\$/" | grep -q .' "$R"
check "e2e: run record has commit, question sha256 and levels" bash -c \
  'grep -q "\"gitCommit\": \"[0-9a-f]\{40\}\"" "$0" && grep -q "\"questionSetSha256\": \"[0-9a-f]\{64\}\"" "$0" && grep -q "\"levels\": \[1,3\]" "$0"' "$R/run-record.json"
check "e2e: run record keeps run-<hex>, normalizes to run:<hex>, marks it unverified" bash -c \
  'grep -q "\"graphRunId\": \"run-$1\"" "$0" && grep -q "\"graphRunIdNormalized\": \"run:$1\"" "$0" && grep -q "\"graphRunIdVerified\": false" "$0"' "$R/run-record.json" "$HEX"
check "e2e: run record scale plan 4 burst + 2 trickle (15/min x 8 s) = 6, scale-out expected, 3 tasks (INFERRED)" bash -c \
  'grep -q "\"plannedRequests\": 6," "$0" && grep -q "\"burstRequests\": 4," "$0" && grep -q "\"idleRatePerMin\": 15," "$0" && grep -q "\"idleRequests\": 2," "$0" && grep -q "\"scaleOutExpectedInferred\": true" "$0" && grep -q "\"expectedMaxTasksInferred\": 3" "$0"' "$R/run-record.json"
check "e2e: run record holds the planned run time and the manifest max_runtime_minutes" bash -c \
  'grep -q "\"plannedRunS\": [0-9]*," "$0" && grep -q "\"manifestMaxRuntimeMinutes\": 60," "$0"' "$R/run-record.json"
if [[ ! -f "$R/raw/levels.tsv" ]]; then bad "e2e: raw files read-only (raw/levels.tsv missing)"
elif [[ -w "$R/raw/levels.tsv" ]] || ls "$R"/raw/*.tsv | while read -r f; do [[ -w "$f" ]] && echo w; done | grep -q w; then
  bad "e2e: raw files read-only (platform did not honour chmod a-w)"
else ok "e2e: raw files read-only (every raw .tsv not writable)"; fi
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
check "e2e scale: 4 raw /healthz lines over 2 worker files" test "$(nlines "$R"/raw/scale-w*.tsv)" -eq 4 -a -f "$R/raw/scale-w0.tsv" -a -f "$R/raw/scale-w1.tsv"
check "e2e scale: requests paced at least 900 ms apart per worker (due interval 2000 ms)" bash -c \
  'for f in "$0"/raw/scale-w*.tsv; do grep -v "^#" "$f" | awk -F"\t" "NR > 1 && \$6 - p < 900 { bad = 1 } { p = \$6 } END { exit bad }" || exit 1; done' "$R"
check "e2e scale: phases.tsv has query, scale-burst and scale-idle, all complete, in order" bash -c \
  '[[ "$(grep -v "^#" "$0" | cut -f1,7 | tr "\t\n" ":,")" == "query:complete,scale-burst:complete,scale-idle:complete," ]]' "$R/raw/phases.tsv"
check "e2e scale: run-end.json has 3 phase windows and a non-null evidence window" bash -c \
  '[[ $(grep -c "\"phase\": " "$0") -eq 3 ]] && grep -q "\"evidenceWindowUtc\": {\"start\": \"20" "$0" && grep -q "\"status\": \"complete\"" "$0"' "$R/run-end.json"
check "e2e idle trickle: 2 raw lines in scale-idle-w0.tsv, paced at least 3500 ms apart (due interval 4000 ms)" bash -c \
  '[[ $(grep -vc "^#" "$0/raw/scale-idle-w0.tsv") -eq 2 ]] && grep -v "^#" "$0/raw/scale-idle-w0.tsv" | awk -F"\t" "NR > 1 && \$6 - p < 3500 { bad = 1 } { p = \$6 } END { exit bad }"' "$R"
check "e2e idle trickle: every trickle request starts inside the scale-idle window of phases.tsv" bash -c \
  'awk -F"\t" "NR == FNR { if (\$1 == \"scale-idle\") { a = \$5; b = \$6 } next } !/^#/ && (\$6 < a || \$6 > b) { bad = 1 } END { exit bad || a == \"\" }" "$0/raw/phases.tsv" "$0/raw/scale-idle-w0.tsv"' "$R"
check "e2e idle: scale-idle row planned 2 and lasts its full 8 s (end_ms - start_ms >= 8000)" bash -c \
  'awk -F"\t" "\$1 == \"scale-idle\" && \$2 == 2 && \$6 - \$5 >= 8000 { f = 1 } END { exit !f }" "$0"' "$R/raw/phases.tsv"
check "e2e scale: scale-summary.tsv burst 4 ok 4 and idle 2 ok 2, no errors, never mixed" bash -c \
  '[[ "$(awk -F"\t" "NR > 1 { printf \"%s %s %s %s %s %s;\", \$1, \$2, \$3, \$4, \$5, \$6 }" "$0")" == "burst 4 4 0 0 0;idle 2 2 0 0 0;" ]]' "$R/derived/scale-summary.tsv"
check "e2e scale: per-minute counts sum to 4 (burst) and 2 (idle)" bash -c \
  '[[ "$(awk -F"\t" "NR > 1 { s[\$1] += \$3 } END { printf \"%d %d\", s[\"burst\"], s[\"idle\"] }" "$0")" == "4 2" ]]' "$R/derived/scale-per-minute.tsv"
check "e2e scale: summary.md has the phase windows and the scale section" bash -c \
  'grep -q "^## Phases" "$0" && grep -q "^## Scale phase" "$0" && grep -q "^| scale-idle | 2 |" "$0" && grep -q "^| idle | 2 | 2 |" "$0"' "$R/derived/summary.md"

# ---- 9. Secret non-echo (query traffic so far: e2e only) -----------------------------------------------
check "secret: auth header delivered on stdin config for all 15 queries" \
  test "$(grep -c '^yes$' "$W/logs/auth.log")" -eq 15 -a "$(grep -c '^no$' "$W/logs/auth.log")" -eq 0
check "secret: /healthz requests (burst and trickle) carried no token (6 lines, all 'no')" \
  test "$(grep -c '^healthz GET no$' "$W/logs/healthz.log")" -eq 6 -a "$(grep -vc '^healthz GET no$' "$W/logs/healthz.log")" -eq 0

# ---- 9b. TLS pinning flags: --cacert <pem> and --connect-to <host:port:target:port> ----------------------
# Defaults first: the e2e run above was started without either flag.
check "tls default: no e2e curl call carried --cacert or --connect-to" bash -c '! grep -qE -- "--cacert|--connect-to" "$0"' "$W/logs/argv.log"
check "tls default: e2e run record has caCertGiven false and null caCertPath, caCertSha256, connectTo" bash -c \
  'grep -q "\"caCertGiven\": false," "$0" && grep -q "\"caCertPath\": null," "$0" && grep -q "\"caCertSha256\": null," "$0" && grep -q "\"connectTo\": null," "$0"' "$R/run-record.json"
check "tls default: the default dry run prints no tls line" bash -c '! grep -q "^run-load-d: tls:" "$0"' "$W/dry.out"
TL="$W/tls"; mkdir -p "$TL/logs"; : > "$TL/logs/argv.log"
# A dummy PEM (not a real certificate; the stub never parses it).
printf -- '-----BEGIN CERTIFICATE-----\nU2VsZlRlc3REdW1teUNlcnRpZmljYXRl\n-----END CERTIFICATE-----\n' > "$TL/ca.pem"
printf 'not a certificate\n' > "$TL/not-pem.txt"
PEMSHA="$(sha256sum "$TL/ca.pem" | cut -d' ' -f1)"
PEMABS="$(cd "$TL" && pwd -P)/ca.pem"
# The runner records and prints the pem path with $HOME as "~" (no local username in evidence).
HOMEP="$(cd "$HOME" && pwd -P)"; PEMREC="$PEMABS"
[[ "$HOMEP" != "/" && "${PEMABS,,}" == "${HOMEP,,}"/* ]] && PEMREC="~/${PEMABS:${#HOMEP}+1}"
HT="https://scholarchain-d.example"; CT="scholarchain-d.example:443:alb-d.example.invalid:443"
STUB_LOG_DIR="$TL/logs" rn --target "$HT" --out-root "$TL/runs" --phases scale --cacert "$TL/ca.pem" --connect-to "$CT" \
  --dry-run >"$TL/dry.out" 2>"$TL/dry.err"; rc=$?
check "tls dry-run: --cacert and --connect-to accepted with an https target (exit 0; got $rc)" test "$rc" -eq 0
check "tls dry-run: prints the pem path, its sha256 and the --connect-to spec" \
  grep -qxF "run-load-d: tls: cacert $PEMREC (sha256 $PEMSHA); connect-to $CT (passed to every curl call)" "$TL/dry.out"
check "tls dry-run: the pem contents are not printed" bash -c '! grep -q "U2VsZlRlc3REdW1teUNlcnRpZmljYXRl" "$0" "$1"' "$TL/dry.out" "$TL/dry.err"
check "tls dry-run: nothing created, nothing sent" test ! -e "$TL/runs" -a ! -s "$TL/logs/argv.log"
STUB_LOG_DIR="$TL/logs" rn --target "$HT" --out-root "$TL/runs" --phases scale --connect-to "$CT" \
  --dry-run >"$TL/dry2.out" 2>"$TL/dry2.err"; rc=$?
check "tls dry-run: --connect-to alone accepted and printed with cacert none (exit 0; got $rc)" bash -c \
  '[[ $0 -eq 0 ]] && grep -qxF "run-load-d: tls: cacert none; connect-to $2 (passed to every curl call)" "$1"' "$rc" "$TL/dry2.out" "$CT"
STUB_LOG_DIR="$TL/logs" rn --target "$HT" --out-root "$TL/runs" --phases scale --connect-to "scholarchain-d.example:443:alb-d.example.invalid" \
  --dry-run >"$TL/r1.out" 2>"$TL/r1.err"; rc=$?
check "tls refusal: a --connect-to without four fields refused (exit 2; got $rc)" bash -c \
  '[[ $0 -eq 2 ]] && grep -q "connect-to must be HOST:PORT:CONNECT_HOST:CONNECT_PORT" "$1"' "$rc" "$TL/r1.err"
STUB_LOG_DIR="$TL/logs" rn --target "$HT" --out-root "$TL/runs" --phases scale --connect-to "other.example:443:alb-d.example.invalid:443" \
  --dry-run >"$TL/r2.out" 2>"$TL/r2.err"; rc=$?
check "tls refusal: a --connect-to for another host (curl would ignore it) refused (exit 2; got $rc)" bash -c \
  '[[ $0 -eq 2 ]] && grep -q "does not start with the --target host and port (scholarchain-d.example:443)" "$1"' "$rc" "$TL/r2.err"
STUB_LOG_DIR="$TL/logs" rn --target "$HT" --out-root "$TL/runs" --phases scale --connect-to "scholarchain-d.example:8443:alb-d.example.invalid:443" \
  --dry-run >"$TL/r3.out" 2>"$TL/r3.err"; rc=$?
check "tls refusal: a --connect-to port other than the target's (443) refused (exit 2; got $rc)" bash -c \
  '[[ $0 -eq 2 ]] && grep -q "does not start with the --target host and port" "$1"' "$rc" "$TL/r3.err"
STUB_LOG_DIR="$TL/logs" rn --target "$HT" --out-root "$TL/runs" --phases scale --connect-to "scholarchain-d.example:443:alb-d.example.invalid:70000" \
  --dry-run >"$TL/r4.out" 2>"$TL/r4.err"; rc=$?
check "tls refusal: a --connect-to port above 65535 refused (exit 2; got $rc)" bash -c \
  '[[ $0 -eq 2 ]] && grep -q "connect-to ports must be in 1..65535" "$1"' "$rc" "$TL/r4.err"
STUB_LOG_DIR="$TL/logs" rn --target "$HT" --out-root "$TL/runs" --phases scale --cacert "$TL/not-pem.txt" \
  --dry-run >"$TL/r5.out" 2>"$TL/r5.err"; rc=$?
check "tls refusal: a --cacert file with no BEGIN CERTIFICATE line refused (exit 2; got $rc)" bash -c \
  '[[ $0 -eq 2 ]] && grep -q "is not a PEM certificate bundle" "$1"' "$rc" "$TL/r5.err"
check "tls refusal: nothing created, nothing sent" test ! -e "$TL/runs" -a ! -s "$TL/logs/argv.log"
# Stub run (loopback target; the stub never connects): query and scale phases with both flags.
TCT="127.0.0.1:9:alb-d.example.invalid:9"; TRID="d-20261128T000009Z-tls"; TR="$TL/runs/$TRID"
SELFTEST_TOKEN="$SECRET" STUB_LOG_DIR="$TL/logs" rn --target "$T" --token-env SELFTEST_TOKEN --out-root "$TL/runs" \
  --phases query,scale --levels 1 --requests 2 --pause-s 0 --scale-rate-per-min 60 --scale-duration-s 2 \
  --scale-idle-s 0 --scale-workers 1 --cacert "$TL/ca.pem" --connect-to "$TCT" --run-id "$TRID" \
  >"$TL/run.out" 2>"$TL/run.err"; rc=$?
check "tls run: exit 0 with both flags (got $rc)" test "$rc" -eq 0
check "tls run: 5 curl calls (1 readyz, 2 queries, 2 healthz), each with --cacert <pem> and --connect-to <spec>" bash -c \
  '[[ $(grep -c . "$0") -eq 5 ]] && [[ $(grep -cF -- "--cacert $1 --connect-to $2 " "$0") -eq 5 ]] && [[ $(grep -c "/readyz$" "$0") -eq 1 ]] && [[ $(grep -c "/v1/query$" "$0") -eq 2 ]] && [[ $(grep -c "/healthz$" "$0") -eq 2 ]]' \
  "$TL/logs/argv.log" "$PEMABS" "$TCT"
check "tls run: run record has caCertGiven true, the pem path, its sha256 and connectTo" bash -c \
  'grep -q "\"caCertGiven\": true," "$0" && grep -qF "\"caCertPath\": \"$1\"," "$0" && grep -qF "\"caCertSha256\": \"$2\"," "$0" && grep -qF "\"connectTo\": \"$3\"," "$0"' \
  "$TR/run-record.json" "$PEMREC" "$PEMSHA" "$TCT"
# Deterministic home case: HOME set to the tls dir, so the pem must be recorded as "~/ca.pem" and
# the record must not contain the pem's absolute directory.
HRID="d-20261128T000010Z-home"; HR="$TL/runs/$HRID"
HOME="$TL" STUB_LOG_DIR="$TL/logs" rn --target "$T" --out-root "$TL/runs" --phases scale --scale-rate-per-min 60 \
  --scale-duration-s 2 --scale-idle-s 0 --scale-workers 1 --cacert "$TL/ca.pem" --run-id "$HRID" \
  >"$TL/home.out" 2>"$TL/home.err"; rc=$?
check "tls home: a pem under \$HOME is recorded as ~/ca.pem, with no absolute home path in the record (exit 0; got $rc)" bash -c \
  '[[ $0 -eq 0 ]] && grep -qF "\"caCertPath\": \"~/ca.pem\"," "$1" && ! grep -qiF "$2" "$1"' "$rc" "$HR/run-record.json" "$(cd "$TL" && pwd -P)"
check "tls run: the pem contents are not in the run record, raw files or output" bash -c \
  '! grep -rq "U2VsZlRlc3REdW1teUNlcnRpZmljYXRl" "$0" "$1" "$2"' "$TR" "$TL/run.out" "$TL/run.err"
check "tls run: RECORD-SHA256SUMS verifies (run record covered)" bash -c 'cd "$0" && sha256sum -c --quiet --strict RECORD-SHA256SUMS' "$TR"

# ---- 10. Scale-only run needs no token -----------------------------------------------------------------
SO="$W/runs-so"; SRID="d-20261128T000003Z-so"
rn --target "$T" --out-root "$SO" --phases scale --scale-rate-per-min 60 --scale-duration-s 2 --scale-idle-s 0 \
  --scale-workers 1 --run-id "$SRID" >"$W/so.out" 2>"$W/so.err"; rc=$?
check "scale-only: runs with no token variable set (exit 0; got $rc)" test "$rc" -eq 0
check "scale-only: 2 raw lines, no query file, no trickle file (idle 0 s), collector scale-summary burst sent 2 ok 2" bash -c \
  '[[ $(cat "$0"/raw/scale-w0.tsv | grep -vc "^#") -eq 2 ]] && ! ls "$0"/raw/requests-*.tsv >/dev/null 2>&1 && [[ ! -e "$0/raw/scale-idle-w0.tsv" ]] && [[ "$(awk -F"\t" "NR > 1 { print \$1, \$2, \$3 }" "$0/derived/scale-summary.tsv")" == "burst 2 2" ]]' "$SO/$SRID"

# ---- 11. Unexpected failure after the run directory exists: EXIT trap ------------------------------------
FR="$W/runs-fail"; FRID="d-20261128T000004Z-fail"
auth_before="$(wc -l < "$W/logs/auth.log")"
PATH="$W/failbin:$PATH" SELFTEST_TOKEN="$SECRET" bash "$RUNNER" --graph-run-id "$GR" --target "$T" \
  --token-env SELFTEST_TOKEN --out-root "$FR" --levels 1 --requests 1 --run-id "$FRID" >"$W/fail.out" 2>"$W/fail.err"; rc=$?
check "failed run: unexpected failure (injected mktemp failure) exits nonzero outside the documented codes (got $rc)" \
  bash -c 'case "$0" in 0|2|4|5|6|7|130) exit 1 ;; esac' "$rc"
check "failed run: run-end.json status failed with the exit code" bash -c \
  'grep -q "\"status\": \"failed\"" "$0" && grep -q "\"exitCode\": $1," "$0"' "$FR/$FRID/run-end.json" "$rc"
check "failed run: raw SHA256SUMS and RECORD-SHA256SUMS written and verify" bash -c \
  '(cd "$0/raw" && sha256sum -c --quiet --strict SHA256SUMS) && (cd "$0" && sha256sum -c --quiet --strict RECORD-SHA256SUMS)' "$FR/$FRID"
check "failed run: stderr reports FAILED and keeps the partial output" grep -q 'FAILED (exit .*partial raw output kept and hashed' "$W/fail.err"
check "failed run: no query sent" test "$(wc -l < "$W/logs/auth.log")" -eq "$auth_before"

# ---- 12. TERM during the scale idle period and during a pause between levels -----------------------------
# Each run sleeps 600 s if the signal is not acted on; the run must end within 15 s of TERM.
term_run() { # <name> <run dir> <file to watch> <awk pattern meaning "now waiting"> -- runner args
  local name="$1" rd="$2" watch="$3" pat="$4"; shift 5
  SELFTEST_TOKEN="$SECRET" bash "$RUNNER" --graph-run-id "$GR" --token-env SELFTEST_TOKEN "$@" \
    >"$W/$name.out" 2>"$W/$name.err" &
  local pid=$! i t0 t1 alive=1
  for (( i = 0; i < 300; i++ )); do
    [[ -f "$rd/$watch" ]] && awk -F'\t' "$pat { f = 1 } END { exit !f }" "$rd/$watch" && break
    kill -0 "$pid" 2>/dev/null || break
    sleep 0.2
  done
  sleep 1
  t0="$(date +%s%3N)"; kill -TERM "$pid" 2>/dev/null
  for (( i = 0; i < 75; i++ )); do kill -0 "$pid" 2>/dev/null || { alive=0; break; }; sleep 0.2; done
  t1="$(date +%s%3N)"
  if (( alive )); then kill -KILL "$pid" 2>/dev/null; fi
  wait "$pid"; TERM_RC=$?; TERM_MS=$(( t1 - t0 )); TERM_ALIVE=$alive
}
TI="$W/runs-ti"; TIRID="d-20261128T000005Z-ti"
term_run term-idle "$TI/$TIRID" raw/phases.tsv '$1 == "scale-burst"' -- --target "$T" --out-root "$TI" \
  --phases scale --scale-rate-per-min 60 --scale-duration-s 1 --scale-idle-s 600 --scale-workers 1 --run-id "$TIRID"
check "TERM in scale idle: run ended within 15 s of TERM (took ${TERM_MS} ms; still alive: $TERM_ALIVE)" test "$TERM_ALIVE" -eq 0
check "TERM in scale idle: exit 130 (got $TERM_RC)" test "$TERM_RC" -eq 130
check "TERM in scale idle: scale-burst complete, scale-idle interrupted, run-end status interrupted, hashes verify" bash -c \
  '[[ "$(grep -v "^#" "$0/raw/phases.tsv" | cut -f1,7 | tr "\t\n" ":,")" == "scale-burst:complete,scale-idle:interrupted," ]] && grep -q "\"status\": \"interrupted\"" "$0/run-end.json" && (cd "$0/raw" && sha256sum -c --quiet --strict SHA256SUMS) && (cd "$0" && sha256sum -c --quiet --strict RECORD-SHA256SUMS)' "$TI/$TIRID"
check "TERM in scale idle: the default 2/min trickle was running (planned 20, between 1 and 20 lines kept, hashed)" bash -c \
  'n=$(grep -vc "^#" "$0/raw/scale-idle-w0.tsv"); [[ $n -ge 1 && $n -le 20 ]] && awk -F"\t" "\$1 == \"scale-idle\" && \$2 == 20 { f = 1 } END { exit !f }" "$0/raw/phases.tsv" && grep -q "scale-idle-w0.tsv$" "$0/raw/SHA256SUMS"' "$TI/$TIRID"
TP="$W/runs-tp"; TPRID="d-20261128T000006Z-tp"
term_run term-pause "$TP/$TPRID" raw/levels.tsv '$1 == "1" && $8 == "complete"' -- --target "$T" --out-root "$TP" \
  --levels 1,2 --requests 1,2 --max-total-requests 3 --pause-s 600 --run-id "$TPRID"
check "TERM in pause between levels: run ended within 15 s of TERM (took ${TERM_MS} ms; still alive: $TERM_ALIVE)" test "$TERM_ALIVE" -eq 0
check "TERM in pause between levels: exit 130 (got $TERM_RC)" test "$TERM_RC" -eq 130
check "TERM in pause between levels: one level complete, query phase interrupted, 1 request kept, hashes verify" bash -c \
  '[[ $(grep -vc "^#" "$0/raw/levels.tsv") -eq 1 ]] && [[ "$(grep -v "^#" "$0/raw/phases.tsv" | cut -f1,7)" == "query	interrupted" ]] && [[ $(cat "$0"/raw/requests-*.tsv | grep -vc "^#") -eq 1 ]] && grep -q "\"status\": \"interrupted\"" "$0/run-end.json" && (cd "$0/raw" && sha256sum -c --quiet --strict SHA256SUMS)' "$TP/$TPRID"

# ---- 13. Percentiles and summary from hand-written raw lines ---------------------------------------------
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
before_d="$(cd "$P/derived" && sha256sum ./* | sort)"
bash "$COLLECTOR" "$P" >"$W/pct2.out" 2>&1; rc=$?
check "collector: refuses to overwrite derived/, content unchanged (exit 3; got $rc)" bash -c \
  '[[ $0 -eq 3 ]] && [[ "$(cd "$1" && sha256sum ./* | sort)" == "$2" ]]' "$rc" "$P/derived" "$before_d"
bash "$COLLECTOR" "$P" --out "$W/pct/rederived" >/dev/null 2>&1
check "collector: re-derivation into a fresh directory is byte-identical" bash -c \
  'for f in summary.tsv errors.tsv summary.md; do cmp -s "$0/derived/$f" "$1/$f" || exit 1; done' "$P" "$W/pct/rederived"
# refused <description> <expected stderr text> <run dir>: the collector exits 3, names the reason,
# and leaves no output directory (neither the default derived/ nor an explicit --out directory).
refused() {
  local rc
  bash "$COLLECTOR" "$3" >"$3.out" 2>&1; rc=$?
  check "collector: $1 refused, no derived/ directory left (exit 3; got $rc)" bash -c \
    '[[ $0 -eq 3 ]] && grep -qF -- "$1" "$2.out" && [[ ! -e "$2/derived" ]]' "$rc" "$2" "$3"
  bash "$COLLECTOR" "$3" --out "$3-out" >"$3.out2" 2>&1; rc=$?
  check "collector: $1 refused with --out, no --out directory left (exit 3; got $rc)" bash -c \
    '[[ $0 -eq 3 ]] && [[ ! -e "$1-out" ]]' "$rc" "$3"
}
fresh() { cp -r "$1" "$2"; rm -rf "$2/derived"; chmod -R u+w "$2"; }
fresh "$P" "$W/pct/tampered"
sed -i 's/\t0\.050\t-$/\t0.051\t-/' "$W/pct/tampered/raw/requests-c7-w0.tsv"
refused "altered raw line" "raw files do not match raw/SHA256SUMS" "$W/pct/tampered"
fresh "$P" "$W/pct/extra"
printf '#x\n7\t0\t999\t0\tr\ta\tb\t1\t2\t0\t200\t0.001\t-\n' > "$W/pct/extra/raw/requests-c7-w1.tsv"
refused "unlisted raw requests file" "raw file not listed in SHA256SUMS: requests-c7-w1.tsv" "$W/pct/extra"
fresh "$R" "$W/pct/e2e-copy"
printf '#x\n0\t9\t0\ta\tb\t1\t2\t0\t200\t0.004\n' > "$W/pct/e2e-copy/raw/scale-w9.tsv"
refused "unlisted raw scale file" "raw file not listed in SHA256SUMS: scale-w9.tsv" "$W/pct/e2e-copy"
fresh "$P" "$W/pct/nosums"; rm -f "$W/pct/nosums/raw/SHA256SUMS"
refused "missing raw/SHA256SUMS" "raw/SHA256SUMS missing" "$W/pct/nosums"
fresh "$P" "$W/pct/nolevels"; rm -f "$W/pct/nolevels/raw/levels.tsv"
refused "missing raw/levels.tsv" "raw/levels.tsv missing" "$W/pct/nolevels"
fresh "$P" "$W/pct/noraw"; rm -rf "$W/pct/noraw/raw"
refused "missing raw/ directory" "no raw directory" "$W/pct/noraw"
fresh "$P" "$W/pct/short"
printf '#x\n7\t0\t999\t0\tr\ta\tb\n' > "$W/pct/short/raw/requests-c7-w1.tsv"
(cd "$W/pct/short/raw" && sha256sum levels.tsv requests-c7-w0.tsv requests-c7-w1.tsv > SHA256SUMS)
refused "a hashed raw request line with fewer than 13 fields" "a raw request line has fewer than 13 fields" "$W/pct/short"
fresh "$R" "$W/pct/shortscale"
printf '#x\n0\t9\t0\ta\tb\t1\t2\n' > "$W/pct/shortscale/raw/scale-idle-w9.tsv"
(cd "$W/pct/shortscale/raw" && sha256sum scale-idle-w9.tsv >> SHA256SUMS)
refused "a hashed raw scale line with fewer than 10 fields" "a raw scale line has fewer than 10 fields" "$W/pct/shortscale"
# rehash <run dir>: rewrite raw/SHA256SUMS over the files it already lists (after an edit).
rehash() { (cd "$1/raw" && awk '{ n = $2; sub(/^\*/, "", n); print n }' SHA256SUMS > "$1.list" && xargs sha256sum < "$1.list" > SHA256SUMS); }
fresh "$P" "$W/pct/lvshort"
awk -F'\t' -v OFS='\t' '!/^#/ && !d { NF = 7; d = 1 } 1' "$P/raw/levels.tsv" > "$W/pct/lvshort/raw/levels.tsv"; rehash "$W/pct/lvshort"
refused "a hashed raw/levels.tsv row with 7 fields" "raw/levels.tsv row is short or malformed" "$W/pct/lvshort"
fresh "$P" "$W/pct/lvms"
awk -F'\t' -v OFS='\t' '!/^#/ && !d { $6 = "x" ; d = 1 } 1' "$P/raw/levels.tsv" > "$W/pct/lvms/raw/levels.tsv"; rehash "$W/pct/lvms"
refused "a hashed raw/levels.tsv row with a non-numeric start_ms" "raw/levels.tsv row is short or malformed" "$W/pct/lvms"
fresh "$P" "$W/pct/lvutc"
awk -F'\t' -v OFS='\t' '!/^#/ && !d { $4 = "2026-11-28 00:00:00"; d = 1 } 1' "$P/raw/levels.tsv" > "$W/pct/lvutc/raw/levels.tsv"; rehash "$W/pct/lvutc"
refused "a hashed raw/levels.tsv row with a non-UTC start time" "raw/levels.tsv row is short or malformed" "$W/pct/lvutc"
fresh "$R" "$W/pct/phshort"
awk -F'\t' -v OFS='\t' '$1 == "scale-burst" { NF = 6 } 1' "$R/raw/phases.tsv" > "$W/pct/phshort/raw/phases.tsv"; rehash "$W/pct/phshort"
refused "a hashed raw/phases.tsv row with 6 fields" "raw/phases.tsv row is short or malformed" "$W/pct/phshort"
fresh "$R" "$W/pct/phplan"
awk -F'\t' -v OFS='\t' '$1 == "query" { $2 = "many" } 1' "$R/raw/phases.tsv" > "$W/pct/phplan/raw/phases.tsv"; rehash "$W/pct/phplan"
refused "a hashed raw/phases.tsv row with a non-numeric planned count" "raw/phases.tsv row is short or malformed" "$W/pct/phplan"
fresh "$P" "$W/pct/noparent"
bash "$COLLECTOR" "$W/pct/noparent" --out "$W/pct/no-such-parent/out" >"$W/noparent.out" 2>&1; rc=$?
check "collector: --out under a missing parent refused with exit 3, nothing created (got $rc)" bash -c \
  '[[ $0 -eq 3 ]] && grep -q "output parent directory does not exist" "$1" && [[ ! -e "$2" ]]' "$rc" "$W/noparent.out" "$W/pct/no-such-parent"
# Work dir location (F13): checked in a work-dir-check-only mode, so no nested self-test runs.
wd() { SELFTEST_LOAD_D_WORKDIR_CHECK_ONLY=1 bash "$HERE/selftest-load-d.sh" "$1" >"$W/wd.out" 2>&1; }
wd "$REPO/load-tests/selftest-wd-probe/w"; rc=$?
check "work dir: a directory inside the repository is refused (exit 2; got $rc), nothing created" bash -c \
  '[[ $0 -eq 2 ]] && grep -q "inside the repository" "$1" && [[ ! -e "$2" ]]' "$rc" "$W/wd.out" "$REPO/load-tests/selftest-wd-probe"
wd "$REPO/../${REPO##*/}/load-tests/selftest-wd-probe"; rc=$?
check "work dir: an in-repository path reached through '..' is refused (exit 2; got $rc)" test "$rc" -eq 2
wd "$W/wd-nx/../../wd-probe"; rc=$?
check "work dir: '..' after a component that does not exist is refused (exit 2; got $rc)" test "$rc" -eq 2
wd "$W/wd-probe/new"; rc=$?
check "work dir: a new path outside the repository passes the check (exit 0; got $rc), nothing created" \
  test "$rc" -eq 0 -a ! -e "$W/wd-probe"
indep="$(cat "$R"/raw/requests-*.tsv | grep -v '^#' | awk -F'\t' '{ s[$1]++; if ($10 == 0 && $11 == 200) o[$1]++ } END { for (l in s) print l, s[l], o[l] + 0 }' | sort)"
fromsum="$(awk -F'\t' 'NR > 1 { print $1, $3, $4 }' "$R/derived/summary.tsv" | sort)"
check "e2e: summary sent/ok equal an independent count of the raw lines" test "$indep" == "$fromsum"

# ---- 14. Token absent from every child environment, argv, file and output (all runs above) ------------
check "child env: git wrapper ran and saw no token in any invocation ($(grep -c . "$W/logs/git-env.log") lines)" \
  test "$(grep -c '^absent$' "$W/logs/git-env.log")" -ge 1 -a "$(grep -vc '^absent$' "$W/logs/git-env.log")" -eq 0
check "child env: curl stub saw no token in any invocation ($(grep -c . "$W/logs/env.log") lines)" \
  test "$(grep -c '^absent$' "$W/logs/env.log")" -ge 1 -a "$(grep -vc '^absent$' "$W/logs/env.log")" -eq 0
check "secret: token not on any curl command line" bash -c '! grep -qF "$0" "$1"' "$SECRET" "$W/logs/argv.log"
check "secret: token in no file anywhere under the work dir (run dirs, raw, records, logs)" bash -c '! grep -rqF "$0" "$1"' "$SECRET" "$W"
check "secret: token not in any runner stdout or stderr" bash -c '! grep -qF "$0" "$1"/*.out "$1"/*.err' "$SECRET" "$W"

echo
WSHOW="$W"; [[ "$HOMEP" != "/" && "${W,,}" == "${HOMEP,,}"/* ]] && WSHOW="~/${W:${#HOMEP}+1}"
echo "selftest-load-d: $PASS passed, $FAIL failed (work dir: $WSHOW)"
(( FAIL == 0 ))
