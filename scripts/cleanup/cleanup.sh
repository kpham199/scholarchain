#!/usr/bin/env bash
# scripts/cleanup/cleanup.sh: tear-down support for the course environment.
#
# WHO RUNS IT: HUMAN ONLY, in the human's own terminal, outside agent sessions, with the human's
#   own administrator credentials. Agents never run it:
#     - It prints the exact terraform apply command for the teardown plan, so the repository
#       guard (.claude/hooks/guard-dangerous.sh, rule 1) is expected to refuse it for agents.
#       That expectation is INFERRED from reading the guard, not tested.
#     - It also refuses to start when CLAUDECODE=1 (set by Claude Code in its shells). That is a
#       heuristic, not a security boundary.
# APPLY / DESTROY: terraform apply and terraform destroy are run ONLY by the human. This script
#   runs neither: it lists, and with --prepare-teardown-plan it writes a destroy PLAN file
#   (terraform plan -destroy -out=...) and prints the apply command for the human to run.
#
#   scripts/cleanup/cleanup.sh <env>
#       LIST (default, read-only): every Terraform-managed resource a teardown would delete, plus
#       the data that would be lost with it.
#
#   scripts/cleanup/cleanup.sh <env> --prepare-teardown-plan \
#       --confirm-environment <env> --confirm-account <12-digit account id> \
#       --confirm-data-loss I-UNDERSTAND-ALL-DATA-IS-LOST
#       Prints the same list, refuses a dirty infra/terraform tree, then writes the destroy plan
#       file and shows it in full. Every confirmation must match exactly; there is no prompt.
#
# NO BACKUP IS KEPT. Read this before giving any confirmation. After the teardown apply:
#   - Neptune: NO final snapshot is taken (cleanup_mode = true sets skip_final_snapshot), and the
#     cluster's automated backups are deleted with it. The graph is gone.
#   - DynamoDB: the point-in-time recovery window is gone with each table. AWS keeps only one
#     system backup per PITR-enabled table (<table>$DeletedTableBackup, the table as it was just
#     before deletion) for 35 days, then nothing (AWS DynamoDB developer guide, "Delete a table
#     with PITR enabled").
#   - S3: the versioned data and artifact buckets are force-emptied, INCLUDING every noncurrent
#     (old) object version and delete marker, so versioning gives no recovery. The log bucket
#     and the S3 Vectors bucket and its indexes are emptied and deleted the same way.
# The script prints this warning again, before the confirmations are checked.
#
# Data-at-risk listing is BOUNDED (no full bucket scans):
#   - S3: object count and size from the daily CloudWatch storage metrics (AWS/S3 NumberOfObjects
#     and BucketSizeBytes, latest datapoint of the last 3 days; they lag by up to about a day),
#     plus at most 50 top-level prefixes per bucket (list-objects-v2 --delimiter /).
#   - ECR image counts, DynamoDB approximate item counts, vector index names, the Neptune
#     cluster (each a single describe call).
#
# Teardown procedure (all steps by the human, in their own terminal):
#   0. Export SCHOLARCHAIN_BACKEND_CONFIG and SCHOLARCHAIN_LOCAL_TFVARS (out-of-repo files, see
#      scripts/deploy/lib/common.sh).
#   1. Set cleanup_mode = true in environments/<env>.tfvars and commit that change
#      (scripts/deploy/plan.sh and this script refuse uncommitted changes under infra/terraform).
#   2. Run scripts/deploy/plan.sh, review the plan (it lists SAFETY-REDUCING items) and apply it:
#          terraform -chdir=infra/terraform apply plans/<file>.tfplan
#      This lifts the safeguards: DynamoDB and Neptune deletion protection, Neptune final
#      snapshot, ALB deletion protection, the S3 Vectors deny-delete policy, and it allows forced
#      deletion of non-empty S3 buckets, vector buckets and ECR repositories.
#   3. Run this script in LIST mode and keep its output as the record of what will be deleted.
#   4. Run it with --prepare-teardown-plan and review the plan file.
#   5. Run the apply command this script prints:
#          terraform -chdir=infra/terraform apply plans/<env>-teardown-<utc>.tfplan
# The KMS keys are scheduled for deletion with the configured waiting period, not deleted at
# once. The Terraform state bucket is not managed here and is kept.
#
# Human-local inputs (OUTSIDE the repository; see scripts/deploy/lib/common.sh):
#   SCHOLARCHAIN_BACKEND_CONFIG  always (terraform init, state list, output)
#   SCHOLARCHAIN_LOCAL_TFVARS    --prepare-teardown-plan (the same file every plan uses)
#
# Requires: git, jq, aws, terraform.
set -euo pipefail

REPO_ROOT="$(git rev-parse --show-toplevel)"
cd "$REPO_ROOT"
source scripts/deploy/lib/common.sh

sc_require_human_terminal

ENVIRONMENT="${1:-}"
sc_require_env "$ENVIRONMENT"
shift

PREPARE=0
CONFIRM_ENV=""
CONFIRM_ACCOUNT=""
CONFIRM_LOSS=""
while [ $# -gt 0 ]; do
  case "$1" in
    --prepare-teardown-plan) PREPARE=1; shift ;;
    --confirm-environment) sc_need_arg "$1" "$#" "${2:-}"; CONFIRM_ENV="$2"; shift 2 ;;
    --confirm-account) sc_need_arg "$1" "$#" "${2:-}"; CONFIRM_ACCOUNT="$2"; shift 2 ;;
    --confirm-data-loss) sc_need_arg "$1" "$#" "${2:-}"; CONFIRM_LOSS="$2"; shift 2 ;;
    *) sc_die "unknown argument: $1" ;;
  esac
done

sc_require_cmd git jq aws terraform
sc_load_outputs "$ENVIRONMENT"
sc_require_account
ACCOUNT="$(sc_out '.account_id.value')"

sc_step "list environment=$ENVIRONMENT account=$ACCOUNT"
mapfile -t ADDRS < <(terraform -chdir="$SC_TF_DIR" state list)
[ "${#ADDRS[@]}" -gt 0 ] || sc_die "terraform state list returned nothing"
for a in "${ADDRS[@]}"; do
  case "$a" in
    data.* | module.*.data.*) ;;
    *) printf '==> WOULD DELETE %s\n' "$a" ;;
  esac
done

iso_ago() { # ISO-8601 UTC timestamp <seconds> ago (GNU date, then BSD date)
  local t=$(($(date -u +%s) - $1))
  date -u -d "@$t" +%Y-%m-%dT%H:%M:%SZ 2>/dev/null || date -u -r "$t" +%Y-%m-%dT%H:%M:%SZ
}
s3_metric() { # <bucket> <metric> <storage type>
  aws cloudwatch get-metric-statistics --namespace AWS/S3 --metric-name "$2" \
    --dimensions "Name=BucketName,Value=$1" "Name=StorageType,Value=$3" \
    --start-time "$(iso_ago 259200)" --end-time "$(iso_ago 0)" --period 86400 --statistics Maximum \
    --query 'sort_by(Datapoints,&Timestamp)[-1].Maximum' --output text 2>&1 || true
}

sc_step "data-at-risk"
while IFS= read -r b; do
  objects="$(s3_metric "$b" NumberOfObjects AllStorageTypes)"
  bytes="$(s3_metric "$b" BucketSizeBytes StandardStorage)"
  prefixes="$(aws s3api list-objects-v2 --bucket "$b" --delimiter / --max-items 50 \
    --query 'CommonPrefixes[].Prefix' --output text 2>&1 | tr '\n\t' '  ' || true)"
  printf '==> DATA s3://%s objects~%s standard_bytes~%s (CloudWatch daily metric) top_prefixes(max 50): %s\n' \
    "$b" "$objects" "$bytes" "$prefixes"
done < <(sc_out '.bucket_names.value[]')
while IFS= read -r url; do
  n="$(aws ecr describe-images --repository-name "${url#*/}" --query 'length(imageDetails)' --output text 2>&1 || true)"
  printf '==> DATA ecr %s images=%s\n' "$url" "$n"
done < <(sc_out '.ecr_repository_urls.value[]')
while IFS= read -r t; do
  n="$(aws dynamodb describe-table --table-name "$t" --query 'Table.ItemCount' --output text 2>&1 || true)"
  printf '==> DATA dynamodb %s approx_items=%s\n' "$t" "$n"
done < <(sc_out '.dynamodb_table_names.value[]')
VB="$(sc_out '.vector_bucket_name.value')"
while IFS= read -r i; do
  printf '==> DATA s3vectors %s/%s (all vectors in the index)\n' "$VB" "$i"
done < <(sc_out '.vector_index_names.value[]')
printf '==> DATA neptune %s (the whole graph; final snapshot only if cleanup_mode is false)\n' "$(sc_out '.neptune.value.cluster_identifier')"

# Printed in both modes, before any confirmation is checked (see the header).
cat <<'WARN'
==> WARNING ==================================================================
==> WARNING NO BACKUP IS KEPT BY THIS TEARDOWN.
==> WARNING  - Neptune: NO final snapshot (cleanup_mode = true skips it); automated
==> WARNING    backups are deleted with the cluster. The graph is gone.
==> WARNING  - DynamoDB: the point-in-time recovery window is lost. AWS keeps only
==> WARNING    one system backup per PITR-enabled table (<table>$DeletedTableBackup)
==> WARNING    for 35 days. QuerySession has PITR off (infra/terraform/locals.tf),
==> WARNING    so it gets NO system backup at all.
==> WARNING  - S3: versioned buckets are emptied INCLUDING all old object versions
==> WARNING    and delete markers; versioning gives no recovery. Vector indexes and
==> WARNING    the log bucket are deleted with their contents.
==> WARNING Export anything you need to keep BEFORE the teardown apply.
==> WARNING ==================================================================
WARN

if [ "$PREPARE" -eq 0 ]; then
  printf '==> RESULT list only; nothing was changed\n'
  exit 0
fi

sc_step "confirmations"
[ "$CONFIRM_ENV" = "$ENVIRONMENT" ] || sc_die "--confirm-environment must equal '$ENVIRONMENT'"
[ "$CONFIRM_ACCOUNT" = "$ACCOUNT" ] || sc_die "--confirm-account must equal the account in state ($ACCOUNT)"
[ "$CONFIRM_LOSS" = "I-UNDERSTAND-ALL-DATA-IS-LOST" ] || sc_die "--confirm-data-loss must be I-UNDERSTAND-ALL-DATA-IS-LOST"
[ "$(jq -r '.cleanup_mode.value' <<<"$SC_OUTPUTS")" = "true" ] ||
  sc_die "cleanup_mode is not true in the deployed state; do step 1 of the teardown procedure first (see the header of this script)"
sc_require_clean_tree "$SC_TF_DIR"
sc_info "commit $(sc_git_sha)"
LOCAL_TFVARS="$(sc_local_tfvars "$ENVIRONMENT")" || exit 1
sc_info "human-local tfvars: $LOCAL_TFVARS (content not printed)"

sc_step "teardown-plan"
mkdir -p "$SC_TF_DIR/plans"
PLAN_REL="plans/$ENVIRONMENT-teardown-$(sc_utc_stamp).tfplan"
terraform -chdir="$SC_TF_DIR" plan -destroy -input=false -lock-timeout=5m -no-color \
  "-var-file=environments/$ENVIRONMENT.tfvars" "-var-file=$(sc_native_path "$LOCAL_TFVARS")" \
  -var=cleanup_mode=true "-out=$PLAN_REL" ||
  sc_die "terraform plan -destroy failed"
terraform -chdir="$SC_TF_DIR" show -no-color "$PLAN_REL"
COUNT="$(terraform -chdir="$SC_TF_DIR" show -json "$PLAN_REL" | jq '[.resource_changes[]? | select(.change.actions | index("delete"))] | length')"
printf '==> PLAN SUMMARY delete=%s\n' "$COUNT"
printf '==> PLAN FILE %s/%s\n' "$SC_TF_DIR" "$PLAN_REL"
printf '==> NEXT (human, own terminal, outside agent sessions) after reviewing the plan above:\n'
printf '    terraform -chdir=%s apply %s\n' "$SC_TF_DIR" "$PLAN_REL"
printf '==> RESULT teardown plan written for human review; nothing was deleted\n'
