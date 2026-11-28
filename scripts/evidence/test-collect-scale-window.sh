#!/usr/bin/env bash
# scripts/evidence/test-collect-scale-window.sh: offline self-test of
# scripts/evidence/collect-scale-window.sh, and of handing its output to
# scripts/evidence/archive-evidence.sh --cloudwatch-export.
#
# WHO RUNS IT: infra-engineer, code-reviewer evidence, anyone. It makes no network or AWS call:
#   every case runs collect-scale-window.sh with a PATH that holds only stub aws and terraform
#   commands (written by setup), wrappers for the real git and jq, and /usr/bin:/bin. The stub
#   terraform does nothing on init, so the repository's .terraform directory is not touched.
#   Nothing is written inside this repository (case 07 checks that a refused --out inside it is
#   not created). The archive cases (A1-A5) run archive-evidence.sh with the same kind of stub
#   PATH (its `terraform version` reaches the stub) and --out inside <dir>.
#   The missing-tool case (12) runs with PATH = <dir>/c12/bin ONLY (plus a wrapper for the real
#   bash, which env needs to start the script), so a real aws in /usr/bin or /bin cannot satisfy
#   the tool check.
#
# Three steps, because the PreToolUse guard refuses script chains deeper than three levels
# (this script -> collect-scale-window.sh -> common.sh), so this script never runs the collector:
#   1. bash scripts/evidence/test-collect-scale-window.sh setup <dir>
#        <dir>: an absolute path OUTSIDE the repository that does not exist yet (its parent
#        must). Writes one directory per case (stubs and a fake.env), the run-end.json fixtures,
#        cases.tsv, commands.txt.
#   2. From the repository root, run the lines of <dir>/commands.txt as written (in order: the
#        archive lines use the output of case 01).
#   3. bash scripts/evidence/test-collect-scale-window.sh verify <dir>
#        Checks each case's exit status and output lines, that only read-only AWS operations
#        were called (and none at all by a refused run), the metric queries (RequestCountPerTarget,
#        60 s, Sum, the target group and load balancer dimensions), the alarm calls (name prefix,
#        history over the window) and counts, the window and its source (flags or --run-end),
#        run-record.json fields, that SHA256SUMS verifies, that the AWS account ID never appears
#        in the output, CRLF tolerance (FAKE_CRLF=1: stub aws and the jq wrapper end every line
#        in CR LF), and the archive cases: A1 hand-off (every collector file COLLECTED,
#        unredacted, with the collector's sha256), A2 (a directory as --cloudwatch-export
#        refused), A3 (a CRLF file with no address copied byte for byte, redacted=false), A4 (an
#        address replaced by <redacted-email>, redacted=true), A5 (an address plus a key pattern:
#        refused, nothing written).
#        Exit 0 if every case passed, 1 otherwise.
#
# Requires: bash >= 4.4, git, jq, sha256sum.
set -euo pipefail

REPO_ROOT="$(git rev-parse --show-toplevel)"
REPO_ROOT="$(cd "$REPO_ROOT" && pwd -P)"
ACCOUNT="123456789012"
TG_ARN="arn:aws:elasticloadbalancing:us-east-2:$ACCOUNT:targetgroup/scholarchain-dev-query-api/fedcba9876543210"
TG_SUFFIX="targetgroup/scholarchain-dev-query-api/fedcba9876543210"
LB_SUFFIX="app/scholarchain-dev-alb/0123456789abcdef"
ALARM_PREFIX="TargetTracking-service/scholarchain-dev/scholarchain-dev-query-api-"
W_START="2026-11-20T14:00:00Z"
W_END="2026-11-20T16:00:00Z"
# Every file case 01 must produce; the archive case A1 passes exactly these.
ARCHIVE_FILES="SHA256SUMS metric-queries.json raw/autoscaling-scalable-targets.json raw/autoscaling-scaling-activities.json raw/calls.tsv raw/cloudwatch-alarm-history.json raw/cloudwatch-describe-alarms.json raw/cloudwatch-metric-data.json raw/ecs-describe-services.json raw/elbv2-describe-target-groups.json raw/sts-get-caller-identity.json run-record.json"

die() {
  printf '==> FAIL %s\n' "$*" >&2
  exit 2
}

# id  expected-rc  kind  fake settings  extra  patterns (";;"-separated fixed strings)
# kind: ok (collected, every call passed) | partial (collected, a call failed) | refused (no AWS
#   call, no output directory) | early (stopped after sts: no other AWS call)
# extra: - flags flagsnolb noflag claudecode badenv outexists outinrepo badstart endbefore
#        toolong future runend runendmatch runendconflict runendmissing runendbad runendnoscale
#        runendbadtime runendall runendwarn phasesnorunend lbbad runendendconflict runendquery
#        runendbadsel runendbadend runendlong runendmissingfield outtab
CASES=$(
  cat <<'EOF'
01	0	ok	-	-	==> CHECK sts-get-caller-identity PASS;;==> CHECK ecs-describe-services PASS;;==> CHECK autoscaling-scaling-activities PASS;;==> CHECK cloudwatch-describe-alarms PASS;;==> CHECK cloudwatch-alarm-history PASS;;alarms now named TargetTracking-service/scholarchain-dev/scholarchain-dev-query-api-*: 2;;alarm history in the window: 3 item(s) in the Region, 2 for TargetTracking-service/scholarchain-dev/scholarchain-dev-query-api-*;;==> CHECK elbv2-describe-target-groups PASS;;==> CHECK cloudwatch-metric-data PASS;;series req_per_target: 3 points, Complete;;==> RESULT collected
02	0	ok	-	flags	==> CHECK cloudwatch-metric-data PASS;;==> RESULT collected
03	3	refused	-	noflag	refused: collect-scale-window.sh is human-run only
04	3	refused	-	claudecode	inside a Claude Code session
05	3	refused	-	badenv	environment 'prod' is not approved
06	3	refused	-	outexists	already exists
07	3	refused	-	outinrepo	--out must be outside the repository
08	2	refused	-	badstart	--start must be UTC
09	2	refused	-	endbefore	--end must be after --start
10	2	refused	-	toolong	longer than 24 h
11	2	refused	-	future	--end is in the future
12	4	refused	-	-	required command not found on PATH: aws
13	7	partial	FAKE_CW=fail	-	==> CHECK cloudwatch-metric-data FAIL exit 254;;==> RESULT INCOMPLETE: 1 call(s) or check(s) failed
14	6	early	FAKE_ACCOUNT=210987654321	-	not for the account in the dev Terraform state (neither ID is printed)
15	5	refused	FAKE_TF=noingress	-	no query-api target group in ingress_target_group_arns
16	0	ok	FAKE_ELB=nolb	flagsnolb	no load balancer for the target group;;==> RESULT collected
17	0	ok	-	runend	collecting 2026-11-20T14:00:00Z .. 2026-11-20T14:45:11Z;;==> RESULT collected
18	0	ok	-	runendmatch	collecting 2026-11-20T14:00:00Z .. 2026-11-20T14:45:11Z;;==> RESULT collected
19	2	refused	-	runendconflict	--start 2026-11-20T13:59:00Z conflicts with the --run-end window start 2026-11-20T14:00:00Z
20	2	refused	-	runendmissing	is not a file
21	2	refused	-	runendbad	not JSON, or no phases array
22	2	refused	-	runendnoscale	has no scale phase
23	2	refused	-	runendbadtime	phase 'scale-burst' has no valid startUtc
24	0	ok	-	runendall	collecting 2026-11-20T13:50:00Z .. 2026-11-20T14:45:11Z;;==> RESULT collected
25	0	ok	-	runendwarn	WARNING: run-end phase 'scale-idle' has status 'interrupted';;WARNING: run-end status is 'interrupted';;collecting 2026-11-20T14:00:00Z .. 2026-11-20T14:30:00Z;;==> RESULT collected
26	2	refused	-	phasesnorunend	--run-end-phases needs --run-end
27	0	ok	FAKE_ALARMS=none	-	alarms now named TargetTracking-service/scholarchain-dev/scholarchain-dev-query-api-*: 0;;==> RESULT collected
28	7	partial	FAKE_ALARMHIST=fail	-	==> CHECK cloudwatch-alarm-history FAIL exit 254;;==> RESULT INCOMPLETE: 1 call(s) or check(s) failed
29	0	ok	FAKE_CRLF=1	-	==> CHECK elbv2-describe-target-groups PASS;;alarms now named TargetTracking-service/scholarchain-dev/scholarchain-dev-query-api-*: 2;;==> RESULT collected
30	0	ok	FAKE_CRLF=1	runend	collecting 2026-11-20T14:00:00Z .. 2026-11-20T14:45:11Z;;==> RESULT collected
31	7	partial	FAKE_ELB=badarn	lbbad	==> CHECK load-balancer-suffix FAIL;;==> RESULT INCOMPLETE: 1 call(s) or check(s) failed
32	2	refused	-	runendendconflict	--end 2026-11-20T14:46:00Z conflicts with the --run-end window end 2026-11-20T14:45:11Z
33	0	ok	-	runendquery	collecting 2026-11-20T13:50:00Z .. 2026-11-20T13:55:00Z;;==> RESULT collected
34	2	refused	-	runendbadsel	--run-end-phases must be scale, query or all (got 'bogus')
35	2	refused	-	runendbadend	phase 'scale-idle' has no valid endUtc
36	2	refused	-	runendlong	longer than 24 h
37	2	refused	-	runendmissingfield	selected phase 1 ('scale-burst') has no status
38	2	refused	-	outtab	paths must not contain a tab or a newline
EOF
)

write_stubs() { # <bin dir> <git> <jq> <missing tool or -> <bash>
  local bin="$1" git_real="$2" jq_real="$3" missing="$4" bash_real="$5"
  mkdir -p "$bin"
  if [ "$missing" != "-" ]; then
    printf '#!%s\nexec "%s" "$@"\n' "$bash_real" "$bash_real" >"$bin/bash"
  fi
  printf '#!/usr/bin/env bash\nexec "%s" "$@"\n' "$git_real" >"$bin/git"
  # jq wrapper: with FAKE_CRLF=1 in fake.env every output line ends in CR LF (as jq on Windows
  # writes), whatever the platform.
  printf '#!/usr/bin/env bash\nhere="$(cd "$(dirname "$0")/.." && pwd)"\n[ ! -f "$here/fake.env" ] || source "$here/fake.env"\nif [ "${FAKE_CRLF:-}" = 1 ]; then set -o pipefail; "%s" "$@" | sed '"'"'s/$/\\r/'"'"'; exit $?; fi\nexec "%s" "$@"\n' "$jq_real" "$jq_real" >"$bin/jq"

  if [ "$missing" != "aws" ]; then
    cat >"$bin/aws" <<'STUB'
#!/usr/bin/env bash
# Stub aws for test-collect-scale-window.sh: logs its argv and answers read calls from fake.env.
here="$(cd "$(dirname "$0")/.." && pwd)"
source "$here/fake.env"
# FAKE_CRLF=1: answer with CR LF line ends (re-runs itself once and converts the output).
if [ "${FAKE_CRLF:-}" = 1 ] && [ -z "${STUB_CRLF_INNER:-}" ]; then
  set -o pipefail
  STUB_CRLF_INNER=1 "$0" "$@" | sed 's/$/\r/'
  exit $?
fi
{ printf 'aws'; for a in "$@"; do printf ' [%s]' "$a"; done; printf '\n'; } >>"$here/calls.log"
acct="${FAKE_ACCOUNT:-123456789012}"
case "$1 $2" in
  "sts get-caller-identity")
    printf '{"UserId":"AROASTUBSTUBSTUB:stub","Account":"%s","Arn":"arn:aws:sts::%s:assumed-role/stub-plan-verify/stub"}\n' "$acct" "$acct" ;;
  "ecs describe-services")
    printf '{"services":[{"serviceName":"scholarchain-dev-query-api","desiredCount":1,"runningCount":1,"pendingCount":0,"deployments":[{"status":"PRIMARY","rolloutState":"COMPLETED"}],"events":[{"id":"e2","createdAt":"2026-11-20T15:40:00+00:00","message":"(service scholarchain-dev-query-api) has reached a steady state."},{"id":"e1","createdAt":"2026-11-20T14:20:00+00:00","message":"(service scholarchain-dev-query-api) has started 2 tasks."}]}],"failures":[]}\n' ;;
  "application-autoscaling describe-scalable-targets")
    printf '{"ScalableTargets":[{"ServiceNamespace":"ecs","ResourceId":"service/scholarchain-dev/scholarchain-dev-query-api","MinCapacity":1,"MaxCapacity":3}]}\n' ;;
  "application-autoscaling describe-scaling-activities")
    printf '{"ScalingActivities":[{"ActivityId":"a1","Description":"Setting desired count to 3.","StartTime":"2026-11-20T14:19:00+00:00","StatusCode":"Successful"}]}\n' ;;
  "cloudwatch describe-alarms")
    if [ "${FAKE_ALARMS:-}" = none ]; then
      printf '{"MetricAlarms":[],"CompositeAlarms":[]}\n'
    else
      printf '{"MetricAlarms":[{"AlarmName":"TargetTracking-service/scholarchain-dev/scholarchain-dev-query-api-AlarmHigh-11111111-2222-3333-4444-555555555555","StateValue":"OK","MetricName":"RequestCountPerTarget","Threshold":20.0},{"AlarmName":"TargetTracking-service/scholarchain-dev/scholarchain-dev-query-api-AlarmLow-66666666-7777-8888-9999-000000000000","StateValue":"INSUFFICIENT_DATA","MetricName":"RequestCountPerTarget","Threshold":18.0}],"CompositeAlarms":[]}\n'
    fi ;;
  "cloudwatch describe-alarm-history")
    if [ "${FAKE_ALARMHIST:-}" = fail ]; then
      printf 'An error occurred (AccessDenied) when calling the DescribeAlarmHistory operation: User: arn:aws:sts::%s:assumed-role/stub/stub is not authorized\n' "$acct" >&2
      exit 254
    fi
    printf '{"AlarmHistoryItems":[{"AlarmName":"TargetTracking-service/scholarchain-dev/scholarchain-dev-query-api-AlarmHigh-11111111-2222-3333-4444-555555555555","Timestamp":"2026-11-20T14:05:00+00:00","HistoryItemType":"StateUpdate","HistorySummary":"Alarm updated from OK to ALARM"},{"AlarmName":"TargetTracking-service/scholarchain-dev/scholarchain-dev-query-api-AlarmLow-66666666-7777-8888-9999-000000000000","Timestamp":"2026-11-20T14:40:00+00:00","HistoryItemType":"StateUpdate","HistorySummary":"Alarm updated from INSUFFICIENT_DATA to ALARM"},{"AlarmName":"scholarchain-dev-other","Timestamp":"2026-11-20T14:10:00+00:00","HistoryItemType":"StateUpdate","HistorySummary":"Alarm updated from OK to INSUFFICIENT_DATA"}]}\n' ;;
  "elbv2 describe-target-groups")
    if [ "${FAKE_ELB:-}" = nolb ]; then
      printf '{"TargetGroups":[{"TargetGroupArn":"x","LoadBalancerArns":[]}]}\n'
    elif [ "${FAKE_ELB:-}" = badarn ]; then
      printf '{"TargetGroups":[{"TargetGroupArn":"x","LoadBalancerArns":["arn:aws:elasticloadbalancing:us-east-2:%s:loadbalancer/net/scholarchain-dev-nlb/0123456789abcdef"]}]}\n' "$acct"
    else
      printf '{"TargetGroups":[{"TargetGroupArn":"x","LoadBalancerArns":["arn:aws:elasticloadbalancing:us-east-2:%s:loadbalancer/app/scholarchain-dev-alb/0123456789abcdef"]}]}\n' "$acct"
    fi ;;
  "cloudwatch get-metric-data")
    shift 2
    while [ $# -gt 0 ]; do
      case "$1" in
        --metric-data-queries) cat "${2#file://}" >"$here/queries-seen.json"; shift 2 ;;
        *) shift ;;
      esac
    done
    if [ "${FAKE_CW:-}" = fail ]; then
      printf 'An error occurred (AccessDenied) when calling the GetMetricData operation: User: arn:aws:sts::%s:assumed-role/stub/stub is not authorized\n' "$acct" >&2
      exit 254
    fi
    printf '{"MetricDataResults":[{"Id":"req_per_target","Label":"RequestCountPerTarget","Timestamps":["2026-11-20T14:00:00+00:00","2026-11-20T14:01:00+00:00","2026-11-20T14:02:00+00:00"],"Values":[12.0,30.0,18.0],"StatusCode":"Complete"},{"Id":"desired_max","Label":"DesiredTaskCount","Timestamps":[],"Values":[],"StatusCode":"Complete"}],"Messages":[]}\n' ;;
  *) printf 'stub aws: unexpected command\n' >&2; exit 252 ;;
esac
STUB
  fi

  cat >"$bin/terraform" <<'STUB'
#!/usr/bin/env bash
# Stub terraform for test-collect-scale-window.sh: init (no-op), workspace show, output -json only.
here="$(cd "$(dirname "$0")/.." && pwd)"
source "$here/fake.env"
{ printf 'terraform'; for a in "$@"; do printf ' [%s]' "$a"; done; printf '\n'; } >>"$here/calls.log"
tg='{"query-api":"arn:aws:elasticloadbalancing:us-east-2:123456789012:targetgroup/scholarchain-dev-query-api/fedcba9876543210"}'
[ "${FAKE_TF:-}" != noingress ] || tg='{}'
case "${2:-} ${3:-}" in
  "init "*) exit 0 ;;
  "workspace show") printf 'default\n' ;;
  "output -json")
    printf '{"environment":{"value":"dev"},"project":{"value":"scholarchain"},"name_prefix":{"value":"scholarchain-dev"},"aws_region":{"value":"us-east-2"},"account_id":{"value":"123456789012"},"ecs_cluster_name":{"value":"scholarchain-dev"},"ecs_service_names":{"value":{"query-api":"scholarchain-dev-query-api"}},"ingress_target_group_arns":{"value":%s}}\n' "$tg" ;;
  *) printf 'stub terraform: unexpected command\n' >&2; exit 1 ;;
esac
STUB
  chmod +x "$bin"/*
}

# run-end.json fixtures in the format load-tests/experiment-d/run-load-d.sh writes (finalize()).
write_run_end() { # <status> <phases JSON entries> <file>
  printf '{\n  "runId": "selftest-run",\n  "status": "%s",\n  "exitCode": 0,\n  "endedUtc": "2026-11-20T14:45:11.000Z",\n  "phases": [%s\n  ],\n  "evidenceWindowUtc": {"start": "2026-11-20T13:50:00.000Z", "end": "2026-11-20T14:45:10.900Z"},\n  "rawSha256Sums": "raw/SHA256SUMS"\n}\n' "$1" "$2" >"$3"
}
write_fixtures() { # <dir>
  local d="$1" q b i
  q='
    {"phase": "query", "planned": 40, "startUtc": "2026-11-20T13:50:00.000Z", "endUtc": "2026-11-20T13:55:00.000Z", "status": "complete"}'
  b='
    {"phase": "scale-burst", "planned": 1800, "startUtc": "2026-11-20T14:00:00.250Z", "endUtc": "2026-11-20T14:15:05.100Z", "status": "complete"}'
  i='
    {"phase": "scale-idle", "planned": 60, "startUtc": "2026-11-20T14:15:10.000Z", "endUtc": "2026-11-20T14:45:10.900Z", "status": "complete"}'
  write_run_end complete "$q,$b,$i" "$d/re-ok.json"
  write_run_end complete "$q" "$d/re-noscale.json"
  write_run_end complete "$q,${b/2026-11-20T14:00:00.250Z/2026-11-20 14:00}" "$d/re-badtime.json"
  write_run_end interrupted "$q,$b,
    {\"phase\": \"scale-idle\", \"planned\": 60, \"startUtc\": \"2026-11-20T14:15:10.000Z\", \"endUtc\": \"2026-11-20T14:30:00.000Z\", \"status\": \"interrupted\"}" "$d/re-warn.json"
  printf '{"runId": "selftest-run", "phases": [ {"phase": "scale-burst"\n' >"$d/re-bad.json"
  write_run_end complete "$q,$b,${i/2026-11-20T14:45:10.900Z/2026-11-20T14:45:10.900}" "$d/re-badend.json"
  write_run_end complete "$q,$b,${i/2026-11-20T14:45:10.900Z/2026-11-21T14:00:01.000Z}" "$d/re-long.json"
  write_run_end complete "$q,${b/, \"status\": \"complete\"/},$i" "$d/re-missingfield.json"
}
# Archive redaction fixtures: a CRLF file with no address, a file with an address, and a file
# with an address and an AWS access key ID pattern (built from two parts, a dummy value).
write_archive_fixtures() { # <dir>
  mkdir -p "$1/afix"
  printf '{"a": 1}\r\n{"b": 2}\r\n' >"$1/afix/crlf-no-address.json"
  printf 'alert subscription: ops@example.invalid\nend\n' >"$1/afix/with-address.txt"
  printf 'alert subscription: <redacted-email>\nend\n' >"$1/afix/with-address.expected"
  printf 'ops@example.invalid\nkey %s%s\n' AKIA EXAMPLEEXAMPLE12 >"$1/afix/address-and-key.txt"
}

setup() {
  local dir="${1:-}" parent git_real jq_real bash_real id rc kind fake extra pats c path missing f a
  [ -n "$dir" ] || die "usage: test-collect-scale-window.sh setup <absolute dir outside the repository>"
  [[ "$dir" == /* ]] || die "<dir> must be absolute"
  [ ! -e "$dir" ] || die "$dir already exists"
  [ -d "$(dirname "$dir")" ] || die "the parent of $dir does not exist"
  parent="$(cd "$(dirname "$dir")" && pwd -P)"
  case "$parent/" in "$REPO_ROOT"/*) die "$dir is inside the repository" ;; esac
  dir="$parent/$(basename "$dir")"
  git_real="$(command -v git)"
  jq_real="$(command -v jq)" || die "jq is not on PATH"
  bash_real="$(command -v bash)"
  mkdir -p "$dir/out" "$dir/evidence"
  printf 'bucket = "stub"\n' >"$dir/dev.backend.hcl"
  write_fixtures "$dir"
  printf '%s\n' "$CASES" >"$dir/cases.tsv"
  : >"$dir/commands.txt"
  while IFS=$'\t' read -r id rc kind fake extra pats; do
    c="$dir/c$id"
    mkdir -p "$c"
    : >"$c/calls.log"
    missing="-"
    [ "$id" != 12 ] || missing="aws"
    write_stubs "$c/bin" "$git_real" "$jq_real" "$missing" "$bash_real"
    if [ "$fake" = "-" ]; then : >"$c/fake.env"; else printf '%s\n' "$fake" >"$c/fake.env"; fi
    local pre="env -u CLAUDECODE" flag="SCALE_EVIDENCE_HUMAN_RUN=1" envarg="dev" start="$W_START" end="$W_END"
    local out="$dir/evidence/$id" more="" win
    path="$c/bin:/usr/bin:/bin"
    [ "$missing" = "-" ] || path="$c/bin"
    win=""
    case "$extra" in
      flags) more="--cluster scholarchain-dev --service scholarchain-dev-query-api --target-group-arn $TG_ARN --region us-east-2 --load-balancer-suffix $LB_SUFFIX" ;;
      flagsnolb) more="--cluster scholarchain-dev --service scholarchain-dev-query-api --target-group-arn $TG_ARN --region us-east-2" ;;
      noflag) flag="" ;;
      claudecode) pre="env CLAUDECODE=1" ;;
      badenv) envarg="prod" ;;
      outexists) mkdir -p "$out" ;;
      outinrepo) out="$REPO_ROOT/zz-collect-scale-window-selftest-$id" ;;
      badstart) start="2026-11-20 14:00" ;;
      endbefore) end="2026-11-20T13:00:00Z" ;;
      toolong) end="2026-11-21T14:00:01Z" ;;
      future) start="2098-12-31T23:00:00Z"; end="2099-01-01T00:00:00Z" ;;
      runend) win="--run-end $dir/re-ok.json" ;;
      runendmatch) win="--run-end $dir/re-ok.json --run-end-phases scale --start '2026-11-20T14:00:00Z' --end '2026-11-20T14:45:11Z'" ;;
      runendconflict) win="--run-end $dir/re-ok.json --start '2026-11-20T13:59:00Z'" ;;
      runendmissing) win="--run-end $dir/re-does-not-exist.json" ;;
      runendbad) win="--run-end $dir/re-bad.json" ;;
      runendnoscale) win="--run-end $dir/re-noscale.json" ;;
      runendbadtime) win="--run-end $dir/re-badtime.json" ;;
      runendall) win="--run-end $dir/re-ok.json --run-end-phases all" ;;
      runendwarn) win="--run-end $dir/re-warn.json" ;;
      phasesnorunend) more="--run-end-phases scale" ;;
      runendendconflict) win="--run-end $dir/re-ok.json --end '2026-11-20T14:46:00Z'" ;;
      runendquery) win="--run-end $dir/re-ok.json --run-end-phases query" ;;
      runendbadsel) win="--run-end $dir/re-ok.json --run-end-phases bogus" ;;
      runendbadend) win="--run-end $dir/re-badend.json" ;;
      runendlong) win="--run-end $dir/re-long.json" ;;
      runendmissingfield) win="--run-end $dir/re-missingfield.json" ;;
      outtab) more="--out '$dir/evidence/tab"$'\t'"x'" ;;
    esac
    [ -n "$win" ] || win="--start '$start' --end '$end'"
    printf '%s\n' "$out" >"$c/out-path.txt"
    printf "%s PATH=%s SCHOLARCHAIN_BACKEND_CONFIG=%s/dev.backend.hcl %s bash scripts/evidence/collect-scale-window.sh %s %s --out %s %s >%s/out/%s.txt 2>&1; echo \$? >%s/out/%s.rc\n" \
      "$pre" "$path" "$dir" "$flag" "$envarg" "$win" "$out" "$more" "$dir" "$id" "$dir" "$id" >>"$dir/commands.txt"
  done <<<"$CASES"

  # Archive hand-off: A1 passes every file of case 01's output; A2 passes the directory itself.
  mkdir -p "$dir/ca"
  : >"$dir/ca/calls.log"
  : >"$dir/ca/fake.env"
  write_stubs "$dir/ca/bin" "$git_real" "$jq_real" "-" "$bash_real"
  a=""
  for f in $ARCHIVE_FILES; do a="$a --cloudwatch-export $dir/evidence/01/$f"; done
  printf 'PATH=%s bash scripts/evidence/archive-evidence.sh dev --label scale-window-selftest --out %s%s >%s/out/A1.txt 2>&1; echo $? >%s/out/A1.rc\n' \
    "$dir/ca/bin:/usr/bin:/bin" "$dir/archive" "$a" "$dir" "$dir" >>"$dir/commands.txt"
  printf 'PATH=%s bash scripts/evidence/archive-evidence.sh dev --label scale-window-selftest --out %s --cloudwatch-export %s >%s/out/A2.txt 2>&1; echo $? >%s/out/A2.rc\n' \
    "$dir/ca/bin:/usr/bin:/bin" "$dir/archive-a2" "$dir/evidence/01" "$dir" "$dir" >>"$dir/commands.txt"
  # Redaction: run A3 archives the CRLF file and the address file (cases A3, A4); run A5 the file
  # with an address and a key pattern (case A5, refused).
  write_archive_fixtures "$dir"
  printf 'PATH=%s bash scripts/evidence/archive-evidence.sh dev --label redaction-selftest --out %s --cloudwatch-export %s --cloudwatch-export %s >%s/out/A3.txt 2>&1; echo $? >%s/out/A3.rc\n' \
    "$dir/ca/bin:/usr/bin:/bin" "$dir/archive-a3" "$dir/afix/crlf-no-address.json" "$dir/afix/with-address.txt" "$dir" "$dir" >>"$dir/commands.txt"
  printf 'PATH=%s bash scripts/evidence/archive-evidence.sh dev --label redaction-selftest --out %s --cloudwatch-export %s >%s/out/A5.txt 2>&1; echo $? >%s/out/A5.rc\n' \
    "$dir/ca/bin:/usr/bin:/bin" "$dir/archive-a5" "$dir/afix/address-and-key.txt" "$dir" "$dir" >>"$dir/commands.txt"
  printf '==> setup done: %s collector cases and 5 archive cases in %s\n' "$(wc -l <"$dir/cases.tsv" | tr -d ' ')" "$dir"
  printf '    next: from %s run the lines of %s/commands.txt in order, then: bash scripts/evidence/test-collect-scale-window.sh verify %s\n' "$REPO_ROOT" "$dir" "$dir"
}

# Read-only operations only: every aws line in calls.log must be one of these.
READ_OPS_RE='^aws \[(sts)\] \[get-caller-identity\]|^aws \[ecs\] \[describe-services\]|^aws \[application-autoscaling\] \[describe-scalable-targets\]|^aws \[application-autoscaling\] \[describe-scaling-activities\]|^aws \[elbv2\] \[describe-target-groups\]|^aws \[cloudwatch\] \[get-metric-data\]|^aws \[cloudwatch\] \[describe-alarms\]|^aws \[cloudwatch\] \[describe-alarm-history\]'

# The expected window of a collected case: "<start> <end> <source> <fixture or ->".
expected_window() { # <extra> <dir>
  case "$1" in
    runend | runendmatch) printf '2026-11-20T14:00:00Z 2026-11-20T14:45:11Z run-end %s/re-ok.json' "$2" ;;
    runendall) printf '2026-11-20T13:50:00Z 2026-11-20T14:45:11Z run-end %s/re-ok.json' "$2" ;;
    runendwarn) printf '2026-11-20T14:00:00Z 2026-11-20T14:30:00Z run-end %s/re-warn.json' "$2" ;;
    runendquery) printf '2026-11-20T13:50:00Z 2026-11-20T13:55:00Z run-end %s/re-ok.json' "$2" ;;
    *) printf '%s %s flags -' "$W_START" "$W_END" ;;
  esac
}

verify_archive() { # <dir>; prints one CASE line each for A1 and A2, returns the number failed
  local dir="$1" why out dest ev f src sum n p bad=0 want got
  ev="$dir/evidence/01"
  # A1: the full hand-off.
  why=""
  out="$dir/out/A1.txt"
  if [ ! -f "$dir/out/A1.rc" ]; then
    why="not run (no $dir/out/A1.rc)"
  else
    [ "$(tr -d '\r\n ' <"$dir/out/A1.rc")" = 0 ] || why="exit $(tr -d '\r\n ' <"$dir/out/A1.rc"), expected 0"
    grep -qF -- '==> RESULT evidence archived in' "$out" || why="$why; missing output: ==> RESULT evidence archived in"
    ! grep -q '^aws ' "$dir/ca/calls.log" || why="$why; the archive called aws"
    want="$(printf '%s\n' $ARCHIVE_FILES | LC_ALL=C sort)"
    got="$( (cd "$ev" 2>/dev/null && find . -type f | sed 's|^\./||' | LC_ALL=C sort) || true)"
    [ "$want" = "$got" ] || why="$why; case 01 output files differ from the archived list"
    n="$(find "$dir/archive" -mindepth 2 -maxdepth 2 -type d 2>/dev/null | wc -l | tr -d ' ')"
    if [ "$n" != 1 ]; then
      why="$why; expected one archive directory, found $n"
    else
      dest="$(find "$dir/archive" -mindepth 2 -maxdepth 2 -type d)"
      case "$dest" in "$dir/archive/dev/"*-scale-window-selftest) ;; *) why="$why; archive directory name wrong: $dest" ;; esac
      (cd "$dest" && sha256sum -c --quiet SHA256SUMS >/dev/null 2>&1) || why="$why; archive SHA256SUMS does not verify"
      [ "$(jq '[.items[] | select(.category == "cloudwatch-export")] | length' "$dest/evidence-index.json" | tr -d '\r')" = "$(printf '%s\n' $ARCHIVE_FILES | wc -l | tr -d ' ')" ] ||
        why="$why; wrong number of cloudwatch-export items"
      for f in $ARCHIVE_FILES; do
        src="$ev/$f"
        sum="$(sha256sum "$src" 2>/dev/null | cut -d' ' -f1)"
        # Matched by suffix, with no leading slash: MSYS rewrites /-prefixed arguments of a native jq.exe
        jq -e --arg s "evidence/01/$f" --arg h "$sum" '[.items[] | select(.category == "cloudwatch-export" and (.source | endswith($s)))]
          | length == 1 and (.[0].status == "COLLECTED" and .[0].redacted == false and .[0].sourceSha256 == $h and .[0].sha256 == $h)' \
          "$dest/evidence-index.json" >/dev/null 2>&1 || { why="$why; $f not archived unchanged"; continue; }
        p="$(jq -r --arg s "evidence/01/$f" '.items[] | select(.category == "cloudwatch-export" and (.source | endswith($s))) | .path' "$dest/evidence-index.json" | tr -d '\r')"
        [ "$(sha256sum "$dest/$p" | cut -d' ' -f1)" = "$sum" ] || why="$why; archived copy of $f differs"
        if [ "$f" != SHA256SUMS ]; then
          awk -v h="$sum" -v f="$f" '$1 == h && ($2 == f || $2 == "*" f) { ok = 1 } END { exit !ok }' "$ev/SHA256SUMS" ||
            why="$why; $f sha256 not in the collector SHA256SUMS"
        fi
      done
    fi
  fi
  why="${why#; }"
  if [ -z "$why" ]; then printf '==> CASE A1 PASS exit 0\n'; else printf '==> CASE A1 FAIL %s\n' "$why"; sed 's/^/      | /' "$out" 2>/dev/null | tail -20 || true; bad=$((bad + 1)); fi
  # A2: a directory as --cloudwatch-export is refused and nothing is written.
  why=""
  out="$dir/out/A2.txt"
  if [ ! -f "$dir/out/A2.rc" ]; then
    why="not run (no $dir/out/A2.rc)"
  else
    [ "$(tr -d '\r\n ' <"$dir/out/A2.rc")" = 1 ] || why="exit $(tr -d '\r\n ' <"$dir/out/A2.rc"), expected 1"
    grep -qF -- "--cloudwatch-export: $ev is not a file" "$out" || why="$why; missing output: --cloudwatch-export: <dir> is not a file"
    [ ! -e "$dir/archive-a2" ] || why="$why; a refused archive created --out"
  fi
  why="${why#; }"
  if [ -z "$why" ]; then printf '==> CASE A2 PASS exit 1\n'; else printf '==> CASE A2 FAIL %s\n' "$why"; sed 's/^/      | /' "$out" 2>/dev/null | head -20 || true; bad=$((bad + 1)); fi

  # Redaction run A3: case A3 (CRLF, no address: byte for byte, redacted=false) and case A4
  # (address: <redacted-email>, redacted=true). Before the archive change, A3 failed under Git
  # Bash: sed dropped the CRs and marked the file redacted.
  local a3why="" a4why="" item
  out="$dir/out/A3.txt"
  if [ ! -f "$dir/out/A3.rc" ]; then
    a3why="not run (no $dir/out/A3.rc)"; a4why="$a3why"
  else
    [ "$(tr -d '\r\n ' <"$dir/out/A3.rc")" = 0 ] || { a3why="exit $(tr -d '\r\n ' <"$dir/out/A3.rc"), expected 0"; a4why="$a3why"; }
    n="$(find "$dir/archive-a3" -mindepth 2 -maxdepth 2 -type d 2>/dev/null | wc -l | tr -d ' ')"
    if [ "$n" != 1 ]; then
      a3why="$a3why; expected one archive directory, found $n"; a4why="$a3why"
    else
      dest="$(find "$dir/archive-a3" -mindepth 2 -maxdepth 2 -type d)"
      (cd "$dest" && sha256sum -c --quiet SHA256SUMS >/dev/null 2>&1) || { a3why="$a3why; archive SHA256SUMS does not verify"; a4why="$a3why"; }
      sum="$(sha256sum "$dir/afix/crlf-no-address.json" | cut -d' ' -f1)"
      item="$(jq -c '.items[] | select(.category == "cloudwatch-export" and (.source | endswith("afix/crlf-no-address.json")))' "$dest/evidence-index.json" | tr -d '\r')"
      jq -e --arg h "$sum" '.status == "COLLECTED" and .redacted == false and .sourceSha256 == $h and .sha256 == $h' <<<"$item" >/dev/null 2>&1 ||
        a3why="$a3why; index entry not COLLECTED, unredacted, with the source sha256"
      p="$(jq -r '.path // empty' <<<"$item" | tr -d '\r')"
      [ -n "$p" ] && cmp -s "$dir/afix/crlf-no-address.json" "$dest/$p" || a3why="$a3why; the copy is not byte for byte (CRs lost?)"
      item="$(jq -c '.items[] | select(.category == "cloudwatch-export" and (.source | endswith("afix/with-address.txt")))' "$dest/evidence-index.json" | tr -d '\r')"
      jq -e '.status == "COLLECTED" and .redacted == true and .sourceSha256 != .sha256' <<<"$item" >/dev/null 2>&1 ||
        a4why="$a4why; index entry not COLLECTED with redacted=true"
      p="$(jq -r '.path // empty' <<<"$item" | tr -d '\r')"
      [ -n "$p" ] && cmp -s "$dir/afix/with-address.expected" "$dest/$p" || a4why="$a4why; the copy is not the source with <redacted-email>"
      ! grep -q 'example\.invalid' "$dest/$p" 2>/dev/null || a4why="$a4why; the address is still in the copy"
    fi
  fi
  a3why="${a3why#; }" a4why="${a4why#; }"
  if [ -z "$a3why" ]; then printf '==> CASE A3 PASS exit 0\n'; else printf '==> CASE A3 FAIL %s\n' "$a3why"; sed 's/^/      | /' "$out" 2>/dev/null | tail -10 || true; bad=$((bad + 1)); fi
  if [ -z "$a4why" ]; then printf '==> CASE A4 PASS exit 0\n'; else printf '==> CASE A4 FAIL %s\n' "$a4why"; bad=$((bad + 1)); fi
  # A5: an address and a key pattern: the named input is refused (exit 1), nothing is written.
  why=""
  out="$dir/out/A5.txt"
  if [ ! -f "$dir/out/A5.rc" ]; then
    why="not run (no $dir/out/A5.rc)"
  else
    [ "$(tr -d '\r\n ' <"$dir/out/A5.rc")" = 1 ] || why="exit $(tr -d '\r\n ' <"$dir/out/A5.rc"), expected 1"
    grep -qF -- "refusing --cloudwatch-export" "$out" && grep -qF -- "matches a secret pattern" "$out" ||
      why="$why; missing output: refusing --cloudwatch-export ...: matches a secret pattern"
    [ ! -e "$dir/archive-a5" ] || why="$why; a refused archive created --out"
  fi
  why="${why#; }"
  if [ -z "$why" ]; then printf '==> CASE A5 PASS exit 1\n'; else printf '==> CASE A5 FAIL %s\n' "$why"; sed 's/^/      | /' "$out" 2>/dev/null | head -20 || true; bad=$((bad + 1)); fi
  return "$bad"
}

verify() {
  local dir="${1:-}" id rc kind fake extra pats out got why p rest log ev rr fails=0 passes=0 ws we wsrc fixture pname nalarms
  [ -n "$dir" ] && [ -f "$dir/cases.tsv" ] || die "usage: test-collect-scale-window.sh verify <dir from setup>"
  while IFS=$'\t' read -r id rc kind fake extra pats; do
    out="$dir/out/$id.txt"
    log="$dir/c$id/calls.log"
    ev="$(cat "$dir/c$id/out-path.txt")"
    rr="$ev/run-record.json"
    read -r ws we wsrc fixture <<<"$(expected_window "$extra" "$dir")"
    why=""
    if [ ! -f "$dir/out/$id.rc" ]; then
      why="not run (no $dir/out/$id.rc)"
    else
      got="$(tr -d '\r\n ' <"$dir/out/$id.rc")"
      [ "$got" = "$rc" ] || why="exit $got, expected $rc"
      rest="$pats"
      while [ -n "$rest" ]; do
        p="${rest%%;;*}"
        [ "$rest" = "${rest#*;;}" ] && rest="" || rest="${rest#*;;}"
        grep -qF -- "$p" "$out" || why="$why; missing output: $p"
      done
      # The account ID is written to run-record.json only, never printed.
      if grep -q '123456789012\|210987654321' "$out"; then why="$why; ACCOUNT ID PRINTED"; fi
      if grep '^aws ' "$log" | grep -Evq "$READ_OPS_RE"; then why="$why; non-read AWS operation called"; fi
      case "$kind" in
        refused)
          ! grep -q '^aws ' "$log" || why="$why; a refused run called aws"
          if [ "$extra" = outexists ]; then
            [ -z "$(ls -A "$ev")" ] || why="$why; the existing --out was written to"
          elif [ -e "$ev" ]; then
            why="$why; a refused run created --out"
          fi ;;
        early)
          [ "$(grep -c '^aws ' "$log")" = 1 ] || why="$why; calls after a failed account check"
          [ ! -e "$rr" ] || why="$why; run-record written after a failed account check" ;;
        ok | partial)
          if [ ! -f "$rr" ] || [ ! -f "$ev/SHA256SUMS" ]; then
            why="$why; run-record.json or SHA256SUMS missing"
          else
            (cd "$ev" && sha256sum -c --quiet SHA256SUMS >/dev/null 2>&1) || why="$why; SHA256SUMS does not verify"
            [ "$(wc -l <"$ev/SHA256SUMS" | tr -d ' ')" = "$(cd "$ev" && find . -type f ! -name SHA256SUMS | wc -l | tr -d ' ')" ] ||
              why="$why; SHA256SUMS does not cover every file"
            jq -e --arg s "$ws" --arg e "$we" --arg src "$wsrc" '.window_utc.start == $s and .window_utc.end == $e and .window_utc.metric_period_seconds == 60
              and .window_utc.source == $src
              and .aws_account == "123456789012" and .environment == "dev" and .region == "us-east-2"
              and .identifiers.cluster == "scholarchain-dev" and .identifiers.service == "scholarchain-dev-query-api"
              and .identifiers.scalable_resource_id == "service/scholarchain-dev/scholarchain-dev-query-api"
              and (.collected_utc.start | test("^[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}Z$"))
              and (.git_commit | test("^[0-9a-f]{40}$"))' "$rr" >/dev/null || why="$why; run-record fields wrong"
            for p in sts-get-caller-identity ecs-describe-services autoscaling-scalable-targets autoscaling-scaling-activities cloudwatch-describe-alarms cloudwatch-alarm-history cloudwatch-metric-data; do
              [ -f "$ev/raw/$p.json" ] || why="$why; raw/$p.json missing"
            done
            grep -qF -- "aws [cloudwatch] [get-metric-data] [--start-time] [$ws] [--end-time] [$we]" "$log" || why="$why; get-metric-data not over the window"
            # Alarms: the prefix, the history window and the counts.
            grep -qF -- "aws [cloudwatch] [describe-alarms] [--alarm-name-prefix] [$ALARM_PREFIX] [--output] [json]" "$log" || why="$why; describe-alarms not called with the prefix"
            grep -qF -- "aws [cloudwatch] [describe-alarm-history] [--start-date] [$ws] [--end-date] [$we] [--output] [json]" "$log" || why="$why; describe-alarm-history not over the window"
            nalarms=2
            [ "$fake" != FAKE_ALARMS=none ] || nalarms=0
            if [ "$fake" = FAKE_ALARMHIST=fail ]; then
              jq -e --arg p "$ALARM_PREFIX" --argjson n "$nalarms" '.alarms.name_prefix == $p and .alarms.current_count == $n
                and .alarms.history_items_in_region == null and .alarms.history_items_matching_prefix == null' "$rr" >/dev/null || why="$why; alarm counts wrong"
            else
              jq -e --arg p "$ALARM_PREFIX" --argjson n "$nalarms" '.alarms.name_prefix == $p and .alarms.current_count == $n
                and .alarms.history_items_in_region == 3 and .alarms.history_items_matching_prefix == 2' "$rr" >/dev/null || why="$why; alarm counts wrong"
            fi
            if [ "$nalarms" = 0 ]; then
              jq -e '.MetricAlarms == [] and .CompositeAlarms == []' "$ev/raw/cloudwatch-describe-alarms.json" >/dev/null 2>&1 || why="$why; empty alarm list not kept as returned"
            fi
            # Window source: run-end copy, sha256 and selection, or no run_end.
            if [ "$wsrc" = run-end ]; then
              cmp -s "$fixture" "$ev/inputs/run-end.json" || why="$why; inputs/run-end.json is not an unmodified copy"
              local sel=scale
              case "$extra" in runendall) sel=all ;; runendquery) sel=query ;; esac
              jq -e --arg h "$(sha256sum "$fixture" | cut -d' ' -f1)" --arg sel "$sel" --arg base "$(basename "$fixture")" \
                --argjson warn "$([ "$extra" = runendwarn ] && echo true || echo false)" \
                '.run_end.sha256 == $h and .run_end.phase_selection == $sel and .run_end.run_id == "selftest-run" and .run_end.warnings == $warn
                 and (.run_end.path | test("^(/|[A-Za-z]:/)")) and (.run_end.path | endswith("/" + $base))
                 and (.run_end.phases | length) == (if $sel == "all" then 3 elif $sel == "query" then 1 else 2 end)' "$rr" >/dev/null || why="$why; run_end record wrong"
            else
              jq -e '.run_end == null' "$rr" >/dev/null || why="$why; run_end should be null"
              [ ! -e "$ev/inputs" ] || why="$why; inputs/ written without --run-end"
            fi
            jq -e --arg tg "$TG_SUFFIX" '.[] | select(.Id == "req_per_target") | .MetricStat
              | .Period == 60 and .Stat == "Sum" and .Metric.Namespace == "AWS/ApplicationELB" and .Metric.MetricName == "RequestCountPerTarget"
              and any(.Metric.Dimensions[]; .Name == "TargetGroup" and .Value == $tg)' "$dir/c$id/queries-seen.json" >/dev/null 2>&1 ||
              why="$why; RequestCountPerTarget query wrong or not sent"
            if [ "$kind" = ok ]; then
              jq -e '.complete == true and all(.calls[]; .exit_status == 0)' "$rr" >/dev/null || why="$why; run-record not complete"
            elif [ "$fake" = FAKE_ELB=badarn ]; then
              jq -e '.complete == false and all(.calls[]; .exit_status == 0) and (.identifiers.load_balancer_check | startswith("FAIL"))' "$rr" >/dev/null ||
                why="$why; run-record does not record the failed load balancer check"
            else
              pname=cloudwatch-metric-data
              [ "$fake" != FAKE_ALARMHIST=fail ] || pname=cloudwatch-alarm-history
              jq -e --arg n "$pname" '.complete == false and any(.calls[]; .name == $n and .exit_status == 254)' "$rr" >/dev/null || why="$why; run-record does not record the failed call"
              [ -s "$ev/raw/$pname.stderr" ] || why="$why; stderr of the failed call not kept"
            fi
          fi
          case "$extra" in
            flags)
              ! grep -q '^terraform ' "$log" || why="$why; terraform called with all identifier flags"
              ! grep -q '^aws \[elbv2\]' "$log" || why="$why; elbv2 called although --load-balancer-suffix was given"
              jq -e '.identifiers.source == "flags" and .identifiers.load_balancer_suffix_source == "flag"' "$rr" >/dev/null 2>&1 || why="$why; identifier source not recorded as flags" ;;
            flagsnolb | lbbad)
              if [ "$extra" = flagsnolb ]; then
                grep -q '^==> WARNING no load balancer for the target group' "$out" || why="$why; no WARNING line for a target group without a load balancer"
              fi
              jq -e '.identifiers.load_balancer_suffix == null' "$rr" >/dev/null 2>&1 || why="$why; load balancer suffix should be null"
              jq -e '.[] | select(.Id == "req_per_target") | .MetricStat.Metric.Dimensions | length == 1' "$dir/c$id/queries-seen.json" >/dev/null 2>&1 ||
                why="$why; without a load balancer only the TargetGroup dimension is expected" ;;
            *)
              grep -q '^terraform \[-chdir=infra/terraform\] \[output\] \[-json\]' "$log" || why="$why; terraform output not read"
              jq -e --arg lb "$LB_SUFFIX" '.identifiers.load_balancer_suffix == $lb and (.identifiers.source | startswith("terraform"))' "$rr" >/dev/null 2>&1 ||
                why="$why; load balancer suffix not derived from describe-target-groups"
              jq -e --arg lb "$LB_SUFFIX" '.[] | select(.Id == "req_per_target") | any(.MetricStat.Metric.Dimensions[]; .Name == "LoadBalancer" and .Value == $lb)' "$dir/c$id/queries-seen.json" >/dev/null 2>&1 ||
                why="$why; LoadBalancer dimension missing" ;;
          esac ;;
      esac
    fi
    why="${why#; }"
    if [ -z "$why" ]; then
      printf '==> CASE %s PASS exit %s\n' "$id" "$rc"
      passes=$((passes + 1))
    else
      printf '==> CASE %s FAIL %s\n' "$id" "$why"
      sed 's/^/      | /' "$out" 2>/dev/null | head -20 || true
      fails=$((fails + 1))
    fi
  done <"$dir/cases.tsv"
  local afail=0
  verify_archive "$dir" || afail=$?
  passes=$((passes + 5 - afail))
  fails=$((fails + afail))
  printf '==> RESULT %s passed, %s failed\n' "$passes" "$fails"
  [ "$fails" -eq 0 ]
}

case "${1:-}" in
  setup) setup "${2:-}" ;;
  verify) verify "${2:-}" ;;
  *) die "usage: test-collect-scale-window.sh setup <dir> | verify <dir>" ;;
esac
