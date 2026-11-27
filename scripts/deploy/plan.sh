#!/usr/bin/env bash
# scripts/deploy/plan.sh: produce a Terraform plan file for human review. It never changes
# infrastructure.
#
# WHO RUNS IT: agent-runnable (deploy-engineer, directly or through deploy.sh plan and
#   rollback.sh plan) and the human. Credentials: the plan-verify role.
# APPLY / DESTROY: never here. terraform apply and terraform destroy are run ONLY by the human,
#   in their own terminal, outside agent sessions. After reviewing the plan file this script
#   names in its "==> PLAN FILE" line, the human runs:
#       terraform -chdir=infra/terraform apply plans/<that file>.tfplan
#   A plan with DESTRUCTIVE (delete or replace) or SAFETY-REDUCING lines needs explicit human
#   sign-off.
#
# Usage:
#   scripts/deploy/plan.sh <env> [--image-tag <40-hex sha>]
#
# Human-local inputs (both OUTSIDE the repository; see scripts/deploy/lib/common.sh):
#   SCHOLARCHAIN_BACKEND_CONFIG  <env>.backend.hcl (template environments/dev.backend.hcl.example)
#   SCHOLARCHAIN_LOCAL_TFVARS    <env>.local.tfvars (template environments/dev.local.tfvars.example):
#                                account ID, required account-specific values, alert emails,
#                                operator principals. Passed to EVERY plan after
#                                environments/<env>.tfvars, so it wins on overlapping keys.
#   There is no other way to pass values: no --var-file and no -var flags (TF_VAR_* and
#   TF_CLI_ARGS* are refused), so every plan for an environment sees the same values.
#
# What it does:
#   1. refuses an unapproved environment and uncommitted changes under infra/terraform
#   2. terraform fmt -check, init (S3 backend from SCHOLARCHAIN_BACKEND_CONFIG, default
#      workspace only), validate
#   3. account check: prints the caller account; if a state exists, the caller must be its
#      account. (The provider also refuses any account outside the REQUIRED variable
#      allowed_account_ids, so the plan fails while that variable is unset.)
#   4. reads the deployed image_tag; a failing `terraform output` stops the script (it is never
#      taken to mean "nothing deployed", which would plan the removal of every service)
#   5. terraform plan -out=infra/terraform/plans/<env>-<sha12>-<utc>.tfplan
#   6. prints the FULL plan (terraform show), then a summary: counts, every delete or replace
#      (DESTRUCTIVE), and every SAFETY-REDUCING change (cleanup_mode=true; deletion protection
#      off; force_destroy / force_delete / skip_final_snapshot on; PITR off; the S3 Vectors
#      deny-delete policy removed; budget notifications or their subscribers removed; an alarm
#      topic email subscription deleted or replaced), including in-place updates
#
# The plan file is ignored by git. Requires: terraform, jq, git, aws.
set -euo pipefail

REPO_ROOT="$(git rev-parse --show-toplevel)"
cd "$REPO_ROOT"
source scripts/deploy/lib/common.sh

ENVIRONMENT="${1:-}"
sc_require_env "$ENVIRONMENT"
shift

IMAGE_TAG=""
while [ $# -gt 0 ]; do
  case "$1" in
    --image-tag)
      sc_need_arg "$1" "$#" "${2:-}"
      IMAGE_TAG="$2"
      sc_require_sha "$IMAGE_TAG"
      shift 2
      ;;
    *) sc_die "unknown argument: $1 (human-local values come only from SCHOLARCHAIN_LOCAL_TFVARS)" ;;
  esac
done

sc_require_cmd terraform jq git aws

sc_step "preflight environment=$ENVIRONMENT"
sc_require_clean_tree "$SC_TF_DIR"
SHA="$(sc_git_sha)"
sc_info "commit $SHA"
TFVARS="environments/$ENVIRONMENT.tfvars"
[ -f "$SC_TF_DIR/$TFVARS" ] || sc_die "missing $SC_TF_DIR/$TFVARS"
LOCAL_TFVARS="$(sc_local_tfvars "$ENVIRONMENT")" || exit 1
sc_info "human-local tfvars: $LOCAL_TFVARS (content not printed)"

sc_step "fmt-check"
terraform -chdir="$SC_TF_DIR" fmt -check -recursive || sc_die "terraform fmt -check failed"

sc_step "init"
sc_tf_init "$ENVIRONMENT"

sc_step "validate"
terraform -chdir="$SC_TF_DIR" validate -no-color || sc_die "terraform validate failed"

sc_step "state-and-account"
sc_read_outputs
CALLER_ACCOUNT="$(sc_caller_account)"
sc_info "caller account $CALLER_ACCOUNT"
if [ "$(jq 'length' <<<"$SC_OUTPUTS")" -eq 0 ]; then
  sc_check "state" SKIP "no outputs in state: first plan for $ENVIRONMENT (allowed_account_ids in the provider is the account check)"
  DEPLOYED_TAG=""
else
  STATE_ENV="$(jq -r '.environment.value // empty' <<<"$SC_OUTPUTS")"
  [ "$STATE_ENV" = "$ENVIRONMENT" ] || sc_die "state reports environment '${STATE_ENV:-<none>}', expected '$ENVIRONMENT'"
  sc_require_project "$ENVIRONMENT"
  sc_require_account
  sc_check "state" PASS "environment=$STATE_ENV account=$CALLER_ACCOUNT"
  DEPLOYED_TAG="$(jq -r '.image_tag.value // empty' <<<"$SC_OUTPUTS")"
fi

# Without --image-tag, keep the image tag recorded in state. Planning with image_tag unset
# would otherwise remove every task definition and service.
if [ -z "$IMAGE_TAG" ]; then
  if [ -n "$DEPLOYED_TAG" ]; then
    sc_require_sha "$DEPLOYED_TAG"
    IMAGE_TAG="$DEPLOYED_TAG"
    sc_info "image_tag not given: keeping the deployed tag $IMAGE_TAG"
  else
    sc_info "image_tag not given and none in state: runtime task definitions and services stay absent"
  fi
fi
# A plan that deploys (image_tag set) also needs the container secret ARNs in the local tfvars
# (Terraform refuses them as null then; this fails earlier with a clearer message).
if [ -n "$IMAGE_TAG" ]; then
  sc_local_tfvars "$ENVIRONMENT" deploy >/dev/null || exit 1
  sc_check "deploy-keys" PASS "container secret ARNs and the served graph run ID set"
fi

sc_step "plan"
mkdir -p "$SC_TF_DIR/plans"
PLAN_REL="plans/$ENVIRONMENT-${SHA:0:12}-$(sc_utc_stamp).tfplan"
PLAN_ARGS=(-input=false -lock-timeout=5m -no-color -detailed-exitcode
  "-var-file=$TFVARS" "-var-file=$(sc_native_path "$LOCAL_TFVARS")" "-out=$PLAN_REL")
if [ -n "$IMAGE_TAG" ]; then PLAN_ARGS+=("-var=image_tag=$IMAGE_TAG"); fi

PLAN_RC=0
terraform -chdir="$SC_TF_DIR" plan "${PLAN_ARGS[@]}" || PLAN_RC=$?
case "$PLAN_RC" in
  0) sc_info "plan reports no changes" ;;
  2) sc_info "plan reports changes" ;;
  *) sc_die "terraform plan failed with exit code $PLAN_RC (output above)" ;;
esac

sc_step "show-plan"
terraform -chdir="$SC_TF_DIR" show -no-color "$PLAN_REL"

sc_step "summary"
PLAN_JSON="$(terraform -chdir="$SC_TF_DIR" show -json "$PLAN_REL")"
SUMMARY="$(jq -r '
  [.resource_changes[]? | .change.actions] as $a
  | "add=\([$a[] | select(. == ["create"])] | length) change=\([$a[] | select(. == ["update"])] | length) delete=\([$a[] | select(. == ["delete"])] | length) replace=\([$a[] | select(length == 2)] | length)"
' <<<"$PLAN_JSON")"
printf '==> PLAN SUMMARY %s\n' "$SUMMARY"
jq -r '.resource_changes[]? | select(.change.actions | index("delete")) | "==> DESTRUCTIVE \(.address) actions=\(.change.actions | join(","))"' <<<"$PLAN_JSON"

# Safety settings, flagged in every action (in-place updates included).
SAFETY="$(jq -r '
  def val($o; $k): if ($o | type) == "object" and ($o | has($k)) then $o[$k] else "unset" end;
  def unsafe($k; $v):
    (($k == "deletion_protection" or $k == "enable_deletion_protection") and $v == false)
    or (($k == "force_destroy" or $k == "force_delete" or $k == "skip_final_snapshot") and $v == true);
  (if .variables.cleanup_mode.value == true
     then "==> SAFETY-REDUCING variable cleanup_mode=true (lifts every deletion safeguard)"
     else empty end),
  (.resource_changes[]?
    | select(.change.actions != ["no-op"] and .change.actions != ["read"])
    | . as $r
    | ($r.change.before // {}) as $b
    | ($r.change.after // {}) as $n
    | [ ("deletion_protection", "enable_deletion_protection", "force_destroy", "force_delete", "skip_final_snapshot") as $k
        | select(($n | type) == "object" and ($n | has($k)) and (val($b; $k) != $n[$k]) and unsafe($k; $n[$k]))
        | "\($k): \(val($b; $k)) -> \($n[$k])" ]
      + (if $r.type == "aws_dynamodb_table" and ($r.change.actions | index("update"))
            and (($b.point_in_time_recovery[0].enabled? // false) == true)
            and (($n.point_in_time_recovery[0].enabled? // false) != true)
         then ["point_in_time_recovery.enabled: true -> false"] else [] end)
      + (if $r.type == "aws_s3vectors_vector_bucket_policy" and ($r.change.actions | index("delete"))
         then ["S3 Vectors deny-delete bucket policy removed"] else [] end)
      # Alerting: a budget that loses notifications or subscribers (in-place updates included),
      # and an alarm topic email subscription that is deleted or replaced. Addresses are not
      # printed (personal data); the full plan above shows them.
      + (if $r.type == "aws_budgets_budget" then
           ([$b.notification[]?] | length) as $nb
           | ([$n.notification[]?] | length) as $na
           | ([$b.notification[]?.subscriber_email_addresses[]?] | length) as $sb
           | ([$n.notification[]?.subscriber_email_addresses[]?] | length) as $sa
           | if ($r.change.actions | index("delete"))
               then ["budget deleted or replaced (before: \($nb) notification(s), \($sb) subscriber entries)"]
             elif ($na < $nb) or ($sa < $sb)
               then ["budget notifications \($nb) -> \($na), subscriber entries \($sb) -> \($sa)"]
             else [] end
         else [] end)
      + (if $r.type == "aws_sns_topic_subscription" and ($r.change.actions | index("delete"))
         then ["alarm topic subscription deleted or replaced (endpoint not printed)"] else [] end)
    | select(length > 0)
    | "==> SAFETY-REDUCING \($r.address) actions=\($r.change.actions | join(",")) \(join("; "))")
' <<<"$PLAN_JSON")"
if [ -n "$SAFETY" ]; then
  printf '%s\n' "$SAFETY"
  printf '==> PLAN SAFETY %s safety-reducing item(s): explicit human sign-off required\n' "$(grep -c '^==> SAFETY-REDUCING' <<<"$SAFETY")"
else
  printf '==> PLAN SAFETY none\n'
fi

# Security changes (docs/agents.md section 6: IAM, KMS, security groups, network exposure,
# secrets handling), flagged in every action including in-place updates: every change to an
# IAM, KMS, security-group (rules included), load-balancer / listener / listener-rule, secrets,
# or resource-policy resource, plus a task definition whose injected container secrets change.
# Flagged for human approval; nothing is judged safe here.
SECURITY="$(jq -r '
  def sectype:
    test("^aws_iam_")
    or test("^aws_kms_")
    or test("^aws_security_group")
    or test("^aws_vpc_security_group_(ingress|egress)_rule$")
    or test("^aws_lb$|^aws_lb_listener|^aws_lb_target_group$")
    or test("^aws_secretsmanager_")
    or test("^aws_(s3_bucket|sns_topic|s3vectors_vector_bucket|ecr_repository|cloudwatch_log_resource|sqs_queue)_policy$")
    or test("^aws_s3_bucket_public_access_block$");
  def secrets_of($v):
    try ([($v.container_definitions // "[]") | fromjson | .[] | {name, secrets: (.secrets // [])}] | tojson) catch "unparsed";
  .resource_changes[]?
  | select(.change.actions != ["no-op"] and .change.actions != ["read"])
  | . as $r
  | if ($r.type | sectype) then
      "==> SECURITY-CHANGE \($r.address) actions=\($r.change.actions | join(","))"
    elif $r.type == "aws_ecs_task_definition"
         and (secrets_of($r.change.before // {}) != secrets_of($r.change.after // {})) then
      "==> SECURITY-CHANGE \($r.address) actions=\($r.change.actions | join(",")) container secrets changed"
    else empty end
' <<<"$PLAN_JSON")"
if [ -n "$SECURITY" ]; then
  printf '%s\n' "$SECURITY"
  printf '==> PLAN SECURITY %s security change(s): human approval required (IAM, KMS, network exposure or secrets)\n' "$(grep -c '^==> SECURITY-CHANGE' <<<"$SECURITY")"
else
  printf '==> PLAN SECURITY none\n'
fi

printf '==> PLAN FILE %s/%s\n' "$SC_TF_DIR" "$PLAN_REL"
printf '==> RESULT plan file written for human review (commit %s, environment %s); this script changed no infrastructure\n' "$SHA" "$ENVIRONMENT"
