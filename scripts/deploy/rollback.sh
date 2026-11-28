#!/usr/bin/env bash
# scripts/deploy/rollback.sh: roll the runtime back to a known-good commit.
#
# Rollback model:
#   - Automatic: the ECS service (query-api, the only one) has the deployment circuit breaker
#     with rollback enabled, so a deployment whose task fails to become healthy reverts by
#     itself to the last COMPLETED task definition. No script is involved. "Healthy" means the
#     container liveness check (GET /healthz) and, only when ingress is on, the load balancer
#     readiness check (GET /readyz, exact 200). The production adapters exist in code, but
#     /readyz has not yet run on dev. If it answers 503 for a cause outside the image (for
#     example the graph store or a secret), every revision fails that check: an automatic
#     rollback then lands on an older revision that is equally not ready, and a rollback
#     through this script cannot make it pass either. Fix the cause, or turn ingress off.
#   - Single replica: deployments stop the old task before starting the new one (minimum
#     healthy 0 %, maximum 100 %), so a rollback, like any deployment, has a short outage and
#     drops the in-memory async jobs and idempotency records of the stopped task.
#   - Intentional (this script): run images that already exist for an earlier commit. Images
#     are immutable and tagged by Git SHA, so nothing is rebuilt. The script verifies the
#     target and produces a Terraform plan with image_tag=<target>, then stops. The human
#     reviews that plan file and runs the apply; then the operator runs the verify step.
#   - Infrastructure rollback (Terraform code) is a git revert of the change followed by the
#     normal plan.sh flow. Data is never rolled back by this script.
#
# WHO RUNS IT: agent-runnable (deploy-engineer, or incident-responder through /rollback, after
#   recorded human approval) and the human. Credentials: the plan-verify role.
# APPLY / DESTROY: never here. terraform apply and terraform destroy are run ONLY by the human,
#   in their own terminal, outside agent sessions. Between `plan` and `verify` the human runs:
#       terraform -chdir=infra/terraform apply plans/<file named by plan.sh>.tfplan
#
# Usage:
#   scripts/deploy/rollback.sh <env> plan   --to <40-hex sha>
#   scripts/deploy/rollback.sh <env> verify --to <40-hex sha>
#
# Human-local inputs (OUTSIDE the repository; see scripts/deploy/lib/common.sh):
#   SCHOLARCHAIN_BACKEND_CONFIG  both subcommands
#   SCHOLARCHAIN_LOCAL_TFVARS    plan (forwarded to plan.sh through the environment, so the
#                                rollback plan keeps alert emails and account-specific values)
#
# Requires: git, jq, aws, terraform.
set -euo pipefail

REPO_ROOT="$(git rev-parse --show-toplevel)"
cd "$REPO_ROOT"
source scripts/deploy/lib/common.sh

ENVIRONMENT="${1:-}"
sc_require_env "$ENVIRONMENT"
[ $# -ge 2 ] || sc_die "missing subcommand: plan | verify"
COMMAND="$2"
shift 2

TARGET=""
while [ $# -gt 0 ]; do
  case "$1" in
    --to)
      sc_need_arg "$1" "$#" "${2:-}"
      TARGET="$2"
      shift 2
      ;;
    *) sc_die "unknown argument: $1" ;;
  esac
done
sc_require_sha "$TARGET"
sc_require_cmd git jq aws terraform

case "$COMMAND" in
  plan)
    sc_step "preflight rollback-plan target=$TARGET"
    git cat-file -e "$TARGET^{commit}" 2>/dev/null || sc_die "commit $TARGET is not in this repository"
    git merge-base --is-ancestor "$TARGET" HEAD || sc_die "commit $TARGET is not an ancestor of HEAD; refusing to roll 'back' to it"
    sc_local_tfvars "$ENVIRONMENT" >/dev/null || exit 1
    sc_load_outputs "$ENVIRONMENT"
    sc_require_account
    CURRENT="$(jq -r '.image_tag.value // "null"' <<<"$SC_OUTPUTS")"
    sc_info "current image_tag in state: $CURRENT"
    sc_info "rollback target:             $TARGET ($(git log -1 --format='%cI %s' "$TARGET"))"
    [ "$CURRENT" != "$TARGET" ] || sc_die "the environment already runs $TARGET"
    while IFS= read -r url; do
      if aws ecr describe-images --repository-name "${url#*/}" --image-ids "imageTag=$TARGET" >/dev/null 2>&1; then
        sc_check "image-present" PASS "$url:$TARGET"
      else
        sc_die "image $url:$TARGET does not exist (expired by the ECR lifecycle policy, or never built)"
      fi
    done < <(sc_out '.ecr_repository_urls.value[]')
    bash scripts/deploy/plan.sh "$ENVIRONMENT" --image-tag "$TARGET"
    ;;
  verify)
    bash scripts/deploy/deploy.sh "$ENVIRONMENT" verify --sha "$TARGET"
    ;;
  *) sc_die "unknown subcommand '$COMMAND' (plan | verify)" ;;
esac
