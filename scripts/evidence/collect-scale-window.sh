#!/usr/bin/env bash
# scripts/evidence/collect-scale-window.sh: collect the raw AWS evidence of one Experiment D
# scale window (query-api task counts, ECS service events, scaling activities, and the load
# balancer request count per target) into a NEW local directory. READ-ONLY.
#
# WHO RUNS IT: the human, in their own terminal (credentials: the plan-verify role, or any role
#   with the read permissions below). HUMAN-RUN ONLY: it refuses unless SCALE_EVIDENCE_HUMAN_RUN=1
#   is set, and it refuses inside a Claude Code session (CLAUDECODE=1). The CLAUDECODE refusal is
#   a speed bump, not a control: anyone can unset the variable. The controls are this header,
#   the read-only AWS calls below, and the human's own credentials. No agent runs it against
#   AWS; scripts/evidence/test-collect-scale-window.sh runs it offline against stub commands.
#
# AWS calls (all read-only: get / describe; nothing is created, changed or removed):
#   sts get-caller-identity                              -> raw/sts-get-caller-identity.json
#   ecs describe-services                                -> raw/ecs-describe-services.json
#     (current desiredCount / runningCount, deployments, and the service EVENTS; ECS keeps only
#     the most recent 100 events, so run this soon after the window)
#   application-autoscaling describe-scalable-targets    -> raw/autoscaling-scalable-targets.json
#   application-autoscaling describe-scaling-activities  -> raw/autoscaling-scaling-activities.json
#     (every desired-count change with its cause and UTC times)
#   (The plan-verify role attaches the AWS managed ReadOnlyAccess policy
#   (infra/terraform/modules/identity/operators.tf:63) and its deny statements
#   (operators.tf:95-140) name no CloudWatch action. That ReadOnlyAccess includes
#   cloudwatch:DescribeAlarms and cloudwatch:DescribeAlarmHistory is INFERRED from memory of the
#   policy, not checked against its current version; if a call is denied it is recorded as
#   failed (exit 7), never filled in. No IAM change is made or needed for these calls.)
#   cloudwatch describe-alarms --alarm-name-prefix TargetTracking-service/<cluster>/<service>-
#                                                        -> raw/cloudwatch-describe-alarms.json
#     (the target-tracking alarms as they are NOW: their state, thresholds and state reason. The
#     name prefix is INFERRED from memory of the Application Auto Scaling docs ("TargetTracking-"
#     + resource ID + "-AlarmHigh-/-AlarmLow-<uuid>"). The alarms are deleted with the tracking
#     policy when the window is closed, so after the revert this is empty; empty is recorded as
#     empty.)
#   cloudwatch describe-alarm-history over [--start, --end]  -> raw/cloudwatch-alarm-history.json
#     (every alarm state change and configuration change in the Region in the window, e.g. the
#     scale-in alarm entering or leaving INSUFFICIENT_DATA. The API has no name-prefix filter, so
#     this is Region-wide, unfiltered; the line printed and run-record.json count the items whose
#     AlarmName starts with the prefix above. History is kept for 30 days (INFERRED).)
#   elbv2 describe-target-groups (only when --load-balancer-suffix is not given)
#                                                        -> raw/elbv2-describe-target-groups.json
#   cloudwatch get-metric-data, 60 s period, over [--start, --end]  -> raw/cloudwatch-metric-data.json
#     AWS/ApplicationELB RequestCountPerTarget  Sum      (TargetGroup, LoadBalancer)  id req_per_target
#     AWS/ApplicationELB RequestCount           Sum      (TargetGroup, LoadBalancer)  id req_total
#     AWS/ApplicationELB HealthyHostCount       Minimum  (TargetGroup, LoadBalancer)  id healthy_min
#     ECS/ContainerInsights DesiredTaskCount    Maximum  (ClusterName, ServiceName)   id desired_max
#     ECS/ContainerInsights RunningTaskCount    Minimum / Maximum                     id running_min / running_max
#     (Container Insights is enabled on the cluster in modules/runtime. Metric and dimension
#     names are INFERRED from memory of the CloudWatch docs; an empty series is recorded as
#     such, never filled in.) 1-minute data is kept for 15 days: collect within that time.
#
# Usage:
#   SCALE_EVIDENCE_HUMAN_RUN=1 scripts/evidence/collect-scale-window.sh <env> \
#     { --start <UTC, e.g. 2026-11-28T14:00:00Z> --end <UTC> | --run-end <run-end.json> \
#       [--run-end-phases scale|query|all] [--start <UTC>] [--end <UTC>] } --out <new directory> \
#     [--cluster <name>] [--service <name>] [--target-group-arn <arn>] \
#     [--load-balancer-suffix app/<name>/<id>] [--region <region>]
#   <env>    approved environment (dev)
#   --start / --end   the window, UTC, YYYY-MM-DDTHH:MM[:SS]Z. end > start, at most 24 h, and
#            end not in the future (run it after the window closes).
#   --run-end  the run-end.json that load-tests/experiment-d/run-load-d.sh writes in its run
#            directory. The window is taken from its "phases" array (each entry: "phase",
#            "startUtc", "endUtc", "status"; times YYYY-MM-DDTHH:MM:SS[.mmm]Z): the earliest
#            startUtc (rounded down to the second) to the latest endUtc (rounded up) of the
#            selected phases. --run-end-phases: scale (default; the phases named scale-*, i.e.
#            scale-burst and scale-idle), query (the phase named query) or all. Fails closed
#            (exit 2) on a missing file, a file that is not JSON with a phases array, an
#            unknown --run-end-phases value, no selected phase, a selected phase missing any of
#            phase / startUtc / endUtc / status, or a startUtc / endUtc that is not a valid time.
#            The derived window must pass the same checks as --start / --end (at most 24 h, not
#            in the future). --start / --end may be given with --run-end only if they equal the
#            derived window (to the second); otherwise exit 2. A selected phase or a run whose
#            status is not "complete" is reported as a WARNING and recorded. The file is copied
#            to inputs/run-end.json and run-record.json records the window source, the full
#            physical path and sha256 of the file, and the selected phases.
#   --out    a directory that does NOT exist yet (its parent must), outside the repository.
#   Paths (--out, --run-end) containing a tab or a newline are refused (exit 2).
#   Every value read from jq output has CR removed (jq on Windows ends lines with CRLF).
#   Identifiers: by default from `terraform output` (ecs_cluster_name, ecs_service_names
#   ["query-api"], ingress_target_group_arns["query-api"], aws_region; needs
#   SCHOLARCHAIN_BACKEND_CONFIG as for every script that runs terraform init). Give ALL of
#   --cluster, --service, --target-group-arn and --region to skip Terraform: needed after the
#   window is closed, when the target group is gone from the outputs (copy the identifiers
#   from an earlier run-record.json). Each flag given also overrides that output. After the
#   target group is removed, --load-balancer-suffix is needed too (CloudWatch keeps the metrics).
#
# Output (<out>/):
#   raw/*.json        the unmodified AWS CLI JSON, one file per call; raw/<call>.stderr when a
#                     call wrote to stderr
#   metric-queries.json   the exact get-metric-data queries
#   inputs/run-end.json   with --run-end only: an unmodified copy of the given file
#   run-record.json   UTC start / end of the collection, the window and its source (flags or
#                     run-end), env, Region, identifiers and their source, the alarm name prefix
#                     and alarm counts (null when the call failed), git commit, every call with
#                     its exit status, the AWS account (from sts get-caller-identity)
#   The AWS account ID is never printed, but it is IN the output files: run-record.json
#   (aws_account, identifiers.target_group_arn), raw/sts-get-caller-identity.json, raw/calls.tsv
#   (the target group ARN on the command lines), the raw describe outputs (ARNs) and any
#   raw/*.stderr. Treat the directory as account-identifying.
#   SHA256SUMS        sha256sum of every other file (check with: cd <out> && sha256sum -c SHA256SUMS)
# Hand the directory to scripts/evidence/archive-evidence.sh by passing EVERY file in it, each
# with its own --cloudwatch-export (the archive takes files, not a directory, and copies them
# flattened as metrics/<n>-<base name>; its evidence-index.json keeps each source path and
# sha256, which match this SHA256SUMS), or keep the directory with the experiment's raw results.
# The self-test checks this hand-off offline.
#
# Exit status: 0 every call succeeded; 2 usage; 3 refused (human-run flag, CLAUDECODE,
#   environment, --out); 4 required command missing; 5 identifiers or Terraform outputs
#   unusable; 6 the caller account is not the environment's account (neither is printed);
#   7 INCOMPLETE: at least one AWS call failed (its stderr is kept), or describe-target-groups
#   returned a load balancer ARN that is not app/<name>/<16 hex> (the LoadBalancer dimension is
#   then not used); run-record (complete: false) and SHA256SUMS are still written. A target
#   group with no load balancer attached prints a "==> WARNING" line and the metrics use the
#   TargetGroup dimension only (recorded as load_balancer_suffix null).
set -euo pipefail

E_USAGE=2 E_REFUSED=3 E_TOOL=4 E_IDS=5 E_ACCOUNT=6 E_INCOMPLETE=7

# Refusals first, before anything is read or run.
if [ "${SCALE_EVIDENCE_HUMAN_RUN:-}" != "1" ]; then
  printf '==> FAIL refused: collect-scale-window.sh is human-run only; set SCALE_EVIDENCE_HUMAN_RUN=1 in your own terminal\n' >&2
  exit "$E_REFUSED"
fi
if [ "${CLAUDECODE:-}" = "1" ]; then
  printf '==> FAIL refused: collect-scale-window.sh is human-run only and refuses to run inside a Claude Code session (CLAUDECODE=1)\n' >&2
  exit "$E_REFUSED"
fi
for c in git jq aws date sha256sum; do
  if ! command -v "$c" >/dev/null 2>&1; then
    printf '==> FAIL required command not found on PATH: %s\n' "$c" >&2
    exit "$E_TOOL"
  fi
done

REPO_ROOT="$(git rev-parse --show-toplevel)"
REPO_ROOT="$(cd "$REPO_ROOT" && pwd -P)"
cd "$REPO_ROOT"
source scripts/deploy/lib/common.sh

fail() { # <exit status> <message>
  printf '==> FAIL %s\n' "$2" >&2
  exit "$1"
}
usage() {
  printf '==> FAIL %s\n' "$*" >&2
  printf '    usage: SCALE_EVIDENCE_HUMAN_RUN=1 scripts/evidence/collect-scale-window.sh <env> {--start <UTC> --end <UTC> | --run-end <run-end.json> [--run-end-phases scale|query|all]} --out <new dir> [--cluster <name>] [--service <name>] [--target-group-arn <arn>] [--load-balancer-suffix app/<name>/<id>] [--region <region>]\n' >&2
  exit "$E_USAGE"
}
# jqr: jq with every CR removed from its output (jq on Windows writes CRLF; a kept CR breaks
# comparisons and regex checks). pipefail keeps jq's exit status.
jqr() { jq "$@" | tr -d '\r'; }

ENVIRONMENT="${1:-}"
[ -n "$ENVIRONMENT" ] || usage "the environment argument is required (approved: $SC_APPROVED_ENVS)"
case " $SC_APPROVED_ENVS " in
  *" $ENVIRONMENT "*) ;;
  *) fail "$E_REFUSED" "environment '$ENVIRONMENT' is not approved (approved: $SC_APPROVED_ENVS)" ;;
esac
shift

START="" END="" OUT="" CLUSTER="" SERVICE="" TG_ARN="" LB_SUFFIX="" REGION="" RUN_END="" RUN_END_PHASES=""
need() { if [ "$2" -lt 2 ] || [ -z "$3" ] || [[ "$3" == --* ]]; then usage "$1 needs a value"; fi; }
while [ $# -gt 0 ]; do
  case "$1" in
    --start) need "$1" $# "${2:-}"; START="$2"; shift 2 ;;
    --end) need "$1" $# "${2:-}"; END="$2"; shift 2 ;;
    --out) need "$1" $# "${2:-}"; OUT="$2"; shift 2 ;;
    --cluster) need "$1" $# "${2:-}"; CLUSTER="$2"; shift 2 ;;
    --service) need "$1" $# "${2:-}"; SERVICE="$2"; shift 2 ;;
    --target-group-arn) need "$1" $# "${2:-}"; TG_ARN="$2"; shift 2 ;;
    --load-balancer-suffix) need "$1" $# "${2:-}"; LB_SUFFIX="$2"; shift 2 ;;
    --region) need "$1" $# "${2:-}"; REGION="$2"; shift 2 ;;
    --run-end) need "$1" $# "${2:-}"; RUN_END="$2"; shift 2 ;;
    --run-end-phases) need "$1" $# "${2:-}"; RUN_END_PHASES="$2"; shift 2 ;;
    *) usage "unknown argument: $1" ;;
  esac
done
[ -n "$OUT" ] || usage "--out is required"
[ -z "$RUN_END_PHASES" ] || [ -n "$RUN_END" ] || usage "--run-end-phases needs --run-end"
[ -n "$RUN_END" ] || { [ -n "$START" ] && [ -n "$END" ]; } || usage "--start and --end are required (or --run-end)"
for p in "$OUT" "$RUN_END"; do
  case "$p" in *$'\t'* | *$'\n'*) usage "paths must not contain a tab or a newline" ;; esac
done

# --- the window ---------------------------------------------------------------------------------
UTC_RE='^[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}(:[0-9]{2})?Z$'
START_S="" END_S=""
if [ -n "$START" ]; then
  [[ "$START" =~ $UTC_RE ]] || usage "--start must be UTC as YYYY-MM-DDTHH:MM[:SS]Z (got '$START')"
  START_S="$(date -u -d "$START" +%s 2>/dev/null)" || usage "--start is not a valid time: $START"
fi
if [ -n "$END" ]; then
  [[ "$END" =~ $UTC_RE ]] || usage "--end must be UTC as YYYY-MM-DDTHH:MM[:SS]Z (got '$END')"
  END_S="$(date -u -d "$END" +%s 2>/dev/null)" || usage "--end is not a valid time: $END"
fi
WINDOW_SOURCE="flags"
RUN_END_JSON="null"
if [ -n "$RUN_END" ]; then
  RUN_END_PHASES="${RUN_END_PHASES:-scale}"
  case "$RUN_END_PHASES" in scale | query | all) ;; *) usage "--run-end-phases must be scale, query or all (got '$RUN_END_PHASES')" ;; esac
  [ -f "$RUN_END" ] || usage "--run-end $RUN_END is not a file"
  RUN_END_ABS="$(cd "$(dirname "$RUN_END")" && pwd -P)/$(basename "$RUN_END")" || usage "--run-end: cannot resolve $RUN_END"
  jq -e 'type == "object" and (.phases | type) == "array"' "$RUN_END" >/dev/null 2>&1 ||
    usage "--run-end $RUN_END is not a run-end.json of run-load-d.sh (not JSON, or no phases array)"
  RE_SEL="$(jqr -c --arg w "$RUN_END_PHASES" '[ .phases[] | select(type == "object")
    | select($w == "all" or ($w == "query" and .phase == "query")
             or ($w == "scale" and ((.phase // "") | tostring | startswith("scale-")))) ]' "$RUN_END")" ||
    usage "--run-end $RUN_END: cannot read its phases"
  [ "$(jqr 'length' <<<"$RE_SEL")" -gt 0 ] || usage "--run-end $RUN_END has no $RUN_END_PHASES phase"
  RE_TS_RE='^([0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2})(\.([0-9]{1,3}))?Z$'
  RE_START_S="" RE_END_S="" RE_WARN=0 n=0
  # One line per selected phase, fields separated by US (0x1f), a non-whitespace IFS character,
  # so an empty field stays empty instead of shifting the fields after it. A missing or
  # non-string field is printed as empty and refused below.
  while IFS=$'\x1f' read -r ph ps pe pst; do
    n=$((n + 1))
    for f in phase:"$ph" startUtc:"$ps" endUtc:"$pe" status:"$pst"; do
      [ -n "${f#*:}" ] || usage "--run-end $RUN_END: selected phase $n ('$ph') has no ${f%%:*} (or it is not a string)"
    done
    [[ "$ps" =~ $RE_TS_RE ]] || usage "--run-end $RUN_END: phase '$ph' has no valid startUtc (got '$ps')"
    s="$(date -u -d "${BASH_REMATCH[1]}Z" +%s 2>/dev/null)" || usage "--run-end $RUN_END: phase '$ph' startUtc is not a valid time: $ps"
    [[ "$pe" =~ $RE_TS_RE ]] || usage "--run-end $RUN_END: phase '$ph' has no valid endUtc (got '$pe')"
    e="$(date -u -d "${BASH_REMATCH[1]}Z" +%s 2>/dev/null)" || usage "--run-end $RUN_END: phase '$ph' endUtc is not a valid time: $pe"
    [ -z "${BASH_REMATCH[3]}" ] || [ "$((10#${BASH_REMATCH[3]}))" -eq 0 ] || e=$((e + 1))
    if [ -z "$RE_START_S" ] || [ "$s" -lt "$RE_START_S" ]; then RE_START_S="$s"; fi
    if [ -z "$RE_END_S" ] || [ "$e" -gt "$RE_END_S" ]; then RE_END_S="$e"; fi
    if [ "$pst" != "complete" ]; then
      sc_info "WARNING: run-end phase '$ph' has status '$pst', not complete (recorded)"
      RE_WARN=1
    fi
  done < <(jqr -r '.[] | [ .phase, .startUtc, .endUtc, .status | if type == "string" then gsub("[\u001f\n\r\t]"; " ") else "" end ] | join("\u001f")' <<<"$RE_SEL")
  [ "$n" -gt 0 ] || usage "--run-end $RUN_END: cannot read its $RUN_END_PHASES phases"
  RE_STATUS="$(jqr -r '.status // "" | tostring' "$RUN_END")"
  [ "$RE_STATUS" = "complete" ] || { sc_info "WARNING: run-end status is '$RE_STATUS', not complete (recorded)"; RE_WARN=1; }
  if [ -n "$START_S" ] && [ "$START_S" != "$RE_START_S" ]; then
    usage "--start $START conflicts with the --run-end window start $(date -u -d "@$RE_START_S" +%Y-%m-%dT%H:%M:%SZ)"
  fi
  if [ -n "$END_S" ] && [ "$END_S" != "$RE_END_S" ]; then
    usage "--end $END conflicts with the --run-end window end $(date -u -d "@$RE_END_S" +%Y-%m-%dT%H:%M:%SZ)"
  fi
  START_S="$RE_START_S" END_S="$RE_END_S"
  WINDOW_SOURCE="run-end"
  RUN_END_JSON="$(jqr -c --arg sha "$(sha256sum "$RUN_END" | cut -d' ' -f1)" --arg file "$(basename "$RUN_END")" \
    --arg path "$RUN_END_ABS" --arg sel "$RUN_END_PHASES" --argjson warn "$RE_WARN" --argjson phases "$RE_SEL" \
    '{ file: $file, path: $path, copy: "inputs/run-end.json", sha256: $sha, run_id: (.runId // null), status: (.status // null),
       phase_selection: $sel, phases: $phases, warnings: ($warn == 1) }' "$RUN_END")"
fi
NOW_S="$(date -u +%s)"
[ "$END_S" -gt "$START_S" ] || usage "--end must be after --start"
[ $((END_S - START_S)) -le 86400 ] || usage "the window is longer than 24 h; collect it in parts"
[ "$END_S" -le "$NOW_S" ] || usage "--end is in the future; run this after the window closes"
START_ISO="$(date -u -d "@$START_S" +%Y-%m-%dT%H:%M:%SZ)"
END_ISO="$(date -u -d "@$END_S" +%Y-%m-%dT%H:%M:%SZ)"
if [ $((NOW_S - START_S)) -gt $((15 * 86400)) ]; then
  sc_info "WARNING: --start is more than 15 days ago; CloudWatch no longer has 1-minute data for it (results are recorded as returned)."
fi

# --- the output directory -----------------------------------------------------------------------
[ ! -e "$OUT" ] || fail "$E_REFUSED" "--out $OUT already exists; give a new directory (evidence is never overwritten)"
OUT_PARENT="$(dirname "$OUT")"
[ -d "$OUT_PARENT" ] || fail "$E_REFUSED" "the parent of --out ($OUT_PARENT) does not exist"
OUT_PARENT="$(cd "$OUT_PARENT" && pwd -P)"
case "$OUT_PARENT/" in
  "$REPO_ROOT"/*) fail "$E_REFUSED" "--out must be outside the repository ($REPO_ROOT)" ;;
esac
OUT="$OUT_PARENT/$(basename "$OUT")"

# --- identifiers ----------------------------------------------------------------------------------
STATE_ACCOUNT=""
if [ -n "$CLUSTER" ] && [ -n "$SERVICE" ] && [ -n "$TG_ARN" ] && [ -n "$REGION" ]; then
  ID_SOURCE="flags"
else
  ID_SOURCE="terraform output (flags override)"
  sc_step "reading Terraform outputs ($ENVIRONMENT)"
  sc_load_outputs "$ENVIRONMENT"
  STATE_ACCOUNT="$(jqr -r '.account_id.value // empty' <<<"$SC_OUTPUTS")"
  [ -n "$CLUSTER" ] || CLUSTER="$(jqr -r '.ecs_cluster_name.value // empty' <<<"$SC_OUTPUTS")"
  [ -n "$SERVICE" ] || SERVICE="$(jqr -r '.ecs_service_names.value["query-api"] // empty' <<<"$SC_OUTPUTS")"
  [ -n "$TG_ARN" ] || TG_ARN="$(jqr -r '.ingress_target_group_arns.value["query-api"] // empty' <<<"$SC_OUTPUTS")"
  out_region="$(jqr -r '.aws_region.value // empty' <<<"$SC_OUTPUTS")"
  if [ -n "$REGION" ] && [ "$REGION" != "$out_region" ]; then
    fail "$E_IDS" "--region $REGION differs from the state's Region $out_region"
  fi
  REGION="$out_region"
  [ -n "$CLUSTER" ] || fail "$E_IDS" "no ecs_cluster_name output; pass --cluster"
  [ -n "$SERVICE" ] || fail "$E_IDS" "no query-api in ecs_service_names (image_tag null?); pass --service"
  [ -n "$TG_ARN" ] || fail "$E_IDS" "no query-api target group in ingress_target_group_arns (ingress off: window closed?); pass --target-group-arn and --load-balancer-suffix from an earlier run-record.json"
fi
[[ "$CLUSTER" =~ ^[A-Za-z0-9_-]{1,255}$ ]] || fail "$E_IDS" "cluster name is not valid: $CLUSTER"
[[ "$SERVICE" =~ ^[A-Za-z0-9_-]{1,255}$ ]] || fail "$E_IDS" "service name is not valid: $SERVICE"
[[ "$REGION" =~ ^[a-z]{2}(-[a-z]+)+-[0-9]$ ]] || fail "$E_IDS" "Region is not valid: $REGION"
[[ "$TG_ARN" =~ ^arn:aws[a-z-]*:elasticloadbalancing:[a-z0-9-]+:[0-9]{12}:targetgroup/[A-Za-z0-9-]{1,32}/[0-9a-f]{16}$ ]] ||
  fail "$E_IDS" "target group ARN is not valid: $TG_ARN"
TG_SUFFIX="targetgroup/${TG_ARN#*:targetgroup/}"
if [ -n "$LB_SUFFIX" ]; then
  [[ "$LB_SUFFIX" =~ ^app/[A-Za-z0-9-]{1,32}/[0-9a-f]{16}$ ]] || fail "$E_IDS" "--load-balancer-suffix must be app/<name>/<16 hex>: $LB_SUFFIX"
fi
RESOURCE_ID="service/$CLUSTER/$SERVICE"
export AWS_REGION="$REGION" AWS_PAGER=""

# --- collection -----------------------------------------------------------------------------------
mkdir "$OUT"
mkdir "$OUT/raw"
if [ -n "$RUN_END" ]; then
  mkdir "$OUT/inputs"
  cp -- "$RUN_END" "$OUT/inputs/run-end.json"
  chmod u+w "$OUT/inputs/run-end.json" 2>/dev/null || true
fi
COLLECT_START="$(date -u +%Y-%m-%dT%H:%M:%SZ)"
CALLS_TSV="$OUT/.calls.tsv"
: >"$CALLS_TSV"
FAILED=0

# call <name> <command...>: stdout to raw/<name>.json, stderr kept only if non-empty. Never
# printed: an AWS error message can name the caller's ARN (and so the account).
call() {
  local name="$1" rc=0 err t
  shift
  t="$(date -u +%Y-%m-%dT%H:%M:%SZ)"
  err="$({ "$@" >"$OUT/raw/$name.json"; } 2>&1)" || rc=$?
  [ -z "$err" ] || printf '%s\n' "$err" >"$OUT/raw/$name.stderr"
  printf '%s\t%s\t%s\t%s\n' "$name" "$rc" "$t" "$*" >>"$CALLS_TSV"
  if [ "$rc" -eq 0 ]; then
    sc_check "$name" PASS "raw/$name.json"
  else
    sc_check "$name" FAIL "exit $rc (stderr kept in raw/$name.stderr, not shown)"
    FAILED=$((FAILED + 1))
  fi
  return "$rc"
}

sc_step "collecting $START_ISO .. $END_ISO for $RESOURCE_ID ($REGION) into $OUT"
call sts-get-caller-identity aws sts get-caller-identity --output json ||
  fail "$E_INCOMPLETE" "sts get-caller-identity failed; nothing else collected (see $OUT/raw)"
ACCOUNT="$(jqr -r '.Account // empty' "$OUT/raw/sts-get-caller-identity.json")"
if [ -n "$STATE_ACCOUNT" ] && [ "$ACCOUNT" != "$STATE_ACCOUNT" ]; then
  fail "$E_ACCOUNT" "the AWS credentials are not for the account in the $ENVIRONMENT Terraform state (neither ID is printed); nothing else collected"
fi
TG_ACCOUNT="$(cut -d: -f5 <<<"$TG_ARN")"
[ "$ACCOUNT" = "$TG_ACCOUNT" ] ||
  fail "$E_ACCOUNT" "the AWS credentials are not for the target group's account (neither ID is printed); nothing else collected"

call ecs-describe-services aws ecs describe-services --cluster "$CLUSTER" --services "$SERVICE" --output json || true
call autoscaling-scalable-targets aws application-autoscaling describe-scalable-targets \
  --service-namespace ecs --resource-ids "$RESOURCE_ID" --output json || true
call autoscaling-scaling-activities aws application-autoscaling describe-scaling-activities \
  --service-namespace ecs --resource-id "$RESOURCE_ID" --output json || true

# Target-tracking alarms (read-only). Empty results are kept as returned and counted as 0.
ALARM_PREFIX="TargetTracking-$RESOURCE_ID-"
ALARMS_NOW=null ALARM_HIST_ALL=null ALARM_HIST_MATCH=null
if call cloudwatch-describe-alarms aws cloudwatch describe-alarms --alarm-name-prefix "$ALARM_PREFIX" --output json; then
  ALARMS_NOW="$(jqr '[.MetricAlarms[]?] | length' "$OUT/raw/cloudwatch-describe-alarms.json" 2>/dev/null)" || ALARMS_NOW=null
  [ -n "$ALARMS_NOW" ] || ALARMS_NOW=null
  sc_info "alarms now named $ALARM_PREFIX*: $ALARMS_NOW (0 after the window is closed: the alarms go with the tracking policy)"
fi
if call cloudwatch-alarm-history aws cloudwatch describe-alarm-history --start-date "$START_ISO" --end-date "$END_ISO" --output json; then
  ALARM_HIST_ALL="$(jqr '[.AlarmHistoryItems[]?] | length' "$OUT/raw/cloudwatch-alarm-history.json" 2>/dev/null)" || ALARM_HIST_ALL=null
  ALARM_HIST_MATCH="$(jqr --arg p "$ALARM_PREFIX" '[.AlarmHistoryItems[]? | select((.AlarmName // "") | startswith($p))] | length' "$OUT/raw/cloudwatch-alarm-history.json" 2>/dev/null)" || ALARM_HIST_MATCH=null
  [ -n "$ALARM_HIST_ALL" ] || ALARM_HIST_ALL=null
  [ -n "$ALARM_HIST_MATCH" ] || ALARM_HIST_MATCH=null
  sc_info "alarm history in the window: $ALARM_HIST_ALL item(s) in the Region, $ALARM_HIST_MATCH for $ALARM_PREFIX*"
fi

LB_SOURCE="flag"
LB_CHECK="ok"
if [ -z "$LB_SUFFIX" ]; then
  LB_SOURCE="elbv2 describe-target-groups"
  if call elbv2-describe-target-groups aws elbv2 describe-target-groups --target-group-arns "$TG_ARN" --output json; then
    lb_arn="$(jqr -r '.TargetGroups[0].LoadBalancerArns[0] // empty' "$OUT/raw/elbv2-describe-target-groups.json")" || lb_arn=""
    if [ -z "$lb_arn" ]; then
      LB_CHECK="no load balancer attached"
      printf '==> WARNING no load balancer for the target group: the load balancer metrics use the TargetGroup dimension only\n'
    else
      LB_SUFFIX="${lb_arn#*:loadbalancer/}"
      if ! [[ "$LB_SUFFIX" =~ ^app/[A-Za-z0-9-]{1,32}/[0-9a-f]{16}$ ]]; then
        # An ALB is attached but its ARN is not understood: fail the run (exit 7) rather than
        # silently dropping the LoadBalancer dimension.
        LB_SUFFIX=""
        LB_CHECK="FAIL: load balancer ARN not app/<name>/<16 hex>"
        sc_check load-balancer-suffix FAIL "the load balancer ARN from describe-target-groups is not app/<name>/<16 hex>; the LoadBalancer dimension is not used"
        FAILED=$((FAILED + 1))
      fi
    fi
  else
    LB_CHECK="describe-target-groups failed"
    printf '==> WARNING describe-target-groups failed: the load balancer metrics use the TargetGroup dimension only\n'
  fi
fi

jq -n --arg tg "$TG_SUFFIX" --arg lb "$LB_SUFFIX" --arg c "$CLUSTER" --arg s "$SERVICE" '
  def alb($name; $stat; $id):
    { Id: $id, ReturnData: true,
      MetricStat: { Period: 60, Stat: $stat,
        Metric: { Namespace: "AWS/ApplicationELB", MetricName: $name,
          Dimensions: ([{ Name: "TargetGroup", Value: $tg }] + (if $lb == "" then [] else [{ Name: "LoadBalancer", Value: $lb }] end)) } } };
  def ecs($name; $stat; $id):
    { Id: $id, ReturnData: true,
      MetricStat: { Period: 60, Stat: $stat,
        Metric: { Namespace: "ECS/ContainerInsights", MetricName: $name,
          Dimensions: [{ Name: "ClusterName", Value: $c }, { Name: "ServiceName", Value: $s }] } } };
  [ alb("RequestCountPerTarget"; "Sum"; "req_per_target"),
    alb("RequestCount"; "Sum"; "req_total"),
    alb("HealthyHostCount"; "Minimum"; "healthy_min"),
    ecs("DesiredTaskCount"; "Maximum"; "desired_max"),
    ecs("RunningTaskCount"; "Minimum"; "running_min"),
    ecs("RunningTaskCount"; "Maximum"; "running_max") ]' >"$OUT/metric-queries.json"
call cloudwatch-metric-data aws cloudwatch get-metric-data --start-time "$START_ISO" --end-time "$END_ISO" \
  --scan-by TimestampAscending --metric-data-queries "file://$(sc_native_path "$OUT/metric-queries.json")" --output json || true
if [ -s "$OUT/raw/cloudwatch-metric-data.json" ]; then
  jqr -r '.MetricDataResults[]? | "    series \(.Id): \(.Values | length) points, \(.StatusCode)"' "$OUT/raw/cloudwatch-metric-data.json" || true
fi

COLLECT_END="$(date -u +%Y-%m-%dT%H:%M:%SZ)"
SHA="$(git rev-parse --verify 'HEAD^{commit}' 2>/dev/null || printf 'unknown')"
# "clean" only if both files are committed and unmodified (untracked counts as modified).
SCRIPT_STATE="modified"
if st="$(git status --porcelain -- scripts/evidence/collect-scale-window.sh scripts/deploy/lib/common.sh 2>/dev/null)" && [ -z "$st" ] &&
  git ls-files --error-unmatch scripts/evidence/collect-scale-window.sh >/dev/null 2>&1; then
  SCRIPT_STATE="clean"
fi
jq -n \
  --arg tool "scripts/evidence/collect-scale-window.sh" --arg sha "$SHA" --arg script_state "$SCRIPT_STATE" \
  --arg env "$ENVIRONMENT" --arg region "$REGION" --arg account "$ACCOUNT" \
  --arg wstart "$START_ISO" --arg wend "$END_ISO" --arg cstart "$COLLECT_START" --arg cend "$COLLECT_END" \
  --arg cluster "$CLUSTER" --arg service "$SERVICE" --arg rid "$RESOURCE_ID" --arg tg "$TG_ARN" \
  --arg tgs "$TG_SUFFIX" --arg lbs "$LB_SUFFIX" --arg idsrc "$ID_SOURCE" --arg lbsrc "$LB_SOURCE" --arg lbcheck "$LB_CHECK" \
  --arg wsrc "$WINDOW_SOURCE" --argjson run_end "$RUN_END_JSON" --arg aprefix "$ALARM_PREFIX" \
  --argjson anow "$ALARMS_NOW" --argjson hall "$ALARM_HIST_ALL" --argjson hmatch "$ALARM_HIST_MATCH" \
  --rawfile calls "$CALLS_TSV" '
  { tool: $tool, git_commit: $sha, script_state: $script_state, environment: $env, region: $region,
    aws_account: $account,
    window_utc: { start: $wstart, end: $wend, metric_period_seconds: 60, source: $wsrc },
    run_end: $run_end,
    alarms: { name_prefix: $aprefix, name_prefix_basis: "INFERRED Application Auto Scaling naming",
      current_count: $anow, history_items_in_region: $hall, history_items_matching_prefix: $hmatch,
      history_scope: "describe-alarm-history over the window, all alarms in the Region (no prefix filter in the API); raw/cloudwatch-alarm-history.json is unfiltered" },
    collected_utc: { start: $cstart, end: $cend },
    identifiers: { source: $idsrc, cluster: $cluster, service: $service, scalable_resource_id: $rid,
      target_group_arn: $tg, target_group_suffix: $tgs,
      load_balancer_suffix: (if $lbs == "" then null else $lbs end), load_balancer_suffix_source: $lbsrc, load_balancer_check: $lbcheck },
    calls: [ $calls | split("\n")[] | select(length > 0) | split("\t")
             | { name: .[0], exit_status: (.[1] | tonumber), started_utc: .[2], command: .[3],
                 output: ("raw/" + .[0] + ".json") } ],
    complete: ([ $calls | split("\n")[] | select(length > 0) | split("\t")[1] ] | all(. == "0")) and ($lbcheck | startswith("FAIL") | not),
    notes: [ "Read-only AWS calls only (sts get-caller-identity, ecs describe-services, application-autoscaling describe-scalable-targets and describe-scaling-activities, cloudwatch describe-alarms and describe-alarm-history, elbv2 describe-target-groups, cloudwatch get-metric-data).",
             "An empty alarm list or alarm history is recorded as returned (count 0); it is not evidence that no alarm changed state.",
             "ecs describe-services returns at most the 100 most recent service events.",
             "Metric values are as CloudWatch returned them; an empty series is not evidence of zero." ] }' >"$OUT/run-record.json"
mv "$CALLS_TSV" "$OUT/raw/calls.tsv"
(cd "$OUT" && find . -type f ! -name SHA256SUMS ! -name SHA256SUMS.tmp | LC_ALL=C sort | sed 's|^\./||' | while IFS= read -r f; do sha256sum -- "$f"; done) >"$OUT/SHA256SUMS.tmp"
mv "$OUT/SHA256SUMS.tmp" "$OUT/SHA256SUMS"

if [ "$FAILED" -gt 0 ]; then
  printf '==> RESULT INCOMPLETE: %s call(s) or check(s) failed; evidence in %s (run-record.json, SHA256SUMS)\n' "$FAILED" "$OUT"
  exit "$E_INCOMPLETE"
fi
printf '==> RESULT collected: %s (run-record.json, SHA256SUMS)\n' "$OUT"
