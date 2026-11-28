#!/usr/bin/env bash
# scripts/evidence/archive-evidence.sh: gather the evidence of one validation, packaging,
# planning, deployment, pipeline or experiment session into a new, versioned local directory.
#
# WHO RUNS IT: anyone (agents, the human). It makes NO AWS call and changes no infrastructure. It
#   only reads the files it is given and the repository's own build outputs, and copies them.
#   It never moves or deletes a source file and never overwrites an evidence directory or a file
#   inside one.
#
# Usage:
#   scripts/evidence/archive-evidence.sh <env> [options]
#     <env>                       local | dev (recorded; selects environments/<env>.tfvars for
#                                 the Region fallback)
#     --label <name>              suffix of the directory name ([a-z0-9-], 1-40 characters)
#     --out <dir>                 parent directory (default target/evidence). Resolved with
#                                 pwd -P; refused inside .claude/, docs/, modules/, .git/, datasets/, .terraform/, and
#                                 refused inside the repository unless git ignores it.
#     --check-log <file>          captured output of scripts/check.sh
#     --package-record <dir|latest>  a record directory of scripts/package.sh (latest = the one
#                                 named in target/package/LATEST); its jars are NOT copied, only
#                                 package-record.json, SHA256SUMS and image-context.sha256
#     --plan-log <file>           captured output of scripts/deploy/plan.sh. It must contain the
#                                 "==> PLAN FILE" line. A UTF-16 log is refused (save it as
#                                 UTF-8); CR characters are ignored when parsing.
#     --plan-file <file>          the plan file named by that line; with --plan-log its base name
#                                 must equal the one in the line. Only its SHA-256 is recorded;
#                                 the file itself is never copied (it holds every planned value).
#     --plan-summary              also derive the IAM / KMS / network and stateful-resource
#                                 actions from `terraform show -json <plan file>` (needs jq and
#                                 the infra/terraform directory that plan.sh initialised)
#     --deploy-log <file>         output of scripts/deploy/deploy.sh (build-push lines carry the
#                                 image digests; verify lines the deployed revisions); repeatable
#     --smoke-log <file>          output of scripts/smoke/smoke-test.sh
#     --run-record <file>         a run record of scripts/reproduce/run-bounded-pipeline.sh;
#                                 repeatable
#     --experiment-run <dir>      a run directory of scripts/experiment/run-experiment.sh;
#                                 repeatable
#     --cloudwatch-export <file>  a CloudWatch metric export the operator saved (for example
#                                 the JSON of `aws cloudwatch get-metric-data`); repeatable. This
#                                 script does not call CloudWatch.
#     --release-notes <file>      release notes or release record
#     --dry-run                   screen every input and print what would be gathered; write
#                                 nothing
#
# WARNING: the default --out is under the repository's target/, which `sbt clean` empties (sbt
#   deletes the root project's target/ except its own keep list). For evidence you must keep,
#   pass --out with a directory outside the repository.
#
# Always gathered: release metadata (commit SHA, branch, `git describe`, working-tree state, UTC
# time, Terraform / Java / sbt versions) and the sbt test reports (JUnit XML under
# modules/*/target/test-reports and tests/target/test-reports), if present. Every copied item
# records its source modification time, so a stale report from an earlier run is visible.
#
# Output: <out>/<env>/<utc>-<sha12>[-<label>]/ containing the copies, evidence-index.json (every
# item with its category, source, source SHA-256, copied SHA-256, redacted and binary flags,
# source mtime and status COLLECTED / NOT PROVIDED / REFUSED (<reason>)), plan/plan-record.json
# when a plan file is given (plan checksum, commit, target account, Region, counts, destructive
# and safety-reducing line counts (null without a plan log), and with --plan-summary the IAM /
# KMS / network and stateful actions), and SHA256SUMS over every file. Repeatable inputs get an
# index prefix (1-, 2-, ...) so two sources with the same name never collide.
#
# Screening (every input file, before anything is written):
#   - refused by name: .env*, *.pem, *.key, *.p12, *.pfx, *.tfstate, *.tfstate.*, *.tfplan,
#     *.tfvars, *.backend.hcl, credentials, *credentials.json
#   - refused by content, case-insensitively: an AWS access key ID (AKIA/ASIA + 16),
#     aws_secret_access_key, aws_session_token, the AWS JSON keys "SecretAccessKey",
#     "SessionToken", "AccessKeyId" and "SecretString", a GitHub token (ghp_..., github_pat_...),
#     an sk-... key, a private-key block, "Authorization: Bearer|Basic <value>",
#     "x-api-key: <value>", <NAME>_API_KEY or <NAME>_TOKEN assigned a value of 8 or more
#     characters, and password / passwd / secret assigned a value of 4 or more characters. A grep
#     error (exit 2) is also a refusal.
#   - binary content (any NUL byte, or a UTF-16 byte-order mark): refused, except for files
#     inside an --experiment-run directory, which are copied byte for byte (binary=true, never
#     redacted) after the name and secret-pattern screens (grep -a reads binary too).
#   - E-mail addresses in copied text files are replaced by <redacted-email> (plan output can
#     show alert subscription addresses). redacted=true means the copied bytes differ from the
#     source (sourceSha256 != sha256) because of that replacement (under Git Bash the
#     replacement also drops the CR of CRLF lines). A text file with no address is copied byte
#     for byte (redacted=false). Account IDs are kept: the
#     target account is part of the record.
#   Pattern screening is a safety net, not proof that a file holds no secret.
#
# Refusal handling and exit status:
#   - an explicitly named input (--check-log, --package-record files, --plan-log, --plan-file,
#     --deploy-log, --smoke-log, --run-record, --cloudwatch-export, --release-notes) that is
#     refused ends the run with exit 1 before anything is written;
#   - a gathered item (a JUnit report, or a file inside an --experiment-run directory) that is
#     refused is listed as "REFUSED (<reason>)" in evidence-index.json and on a
#     "==> CHECK screen-item REFUSED" line, and the archive continues (exit 0).
#   Exit status: 0 archived (or dry run); 1 failure (missing or refused named input); 2 usage
#   error.
# Environment variables: none required.
# Requires: bash >= 4.4, git, sha256sum, sed, grep, find, sort, tr, od; jq and terraform only for
#   --plan-summary.
set -euo pipefail

if [ "${BASH_VERSINFO[0]}" -lt 4 ] || { [ "${BASH_VERSINFO[0]}" -eq 4 ] && [ "${BASH_VERSINFO[1]}" -lt 4 ]; }; then
  printf '==> FAIL bash >= 4.4 is required (this is %s)\n' "$BASH_VERSION" >&2
  exit 2
fi

REPO_ROOT="$(git rev-parse --show-toplevel)"
cd "$REPO_ROOT"
REPO_ROOT_P="$(pwd -P)"
REPO_ROOT_M="$REPO_ROOT_P"
if command -v cygpath >/dev/null 2>&1; then REPO_ROOT_M="$(cygpath -m "$REPO_ROOT_P")"; fi
source scripts/deploy/lib/common.sh

usage() { sed -n '2,/^set -euo pipefail/p' "$0" | tr -d '\r' | sed -e '$d' -e 's/^# \{0,1\}//'; }
usage_die() {
  printf '==> FAIL %s (see --help)\n' "$*" >&2
  exit 2
}

case "${1:-}" in
  -h | --help)
    usage
    exit 0
    ;;
esac
ENVIRONMENT="${1:-}"
case "$ENVIRONMENT" in
  local | dev) ;;
  *) usage_die "the first argument must be the environment: local | dev" ;;
esac
shift

LABEL=""
OUT_PARENT="target/evidence"
CHECK_LOG=""
PACKAGE_REC=""
PLAN_LOG=""
PLAN_FILE=""
PLAN_SUMMARY=false
SMOKE_LOG=""
RELEASE_NOTES=""
DRY_RUN=false
DEPLOY_LOGS=()
RUN_RECORDS=()
EXPERIMENT_RUNS=()
CW_EXPORTS=()
val() { [ "$1" -ge 2 ] && [ -n "$3" ] && [[ "$3" != --* ]] || usage_die "$2 needs a value"; }
while [ $# -gt 0 ]; do
  case "$1" in
    --label) val $# "$1" "${2:-}"; LABEL="$2"; shift 2 ;;
    --out) val $# "$1" "${2:-}"; OUT_PARENT="$2"; shift 2 ;;
    --check-log) val $# "$1" "${2:-}"; CHECK_LOG="$2"; shift 2 ;;
    --package-record) val $# "$1" "${2:-}"; PACKAGE_REC="$2"; shift 2 ;;
    --plan-log) val $# "$1" "${2:-}"; PLAN_LOG="$2"; shift 2 ;;
    --plan-file) val $# "$1" "${2:-}"; PLAN_FILE="$2"; shift 2 ;;
    --plan-summary) PLAN_SUMMARY=true; shift ;;
    --deploy-log) val $# "$1" "${2:-}"; DEPLOY_LOGS+=("$2"); shift 2 ;;
    --smoke-log) val $# "$1" "${2:-}"; SMOKE_LOG="$2"; shift 2 ;;
    --run-record) val $# "$1" "${2:-}"; RUN_RECORDS+=("$2"); shift 2 ;;
    --experiment-run)
      val $# "$1" "${2:-}"
      d="$2"
      while [ "${#d}" -gt 1 ] && [ "${d%/}" != "$d" ]; do d="${d%/}"; done
      EXPERIMENT_RUNS+=("$d")
      shift 2
      ;;
    --cloudwatch-export) val $# "$1" "${2:-}"; CW_EXPORTS+=("$2"); shift 2 ;;
    --release-notes) val $# "$1" "${2:-}"; RELEASE_NOTES="$2"; shift 2 ;;
    --dry-run) DRY_RUN=true; shift ;;
    *) usage_die "unknown argument: $1" ;;
  esac
done
[ -z "$LABEL" ] || [[ "$LABEL" =~ ^[a-z0-9][a-z0-9-]{0,39}$ ]] || usage_die "--label must be 1-40 characters of [a-z0-9-]"
! $PLAN_SUMMARY || [ -n "$PLAN_FILE" ] || usage_die "--plan-summary needs --plan-file"

# resolve_out_dir <path> <flag>: absolute physical path of an output directory (it may not exist
# yet). Refuses backslashes, .., paths inside .claude/, docs/, modules/, .git/, datasets/ or a
# .terraform/ directory (compared case-insensitively in canonical C:/ form), the repository root, and
# any other in-repository path that git does not ignore.
resolve_out_dir() {
  local p="$1" flag="$2" base rest="" abs absm absc rootc rel
  case "$p" in *\\*) usage_die "$flag must use forward slashes, not backslashes" ;; esac
  case "/$p/" in */../*) usage_die "$flag must not contain '..'" ;; esac
  case "$p" in /* | [A-Za-z]:/*) ;; *) p="$REPO_ROOT_P/$p" ;; esac
  p="${p%/}"
  base="$p"
  while [ ! -d "$base" ]; do
    rest="/$(basename "$base")$rest"
    base="$(dirname "$base")"
  done
  abs="$(cd "$base" && pwd -P)" || usage_die "$flag: cannot resolve the directory $base"
  [ -n "$abs" ] || usage_die "$flag: cannot resolve the directory $base"
  abs="$abs$rest"
  # MSYS keeps the case the caller typed (cd /c/USERS/... && pwd -P prints /c/USERS/...), and
  # Windows paths are case-insensitive, so the comparison uses canonical lower-cased C:/ form.
  absm="$abs"
  if command -v cygpath >/dev/null 2>&1; then absm="$(cygpath -m "$abs")"; fi
  absc="${absm,,}"
  rootc="$REPO_ROOT_M"
  rootc="${rootc,,}"
  case "$absc/" in
    "$rootc"/*)
      rel="${absm:${#rootc}}"
      rel="${rel#/}"
      [ -n "$rel" ] || usage_die "$flag must not be the repository root"
      case "${rel,,}/" in
        .claude/* | docs/* | modules/* | .git/* | datasets/* | .terraform/* | */.terraform/*)
          usage_die "$flag must not be inside .claude/, docs/, modules/, .git/, datasets/ or a .terraform/ directory ($rel)"
          ;;
      esac
      git check-ignore -q --no-index -- "$rel/" || usage_die "$flag $rel is inside the repository but not ignored by git"
      ;;
  esac
  printf '%s' "$abs"
}
OUT_PARENT="$(resolve_out_dir "$OUT_PARENT" --out)" || exit 2

if [ "$PACKAGE_REC" = "latest" ]; then
  [ -f target/package/LATEST ] || sc_die "--package-record latest: target/package/LATEST does not exist (run scripts/package.sh first)"
  PACKAGE_REC="$(head -n 1 target/package/LATEST | tr -d '\r')"
fi

sc_require_cmd git sha256sum sed grep find sort tr od
if $PLAN_SUMMARY; then sc_require_cmd jq terraform; fi

# JSON string: escapes backslash, quote and every control character.
json_str() {
  local s="$1" out="" c i
  s="${s//\\/\\\\}"
  s="${s//\"/\\\"}"
  if [[ "$s" == *[[:cntrl:]]* ]]; then
    for ((i = 0; i < ${#s}; i++)); do
      c="${s:i:1}"
      case "$c" in [[:cntrl:]]) printf -v c '\\u%04x' "'$c" ;; esac
      out+="$c"
    done
    s="$out"
  fi
  printf '"%s"' "$s"
}
mtime_utc() { date -u -r "$1" +%Y-%m-%dT%H:%M:%SZ 2>/dev/null || printf 'UNKNOWN'; }

# --- input screening ----------------------------------------------------------------------------
SECRET_CONTENT='(akia|asia)[0-9a-z]{16}|aws_secret_access_key|aws_session_token|"(secretaccesskey|sessiontoken|accesskeyid)"[[:space:]]*:|"secretstring"[[:space:]]*:|ghp_[a-z0-9]{20,}|github_pat_[a-z0-9_]{20,}|sk-[a-z0-9_-]{20,}|-----begin [a-z ]*private key|authorization:[[:space:]]*(bearer|basic)[[:space:]]+[^[:space:]]{8,}|x-api-key:[[:space:]]*[^[:space:]]{8,}|[a-z0-9_]*_api_key[[:space:]]*[=:][[:space:]]*["'"'"']?[^[:space:]"'"'"']{8,}|[a-z0-9_]*_token[[:space:]]*[=:][[:space:]]*["'"'"']?[^[:space:]"'"'"']{8,}|(password|passwd|secret)[[:space:]]*[=:][[:space:]]*["'"'"']?[^[:space:]"'"'"']{4,}'

# screen_reason <file> <binary allowed: true|false>. Prints nothing when the file may be copied
# as text, "BINARY" when it may be copied as binary (allowed only for experiment outputs), and
# "REFUSED:<reason>" otherwise. The name and secret-pattern screens apply to binary files too.
screen_reason() {
  local f="$1" allow="$2" b bom total nonul rc=0 binary=false
  b="$(basename "$f")"
  case "$b" in
    .env* | *.pem | *.key | *.p12 | *.pfx | *.tfstate | *.tfstate.* | *.tfplan | *.tfvars | *.backend.hcl | credentials | *credentials.json)
      printf 'REFUSED:the file name looks like a secret, state or plan file'
      return 0
      ;;
  esac
  bom="$(head -c 2 "$f" | od -An -tx1 | tr -d ' \n')"
  total="$(wc -c <"$f" | tr -d ' ')"
  nonul="$(tr -d '\000' <"$f" | wc -c | tr -d ' ')"
  if [ "$bom" = fffe ] || [ "$bom" = feff ] || [ "$total" != "$nonul" ]; then
    if ! $allow; then
      printf 'REFUSED:binary or UTF-16 content (NUL bytes or a UTF-16 byte-order mark); convert text to UTF-8'
      return 0
    fi
    binary=true
  fi
  grep -a -i -q -E -- "$SECRET_CONTENT" "$f" || rc=$?
  case "$rc" in
    0) printf 'REFUSED:matches a secret pattern' ;;
    1) if $binary; then printf 'BINARY'; fi ;;
    *) printf 'REFUSED:the secret screen could not read it (grep exit %s)' "$rc" ;;
  esac
}
# Explicitly named inputs: any refusal ends the script (exit 1).
need_file() {
  local r
  [ -f "$1" ] || sc_die "$2: $1 is not a file"
  r="$(screen_reason "$1" false)"
  [ -z "$r" ] || sc_die "refusing $2 $1: ${r#REFUSED:}"
}
# Gathered items (test reports, files inside an experiment run directory): a refusal is recorded
# per item as REFUSED in the index and the archive continues.
declare -A ITEM_SCREEN=()
REFUSED_ITEMS=0
screen_item() { # <file> <binary allowed>
  local r
  r="$(screen_reason "$1" "$2")"
  ITEM_SCREEN["$1"]="$r"
  case "$r" in
    REFUSED:*)
      REFUSED_ITEMS=$((REFUSED_ITEMS + 1))
      sc_check screen-item REFUSED "$1: ${r#REFUSED:}"
      ;;
  esac
}

sc_step "inputs environment=$ENVIRONMENT"
[ -z "$CHECK_LOG" ] || need_file "$CHECK_LOG" --check-log
if [ -n "$PACKAGE_REC" ]; then
  for f in package-record.json SHA256SUMS image-context.sha256; do
    need_file "$PACKAGE_REC/$f" --package-record
  done
fi
[ -z "$SMOKE_LOG" ] || need_file "$SMOKE_LOG" --smoke-log
[ -z "$RELEASE_NOTES" ] || need_file "$RELEASE_NOTES" --release-notes
for f in ${DEPLOY_LOGS[@]+"${DEPLOY_LOGS[@]}"}; do need_file "$f" --deploy-log; done
for f in ${RUN_RECORDS[@]+"${RUN_RECORDS[@]}"}; do need_file "$f" --run-record; done
for f in ${CW_EXPORTS[@]+"${CW_EXPORTS[@]}"}; do need_file "$f" --cloudwatch-export; done
for d in ${EXPERIMENT_RUNS[@]+"${EXPERIMENT_RUNS[@]}"}; do
  [ -d "$d" ] || sc_die "--experiment-run: $d is not a directory"
  while IFS= read -r -d '' f; do screen_item "$f" true; done < <(find "$d" -type f -print0 | LC_ALL=C sort -z)
done
mapfile -d '' TEST_REPORTS < <(find modules tests -path '*/target/test-reports/*.xml' -type f -print0 2>/dev/null | LC_ALL=C sort -z)
for f in ${TEST_REPORTS[@]+"${TEST_REPORTS[@]}"}; do screen_item "$f" false; done

# Plan facts, parsed from a CR-free copy of the plan log.
PLAN_TXT=""
P_COMMIT=""
P_ACCOUNT=""
P_SUMMARY=""
P_FILE=""
P_DESTRUCTIVE=null
P_SAFETY=null
if [ -n "$PLAN_LOG" ]; then
  need_file "$PLAN_LOG" --plan-log
  PLAN_TXT="$(tr -d '\r' <"$PLAN_LOG")"
  P_FILE="$(sed -n 's/^==> PLAN FILE //p' <<<"$PLAN_TXT" | tail -n 1)"
  [ -n "$P_FILE" ] || sc_die "--plan-log $PLAN_LOG has no '==> PLAN FILE' line (not a complete plan.sh output)"
  P_COMMIT="$(sed -n 's/^    commit \([0-9a-f]\{40\}\)$/\1/p' <<<"$PLAN_TXT" | head -n 1)"
  P_ACCOUNT="$(sed -n 's/^    caller account \([0-9]\{12\}\)$/\1/p' <<<"$PLAN_TXT" | head -n 1)"
  P_SUMMARY="$(sed -n 's/^==> PLAN SUMMARY //p' <<<"$PLAN_TXT" | tail -n 1)"
  P_DESTRUCTIVE="$(grep -c '^==> DESTRUCTIVE' <<<"$PLAN_TXT" || true)"
  P_SAFETY="$(grep -c '^==> SAFETY-REDUCING' <<<"$PLAN_TXT" || true)"
fi
if [ -n "$PLAN_FILE" ]; then
  [ -f "$PLAN_FILE" ] || sc_die "--plan-file: $PLAN_FILE is not a file"
  if [ -n "$P_FILE" ] && [ "$(basename "$PLAN_FILE")" != "$(basename "$P_FILE")" ]; then
    sc_die "--plan-file $(basename "$PLAN_FILE") is not the plan file named in the plan log ($(basename "$P_FILE"))"
  fi
elif [ -n "$PLAN_LOG" ]; then
  sc_info "note: --plan-log without --plan-file: the plan checksum is NOT archived"
fi
sc_check inputs PASS "every named input passed screening; test reports: ${#TEST_REPORTS[@]}; gathered items refused: $REFUSED_ITEMS"

SHA="$(sc_git_sha)"
STAMP="$(sc_utc_stamp)"
DEST="$OUT_PARENT/$ENVIRONMENT/$STAMP-${SHA:0:12}${LABEL:+-$LABEL}"

if $DRY_RUN; then
  sc_step "dry-run (nothing is written)"
  sc_info "destination $DEST"
  sc_info "release metadata for commit $SHA"
  sc_info "test reports: ${#TEST_REPORTS[@]} file(s)"
  for item in "check-log=$CHECK_LOG" "package-record=$PACKAGE_REC" "plan-log=$PLAN_LOG" "plan-file (checksum only)=$PLAN_FILE" "smoke-log=$SMOKE_LOG" "release-notes=$RELEASE_NOTES"; do
    sc_info "${item%%=*}: ${item#*=}"
  done
  sc_info "deploy logs: ${#DEPLOY_LOGS[@]}; run records: ${#RUN_RECORDS[@]}; experiment runs: ${#EXPERIMENT_RUNS[@]}; CloudWatch exports: ${#CW_EXPORTS[@]}"
  sc_info "plan summary via terraform show -json: $PLAN_SUMMARY"
  printf '==> RESULT DRY-RUN nothing was written\n'
  exit 0
fi

[ ! -e "$DEST" ] || sc_die "$DEST already exists; refusing to overwrite"
mkdir -p "$DEST"
INDEX=()

# copy_item <category> <source file> <destination path relative to DEST>.
#   - an item refused by screen_item is not copied; the index records REFUSED (<reason>);
#   - a binary experiment output (screened as BINARY) is copied byte for byte, binary=true;
#   - every other source is text: e-mail addresses are replaced by <redacted-email>, and
#     redacted=true means the copied bytes differ from the source because of that replacement.
EMAIL_RE='[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}'
copy_item() {
  local cat="$1" src="$2" rel="$3" sum srcsum redacted=false binary=false screen="${ITEM_SCREEN[$2]:-}"
  srcsum="$(sha256sum "$src" | cut -d' ' -f1)"
  case "$screen" in
    REFUSED:*)
      INDEX+=("{\"category\":$(json_str "$cat"),\"status\":$(json_str "REFUSED (${screen#REFUSED:})"),\"source\":$(json_str "$src"),\"sourceSha256\":\"$srcsum\",\"sourceMtimeUtc\":\"$(mtime_utc "$src")\"}")
      sc_check "collect-$cat" SKIP "REFUSED: $src (${screen#REFUSED:})"
      return 0
      ;;
  esac
  [ ! -e "$DEST/$rel" ] || sc_die "two inputs map to the same evidence path $rel; refusing to overwrite"
  mkdir -p "$(dirname "$DEST/$rel")"
  if [ "$screen" = BINARY ]; then
    binary=true
    cp -- "$src" "$DEST/$rel"
  elif ! grep -a -q -E -- "$EMAIL_RE" "$src"; then
    # No e-mail address: copy byte for byte. (sed under Git Bash drops the CR of CRLF lines, so
    # running it on every file changed CRLF files, e.g. jq output on Windows, and marked them
    # redacted although nothing was redacted.)
    cp -- "$src" "$DEST/$rel"
  else
    sed -E "s/$EMAIL_RE/<redacted-email>/g" "$src" >"$DEST/$rel"
  fi
  sum="$(sha256sum "$DEST/$rel" | cut -d' ' -f1)"
  [ "$srcsum" = "$sum" ] || redacted=true
  INDEX+=("{\"category\":$(json_str "$cat"),\"status\":\"COLLECTED\",\"source\":$(json_str "$src"),\"sourceSha256\":\"$srcsum\",\"sourceMtimeUtc\":\"$(mtime_utc "$src")\",\"path\":$(json_str "$rel"),\"sha256\":\"$sum\",\"redacted\":$redacted,\"binary\":$binary}")
  if $redacted; then
    sc_check "collect-$cat" PASS "$rel (e-mail addresses redacted)"
  elif $binary; then
    sc_check "collect-$cat" PASS "$rel (binary, copied unredacted)"
  else
    sc_check "collect-$cat" PASS "$rel"
  fi
}
add_generated() { # <category> <path relative to DEST>
  INDEX+=("{\"category\":$(json_str "$1"),\"status\":\"COLLECTED\",\"source\":\"generated\",\"path\":$(json_str "$2"),\"sha256\":\"$(sha256sum "$DEST/$2" | cut -d' ' -f1)\",\"redacted\":false}")
  sc_check "collect-$1" PASS "$2"
}
not_provided() {
  INDEX+=("{\"category\":$(json_str "$1"),\"status\":\"NOT PROVIDED\",\"note\":$(json_str "$2")}")
  sc_check "collect-$1" SKIP "NOT PROVIDED: $2"
}

# --- release metadata ---------------------------------------------------------------------------
sc_step "release-metadata"
DIRTY="$(git status --porcelain --untracked-files=normal | wc -l | tr -d ' ')"
TF_VERSION="$(terraform version 2>/dev/null | head -n 1 || true)"
JAVA_VERSION="$(java -version 2>&1 | head -n 1 || true)"
SBT_VERSION="$(sed -n 's/^sbt\.version *= *//p' project/build.properties 2>/dev/null | tr -d '\r' | head -n 1 || true)"
cat >"$DEST/release-metadata.json" <<EOF
{
  "recordType": "scholarchain-release-metadata",
  "environment": "$ENVIRONMENT",
  "commit": "$SHA",
  "branch": $(json_str "$(git rev-parse --abbrev-ref HEAD 2>/dev/null || true)"),
  "describe": $(json_str "$(git describe --tags --always --dirty 2>/dev/null || true)"),
  "uncommittedPaths": $DIRTY,
  "archivedAtUtc": "$STAMP",
  "terraformVersion": $(json_str "$TF_VERSION"),
  "javaVersion": $(json_str "$JAVA_VERSION"),
  "sbtVersion": $(json_str "$SBT_VERSION")
}
EOF
add_generated release-metadata release-metadata.json
if [ -n "$RELEASE_NOTES" ]; then copy_item release-notes "$RELEASE_NOTES" "release/$(basename "$RELEASE_NOTES")"; else not_provided release-notes "no --release-notes"; fi

# --- validation and tests -----------------------------------------------------------------------
sc_step "tests"
if [ -n "$CHECK_LOG" ]; then copy_item check-log "$CHECK_LOG" "tests/check.log"; else not_provided check-log "no --check-log"; fi
if [ "${#TEST_REPORTS[@]}" -gt 0 ]; then
  for f in "${TEST_REPORTS[@]}"; do
    copy_item test-report "$f" "tests/reports/${f%%/target/*}/$(basename "$f")"
  done
else
  not_provided test-report "no JUnit XML under modules/*/target/test-reports or tests/target/test-reports"
fi

# --- packaging ----------------------------------------------------------------------------------
sc_step "package"
if [ -n "$PACKAGE_REC" ]; then
  for f in package-record.json SHA256SUMS image-context.sha256; do
    copy_item package "$PACKAGE_REC/$f" "package/$f"
  done
else
  not_provided package "no --package-record"
fi

# --- plan ---------------------------------------------------------------------------------------
sc_step "plan"
if [ -n "$PLAN_LOG" ]; then copy_item plan-log "$PLAN_LOG" "plan/plan.log"; else not_provided plan-log "no --plan-log"; fi
if [ -n "$PLAN_FILE" ]; then
  PLAN_SHA="$(sha256sum "$PLAN_FILE" | cut -d' ' -f1)"
  sc_check plan-checksum PASS "$(basename "$PLAN_FILE") sha256=$PLAN_SHA"
  REGION="$(sed -n 's/^aws_region *= *"\([a-z0-9-]*\)".*/\1/p' "$SC_TF_DIR/environments/$ENVIRONMENT.tfvars" 2>/dev/null | head -n 1 || true)"
  REGION_SOURCE="$SC_TF_DIR/environments/$ENVIRONMENT.tfvars"
  IAM_JSON='"NOT DERIVED (run with --plan-summary)"'
  STATEFUL_JSON='"NOT DERIVED (run with --plan-summary)"'
  if $PLAN_SUMMARY; then
    sc_step "plan-summary (terraform show -json)"
    PJ="$(terraform -chdir="$SC_TF_DIR" show -json "$(sc_native_path "$(cd "$(dirname "$PLAN_FILE")" && pwd)/$(basename "$PLAN_FILE")")")" ||
      sc_die "terraform show -json failed for $PLAN_FILE (was infra/terraform initialised by plan.sh?)"
    R="$(jq -r '.variables.aws_region.value // empty' <<<"$PJ")"
    if [ -n "$R" ]; then
      REGION="$R"
      REGION_SOURCE="plan variables"
    fi
    IAM_JSON="$(jq -c '[.resource_changes[]?
      | select(.change.actions != ["no-op"] and .change.actions != ["read"])
      | select(.type | test("^aws_iam_|^aws_kms_|security_group|_policy$|^aws_lambda_permission$|^aws_lb|^aws_vpc_endpoint"))
      | {address, type, actions: .change.actions}]' <<<"$PJ")"
    STATEFUL_JSON="$(jq -c '[.resource_changes[]?
      | select(.change.actions != ["no-op"] and .change.actions != ["read"])
      | select(.type | test("^aws_s3_bucket$|^aws_s3vectors_|^aws_dynamodb_table$|^aws_neptune_cluster|^aws_ecr_repository$|^aws_kms_key$|^aws_cloudwatch_log_group$|^aws_secretsmanager_secret$"))
      | {address, type, actions: .change.actions}]' <<<"$PJ")"
    sc_check plan-summary PASS "iam/kms/network actions=$(jq length <<<"$IAM_JSON") stateful actions=$(jq length <<<"$STATEFUL_JSON")"
  fi
  mkdir -p "$DEST/plan"
  cat >"$DEST/plan/plan-record.json" <<EOF
{
  "recordType": "scholarchain-plan",
  "environment": "$ENVIRONMENT",
  "planFile": $(json_str "${P_FILE:-$PLAN_FILE}"),
  "planSha256": "$PLAN_SHA",
  "planLogProvided": $([ -n "$PLAN_LOG" ] && echo true || echo false),
  "commit": $(json_str "${P_COMMIT:-UNKNOWN}"),
  "targetAccount": $(json_str "${P_ACCOUNT:-UNKNOWN}"),
  "region": $(json_str "${REGION:-UNKNOWN}"),
  "regionSource": $(json_str "$REGION_SOURCE"),
  "summary": $(json_str "${P_SUMMARY:-UNKNOWN}"),
  "destructiveLines": $P_DESTRUCTIVE,
  "safetyReducingLines": $P_SAFETY,
  "iamKmsNetworkActions": $IAM_JSON,
  "statefulResourceActions": $STATEFUL_JSON,
  "note": "The plan file itself is not archived. The human compares planSha256 with the file before applying it. Counts are null when no plan log was given."
}
EOF
  add_generated plan-record plan/plan-record.json
else
  not_provided plan-record "no --plan-file (plan checksum not archived)"
fi

# --- deployment and smoke -----------------------------------------------------------------------
sc_step "deployment"
if [ "${#DEPLOY_LOGS[@]}" -gt 0 ]; then
  i=0
  for f in "${DEPLOY_LOGS[@]}"; do
    i=$((i + 1))
    copy_item deploy-log "$f" "deploy/$i-$(basename "$f")"
    tr -d '\r' <"$DEST/deploy/$i-$(basename "$f")" | grep -E '^==> CHECK (image-|service-.*-revision|state-image-tag)' >>"$DEST/deploy/image-digests-and-revisions.txt" || true
  done
  if [ -f "$DEST/deploy/image-digests-and-revisions.txt" ]; then
    add_generated image-digests deploy/image-digests-and-revisions.txt
  else
    not_provided image-digests "the deploy logs contain no image or revision CHECK lines"
  fi
else
  not_provided deploy-log "no --deploy-log (no image digests or deployed revisions)"
fi
if [ -n "$SMOKE_LOG" ]; then copy_item smoke-log "$SMOKE_LOG" "deploy/smoke.log"; else not_provided smoke-log "no --smoke-log"; fi

# --- runs, experiments, metrics -----------------------------------------------------------------
sc_step "runs"
if [ "${#RUN_RECORDS[@]}" -gt 0 ]; then
  i=0
  for f in "${RUN_RECORDS[@]}"; do
    i=$((i + 1))
    copy_item run-record "$f" "runs/$i-$(basename "$f")"
  done
else
  not_provided run-record "no --run-record"
fi
if [ "${#EXPERIMENT_RUNS[@]}" -gt 0 ]; then
  i=0
  for d in "${EXPERIMENT_RUNS[@]}"; do
    i=$((i + 1))
    base="$i-$(basename "$d")"
    while IFS= read -r -d '' f; do
      copy_item experiment "$f" "experiments/$base/${f#"$d"/}"
    done < <(find "$d" -type f -print0 | LC_ALL=C sort -z)
  done
else
  not_provided experiment "no --experiment-run"
fi
if [ "${#CW_EXPORTS[@]}" -gt 0 ]; then
  i=0
  for f in "${CW_EXPORTS[@]}"; do
    i=$((i + 1))
    copy_item cloudwatch-export "$f" "metrics/$i-$(basename "$f")"
  done
else
  not_provided cloudwatch-export "no --cloudwatch-export (this script does not query CloudWatch)"
fi

# --- index and checksums ------------------------------------------------------------------------
sc_step "index"
{
  printf '{\n  "recordType": "scholarchain-evidence-index",\n  "environment": "%s",\n  "commit": "%s",\n  "archivedAtUtc": "%s",\n  "items": [\n' "$ENVIRONMENT" "$SHA" "$STAMP"
  n=${#INDEX[@]}
  for ((k = 0; k < n; k++)); do
    printf '    %s%s\n' "${INDEX[$k]}" "$([ $((k + 1)) -lt "$n" ] && echo ,)"
  done
  printf '  ]\n}\n'
} >"$DEST/evidence-index.json"
SUMS_TMP="$(mktemp)"
(cd "$DEST" && find . -type f ! -name SHA256SUMS -print0 | LC_ALL=C sort -z | xargs -0 sha256sum) >"$SUMS_TMP"
mv -- "$SUMS_TMP" "$DEST/SHA256SUMS"
sc_check index PASS "$DEST/evidence-index.json ($n item(s)); $DEST/SHA256SUMS"
printf '==> RESULT evidence archived in %s (%s gathered item(s) refused; see REFUSED entries in the index)\n' "$DEST" "$REFUSED_ITEMS"
