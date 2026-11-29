#!/usr/bin/env bash
# scripts/smoke/query-smoke.sh: end-to-end smoke test of a deployed query-api. It sends ONE real
# query and checks its audit entry.
#
# WHO RUNS IT: the HUMAN ONLY, in their own terminal. It refuses to run unless SMOKE_HUMAN_RUN=1
#   is set, and it refuses inside a Claude Code session (CLAUDECODE=1). No agent runs it against
#   a live environment: the query spends model and embedding budget and needs the API token.
#   The offline self-test (scripts/smoke/test-query-smoke.sh) runs it only against stub
#   commands.
#   The CLAUDECODE=1 refusal is a speed bump, not a control: anyone can unset the variable. The
#   controls are this human-only status, the dangerous-command guard and the human's own
#   credentials and token, which no agent session holds.
# BUDGET: the one query spends from the SAME per-process LLM and embedding spend caps of the
#   query-api task that Experiment D (load-tests/) draws on. Run it before or after an
#   Experiment D window, not during one, and count it in that window's spend if it overlaps.
# APPLY / DESTROY: never here. terraform apply and terraform destroy are run ONLY by the human,
#   in their own terminal, outside agent sessions. This script runs terraform init and
#   `terraform output` only, to find the audit table and region.
#
# Usage:
#   read -rs SMOKE_API_TOKEN && export SMOKE_API_TOKEN   # paste the token; it is not echoed
#   SMOKE_HUMAN_RUN=1 scripts/smoke/query-smoke.sh <env> --base-url https://<host> \
#     --question "<question>" [--auth-scheme bearer|api-key] \
#     [--cacert <absolute pem path>] [--connect-to <host>:<port>:<target host>:<port>]
#   (or set SMOKE_API_TOKEN with your own Secrets Manager fetch in your shell; never type the
#   token on the command line, where it reaches shell history and the process list)
#
#   <env>          an approved environment (dev)
#   --base-url     https://<host>[:port] of the query-api load balancer, without a path
#   --question     one question the loaded graph can answer. It is sent once, as a sync query
#   --auth-scheme  must match SCHOLARCHAIN_SERVICES_AUTH_SCHEME of the service (default bearer:
#                  "Authorization: Bearer <token>"; api-key: "X-Api-Key: <token>")
#   --cacert       optional, absolute path; passed to every curl call (healthz, readyz, query):
#                  trust only this certificate (the self-signed dev certificate of
#                  scripts/deploy/make-selfsigned-cert.sh; Phase 17 A9 exception). It must
#                  contain a BEGIN CERTIFICATE line, else the script refuses it.
#   --connect-to   optional; passed to every curl call: connect to <target host>:<port> (the ALB
#                  DNS name) while TLS and Host use the --base-url host. <host>:<port> must be the
#                  --base-url host and port (443 by default), else curl would silently ignore it.
#                  Without either flag every curl call is as before (system trust store, DNS).
#
# Inputs from the environment:
#   SMOKE_HUMAN_RUN=1            required; any other value or none is refused (exit 3)
#   SMOKE_API_TOKEN              the query-api token. The human fetches it from Secrets Manager
#                                in their own shell. It is never printed and never put on a
#                                command line: curl reads the header from stdin (--config -).
#                                The variable is unset before any other command runs.
#   SCHOLARCHAIN_BACKEND_CONFIG  human-local <env>.backend.hcl (see scripts/deploy/lib/common.sh)
#   AWS credentials              the human's own. The plan-verify role CANNOT run the audit check:
#                                it denies dynamodb:GetItem on purpose
#                                (infra/terraform/modules/identity/operators.tf,
#                                DenyDataPlaneReads), and the audit table is encrypted with the
#                                data KMS key, so kms:Decrypt on that key is also needed.
#
# Checks, in order. Each prints "==> CHECK <name> PASS|FAIL <evidence>"; the first FAIL ends the
# script with that check's exit status, so the query is sent only after both probes passed.
#   healthz    GET  /healthz  must be 200 with {"status":"ok"}                       exit 10
#   readyz     GET  /readyz   must be 200 with status "ready" and every check "ok"
#                             (auth, queryEngine, graphStore). Not relaxed.            exit 11
#   query      POST /v1/query, exactly ONE request (mode sync, no retry, curl --max-time 45
#                             against the service's 30 s sync default). Must be 200, with a
#                             queryId q-<32 hex> and the X-Request-Id this script sent.   exit 12
#   citations  status "answered", a non-empty evidence list, at least one presented claim, and
#                             every claim cites at least one evidence ID that is in the
#                             evidence list and belongs to this query.                  exit 13
#   audit      one read-only DynamoDB GetItem (consistent read) on the audit table from
#                             `terraform output` (dynamodb_table_names.audit). Key schema:
#                             hash key auditId only (infra/terraform/locals.tf). The key is
#                             "rag:" + the runtime request ID (modules/rag StorageBridges.scala
#                             DynamoAuditSink.auditId). The runtime request ID is the queryId
#                             (QueryService passes queryId to the engine), NOT the HTTP
#                             X-Request-Id; the response's provenance "audit.ref" must be
#                             "audit:<queryId>". The entry must exist, and its payload must carry
#                             requestId = queryId, the same status and a non-empty evidenceIds,
#                             with payloadSha256 64 lower-case hex.                     exit 14
#
# Other exit statuses:
#   0  every check passed ("==> RESULT")
#   1  Terraform state, outputs or AWS account could not be resolved (common.sh), or an
#      unexpected command failure (marked "==> FAIL" by the ERR trap)
#   2  usage error
#   3  refused: SMOKE_HUMAN_RUN is not 1, or running inside a Claude Code session
#   4  a required command is missing (curl, jq, aws, terraform, git)
#   5  SMOKE_API_TOKEN is missing or not a valid token (16+ characters, no whitespace, no
#      quote, backslash or control character)
#
# Printed: status codes, IDs, counts and the readiness check names with ok/failing only. Never
# the token, the answer text, the evidence content or the audit payload.
#
# Requires: bash >= 4, git, curl, jq, aws (CLI v2), terraform.
set -euo pipefail

E_USAGE=2 E_REFUSED=3 E_TOOL=4 E_TOKEN=5
E_HEALTHZ=10 E_READYZ=11 E_QUERY=12 E_CITATIONS=13 E_AUDIT=14

# Refusals first, before anything is read or run.
if [ "${SMOKE_HUMAN_RUN:-}" != "1" ]; then
  printf '==> FAIL refused: query-smoke.sh is human-run only; set SMOKE_HUMAN_RUN=1 in your own terminal\n' >&2
  exit "$E_REFUSED"
fi
if [ "${CLAUDECODE:-}" = "1" ]; then
  printf '==> FAIL refused: query-smoke.sh is human-run only and refuses to run inside a Claude Code session (CLAUDECODE=1)\n' >&2
  exit "$E_REFUSED"
fi

for c in git curl jq aws terraform; do
  if ! command -v "$c" >/dev/null 2>&1; then
    printf '==> FAIL required command not found on PATH: %s\n' "$c" >&2
    exit "$E_TOOL"
  fi
done

# Take the token out of the environment at once, so no child process inherits it (declare +x:
# never exported, even if a variable of that name was exported before).
declare +x TOKEN
TOKEN="${SMOKE_API_TOKEN:-}"
unset SMOKE_API_TOKEN
if [ -z "$TOKEN" ]; then
  printf '==> FAIL SMOKE_API_TOKEN is not set\n' >&2
  exit "$E_TOKEN"
fi
TOKEN_BAD_CHARS='[[:space:][:cntrl:]"\\]'
if [ "${#TOKEN}" -lt 16 ] || [[ "$TOKEN" =~ $TOKEN_BAD_CHARS ]]; then
  TOKEN=""
  printf '==> FAIL SMOKE_API_TOKEN is not a valid token (16+ characters, no whitespace, quote, backslash or control character); its value is not shown\n' >&2
  exit "$E_TOKEN"
fi

REPO_ROOT="$(git rev-parse --show-toplevel)"
cd "$REPO_ROOT"
source scripts/deploy/lib/common.sh

usage() {
  printf '==> FAIL %s\n' "$*" >&2
  printf '    usage: read -rs SMOKE_API_TOKEN && export SMOKE_API_TOKEN; SMOKE_HUMAN_RUN=1 scripts/smoke/query-smoke.sh <env> --base-url https://<host> --question "<question>" [--auth-scheme bearer|api-key] [--cacert <absolute pem path>] [--connect-to <host>:<port>:<target host>:<port>]\n' >&2
  exit "$E_USAGE"
}

ENVIRONMENT="${1:-}"
[ -n "$ENVIRONMENT" ] || usage "the environment argument is required (approved: $SC_APPROVED_ENVS)"
case " $SC_APPROVED_ENVS " in
  *" $ENVIRONMENT "*) ;;
  *) usage "environment '$ENVIRONMENT' is not approved (approved: $SC_APPROVED_ENVS)" ;;
esac
shift

BASE_URL=""
QUESTION=""
AUTH_SCHEME="bearer"
CACERT=""
CONNECT_TO=""
while [ $# -gt 0 ]; do
  case "$1" in
    --base-url | --question | --auth-scheme | --cacert | --connect-to)
      { [ $# -ge 2 ] && [ -n "$2" ] && [[ "$2" != --* ]]; } || usage "$1 needs a value"
      case "$1" in
        --base-url) BASE_URL="$2" ;;
        --question) QUESTION="$2" ;;
        --auth-scheme) AUTH_SCHEME="$2" ;;
        --cacert) CACERT="$2" ;;
        --connect-to) CONNECT_TO="$2" ;;
      esac
      shift 2
      ;;
    *) usage "unknown argument: $1" ;;
  esac
done
[ -n "$BASE_URL" ] || usage "--base-url is required"
[[ "$BASE_URL" =~ ^https://[A-Za-z0-9.-]+(:[0-9]+)?$ ]] || usage "--base-url must be https://<host>[:port] without a path"
[ -n "$QUESTION" ] || usage "--question is required"
[ "${#QUESTION}" -le 500 ] || usage "--question is longer than 500 characters (the service default maxQuestionChars)"
case "$AUTH_SCHEME" in
  bearer) AUTH_HEADER="Authorization: Bearer " ;;
  api-key) AUTH_HEADER="X-Api-Key: " ;;
  *) usage "--auth-scheme must be bearer or api-key" ;;
esac
# Extra curl options for every call (empty by default: unchanged behaviour).
CURL_TLS=()
if [ -n "$CACERT" ]; then
  [[ "$CACERT" == /* || "$CACERT" =~ ^[A-Za-z]:[/\\] ]] || usage "--cacert needs an absolute path (got '$CACERT')"
  { [ -f "$CACERT" ] && [ -r "$CACERT" ]; } || usage "--cacert $CACERT is not a readable file"
  grep -q -e '-----BEGIN CERTIFICATE-----' -- "$CACERT" 2>/dev/null ||
    usage "--cacert file is not a PEM certificate bundle (no BEGIN CERTIFICATE line): $CACERT"
  CURL_TLS+=(--cacert "$(sc_native_path "$CACERT")")
fi
if [ -n "$CONNECT_TO" ]; then
  [[ "$CONNECT_TO" =~ ^[A-Za-z0-9.-]+:[0-9]{1,5}:[A-Za-z0-9.-]+:[0-9]{1,5}$ ]] ||
    usage "--connect-to must be <host>:<port>:<target host>:<port> (got '$CONNECT_TO')"
  hp="${BASE_URL#https://}"
  [[ "$hp" == *:* ]] || hp="$hp:443"
  [ "${CONNECT_TO%:*:*}" = "$hp" ] ||
    usage "--connect-to must start with the --base-url host and port ($hp), got '${CONNECT_TO%:*:*}'"
  CURL_TLS+=(--connect-to "$CONNECT_TO")
fi

WORK="$(mktemp -d)"
cleanup() { rm -rf "$WORK"; }
trap cleanup EXIT
np() { sc_native_path "$1"; }

fail_check() { # fail_check <name> <exit status> <evidence>
  sc_check "$1" FAIL "$(printf '%s' "$3" | tr '\n\r' '  ' | cut -c1-400)"
  printf '==> FAIL smoke check %s failed (exit %s)\n' "$1" "$2" >&2
  exit "$2"
}

# probe <path> <body file>: prints the HTTP status (000 on a transport error). No auth: the
# probes are public routes.
probe() {
  curl -sS "${CURL_TLS[@]+"${CURL_TLS[@]}"}" --proto '=https' --max-time 15 -o "$(np "$2")" -w '%{http_code}' "$BASE_URL$1" 2>"$WORK/curl.err" || true
}

sc_step "query smoke environment=$ENVIRONMENT base-url=$BASE_URL"
sc_load_outputs "$ENVIRONMENT"
sc_require_account
AUDIT_TABLE="$(sc_out '.dynamodb_table_names.value.audit')"
sc_info "audit table: $AUDIT_TABLE (region $AWS_REGION)"

# --- healthz ------------------------------------------------------------------------------
sc_step "healthz"
code="$(probe /healthz "$WORK/healthz.json")"
if [ "$code" != "200" ]; then
  fail_check healthz "$E_HEALTHZ" "GET /healthz -> $code $(cat "$WORK/curl.err" 2>/dev/null)"
fi
jq -e '.status == "ok"' "$WORK/healthz.json" >/dev/null 2>&1 ||
  fail_check healthz "$E_HEALTHZ" "GET /healthz -> 200 but the body is not {\"status\":\"ok\"}"
sc_check healthz PASS "GET /healthz -> 200"

# --- readyz -------------------------------------------------------------------------------
sc_step "readyz"
code="$(probe /readyz "$WORK/readyz.json")"
checks="$(jq -r '(.checks // {}) | to_entries | map("\(.key)=\(.value)") | join(",")' "$WORK/readyz.json" 2>/dev/null || true)"
if [ "$code" != "200" ]; then
  fail_check readyz "$E_READYZ" "GET /readyz -> $code checks=[${checks}] $(cat "$WORK/curl.err" 2>/dev/null)"
fi
jq -e '.status == "ready"
  and ((.checks // {}) | has("auth") and has("queryEngine") and has("graphStore"))
  and ([.checks[]] | all(. == "ok"))' "$WORK/readyz.json" >/dev/null 2>&1 ||
  fail_check readyz "$E_READYZ" "GET /readyz -> 200 but not ready with all checks ok: checks=[${checks}]"
sc_check readyz PASS "GET /readyz -> 200 checks=[${checks}]"

# --- query (exactly one request) ----------------------------------------------------------
sc_step "query"
RID="smoke-$(sc_utc_stamp)-$RANDOM"
jq -n --arg q "$QUESTION" '{question: $q, mode: "sync"}' >"$WORK/request.json"
# The auth header goes to curl on stdin, never on its command line.
code="$(printf 'header = "%s%s"\n' "$AUTH_HEADER" "$TOKEN" |
  curl -sS --config - "${CURL_TLS[@]+"${CURL_TLS[@]}"}" --proto '=https' --max-time 45 -X POST \
    -H 'Content-Type: application/json' -H "X-Request-Id: $RID" \
    --data-binary "@$(np "$WORK/request.json")" \
    -o "$(np "$WORK/query.json")" -w '%{http_code}' "$BASE_URL/v1/query" 2>"$WORK/curl.err")" || true
TOKEN=""
if [ "$code" != "200" ]; then
  ecode="$(jq -r '.error.code // empty' "$WORK/query.json" 2>/dev/null || true)"
  fail_check query "$E_QUERY" "POST /v1/query -> $code ${ecode:+error=$ecode }requestId=$RID $(cat "$WORK/curl.err" 2>/dev/null)"
fi
jq -e . "$WORK/query.json" >/dev/null 2>&1 || fail_check query "$E_QUERY" "POST /v1/query -> 200 but the body is not JSON"
QID="$(jq -r '.queryId // empty' "$WORK/query.json")"
[[ "$QID" =~ ^q-[0-9a-f]{32}$ ]] || fail_check query "$E_QUERY" "POST /v1/query -> 200 without a valid queryId"
got_rid="$(jq -r '.requestId // empty' "$WORK/query.json")"
[ "$got_rid" = "$RID" ] || fail_check query "$E_QUERY" "response requestId '$got_rid' is not the X-Request-Id sent ($RID)"
STATUS="$(jq -r '.status // empty' "$WORK/query.json")"
sc_check query PASS "POST /v1/query -> 200 queryId=$QID requestId=$RID status=$STATUS"

# --- citations ----------------------------------------------------------------------------
sc_step "citations"
counts="$(jq -r '"evidence=\(.evidence // [] | length) claims=\(.answer.claims // [] | length) presented=\(.answer.presentedClaims // "none")"' "$WORK/query.json")"
[ "$STATUS" = "answered" ] || fail_check citations "$E_CITATIONS" "status is '$STATUS', not answered ($counts)"
jq -e --arg q "$QID" '
  (.evidence | type == "array" and length > 0)
  and ([.evidence[].evidenceId] | all(type == "string" and test("^" + $q + "\\.[GS][1-9][0-9]{0,4}$")))
  and (.answer.claims | type == "array" and length > 0)
  and (.answer.presentedClaims == (.answer.claims | length))
  and ([.evidence[].evidenceId] as $ids
       | [.answer.claims[] | (.evidenceIds | type == "array" and length > 0)
            and all(.evidenceIds[]; . as $e | any($ids[]; . == $e))]
       | all)' "$WORK/query.json" >/dev/null 2>&1 ||
  fail_check citations "$E_CITATIONS" "the answer does not carry valid evidence citations ($counts)"
sc_check citations PASS "$counts"

# --- audit (one read-only GetItem) --------------------------------------------------------
sc_step "audit"
ref="$(jq -r '.provenance["audit.ref"] // empty' "$WORK/query.json")"
[ "$ref" = "audit:$QID" ] || fail_check audit "$E_AUDIT" "provenance audit.ref is '$ref', expected audit:$QID"
KEY="rag:$QID"
jq -n --arg k "$KEY" '{auditId: {S: $k}}' >"$WORK/key.json"
if ! aws dynamodb get-item --table-name "$AUDIT_TABLE" --key "file://$(np "$WORK/key.json")" \
  --consistent-read --projection-expression '#a, #p, #h' \
  --expression-attribute-names '{"#a":"auditId","#p":"payload","#h":"payloadSha256"}' \
  --output json >"$WORK/audit.json" 2>"$WORK/aws.err"; then
  fail_check audit "$E_AUDIT" "dynamodb get-item on $AUDIT_TABLE key auditId=$KEY failed: $(cat "$WORK/aws.err")"
fi
jq -e '.Item' "$WORK/audit.json" >/dev/null 2>&1 ||
  fail_check audit "$E_AUDIT" "no audit entry auditId=$KEY in $AUDIT_TABLE"
jq -e --arg k "$KEY" --arg q "$QID" --arg s "$STATUS" '
  .Item.auditId.S == $k
  and (.Item.payloadSha256.S | type == "string" and test("^[0-9a-f]{64}$"))
  and (.Item.payload.S | fromjson
       | .requestId == $q and .status == $s and (.evidenceIds | type == "array" and length > 0))' \
  "$WORK/audit.json" >/dev/null 2>&1 ||
  fail_check audit "$E_AUDIT" "audit entry auditId=$KEY does not match the answer (requestId, status or evidenceIds)"
sc_check audit PASS "auditId=$KEY in $AUDIT_TABLE"

printf '==> RESULT query smoke passed for %s (queryId=%s requestId=%s)\n' "$ENVIRONMENT" "$QID" "$RID"
