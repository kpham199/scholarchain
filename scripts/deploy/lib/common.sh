# shellcheck shell=bash
# scripts/deploy/lib/common.sh: shared helpers for scripts/deploy, scripts/smoke,
# scripts/reproduce and scripts/cleanup. Sourced by the calling script (after it cd's to the
# repository root), never executed directly. Nothing here changes infrastructure.
#
# WHO RUNS IT: nobody directly; it is part of whichever script sources it.
# APPLY / DESTROY: terraform apply and terraform destroy are run ONLY by the human, in their own
#   terminal, outside agent sessions. No helper here runs, wraps or prints them.
#
# Conventions:
#   - Every script takes the environment as its first argument and refuses unapproved ones.
#   - Greppable markers: "==> STEP", "==> CHECK <name> PASS|FAIL|SKIP", "==> FAIL", "==> RESULT".
#   - Every failure path prints "==> FAIL": sc_die for detected failures, and an ERR trap
#     (with errtrace) for any unchecked command that fails, including a failing command
#     substitution in an assignment.
#   - No interactive prompts (terraform -input=false, AWS_PAGER empty). No secrets are read or
#     printed: AWS credentials come from the operator's own environment.
#
# Human-local files (OUTSIDE the repository working tree, never committed):
#   SCHOLARCHAIN_BACKEND_CONFIG  absolute path to <env>.backend.hcl (S3 backend settings: state
#                                bucket, key, region). Template:
#                                infra/terraform/environments/dev.backend.hcl.example
#   SCHOLARCHAIN_LOCAL_TFVARS    absolute path to <env>.local.tfvars (account ID, required values
#                                that must not be committed, alert emails, operator principal
#                                ARNs). Template: infra/terraform/environments/dev.local.tfvars.example
#   Both are required by every script that runs terraform init; the file names must start with
#   the environment name ("dev.backend.hcl", "dev.local.tfvars"), and a path inside the
#   repository is refused. Every plan (plan.sh, deploy.sh plan, rollback.sh plan, cleanup.sh)
#   passes the SAME local tfvars file, so later plans keep alert subscriptions and budget
#   notifications that an earlier apply created. Keeping them outside the repository means
#   neither .gitignore nor the clean-tree check is involved.
#   TF_VAR_*, TF_CLI_ARGS* and TF_WORKSPACE must be unset: values reach Terraform only through
#   the committed environments/<env>.tfvars, the local tfvars file and the script's own flags,
#   and only the default workspace is used.
#
# Operator credentials (roles defined in infra/terraform/modules/identity/operators.tf):
#   plan-verify role       plan.sh, deploy.sh plan|verify, rollback.sh, smoke-test.sh
#   deployment role        deploy.sh build-push|publish-jobs
#   pipeline-operator role run-bounded-pipeline.sh
#   human's own admin      cleanup.sh (human-only)
# Every role reads the Terraform state object (for `terraform output`); only plan-verify may
# write the S3 lock file, and none may write the state.

# Approved environments for AWS execution (docs/agents.md section 7). 'local' has no AWS
# resources, so these scripts do not accept it.
SC_APPROVED_ENVS="dev"
SC_TF_DIR="infra/terraform"
# Must equal var.project (infra/terraform/variables.tf); checked against the `project` and
# `name_prefix` outputs before any listing or plan, so a state from another project is refused.
SC_EXPECTED_PROJECT="scholarchain"
# Key lists checked by sc_local_tfvars:
#   SC_LOCAL_ONLY_KEYS     refused in the committed environments/<env>.tfvars (they embed the
#                          account ID); never required by themselves.
#   SC_LOCAL_REQUIRED_KEYS required in the local tfvars for every plan.
#   SC_DEPLOY_KEYS         required in the local tfvars only for a plan that deploys (image_tag
#                          set: `sc_local_tfvars <env> deploy`). With image_tag null no task
#                          definition exists and Terraform does not need them, so cleanup.sh and
#                          a plan without an image tag work without the secrets.
#   SC_DEPLOY_EITHER_KEYS  required only for a plan that deploys, in EITHER file (not
#                          account-specific): services_graph_run_id, which must be run:<64 hex>
#                          or run-<64 hex> (the Terraform validation's pattern).
#   SC_REQUIRED_KEYS       required (no default) in either file; preferably committed, since
#                          they are not account-specific and help reproduction.
#                          ingress_allowed_cidr is committed as null in dev.tfvars while ingress
#                          is off; a personal /32 may be set in the local file instead.
SC_LOCAL_ONLY_KEYS="allowed_account_ids voyage_api_key_secret_arn anthropic_api_key_secret_arn api_token_secret_arn"
SC_LOCAL_REQUIRED_KEYS="allowed_account_ids"
SC_DEPLOY_KEYS="voyage_api_key_secret_arn anthropic_api_key_secret_arn api_token_secret_arn"
SC_DEPLOY_EITHER_KEYS="services_graph_run_id"
SC_REQUIRED_KEYS="neptune_engine_version neptune_parameter_group_family embedding_dimensions vector_distance_metric ingress_allowed_cidr"

export AWS_PAGER=""

sc_step() { printf '==> STEP %s\n' "$*"; }
sc_info() { printf '    %s\n' "$*"; }
sc_check() { printf '==> CHECK %s %s %s\n' "$1" "$2" "${3:-}"; }
sc_die() {
  printf '==> FAIL %s\n' "$*" >&2
  exit 1
}

# Any command that fails outside an if / && / || context ends the script (set -e in the
# caller); this trap makes sure that path is marked "==> FAIL" with the command as evidence.
# It reports only in the main shell: a failure inside a command substitution surfaces there
# as the failing assignment, and a handled failure (`x="$(cmd)" || ...`) is not reported.
sc_on_err() {
  [ "${BASH_SUBSHELL:-0}" -eq 0 ] || return 0
  printf '==> FAIL %s line %s: exit status %s from: %s\n' "${0##*/}" "$2" "$1" "$3" >&2
}
set -o errtrace
trap 'sc_on_err "$?" "$LINENO" "$BASH_COMMAND"' ERR

# sc_need_arg <flag> <number of remaining arguments> <next argument>
# Use before `shift 2`: a flag without a value fails loudly instead of silently.
sc_need_arg() {
  if [ "$2" -lt 2 ] || [ -z "$3" ] || [[ "$3" == --* ]]; then
    sc_die "$1 needs a value"
  fi
}

sc_require_cmd() {
  local c
  for c in "$@"; do
    command -v "$c" >/dev/null 2>&1 || sc_die "required command not found on PATH: $c"
  done
}

sc_require_env() {
  local env="${1:-}"
  [ -n "$env" ] || sc_die "the environment argument is required (approved: $SC_APPROVED_ENVS)"
  case " $SC_APPROVED_ENVS " in
    *" $env "*) ;;
    *) sc_die "environment '$env' is not approved for AWS execution (approved: $SC_APPROVED_ENVS)" ;;
  esac
}

# Human-only scripts call this first. Claude Code sets CLAUDECODE=1 in the shells it starts, so
# this refuses to run inside an agent session. HEURISTIC, not a security boundary: anyone can
# unset the variable. The real controls are the human-only status in the script header and the
# repository guard.
sc_require_human_terminal() {
  if [ "${CLAUDECODE:-}" = "1" ]; then
    sc_die "this script is human-only and refuses to run inside a Claude Code session (CLAUDECODE=1); the human runs it in their own terminal"
  fi
}

# Refuse a dirty tree (tracked changes or untracked, non-ignored files). Optional pathspecs
# narrow the check.
sc_require_clean_tree() {
  local dirty
  dirty="$(git status --porcelain --untracked-files=normal -- "$@")"
  if [ -n "$dirty" ]; then
    printf '%s\n' "$dirty" >&2
    case "$dirty" in
      *".terraform.lock.hcl"*)
        printf '    note: infra/terraform/.terraform.lock.hcl changed. terraform init adds the checksum of\n' >&2
        printf '    the current platform when the committed lock file lacks it. The human records every\n' >&2
        printf '    operator platform once and commits the result:\n' >&2
        printf '      terraform -chdir=infra/terraform providers lock -platform=windows_amd64 -platform=linux_amd64 -platform=darwin_amd64 -platform=darwin_arm64\n' >&2
        ;;
    esac
    sc_die "working tree is not clean (listed above); commit or revert before continuing"
  fi
}

sc_git_sha() { git rev-parse --verify 'HEAD^{commit}'; }

sc_require_sha() {
  [[ "${1:-}" =~ ^[0-9a-f]{40}$ ]] || sc_die "'${1:-}' is not a full 40-character lowercase Git commit SHA"
}

# Path as the native terraform binary expects it (Git Bash on Windows: C:/...; elsewhere as is).
sc_native_path() {
  if command -v cygpath >/dev/null 2>&1; then cygpath -m "$1"; else printf '%s' "$1"; fi
}

# sc_human_local_file <env var name> <required basename> <template path in the repo>
# Prints the absolute path of a human-local file named by the environment variable. Refuses an
# unset variable, a missing file, a wrong file name and any path inside the repository.
sc_human_local_file() {
  local var="$1" want="$2" template="$3" path dir abs root
  path="${!var:-}"
  [ -n "$path" ] || sc_die "$var is not set. The human keeps $want OUTSIDE the repository (template: $template) and exports $var=<absolute path to it>"
  [ -f "$path" ] || sc_die "$var=$path does not exist"
  [ "$(basename "$path")" = "$want" ] || sc_die "$var must name a file called $want (got $(basename "$path")), so a file of another environment is never used"
  dir="$(cd "$(dirname "$path")" && pwd -P)" || sc_die "cannot resolve the directory of $var"
  abs="$dir/$(basename "$path")"
  root="$(git rev-parse --show-toplevel)"
  root="$(cd "$root" && pwd -P)"
  case "$abs/" in
    "$root"/*) sc_die "$var=$abs is inside the repository working tree; keep human-local files outside it ($root)" ;;
  esac
  printf '%s' "$abs"
}

sc_backend_file() {
  sc_human_local_file SCHOLARCHAIN_BACKEND_CONFIG "$1.backend.hcl" "$SC_TF_DIR/environments/dev.backend.hcl.example"
}

sc_tfvars_has() { grep -Eq "^[[:space:]]*$2[[:space:]]*=" "$1"; } # <file> <key>
# <file> <key>: the key is set (uncommented) to a quoted graph run ID, run:<64 hex> or
# run-<64 hex>; null, empty or a placeholder does not count. CR-tolerant.
sc_tfvars_graph_run() {
  tr -d '\r' <"$1" | grep -Eq "^[[:space:]]*$2[[:space:]]*=[[:space:]]*\"run[:-][0-9a-f]{64}\"[[:space:]]*(#.*)?$"
}
# <file> <key>: the key is set (uncommented) to a quoted FULL Secrets Manager secret ARN with the
# 6-character suffix; null, empty, a placeholder or a partial ARN does not count. CR-tolerant.
sc_tfvars_secret_arn() {
  tr -d '\r' <"$1" | grep -Eq "^[[:space:]]*$2[[:space:]]*=[[:space:]]*\"arn:aws[a-z-]*:secretsmanager:[a-z0-9-]+:[0-9]{12}:secret:[A-Za-z0-9/_+=.@-]+-[A-Za-z0-9]{6}\"[[:space:]]*(#.*)?$"
}

# The human-local tfvars file for the environment. Fails loudly if a required key is missing
# (from both files where either is allowed), if a local-only key is committed, or if a template
# placeholder ("<...>") was left in. The file content is never printed (it holds the account ID
# and personal email addresses, though no secrets; the secret ARNs are references, not values).
# Usage: sc_local_tfvars <env> [deploy]. With "deploy" (a plan that sets image_tag) the
# SC_DEPLOY_KEYS (the container secret ARNs, local file) and SC_DEPLOY_EITHER_KEYS (the served
# graph run, either file) are required too.
sc_local_tfvars() {
  local f k committed="$SC_TF_DIR/environments/$1.tfvars" missing="" mode="${2:-}"
  case "$mode" in "" | deploy) ;; *) sc_die "sc_local_tfvars: unknown mode '$mode' (expected nothing or 'deploy')" ;; esac
  f="$(sc_human_local_file SCHOLARCHAIN_LOCAL_TFVARS "$1.local.tfvars" "$SC_TF_DIR/environments/dev.local.tfvars.example")" || exit 1
  [ -f "$committed" ] || sc_die "missing $committed"
  for k in $SC_LOCAL_ONLY_KEYS; do
    ! sc_tfvars_has "$committed" "$k" || sc_die "$k is set in the committed $committed; it belongs only in SCHOLARCHAIN_LOCAL_TFVARS"
  done
  for k in $SC_LOCAL_REQUIRED_KEYS; do
    sc_tfvars_has "$f" "$k" || missing="$missing $k"
  done
  if [ "$mode" = deploy ]; then
    # Presence is not enough: each must be an uncommented, non-null, non-placeholder FULL
    # Secrets Manager ARN (the same pattern the Terraform variables validate).
    for k in $SC_DEPLOY_KEYS; do
      sc_tfvars_secret_arn "$f" "$k" || missing="$missing $k"
    done
    for k in $SC_DEPLOY_EITHER_KEYS; do
      sc_tfvars_graph_run "$f" "$k" || sc_tfvars_graph_run "$committed" "$k" || missing="$missing $k"
    done
  fi
  for k in $SC_REQUIRED_KEYS; do
    sc_tfvars_has "$f" "$k" || sc_tfvars_has "$committed" "$k" || missing="$missing $k"
  done
  [ -z "$missing" ] || sc_die "required key(s) not set or not valid:$missing (allowed_account_ids and, for a plan that deploys, the *_secret_arn keys as full Secrets Manager ARNs, only in SCHOLARCHAIN_LOCAL_TFVARS=$f; the others there or in $committed)"
  if grep -Eq '^[^#]*<[^<>]+>' "$f"; then
    sc_die "SCHOLARCHAIN_LOCAL_TFVARS ($f) still contains a template placeholder <...>; replace every one with a real value"
  fi
  printf '%s' "$f"
}

# Refuse ambient Terraform settings that would change what is planned or which state is used.
sc_tf_env_guard() {
  local v bad=""
  [ -z "${TF_WORKSPACE:-}" ] || bad="$bad TF_WORKSPACE"
  while IFS= read -r v; do
    case "$v" in TF_VAR_* | TF_CLI_ARGS*) bad="$bad $v" ;; esac
  done < <(compgen -e)
  [ -z "$bad" ] || sc_die "unset these environment variables first:$bad (values reach Terraform only through environments/<env>.tfvars, SCHOLARCHAIN_LOCAL_TFVARS and the script's own flags; only the default workspace is used)"
}

# Initialise the S3 backend for the environment (idempotent, non-interactive) and pin the
# default workspace.
sc_tf_init() {
  local backend ws
  sc_tf_env_guard
  backend="$(sc_backend_file "$1")" || exit 1
  terraform -chdir="$SC_TF_DIR" init -input=false -reconfigure -backend-config="$(sc_native_path "$backend")" >&2 ||
    sc_die "terraform init failed for environment $1 (output above)"
  ws="$(terraform -chdir="$SC_TF_DIR" workspace show)" || sc_die "terraform workspace show failed"
  [ "$ws" = "default" ] || sc_die "terraform workspace is '$ws'; these scripts use only the default workspace"
}

# The outputs must belong to this project and environment (call after sc_read_outputs, only
# when the state has outputs).
sc_require_project() {
  local project prefix
  project="$(jq -r '.project.value // empty' <<<"$SC_OUTPUTS")"
  prefix="$(jq -r '.name_prefix.value // empty' <<<"$SC_OUTPUTS")"
  [ "$project" = "$SC_EXPECTED_PROJECT" ] ||
    sc_die "Terraform state reports project '${project:-<none>}', expected '$SC_EXPECTED_PROJECT'"
  [ "$prefix" = "$SC_EXPECTED_PROJECT-$1" ] ||
    sc_die "Terraform state reports name_prefix '${prefix:-<none>}', expected '$SC_EXPECTED_PROJECT-$1'"
}

# Read all Terraform outputs into SC_OUTPUTS. A failing `terraform output` (backend access,
# credentials, corrupt state) ends the script with its stderr as evidence; it is never treated
# as "nothing deployed". An empty state yields SC_OUTPUTS='{}'.
sc_read_outputs() {
  SC_OUTPUTS="$(terraform -chdir="$SC_TF_DIR" output -json)" ||
    sc_die "terraform output -json failed (evidence above); refusing to guess the deployed state"
  [ -n "$SC_OUTPUTS" ] || SC_OUTPUTS='{}'
}

# Initialise, read the outputs and check they belong to the environment (something deployed).
sc_load_outputs() {
  sc_tf_init "$1"
  sc_read_outputs
  local env
  env="$(jq -r '.environment.value // empty' <<<"$SC_OUTPUTS")"
  [ "$env" = "$1" ] || sc_die "Terraform state reports environment '${env:-<none>}', expected '$1' (nothing deployed yet?)"
  sc_require_project "$1"
  AWS_REGION="$(jq -r '.aws_region.value' <<<"$SC_OUTPUTS")"
  export AWS_REGION
}

# sc_out <jq filter over the output values object>; fails if the result is null or missing.
sc_out() { jq -er "$1" <<<"$SC_OUTPUTS" || sc_die "Terraform output '$1' is missing or null"; }

sc_caller_account() {
  aws sts get-caller-identity --query Account --output text ||
    sc_die "aws sts get-caller-identity failed (credentials?)"
}

# The caller identity must be the account recorded in state.
sc_require_account() {
  local want got
  want="$(sc_out '.account_id.value')"
  got="$(sc_caller_account)"
  [ "$got" = "$want" ] || sc_die "AWS credentials are for account $got, but the environment lives in $want"
}

sc_utc_stamp() { date -u +%Y%m%dT%H%M%SZ; }
