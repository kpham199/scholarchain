#!/usr/bin/env bash
# scripts/experiment/run-experiment.sh: run ONE approved, manifest-defined experiment and write
# its run record.
#
# WHO RUNS IT: experiment-engineer (environment local) and deploy-engineer (environment dev,
#   through /experiment or /run-pipeline), each only after a recorded human approval of the exact
#   manifest. Credentials: none for local (AWS credential variables are removed from a local
#   run's environment); the pipeline-operator role for dev (used by
#   scripts/reproduce/run-bounded-pipeline.sh, which this script calls).
# This script never changes infrastructure and never creates or resizes clusters itself.
#
# Usage:
#   scripts/experiment/run-experiment.sh <env> <manifest> --approved-sha256 <64-hex>
#       --approval-ref <approval file> [--dry-run] [--record-dir <dir>]
#   scripts/experiment/run-experiment.sh --help
#     <env>              local | dev (docs/agents.md section 7); must equal the manifest's
#                        environment field
#     <manifest>         repository-relative path of a COMMITTED manifest under experiments/ or
#                        load-tests/ (experiment-engineer's paths), unmodified in the working tree
#     --approved-sha256  SHA-256 of the manifest file exactly as the human approved it
#     --approval-ref     repository-relative path of the COMMITTED approval record (see below)
#     --dry-run          run every check and print what would run; execute nothing and write
#                        nothing. If every check passed, also print the run record a real run
#                        would start from, rendered by the same function a real run uses
#                        (exitStatus null, status DRY-RUN), between the lines
#                        "==> DRY-RUN RECORD BEGIN" and "==> DRY-RUN RECORD END" on stdout.
#                        Exit 0 only if every check passed.
#     --record-dir <dir> parent directory for run records (default: $SCHOLARCHAIN_EXPERIMENT_RECORD_DIR,
#                        else target/experiment-runs). Resolved with pwd -P; refused inside
#                        .claude/, docs/, modules/, .git/, datasets/ or .terraform/, and refused inside the repository unless
#                        git ignores it.
#
# WARNING: the default record directory is under the repository's target/, which `sbt clean`
#   empties (sbt deletes the root project's target/ except its own keep list). Pass
#   --record-dir outside the repository, or archive the run with
#   scripts/evidence/archive-evidence.sh --out <dir outside the repository>, before any sbt clean.
#
# APPROVAL MECHANISM. Everything runs only when ALL of these hold; otherwise the script refuses
# (exit 3) before anything runs:
#   1. The manifest is a regular file (not a symlink: git mode 120000 is refused) under
#      experiments/ or load-tests/, tracked at HEAD, and its working-tree content hashes to the
#      blob at HEAD (`git hash-object` against `git rev-parse HEAD:<path>`; index flags such as
#      assume-unchanged or skip-worktree do not hide an edit).
#   2. The manifest's SHA-256 equals --approved-sha256.
#   3. --approval-ref is a human gate file: its path matches docs/agent-runs/<phase>/human-gate.md,
#      it is committed, unmodified and not a symlink, and:
#        a. it has exactly one line "## Signature" (column 1, trailing blanks or CR allowed). The
#           Signature section runs from that line to the next level-1 or level-2 heading
#           ("# " or "## ") or the end of the file; "### " sub-headings stay inside it. No such
#           line, or more than one, is a refusal.
#        b. the Signature section has a "Name: <signer>" line (column 1).
#        c. the Signature section has exactly one decision line (any line whose first letters
#           are "decision", in any case and after any markdown decoration), and that line is
#           exactly "Decision: ACCEPT" (blanks after the colon, trailing blanks or CR allowed).
#           Every other value is refused, including ACCEPTED, ACCEPT WITH CONDITIONS, APPROVE
#           and REJECT (Phase 13 gate condition 1, finding F4).
#        d. the Signature section does NOT contain "AWAITING HUMAN SIGNATURE". The phrase is
#           allowed elsewhere (the drafted header "Status: AWAITING HUMAN SIGNATURE" stays in
#           signed gates).
#        e. the Signature section has NO line whose first letters (in any case, after any
#           markdown decoration) are "conditions": "Decision: ACCEPT" followed by
#           "Conditions: ..." is in substance a conditional accept and is refused (human
#           decision, Phase 16 review P1-5). Conditions text outside the Signature section is
#           allowed. A CONDITIONS-CLEARED line (item 8) must therefore sit outside it too.
#        f. the file contains this exact line anywhere (leading and trailing blanks ignored;
#           path, hash and environment on the same line):
#             APPROVED-EXPERIMENT <manifest path> sha256=<manifest SHA-256> env=<env>
#      Example Signature section that passes:
#          ## Signature
#          Name: <signer>, Date: <date>
#          Decision: ACCEPT
#      The format was adopted by the human in Phase 13 gate condition 1; scripts/experiment/** is
#      bound to infra-engineer in docs/agents.md section 3 (ratified 2026-11-27). LIMITATION: git shows that the gate file
#      is committed and carries the lines; it cannot prove that the human wrote them. That rests
#      on review and commit history.
#   4. The manifest carries `approval: human-approved` and `approved_commit`, the commit the human
#      approved. It must be HEAD or an ancestor of HEAD, and EVERY committed path must be
#      identical between it and HEAD except exactly three: the manifest, the --approval-ref gate
#      file and the conditions_ref gate file (a manifest cannot name the commit that contains it).
#      Any other change, including the rest of experiments/**, is refused. If git cannot compute
#      the difference (for example a shallow clone without approved_commit), the run is refused.
#   5. The working tree has no tracked modification (git status --porcelain --untracked-files=no
#      is empty) and no untracked file under experiments/ or load-tests/, for EVERY run.
#      results_use: reported also refuses any untracked file anywhere (a fully clean tree).
#   6. The code the manifest names is bound by hash as well: script_sha256 (local-script) or
#      steps_file_sha256 (bounded-pipeline) equals the SHA-256 of that committed, unmodified,
#      non-symlink file.
#   7. Every field below is present and valid. dataset_type manifest (the default): dataset_id
#      must be an `- id:` of datasets/dataset-manifest.yaml. dataset_type repo-file (local runs
#      only): dataset_id is a repository-relative path under modules/ or experiments/ (no "..",
#      no "//", no backslash, no ":", not absolute, no leading "./") of a committed, unmodified,
#      non-symlink file, and dataset_sha256 equals the SHA-256 of its working-tree content.
#   8. results_use: reported (any environment) needs conditions_ref: a human gate file (same
#      rules as item 3, a-e) containing the exact line
#          CONDITIONS-CLEARED <manifest path> sha256=<manifest SHA-256>
#      recording the human decision on the Phase 11 gate conditions (condition 2: no live
#      entity-resolution or graph build is used for reported results until ER-1, ER-2, ER-3 and
#      SP-1 are repaired). The same proposal status and limitation as in item 3 apply.
#   Every run record copies Phase 11 conditions 1 and 6 as reminders; this script cannot check
#   them. A cloud run (dev) also passes every check of run-bounded-pipeline.sh, including its
#   clean-tree check; --approval-ref is passed to it as --approved-cost-ref.
#
# MANIFEST FORMAT: a flat "key: value" text file (a YAML subset: one key per line, no nesting,
# no lists; '#' starts a comment line; a value may be wrapped in double quotes; CRLF line ends
# are accepted). Unknown or duplicate keys are refused. Fields:
#   manifest_version     1
#   experiment_id        ^[a-z0-9][a-z0-9-]{2,62}$
#   title                free text
#   owner                experiment-engineer
#   approval             human-approved | draft
#   approved_commit      40-hex code commit the human approved (approval item 4)
#   environment          local | dev
#   runner               local-script | bounded-pipeline
#   script               (local-script) committed *.sh under experiments/ or load-tests/
#   script_sha256        (local-script) SHA-256 of that script
#   script_args          (local-script, optional) space-separated tokens of [A-Za-z0-9._/=:,@+-]
#                        and the placeholders {{RUN_ID}} {{RUN_DIR}} {{CODE_VERSION}}; passed as
#                        separate arguments, never through a shell
#   steps_file           (bounded-pipeline) committed JSON steps file under experiments/ (the
#                        contract is in scripts/reproduce/run-bounded-pipeline.sh)
#   steps_file_sha256    (bounded-pipeline) SHA-256 of that steps file
#   dataset_type         (optional) manifest | repo-file; default manifest. repo-file is refused
#                        unless both <env> and the environment field are local
#                        (run-bounded-pipeline.sh accepts only dataset-manifest IDs).
#   dataset_id           manifest: an `- id:` value of datasets/dataset-manifest.yaml (checked).
#                        repo-file: a repository path under modules/ or experiments/ (item 7)
#   dataset_sha256       (repo-file only, required there; refused for manifest) SHA-256 of the
#                        dataset file
#   dataset_version      dataset version or snapshot label (a label only; not checked)
#   max_runtime_minutes  1..720. Local: the script is stopped by timeout after this many minutes.
#                        Dev: only how long this script waits (run-bounded-pipeline.sh
#                        --timeout-minutes); the cloud execution is bounded by the state
#                        machine's own run budget, not by this value.
#   max_cost_usd         the human-approved cost estimate; RECORDED ONLY, not enforced. Must be
#                        0 for local.
#   resource_limits      free text: the sizes the run is bounded by (for dev, the Terraform EMR
#                        capacities and the state machine's run budget); recorded only
#   results_use          exploratory | reported
#   conditions_ref       (see approval item 8)
#   metrics_location     where the experiment writes its metrics (repository path, run
#                        directory placeholder {{RUN_DIR}}, or an s3:// prefix); recorded only,
#                        this script does not check that metrics appear there
#
# Local runs: `bash <script> <args>` from the repository root under GNU
# `timeout --kill-after=30s <max_runtime_minutes>m`, in an environment emptied with `env -i` and
# rebuilt from an allowlist: PATH, HOME, JAVA_HOME, TMP, TEMP, TMPDIR, LANG (each only if set),
# SYSTEMROOT (only if set; the Windows JVM needs it), SCHOLARCHAIN_RUN_ID, SCHOLARCHAIN_RUN_DIR,
# SCHOLARCHAIN_CODE_VERSION, AWS_EC2_METADATA_DISABLED=true, and AWS_CONFIG_FILE and
# AWS_SHARED_CREDENTIALS_FILE set to /dev/null. No other variable (in particular no AWS_* or
# token variable) reaches the experiment. Its stdout and stderr go to <run dir>/run.log.
# Exit status 124 from timeout is recorded as TIMED_OUT, 137 (killed) as KILLED.
# Cloud runs (dev): scripts/reproduce/run-bounded-pipeline.sh dev with the manifest's steps file,
# dataset, the approval path and --timeout-minutes. That script writes its run record into
# <run dir>/pipeline/ only once the execution has started. The Region is taken from a Step
# Functions ARN in that record if one is found, else recorded as UNKNOWN (UNVERIFIED: never
# exercised against a real execution).
#
# RUN RECORD: <record dir>/<experiment_id>/<run id>/run-record.json with commit SHA, tree state
# (treeDirty and the git status --porcelain list), manifest path and SHA-256, approval path,
# environment, Region, dataset ID, type (datasetType) and, for repo-file, datasetSha256, resource
# limits, start and end times (UTC), exit status, metrics location and output paths. Written by an EXIT trap on every exit path after the run directory is
# created; a SIGKILL of this script leaves no record.
#
# Exit status: 0 run finished with status 0 (or --dry-run with every check passing); 1 failure
#   or the experiment exited nonzero; 2 usage error; 3 approval refused.
#
# Environment variables (by name only): SCHOLARCHAIN_EXPERIMENT_RECORD_DIR (optional). A dev run
#   also needs those of run-bounded-pipeline.sh (SCHOLARCHAIN_BACKEND_CONFIG and the operator's
#   own AWS credentials, never read or printed here).
# Requires: bash >= 4.4, git, sha256sum, GNU coreutils timeout, awk; for dev also everything
#   run-bounded-pipeline.sh requires.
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
[ $# -ge 2 ] || usage_die "usage: run-experiment.sh <env> <manifest> --approved-sha256 <hex> --approval-ref <file>"
ENVIRONMENT="$1"
MANIFEST="$2"
shift 2
case "$ENVIRONMENT" in
  local | dev) ;;
  *) usage_die "environment '$ENVIRONMENT' is not approved (local | dev)" ;;
esac

APPROVED_SHA=""
APPROVAL_REF=""
DRY_RUN=false
RECORD_PARENT="${SCHOLARCHAIN_EXPERIMENT_RECORD_DIR:-target/experiment-runs}"
while [ $# -gt 0 ]; do
  case "$1" in
    --approved-sha256)
      [ $# -ge 2 ] || usage_die "--approved-sha256 needs a value"
      APPROVED_SHA="$2"
      shift 2
      ;;
    --approval-ref)
      [ $# -ge 2 ] || usage_die "--approval-ref needs a value"
      APPROVAL_REF="$2"
      shift 2
      ;;
    --record-dir)
      [ $# -ge 2 ] && [ -n "$2" ] || usage_die "--record-dir needs a value"
      RECORD_PARENT="$2"
      shift 2
      ;;
    --dry-run)
      DRY_RUN=true
      shift
      ;;
    *) usage_die "unknown argument: $1" ;;
  esac
done
[[ "$APPROVED_SHA" =~ ^[0-9a-f]{64}$ ]] || usage_die "--approved-sha256 must be 64 lowercase hex characters"
[[ "$APPROVAL_REF" =~ ^[A-Za-z0-9._/-]{3,200}$ ]] || usage_die "--approval-ref must be a repository-relative file path of [A-Za-z0-9._/-]"

sc_require_cmd git sha256sum timeout awk
[[ "$(timeout --version 2>/dev/null)" == *"GNU coreutils"* ]] || sc_die "timeout on PATH is not GNU coreutils timeout (Windows timeout.exe first on PATH?)"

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
RECORD_PARENT="$(resolve_out_dir "$RECORD_PARENT" --record-dir)" || exit 2

REFUSALS=0
refuse() {
  sc_check "$1" FAIL "$2"
  REFUSALS=$((REFUSALS + 1))
}
ok() { sc_check "$1" PASS "${2:-}"; }

# committed_unmodified <path>: a regular file (git mode 100644 or 100755, not a symlink) tracked
# at HEAD whose working-tree content hashes to the HEAD blob. Prints the reason on failure.
committed_unmodified() {
  local mode head_blob work_blob
  [ ! -L "$1" ] || {
    echo "is a symlink"
    return 1
  }
  mode="$(git ls-tree HEAD -- "$1" | awk '{print $1}')"
  case "$mode" in
    100644 | 100755) ;;
    120000)
      echo "is a symlink in git (mode 120000)"
      return 1
      ;;
    "")
      echo "is not committed at HEAD"
      return 1
      ;;
    *)
      echo "has unsupported git mode $mode"
      return 1
      ;;
  esac
  mode="$(git ls-files -s -- "$1" | awk '{print $1}')"
  [ "$mode" != "120000" ] || {
    echo "is a symlink in the index (mode 120000)"
    return 1
  }
  head_blob="$(git rev-parse "HEAD:$1" 2>/dev/null)" || {
    echo "is not committed at HEAD"
    return 1
  }
  work_blob="$(git hash-object -- "$1" 2>/dev/null)" || {
    echo "cannot be hashed"
    return 1
  }
  [ "$head_blob" = "$work_blob" ] || {
    echo "differs from HEAD (working tree $work_blob, HEAD $head_blob)"
    return 1
  }
}
# in_tree <path> <tree...>: a normalised repository-relative path inside one of the trees.
in_tree() {
  local p="$1" t
  shift
  case "$p" in /* | *..* | *\\* | *:* | ./*) return 1 ;; esac
  for t in "$@"; do
    case "$p" in "$t"/?*) return 0 ;; esac
  done
  return 1
}
# committed_file_check <check name> <path> <description>; PASS/FAIL line, returns status.
committed_file_check() {
  local why
  if why="$(committed_unmodified "$2")"; then
    ok "$1" "$2 (committed, unmodified, regular file)"
  else
    refuse "$1" "$2 $why ($3)"
    return 1
  fi
}

SHA="$(sc_git_sha)"
TREE_STATUS="$(git status --porcelain --untracked-files=normal)"
TREE_DIRTY=false
[ -z "$TREE_STATUS" ] || TREE_DIRTY=true

# --- approval checks ----------------------------------------------------------------------------
sc_step "approval manifest=$MANIFEST environment=$ENVIRONMENT"
MANIFEST="${MANIFEST#./}"
# Location first: nothing outside experiment-engineer's trees is read or hashed.
if ! in_tree "$MANIFEST" experiments load-tests; then
  refuse manifest-location "$MANIFEST is not a repository-relative path under experiments/ or load-tests/"
  printf '==> FAIL experiment refused: %s check(s) failed; nothing was run\n' "$REFUSALS" >&2
  exit 3
fi
ok manifest-location "$MANIFEST"
if [ ! -f "$MANIFEST" ]; then
  refuse manifest-exists "$MANIFEST is not a file"
  printf '==> FAIL experiment refused: %s check(s) failed; nothing was run\n' "$REFUSALS" >&2
  exit 3
fi
committed_file_check manifest-committed "$MANIFEST" "the approved bytes must be the committed bytes" || true
ACTUAL_SHA="$(sha256sum "$MANIFEST" | cut -d' ' -f1)"
if [ "$ACTUAL_SHA" = "$APPROVED_SHA" ]; then
  ok manifest-sha256 "$ACTUAL_SHA"
else
  refuse manifest-sha256 "file has $ACTUAL_SHA, approval names $APPROVED_SHA"
fi

# approval_record_check <check name> <path> <required line>: the record must be a committed,
# unmodified human gate file docs/agent-runs/<phase>/human-gate.md with exactly one "## Signature"
# section that holds a "Name:" line, exactly one decision line, which is "Decision: ACCEPT", and
# no "AWAITING HUMAN SIGNATURE"; and the file must hold the required line anywhere (leading and
# trailing blanks ignored).
approval_record_check() {
  local name="$1" path="$2" want="$3" text raw sig nsig ndec
  if ! [[ "$path" =~ ^docs/agent-runs/[A-Za-z0-9._-]+/human-gate\.md$ ]]; then
    refuse "$name" "$path is not a human gate file docs/agent-runs/<phase>/human-gate.md"
    return 0
  fi
  [ -f "$path" ] || {
    refuse "$name" "$path is not a file"
    return 0
  }
  committed_file_check "$name-committed" "$path" "a human gate file must be committed" || return 0
  # raw: CR and trailing blanks removed (headings and signature lines must start in column 1).
  # text: leading blanks removed as well (for the required line only).
  raw="$(tr -d '\r' <"$path" | sed -e 's/[[:space:]]*$//')"
  text="$(sed -e 's/^[[:space:]]*//' <<<"$raw")"
  # The Signature section: from the single line "## Signature" up to (not including) the next
  # level-1 or level-2 heading ("# ..." or "## ..."), or the end of the file. "### ..." headings
  # stay inside the section. No such heading, or more than one, is a refusal (fail closed).
  nsig="$(awk '$0 == "## Signature" { n++ } END { print n + 0 }' <<<"$raw")"
  if [ "$nsig" != "1" ]; then
    refuse "$name-signature-section" "$path has $nsig '## Signature' heading lines; exactly one is required"
    return 0
  fi
  sig="$(awk '$0 == "## Signature" { in_s = 1; next } in_s && /^##?([[:space:]]|$)/ { in_s = 0 } in_s' <<<"$raw")"
  ok "$name-signature-section" "$path has one '## Signature' section"
  if grep -a -q -F 'AWAITING HUMAN SIGNATURE' <<<"$sig"; then
    refuse "$name-signed" "$path Signature section still says AWAITING HUMAN SIGNATURE"
  else
    ok "$name-signed" "$path Signature section has no AWAITING HUMAN SIGNATURE"
  fi
  if grep -a -q -E '^Name:[[:space:]]*[^[:space:]]' <<<"$sig"; then
    ok "$name-name" "$path Signature section has a Name: line"
  else
    refuse "$name-name" "$path Signature section has no 'Name: <signer>' line"
  fi
  # Every line in the section that mentions a decision (any case, any markdown decoration)
  # counts; exactly one is allowed, and it must be exactly "Decision: ACCEPT".
  ndec="$(grep -a -c -i -E '^[^[:alnum:]]*decision' <<<"$sig" || true)"
  if [ "$ndec" != "1" ]; then
    refuse "$name-decision" "$path Signature section has $ndec Decision lines; exactly one 'Decision: ACCEPT' is required"
  elif grep -a -q -x -E 'Decision:[[:blank:]]+ACCEPT' <<<"$sig"; then
    ok "$name-decision" "$path Signature section has Decision: ACCEPT"
  else
    refuse "$name-decision" "$path Signature section decision is not exactly 'Decision: ACCEPT' (found: $(grep -a -i -E '^[^[:alnum:]]*decision' <<<"$sig" | head -n 1))"
  fi
  # Human decision (Phase 16 review P1-5): "Decision: ACCEPT" plus a "Conditions:" line in the
  # Signature section is a conditional accept; any line there starting with "conditions"
  # (any case, after markdown decoration) is refused.
  if grep -a -q -i -E '^[^[:alnum:]]*conditions' <<<"$sig"; then
    refuse "$name-conditions" "$path Signature section has a Conditions line ($(grep -a -i -E '^[^[:alnum:]]*conditions' <<<"$sig" | head -n 1)); only an unconditional 'Decision: ACCEPT' approves"
  else
    ok "$name-conditions" "$path Signature section has no Conditions line"
  fi
  if grep -a -q -x -F -- "$want" <<<"$text"; then
    ok "$name-line" "$path contains: $want"
  else
    refuse "$name-line" "$path does not contain the exact line: $want"
  fi
}
approval_record_check approval-record "$APPROVAL_REF" "APPROVED-EXPERIMENT $MANIFEST sha256=$ACTUAL_SHA env=$ENVIRONMENT"

# Parse the flat manifest. Prints "key<TAB>value" lines; fails on malformed, unknown or
# duplicate keys.
KNOWN_KEYS="manifest_version experiment_id title owner approval approved_commit environment runner script script_sha256 script_args steps_file steps_file_sha256 dataset_type dataset_id dataset_sha256 dataset_version max_runtime_minutes max_cost_usd resource_limits results_use conditions_ref metrics_location"
PARSED=""
if PARSED="$(awk -v known=" $KNOWN_KEYS " '
  { sub(/\r$/, "") }
  /^[[:space:]]*(#|$)/ { next }
  {
    if (!match($0, /^[a-z_0-9]+:/)) { printf("line %d is not \"key: value\": %s\n", NR, $0) > "/dev/stderr"; bad = 1; next }
    k = substr($0, 1, RLENGTH - 1); v = substr($0, RLENGTH + 1)
    gsub(/^[[:space:]]+|[[:space:]]+$/, "", v)
    if (v ~ /^".*"$/) v = substr(v, 2, length(v) - 2)
    if (index(known, " " k " ") == 0) { printf("unknown key: %s\n", k) > "/dev/stderr"; bad = 1; next }
    if (k in seen) { printf("duplicate key: %s\n", k) > "/dev/stderr"; bad = 1; next }
    if (v ~ /[\001-\037]/) { printf("control character in value of %s\n", k) > "/dev/stderr"; bad = 1; next }
    seen[k] = 1; printf("%s\t%s\n", k, v)
  }
  END { exit bad }' "$MANIFEST")"; then
  ok manifest-syntax
else
  refuse manifest-syntax "malformed manifest (reasons above)"
fi

declare -A M=()
while IFS=$'\t' read -r k v; do
  [ -n "$k" ] && M["$k"]="$v"
done <<<"$PARSED"
field() { printf '%s' "${M[$1]:-}"; }
require_field() { # <key> <regex> <description>
  local v
  v="$(field "$1")"
  if [ -z "$v" ]; then
    refuse "field-$1" "missing"
  elif [[ "$v" =~ $2 ]]; then
    ok "field-$1" "$v"
  else
    refuse "field-$1" "'$v' is not $3"
  fi
}

require_field manifest_version '^1$' "1"
require_field experiment_id '^[a-z0-9][a-z0-9-]{2,62}$' "a lowercase id of 3-63 characters"
require_field title '.' "non-empty"
require_field owner '^experiment-engineer$' "experiment-engineer"
require_field approval '^human-approved$' "human-approved (draft manifests are refused)"
APPROVED_COMMIT="$(field approved_commit)"
if ! [[ "$APPROVED_COMMIT" =~ ^[0-9a-f]{40}$ ]]; then
  refuse field-approved_commit "missing or not a 40-character lowercase commit SHA"
elif ! git merge-base --is-ancestor "$APPROVED_COMMIT" HEAD 2>/dev/null; then
  refuse field-approved_commit "$APPROVED_COMMIT is not HEAD or an ancestor of HEAD (or this clone lacks it)"
else
  # Every path must be identical between approved_commit and HEAD except exactly the manifest
  # and the two gate files. A failing git diff (for example a shallow clone) is a refusal.
  if ! ALL_DRIFT="$(git diff --name-only --no-renames "$APPROVED_COMMIT" HEAD --)"; then
    refuse field-approved_commit "git diff $APPROVED_COMMIT HEAD failed; cannot prove the approved code is unchanged"
    printf '==> FAIL experiment refused: %s check(s) failed; nothing was run\n' "$REFUSALS" >&2
    exit 3
  fi
  ALLOWED=(-e "$MANIFEST" -e "$APPROVAL_REF")
  [ -z "$(field conditions_ref)" ] || ALLOWED+=(-e "$(field conditions_ref)")
  CODE_DRIFT="$(printf '%s\n' "$ALL_DRIFT" | grep -v -x -F "${ALLOWED[@]}" | grep -v '^$' || true)"
  if [ -z "$CODE_DRIFT" ]; then
    ok field-approved_commit "$APPROVED_COMMIT (only the manifest and gate files may differ up to HEAD $SHA)"
  else
    printf '%s\n' "$CODE_DRIFT" | sed 's/^/      /'
    refuse field-approved_commit "files listed above changed between $APPROVED_COMMIT and HEAD; the approval does not cover them"
  fi
fi
require_field environment "^$ENVIRONMENT\$" "the <env> argument ($ENVIRONMENT)"
require_field runner '^(local-script|bounded-pipeline)$' "local-script or bounded-pipeline"
DATASET_TYPE="$(field dataset_type)"
[ -n "$DATASET_TYPE" ] || DATASET_TYPE=manifest
DATASET_ID="$(field dataset_id)"
DATASET_SHA="$(field dataset_sha256)"
case "$DATASET_TYPE" in
  manifest)
    ok field-dataset_type "manifest"
    require_field dataset_id '^[A-Za-z0-9._-]{1,64}$' "a dataset ID"
    CR=$'\r'
    if [ -n "$DATASET_ID" ] && ! grep -q -x -F -e "  - id: $DATASET_ID" -e "  - id: $DATASET_ID$CR" datasets/dataset-manifest.yaml; then
      refuse field-dataset_id "'$DATASET_ID' is not an id in datasets/dataset-manifest.yaml"
    fi
    [ -z "$DATASET_SHA" ] || refuse field-dataset_sha256 "dataset_sha256 is allowed only with dataset_type: repo-file"
    ;;
  repo-file)
    ok field-dataset_type "repo-file"
    # Both the <env> argument and the manifest's environment field must be local.
    [ "$ENVIRONMENT" = "local" ] && [ "$(field environment)" = "local" ] || refuse field-dataset_type "dataset_type: repo-file is allowed only for local runs; the bounded pipeline accepts only datasets/dataset-manifest.yaml IDs"
    if [ -z "$DATASET_ID" ]; then
      refuse field-dataset_id "missing"
    elif ! [[ "$DATASET_ID" =~ ^[A-Za-z0-9._/-]{1,200}$ ]] || [[ "$DATASET_ID" == *//* ]] || ! in_tree "$DATASET_ID" modules experiments; then
      refuse field-dataset_id "'$DATASET_ID' must be a normalised repository-relative path of [A-Za-z0-9._/-] under modules/ or experiments/ (no '..', '//', backslash, ':', leading '/' or './')"
    elif [ ! -f "$DATASET_ID" ]; then
      refuse field-dataset_id "$DATASET_ID is not a file"
    else
      committed_file_check field-dataset_id "$DATASET_ID" "a repo-file dataset must be committed" || true
      if ! [[ "$DATASET_SHA" =~ ^[0-9a-f]{64}$ ]]; then
        refuse field-dataset_sha256 "missing or not 64 lowercase hex characters (required for dataset_type: repo-file)"
      else
        got_ds="$(sha256sum "$DATASET_ID" | cut -d' ' -f1)"
        if [ "$got_ds" = "$DATASET_SHA" ]; then
          ok field-dataset_sha256 "$DATASET_ID sha256 $got_ds"
        else
          refuse field-dataset_sha256 "$DATASET_ID has sha256 $got_ds, the manifest approves $DATASET_SHA"
        fi
      fi
    fi
    ;;
  *) refuse field-dataset_type "'$DATASET_TYPE' is not manifest or repo-file" ;;
esac
require_field dataset_version '^[A-Za-z0-9._:-]{1,64}$' "a version label"
require_field max_runtime_minutes '^([1-9][0-9]{0,2})$' "a whole number of minutes"
require_field max_cost_usd '^(0|[1-9][0-9]{0,5})(\.[0-9]{1,2})?$' "a number such as 0, 12 or 12.50"
require_field resource_limits '.' "non-empty"
require_field results_use '^(exploratory|reported)$' "exploratory or reported"
require_field metrics_location '^(s3://[a-z0-9][a-z0-9.-]{2,62}/[A-Za-z0-9._/{}-]*|[A-Za-z0-9._/{}-]+)$' "a repository path, {{RUN_DIR}}/... or an s3:// prefix"

RUNNER="$(field runner)"
MAX_MIN="$(field max_runtime_minutes)"
[[ "$MAX_MIN" =~ ^[0-9]+$ ]] || MAX_MIN=0
if [ "$MAX_MIN" -gt 720 ]; then refuse runtime-bound "max_runtime_minutes $MAX_MIN exceeds 720"; fi

# code_hash_check <field> <hash field> <path regex description> <trees...>
code_hash_check() {
  local f="$1" hf="$2" desc="$3" path want got
  shift 3
  path="$(field "$f")"
  want="$(field "$hf")"
  if [ -z "$path" ]; then
    refuse "field-$f" "missing (required for $RUNNER)"
    return 0
  fi
  if ! in_tree "$path" "$@" || [[ "$path" != $desc ]]; then
    refuse "field-$f" "'$path' must be a $desc file under $*"
    return 0
  fi
  [ -f "$path" ] || {
    refuse "field-$f" "$path is not a file"
    return 0
  }
  # Both checks always report, so one refusal does not hide the other.
  committed_file_check "field-$f" "$path" "the approved code must be committed" || true
  if ! [[ "$want" =~ ^[0-9a-f]{64}$ ]]; then
    refuse "field-$hf" "missing or not 64 lowercase hex characters"
    return 0
  fi
  got="$(sha256sum "$path" | cut -d' ' -f1)"
  if [ "$got" = "$want" ]; then
    ok "field-$hf" "$path sha256 $got"
  else
    refuse "field-$hf" "$path has sha256 $got, the manifest approves $want"
  fi
}

case "$ENVIRONMENT:$RUNNER" in
  local:local-script)
    [[ "$(field max_cost_usd)" =~ ^0(\.0{1,2})?$ ]] || refuse local-cost "a local run must declare max_cost_usd: 0"
    code_hash_check script script_sha256 '*.sh' experiments load-tests
    [ -z "$(field steps_file)$(field steps_file_sha256)" ] || refuse field-steps_file "steps_file and steps_file_sha256 are not allowed for local-script"
    # read -a splits on whitespace without pathname expansion.
    read -r -a SCRIPT_TOKENS <<<"$(field script_args)"
    for tok in ${SCRIPT_TOKENS[@]+"${SCRIPT_TOKENS[@]}"}; do
      [[ "$tok" =~ ^[A-Za-z0-9._/=:,@+{}-]+$ ]] || refuse field-script_args "token '$tok' has characters outside [A-Za-z0-9._/=:,@+-] and the placeholders"
    done
    ;;
  dev:bounded-pipeline)
    code_hash_check steps_file steps_file_sha256 '*.json' experiments
    [ -z "$(field script)$(field script_args)$(field script_sha256)" ] || refuse field-script "script, script_sha256 and script_args are not allowed for bounded-pipeline"
    ;;
  *) refuse runner-environment "runner '$RUNNER' is not allowed in environment '$ENVIRONMENT' (local -> local-script, dev -> bounded-pipeline)" ;;
esac

# Tree state, for EVERY run: no tracked modification, no untracked file in the experiment trees.
TRACKED_MODS="$(git status --porcelain --untracked-files=no)"
UNTRACKED_EXP="$(git status --porcelain --untracked-files=all -- experiments load-tests | grep '^??' || true)"
if [ -n "$TRACKED_MODS$UNTRACKED_EXP" ]; then
  printf '%s\n' "$TRACKED_MODS" "$UNTRACKED_EXP" | grep -v '^$' | sed 's/^/      /'
  refuse tree-approved-code "tracked modifications or untracked files under experiments/ or load-tests/ (listed above) would run unapproved code"
else
  ok tree-approved-code "no tracked modification, no untracked file under experiments/ or load-tests/"
fi

if [ "$(field results_use)" = "reported" ]; then
  CREF="$(field conditions_ref)"
  if [ -n "$CREF" ]; then
    approval_record_check phase11-conditions "$CREF" "CONDITIONS-CLEARED $MANIFEST sha256=$ACTUAL_SHA"
  else
    refuse phase11-conditions "results_use: reported needs conditions_ref, the human gate file recording the decision on the Phase 11 conditions"
  fi
  if $TREE_DIRTY; then
    printf '%s\n' "$TREE_STATUS" | sed 's/^/      /'
    refuse tree-clean "results_use: reported refuses any uncommitted or untracked file (listed above)"
  else
    ok tree-clean
  fi
fi

if [ "$REFUSALS" -gt 0 ]; then
  printf '==> FAIL experiment refused: %s check(s) failed; nothing was run\n' "$REFUSALS" >&2
  exit 3
fi
sc_check approval PASS "manifest $MANIFEST sha256 $ACTUAL_SHA approved in $APPROVAL_REF at commit $SHA"

# --- run ----------------------------------------------------------------------------------------
EXP_ID="$(field experiment_id)"
STAMP="$(sc_utc_stamp)"
RUN_ID="$EXP_ID-$STAMP-${SHA:0:12}"
RUN_DIR="$RECORD_PARENT/$EXP_ID/$RUN_ID"
METRICS="$(field metrics_location)"
METRICS="${METRICS//\{\{RUN_DIR\}\}/$RUN_DIR}"

REGION="none (local run)"
[ "$ENVIRONMENT" = "local" ] || REGION="UNKNOWN (not found in the pipeline run record)"
DATASET_SHA_JSON=""
[ -z "$DATASET_SHA" ] || DATASET_SHA_JSON=$'\n'"  \"datasetSha256\": \"$DATASET_SHA\","
STARTED="$(date -u +%Y-%m-%dT%H:%M:%SZ)"

# render_record <exit status JSON value> <status> <ended UTC>: prints the run record JSON on
# stdout. The ONLY renderer: a real run writes its output to run-record.json, and --dry-run
# prints it (exitStatus null, status DRY-RUN), so the self-test checks the real-run code path.
render_record() {
  cat <<EOF
{
  "recordType": "scholarchain-experiment-run",
  "experimentId": $(json_str "$EXP_ID"),
  "runId": $(json_str "$RUN_ID"),
  "commit": "$SHA",
  "approvedCommit": "$APPROVED_COMMIT",
  "treeDirty": $TREE_DIRTY,
  "treeStatus": $(json_str "$TREE_STATUS"),
  "environment": "$ENVIRONMENT",
  "region": $(json_str "$REGION"),
  "runner": "$RUNNER",
  "manifest": $(json_str "$MANIFEST"),
  "manifestSha256": "$ACTUAL_SHA",
  "approvalRef": $(json_str "$APPROVAL_REF"),
  "codeFile": $(json_str "$(field script)$(field steps_file)"),
  "codeFileSha256": $(json_str "$(field script_sha256)$(field steps_file_sha256)"),
  "datasetType": $(json_str "$DATASET_TYPE"),
  "datasetId": $(json_str "$(field dataset_id)"),${DATASET_SHA_JSON}
  "datasetVersion": $(json_str "$(field dataset_version)"),
  "resourceLimits": {
    "maxRuntimeMinutes": $MAX_MIN,
    "maxCostUsd": $(field max_cost_usd),
    "maxCostEnforced": false,
    "description": $(json_str "$(field resource_limits)")
  },
  "resultsUse": "$(field results_use)",
  "conditionsRef": $(json_str "$(field conditions_ref)"),
  "startedAtUtc": "$STARTED",
  "endedAtUtc": "$3",
  "exitStatus": $1,
  "status": "$2",
  "metricsLocation": $(json_str "$METRICS"),
  "outputs": { "runDir": $(json_str "$RUN_DIR"), "log": "run.log", "pipelineRecords": "pipeline/" },
  "reminders": [
    "Phase 11 gate condition 1: semantic (description) claims are not shown to users in a live deployment until R-1, RR2-F1 and RR2-F2 are fixed",
    "Phase 11 gate condition 6: fake-backed results stay labelled UNVERIFIED against the real services"
  ]
}
EOF
}

if $DRY_RUN; then
  sc_step "dry-run (nothing is executed or written)"
  sc_info "run id $RUN_ID; run directory $RUN_DIR; tree dirty: $TREE_DIRTY"
  sc_info "dataset: type $DATASET_TYPE, id $DATASET_ID${DATASET_SHA:+, sha256 $DATASET_SHA}"
  if [ "$RUNNER" = "local-script" ]; then
    sc_info "would run: timeout --kill-after=30s ${MAX_MIN}m bash $(field script) $(field script_args)"
  else
    sc_info "would run: scripts/reproduce/run-bounded-pipeline.sh dev --steps-file $(field steps_file) --dataset-id $(field dataset_id) --dataset-version $(field dataset_version) --approved-cost-ref $APPROVAL_REF --timeout-minutes $MAX_MIN"
  fi
  # The record goes to stdout only; a dry run writes no file.
  printf '==> DRY-RUN RECORD BEGIN\n'
  render_record null DRY-RUN "$STARTED"
  printf '==> DRY-RUN RECORD END\n'
  printf '==> RESULT DRY-RUN every approval check passed; nothing was run\n'
  exit 0
fi

[ ! -e "$RUN_DIR" ] || sc_die "$RUN_DIR already exists"
mkdir -p "$RUN_DIR"
cp -- "$MANIFEST" "$RUN_DIR/manifest.txt"
STARTED="$(date -u +%Y-%m-%dT%H:%M:%SZ)"
RUN_RC=""

write_record() {
  local rc="${RUN_RC:-$1}" ended status
  ended="$(date -u +%Y-%m-%dT%H:%M:%SZ)"
  case "$rc" in
    0) status=SUCCEEDED ;;
    124) status=TIMED_OUT ;;
    137) status=KILLED ;;
    *) status=FAILED ;;
  esac
  render_record "$rc" "$status" "$ended" >"$RUN_DIR/run-record.json"
  printf '==> RECORD %s/run-record.json status=%s exit=%s\n' "$RUN_DIR" "$status" "$rc"
}
trap 'rc=$?; write_record "$rc"' EXIT

sc_step "run $RUN_ID"
export SCHOLARCHAIN_RUN_ID="$RUN_ID" SCHOLARCHAIN_RUN_DIR="$RUN_DIR" SCHOLARCHAIN_CODE_VERSION="$SHA"
# `if` keeps a nonzero experiment status out of set -e and the ERR trap; with pipefail, $? in
# the else branch is the experiment's status (tee succeeds).
if [ "$RUNNER" = "local-script" ]; then
  ARGS=()
  read -r -a SCRIPT_TOKENS <<<"$(field script_args)"
  for tok in ${SCRIPT_TOKENS[@]+"${SCRIPT_TOKENS[@]}"}; do
    tok="${tok//\{\{RUN_ID\}\}/$RUN_ID}"
    tok="${tok//\{\{RUN_DIR\}\}/$RUN_DIR}"
    tok="${tok//\{\{CODE_VERSION\}\}/$SHA}"
    ARGS+=("$tok")
  done
  # env -i empties the environment; only the allowlist below reaches the experiment.
  KEEP=()
  for v in PATH HOME JAVA_HOME TMP TEMP TMPDIR LANG SYSTEMROOT; do
    [ -z "${!v+x}" ] || KEEP+=("$v=${!v}")
  done
  if env -i "${KEEP[@]}" \
    SCHOLARCHAIN_RUN_ID="$RUN_ID" SCHOLARCHAIN_RUN_DIR="$RUN_DIR" SCHOLARCHAIN_CODE_VERSION="$SHA" \
    AWS_EC2_METADATA_DISABLED=true AWS_CONFIG_FILE=/dev/null AWS_SHARED_CREDENTIALS_FILE=/dev/null \
    timeout --kill-after=30s "${MAX_MIN}m" bash "$(field script)" ${ARGS[@]+"${ARGS[@]}"} 2>&1 | tee "$RUN_DIR/run.log"; then
    RUN_RC=0
  else
    RUN_RC=$?
  fi
else
  mkdir -p "$RUN_DIR/pipeline"
  # The pipeline script bounds its own wait with --timeout-minutes; the outer timeout is a
  # backstop 10 minutes later (stopping this script never stops the cloud execution, whose
  # budget the state machine enforces).
  if SCHOLARCHAIN_RUN_RECORD_DIR="$RUN_DIR/pipeline" timeout --kill-after=30s "$((MAX_MIN + 10))m" \
    bash scripts/reproduce/run-bounded-pipeline.sh dev \
    --steps-file "$(field steps_file)" \
    --dataset-id "$(field dataset_id)" \
    --dataset-version "$(field dataset_version)" \
    --approved-cost-ref "$APPROVAL_REF" \
    --timeout-minutes "$MAX_MIN" 2>&1 | tee "$RUN_DIR/run.log"; then
    RUN_RC=0
  else
    RUN_RC=$?
  fi
  found_region="$(grep -h -o -E 'arn:aws[a-z-]*:states:[a-z0-9-]+:' "$RUN_DIR"/pipeline/*.json 2>/dev/null | head -n 1 | cut -d: -f4 || true)"
  [ -z "$found_region" ] || REGION="$found_region"
fi

if [ "$RUN_RC" -ne 0 ]; then
  sc_die "experiment $RUN_ID exited with status $RUN_RC (log $RUN_DIR/run.log)"
fi
printf '==> RESULT experiment %s finished; record %s/run-record.json\n' "$RUN_ID" "$RUN_DIR"
