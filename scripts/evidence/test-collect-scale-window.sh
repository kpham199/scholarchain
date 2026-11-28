#!/usr/bin/env bash
# scripts/evidence/test-collect-scale-window.sh: offline self-test of
# scripts/evidence/collect-scale-window.sh.
#
# WHO RUNS IT: infra-engineer, code-reviewer evidence, anyone. It makes no network or AWS call:
#   every case runs collect-scale-window.sh with a PATH that holds only stub aws and terraform
#   commands (written by setup), wrappers for the real git and jq, and /usr/bin:/bin. The stub
#   terraform does nothing on init, so the repository's .terraform directory is not touched.
#   Nothing is written inside this repository (case 07 checks that a refused --out inside it is
#   not created).
#   The missing-tool case (12) runs with PATH = <dir>/c12/bin ONLY (plus a wrapper for the real
#   bash, which env needs to start the script), so a real aws in /usr/bin or /bin cannot satisfy
#   the tool check.
#
# Three steps, because the PreToolUse guard refuses script chains deeper than three levels
# (this script -> collect-scale-window.sh -> common.sh), so this script never runs the collector:
#   1. bash scripts/evidence/test-collect-scale-window.sh setup <dir>
#        <dir>: an absolute path OUTSIDE the repository that does not exist yet (its parent
#        must). Writes one directory per case (stubs and a fake.env), cases.tsv, commands.txt.
#   2. From the repository root, run the lines of <dir>/commands.txt as written.
#   3. bash scripts/evidence/test-collect-scale-window.sh verify <dir>
#        Checks each case's exit status and output lines, that only read-only AWS operations
#        were called (and none at all by a refused run), the metric queries (RequestCountPerTarget,
#        60 s, Sum, the target group and load balancer dimensions), run-record.json fields,
#        that SHA256SUMS verifies, and that the AWS account ID never appears in the output.
#        Exit 0 if every case passed, 1 otherwise.
#
# Requires: bash >= 4, git, jq, sha256sum.
set -euo pipefail

REPO_ROOT="$(git rev-parse --show-toplevel)"
REPO_ROOT="$(cd "$REPO_ROOT" && pwd -P)"
ACCOUNT="123456789012"
TG_ARN="arn:aws:elasticloadbalancing:us-east-2:$ACCOUNT:targetgroup/scholarchain-dev-query-api/fedcba9876543210"
TG_SUFFIX="targetgroup/scholarchain-dev-query-api/fedcba9876543210"
LB_SUFFIX="app/scholarchain-dev-alb/0123456789abcdef"
W_START="2026-11-20T14:00:00Z"
W_END="2026-11-20T16:00:00Z"

die() {
  printf '==> FAIL %s\n' "$*" >&2
  exit 2
}

# id  expected-rc  kind  fake settings  extra  patterns (";;"-separated fixed strings)
# kind: ok (collected, every call passed) | partial (collected, a call failed) | refused (no AWS
#   call, no output directory) | early (stopped after sts: no other AWS call)
# extra: - flags flagsnolb noflag claudecode badenv outexists outinrepo badstart endbefore
#        toolong future
CASES=$(
  cat <<'EOF'
01	0	ok	-	-	==> CHECK sts-get-caller-identity PASS;;==> CHECK ecs-describe-services PASS;;==> CHECK autoscaling-scaling-activities PASS;;==> CHECK elbv2-describe-target-groups PASS;;==> CHECK cloudwatch-metric-data PASS;;series req_per_target: 3 points, Complete;;==> RESULT collected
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
13	7	partial	FAKE_CW=fail	-	==> CHECK cloudwatch-metric-data FAIL exit 254;;==> RESULT INCOMPLETE: 1 call(s) failed
14	6	early	FAKE_ACCOUNT=210987654321	-	not for the account in the dev Terraform state (neither ID is printed)
15	5	refused	FAKE_TF=noingress	-	no query-api target group in ingress_target_group_arns
16	0	ok	FAKE_ELB=nolb	flagsnolb	no load balancer for the target group;;==> RESULT collected
EOF
)

write_stubs() { # <bin dir> <git> <jq> <missing tool or -> <bash>
  local bin="$1" git_real="$2" jq_real="$3" missing="$4" bash_real="$5"
  mkdir -p "$bin"
  if [ "$missing" != "-" ]; then
    printf '#!%s\nexec "%s" "$@"\n' "$bash_real" "$bash_real" >"$bin/bash"
  fi
  printf '#!/usr/bin/env bash\nexec "%s" "$@"\n' "$git_real" >"$bin/git"
  printf '#!/usr/bin/env bash\nexec "%s" "$@"\n' "$jq_real" >"$bin/jq"

  if [ "$missing" != "aws" ]; then
    cat >"$bin/aws" <<'STUB'
#!/usr/bin/env bash
# Stub aws for test-collect-scale-window.sh: logs its argv and answers read calls from fake.env.
here="$(cd "$(dirname "$0")/.." && pwd)"
source "$here/fake.env"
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
  "elbv2 describe-target-groups")
    if [ "${FAKE_ELB:-}" = nolb ]; then
      printf '{"TargetGroups":[{"TargetGroupArn":"x","LoadBalancerArns":[]}]}\n'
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
case "$2 ${3:-}" in
  "init "*) exit 0 ;;
  "workspace show") printf 'default\n' ;;
  "output -json")
    printf '{"environment":{"value":"dev"},"project":{"value":"scholarchain"},"name_prefix":{"value":"scholarchain-dev"},"aws_region":{"value":"us-east-2"},"account_id":{"value":"123456789012"},"ecs_cluster_name":{"value":"scholarchain-dev"},"ecs_service_names":{"value":{"query-api":"scholarchain-dev-query-api"}},"ingress_target_group_arns":{"value":%s}}\n' "$tg" ;;
  *) printf 'stub terraform: unexpected command\n' >&2; exit 1 ;;
esac
STUB
  chmod +x "$bin"/*
}

setup() {
  local dir="${1:-}" parent git_real jq_real bash_real id rc kind fake extra pats c path missing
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
    local out="$dir/evidence/$id" more=""
    path="$c/bin:/usr/bin:/bin"
    [ "$missing" = "-" ] || path="$c/bin"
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
    esac
    printf '%s\n' "$out" >"$c/out-path.txt"
    printf "%s PATH=%s SCHOLARCHAIN_BACKEND_CONFIG=%s/dev.backend.hcl %s bash scripts/evidence/collect-scale-window.sh %s --start '%s' --end '%s' --out %s %s >%s/out/%s.txt 2>&1; echo \$? >%s/out/%s.rc\n" \
      "$pre" "$path" "$dir" "$flag" "$envarg" "$start" "$end" "$out" "$more" "$dir" "$id" "$dir" "$id" >>"$dir/commands.txt"
  done <<<"$CASES"
  printf '==> setup done: %s cases in %s\n' "$(wc -l <"$dir/cases.tsv" | tr -d ' ')" "$dir"
  printf '    next: from %s run the lines of %s/commands.txt, then: bash scripts/evidence/test-collect-scale-window.sh verify %s\n' "$REPO_ROOT" "$dir" "$dir"
}

# Read-only operations only: every aws line in calls.log must be one of these.
READ_OPS_RE='^aws \[(sts)\] \[get-caller-identity\]|^aws \[ecs\] \[describe-services\]|^aws \[application-autoscaling\] \[describe-scalable-targets\]|^aws \[application-autoscaling\] \[describe-scaling-activities\]|^aws \[elbv2\] \[describe-target-groups\]|^aws \[cloudwatch\] \[get-metric-data\]'

verify() {
  local dir="${1:-}" id rc kind fake extra pats out got why p rest log ev rr fails=0 passes=0
  [ -n "$dir" ] && [ -f "$dir/cases.tsv" ] || die "usage: test-collect-scale-window.sh verify <dir from setup>"
  while IFS=$'\t' read -r id rc kind fake extra pats; do
    out="$dir/out/$id.txt"
    log="$dir/c$id/calls.log"
    ev="$(cat "$dir/c$id/out-path.txt")"
    rr="$ev/run-record.json"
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
            jq -e --arg s "$W_START" --arg e "$W_END" '.window_utc.start == $s and .window_utc.end == $e and .window_utc.metric_period_seconds == 60
              and .aws_account == "123456789012" and .environment == "dev" and .region == "us-east-2"
              and .identifiers.cluster == "scholarchain-dev" and .identifiers.service == "scholarchain-dev-query-api"
              and .identifiers.scalable_resource_id == "service/scholarchain-dev/scholarchain-dev-query-api"
              and (.collected_utc.start | test("^[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}Z$"))
              and (.git_commit | test("^[0-9a-f]{40}$"))' "$rr" >/dev/null || why="$why; run-record fields wrong"
            for p in sts-get-caller-identity ecs-describe-services autoscaling-scalable-targets autoscaling-scaling-activities cloudwatch-metric-data; do
              [ -f "$ev/raw/$p.json" ] || why="$why; raw/$p.json missing"
            done
            jq -e --arg tg "$TG_SUFFIX" '.[] | select(.Id == "req_per_target") | .MetricStat
              | .Period == 60 and .Stat == "Sum" and .Metric.Namespace == "AWS/ApplicationELB" and .Metric.MetricName == "RequestCountPerTarget"
              and any(.Metric.Dimensions[]; .Name == "TargetGroup" and .Value == $tg)' "$dir/c$id/queries-seen.json" >/dev/null 2>&1 ||
              why="$why; RequestCountPerTarget query wrong or not sent"
            if [ "$kind" = ok ]; then
              jq -e '.complete == true and all(.calls[]; .exit_status == 0)' "$rr" >/dev/null || why="$why; run-record not complete"
            else
              jq -e '.complete == false and any(.calls[]; .name == "cloudwatch-metric-data" and .exit_status == 254)' "$rr" >/dev/null || why="$why; run-record does not record the failed call"
              [ -s "$ev/raw/cloudwatch-metric-data.stderr" ] || why="$why; stderr of the failed call not kept"
            fi
          fi
          case "$extra" in
            flags)
              ! grep -q '^terraform ' "$log" || why="$why; terraform called with all identifier flags"
              ! grep -q '^aws \[elbv2\]' "$log" || why="$why; elbv2 called although --load-balancer-suffix was given"
              jq -e '.identifiers.source == "flags" and .identifiers.load_balancer_suffix_source == "flag"' "$rr" >/dev/null 2>&1 || why="$why; identifier source not recorded as flags" ;;
            flagsnolb)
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
  printf '==> RESULT %s passed, %s failed\n' "$passes" "$fails"
  [ "$fails" -eq 0 ]
}

case "${1:-}" in
  setup) setup "${2:-}" ;;
  verify) verify "${2:-}" ;;
  *) die "usage: test-collect-scale-window.sh setup <dir> | verify <dir>" ;;
esac
