#!/usr/bin/env bash
# load-tests/experiment-d/run-load-d.sh: Experiment D, the query-api elasticity load test.
# Owner: experiment-engineer. HUMAN-RUN ONLY against the dev load balancer, from the human's own
# machine; no agent runs it against a live target (see load-tests/README.md).
#
# What it does: POST /v1/query (sync mode) at each concurrency level in sequence (default 1, 10,
# 25, 50), writes one raw line per request, then derives p50/p95/p99 latency, throughput and the
# error breakdown from those raw lines with collect-load-d.sh.
#
# Usage:
#   run-load-d.sh --target <https://alb-host[:port]> [options]
#   run-load-d.sh --help
# Options (defaults in brackets):
#   --target URL              base URL of the load balancer, scheme and host only (no user info,
#                             path, query or fragment). https only, except http on a loopback host.
#   --levels LIST             concurrency levels, run in this order [1,10,25,50]
#   --requests SPEC           per-level request count: "auto" (= each level's concurrency, one
#                             request per worker), one integer for every level, or a comma list
#                             with one integer per level. Each count must be >= its level. [auto]
#   --duration-s N            optional: also stop each level after N seconds (1..3600). The
#                             per-level counts stay the upper bound, so the cap check still holds.
#   --max-total-requests N    hard cap on requests across ALL levels (1..1000) [84]. The runner
#                             refuses to start (exit 4) if the planned total exceeds it.
#   --questions FILE          fixed question set [load-tests/experiment-d/questions.txt]
#   --out-root DIR            parent of run directories [load-tests/experiment-d/runs]
#   --token-env NAME          NAME of the environment variable holding the API token
#                             [SCHOLARCHAIN_API_TOKEN]. The value is never printed or written.
#   --auth-scheme S           bearer | api-key [bearer] (must match SCHOLARCHAIN_SERVICES_AUTH_SCHEME)
#   --max-time-s N            client timeout per request, seconds (1..600) [35]
#   --connect-timeout-s N     client connect timeout, seconds (1..60) [5]
#   --query-timeout-ms N      optional constraints.timeoutMs sent with each query (100..30000)
#   --pause-s N               pause between levels, seconds (0..3600) [10]
#   --cacert FILE             optional CA bundle for the load balancer certificate
#   --run-id ID               optional explicit run ID, d-YYYYMMDDTHHMMSSZ[-suffix]; default is
#                             d-<UTC now>. An existing run directory is never reused.
#   --allow-not-ready         start even if GET /readyz is not 200 (the result is recorded)
#   --dry-run                 validate, print the plan and the INFERRED cost; no network, no files
#
# Exit status: 0 complete; 2 invalid arguments or environment; 4 planned total over the cap;
#   5 run directory exists; 6 /readyz not 200 (recorded); 7 collector failed; 130 interrupted.
#
# Secrets: the token is read once from the variable named by --token-env, unexported from the
#   environment of every child process, and handed to curl only on curl's stdin as a config line
#   (curl -K -), so it is never in a command line, a file, a log or the raw output.
#
# Raw output (immutable): <out-root>/<run id>/ is created with mkdir (fails if it exists).
#   run-record.json  written before the first request, then made read-only
#   raw/preflight.tsv, raw/levels.tsv, raw/requests-c<C>-w<W>.tsv  written once
#   raw/SHA256SUMS   sha256 of every raw file; then raw files are made read-only (chmod a-w;
#                    on Windows this sets the read-only attribute)
#   run-end.json     final status; RECORD-SHA256SUMS covers run-record.json and run-end.json
#   derived/         written by collect-load-d.sh from raw/ only
# Response bodies are NOT kept: only the HTTP status and, for a non-200, the error code token.
#
# Requires: bash >= 4.4, curl, GNU date (%N), awk, sort, sha256sum, git. No other tool.
set -euo pipefail
export LC_ALL=C

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd -P)"
RUNNER_SHA="$(sha256sum "$HERE/run-load-d.sh" | cut -d' ' -f1)"
COLLECTOR="$HERE/collect-load-d.sh"

# ---- INFERRED cost constants (list prices as recalled, no live lookup; see load-tests/README.md)
PRICE_HAIKU_IN_PER_MTOK=1.00      # USD per million input tokens, Anthropic Haiku-class (INFERRED)
PRICE_HAIKU_OUT_PER_MTOK=5.00     # USD per million output tokens (INFERRED)
PRICE_VOYAGE_PER_MTOK=0.02        # USD per million embedding tokens, Voyage lite model (INFERRED)
PRICE_FARGATE_TASK_HOUR=0.024685  # 0.5 vCPU x 0.04048 + 1 GiB x 0.004445, us-east-1 x86 (INFERRED)
PRICE_ALB_HOUR=0.0225             # ALB hour, us-east-1 (INFERRED)
PRICE_ALB_LCU_HOUR=0.008          # per LCU-hour; 1 LCU assumed (INFERRED)
# Per-query generation bounds from the code (load-tests/README.md, "Caps"):
IN_TOKENS_PER_QUERY=17700         # planner <= 925 + synthesis <= 16675 (service estimate, bytes/3)
OUT_TOKENS_PER_QUERY=3000         # 2 calls x RagLimits.default.maxOutputTokens 1500
ASSUMED_MAX_TASKS=3               # human-approved autoscaling maximum
SCALE_ALLOWANCE_S=600             # scale-out/in time billed after the requests (INFERRED)

TARGET=""; LEVELS="1,10,25,50"; REQUESTS="auto"; DURATION_S=""; MAX_TOTAL=84; HARD_MAX_TOTAL=1000
QUESTIONS="$HERE/questions.txt"; OUT_ROOT="$HERE/runs"; TOKEN_ENV="SCHOLARCHAIN_API_TOKEN"
AUTH_SCHEME="bearer"; MAX_TIME_S=35; CONNECT_TIMEOUT_S=5; QUERY_TIMEOUT_MS=""; PAUSE_S=10
CACERT=""; RUN_ID=""; ALLOW_NOT_READY=0; DRY_RUN=0

die() { echo "run-load-d: $1" >&2; exit "${2:-2}"; }
usage() { sed -n '2,/^set -euo/p' "$HERE/run-load-d.sh" | sed '$d' | sed 's/^# \{0,1\}//'; }
is_int() { [[ "$1" =~ ^[0-9]{1,9}$ ]]; }
in_range() { is_int "$2" && (( 10#$2 >= $3 && 10#$2 <= $4 )) || die "$1 must be an integer in $3..$4, was '$2'"; }
jesc() { local s="$1"; s="${s//\\/\\\\}"; s="${s//\"/\\\"}"; printf '%s' "$s"; }
now_pair() { date -u '+%Y-%m-%dT%H:%M:%S.%3NZ %s%3N'; }

while [[ $# -gt 0 ]]; do
  case "$1" in
    --help|-h) usage; exit 0 ;;
    --dry-run) DRY_RUN=1; shift ;;
    --allow-not-ready) ALLOW_NOT_READY=1; shift ;;
    --target|--levels|--requests|--duration-s|--max-total-requests|--questions|--out-root|--token-env|--auth-scheme|--max-time-s|--connect-timeout-s|--query-timeout-ms|--pause-s|--cacert|--run-id)
      [[ $# -ge 2 ]] || die "$1 needs a value"
      case "$1" in
        --target) TARGET="$2" ;; --levels) LEVELS="$2" ;; --requests) REQUESTS="$2" ;;
        --duration-s) DURATION_S="$2" ;; --max-total-requests) MAX_TOTAL="$2" ;;
        --questions) QUESTIONS="$2" ;; --out-root) OUT_ROOT="$2" ;; --token-env) TOKEN_ENV="$2" ;;
        --auth-scheme) AUTH_SCHEME="$2" ;; --max-time-s) MAX_TIME_S="$2" ;;
        --connect-timeout-s) CONNECT_TIMEOUT_S="$2" ;; --query-timeout-ms) QUERY_TIMEOUT_MS="$2" ;;
        --pause-s) PAUSE_S="$2" ;; --cacert) CACERT="$2" ;; --run-id) RUN_ID="$2" ;;
      esac
      shift 2 ;;
    *) die "unknown argument: $1 (see --help)" ;;
  esac
done

# ---- 1. Plan and cap (checked before anything else; nothing is created on refusal)
IFS=',' read -r -a LV <<< "$LEVELS"
[[ ${#LV[@]} -ge 1 ]] || die "--levels is empty"
for c in "${LV[@]}"; do in_range "--levels entry" "$c" 1 200; done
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
PLANNED=0
for i in "${!LV[@]}"; do
  in_range "--requests entry" "${RQ[i]}" 1 "$HARD_MAX_TOTAL"
  RQ[i]=$((10#${RQ[i]})); LV[i]=$((10#${LV[i]}))
  (( RQ[i] >= LV[i] )) || die "level ${LV[i]} needs at least ${LV[i]} requests to reach its concurrency, got ${RQ[i]}"
  PLANNED=$(( PLANNED + RQ[i] ))
done
in_range "--max-total-requests" "$MAX_TOTAL" 1 "$HARD_MAX_TOTAL"
MAX_TOTAL=$((10#$MAX_TOTAL))
PLAN_TEXT="$(IFS='+'; printf '%s' "${RQ[*]}" | sed 's/+/ + /g') = $PLANNED"
if (( PLANNED > MAX_TOTAL )); then
  die "REFUSED: planned total $PLAN_TEXT requests exceeds --max-total-requests $MAX_TOTAL. Raising the cap is a human decision (load-tests/README.md, \"Default cap\")." 4
fi
[[ -z "$DURATION_S" ]] || in_range "--duration-s" "$DURATION_S" 1 3600
in_range "--max-time-s" "$MAX_TIME_S" 1 600
in_range "--connect-timeout-s" "$CONNECT_TIMEOUT_S" 1 60
in_range "--pause-s" "$PAUSE_S" 0 3600
[[ -z "$QUERY_TIMEOUT_MS" ]] || in_range "--query-timeout-ms" "$QUERY_TIMEOUT_MS" 100 30000

# ---- 2. Target, auth settings, question set, tools
TARGET="${TARGET%/}"
[[ -n "$TARGET" ]] || die "--target is required"
if [[ ! "$TARGET" =~ ^https://[A-Za-z0-9.-]+(:[0-9]{1,5})?$ ]] \
   && [[ ! "$TARGET" =~ ^http://(127\.0\.0\.1|localhost|\[::1\])(:[0-9]{1,5})?$ ]]; then
  die "--target must be https://<host>[:port] (http only on a loopback host), with no user info, path, query or fragment"
fi
case "$AUTH_SCHEME" in bearer) AUTH_HEADER="Authorization"; AUTH_PREFIX="Bearer " ;;
  api-key) AUTH_HEADER="X-Api-Key"; AUTH_PREFIX="" ;; *) die "--auth-scheme must be bearer or api-key" ;; esac
[[ "$TOKEN_ENV" =~ ^[A-Z][A-Z0-9_]{2,63}$ ]] || die "--token-env must be an environment variable NAME ([A-Z][A-Z0-9_]{2,63})"
[[ -z "$CACERT" || -f "$CACERT" ]] || die "--cacert file not found"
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
for t in curl date awk sort sha256sum git; do command -v "$t" >/dev/null 2>&1 || die "required tool not found: $t"; done
[[ "$(date -u +%3N)" =~ ^[0-9]{3}$ ]] || die "GNU date with %N is required (millisecond timestamps)"
REPO="$(git -C "$HERE" rev-parse --show-toplevel 2>/dev/null)" || die "not inside a git checkout: the run record needs the commit"
REPO="$(cd "$REPO" && pwd -P)"
COMMIT="$(git -C "$REPO" rev-parse HEAD)"
DIRTY="$(git -C "$REPO" status --porcelain 2>/dev/null | awk 'END { print NR }')"

# Token: present, >= 16 characters, no whitespace (the service's own rule). Never printed.
TOKEN="${!TOKEN_ENV:-}"
TOKEN_STATE="valid"
if [[ -z "$TOKEN" ]]; then TOKEN_STATE="not set"
elif (( ${#TOKEN} < 16 )); then TOKEN_STATE="shorter than 16 characters"
elif [[ "$TOKEN" =~ [[:space:]] ]]; then TOKEN_STATE="contains whitespace"
fi

# ---- 3. INFERRED cost (arithmetic printed; see load-tests/README.md)
RUN_BOUND_S=0
for i in "${!LV[@]}"; do
  rounds=$(( (RQ[i] + LV[i] - 1) / LV[i] ))
  lvl_s=$(( rounds * MAX_TIME_S ))
  [[ -n "$DURATION_S" ]] && (( DURATION_S + MAX_TIME_S < lvl_s )) && lvl_s=$(( DURATION_S + MAX_TIME_S ))
  RUN_BOUND_S=$(( RUN_BOUND_S + lvl_s ))
done
RUN_BOUND_S=$(( RUN_BOUND_S + PAUSE_S * (NL - 1) + SCALE_ALLOWANCE_S ))
COST_TEXT="$(awk -v n="$PLANNED" -v it="$IN_TOKENS_PER_QUERY" -v ot="$OUT_TOKENS_PER_QUERY" \
  -v qb="$MAXQBYTES" -v pin="$PRICE_HAIKU_IN_PER_MTOK" -v pout="$PRICE_HAIKU_OUT_PER_MTOK" \
  -v pv="$PRICE_VOYAGE_PER_MTOK" -v pf="$PRICE_FARGATE_TASK_HOUR" -v pa="$PRICE_ALB_HOUR" \
  -v pl="$PRICE_ALB_LCU_HOUR" -v tasks="$ASSUMED_MAX_TASKS" -v rs="$RUN_BOUND_S" 'BEGIN {
    et = int((qb + 2) / 3)
    gi = n * it * pin / 1e6; go = n * ot * pout / 1e6; ge = n * et * pv / 1e6
    h = rs / 3600; f = tasks * h * pf; a = h * (pa + pl)
    printf "INFERRED cost upper bound for %d requests (prices INFERRED, no live lookup):\n", n
    printf "  generation input  %d x %d tokens x %.2f USD/MTok = %.4f USD\n", n, it, pin, gi
    printf "  generation output %d x %d tokens x %.2f USD/MTok = %.4f USD\n", n, ot, pout, go
    printf "  embedding         %d x %d tokens x %.2f USD/MTok = %.6f USD\n", n, et, pv, ge
    printf "  Fargate           %d tasks x %.4f h x %.6f USD/task-h = %.4f USD\n", tasks, h, pf, f
    printf "  ALB               %.4f h x (%.4f + %.4f x 1 LCU) USD/h = %.4f USD\n", h, pa, pl, a
    printf "  total             %.4f USD (run time bound %d s)\n", gi + go + ge + f + a, rs
    printf "COST_USD=%.4f\n", gi + go + ge + f + a }')"
COST_USD="$(printf '%s\n' "$COST_TEXT" | awk -F= '/^COST_USD=/ { print $2 }')"
COST_TEXT="$(printf '%s\n' "$COST_TEXT" | awk '!/^COST_USD=/')"

echo "run-load-d: plan: levels ${LV[*]}; requests $PLAN_TEXT (cap $MAX_TOTAL); duration ${DURATION_S:-none}; target $TARGET/v1/query; questions $NQ (sha256 $QSHA); commit $COMMIT (dirty paths: $DIRTY); token env $TOKEN_ENV: $TOKEN_STATE"
printf '%s\n' "$COST_TEXT"
if (( DRY_RUN )); then echo "run-load-d: DRY-RUN: nothing sent, nothing written"; exit 0; fi
[[ "$TOKEN_STATE" == "valid" ]] || die "the variable $TOKEN_ENV is $TOKEN_STATE; refusing to start"

# The token was read once into the unexported shell variable TOKEN; unexport the original so no
# child process (curl, date, awk, git) inherits it.
export -n "$TOKEN_ENV"
TOKEN_CFG="${TOKEN//\\/\\\\}"; TOKEN_CFG="${TOKEN_CFG//\"/\\\"}"
auth_config() { printf 'header = "%s: %s%s"\n' "$AUTH_HEADER" "$AUTH_PREFIX" "$TOKEN_CFG"; }

# ---- 4. Run directory (never reused)
if [[ -z "$RUN_ID" ]]; then RUN_ID="d-$(date -u +%Y%m%dT%H%M%SZ)"; fi
[[ "$RUN_ID" =~ ^d-[0-9]{8}T[0-9]{6}Z(-[A-Za-z0-9]{1,16})?$ ]] || die "--run-id must be d-YYYYMMDDTHHMMSSZ[-suffix]"
mkdir -p "$OUT_ROOT"
OUT_ROOT="$(cd "$OUT_ROOT" && pwd -P)"
RUN_DIR="$OUT_ROOT/$RUN_ID"
[[ ! -e "$RUN_DIR" ]] || die "REFUSED: run directory exists, never overwritten: $RUN_DIR" 5
mkdir "$RUN_DIR" 2>/dev/null || die "REFUSED: run directory exists or cannot be created: $RUN_DIR" 5
RAW="$RUN_DIR/raw"; mkdir "$RAW"
WORK="$(mktemp -d)"
STARTED="$(now_pair)"; STARTED_UTC="${STARTED% *}"

lv_json="$(IFS=','; echo "${LV[*]}")"; rq_json="$(IFS=','; echo "${RQ[*]}")"
cat > "$RUN_DIR/run-record.json" <<EOF
{
  "experiment": "experiment-d-query-api-load",
  "manifest": "load-tests/experiment-d/manifest.txt",
  "runId": "$RUN_ID",
  "startedUtc": "$STARTED_UTC",
  "target": "$(jesc "$TARGET")",
  "endpoint": "POST /v1/query (mode sync)",
  "gitCommit": "$COMMIT",
  "gitDirtyPaths": $DIRTY,
  "runnerSha256": "$RUNNER_SHA",
  "collectorSha256": "$(sha256sum "$COLLECTOR" | cut -d' ' -f1)",
  "questionSet": "$(jesc "${QUESTIONS#"$REPO"/}")",
  "questionSetSha256": "$QSHA",
  "questionCount": $NQ,
  "levels": [$lv_json],
  "requestsPerLevel": [$rq_json],
  "plannedTotal": $PLANNED,
  "maxTotalRequests": $MAX_TOTAL,
  "durationSPerLevel": ${DURATION_S:-null},
  "maxTimeS": $MAX_TIME_S,
  "connectTimeoutS": $CONNECT_TIMEOUT_S,
  "queryTimeoutMs": ${QUERY_TIMEOUT_MS:-null},
  "pauseS": $PAUSE_S,
  "authScheme": "$AUTH_SCHEME",
  "tokenEnvVarName": "$TOKEN_ENV",
  "caCertGiven": $([[ -n "$CACERT" ]] && echo true || echo false),
  "allowNotReady": $([[ $ALLOW_NOT_READY -eq 1 ]] && echo true || echo false),
  "client": "$(jesc "$(uname -s) $(curl --version 2>/dev/null | head -n 1)")",
  "inferredCostUpperBoundUsd": $COST_USD,
  "inferredCostNote": "INFERRED list prices, no live lookup; arithmetic in load-tests/README.md"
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

CA_ARGS=(); [[ -z "$CACERT" ]] || CA_ARGS=(--cacert "$CACERT")
STATUS="running"; EXIT_CODE=0; CUR_LEVEL=""; CUR_START=""; PIDS=()

finalize() {
  local endp; endp="$(now_pair)"
  if [[ -n "$CUR_LEVEL" ]]; then
    printf '%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\n' "$CUR_LEVEL" "$CUR_PLANNED" "${DURATION_S:--}" \
      "${CUR_START% *}" "${endp% *}" "${CUR_START#* }" "${endp#* }" "$STATUS" >> "$RAW/levels.tsv"
    CUR_LEVEL=""
  fi
  rm -rf "$WORK"
  (cd "$RAW" && sha256sum -- $(ls | grep -v '^SHA256SUMS$') > SHA256SUMS)
  chmod a-w "$RAW"/* 2>/dev/null || true
  cat > "$RUN_DIR/run-end.json" <<EOF
{
  "runId": "$RUN_ID",
  "status": "$STATUS",
  "exitCode": $EXIT_CODE,
  "endedUtc": "${endp% *}",
  "rawSha256Sums": "raw/SHA256SUMS"
}
EOF
  chmod a-w "$RUN_DIR/run-end.json" 2>/dev/null || true
  (cd "$RUN_DIR" && sha256sum run-record.json run-end.json raw/SHA256SUMS > RECORD-SHA256SUMS)
  chmod a-w "$RUN_DIR/RECORD-SHA256SUMS" 2>/dev/null || true
}
on_signal() {
  trap - INT TERM
  ((${#PIDS[@]})) && kill "${PIDS[@]}" 2>/dev/null; wait 2>/dev/null || true
  STATUS="interrupted"; EXIT_CODE=130
  finalize
  echo "run-load-d: INTERRUPTED; partial raw output kept in $RUN_DIR" >&2
  exit 130
}
trap on_signal INT TERM
printf '#level\tplanned\tduration_s\tstart_utc\tend_utc\tstart_ms\tend_ms\tstatus\n' > "$RAW/levels.tsv"

# ---- 5. Preflight: GET /readyz (no auth, no model spend), recorded
pf="$(now_pair)"; pf_rc=0
pf_code="$(curl -s -o "$WORK/readyz" -w '%{http_code}' --max-time 10 --connect-timeout "$CONNECT_TIMEOUT_S" \
  --proto '=https,http' "${CA_ARGS[@]}" "$TARGET/readyz" 2>/dev/null)" || pf_rc=$?
pf_body="$(head -c 512 "$WORK/readyz" 2>/dev/null | tr -d '\t\r\n' || true)"
printf '#utc\tcurl_exit\thttp_code\tbody\n%s\t%s\t%s\t%s\n' "${pf% *}" "$pf_rc" "${pf_code:-000}" "$pf_body" > "$RAW/preflight.tsv"
if [[ "$pf_code" != "200" && $ALLOW_NOT_READY -eq 0 ]]; then
  STATUS="refused-not-ready"; EXIT_CODE=6; finalize
  die "REFUSED: GET /readyz answered '${pf_code:-000}' (curl exit $pf_rc); recorded in $RAW/preflight.tsv" 6
fi

# ---- 6. Levels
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
      --max-time "$MAX_TIME_S" --connect-timeout "$CONNECT_TIMEOUT_S" --proto '=https,http' \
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

OFFSET=0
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
  (( i < NL - 1 && PAUSE_S > 0 )) && sleep "$PAUSE_S"
done

STATUS="complete"; EXIT_CODE=0
finalize
trap - INT TERM
if bash "$COLLECTOR" "$RUN_DIR"; then
  echo "run-load-d: COMPLETE: $RUN_DIR (summary: $RUN_DIR/derived/summary.md)"
else
  echo "run-load-d: raw output complete in $RUN_DIR, but the collector failed; rerun: bash $COLLECTOR $RUN_DIR" >&2
  exit 7
fi
