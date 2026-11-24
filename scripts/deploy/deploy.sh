#!/usr/bin/env bash
# scripts/deploy/deploy.sh: deployment steps the deploy operator runs after recorded human
# approval (docs/agents.md section 6 and /deploy). It publishes artifacts, prepares the plan and
# verifies the result. It never changes infrastructure.
#
# WHO RUNS IT: agent-runnable (deploy-engineer, after recorded human approval naming the
#   environment and commit) and the human. Credentials per subcommand:
#     build-push, publish-jobs  deployment role
#     plan, verify              plan-verify role
# APPLY / DESTROY: never here. terraform apply and terraform destroy are run ONLY by the human,
#   in their own terminal, outside agent sessions. Between `plan` and `verify` the human reviews
#   the plan file named by plan.sh and runs:
#       terraform -chdir=infra/terraform apply plans/<that file>.tfplan
#
# Usage:
#   scripts/deploy/deploy.sh <env> build-push
#       Build every image (one per ECR repository) from packaging/docker/<image>/Dockerfile,
#       tag it with the full Git SHA of HEAD and push it. Idempotent: an image whose SHA tag
#       already exists is skipped (repositories are IMMUTABLE). Waits for the scan on push and
#       fails on CRITICAL findings.
#   scripts/deploy/deploy.sh <env> publish-jobs --jar <name>=<path> [--jar <name>=<path>]...
#       Upload EMR job jars to s3://<artifacts bucket>/jobs/<sha>/<name>.jar with metadata
#       sha256=<SHA-256 of the file> and commit=<sha>. Idempotent: an object with the same
#       SHA-256 is skipped. An object with a different SHA-256, or with NO sha256 metadata, is
#       refused and never overwritten. The upload is a conditional PUT (put-object
#       --if-none-match '*'), so an object written concurrently by someone else is never
#       overwritten either. Needs an AWS CLI that supports put-object --if-none-match.
#   scripts/deploy/deploy.sh <env> plan
#       Check that every image exists for the HEAD SHA, then run scripts/deploy/plan.sh with
#       --image-tag <sha>. Stops after the plan file is written.
#   scripts/deploy/deploy.sh <env> verify [--sha <sha>]
#       After the human's apply: confirm the state records the SHA, the ECS service (query-api,
#       the only one) runs a task definition whose image tag is the SHA, is stable, and its
#       PRIMARY deployment's rolloutState is COMPLETED; then run the smoke test.
#
# Readiness (/readyz) and this script. Terraform applies with wait_for_steady_state = false, so
# the apply itself never judges health; verify does:
#   - ingress off (dev default): ECS only runs the container liveness check (/healthz). The
#     task stays HEALTHY even though /readyz answers 503, the deployment COMPLETES and verify
#     can pass. Readiness is NOT verified in this mode (nothing probes /readyz).
#   - ingress on: the target group checks /readyz and accepts exactly 200. Until production
#     adapters exist (/readyz 503) the deployment is expected to FAIL: ECS replaces the
#     unhealthy task, the circuit breaker marks the deployment FAILED and rolls back, and verify
#     FAILS with that rolloutState (or the services-stable wait times out, or the image tag no
#     longer matches after the rollback). No option accepts a not-ready service.
#
# Human-local inputs (OUTSIDE the repository; see scripts/deploy/lib/common.sh):
#   SCHOLARCHAIN_BACKEND_CONFIG  every subcommand (terraform init for `terraform output`)
#   SCHOLARCHAIN_LOCAL_TFVARS    plan (forwarded to plan.sh through the environment, so the plan
#                                keeps the alert emails and account-specific values)
#
# Every subcommand except verify refuses a dirty working tree. Requires: git, jq, aws,
# terraform; build-push also docker; publish-jobs also sha256sum.
set -euo pipefail

REPO_ROOT="$(git rev-parse --show-toplevel)"
cd "$REPO_ROOT"
source scripts/deploy/lib/common.sh

ENVIRONMENT="${1:-}"
sc_require_env "$ENVIRONMENT"
[ $# -ge 2 ] || sc_die "missing subcommand: build-push | publish-jobs | plan | verify"
COMMAND="$2"
shift 2

sc_require_cmd git jq aws terraform

repo_name_of() { printf '%s' "${1#*/}"; }

JAR_ABSENT="<absent>"

# remote_jar_sha256 <bucket> <key> <stderr file>
# Prints the object's x-amz-meta-sha256, or $JAR_ABSENT if no object exists at the key (404).
# Dies on any other head-object error, and dies if an object exists WITHOUT sha256 metadata
# (it cannot be proven identical and is never overwritten).
remote_jar_sha256() {
  local out
  if ! out="$(aws s3api head-object --bucket "$1" --key "$2" --query 'Metadata.sha256' --output text 2>"$3")"; then
    if grep -qE '\(404\)|Not Found' "$3"; then
      printf '%s' "$JAR_ABSENT"
      return 0
    fi
    cat "$3" >&2
    sc_die "head-object s3://$1/$2 failed (evidence above)"
  fi
  if [ -z "$out" ] || [ "$out" = "None" ]; then
    sc_die "s3://$1/$2 exists but has no sha256 metadata; it cannot be verified and is not overwritten. A human must inspect it."
  fi
  printf '%s' "$out"
}

image_exists() { # <repository name> <tag>
  aws ecr describe-images --repository-name "$1" --image-ids "imageTag=$2" >/dev/null 2>&1
}

cmd_build_push() {
  sc_require_cmd docker
  sc_step "preflight build-push"
  sc_require_clean_tree
  local sha url name registry dockerfile digest crit
  sha="$(sc_git_sha)"
  sc_load_outputs "$ENVIRONMENT"
  sc_require_account
  sc_info "commit $sha"

  registry="$(sc_out '.ecr_repository_urls.value | to_entries[0].value' | cut -d/ -f1)"
  sc_step "registry-login $registry"
  aws ecr get-login-password | docker login --username AWS --password-stdin "$registry" >/dev/null ||
    sc_die "docker login to $registry failed"

  while IFS=$'\t' read -r name url; do
    sc_step "image $name"
    if image_exists "$(repo_name_of "$url")" "$sha"; then
      sc_info "skip: $url:$sha already exists (immutable tag)"
    else
      dockerfile="packaging/docker/$name/Dockerfile"
      [ -f "$dockerfile" ] || sc_die "missing $dockerfile (packaging is owned by build-engineer)"
      docker build --pull -f "$dockerfile" \
        --label "org.opencontainers.image.revision=$sha" \
        --label "org.opencontainers.image.source=scholarchain" \
        -t "$url:$sha" . || sc_die "docker build failed for $name"
      docker push "$url:$sha" || sc_die "docker push failed for $name"
    fi
    aws ecr wait image-scan-complete --repository-name "$(repo_name_of "$url")" --image-id "imageTag=$sha" ||
      sc_die "scan on push did not complete for $name:$sha"
    digest="$(aws ecr describe-images --repository-name "$(repo_name_of "$url")" --image-ids "imageTag=$sha" --query 'imageDetails[0].imageDigest' --output text)"
    crit="$(aws ecr describe-image-scan-findings --repository-name "$(repo_name_of "$url")" --image-id "imageTag=$sha" --query 'imageScanFindings.findingSeverityCounts.CRITICAL' --output text)"
    [ "$crit" = "None" ] && crit=0
    sc_check "image-$name" "$([ "$crit" -eq 0 ] && echo PASS || echo FAIL)" "$url:$sha digest=$digest critical=$crit"
    [ "$crit" -eq 0 ] || sc_die "image $name:$sha has $crit CRITICAL scan findings"
  done < <(sc_out '.ecr_repository_urls.value | to_entries[] | "\(.key)\t\(.value)"')

  printf '==> RESULT images pushed for %s\n' "$sha"
}

cmd_publish_jobs() {
  sc_require_cmd sha256sum
  sc_step "preflight publish-jobs"
  sc_require_clean_tree
  local sha bucket spec name path key sum remote
  local jars=()
  while [ $# -gt 0 ]; do
    case "$1" in
      --jar)
        sc_need_arg "$1" "$#" "${2:-}"
        jars+=("$2")
        shift 2
        ;;
      *) sc_die "unknown argument: $1" ;;
    esac
  done
  [ "${#jars[@]}" -gt 0 ] || sc_die "at least one --jar <name>=<path> is required"
  sha="$(sc_git_sha)"
  sc_load_outputs "$ENVIRONMENT"
  sc_require_account
  bucket="$(sc_out '.bucket_names.value.artifacts')"
  local errf
  errf="$(mktemp)"

  for spec in "${jars[@]}"; do
    name="${spec%%=*}"
    path="${spec#*=}"
    [[ "$name" =~ ^[a-z0-9][a-z0-9-]{0,40}$ ]] || sc_die "jar name '$name' must be lowercase letters, digits or hyphens"
    [ -f "$path" ] || sc_die "jar file '$path' does not exist"
    key="jobs/$sha/$name.jar"
    sum="$(sha256sum "$path" | cut -d' ' -f1)"
    sc_step "publish $name"
    # Absent (404) means "upload"; any other head-object error stops the script, so a
    # permission or network error can never lead to overwriting an existing jar.
    remote="$(remote_jar_sha256 "$bucket" "$key" "$errf")"
    if [ "$remote" = "$JAR_ABSENT" ]; then
      # Conditional write: S3 refuses the PUT (412 PreconditionFailed) if any object appeared at
      # the key since the head-object above, so a concurrent writer can never be overwritten.
      if ! aws s3api put-object --bucket "$bucket" --key "$key" --body "$(sc_native_path "$path")" \
        --if-none-match '*' --metadata "sha256=$sum,commit=$sha" >/dev/null 2>"$errf"; then
        if grep -qE 'PreconditionFailed|\(412\)' "$errf"; then
          # Someone else published first: accept it only if it is byte-identical by checksum.
          remote="$(remote_jar_sha256 "$bucket" "$key" "$errf")"
          [ "$remote" = "$sum" ] ||
            sc_die "s3://$bucket/$key was written concurrently with sha256 '$remote', local is $sum (refusing)"
          sc_info "skip: s3://$bucket/$key published concurrently with the same sha256 $sum"
        else
          cat "$errf" >&2
          sc_die "upload of $path to s3://$bucket/$key failed (evidence above)"
        fi
      fi
    else
      [ "$remote" = "$sum" ] || sc_die "s3://$bucket/$key exists with sha256 '$remote', local is $sum (refusing to overwrite)"
      sc_info "skip: s3://$bucket/$key already published (sha256 $sum)"
    fi
    sc_check "jar-$name" PASS "s3://$bucket/$key sha256=$sum"
  done
  rm -f "$errf"
  printf '==> RESULT job artifacts published for %s\n' "$sha"
}

cmd_plan() {
  [ $# -eq 0 ] || sc_die "plan takes no further arguments"
  sc_step "preflight plan"
  sc_require_clean_tree
  local sha url
  # Fail before any AWS call if the human-local tfvars is missing or incomplete.
  sc_local_tfvars "$ENVIRONMENT" >/dev/null || exit 1
  sha="$(sc_git_sha)"
  sc_load_outputs "$ENVIRONMENT"
  sc_require_account
  while IFS= read -r url; do
    image_exists "$(repo_name_of "$url")" "$sha" || sc_die "image $url:$sha does not exist; run build-push first"
    sc_check "image-present" PASS "$url:$sha"
  done < <(sc_out '.ecr_repository_urls.value[]')
  bash scripts/deploy/plan.sh "$ENVIRONMENT" --image-tag "$sha"
}

cmd_verify() {
  local sha=""
  while [ $# -gt 0 ]; do
    case "$1" in
      --sha)
        sc_need_arg "$1" "$#" "${2:-}"
        sha="$2"
        shift 2
        ;;
      *) sc_die "unknown argument: $1" ;;
    esac
  done
  [ -n "$sha" ] || sha="$(sc_git_sha)"
  sc_require_sha "$sha"
  sc_step "verify environment=$ENVIRONMENT sha=$sha"
  sc_load_outputs "$ENVIRONMENT"
  sc_require_account

  local state_tag cluster svc td image rollout fails=0
  if [ "$(jq -r '.ingress_probe_paths.value // {} | length' <<<"$SC_OUTPUTS")" != "0" ]; then
    sc_info "query-api is behind the load balancer (health check GET /readyz, exact 200)."
    sc_info "While /readyz answers 503 (no production adapters yet) this deployment is EXPECTED to fail verification."
  else
    sc_info "ingress is off: only the container liveness check (/healthz) applies; readiness (/readyz) is not verified."
  fi
  state_tag="$(jq -r '.image_tag.value // "null"' <<<"$SC_OUTPUTS")"
  if [ "$state_tag" = "$sha" ]; then
    sc_check "state-image-tag" PASS "$state_tag"
  else
    sc_check "state-image-tag" FAIL "state has $state_tag, expected $sha (was the plan applied?)"
    fails=$((fails + 1))
  fi

  cluster="$(sc_out '.ecs_cluster_name.value')"
  mapfile -t services < <(jq -r '.ecs_service_names.value // {} | .[]' <<<"$SC_OUTPUTS")
  if [ "${#services[@]}" -eq 0 ]; then
    sc_check "ecs-services" SKIP "no ECS services in state"
  else
    sc_step "wait-services-stable"
    aws ecs wait services-stable --cluster "$cluster" --services "${services[@]}" ||
      { sc_check "services-stable" FAIL "aws ecs wait services-stable timed out"; fails=$((fails + 1)); }
    for svc in "${services[@]}"; do
      td="$(aws ecs describe-services --cluster "$cluster" --services "$svc" --query 'services[0].taskDefinition' --output text)"
      image="$(aws ecs describe-task-definition --task-definition "$td" --query 'taskDefinition.containerDefinitions[0].image' --output text)"
      if [ "${image##*:}" = "$sha" ]; then
        sc_check "service-$svc-revision" PASS "$td $image"
      else
        sc_check "service-$svc-revision" FAIL "$td runs $image, expected tag $sha"
        fails=$((fails + 1))
      fi
      rollout="$(aws ecs describe-services --cluster "$cluster" --services "$svc" \
        --query "services[0].deployments[?status=='PRIMARY'].[rolloutState,rolloutStateReason]" --output text 2>&1)" || true
      if [ "${rollout%%$'\t'*}" = "COMPLETED" ]; then
        sc_check "service-$svc-rollout" PASS "$rollout"
      else
        sc_check "service-$svc-rollout" FAIL "$rollout"
        fails=$((fails + 1))
      fi
      aws ecs describe-services --cluster "$cluster" --services "$svc" \
        --query 'services[0].{desired:desiredCount,running:runningCount,deployments:deployments[].{status:status,rollout:rolloutState,taskDef:taskDefinition}}' \
        --output json
    done
  fi

  [ "$fails" -eq 0 ] || sc_die "$fails verification check(s) failed (evidence above)"
  bash scripts/smoke/smoke-test.sh "$ENVIRONMENT" --expect-sha "$sha"
  printf '==> RESULT deployed revision %s verified in %s\n' "$sha" "$ENVIRONMENT"
}

case "$COMMAND" in
  build-push) cmd_build_push "$@" ;;
  publish-jobs) cmd_publish_jobs "$@" ;;
  plan) cmd_plan "$@" ;;
  verify) cmd_verify "$@" ;;
  *) sc_die "unknown subcommand '$COMMAND' (build-push | publish-jobs | plan | verify)" ;;
esac
