#!/usr/bin/env bash
# load-tests/experiment-d/run-load-d.sh: Experiment D, the query-api elasticity load test.
# Owner: experiment-engineer. WHO RUNS IT: the human, directly, from the human's own machine,
# against the dev load balancer (human decision D5, 2026-11-28). Not deploy-engineer, and no
# agent runs it against a live target. Agents run only the offline self-test (stub curl).
#
# Two phases, run in the order given by --phases (default: query):
#   query  POST /v1/query (sync mode) at each concurrency level in sequence (default levels 1 and
#          10 with 6 and 20 requests), one raw line per request. This is the REAL query path (planner and synthesis LLM
#          calls, one query embedding), at LOW volume: latency numbers come from this phase.
#   scale  GET /healthz (liveness only: no auth, no admission, no LLM, no embedding;
#          modules/services Application.scala:16 and :131-138, Http.scala:411-419) at a fixed
#          paced rate for a bounded time (the burst), then an idle period with a paced TRICKLE of
#          /healthz far below the target value (default 2/min, under 1 per target per minute at
#          3 tasks). The trickle keeps the ALB publishing RequestCountPerTarget datapoints: with
#          no requests at all the metric may have no datapoints, and the scale-in alarm may sit
#          in INSUFFICIENT_DATA and never scale in (INFERRED). SCALE EVIDENCE comes from this
#          phase only: the burst is sized to push RequestCountPerTarget above the target value,
#          the idle period is sized for scale-in. The ALB and ECS evidence itself is collected afterwards by the
#          infra-engineer collectors under scripts/evidence/, from the UTC phase windows this
#          runner records (raw/phases.tsv, run-end.json).
#
# The Experiment D window (human decision D1): dev keeps query_api_max_capacity = 1 and ingress
# off (infra/terraform/environments/dev.tfvars:77, :91-92). For the window only, the overlay
# infra/terraform/environments/dev.experiment-d.tfvars.example (infra-engineer; :73-76) raises
# query_api_max_capacity to 3 and opens ingress to one human-supplied /32. Policy (D2):
# ALBRequestCountPerTarget target tracking, scale-out cooldown 60 s, scale-in cooldown 120 s
# (modules/runtime/main.tf:398-399), target value var.query_api_requests_per_target (infra/terraform/variables.tf:604-607,
# default 20 requests per target per minute; dev.tfvars does not set it). The ALB forwards /*
# to query-api (modules/runtime/ingress.tf:135-150) and health-checks /readyz (:49-50), so the
# /healthz burst reaches the targets. MULTI-REPLICA LIMITATION: jobs, query records and
# idempotency keys are held in memory per replica (modules/services Stores.scala:52, :138, :185),
# the ALB has no stickiness, and the LLM and embedding spend caps count per process. With more than
# one replica, job, explain and evidence follow-ups and idempotency replays may reach a different
# replica. The query phase therefore uses sync mode only, no Idempotency-Key and no follow-up
# request, and depends on none of them.
#
# Usage:
#   run-load-d.sh --target <https://alb-host[:port]> --graph-run-id <run:hex64|run-hex64> [options]
#   run-load-d.sh --help
# Options (defaults in brackets):
#   --target URL              base URL of the load balancer, scheme and host only (no user info,
#                             path, query or fragment). https only, except http on a loopback host
#                             (the offline self-test). Requests use curl --proto =https (=http only
#                             for loopback), no redirects followed, no retries.
#   --graph-run-id ID         REQUIRED. The graph run the deployment serves
#                             (SCHOLARCHAIN_SERVICES_GRAPH_RUN_ID): run:<64 lower-case hex> or
#                             run-<64 lower-case hex> (core Ids.scala:143-145, :404-406). Recorded;
#                             not verified against the service (UNVERIFIED).
#   --phases LIST             query | scale | query,scale | scale,query [query]
#   --manifest FILE           the experiment manifest [load-tests/experiment-d/manifest.txt]. The
#                             runner refuses (exit 4) unless the INFERRED worst-case cost is <= its
#                             max_cost_usd, the planned counts are <= max_requests and
#                             scale_max_requests, and the planned run time (rounded up to whole
#                             minutes) is <= max_runtime_minutes.
#  query phase:
#   --levels LIST             concurrency levels, run in this order [1,10]. The 25 and 50 levels
#                             were dropped by the 8 USD cost decision (load-tests/README.md).
#   --requests SPEC           per-level request count: "auto" (= each level's concurrency, one
#                             request per worker), one integer for every level, or a comma list
#                             with one integer per level. Each count must be >= its level. [6,20];
#                             required whenever --levels is given.
#   --duration-s N            optional: also stop each level after N seconds (1..3600). The
#                             per-level counts stay the upper bound, so the cap check still holds.
#   --max-total-requests N    hard cap on query requests across ALL levels (1..26) [26]. The
#                             runner refuses to start (exit 4) if the planned total exceeds it.
#   --questions FILE          fixed question set [load-tests/experiment-d/questions.txt]
#   --token-env NAME          NAME of the environment variable holding the API token
#                             [SCHOLARCHAIN_API_TOKEN]; the name must contain TOKEN or KEY. The
#                             value is never printed or written. Not needed for --phases scale.
#   --auth-scheme S           bearer | api-key [bearer] (must match SCHOLARCHAIN_SERVICES_AUTH_SCHEME)
#   --max-time-s N            client timeout per query, seconds (1..600) [35]
#   --query-timeout-ms N      optional constraints.timeoutMs sent with each query (100..30000)
#   --pause-s N               pause between levels, seconds (0..3600) [10]
#  scale phase:
#   --scale-target-value N    the policy target value, requests per target per minute (1..1000)
#                             [20 = var.query_api_requests_per_target default]. Recorded, and used
#                             for the default rate.
#   --scale-rate-per-min N    paced /healthz request rate, all workers together (1..600)
#                             [6 x target value = 120]
#   --scale-duration-s N      burst length, seconds (1..1800) [900]
#   --scale-max-requests N    refuse (exit 4) if the burst (rate x duration / 60) plus the idle
#                             trickle (idle rate x idle s / 60) exceeds this (1..3600) [1860]
#   --scale-idle-s N          idle period after the burst, seconds (0..3600) [1800]
#   --scale-idle-rate-per-min N  paced /healthz trickle during the idle period, one sender
#                             (0..60, and below the target value) [2]; 0 = no request at all
#   --scale-workers N         parallel paced senders (1..16) [4]
#   --scale-max-time-s N      client timeout per /healthz request, seconds (1..30) [5]
#  common:
#   --out-root DIR            parent of run directories [load-tests/experiment-d/runs]
#   --connect-timeout-s N     client connect timeout, seconds (1..60) [5]
#   --cacert FILE             optional PEM CA bundle (or the pinned self-signed certificate) for
#                             the load balancer; must contain a BEGIN CERTIFICATE line. Passed to
#                             every curl call; its path and sha256 (never its contents) are printed
#                             by the dry run and recorded in run-record.json.
#   --connect-to SPEC         optional curl --connect-to HOST:PORT:CONNECT_HOST:CONNECT_PORT, passed
#                             to every curl call. HOST:PORT must be the --target host and port
#                             (443 for https, 80 for http, when the target names no port), so TLS
#                             verifies the target name while the connection goes to CONNECT_HOST:
#                             --target https://<name> --cacert <pem>
#                             --connect-to <name>:443:<alb dns>:443. Printed and recorded.
#   --run-id ID               optional explicit run ID, d-YYYYMMDDTHHMMSSZ[-suffix]; default is
#                             d-<UTC now>. An existing run directory is never reused.
#   --allow-not-ready         start even if GET /readyz is not 200 (the result is recorded)
#   --dry-run                 validate, print the plan and the INFERRED costs; no network, no files
#
# Exit status: 0 complete; 2 invalid arguments or environment; 4 plan over a cap or over the
#   manifest bounds (max_requests, scale_max_requests, max_cost_usd, max_runtime_minutes); 5 run directory exists; 6 /readyz not 200 (recorded); 7 collector failed;
#   130 interrupted; any other nonzero: an unexpected failure after the run directory was created
#   (recorded as status "failed" by the EXIT trap).
#
# Secrets: the variable named by --token-env is read into an unexported shell variable and
#   UNSET before any child process starts (before dirname, sha256sum, git, awk or date), so no
#   child inherits it. The token reaches curl only on curl's stdin as a config line (curl -K -), so
#   it is never in a command line, a file, a log or the raw output. /healthz and /readyz get no
#   token at all.
#
# Raw output (immutable): <out-root>/<run id>/ is created with mkdir (fails if it exists). From that
#   moment an EXIT trap guarantees, once, that run-end.json, raw/SHA256SUMS and RECORD-SHA256SUMS
#   are written and raw files made read-only, whatever ends the run.
#   run-record.json  the plan, written before the first request, then made read-only
#   raw/preflight.tsv, raw/phases.tsv, raw/levels.tsv, raw/requests-c<C>-w<W>.tsv,
#   raw/scale-w<W>.tsv (burst), raw/scale-idle-w0.tsv (idle trickle)  written once
#   raw/SHA256SUMS   sha256 of every raw file; then raw files are made read-only (chmod a-w;
#                    on Windows this sets the read-only attribute)
#   run-end.json     final status and the UTC start and end of every phase (the evidence windows);
#                    RECORD-SHA256SUMS covers run-record.json, run-end.json and raw/SHA256SUMS
#   derived/         written by collect-load-d.sh from raw/ only
# Response bodies are NOT kept: only the HTTP status and, for a non-200 query, the error code token.
#
# Requires: bash >= 4.4, curl, GNU date (%N), GNU sleep (fractions), awk, sort, sha256sum, git.
set -euo pipefail
export LC_ALL=C

die() { echo "run-load-d: $1" >&2; exit "${2:-2}"; }
is_int() { [[ "$1" =~ ^[0-9]{1,9}$ ]]; }

# ---- 0. Arguments (pure bash: no child process may start before the token is unset)
TARGET=""; GRAPH_RUN_ID=""; PHASES="query"; MANIFEST=""
# Query cap (human cost decision, 2026-11-28): INFERRED worst case, retries billed in full, <= 8 USD
# with the scale phase. 26 queries give 7.8087 USD; 27 would give 8.10. HARD_MAX_TOTAL equals the
# cap, so raising it needs a reviewed script change, not a flag.
LEVELS="1,10"; REQUESTS="6,20"; DURATION_S=""; MAX_TOTAL=26; HARD_MAX_TOTAL=26
QUESTIONS=""; OUT_ROOT=""; TOKEN_ENV="SCHOLARCHAIN_API_TOKEN"
AUTH_SCHEME="bearer"; MAX_TIME_S=35; CONNECT_TIMEOUT_S=5; QUERY_TIMEOUT_MS=""; PAUSE_S=10
SC_TARGET=20; SC_RATE=""; SC_DUR=900; SC_MAX=1860; SC_HARD_MAX=3600; SC_IDLE=1800; SC_WORKERS=4
SC_IDLE_RATE=2
SC_MAX_TIME=5
CACERT=""; CONNECT_TO=""; RUN_ID=""; ALLOW_NOT_READY=0; DRY_RUN=0; SHOW_HELP=0; LEVELS_SET=0; REQUESTS_SET=0
while [[ $# -gt 0 ]]; do
  case "$1" in
    --help|-h) SHOW_HELP=1; shift ;;
    --dry-run) DRY_RUN=1; shift ;;
    --allow-not-ready) ALLOW_NOT_READY=1; shift ;;
    --target|--graph-run-id|--phases|--manifest|--levels|--requests|--duration-s|--max-total-requests|--questions|--out-root|--token-env|--auth-scheme|--max-time-s|--connect-timeout-s|--query-timeout-ms|--pause-s|--scale-target-value|--scale-rate-per-min|--scale-duration-s|--scale-max-requests|--scale-idle-s|--scale-idle-rate-per-min|--scale-workers|--scale-max-time-s|--cacert|--connect-to|--run-id)
      [[ $# -ge 2 ]] || die "$1 needs a value"
      case "$1" in
        --target) TARGET="$2" ;; --graph-run-id) GRAPH_RUN_ID="$2" ;; --phases) PHASES="$2" ;;
        --manifest) MANIFEST="$2" ;; --levels) LEVELS="$2"; LEVELS_SET=1 ;; --requests) REQUESTS="$2"; REQUESTS_SET=1 ;;
        --duration-s) DURATION_S="$2" ;; --max-total-requests) MAX_TOTAL="$2" ;;
        --questions) QUESTIONS="$2" ;; --out-root) OUT_ROOT="$2" ;; --token-env) TOKEN_ENV="$2" ;;
        --auth-scheme) AUTH_SCHEME="$2" ;; --max-time-s) MAX_TIME_S="$2" ;;
        --connect-timeout-s) CONNECT_TIMEOUT_S="$2" ;; --query-timeout-ms) QUERY_TIMEOUT_MS="$2" ;;
        --pause-s) PAUSE_S="$2" ;; --scale-target-value) SC_TARGET="$2" ;;
        --scale-rate-per-min) SC_RATE="$2" ;; --scale-duration-s) SC_DUR="$2" ;;
        --scale-max-requests) SC_MAX="$2" ;; --scale-idle-s) SC_IDLE="$2" ;;
        --scale-workers) SC_WORKERS="$2" ;; --scale-max-time-s) SC_MAX_TIME="$2" ;;
        --scale-idle-rate-per-min) SC_IDLE_RATE="$2" ;;
        --cacert) CACERT="$2" ;; --connect-to) CONNECT_TO="$2" ;; --run-id) RUN_ID="$2" ;;
      esac
      shift 2 ;;
    *) die "unknown argument: $1 (see --help)" ;;
  esac
done

# ---- 0a. Token: read once into an unexported variable, then UNSET the original at once.
[[ "$TOKEN_ENV" =~ ^[A-Z][A-Z0-9_]{2,63}$ && "$TOKEN_ENV" =~ (TOKEN|KEY) ]] \
  || die "--token-env must be an environment variable NAME ([A-Z][A-Z0-9_]{2,63}) containing TOKEN or KEY"
# The runner's own variables (TOKEN holds the value, and is reset below) may not be the source.
[[ ! "$TOKEN_ENV" =~ ^TOKEN(_ENV|_STATE|_CFG)?$ ]] \
  || die "--token-env $TOKEN_ENV is a name the runner uses itself; put the token in another variable (default SCHOLARCHAIN_API_TOKEN)"
declare +x TOKEN
TOKEN="${!TOKEN_ENV:-}"
unset "$TOKEN_ENV" 2>/dev/null || export -n "$TOKEN_ENV"
TOKEN_STATE="valid"
if [[ -z "$TOKEN" ]]; then TOKEN_STATE="not set"
elif (( ${#TOKEN} < 16 )); then TOKEN_STATE="shorter than 16 characters"
elif [[ "$TOKEN" =~ [[:space:]] ]]; then TOKEN_STATE="contains whitespace"
fi

HERE="${BASH_SOURCE[0]%/*}"; [[ "$HERE" != "${BASH_SOURCE[0]}" ]] || HERE="."
HERE="$(cd "$HERE" && pwd -P)"
usage() { sed -n '2,/^set -euo/p' "$HERE/run-load-d.sh" | sed '$d' | sed 's/^# \{0,1\}//'; }
(( SHOW_HELP )) && { usage; exit 0; }
in_range() { is_int "$2" && (( 10#$2 >= $3 && 10#$2 <= $4 )) || die "$1 must be an integer in $3..$4, was '$2'"; }
jesc() { local s="$1"; s="${s//\\/\\\\}"; s="${s//\"/\\\"}"; printf '%s' "$s"; }
now_pair() { date -u '+%Y-%m-%dT%H:%M:%S.%3NZ %s%3N'; }
RUNNER_SHA="$(sha256sum "$HERE/run-load-d.sh" | cut -d' ' -f1)"
COLLECTOR="$HERE/collect-load-d.sh"
[[ -n "$MANIFEST" ]] || MANIFEST="$HERE/manifest.txt"
[[ -n "$QUESTIONS" ]] || QUESTIONS="$HERE/questions.txt"
[[ -n "$OUT_ROOT" ]] || OUT_ROOT="$HERE/runs"

# ---- INFERRED cost constants. List prices as recalled, no live lookup. Region ASSUMPTION: dev is
# us-east-2 (infra/terraform/environments/dev.tfvars:15); us-east-2 Fargate and ALB list prices are
# assumed equal to us-east-1 (INFERRED). Excluded from every figure (not estimated): NAT gateway
# data processing, S3 Vectors queries, DynamoDB audit writes, Neptune NCU, CloudWatch, data transfer.
PRICE_HAIKU_IN_PER_MTOK=1.00      # USD per million input tokens, Anthropic Haiku-class (INFERRED)
PRICE_HAIKU_OUT_PER_MTOK=5.00     # USD per million output tokens (INFERRED)
PRICE_VOYAGE_PER_MTOK=0.02        # USD per million embedding tokens, Voyage lite model (INFERRED)
PRICE_FARGATE_TASK_HOUR=0.024685  # 0.5 vCPU x 0.04048 + 1 GiB x 0.004445, x86 (INFERRED)
PRICE_ALB_HOUR=0.0225             # ALB hour (INFERRED)
PRICE_ALB_LCU_HOUR=0.008          # per LCU-hour; 1 LCU assumed (INFERRED)
# Per-query generation bounds from the code (load-tests/README.md, "Caps" and "Default cap"):
PLANNER_IN_TOKENS=957             # (1,272 system + <= 1,600 data bytes) / 3; data size INFERRED
SYNTH_IN_TOKENS=16675             # (2,023 system + <= 48,000 data bytes) / 3
IN_TOKENS_PER_QUERY=17700         # 957 + 16,675 = 17,632, rounded up (first attempts only)
OUT_TOKENS_PER_CALL=1500          # RagLimits.default.maxOutputTokens = max_tokens per HTTP call
LLM_STAGES=2                      # planner, synthesis (Planner.scala:413, Synthesis.scala:115)
LLM_MAX_ATTEMPTS=3                # BoundedLlm attempts per stage (RuntimeSettings.scala:105)
HTTP_ATTEMPTS=3                   # models.maxRetries 2 + 1 per complete (AnthropicLlm.scala:172)
EMBED_ATTEMPTS=3                  # Embedders.scala:130 (maxRetries + 1); 1 embed call per query INFERRED
MAX_MODEL_CALLS=300               # limits.maxModelCalls per process (hard: counted per HTTP attempt)
ASSUMED_MAX_TASKS=3               # max tasks in the Experiment D window (overlay, decision D1)
SCALE_ALLOWANCE_S=1200            # extra tasks billed after the requests: scale-in "roughly 15-17
                                  # minutes after the load drops" (modules/runtime/main.tf:385-386,
                                  # INFERRED there); 1200 s = 20 min (INFERRED)

# ---- 1. Phases, plan and caps (checked before anything else; nothing is created on refusal)
case "$PHASES" in query|scale|query,scale|scale,query) ;; *) die "--phases must be query, scale, query,scale or scale,query" ;; esac
HAS_QUERY=0; HAS_SCALE=0
[[ "$PHASES" == *query* ]] && HAS_QUERY=1
[[ "$PHASES" == *scale* ]] && HAS_SCALE=1
[[ "$GRAPH_RUN_ID" =~ ^run[:-][0-9a-f]{64}$ ]] \
  || die "--graph-run-id is required: run:<64 lower-case hex> or run-<64 lower-case hex>, was '${GRAPH_RUN_ID}'"
GRAPH_RUN_ID_NORM="run:${GRAPH_RUN_ID:4}"

# The default counts (6,20) belong to the default levels (1,10); other levels need their own.
(( LEVELS_SET == 0 || REQUESTS_SET == 1 )) \
  || die "--levels $LEVELS needs --requests (one count per level, \"auto\", or one integer); the default 6,20 belongs to the default levels 1,10"
IFS=',' read -r -a LV <<< "$LEVELS"
[[ ${#LV[@]} -ge 1 ]] || die "--levels is empty"
for c in "${LV[@]}"; do in_range "--levels entry" "$c" 1 "$HARD_MAX_TOTAL"; done
NL=${#LV[@]}
declare -a RQ
if [[ "$REQUESTS" == "auto" ]]; then
  for i in "${!LV[@]}"; do RQ[i]=$((10#${LV[i]})); done
elif is_int "$REQUESTS"; then
  for i in "${!LV[@]}"; do RQ[i]=$((10#$REQUESTS)); done
else
  IFS=',' read -r -a RQ <<< "$REQUESTS"
  [[ ${#RQ[@]} -eq $NL ]] || die "--requests needs one count per level ($NL), got ${#RQ[@]}"
fi
PLANNED=0; declare -A SEEN_LV=()
for i in "${!LV[@]}"; do
  in_range "--requests entry" "${RQ[i]}" 1 "$HARD_MAX_TOTAL"
  RQ[i]=$((10#${RQ[i]})); LV[i]=$((10#${LV[i]}))
  # Raw files and summary rows are keyed by the concurrency: a repeated level would overwrite them.
  [[ -z "${SEEN_LV[${LV[i]}]:-}" ]] || die "--levels entry ${LV[i]} is repeated; each level may appear once"
  SEEN_LV[${LV[i]}]=1
  (( RQ[i] >= LV[i] )) || die "level ${LV[i]} needs at least ${LV[i]} requests to reach its concurrency, got ${RQ[i]}"
  PLANNED=$(( PLANNED + RQ[i] ))
done
in_range "--max-total-requests" "$MAX_TOTAL" 1 "$HARD_MAX_TOTAL"
MAX_TOTAL=$((10#$MAX_TOTAL))
PLAN_TEXT="$(IFS='+'; printf '%s' "${RQ[*]}" | sed 's/+/ + /g') = $PLANNED"
if (( HAS_QUERY )) && (( PLANNED > MAX_TOTAL )); then
  die "REFUSED: planned total $PLAN_TEXT requests exceeds --max-total-requests $MAX_TOTAL. Raising the cap is a human decision (load-tests/README.md, \"Default cap\")." 4
fi
(( HAS_QUERY )) || PLANNED=0
[[ -z "$DURATION_S" ]] || in_range "--duration-s" "$DURATION_S" 1 3600
in_range "--max-time-s" "$MAX_TIME_S" 1 600
in_range "--connect-timeout-s" "$CONNECT_TIMEOUT_S" 1 60
in_range "--pause-s" "$PAUSE_S" 0 3600
[[ -z "$QUERY_TIMEOUT_MS" ]] || in_range "--query-timeout-ms" "$QUERY_TIMEOUT_MS" 100 30000

in_range "--scale-target-value" "$SC_TARGET" 1 1000; SC_TARGET=$((10#$SC_TARGET))
[[ -n "$SC_RATE" ]] || SC_RATE=$(( 6 * SC_TARGET ))
in_range "--scale-rate-per-min" "$SC_RATE" 1 600; SC_RATE=$((10#$SC_RATE))
in_range "--scale-duration-s" "$SC_DUR" 1 1800; SC_DUR=$((10#$SC_DUR))
in_range "--scale-max-requests" "$SC_MAX" 1 "$SC_HARD_MAX"; SC_MAX=$((10#$SC_MAX))
in_range "--scale-idle-s" "$SC_IDLE" 0 3600; SC_IDLE=$((10#$SC_IDLE))
in_range "--scale-workers" "$SC_WORKERS" 1 16; SC_WORKERS=$((10#$SC_WORKERS))
in_range "--scale-max-time-s" "$SC_MAX_TIME" 1 30; SC_MAX_TIME=$((10#$SC_MAX_TIME))
in_range "--scale-idle-rate-per-min" "$SC_IDLE_RATE" 0 60; SC_IDLE_RATE=$((10#$SC_IDLE_RATE))
# The trickle must stay below the target value even on ONE task, so it can never cause scale-out.
(( SC_IDLE_RATE < SC_TARGET )) \
  || die "--scale-idle-rate-per-min $SC_IDLE_RATE must be below --scale-target-value $SC_TARGET (the trickle must not drive scale-out)"
SC_PLANNED=0; SC_BURST=0; SC_IDLE_N=0
if (( HAS_SCALE )); then
  SC_BURST=$(( SC_RATE * SC_DUR / 60 ))
  (( SC_BURST >= 1 )) || die "scale phase: rate $SC_RATE/min x $SC_DUR s gives no request"
  SC_IDLE_N=$(( SC_IDLE_RATE * SC_IDLE / 60 ))
  SC_PLANNED=$(( SC_BURST + SC_IDLE_N ))
  if (( SC_PLANNED > SC_MAX )); then
    die "REFUSED: scale phase $SC_RATE/min x $SC_DUR s = $SC_BURST burst + $SC_IDLE_RATE/min x $SC_IDLE s = $SC_IDLE_N idle = $SC_PLANNED requests exceeds --scale-max-requests $SC_MAX." 4
  fi
fi
SC_INTERVAL_MS=$(( 60000 / SC_RATE ))
# Scale-out inference: with 1 task, RequestCountPerTarget = the client rate per minute; target
# tracking sets desired = ceil(tasks x metric / target) = ceil(rate / target) (INFERRED), so
# rate > 2 x target asks for 3 tasks and rate >= 3 x target keeps 3 tasks at or above target.
EXPECT_SCALE_OUT=false; (( SC_RATE > SC_TARGET )) && EXPECT_SCALE_OUT=true
EXPECT_MAX_TASKS=$(( (SC_RATE + SC_TARGET - 1) / SC_TARGET )); (( EXPECT_MAX_TASKS > ASSUMED_MAX_TASKS )) && EXPECT_MAX_TASKS=$ASSUMED_MAX_TASKS

# ---- 2. Target, auth settings, question set, manifest, tools
TARGET="${TARGET%/}"
[[ -n "$TARGET" ]] || die "--target is required"
if [[ "$TARGET" =~ ^https://[A-Za-z0-9.-]+(:[0-9]{1,5})?$ ]]; then PROTO="=https"
elif [[ "$TARGET" =~ ^http://(127\.0\.0\.1|localhost|\[::1\])(:[0-9]{1,5})?$ ]]; then PROTO="=http"
else
  die "--target must be https://<host>[:port] (http only on a loopback host), with no user info, path, query or fragment"
fi
case "$AUTH_SCHEME" in bearer) AUTH_HEADER="Authorization"; AUTH_PREFIX="Bearer " ;;
  api-key) AUTH_HEADER="X-Api-Key"; AUTH_PREFIX="" ;; *) die "--auth-scheme must be bearer or api-key" ;; esac
[[ -z "$CACERT" || -f "$CACERT" ]] || die "--cacert file not found"
CACERT_ABS=""; CACERT_SHA=""
if [[ -n "$CACERT" ]]; then
  grep -q -e '-----BEGIN CERTIFICATE-----' -- "$CACERT" 2>/dev/null \
    || die "--cacert file is not a PEM certificate bundle (no BEGIN CERTIFICATE line): $CACERT"
  CACERT_ABS="$(cd "$(dirname "$CACERT")" && pwd -P)/$(basename "$CACERT")"
  CACERT_SHA="$(sha256sum "$CACERT_ABS" | cut -d' ' -f1)"
fi
if [[ -n "$CONNECT_TO" ]]; then
  [[ "$CONNECT_TO" =~ ^([A-Za-z0-9.-]+):([0-9]{1,5}):([A-Za-z0-9.-]+):([0-9]{1,5})$ ]] \
    || die "--connect-to must be HOST:PORT:CONNECT_HOST:CONNECT_PORT (DNS name or IPv4, ports 1..65535), was '$CONNECT_TO'"
  ct_host="${BASH_REMATCH[1]}"; ct_port=$((10#${BASH_REMATCH[2]})); ct_cport=$((10#${BASH_REMATCH[4]}))
  (( ct_port >= 1 && ct_port <= 65535 && ct_cport >= 1 && ct_cport <= 65535 )) \
    || die "--connect-to ports must be in 1..65535, was '$CONNECT_TO'"
  t_hp="${TARGET#*://}"; t_host="${t_hp%%:*}"
  if [[ "$t_hp" == *:* ]]; then t_port=$((10#${t_hp##*:})); elif [[ "$PROTO" == "=https" ]]; then t_port=443; else t_port=80; fi
  [[ "${ct_host,,}" == "${t_host,,}" ]] && (( ct_port == t_port )) \
    || die "--connect-to $CONNECT_TO does not start with the --target host and port ($t_host:$t_port); curl would ignore it"
fi
[[ -f "$QUESTIONS" ]] || die "question set not found: $QUESTIONS"
QUESTIONS="$(cd "$(dirname "$QUESTIONS")" && pwd -P)/$(basename "$QUESTIONS")"
qerr="$(awk '/\r/ { print "line " NR ": carriage return (CRLF file)"; exit }
  /^#/ || /^$/ { next }
  length($0) > 500 { print "line " NR ": over 500 characters"; exit }
  /[^ -~]/ { print "line " NR ": not printable ASCII"; exit }' "$QUESTIONS")"
[[ -z "$qerr" ]] || die "question set refused: $qerr"
mapfile -t QS < <(awk '!/^#/ && !/^$/' "$QUESTIONS")
NQ=${#QS[@]}
(( NQ >= 1 )) || die "question set has no questions"
QSHA="$(sha256sum "$QUESTIONS" | cut -d' ' -f1)"
MAXQBYTES="$(awk '!/^#/ && !/^$/ { if (length($0) > m) m = length($0) } END { print m + 0 }' "$QUESTIONS")"
[[ -f "$MANIFEST" ]] || die "manifest not found: $MANIFEST"
MANIFEST="$(cd "$(dirname "$MANIFEST")" && pwd -P)/$(basename "$MANIFEST")"
mfield() { awk -v k="$1" 'index($0, k ": ") == 1 { v = substr($0, length(k) + 3); gsub(/[ \t\r]+$/, "", v); print v; exit }' "$MANIFEST"; }
M_MAX_COST="$(mfield max_cost_usd)"; M_MAX_REQ="$(mfield max_requests)"; M_SC_MAX="$(mfield scale_max_requests)"
[[ "$M_MAX_COST" =~ ^[0-9]{1,6}(\.[0-9]{1,2})?$ ]] || die "manifest $MANIFEST has no numeric max_cost_usd (the stated worst-case bound)"
is_int "$M_MAX_REQ" || die "manifest $MANIFEST has no integer max_requests"
is_int "$M_SC_MAX" || die "manifest $MANIFEST has no integer scale_max_requests"
M_MAX_RT="$(mfield max_runtime_minutes)"
is_int "$M_MAX_RT" || die "manifest $MANIFEST has no integer max_runtime_minutes"
MSHA="$(sha256sum "$MANIFEST" | cut -d' ' -f1)"
for t in curl date awk sort sha256sum git sleep; do command -v "$t" >/dev/null 2>&1 || die "required tool not found: $t"; done
[[ "$(date -u +%3N)" =~ ^[0-9]{3}$ ]] || die "GNU date with %N is required (millisecond timestamps)"
REPO="$(git -C "$HERE" rev-parse --show-toplevel 2>/dev/null)" || die "not inside a git checkout: the run record needs the commit"
REPO="$(cd "$REPO" && pwd -P)"
# The recorded and printed pem path (review NIT, Phase 17): repo-relative inside the repository,
# else "~/..." under $HOME, so no local username reaches committed evidence. caCertSha256 is the
# identity; curl itself is still given the absolute path. Comparison is case-insensitive (Windows).
CACERT_REC=""
if [[ -n "$CACERT_ABS" ]]; then
  CACERT_REC="$CACERT_ABS"
  HOME_P="$( [[ -n "${HOME:-}" ]] && cd "$HOME" 2>/dev/null && pwd -P || true)"
  if [[ "${CACERT_ABS,,}" == "${REPO,,}"/* ]]; then CACERT_REC="${CACERT_ABS:${#REPO}+1}"
  elif [[ -n "$HOME_P" && "$HOME_P" != "/" && "${CACERT_ABS,,}" == "${HOME_P,,}"/* ]]; then
    CACERT_REC="~/${CACERT_ABS:${#HOME_P}+1}"
  fi
fi
COMMIT="$(git -C "$REPO" rev-parse HEAD)"
# Run directories under load-tests/experiment-d/runs are this runner's own output: not counted.
DIRTY="$(git -C "$REPO" status --porcelain -- . ':(exclude)load-tests/experiment-d/runs' 2>/dev/null | awk 'END { print NR }')"

# ---- 3. INFERRED costs (arithmetic printed; see load-tests/README.md)
Q_PLAN_S=0
if (( HAS_QUERY )); then
  for i in "${!LV[@]}"; do
    rounds=$(( (RQ[i] + LV[i] - 1) / LV[i] ))
    lvl_s=$(( rounds * MAX_TIME_S ))
    [[ -n "$DURATION_S" ]] && (( DURATION_S + MAX_TIME_S < lvl_s )) && lvl_s=$(( DURATION_S + MAX_TIME_S ))
    Q_PLAN_S=$(( Q_PLAN_S + lvl_s ))
  done
  Q_PLAN_S=$(( Q_PLAN_S + PAUSE_S * (NL - 1) ))
fi
# Planned wall time (enforced against the manifest max_runtime_minutes): /readyz preflight
# (--max-time 10), query levels and pauses, burst + its last request, idle + its last trickle
# request. Billed time (costs) adds SCALE_ALLOWANCE_S to each phase for the scale-in tail.
S_PLAN_S=0
if (( HAS_SCALE )); then S_PLAN_S=$(( SC_DUR + SC_MAX_TIME + SC_IDLE )); (( SC_IDLE_N > 0 )) && S_PLAN_S=$(( S_PLAN_S + SC_MAX_TIME )); fi
PLAN_RUN_S=$(( 10 + Q_PLAN_S + S_PLAN_S )); PLAN_RUN_MIN=$(( (PLAN_RUN_S + 59) / 60 ))
Q_RUN_S=0; (( HAS_QUERY )) && Q_RUN_S=$(( Q_PLAN_S + SCALE_ALLOWANCE_S ))
S_RUN_S=0; (( HAS_SCALE )) && S_RUN_S=$(( S_PLAN_S + SCALE_ALLOWANCE_S ))
COST_TEXT="$(awk -v n="$PLANNED" -v it="$IN_TOKENS_PER_QUERY" -v oc="$OUT_TOKENS_PER_CALL" \
  -v st="$LLM_STAGES" -v la="$LLM_MAX_ATTEMPTS" -v ha="$HTTP_ATTEMPTS" -v ea="$EMBED_ATTEMPTS" \
  -v sy="$SYNTH_IN_TOKENS" -v mc="$MAX_MODEL_CALLS" \
  -v qb="$MAXQBYTES" -v pin="$PRICE_HAIKU_IN_PER_MTOK" -v pout="$PRICE_HAIKU_OUT_PER_MTOK" \
  -v pv="$PRICE_VOYAGE_PER_MTOK" -v pf="$PRICE_FARGATE_TASK_HOUR" -v pa="$PRICE_ALB_HOUR" \
  -v pl="$PRICE_ALB_LCU_HOUR" -v tasks="$ASSUMED_MAX_TASKS" -v qs="$Q_RUN_S" -v ss="$S_RUN_S" \
  -v sn="$SC_PLANNED" -v sb="$SC_BURST" -v si="$SC_IDLE_N" 'BEGIN {
    et = int((qb + 2) / 3)
    qh = qs / 3600; qf = tasks * qh * pf; qa = qh * (pa + pl)
    sh = ss / 3600; sf = tasks * sh * pf; sa = sh * (pa + pl)
    # first attempt only
    gi = n * it * pin / 1e6; go = n * st * oc * pout / 1e6; ge = n * et * pv / 1e6
    first = gi + go + ge + qf + qa
    # worst case: every stage uses all BoundedLlm attempts, every complete all HTTP attempts, and
    # every HTTP attempt is billed in full (INFERRED: a timed-out attempt may still be billed)
    k = la * ha
    wi = n * k * it * pin / 1e6; wo = n * st * k * oc * pout / 1e6; we = n * ea * et * pv / 1e6
    qworst = wi + wo + we + qf + qa
    capb = tasks * mc * (sy * pin + oc * pout) / 1e6
    scale = sf + sa
    printf "INFERRED costs (prices INFERRED, no live lookup; us-east-2 assumed = us-east-1 prices;\n"
    printf "  excluded: NAT data processing, S3 Vectors queries, DynamoDB audit writes, Neptune NCU):\n"
    printf "query phase, %d requests, FIRST ATTEMPT ONLY (not an upper bound):\n", n
    printf "  generation input  %d x %d tokens x %.2f USD/MTok = %.4f USD\n", n, it, pin, gi
    printf "  generation output %d x %d calls x %d tokens x %.2f USD/MTok = %.4f USD\n", n, st, oc, pout, go
    printf "  embedding         %d x %d tokens x %.2f USD/MTok = %.6f USD\n", n, et, pv, ge
    printf "  Fargate           %d tasks x %.4f h x %.6f USD/task-h = %.4f USD\n", tasks, qh, pf, qf
    printf "  ALB               %.4f h x (%.4f + %.4f x 1 LCU) USD/h = %.4f USD\n", qh, pa, pl, qa
    printf "  first-attempt total %.4f USD (query run time bound %d s)\n", first, qs
    printf "query phase, %d requests, WORST CASE (%d BoundedLlm attempts x %d HTTP attempts = %d billed calls per stage):\n", n, la, ha, k
    printf "  (input tokens = UTF-8 bytes / 3, the service estimate: an upper bound for ASCII English text only, INFERRED)\n"
    printf "  generation input  %d x %d x %d tokens x %.2f USD/MTok = %.4f USD\n", n, k, it, pin, wi
    printf "  generation output %d x %d stages x %d x %d tokens x %.2f USD/MTok = %.4f USD\n", n, st, k, oc, pout, wo
    printf "  embedding         %d x %d attempts x %d tokens x %.2f USD/MTok = %.6f USD\n", n, ea, et, pv, we
    printf "  Fargate + ALB     %.4f + %.4f USD (as above)\n", qf, qa
    printf "  worst-case total  %.4f USD\n", qworst
    printf "  (process-cap bound, valid ONLY if no task is replaced during the run: %d tasks x %d calls x\n", tasks, mc
    printf "   (%d x %.2f + %d x %.2f)/1e6 = %.4f USD; a replaced task gets a fresh budget, so the per-request\n", sy, pin, oc, pout, capb
    printf "   worst case above is the binding bound)\n"
    printf "scale phase, %d GET /healthz requests = %d burst + %d idle trickle (no LLM, no embedding; within 1 LCU, INFERRED):\n", sn, sb, si
    printf "  Fargate           %d tasks x %.4f h x %.6f USD/task-h = %.4f USD\n", tasks, sh, pf, sf
    printf "  ALB               %.4f h x (%.4f + %.4f x 1 LCU) USD/h = %.4f USD (scale run time bound %d s)\n", sh, pa, pl, sa, ss
    printf "  scale total       %.4f USD\n", scale
    printf "WORST-CASE TOTAL    %.4f USD; first-attempt total %.4f USD\n", qworst + scale, first + scale
    printf "COST_FIRST=%.4f\nCOST_QWORST=%.4f\nCOST_SCALE=%.4f\nCOST_WORST=%.4f\nCOST_CAPB=%.4f\n", first + scale, qworst, scale, qworst + scale, capb }')"
cval() { printf '%s\n' "$COST_TEXT" | awk -F= -v k="$1" '$1 == k { print $2 }'; }
COST_FIRST="$(cval COST_FIRST)"; COST_QWORST="$(cval COST_QWORST)"; COST_SCALE="$(cval COST_SCALE)"
COST_WORST="$(cval COST_WORST)"; COST_CAPB="$(cval COST_CAPB)"
COST_TEXT="$(printf '%s\n' "$COST_TEXT" | awk '!/^COST_[A-Z]+=/')"

echo "run-load-d: plan: phases $PHASES; graph run $GRAPH_RUN_ID; target $TARGET; commit $COMMIT (dirty paths: $DIRTY); manifest sha256 $MSHA"
(( HAS_QUERY )) && echo "run-load-d: query phase: POST /v1/query sync; levels ${LV[*]}; requests $PLAN_TEXT (cap $MAX_TOTAL, manifest max_requests $M_MAX_REQ); duration ${DURATION_S:-none}; questions $NQ (sha256 $QSHA); token env $TOKEN_ENV: $TOKEN_STATE"
(( HAS_SCALE )) && echo "run-load-d: scale phase: GET /healthz (no auth, no LLM); burst $SC_RATE/min for $SC_DUR s = $SC_BURST requests, $SC_WORKERS workers, then idle $SC_IDLE s with a $SC_IDLE_RATE/min trickle = $SC_IDLE_N requests; total $SC_PLANNED (cap $SC_MAX, manifest scale_max_requests $M_SC_MAX); target value $SC_TARGET/target/min; scale-out expected: $EXPECT_SCALE_OUT (ceil($SC_RATE / $SC_TARGET) capped at $ASSUMED_MAX_TASKS = $EXPECT_MAX_TASKS tasks, INFERRED)"
if [[ -n "$CACERT" || -n "$CONNECT_TO" ]]; then
  echo "run-load-d: tls: cacert ${CACERT_REC:-none}${CACERT_SHA:+ (sha256 $CACERT_SHA)}; connect-to ${CONNECT_TO:-none} (passed to every curl call)"
fi
printf '%s\n' "$COST_TEXT"
echo "run-load-d: planned run time $PLAN_RUN_S s = $PLAN_RUN_MIN min (preflight 10 s + query $Q_PLAN_S s + scale $S_PLAN_S s; manifest max_runtime_minutes $M_MAX_RT)"
(( PLAN_RUN_MIN > 10#$M_MAX_RT )) && die "REFUSED: planned run time $PLAN_RUN_MIN min exceeds the manifest max_runtime_minutes $M_MAX_RT." 4
(( HAS_QUERY )) && (( PLANNED > 10#$M_MAX_REQ )) && die "REFUSED: planned $PLANNED query requests exceed the manifest max_requests $M_MAX_REQ." 4
(( HAS_SCALE )) && (( SC_PLANNED > 10#$M_SC_MAX )) && die "REFUSED: planned $SC_PLANNED scale requests exceed the manifest scale_max_requests $M_SC_MAX." 4
awk -v w="$COST_WORST" -v m="$M_MAX_COST" 'BEGIN { exit !(w <= m) }' \
  || die "REFUSED: INFERRED worst-case cost $COST_WORST USD exceeds the manifest max_cost_usd $M_MAX_COST. Raising it is a human decision (load-tests/README.md, \"Default cap\")." 4
if (( DRY_RUN )); then echo "run-load-d: DRY-RUN: nothing sent, nothing written"; exit 0; fi
(( HAS_QUERY == 0 )) || [[ "$TOKEN_STATE" == "valid" ]] || die "the variable $TOKEN_ENV is $TOKEN_STATE; refusing to start"
TOKEN_CFG="${TOKEN//\\/\\\\}"; TOKEN_CFG="${TOKEN_CFG//\"/\\\"}"
auth_config() { printf 'header = "%s: %s%s"\n' "$AUTH_HEADER" "$AUTH_PREFIX" "$TOKEN_CFG"; }

# ---- 4. Run directory (never reused). From mkdir on, the EXIT trap finalizes exactly once.
if [[ -z "$RUN_ID" ]]; then RUN_ID="d-$(date -u +%Y%m%dT%H%M%SZ)"; fi
[[ "$RUN_ID" =~ ^d-[0-9]{8}T[0-9]{6}Z(-[A-Za-z0-9]{1,16})?$ ]] || die "--run-id must be d-YYYYMMDDTHHMMSSZ[-suffix]"
mkdir -p "$OUT_ROOT"
OUT_ROOT="$(cd "$OUT_ROOT" && pwd -P)"
RUN_DIR="$OUT_ROOT/$RUN_ID"
[[ ! -e "$RUN_DIR" ]] || die "REFUSED: run directory exists, never overwritten: $RUN_DIR" 5
mkdir "$RUN_DIR" 2>/dev/null || die "REFUSED: run directory exists or cannot be created: $RUN_DIR" 5

RAW="$RUN_DIR/raw"; WORK=""
STATUS="failed"; EXIT_CODE=1; FINALIZED=0
CUR_LEVEL=""; CUR_PLANNED=""; CUR_START=""; CUR_PHASE=""; CUR_PHASE_PLANNED=""; CUR_PHASE_START=""
PIDS=(); SLEEP_PID=""
# Interruptible sleep: a foreground sleep would hold off the INT/TERM trap until it ended (up to
# --pause-s or --scale-idle-s); the builtin wait returns as soon as a trapped signal arrives.
isleep() { sleep "$1" & SLEEP_PID=$!; wait "$SLEEP_PID" 2>/dev/null || true; SLEEP_PID=""; }
stop_children() { # kill workers and any pending isleep, then reap them (never waits on a long sleep)
  [[ -n "$SLEEP_PID" ]] && kill "$SLEEP_PID" 2>/dev/null; SLEEP_PID=""
  ((${#PIDS[@]})) && kill "${PIDS[@]}" 2>/dev/null; wait 2>/dev/null; PIDS=()
  return 0
}
finalize() { # best effort, exactly once, whatever ended the run
  local -; set +e
  (( FINALIZED )) && return 0
  FINALIZED=1
  local endp f; endp="$(now_pair)"
  mkdir -p "$RAW"
  if [[ -n "$CUR_LEVEL" && -f "$RAW/levels.tsv" ]]; then
    printf '%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\n' "$CUR_LEVEL" "$CUR_PLANNED" "${DURATION_S:--}" \
      "${CUR_START% *}" "${endp% *}" "${CUR_START#* }" "${endp#* }" "$STATUS" >> "$RAW/levels.tsv"
    CUR_LEVEL=""
  fi
  if [[ -n "$CUR_PHASE" && -f "$RAW/phases.tsv" ]]; then
    printf '%s\t%s\t%s\t%s\t%s\t%s\t%s\n' "$CUR_PHASE" "$CUR_PHASE_PLANNED" "${CUR_PHASE_START% *}" \
      "${endp% *}" "${CUR_PHASE_START#* }" "${endp#* }" "$STATUS" >> "$RAW/phases.tsv"
    CUR_PHASE=""
  fi
  [[ -n "$WORK" ]] && rm -rf "$WORK"
  local files=()
  for f in "$RAW"/*; do [[ -f "$f" && "${f##*/}" != "SHA256SUMS" ]] && files+=("${f##*/}"); done
  if (( ${#files[@]} )); then (cd "$RAW" && sha256sum -- "${files[@]}" > SHA256SUMS); else : > "$RAW/SHA256SUMS"; fi
  chmod a-w "$RAW"/* 2>/dev/null
  local phases_json="" win_start="null" win_end="null"
  if [[ -f "$RAW/phases.tsv" ]]; then
    phases_json="$(awk -F'\t' '!/^#/ && NF >= 7 { printf "%s\n    {\"phase\": \"%s\", \"planned\": %s, \"startUtc\": \"%s\", \"endUtc\": \"%s\", \"status\": \"%s\"}", (n++ ? "," : ""), $1, $2, $3, $4, $7 }' "$RAW/phases.tsv")"
    win_start="$(awk -F'\t' '!/^#/ && NF >= 7 { print "\"" $3 "\""; exit }' "$RAW/phases.tsv")"
    win_end="$(awk -F'\t' '!/^#/ && NF >= 7 { e = "\"" $4 "\"" } END { print e }' "$RAW/phases.tsv")"
    [[ -n "$win_start" ]] || win_start="null"; [[ -n "$win_end" ]] || win_end="null"
  fi
  cat > "$RUN_DIR/run-end.json" <<EOF
{
  "runId": "$RUN_ID",
  "status": "$STATUS",
  "exitCode": $EXIT_CODE,
  "endedUtc": "${endp% *}",
  "phases": [${phases_json}
  ],
  "evidenceWindowUtc": {"start": $win_start, "end": $win_end},
  "evidenceNote": "Pass each phase's startUtc/endUtc to the scripts/evidence collectors (ECS desired/running counts, service events, ALB RequestCountPerTarget). Scale evidence comes only from the scale phase (GET /healthz, no LLM); latency comes only from the query phase (real query path, low volume).",
  "rawSha256Sums": "raw/SHA256SUMS"
}
EOF
  chmod a-w "$RUN_DIR/run-end.json" 2>/dev/null
  local recs=()
  for f in run-record.json run-end.json raw/SHA256SUMS; do [[ -f "$RUN_DIR/$f" ]] && recs+=("$f"); done
  (cd "$RUN_DIR" && sha256sum "${recs[@]}" > RECORD-SHA256SUMS)
  chmod a-w "$RUN_DIR/RECORD-SHA256SUMS" 2>/dev/null
  return 0
}
on_exit() {
  local rc=$?
  if (( ! FINALIZED )); then
    stop_children
    STATUS="failed"; EXIT_CODE=$rc; (( EXIT_CODE == 0 )) && EXIT_CODE=1
    finalize
    echo "run-load-d: FAILED (exit $rc) after the run directory was created; partial raw output kept and hashed in $RUN_DIR" >&2
  fi
}
on_signal() {
  trap - INT TERM
  stop_children
  STATUS="interrupted"; EXIT_CODE=130
  finalize
  echo "run-load-d: INTERRUPTED; partial raw output kept in $RUN_DIR" >&2
  exit 130
}
trap on_exit EXIT
trap on_signal INT TERM

mkdir "$RAW"
printf '#phase\tplanned\tstart_utc\tend_utc\tstart_ms\tend_ms\tstatus\n' > "$RAW/phases.tsv"
printf '#level\tplanned\tduration_s\tstart_utc\tend_utc\tstart_ms\tend_ms\tstatus\n' > "$RAW/levels.tsv"
WORK="$(mktemp -d)"
STARTED="$(now_pair)"; STARTED_UTC="${STARTED% *}"

lv_json="$(IFS=','; echo "${LV[*]}")"; rq_json="$(IFS=','; echo "${RQ[*]}")"
ph_json="\"${PHASES//,/\", \"}\""
cat > "$RUN_DIR/run-record.json" <<EOF
{
  "experiment": "experiment-d-query-api-load",
  "manifest": "$(jesc "${MANIFEST#"$REPO"/}")",
  "manifestSha256": "$MSHA",
  "manifestMaxCostUsd": $M_MAX_COST,
  "manifestMaxRequests": $M_MAX_REQ,
  "manifestScaleMaxRequests": $M_SC_MAX,
  "manifestMaxRuntimeMinutes": $M_MAX_RT,
  "plannedRunS": $PLAN_RUN_S,
  "runId": "$RUN_ID",
  "startedUtc": "$STARTED_UTC",
  "runBy": "human (decision D5, 2026-11-28)",
  "target": "$(jesc "$TARGET")",
  "graphRunId": "$GRAPH_RUN_ID",
  "graphRunIdNormalized": "$GRAPH_RUN_ID_NORM",
  "graphRunIdVerified": false,
  "phasesPlanned": [$ph_json],
  "gitCommit": "$COMMIT",
  "gitDirtyPaths": $DIRTY,
  "gitDirtyExcludes": "load-tests/experiment-d/runs",
  "runnerSha256": "$RUNNER_SHA",
  "collectorSha256": "$(sha256sum "$COLLECTOR" | cut -d' ' -f1)",
  "connectTimeoutS": $CONNECT_TIMEOUT_S,
  "curlProto": "$PROTO",
  "caCertGiven": $([[ -n "$CACERT" ]] && echo true || echo false),
  "caCertPath": $([[ -n "$CACERT" ]] && printf '"%s"' "$(jesc "$CACERT_REC")" || echo null),
  "caCertSha256": $([[ -n "$CACERT" ]] && printf '"%s"' "$CACERT_SHA" || echo null),
  "connectTo": $([[ -n "$CONNECT_TO" ]] && printf '"%s"' "$CONNECT_TO" || echo null),
  "allowNotReady": $([[ $ALLOW_NOT_READY -eq 1 ]] && echo true || echo false),
  "client": "$(jesc "$(uname -s) $(curl --version 2>/dev/null | head -n 1)")",
  "query": {
    "included": $([[ $HAS_QUERY -eq 1 ]] && echo true || echo false),
    "endpoint": "POST /v1/query (mode sync; no Idempotency-Key; no job, explain or evidence follow-up)",
    "questionSet": "$(jesc "${QUESTIONS#"$REPO"/}")",
    "questionSetSha256": "$QSHA",
    "questionCount": $NQ,
    "levels": [$lv_json],
    "requestsPerLevel": [$rq_json],
    "plannedTotal": $PLANNED,
    "maxTotalRequests": $MAX_TOTAL,
    "durationSPerLevel": ${DURATION_S:-null},
    "maxTimeS": $MAX_TIME_S,
    "queryTimeoutMs": ${QUERY_TIMEOUT_MS:-null},
    "pauseS": $PAUSE_S,
    "authScheme": "$AUTH_SCHEME",
    "tokenEnvVarName": "$TOKEN_ENV"
  },
  "scale": {
    "included": $([[ $HAS_SCALE -eq 1 ]] && echo true || echo false),
    "endpoint": "GET /healthz (liveness; no auth, no admission, no LLM, no embedding)",
    "targetValuePerTargetPerMin": $SC_TARGET,
    "ratePerMin": $SC_RATE,
    "intervalMs": $SC_INTERVAL_MS,
    "burstDurationS": $SC_DUR,
    "plannedRequests": $SC_PLANNED,
    "burstRequests": $SC_BURST,
    "idleRatePerMin": $SC_IDLE_RATE,
    "idleRequests": $SC_IDLE_N,
    "maxRequests": $SC_MAX,
    "idleS": $SC_IDLE,
    "workers": $SC_WORKERS,
    "maxTimeS": $SC_MAX_TIME,
    "retries": 0,
    "followRedirects": false,
    "scaleOutExpectedInferred": $EXPECT_SCALE_OUT,
    "expectedMaxTasksInferred": $EXPECT_MAX_TASKS
  },
  "multiReplicaNote": "Jobs, query records and idempotency keys are in memory per replica (Stores.scala:52/:138/:185); the ALB has no stickiness; LLM and embedding spend caps are per process. With more than one replica, follow-ups and idempotency replays may reach another replica; the query phase depends on none of them.",
  "inferredCostFirstAttemptUsd": $COST_FIRST,
  "inferredCostQueryWorstCaseUsd": $COST_QWORST,
  "inferredCostScalePhaseUsd": $COST_SCALE,
  "inferredCostWorstCaseUsd": $COST_WORST,
  "inferredCostProcessCapBoundUsd": $COST_CAPB,
  "inferredCostNote": "INFERRED list prices, no live lookup; us-east-2 assumed equal to us-east-1; worst case = every stage at 3 BoundedLlm attempts x 3 HTTP attempts, each billed; the process-cap bound holds only if no task is replaced; excluded: NAT data processing, S3 Vectors queries, DynamoDB audit writes, Neptune NCU; arithmetic in load-tests/README.md"
}
EOF
chmod a-w "$RUN_DIR/run-record.json" 2>/dev/null || true

# Request bodies (question text only; built from the fixed question set).
for qi in "${!QS[@]}"; do
  q="${QS[qi]//\\/\\\\}"; q="${q//\"/\\\"}"
  if [[ -n "$QUERY_TIMEOUT_MS" ]]; then
    printf '{"question":"%s","mode":"sync","constraints":{"timeoutMs":%d}}' "$q" "$QUERY_TIMEOUT_MS" > "$WORK/body-$qi.json"
  else
    printf '{"question":"%s","mode":"sync"}' "$q" > "$WORK/body-$qi.json"
  fi
done

# TLS arguments for every curl call (readyz, query, healthz); empty by default.
CA_ARGS=(); [[ -z "$CACERT" ]] || CA_ARGS=(--cacert "$CACERT_ABS")
[[ -z "$CONNECT_TO" ]] || CA_ARGS+=(--connect-to "$CONNECT_TO")
STATUS="running"; EXIT_CODE=0

phase_begin() { CUR_PHASE="$1"; CUR_PHASE_PLANNED="$2"; CUR_PHASE_START="$(now_pair)"; echo "run-load-d: phase $1: started ${CUR_PHASE_START% *}"; }
phase_end() {
  local endp; endp="$(now_pair)"
  printf '%s\t%s\t%s\t%s\t%s\t%s\t%s\n' "$CUR_PHASE" "$CUR_PHASE_PLANNED" "${CUR_PHASE_START% *}" \
    "${endp% *}" "${CUR_PHASE_START#* }" "${endp#* }" "complete" >> "$RAW/phases.tsv"
  echo "run-load-d: phase $CUR_PHASE: ended ${endp% *}"
  CUR_PHASE=""
}

# ---- 5. Preflight: GET /readyz (no auth, no model spend), recorded
pf="$(now_pair)"; pf_rc=0
pf_code="$(curl -s -o "$WORK/readyz" -w '%{http_code}' --max-time 10 --connect-timeout "$CONNECT_TIMEOUT_S" \
  --proto "$PROTO" "${CA_ARGS[@]}" "$TARGET/readyz" 2>/dev/null)" || pf_rc=$?
pf_body="$(head -c 512 "$WORK/readyz" 2>/dev/null | tr -d '\t\r\n' || true)"
printf '#utc\tcurl_exit\thttp_code\tbody\n%s\t%s\t%s\t%s\n' "${pf% *}" "$pf_rc" "${pf_code:-000}" "$pf_body" > "$RAW/preflight.tsv"
if [[ "$pf_code" != "200" && $ALLOW_NOT_READY -eq 0 ]]; then
  STATUS="refused-not-ready"; EXIT_CODE=6; finalize
  die "REFUSED: GET /readyz answered '${pf_code:-000}' (curl exit $pf_rc); recorded in $RAW/preflight.tsv" 6
fi

# ---- 6. Query phase: levels
worker() { # <level> <worker> <count> <seq offset> <deadline ms or empty>
  set +e
  local C="$1" w="$2" N="$3" off="$4" dl="$5" s out rc t0 t1 code tt ecode qi rid f
  f="$RAW/requests-c$C-w$w.tsv"
  printf '#level\tworker\tseq\tquestion_idx\trequest_id\tstart_utc\tend_utc\tstart_ms\tend_ms\tcurl_exit\thttp_code\ttime_total_s\terror_code\n' > "$f"
  for (( s = w; s < N; s += C )); do
    t0="$(now_pair)"
    [[ -n "$dl" ]] && (( ${t0#* } >= dl )) && break
    qi=$(( (off + s) % NQ )); rid="$RUN_ID-c$C-$s"; rc=0
    out="$(auth_config | curl -s -K - -X POST -H 'Content-Type: application/json' -H "X-Request-Id: $rid" \
      --data-binary "@$WORK/body-$qi.json" -o "$WORK/resp-c$C-w$w" -w '%{http_code}\t%{time_total}' \
      --max-time "$MAX_TIME_S" --connect-timeout "$CONNECT_TIMEOUT_S" --proto "$PROTO" \
      "${CA_ARGS[@]}" "$TARGET/v1/query" 2>/dev/null)" || rc=$?
    t1="$(now_pair)"
    code="${out%%$'\t'*}"; tt="${out#*$'\t'}"
    [[ "$code" =~ ^[0-9]{3}$ ]] || code="000"
    [[ "$tt" =~ ^[0-9]+(\.[0-9]+)?$ ]] || tt="-1"
    ecode="-"
    if [[ "$code" != "200" && -f "$WORK/resp-c$C-w$w" ]]; then
      ecode="$(head -c 4096 "$WORK/resp-c$C-w$w" | grep -o '"code" *: *"[a-z_]*"' | head -n 1 | sed 's/.*"\([a-z_]*\)"$/\1/')"
      [[ -n "$ecode" ]] || ecode="-"
    fi
    rm -f "$WORK/resp-c$C-w$w"
    printf '%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\n' "$C" "$w" "$s" "$qi" "$rid" \
      "${t0% *}" "${t1% *}" "${t0#* }" "${t1#* }" "$rc" "$code" "$tt" "$ecode" >> "$f"
  done
}
run_query_phase() {
  local i C N DL endp OFFSET=0
  phase_begin query "$PLANNED"
  for i in "${!LV[@]}"; do
    C="${LV[i]}"; N="${RQ[i]}"
    CUR_LEVEL="$C"; CUR_PLANNED="$N"; CUR_START="$(now_pair)"
    DL=""; [[ -z "$DURATION_S" ]] || DL=$(( ${CUR_START#* } + DURATION_S * 1000 ))
    echo "run-load-d: level $C: $N requests, started ${CUR_START% *}"
    PIDS=()
    for (( w = 0; w < C; w++ )); do worker "$C" "$w" "$N" "$OFFSET" "$DL" & PIDS+=($!); done
    wait "${PIDS[@]}" || true
    PIDS=()
    endp="$(now_pair)"
    printf '%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\n' "$C" "$N" "${DURATION_S:--}" "${CUR_START% *}" \
      "${endp% *}" "${CUR_START#* }" "${endp#* }" "complete" >> "$RAW/levels.tsv"
    CUR_LEVEL=""
    echo "run-load-d: level $C: ended ${endp% *}"
    OFFSET=$(( OFFSET + N ))
    if (( i < NL - 1 && PAUSE_S > 0 )); then isleep "$PAUSE_S"; fi
  done
  phase_end
}

# ---- 7. Scale phase: paced GET /healthz burst, then the idle trickle. No token, no retries, no
# redirects.
scale_worker() { # <raw file> <worker> <workers> <count> <rate per min> <start ms> <deadline ms>
  set +e
  local f="$1" w="$2" nw="$3" n="$4" rate="$5" st="$6" dl="$7" k due now d t0 t1 out rc code tt
  printf '#worker\tseq\tdue_ms\tstart_utc\tend_utc\tstart_ms\tend_ms\tcurl_exit\thttp_code\ttime_total_s\n' > "$f"
  for (( k = w; k < n; k += nw )); do
    due=$(( st + k * 60000 / rate ))
    (( due >= dl )) && break
    now="$(date -u +%s%3N)"
    (( now >= dl )) && break
    if (( due > now )); then d=$(( due - now )); sleep "$(( d / 1000 )).$(printf '%03d' $(( d % 1000 )))"; fi
    t0="$(now_pair)"; rc=0
    (( ${t0#* } >= dl )) && break
    out="$(curl -s -o /dev/null -w '%{http_code}\t%{time_total}' --max-time "$SC_MAX_TIME" \
      --connect-timeout "$CONNECT_TIMEOUT_S" --proto "$PROTO" "${CA_ARGS[@]}" "$TARGET/healthz" 2>/dev/null)" || rc=$?
    t1="$(now_pair)"
    code="${out%%$'\t'*}"; tt="${out#*$'\t'}"
    [[ "$code" =~ ^[0-9]{3}$ ]] || code="000"
    [[ "$tt" =~ ^[0-9]+(\.[0-9]+)?$ ]] || tt="-1"
    printf '%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\n' "$w" "$k" "$due" "${t0% *}" "${t1% *}" \
      "${t0#* }" "${t1#* }" "$rc" "$code" "$tt" >> "$f"
  done
}
run_scale_phase() {
  local st dl w rem
  phase_begin scale-burst "$SC_BURST"
  st="${CUR_PHASE_START#* }"; dl=$(( st + SC_DUR * 1000 ))
  PIDS=()
  for (( w = 0; w < SC_WORKERS; w++ )); do
    scale_worker "$RAW/scale-w$w.tsv" "$w" "$SC_WORKERS" "$SC_BURST" "$SC_RATE" "$st" "$dl" & PIDS+=($!)
  done
  wait "${PIDS[@]}" || true
  PIDS=()
  phase_end
  # Idle: a paced trickle far below the target value (one sender), so RequestCountPerTarget keeps
  # publishing datapoints and the scale-in alarm is not left in INSUFFICIENT_DATA (INFERRED).
  phase_begin scale-idle "$SC_IDLE_N"
  st="${CUR_PHASE_START#* }"; dl=$(( st + SC_IDLE * 1000 ))
  if (( SC_IDLE_N > 0 )); then
    PIDS=()
    scale_worker "$RAW/scale-idle-w0.tsv" 0 1 "$SC_IDLE_N" "$SC_IDLE_RATE" "$st" "$dl" & PIDS+=($!)
    wait "${PIDS[@]}" || true
    PIDS=()
  fi
  rem=$(( dl - $(date -u +%s%3N) ))
  if (( rem > 0 )); then isleep "$(( rem / 1000 )).$(printf '%03d' $(( rem % 1000 )))"; fi
  phase_end
}

IFS=',' read -r -a PH <<< "$PHASES"
for p in "${PH[@]}"; do
  case "$p" in query) run_query_phase ;; scale) run_scale_phase ;; esac
done

STATUS="complete"; EXIT_CODE=0
finalize
trap - INT TERM
if bash "$COLLECTOR" "$RUN_DIR"; then
  echo "run-load-d: COMPLETE: $RUN_DIR (summary: $RUN_DIR/derived/summary.md; phase windows: $RUN_DIR/run-end.json)"
else
  echo "run-load-d: raw output complete in $RUN_DIR, but the collector failed; rerun: bash $COLLECTOR $RUN_DIR" >&2
  exit 7
fi
