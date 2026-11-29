#!/usr/bin/env bash
# experiments/phase16-graph-fixture/test-run-graph-fixture-args.sh: offline self-test of the sbt
# argument vector built by run-graph-fixture.sh (run 1 failed because Git Bash rewrote the command
# argument `sparkAnalytics/Test/runMain ... --out C:/...` into backslashes).
# No real sbt, no network, no AWS. A STUB `sbt` is put first on PATH; the REAL runner is started the
# way scripts/experiment/run-experiment.sh starts it: `env -i` with the same allowlist (HOME,
# JAVA_HOME, TMP, TEMP, TMPDIR, LANG, SYSTEMROOT, PATH, SCHOLARCHAIN_RUN_*, AWS placeholders), so
# nothing exported by this test reaches the runner. The stub records, per call, each argument on its
# own line and the two MSYS variables, and writes the files the runner needs so it reaches all three
# calls. The run directory and every temp file are outside the repository; the repository is not
# written (the runner's final compare step fails on the stub's fake data; that is expected).
# Asserted for each of the three calls: the command argument starts with
# `sparkAnalytics/Test/runMain`, contains no backslash, its --out value is the cygpath -m form of the
# expected path, and MSYS_NO_PATHCONV=1 and MSYS2_ARG_CONV_EXCL='*' are set in the stub's
# environment. The variables must also not be set outside run_sbt in the runner source.
# Sensitivity: a MUTANT copy of the runner (outside the repository) with the scoped variables removed
# must FAIL those checks.
# WHAT THIS PROVES: the argument vector as the runner builds it, and the variables in the sbt
# process environment. WHAT IT CANNOT PROVE: that the real sbt launcher / java.exe then receives the
# argument intact. A bash-script stub is run by bash directly, which applies no native-argument
# conversion, so the original bug cannot be reproduced here; only a real run shows that.
# Usage (from the repository root): bash experiments/phase16-graph-fixture/test-run-graph-fixture-args.sh
set -euo pipefail
export LC_ALL=C
EXP=experiments/phase16-graph-fixture
RUNNER="$EXP/run-graph-fixture.sh"
[ -f "$RUNNER" ] || {
  printf '==> FAIL run from the repository root\n' >&2
  exit 2
}
REPO="$(pwd -P)"
T="$(mktemp -d)"
trap 'rm -rf "$T"' EXIT
PASS=0
FAILN=0
ok() {
  PASS=$((PASS + 1))
  printf 'PASS %s\n' "$*"
}
bad() {
  FAILN=$((FAILN + 1))
  printf 'FAIL %s\n' "$*"
}

mkdir "$T/bin"
cat >"$T/bin/sbt" <<'STUB'
#!/usr/bin/env bash
# stub sbt: record argv (one per line) and the MSYS variables, create the files the runner needs
n=$(( $(cat "$STUB_REC_DIR/n" 2>/dev/null || echo 0) + 1 ))
printf '%s' "$n" >"$STUB_REC_DIR/n"
{
  for a in "$@"; do printf 'ARG:%s\n' "$a"; done
  printf 'ENV:MSYS_NO_PATHCONV=%s\n' "${MSYS_NO_PATHCONV-<unset>}"
  printf 'ENV:MSYS2_ARG_CONV_EXCL=%s\n' "${MSYS2_ARG_CONV_EXCL-<unset>}"
} >"$STUB_REC_DIR/call$n.txt"
cmd=""
for a in "$@"; do case "$a" in sparkAnalytics*) cmd="$a" ;; esac; done
out="${cmd#* --out }"
out="${out%% *}"
case "$n" in
  1) mkdir -p "$out" && printf 'a\tb\n' >"$out/labels.tsv" ;;
  2) mkdir -p "$out/run1" && printf '{}\n' >"$out/run1/_RUN.json" ;;
  3) printf 'x\n' >"$out" ;;
esac
exit 0
STUB
chmod +x "$T/bin/sbt"

# run_case <runner path> <name>: starts the runner copy under env -i with the stub sbt first on PATH
run_case() {
  local runner="$1" name="$2" rd="$T/$2/run" keep=() v
  mkdir -p "$T/$name/rec" "$rd"
  for v in HOME JAVA_HOME TMP TEMP TMPDIR LANG SYSTEMROOT; do
    [ -z "${!v+x}" ] || keep+=("$v=${!v}")
  done
  env -i "${keep[@]}" PATH="$T/bin:$PATH" STUB_REC_DIR="$T/$name/rec" \
    SCHOLARCHAIN_RUN_ID=selftest-run SCHOLARCHAIN_RUN_DIR="$rd" SCHOLARCHAIN_CODE_VERSION=selftestcommit \
    AWS_EC2_METADATA_DISABLED=true AWS_CONFIG_FILE=/dev/null AWS_SHARED_CREDENTIALS_FILE=/dev/null \
    bash "$runner" "$rd" selftest-run selftestcommit \
    --fixture-writer scholarchain.spark.FixtureWriter --table-dumper scholarchain.spark.TableDumper \
    >"$T/$name/runner.log" 2>&1 || true
}

jp() { if command -v cygpath >/dev/null 2>&1; then cygpath -m -- "$1"; else printf '%s' "$1"; fi; }

# check_case <name>: prints each failed assertion; returns the number of failed assertions
check_case() {
  local name="$1" rd="$T/$1/run" rec="$T/$1/rec" f fails=0 cmd i
  local fix_j pout_j raw_j
  fix_j="$(jp "$rd/fixture-input")"
  pout_j="$(jp "$rd/pipeline-out")"
  raw_j="$(jp "$rd/raw")"
  for i in 1 2 3; do
    f="$rec/call$i.txt"
    if [ ! -f "$f" ]; then
      printf '  [%s] sbt call %s was not made\n' "$name" "$i"
      fails=$((fails + 1))
      continue
    fi
    cmd="$(grep '^ARG:sparkAnalytics' "$f" | head -n 1 | cut -c5-)" || cmd=""
    case "$cmd" in sparkAnalytics/Test/runMain\ *) ;; *)
      printf '  [%s] call %s: command does not start with sparkAnalytics/Test/runMain: %s\n' "$name" "$i" "$cmd"
      fails=$((fails + 1))
      ;;
    esac
    case "$cmd" in *'\'*)
      printf '  [%s] call %s: command contains a backslash\n' "$name" "$i"
      fails=$((fails + 1))
      ;;
    esac
    case "$i" in
      1) case "$cmd" in *" --out $fix_j") ;; *)
        printf '  [%s] call 1: --out is not %s\n' "$name" "$fix_j"
        fails=$((fails + 1))
        ;;
      esac ;;
      2) case "$cmd" in *" --out $pout_j "*) ;; *)
        printf '  [%s] call 2: --out is not %s\n' "$name" "$pout_j"
        fails=$((fails + 1))
        ;;
      esac ;;
      3) case "$cmd" in *" --out $raw_j/graph-dump.tsv") ;; *)
        printf '  [%s] call 3: --out is not %s/graph-dump.tsv\n' "$name" "$raw_j"
        fails=$((fails + 1))
        ;;
      esac ;;
    esac
    grep -qx 'ENV:MSYS_NO_PATHCONV=1' "$f" || {
      printf '  [%s] call %s: MSYS_NO_PATHCONV is not 1 in the sbt environment\n' "$name" "$i"
      fails=$((fails + 1))
    }
    grep -qxF 'ENV:MSYS2_ARG_CONV_EXCL=*' "$f" || {
      printf '  [%s] call %s: MSYS2_ARG_CONV_EXCL is not * in the sbt environment\n' "$name" "$i"
      fails=$((fails + 1))
    }
  done
  return "$fails"
}

# ---- real runner, clean environment ----
run_case "$REPO/$RUNNER" real
n=0
check_case real || n=$?
if [ "$n" -eq 0 ]; then
  ok "real runner (env -i start): 3 sbt calls; command starts with sparkAnalytics/Test/runMain, no backslash, --out is the cygpath -m path, both MSYS variables set"
else bad "real runner: $n assertion(s) failed"; fi
if [ "$(cat "$T/real/rec/n" 2>/dev/null || echo 0)" = 3 ]; then ok "real runner made exactly 3 sbt calls"; else bad "real runner did not make exactly 3 sbt calls"; fi
if grep -nE '^[[:space:]]*(export[[:space:]]+)?MSYS(2_ARG_CONV_EXCL|_NO_PATHCONV)=' "$RUNNER" | grep -v 'run_sbt()' | grep -q .; then
  bad "a MSYS variable is set outside run_sbt in the runner"
else
  ok "MSYS variables are set only inside run_sbt (scoped, not exported)"
fi

# ---- mutant: scoped variables removed, must be detected ----
sed "s/MSYS_NO_PATHCONV=1 MSYS2_ARG_CONV_EXCL='\*' //" "$RUNNER" >"$T/mutant.sh"
if cmp -s "$T/mutant.sh" "$RUNNER"; then bad "mutant is identical to the runner (sed did not remove the variables)"; else ok "mutant built (scoped variables removed)"; fi
run_case "$T/mutant.sh" mut
n=0
check_case mut >"$T/mut.out" || n=$?
if [ "$n" -gt 0 ]; then ok "mutant detected: $n assertion(s) failed as required"; else bad "mutant NOT detected (the test is not sensitive)"; fi

printf '==> %s passed, %s failed\n' "$PASS" "$FAILN"
[ "$FAILN" -eq 0 ]
