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
#       Build every image listed in packaging/images.tsv (build-engineer's layout: one row per
#       ECR repository; the table and the repositories in state must match exactly). For each
#       image still missing its SHA tag: `sbt -batch -no-colors <sbt_project>/Docker/stage`
#       (sbt-native-packager generates the Dockerfile; there is none in the repository), then
#       `docker build -t <repository url>:<full HEAD SHA> --label ... <context_dir>` with the
#       staged directory as the whole context (no -f). Before the push, the built image's config
#       must match the package contract (check_image_contract: the table's entrypoint, CMD [],
#       USER 1001:0, EXPOSE 8080 for query-api only, revision label). Prints each context's SHA-256 (same
#       listing as scripts/package.sh image-context.sha256). Idempotent: an image whose SHA tag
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
#   - ingress on: the target group checks /readyz and accepts exactly 200. The production
#     adapters exist in code, but /readyz has not yet run on dev. If it answers 503 (any of
#     auth, queryEngine, graphStore failing), the deployment FAILS: ECS replaces the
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
# terraform; build-push also docker, sbt and sha256sum; publish-jobs also sha256sum.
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

# Image layout (owner: build-engineer): packaging/images.tsv, columns image, sbt_project,
# context_dir, entrypoint; '#' lines are comments. Parsed with the same rules as
# scripts/package.sh. Fills IMG_NAMES, IMG_PROJECTS, IMG_CONTEXTS, IMG_ENTRYPOINTS.
IMAGES_TSV="packaging/images.tsv"
read_images_tsv() {
  local iname iproj ictx ientry rest
  [ -f "$IMAGES_TSV" ] || sc_die "$IMAGES_TSV is missing (packaging is owned by build-engineer)"
  IMG_NAMES=()
  IMG_PROJECTS=()
  IMG_CONTEXTS=()
  IMG_ENTRYPOINTS=()
  while IFS=$'\t' read -r iname iproj ictx ientry rest || [ -n "$iname" ]; do
    iname="${iname%$'\r'}"
    case "$iname" in '' | '#'*) continue ;; esac
    ientry="${ientry%$'\r'}"
    [ -n "$iproj" ] && [ -n "$ictx" ] && [ -n "$ientry" ] && [ -z "${rest:-}" ] ||
      sc_die "$IMAGES_TSV: malformed row for image '$iname' (need image, sbt_project, context_dir, entrypoint)"
    [[ "$iname" =~ ^[a-z0-9][a-z0-9-]*$ ]] || sc_die "$IMAGES_TSV: bad image name '$iname'"
    [[ "$iproj" =~ ^[A-Za-z][A-Za-z0-9]*$ ]] || sc_die "$IMAGES_TSV: bad sbt project '$iproj'"
    case "/$ictx/" in */../* | //*) sc_die "$IMAGES_TSV: bad context_dir '$ictx'" ;; esac
    [[ "$ictx" == */target/* ]] || sc_die "$IMAGES_TSV: context_dir '$ictx' is not a build output under a target/ directory"
    IMG_NAMES+=("$iname")
    IMG_PROJECTS+=("$iproj")
    IMG_CONTEXTS+=("$ictx")
    IMG_ENTRYPOINTS+=("$ientry")
  done <"$IMAGES_TSV"
  [ "${#IMG_NAMES[@]}" -gt 0 ] || sc_die "$IMAGES_TSV lists no image"
}

# check_image_contract <image name> <local image ref> <entrypoint from images.tsv> <sha>
# The built image's runtime config must carry the contract scripts/package.sh checks in the
# generated Dockerfile (build-engineer): ENTRYPOINT = the table's entrypoint, no default
# arguments (CMD []), non-root USER 1001:0, EXPOSE 8080/tcp only for query-api and no exposed
# port otherwise, plus this script's revision label. Read with one `docker image inspect`
# (local, no registry call); any mismatch stops before the push.
check_image_contract() {
  local name="$1" ref="$2" want_entry="$3" sha="$4" cfg got want
  cfg="$(docker image inspect --format '{{json .Config}}' "$ref")" || sc_die "docker image inspect failed for $ref"
  want="$(jq -cn --arg e "$want_entry" '$e | split(" ")')"
  got="$(jq -c '.Entrypoint' <<<"$cfg")"
  [ "$got" = "$want" ] || sc_die "image $name: entrypoint $got, but $IMAGES_TSV declares $want; not pushed"
  # Docker records an exec-form `CMD []` as [] (an ENTRYPOINT without CMD resets it to null);
  # both mean "no default arguments", anything else is refused.
  got="$(jq -c '.Cmd' <<<"$cfg")"
  [ "$got" = "[]" ] || [ "$got" = "null" ] || sc_die "image $name: Cmd is $got, expected [] (no default arguments); not pushed"
  got="$(jq -r '.User // ""' <<<"$cfg")"
  [ "$got" = "1001:0" ] || sc_die "image $name: User is '$got', expected 1001:0 (non-root); not pushed"
  got="$(jq -c '(.ExposedPorts // {}) | keys' <<<"$cfg")"
  case "$name" in
    query-api) want='["8080/tcp"]' ;;
    *) want='[]' ;;
  esac
  [ "$got" = "$want" ] || sc_die "image $name: exposed ports $got, expected $want; not pushed"
  got="$(jq -r '.Labels["org.opencontainers.image.revision"] // ""' <<<"$cfg")"
  [ "$got" = "$sha" ] || sc_die "image $name: revision label '$got', expected $sha; not pushed"
  sc_check "image-contract-$name" PASS "entrypoint $(jq -c '.Entrypoint' <<<"$cfg"); cmd []; user 1001:0; ports $want; revision $sha"
}

# An absent severity key means 0: the CLI prints None (or empty, or a trailing CR) for it.
scan_count_norm() {
  local v="${1//$'\r'/}"
  case "$v" in "" | None | null) v=0 ;; esac
  printf '%s' "$v"
}

cmd_build_push() {
  sc_require_cmd docker sbt sha256sum
  sc_step "preflight build-push"
  sc_require_clean_tree
  local sha url name registry digest crit i idx ctx ctx_sum stage_tasks="" repos
  local -a todo=()
  sha="$(sc_git_sha)"
  read_images_tsv
  sc_load_outputs "$ENVIRONMENT"
  sc_require_account
  sc_info "commit $sha"

  # One ECR repository per image, and one image row per repository (no image is skipped and no
  # image without a repository is built).
  repos="$(sc_out '.ecr_repository_urls.value | keys[]' | LC_ALL=C sort)"
  [ "$repos" = "$(printf '%s\n' "${IMG_NAMES[@]}" | LC_ALL=C sort)" ] ||
    sc_die "images in $IMAGES_TSV ($(printf '%s ' "${IMG_NAMES[@]}")) do not match the ECR repositories in state ($(printf '%s ' $repos))"
  sc_check "image-table" PASS "$IMAGES_TSV matches the ECR repositories: $(printf '%s ' $repos)"

  # Which images still need building (repositories are IMMUTABLE: an existing SHA tag is kept).
  for i in "${!IMG_NAMES[@]}"; do
    url="$(sc_out ".ecr_repository_urls.value[\"${IMG_NAMES[$i]}\"]")"
    if image_exists "$(repo_name_of "$url")" "$sha"; then
      sc_info "skip build: $url:$sha already exists (immutable tag)"
    else
      todo+=("$i")
      stage_tasks="$stage_tasks ${IMG_PROJECTS[$i]}/Docker/stage"
    fi
  done

  if [ "${#todo[@]}" -gt 0 ]; then
    # sbt-native-packager generates each Dockerfile and its context from the clean tree at HEAD
    # (base image eclipse-temurin:17.0.21_9-jre, set in the build). Docker/stage recreates the
    # stage directory, so no file from an earlier stage is sent (INFERRED from native-packager's
    # stager; the per-image context checksum below records exactly what was sent).
    sc_step "sbt-stage$stage_tasks"
    # Word splitting of stage_tasks is intended: each task is one sbt argument.
    # shellcheck disable=SC2086
    sbt -batch -no-colors $stage_tasks || sc_die "sbt$stage_tasks failed"
    sc_require_clean_tree

    registry="$(sc_out '.ecr_repository_urls.value | to_entries[0].value' | cut -d/ -f1)"
    sc_step "registry-login $registry"
    aws ecr get-login-password | docker login --username AWS --password-stdin "$registry" >/dev/null ||
      sc_die "docker login to $registry failed"
  fi

  for idx in ${todo[@]+"${todo[@]}"}; do
    name="${IMG_NAMES[$idx]}"
    ctx="${IMG_CONTEXTS[$idx]}"
    url="$(sc_out ".ecr_repository_urls.value[\"$name\"]")"
    sc_step "image $name (context $ctx)"
    [ -f "$ctx/Dockerfile" ] || sc_die "$ctx/Dockerfile is missing after ${IMG_PROJECTS[$idx]}/Docker/stage"
    # Same listing as scripts/package.sh image-context.sha256 (paths prefixed <image>/), so the
    # deploy log can be compared with the package record.
    ctx_sum="$( (cd "$ctx" && find . -type f -print0 | LC_ALL=C sort -z | xargs -0 sha256sum) | sed "s#  \./#  $name/#" | sha256sum | cut -d' ' -f1)"
    sc_info "context_sha256=$ctx_sum"
    # The context is the staged directory only (no -f, no repository files sent to Docker).
    docker build --pull \
      --label "org.opencontainers.image.revision=$sha" \
      --label "org.opencontainers.image.source=scholarchain" \
      --label "org.opencontainers.image.title=$name" \
      -t "$url:$sha" "$ctx" || sc_die "docker build failed for $name"
    check_image_contract "$name" "$url:$sha" "${IMG_ENTRYPOINTS[$idx]}" "$sha"
    docker push "$url:$sha" || sc_die "docker push failed for $name"
  done

  for i in "${!IMG_NAMES[@]}"; do
    name="${IMG_NAMES[$i]}"
    url="$(sc_out ".ecr_repository_urls.value[\"$name\"]")"
    aws ecr wait image-scan-complete --repository-name "$(repo_name_of "$url")" --image-id "imageTag=$sha" ||
      sc_die "scan on push did not complete for $name:$sha"
    digest="$(aws ecr describe-images --repository-name "$(repo_name_of "$url")" --image-ids "imageTag=$sha" --query 'imageDetails[0].imageDigest' --output text)"
    crit="$(aws ecr describe-image-scan-findings --repository-name "$(repo_name_of "$url")" --image-id "imageTag=$sha" --query 'imageScanFindings.findingSeverityCounts.CRITICAL || `0`' --output text)"
    crit="$(scan_count_norm "$crit")"
    sc_check "image-$name" "$([ "$crit" -eq 0 ] && echo PASS || echo FAIL)" "$url:$sha digest=$digest critical=$crit"
    [ "$crit" -eq 0 ] || sc_die "image $name:$sha has $crit CRITICAL scan findings"
  done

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
    sc_info "/readyz has not yet been seen to return 200 on dev: if it answers 503 (auth, queryEngine or graphStore failing), this deployment fails verification."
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
