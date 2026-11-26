#!/usr/bin/env bash
# scripts/check.sh: every non-cloud validation gate of the repository, in one command.
#
# WHO RUNS IT: anyone (agents, the human, a grader, CI). It needs no AWS credentials, makes no
#   AWS call and changes no infrastructure. Terraform runs only fmt -check, init -backend=false
#   (into a throw-away TF_DATA_DIR, so the repository's infra/terraform/.terraform and its
#   backend settings are never touched) and validate.
#
# Usage:
#   scripts/check.sh [--skip-sbt] [--skip-terraform] [--fail-fast] [--help]
#     --skip-sbt        skip the sbt gate (development only; the result is then PARTIAL)
#     --skip-terraform  skip the Terraform gates (development only; the result is then PARTIAL)
#     --fail-fast       stop at the first failed gate (default: run every gate, then report)
#
# Gates, in order (one "==> CHECK <gate> PASS|FAIL|SKIP <evidence>" line each):
#   constitution     CLAUDE.md and docs/agents.md exist, and .claude/hooks/validate-agent-files.sh
#                    --all passes (agent frontmatter, tool fences, roster, commands)
#   json             every tracked or new, non-ignored *.json file parses (jq, else node, else
#                    python3); this includes .mcp.json and .claude/settings.json
#   hooks-syntax     bash -n on every .claude/hooks/*.sh
#   shell-syntax     bash -n on every other tracked or new, non-ignored *.sh in the repository
#   dataset-schema   datasets/scripts/validate-manifest.sh (offline): manifest fields, schema_ref
#                    files exist, sample SHA-256 and size match the manifest, byte budgets, no
#                    DTD-dependent DBLP sample, no e-mail address or credential pattern in
#                    samples. It does NOT validate sample CONTENT against the schema documents
#                    (datasets/schemas/*.md are prose; dblp.dtd is not applied, by design).
#   terraform-fmt    terraform fmt -check -recursive infra/terraform
#   terraform-init   terraform init -backend=false -lockfile=readonly (needs network access to
#                    the Terraform Registry unless TF_PLUGIN_CACHE_DIR already holds the provider)
#   terraform-validate  terraform validate
#   sbt              `sbt -batch check`: the repository definition of done. The `check` alias
#                    (build.sbt, owned by build-engineer) runs scalafmtCheckAll, scalafmtSbtCheck,
#                    Test/compile, contractTest (the contract tests) and markTestRun, which runs
#                    every module's tests (sbt test) exactly once. A single JVM, because a full
#                    run already takes 15-50 minutes.
#   Not run here (they need live AWS or a human): terraform plan, terraform test (the human runs
#   it), image builds (scripts/package.sh) and anything under scripts/deploy, scripts/smoke,
#   scripts/reproduce, scripts/cleanup and scripts/experiment.
#
# Exit status: 0 every gate ran and passed; 1 at least one gate failed; 2 usage error;
#   4 every gate that ran passed but at least one was skipped by flag (PARTIAL, not a pass).
#
# Prerequisites for a clean checkout: bash >= 4.4 (Git Bash on Windows), git, coreutils
#   (GNU or uutils; timeout is tested functionally, so Windows timeout.exe first on PATH is
#   refused and terraform-init fails with a fix hint), JDK 17, sbt on PATH,
#   Terraform >= 1.10 on PATH, one of jq / node / python3, and network access for the first sbt
#   and terraform init downloads.
#
# Environment variables (all optional, read by name only):
#   SCHOLARCHAIN_CHECK_TF_TIMEOUT  seconds allowed for terraform init (default 600)
#   TF_PLUGIN_CACHE_DIR            standard Terraform provider cache, passed through if set
set -euo pipefail

if [ "${BASH_VERSINFO[0]}" -lt 4 ] || { [ "${BASH_VERSINFO[0]}" -eq 4 ] && [ "${BASH_VERSINFO[1]}" -lt 4 ]; }; then
  printf '==> FAIL bash >= 4.4 is required (this is %s)\n' "$BASH_VERSION" >&2
  exit 2
fi

REPO_ROOT="$(git rev-parse --show-toplevel)"
cd "$REPO_ROOT"

usage() { sed -n '2,/^set -euo pipefail/p' "$0" | tr -d '\r' | sed -e '$d' -e 's/^# \{0,1\}//'; }

SKIP_SBT=false
SKIP_TF=false
FAIL_FAST=false
while [ $# -gt 0 ]; do
  case "$1" in
    --skip-sbt) SKIP_SBT=true ;;
    --skip-terraform) SKIP_TF=true ;;
    --fail-fast) FAIL_FAST=true ;;
    -h | --help)
      usage
      exit 0
      ;;
    *)
      printf '==> FAIL unknown argument: %s (see --help)\n' "$1" >&2
      exit 2
      ;;
  esac
  shift
done

TF_TIMEOUT="${SCHOLARCHAIN_CHECK_TF_TIMEOUT:-600}"
[[ "$TF_TIMEOUT" =~ ^[0-9]+$ ]] || {
  printf '==> FAIL SCHOLARCHAIN_CHECK_TF_TIMEOUT must be a whole number of seconds\n' >&2
  exit 2
}

FAILED=()
SKIPPED=()
WORK="$(mktemp -d)"
trap 'rm -rf -- "$WORK"' EXIT
# An unexpected failure outside a gate still ends with a greppable marker.
trap 'printf "==> FAIL %s line %s: exit status %s from: %s\n" "${0##*/}" "$LINENO" "$?" "$BASH_COMMAND" >&2' ERR

step() { printf '==> STEP %s\n' "$*"; }
pass() { printf '==> CHECK %s PASS %s\n' "$1" "${2:-}"; }
skip() {
  printf '==> CHECK %s SKIP %s\n' "$1" "${2:-}"
  SKIPPED+=("$1")
}
fail() {
  printf '==> CHECK %s FAIL %s\n' "$1" "${2:-}"
  FAILED+=("$1")
  if $FAIL_FAST; then
    printf '==> FAIL gate %s failed (--fail-fast)\n' "$1" >&2
    exit 1
  fi
}
need() { command -v "$1" >/dev/null 2>&1; }

# Tracked files plus new files that git does not ignore, matching a pathspec, NUL-safe.
repo_files() { git ls-files -z --cached --others --exclude-standard -- "$@"; }

printf '==> STEP preflight commit=%s\n' "$(git rev-parse --verify 'HEAD^{commit}' 2>/dev/null || echo none)"
if [ -n "$(git status --porcelain --untracked-files=normal)" ]; then
  printf '    note: the working tree has uncommitted changes; results describe the working tree, not HEAD\n'
fi

# --- constitution -----------------------------------------------------------------------------
step "constitution"
if [ ! -f CLAUDE.md ] || [ ! -f docs/agents.md ]; then
  fail constitution "CLAUDE.md or docs/agents.md is missing"
elif bash .claude/hooks/validate-agent-files.sh --all >"$WORK/constitution.log" 2>&1; then
  pass constitution "$(tail -n 1 "$WORK/constitution.log")"
else
  cat "$WORK/constitution.log"
  fail constitution "validate-agent-files.sh --all reported findings (above)"
fi

# --- json -------------------------------------------------------------------------------------
step "json"
JSON_TOOL=""
if need jq; then
  JSON_TOOL=jq
elif need node && node -e '0' >/dev/null 2>&1; then
  JSON_TOOL=node
elif need python3 && python3 -c 'pass' >/dev/null 2>&1; then
  JSON_TOOL=python3
fi
json_ok() {
  case "$JSON_TOOL" in
    jq) jq empty "$1" ;;
    node) node -e 'JSON.parse(require("fs").readFileSync(process.argv[1], "utf8"))' "$1" ;;
    python3) python3 -m json.tool "$1" >/dev/null ;;
  esac
}
if [ -z "$JSON_TOOL" ]; then
  fail json "no JSON parser found (install jq, node or python3)"
else
  n=0
  bad=0
  while IFS= read -r -d '' f; do
    n=$((n + 1))
    if ! json_ok "$f" >"$WORK/json.err" 2>&1; then
      printf '    invalid JSON: %s\n' "$f"
      sed -n '1,5p' "$WORK/json.err" | sed 's/^/      /'
      bad=$((bad + 1))
    fi
  done < <(repo_files '*.json')
  for f in .mcp.json .claude/settings.json; do
    [ -f "$f" ] || {
      printf '    missing: %s\n' "$f"
      bad=$((bad + 1))
    }
  done
  if [ "$n" -eq 0 ]; then fail json "no *.json files found (expected at least .mcp.json and .claude/settings.json)"; elif [ "$bad" -eq 0 ]; then pass json "$n file(s) parsed with $JSON_TOOL"; else fail json "$bad problem(s) in $n file(s)"; fi
fi

# --- hooks-syntax and shell-syntax --------------------------------------------------------------
step "hooks-syntax"
n=0
bad=0
for f in .claude/hooks/*.sh; do
  [ -f "$f" ] || continue
  n=$((n + 1))
  bash -n "$f" || {
    printf '    syntax error: %s\n' "$f"
    bad=$((bad + 1))
  }
done
if [ "$n" -eq 0 ]; then
  fail hooks-syntax "no hook scripts found under .claude/hooks"
elif [ "$bad" -eq 0 ]; then pass hooks-syntax "$n hook script(s)"; else fail hooks-syntax "$bad of $n hook script(s) failed bash -n"; fi

step "shell-syntax"
n=0
bad=0
while IFS= read -r -d '' f; do
  case "$f" in .claude/hooks/*) continue ;; esac
  n=$((n + 1))
  bash -n "$f" || {
    printf '    syntax error: %s\n' "$f"
    bad=$((bad + 1))
  }
done < <(repo_files '*.sh')
if [ "$n" -eq 0 ]; then fail shell-syntax "no *.sh files found"; elif [ "$bad" -eq 0 ]; then pass shell-syntax "$n script(s)"; else fail shell-syntax "$bad of $n script(s) failed bash -n"; fi

# --- dataset manifest and schema references ------------------------------------------------------
step "dataset-schema"
if bash datasets/scripts/validate-manifest.sh >"$WORK/dataset.log" 2>&1; then
  pass dataset-schema "$(grep -E '^RESULT' "$WORK/dataset.log" | tail -n 1)"
else
  grep -E '^FAIL|^RESULT' "$WORK/dataset.log" || tail -n 20 "$WORK/dataset.log"
  fail dataset-schema "datasets/scripts/validate-manifest.sh failed (findings above)"
fi

# --- terraform ----------------------------------------------------------------------------------
TF_DIR=infra/terraform
if $SKIP_TF; then
  skip terraform-fmt "--skip-terraform"
  skip terraform-init "--skip-terraform"
  skip terraform-validate "--skip-terraform"
elif ! need terraform; then
  fail terraform-fmt "terraform is not on PATH"
  fail terraform-init "terraform is not on PATH"
  fail terraform-validate "terraform is not on PATH"
else
  step "terraform-fmt"
  if terraform -chdir="$TF_DIR" fmt -check -recursive -no-color; then
    pass terraform-fmt "$TF_DIR"
  else
    fail terraform-fmt "files listed above need terraform fmt"
  fi

  # terraform init downloads providers and must be bounded, so it needs a working coreutils-style
  # `timeout DURATION COMMAND` (GNU, uutils, ...). The test is functional, not a version string:
  # `timeout 5 true` must exit 0 and `timeout 1 sleep 3` must be killed with exit status 124.
  # Windows timeout.exe fails both at once (it rejects the syntax and, with stdin redirected
  # from /dev/null, refuses to wait for a key), so the probe is bounded at about 1 s.
  timeout_works() {
    local rc=0
    timeout 5 true </dev/null >/dev/null 2>&1 || return 1
    timeout 1 sleep 3 </dev/null >/dev/null 2>&1 || rc=$?
    [ "$rc" -eq 124 ]
  }
  if ! need timeout || ! timeout_works; then
    fail terraform-init "no working timeout command (found: $(type -P timeout 2>/dev/null || echo none)); need a coreutils timeout where 'timeout 5 true' exits 0 and 'timeout 1 sleep 3' exits 124. Fix: put coreutils first on PATH (on Windows, Git Bash /usr/bin before C:/Windows/System32, whose timeout.exe is a different program) or install coreutils"
    # Not a second failure: validate cannot run without init, and the failed init already fails
    # the run (same as when init itself fails below).
    skip terraform-validate "not run: terraform-init failed (no working timeout)"
  else
    # A private data directory keeps the human's backend initialisation in
    # infra/terraform/.terraform untouched; -lockfile=readonly refuses to rewrite the committed
    # .terraform.lock.hcl. Native terraform.exe on Windows needs a C:/ path, not a /tmp/... one
    # (cygpath when present).
    if command -v cygpath >/dev/null 2>&1; then TF_DATA_DIR="$(cygpath -m "$WORK/tf-data")"; else TF_DATA_DIR="$WORK/tf-data"; fi
    export TF_DATA_DIR
    export TF_IN_AUTOMATION=1
    step "terraform-init (backend disabled)"
    if timeout "$TF_TIMEOUT" terraform -chdir="$TF_DIR" init -backend=false -input=false -lockfile=readonly -no-color >"$WORK/tf-init.log" 2>&1; then
      pass terraform-init "-backend=false -lockfile=readonly"
      step "terraform-validate"
      if terraform -chdir="$TF_DIR" validate -no-color; then
        pass terraform-validate "$TF_DIR"
      else
        fail terraform-validate "terraform validate reported errors (above)"
      fi
    else
      rc=$?
      tail -n 30 "$WORK/tf-init.log"
      [ "$rc" -ne 124 ] || printf '    terraform init timed out after %s s\n' "$TF_TIMEOUT"
      fail terraform-init "exit status $rc (output above)"
      skip terraform-validate "terraform init failed"
    fi
    unset TF_DATA_DIR
  fi
fi

# --- sbt ----------------------------------------------------------------------------------------
if $SKIP_SBT; then
  skip sbt "--skip-sbt"
elif ! need sbt; then
  fail sbt "sbt is not on PATH"
else
  step "sbt check (scalafmtCheckAll; scalafmtSbtCheck; Test/compile; contractTest; markTestRun = all tests)"
  if sbt -batch -no-colors check; then
    pass sbt "scalafmt, Test/compile, contract tests and all module tests passed"
  else
    fail sbt "sbt check failed (output above)"
  fi
fi

# --- result -------------------------------------------------------------------------------------
if [ "${#FAILED[@]}" -gt 0 ]; then
  printf '==> FAIL %s gate(s) failed: %s\n' "${#FAILED[@]}" "${FAILED[*]}"
  printf '==> RESULT FAIL\n'
  exit 1
fi
if [ "${#SKIPPED[@]}" -gt 0 ]; then
  printf '==> RESULT PARTIAL every gate that ran passed; skipped: %s\n' "${SKIPPED[*]}"
  exit 4
fi
printf '==> RESULT PASS every gate passed\n'
exit 0
