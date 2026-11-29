#!/usr/bin/env bash
# scripts/smoke/smoke-test.sh: read-only smoke test of a deployed environment.
#
# WHO RUNS IT: agent-runnable (deploy-engineer, directly or through deploy.sh verify) and the
#   human. Credentials: the plan-verify role. It needs unconditioned s3:ListBucket on every
#   bucket (head-bucket), which that role has through ReadOnlyAccess; the deployment role does
#   NOT have it and cannot run this script.
# APPLY / DESTROY: never here. terraform apply and terraform destroy are run ONLY by the human,
#   in their own terminal, outside agent sessions.
#
# Usage:
#   scripts/smoke/smoke-test.sh <env> [--expect-sha <40-hex sha>] [--base-url https://<host>]
#     [--cacert <pem file>] [--connect-to <host>:<port>:<target host>:<port>]
#
#   --cacert      (absolute path) passed to every curl call: trust only this certificate (the self-signed dev
#                 certificate of scripts/deploy/make-selfsigned-cert.sh; Phase 17 A9 exception).
#                 It must contain a BEGIN CERTIFICATE line, else the script refuses it.
#   --connect-to  passed to every curl call: connect to <target host>:<port> (the ALB DNS name)
#                 while TLS and the Host header use <host> of --base-url. <host>:<port> must be
#                 the --base-url host and port (443 by default), else curl would silently not
#                 apply it.
#   Both need --base-url. Without them every curl call is as before (system trust store, DNS).
#
# Checks (all read-only; one "==> CHECK <name> PASS|FAIL|SKIP <evidence>" line each):
#   - S3 buckets reachable; DynamoDB tables ACTIVE; S3 Vectors indexes present with the
#     expected names; Neptune cluster available
#   - ECS services (query-api only; there is no worker service and no jobs queue): running ==
#     desired, and with --expect-sha the image tag is that SHA
#   - Target health (only when ingress is on): every target of the query-api target group is
#     "healthy" by the load balancer's GET /readyz check (exact 200)
#   - HTTP (only when ingress is on and --base-url is given): GET <base-url>/healthz (liveness)
#     and GET <base-url>/readyz (readiness), each must answer exactly 200 (the ALB DNS name does
#     not match the certificate, so the human passes the real host name; without --base-url the
#     HTTP checks are SKIP)
#
# READINESS (/readyz) IS NOT RELAXED: /readyz answers 200 only when its three checks (auth,
# queryEngine, graphStore; modules/services Application.scala) pass, and 503 otherwise. The
# production adapters exist in code, but /readyz has not yet run on dev. With ingress on, a 503
# makes the target-health and readiness checks FAIL, on purpose, with "not ready" in the
# evidence; there is no flag that turns that into a pass. With ingress off (the dev default)
# nothing probes /readyz, and both checks are SKIP.
#
# This script sends no query and reads no data. The end-to-end check (/healthz, /readyz, ONE
# real query with evidence citations, and its audit entry) is scripts/smoke/query-smoke.sh,
# which is HUMAN-RUN ONLY (SMOKE_HUMAN_RUN=1, the API token and the human's own credentials).
#
# An AWS error in any check is a FAIL with the error text as evidence. Exit status: 0 when no
# check failed, 1 otherwise ("==> FAIL" line).
#
# Human-local input: SCHOLARCHAIN_BACKEND_CONFIG (out-of-repo <env>.backend.hcl, see
# scripts/deploy/lib/common.sh), for terraform init before `terraform output`.
#
# Requires: git, jq, aws, terraform; curl for the HTTP check.
set -euo pipefail

REPO_ROOT="$(git rev-parse --show-toplevel)"
cd "$REPO_ROOT"
source scripts/deploy/lib/common.sh

ENVIRONMENT="${1:-}"
sc_require_env "$ENVIRONMENT"
shift

EXPECT_SHA=""
BASE_URL=""
CACERT=""
CONNECT_TO=""
while [ $# -gt 0 ]; do
  case "$1" in
    --expect-sha)
      sc_need_arg "$1" "$#" "${2:-}"
      EXPECT_SHA="$2"
      sc_require_sha "$EXPECT_SHA"
      shift 2
      ;;
    --base-url)
      sc_need_arg "$1" "$#" "${2:-}"
      BASE_URL="$2"
      [[ "$BASE_URL" =~ ^https://[A-Za-z0-9.-]+(:[0-9]+)?$ ]] || sc_die "--base-url must be https://<host>[:port] without a path"
      shift 2
      ;;
    --cacert)
      sc_need_arg "$1" "$#" "${2:-}"
      CACERT="$2"
      [[ "$CACERT" == /* || "$CACERT" =~ ^[A-Za-z]:[/\\] ]] || sc_die "--cacert needs an absolute path (got '$CACERT')"
      [ -f "$CACERT" ] && [ -r "$CACERT" ] || sc_die "--cacert $CACERT is not a readable file"
      grep -q -e '-----BEGIN CERTIFICATE-----' -- "$CACERT" 2>/dev/null ||
        sc_die "--cacert file is not a PEM certificate bundle (no BEGIN CERTIFICATE line): $CACERT"
      shift 2
      ;;
    --connect-to)
      sc_need_arg "$1" "$#" "${2:-}"
      CONNECT_TO="$2"
      [[ "$CONNECT_TO" =~ ^[A-Za-z0-9.-]+:[0-9]{1,5}:[A-Za-z0-9.-]+:[0-9]{1,5}$ ]] ||
        sc_die "--connect-to must be <host>:<port>:<target host>:<port> (got '$CONNECT_TO')"
      shift 2
      ;;
    *) sc_die "unknown argument: $1" ;;
  esac
done
# Extra curl options (empty by default: unchanged behaviour).
CURL_TLS=()
if [ -n "$CACERT" ] || [ -n "$CONNECT_TO" ]; then
  [ -n "$BASE_URL" ] || sc_die "--cacert and --connect-to need --base-url"
fi
if [ -n "$CACERT" ]; then
  CURL_TLS+=(--cacert "$(sc_native_path "$CACERT")")
fi
if [ -n "$CONNECT_TO" ]; then
  hp="${BASE_URL#https://}"
  [[ "$hp" == *:* ]] || hp="$hp:443"
  [ "${CONNECT_TO%:*:*}" = "$hp" ] ||
    sc_die "--connect-to must start with the --base-url host and port ($hp), got '${CONNECT_TO%:*:*}'"
  CURL_TLS+=(--connect-to "$CONNECT_TO")
fi

sc_require_cmd git jq aws terraform
sc_step "smoke environment=$ENVIRONMENT"
sc_load_outputs "$ENVIRONMENT"
sc_require_account

FAILS=0
pass() { sc_check "$1" PASS "${2:-}"; }
fail() {
  sc_check "$1" FAIL "$(printf '%s' "${2:-}" | tr '\n' ' ')"
  FAILS=$((FAILS + 1))
}

# Every jq list below is read line by line, so a CR is stripped: jq on Windows (Git Bash) ends
# its lines with CRLF, which would put a "\r" into bucket, index and service names and into the
# probe URL. Git Bash command substitution already drops it for the scalar reads. Tested by
# scripts/smoke/test-smoke-test.sh cases 10 (CRLF jq, passes) and 11 (mutant without these six
# strips, fails).
sc_step "s3"
while IFS= read -r b; do
  if out="$(aws s3api head-bucket --bucket "$b" 2>&1)"; then pass "s3-$b"; else fail "s3-$b" "head-bucket: $out"; fi
done < <(sc_out '.bucket_names.value[]' | tr -d '\r')

sc_step "dynamodb"
while IFS= read -r t; do
  st="$(aws dynamodb describe-table --table-name "$t" --query 'Table.TableStatus' --output text 2>&1)" || true
  if [ "$st" = "ACTIVE" ]; then pass "dynamodb-$t" "$st"; else fail "dynamodb-$t" "$st"; fi
done < <(sc_out '.dynamodb_table_names.value[]' | tr -d '\r')

sc_step "s3vectors"
VB="$(sc_out '.vector_bucket_name.value')"
while IFS= read -r i; do
  got="$(aws s3vectors get-index --vector-bucket-name "$VB" --index-name "$i" --query 'index.indexName' --output text 2>&1)" || true
  if [ "$got" = "$i" ]; then pass "vector-index-$i"; else fail "vector-index-$i" "$got"; fi
done < <(sc_out '.vector_index_names.value[]' | tr -d '\r')

sc_step "neptune"
NC="$(sc_out '.neptune.value.cluster_identifier')"
st="$(aws neptune describe-db-clusters --db-cluster-identifier "$NC" --query 'DBClusters[0].Status' --output text 2>&1)" || true
if [ "$st" = "available" ]; then pass "neptune-$NC" "$st"; else fail "neptune-$NC" "$st"; fi

sc_step "ecs"
CLUSTER="$(sc_out '.ecs_cluster_name.value')"
mapfile -t SERVICES < <(jq -r '.ecs_service_names.value // {} | .[]' <<<"$SC_OUTPUTS" | tr -d '\r')
if [ "${#SERVICES[@]}" -eq 0 ]; then
  sc_check "ecs-services" SKIP "no ECS services in state (image_tag not set)"
fi
for s in "${SERVICES[@]+"${SERVICES[@]}"}"; do
  if ! svc="$(aws ecs describe-services --cluster "$CLUSTER" --services "$s" \
    --query 'services[0].[desiredCount,runningCount,taskDefinition]' --output text 2>&1)"; then
    fail "ecs-$s" "describe-services: $svc"
    continue
  fi
  read -r desired running td <<<"$svc"
  if [ "$desired" = "$running" ]; then pass "ecs-$s-count" "desired=$desired running=$running"; else fail "ecs-$s-count" "desired=$desired running=$running"; fi
  if [ -n "$EXPECT_SHA" ]; then
    image="$(aws ecs describe-task-definition --task-definition "$td" --query 'taskDefinition.containerDefinitions[0].image' --output text 2>&1)" || true
    if [ "${image##*:}" = "$EXPECT_SHA" ]; then pass "ecs-$s-sha" "$image"; else fail "ecs-$s-sha" "$image"; fi
  fi
done

NOT_READY_NOTE="not ready: /readyz answered 503 (at least one of auth, queryEngine, graphStore failing); FAIL, not relaxed"

sc_step "target-health"
mapfile -t TGS < <(jq -r '.ingress_target_group_arns.value // {} | to_entries[] | "\(.key)\t\(.value)"' <<<"$SC_OUTPUTS" | tr -d '\r')
if [ "${#TGS[@]}" -eq 0 ]; then
  sc_check "target-health" SKIP "no ingress target group (ingress_enabled false or image_tag null): /readyz is not probed"
fi
for entry in "${TGS[@]+"${TGS[@]}"}"; do
  svc="${entry%%$'\t'*}"
  tg="${entry#*$'\t'}"
  if ! th="$(aws elbv2 describe-target-health --target-group-arn "$tg" \
    --query 'TargetHealthDescriptions[].[TargetHealth.State,TargetHealth.Reason]' --output text 2>&1)"; then
    fail "target-health-$svc" "describe-target-health: $th"
    continue
  fi
  if [ -z "$th" ]; then
    fail "target-health-$svc" "no registered targets ($NOT_READY_NOTE, or the task was stopped as unhealthy)"
  elif ! grep -qv '^healthy' <<<"$th"; then
    pass "target-health-$svc" "$th"
  else
    fail "target-health-$svc" "$th ($NOT_READY_NOTE)"
  fi
done

sc_step "http"
mapfile -t PROBES < <(jq -r '.ingress_probe_paths.value // {} | to_entries[] | "\(.key)\t\(.value.liveness)\t\(.value.readiness)"' <<<"$SC_OUTPUTS" | tr -d '\r')
if [ "${#PROBES[@]}" -eq 0 ]; then
  sc_check "http" SKIP "no ingress service (ingress_enabled false or image_tag null)"
elif [ -z "$BASE_URL" ]; then
  sc_check "http" SKIP "no --base-url given"
else
  sc_require_cmd curl
  for entry in "${PROBES[@]}"; do
    IFS=$'\t' read -r svc live ready <<<"$entry"
    code="$(curl -sS "${CURL_TLS[@]+"${CURL_TLS[@]}"}" -o /dev/null -w '%{http_code}' --max-time 15 "$BASE_URL$live" 2>&1)" || true
    if [ "$code" = "200" ]; then pass "http-$svc-liveness" "$BASE_URL$live -> $code"; else fail "http-$svc-liveness" "$BASE_URL$live -> $code"; fi
    code="$(curl -sS "${CURL_TLS[@]+"${CURL_TLS[@]}"}" -o /dev/null -w '%{http_code}' --max-time 15 "$BASE_URL$ready" 2>&1)" || true
    if [ "$code" = "200" ]; then
      pass "http-$svc-readiness" "$BASE_URL$ready -> $code"
    elif [ "$code" = "503" ]; then
      fail "http-$svc-readiness" "$BASE_URL$ready -> $code ($NOT_READY_NOTE)"
    else
      fail "http-$svc-readiness" "$BASE_URL$ready -> $code"
    fi
  done
fi

if [ "$FAILS" -gt 0 ]; then
  sc_die "smoke test: $FAILS check(s) failed (evidence above)"
fi
printf '==> RESULT smoke test passed for %s\n' "$ENVIRONMENT"
