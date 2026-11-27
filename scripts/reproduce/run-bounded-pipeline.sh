#!/usr/bin/env bash
# scripts/reproduce/run-bounded-pipeline.sh: run one bounded reproduction of the data pipeline
# on the approved cloud environment, through the Terraform-defined Step Functions state machine.
#
# WHO RUNS IT: agent-runnable (deploy-engineer through /run-pipeline, after a recorded human
#   approval of this run's cost) and the human. Credentials: the pipeline-operator role.
# APPLY / DESTROY: never here. terraform apply and terraform destroy are run ONLY by the human,
#   in their own terminal, outside agent sessions. Enabling the pipeline (emr_enabled) is such a
#   human-applied Terraform change.
#
# COST: every run creates a transient EMR cluster whose size is fixed by Terraform
# (emr_core_capacity, emr_max_capacity, Spot task capacity) and whose lifetime is bounded by the
# state machine's run budget (pipeline_timeout_seconds; see infra/terraform/modules/pipeline).
# It is an expensive scale action, so the script requires --approved-cost-ref, the reference of
# the recorded human approval for this run.
#
# Usage:
#   scripts/reproduce/run-bounded-pipeline.sh <env>
#       --steps-file <repo path to a committed JSON file>
#       --dataset-id <id> --dataset-version <version>
#       --approved-cost-ref <reference of the human approval>
#       [--run-loader              run the loader task (LoaderMain) after the EMR steps, with
#        (--loader-graph-run run-<64 hex> | --loader-manifest-prefix <key prefix>/)   exactly one
#        [--loader-stages neptune,s3vectors]       default neptune,s3vectors (dynamodb is refused:
#                                                  LoaderMain has no DynamoDB manifest loader)
#        [--loader-neptune-confirm-polls <1..1000>]
#        [--loader-neptune-poll-interval-ms <1..600000>]]
#                                 --loader-manifest-prefix may contain {{RUN_ID}}, replaced by
#                                 this run's ID. The state machine validates every loader field
#                                 again and passes them to LoaderMain as separate arguments.
#       [--timeout-minutes <n>]   how long this script waits (default 300); the state machine
#                                 enforces its own budget regardless
#
# Steps file contract (the same contract the state machine validates; job entry points belong
# to hadoop-engineer, entity-resolution-engineer and spark-engineer):
#   [ { "name": "<step name>", "kind": "spark" | "hadoop", "job": "<jar name>",
#       "args": ["<application argument>", ...] }, ... ]                      (1..10 steps)
# The state machine runs s3://<artifacts>/jobs/<HEAD sha>/<job>.jar (published by deploy.sh
# publish-jobs) with its manifest Main-Class: spark through spark-submit --deploy-mode cluster,
# hadoop as a JAR step. These placeholders are replaced in every args string:
# {{CODE_VERSION}} {{RUN_ID}} {{DATA_BUCKET}} {{ARTIFACTS_BUCKET}} {{DATASET_ID}}
# {{DATASET_VERSION}}. After replacement every s3:// URI must be inside the data bucket or
# inside s3://<artifacts>/jobs/<sha>/.
#
# Code version: the jars are those published under jobs/<HEAD sha>/. A required jar without
# x-amz-meta-sha256 metadata is refused. The commit is asserted by the object path; nothing in
# the jar itself proves which commit it was built from (an embedded revision is build-engineer
# packaging work, not done here). With --run-loader the script resolves the latest
# ACTIVE loader task definition ONCE, checks that its image tag (and the image_tag in state)
# equals HEAD, and passes that exact revision ARN in the execution input
# (loader.taskDefinitionArn). The state machine validates that the ARN is a revision of this
# environment's loader family and runs exactly it, so the checked revision is the one that runs.
# The script REFUSES the run if any of these checks fails.
#
# Dataset version: datasets/dataset-manifest.yaml has no per-dataset version field, so the
# version is operator-supplied and recorded as such (datasetVersionSource in the run record).
#
# Provenance: a run record (runId, execution ARN, code versions, each job jar's S3 URI and
# SHA-256 from its x-amz-meta-sha256 metadata as jobJars, loader task definition revision,
# dataset ID and version, steps file and its SHA-256, approval reference, the output locations
# as outputs, final status, times, and the FULL rendered execution input as executionInput) is
# printed and
# written locally to $SCHOLARCHAIN_RUN_RECORD_DIR (default
# ${TMPDIR:-/tmp}/scholarchain-run-records) and to
# s3://<data bucket>/<reports prefix>runs/<runId>/run-record.json. Once the execution has
# started, the record is written on EVERY exit path (an EXIT trap), including AWS errors while
# waiting. The execution input holds no secrets: run ID, commit SHA, dataset ID and version,
# the steps file path, the approval reference, the rendered steps (job names, arguments with
# bucket names and prefixes) and the loader task definition ARN.
#
# Human-local input: SCHOLARCHAIN_BACKEND_CONFIG (out-of-repo <env>.backend.hcl, see
# scripts/deploy/lib/common.sh), for terraform init before `terraform output`.
#
# Refuses a dirty tree. Requires: git, jq, aws, terraform, sha256sum.
set -euo pipefail

REPO_ROOT="$(git rev-parse --show-toplevel)"
cd "$REPO_ROOT"
source scripts/deploy/lib/common.sh

ENVIRONMENT="${1:-}"
sc_require_env "$ENVIRONMENT"
shift

STEPS_FILE=""
DATASET_ID=""
DATASET_VERSION=""
COST_REF=""
RUN_LOADER=false
LOADER_GRAPH_RUN=""
LOADER_MANIFEST_PREFIX=""
LOADER_STAGES="neptune,s3vectors"
LOADER_POLLS=""
LOADER_INTERVAL_MS=""
TIMEOUT_MIN=300
while [ $# -gt 0 ]; do
  case "$1" in
    --steps-file) sc_need_arg "$1" "$#" "${2:-}"; STEPS_FILE="$2"; shift 2 ;;
    --dataset-id) sc_need_arg "$1" "$#" "${2:-}"; DATASET_ID="$2"; shift 2 ;;
    --dataset-version) sc_need_arg "$1" "$#" "${2:-}"; DATASET_VERSION="$2"; shift 2 ;;
    --approved-cost-ref) sc_need_arg "$1" "$#" "${2:-}"; COST_REF="$2"; shift 2 ;;
    --timeout-minutes) sc_need_arg "$1" "$#" "${2:-}"; TIMEOUT_MIN="$2"; shift 2 ;;
    --run-loader) RUN_LOADER=true; shift ;;
    --loader-graph-run) sc_need_arg "$1" "$#" "${2:-}"; LOADER_GRAPH_RUN="$2"; shift 2 ;;
    --loader-manifest-prefix) sc_need_arg "$1" "$#" "${2:-}"; LOADER_MANIFEST_PREFIX="$2"; shift 2 ;;
    --loader-stages) sc_need_arg "$1" "$#" "${2:-}"; LOADER_STAGES="$2"; shift 2 ;;
    --loader-neptune-confirm-polls) sc_need_arg "$1" "$#" "${2:-}"; LOADER_POLLS="$2"; shift 2 ;;
    --loader-neptune-poll-interval-ms) sc_need_arg "$1" "$#" "${2:-}"; LOADER_INTERVAL_MS="$2"; shift 2 ;;
    *) sc_die "unknown argument: $1" ;;
  esac
done

# Loader arguments: checked here as a convenience (fail before any AWS call); the state
# machine's ValidateInput is the control and repeats every check.
if [ "$RUN_LOADER" = true ]; then
  if [ -n "$LOADER_GRAPH_RUN" ] && [ -n "$LOADER_MANIFEST_PREFIX" ]; then
    sc_die "give exactly one of --loader-graph-run and --loader-manifest-prefix"
  elif [ -n "$LOADER_GRAPH_RUN" ]; then
    [[ "$LOADER_GRAPH_RUN" =~ ^run-[0-9a-f]{64}$ ]] || sc_die "--loader-graph-run must be run-<64 lowercase hex>"
  elif [ -z "$LOADER_MANIFEST_PREFIX" ]; then
    sc_die "--run-loader needs exactly one of --loader-graph-run and --loader-manifest-prefix"
  fi
  sc_loader_stages_ok() {
    local s seen=","
    [ -n "$1" ] || return 1
    IFS=',' read -r -a _stages <<<"$1"
    [ "${1: -1}" != "," ] || return 1
    for s in "${_stages[@]}"; do
      case "$s" in neptune | s3vectors) ;; *) return 1 ;; esac
      case "$seen" in *",$s,"*) return 1 ;; esac
      seen="$seen$s,"
    done
  }
  sc_loader_stages_ok "$LOADER_STAGES" ||
    sc_die "--loader-stages must be a comma list of distinct stages from: neptune, s3vectors (dynamodb is refused: no DynamoDB manifest loader)"
  if [ -n "$LOADER_POLLS" ]; then
    [[ "$LOADER_POLLS" =~ ^[1-9][0-9]{0,3}$ ]] && [ "$LOADER_POLLS" -le 1000 ] ||
      sc_die "--loader-neptune-confirm-polls must be an integer in 1..1000"
  fi
  if [ -n "$LOADER_INTERVAL_MS" ]; then
    [[ "$LOADER_INTERVAL_MS" =~ ^[1-9][0-9]{0,5}$ ]] && [ "$LOADER_INTERVAL_MS" -le 600000 ] ||
      sc_die "--loader-neptune-poll-interval-ms must be an integer in 1..600000"
  fi
elif [ -n "$LOADER_GRAPH_RUN$LOADER_MANIFEST_PREFIX$LOADER_POLLS$LOADER_INTERVAL_MS" ] || [ "$LOADER_STAGES" != "neptune,s3vectors" ]; then
  sc_die "--loader-* options need --run-loader"
fi

[ -n "$STEPS_FILE" ] || sc_die "--steps-file is required"
[ -n "$DATASET_ID" ] || sc_die "--dataset-id is required"
[ -n "$DATASET_VERSION" ] || sc_die "--dataset-version is required"
[ -n "$COST_REF" ] || sc_die "--approved-cost-ref is required: this run creates an EMR cluster (expensive scale change)"
[[ "$TIMEOUT_MIN" =~ ^[0-9]+$ ]] && [ "$TIMEOUT_MIN" -ge 1 ] || sc_die "--timeout-minutes must be a positive integer"
[[ "$DATASET_ID" =~ ^[A-Za-z0-9._-]+$ ]] || sc_die "--dataset-id has unexpected characters"
[[ "$DATASET_VERSION" =~ ^[A-Za-z0-9._:-]+$ ]] || sc_die "--dataset-version has unexpected characters"

sc_require_cmd git jq aws terraform sha256sum

sc_step "preflight"
sc_require_clean_tree
SHA="$(sc_git_sha)"
git ls-files --error-unmatch -- "$STEPS_FILE" >/dev/null 2>&1 || sc_die "$STEPS_FILE must be a committed file"
# Exact match on a manifest entry line "  - id: <id>" (fixed string, whole line).
grep -Fxq -- "  - id: $DATASET_ID" datasets/dataset-manifest.yaml ||
  sc_die "dataset id '$DATASET_ID' is not an entry (exact '  - id: $DATASET_ID' line) in datasets/dataset-manifest.yaml"
sc_check "dataset-id" PASS "$DATASET_ID (version '$DATASET_VERSION' is operator-supplied: the manifest has no per-dataset version field)"

sc_load_outputs "$ENVIRONMENT"
sc_require_account
SM_ARN="$(jq -r '.pipeline_state_machine_arn.value // empty' <<<"$SC_OUTPUTS")"
[ -n "$SM_ARN" ] || sc_die "no pipeline state machine in $ENVIRONMENT (emr_enabled is false; enabling it is a human-approved Terraform change)"
DATA_BUCKET="$(sc_out '.bucket_names.value.data')"
ART_BUCKET="$(sc_out '.bucket_names.value.artifacts')"
REPORTS_PREFIX="$(sc_out '.data_prefixes.value.reports')"
DEPLOYED_TAG="$(jq -r '.image_tag.value // "none"' <<<"$SC_OUTPUTS")"

RUN_ID="run-$(sc_utc_stamp | tr 'TZ' 'tz')-${SHA:0:12}"
RUN_ID="${RUN_ID,,}"
sc_info "commit $SHA run $RUN_ID approval $COST_REF"

LOADER_IMAGE_TAG="not-run"
LOADER_TD_ARN=""
if [ "$RUN_LOADER" = true ]; then
  sc_step "loader-code-version"
  [ "$DEPLOYED_TAG" = "$SHA" ] ||
    sc_die "refusing --run-loader: the applied image_tag is $DEPLOYED_TAG but the jobs are HEAD $SHA; plan and get the image_tag=$SHA change applied first, or run without --run-loader"
  LOADER_FAMILY="$(sc_out '.loader_task_family.value')"
  # One call: the revision ARN and its image come from the same task definition.
  LOADER_TD="$(aws ecs describe-task-definition --task-definition "$LOADER_FAMILY" \
    --query 'taskDefinition.{arn: taskDefinitionArn, image: containerDefinitions[0].image}' --output json)"
  LOADER_TD_ARN="$(jq -er '.arn' <<<"$LOADER_TD")" || sc_die "no task definition ARN for $LOADER_FAMILY"
  LOADER_IMAGE="$(jq -er '.image' <<<"$LOADER_TD")" || sc_die "no image in $LOADER_TD_ARN"
  [[ "$LOADER_TD_ARN" =~ ^arn:aws[a-z-]*:ecs:$AWS_REGION:[0-9]{12}:task-definition/$LOADER_FAMILY:[0-9]+$ ]] ||
    sc_die "unexpected loader task definition ARN $LOADER_TD_ARN (expected a revision of $LOADER_FAMILY in $AWS_REGION)"
  LOADER_IMAGE_TAG="${LOADER_IMAGE##*:}"
  [ "$LOADER_IMAGE_TAG" = "$SHA" ] ||
    sc_die "refusing --run-loader: $LOADER_TD_ARN runs $LOADER_IMAGE, expected tag $SHA"
  sc_check "loader-code-version" PASS "$LOADER_TD_ARN runs $LOADER_IMAGE (this exact revision is passed to the state machine)"
fi

sc_step "render-steps"
STEPS="$(jq -c \
  --arg cv "$SHA" --arg run "$RUN_ID" --arg db "$DATA_BUCKET" --arg ab "$ART_BUCKET" \
  --arg di "$DATASET_ID" --arg dv "$DATASET_VERSION" '
  def subst: gsub("\\{\\{CODE_VERSION\\}\\}"; $cv) | gsub("\\{\\{RUN_ID\\}\\}"; $run)
    | gsub("\\{\\{DATA_BUCKET\\}\\}"; $db) | gsub("\\{\\{ARTIFACTS_BUCKET\\}\\}"; $ab)
    | gsub("\\{\\{DATASET_ID\\}\\}"; $di) | gsub("\\{\\{DATASET_VERSION\\}\\}"; $dv);
  def valid_step:
    (type == "object")
    and ((keys - ["args", "job", "kind", "name"]) == [])
    and (.name | type == "string" and test("^[A-Za-z0-9 ._-]{1,100}$"))
    and (.kind == "spark" or .kind == "hadoop")
    and (.job | type == "string" and test("^[a-z0-9][a-z0-9-]{0,40}$"))
    and ((.args // []) | type == "array" and all(.[]; type == "string"));
  if (type == "array") and (length >= 1) and (length <= 10) and all(.[]; valid_step)
  then [.[] | {name, kind, job, args: [(.args // [])[] | subst]}]
  else error("steps file must be an array of 1..10 {name, kind: spark|hadoop, job, args[]} objects (see the script header)") end
' "$STEPS_FILE")" || sc_die "invalid steps file $STEPS_FILE"

LEFT="$(jq -r '[.. | strings | select(test("\\{\\{[A-Z_]+\\}\\}"))] | join(" ")' <<<"$STEPS")"
[ -z "$LEFT" ] || sc_die "unknown placeholders left in steps: $LEFT"

while IFS= read -r uri; do
  case "$uri" in
    "s3://$DATA_BUCKET/"* | "s3://$ART_BUCKET/jobs/$SHA/"*) sc_check "uri" PASS "$uri" ;;
    *) sc_die "step references $uri, outside the data bucket and s3://$ART_BUCKET/jobs/$SHA/" ;;
  esac
done < <(jq -r '.[].args[] | scan("s3://[^ ,;\"]+")' <<<"$STEPS")

# Every required jar must exist and carry the x-amz-meta-sha256 that deploy.sh publish-jobs sets;
# the checksum goes into the run record (jobJars). A jar without it is refused: its content
# cannot be identified afterwards.
ERRF="$(mktemp)"
JARS='{}'
while IFS= read -r job; do
  key="jobs/$SHA/$job.jar"
  if jar_sum="$(aws s3api head-object --bucket "$ART_BUCKET" --key "$key" --query 'Metadata.sha256' --output text 2>"$ERRF")"; then
    [[ "$jar_sum" =~ ^[0-9a-f]{64}$ ]] ||
      sc_die "s3://$ART_BUCKET/$key has no valid sha256 metadata (got '$jar_sum'); republish it with deploy.sh publish-jobs after a human removes it"
    JARS="$(jq -c --arg j "$job" --arg u "s3://$ART_BUCKET/$key" --arg s "$jar_sum" '. + {($j): {uri: $u, sha256: $s}}' <<<"$JARS")"
    sc_check "jar" PASS "s3://$ART_BUCKET/$key sha256=$jar_sum"
  elif grep -qE '\(404\)|Not Found' "$ERRF"; then
    sc_die "s3://$ART_BUCKET/$key does not exist (run deploy.sh publish-jobs first)"
  else
    cat "$ERRF" >&2
    sc_die "head-object s3://$ART_BUCKET/$key failed (evidence above)"
  fi
done < <(jq -r '[.[].job] | unique[]' <<<"$STEPS")
rm -f "$ERRF"

# Output locations for the run record: every s3:// URI in the rendered step args that lies in
# the data bucket under an output prefix (curated, graph, semantic_context, bulk_load, reports),
# attributed to its step. Derived from the args, not declared separately, because the args are
# exactly what the jobs receive and cannot drift from them. raw/ (inputs) and logs/ are excluded.
# Limitation: a URI under an output prefix that a step only READS (for example a later step
# reading an earlier step's output) is listed too; the list is a superset of the written paths.
OUT_PREFIXES="$(jq -ce '[.data_prefixes.value | .curated, .graph, .semantic_context, .bulk_load, .reports] | select(all(.[]; type == "string"))' <<<"$SC_OUTPUTS")" ||
  sc_die "Terraform output data_prefixes is missing an output prefix"
OUTPUTS="$(jq -c --arg db "$DATA_BUCKET" --argjson pfx "$OUT_PREFIXES" '
  [ .[] as $s | ($s.args[] | scan("s3://[^ ,;\"]+")) as $u
    | select($u | startswith("s3://" + $db + "/"))
    | ($u | ltrimstr("s3://" + $db + "/")) as $k
    | select(any($pfx[]; . as $p | $k | startswith($p)))
    | {step: $s.name, uri: $u} ] | unique' <<<"$STEPS")"
[ "$OUTPUTS" != "[]" ] ||
  printf '==> WARN no step argument names a data-bucket URI under an output prefix; the run record lists no outputs\n' >&2
sc_info "outputs $OUTPUTS"

# Loader object. Every value enters jq as a --arg string or a regex-checked --argjson integer,
# never through text interpolation; the state machine turns it into LoaderMain's argv.
if [ "$RUN_LOADER" = true ]; then
  if [ -n "$LOADER_MANIFEST_PREFIX" ]; then
    LOADER_MANIFEST_PREFIX="${LOADER_MANIFEST_PREFIX//\{\{RUN_ID\}\}/$RUN_ID}"
    [[ "$LOADER_MANIFEST_PREFIX" =~ ^[A-Za-z0-9][A-Za-z0-9._=/-]{0,1000}/$ ]] &&
      [[ "$LOADER_MANIFEST_PREFIX" != *..* ]] && [[ "$LOADER_MANIFEST_PREFIX" != *//* ]] ||
      sc_die "--loader-manifest-prefix must be a relative key prefix ending in / (no .., no //): $LOADER_MANIFEST_PREFIX"
  fi
  LOADER_JSON="$(jq -nc --arg td "$LOADER_TD_ARN" --arg gr "$LOADER_GRAPH_RUN" --arg mp "$LOADER_MANIFEST_PREFIX" \
    --arg st "$LOADER_STAGES" --arg polls "$LOADER_POLLS" --arg iv "$LOADER_INTERVAL_MS" '
    {run: true, taskDefinitionArn: $td, stages: ($st | split(","))}
    + (if $gr != "" then {graphRun: $gr} else {manifestPrefix: $mp} end)
    + (if $polls != "" then {neptuneConfirmPolls: ($polls | tonumber)} else {} end)
    + (if $iv != "" then {neptunePollIntervalMs: ($iv | tonumber)} else {} end)')"
else
  LOADER_JSON='{"run":false}'
fi

INPUT="$(jq -nc --arg run "$RUN_ID" --arg cv "$SHA" --arg di "$DATASET_ID" --arg dv "$DATASET_VERSION" \
  --arg sf "$STEPS_FILE" --arg ref "$COST_REF" --argjson steps "$STEPS" --argjson loader "$LOADER_JSON" \
  '{runId: $run, codeVersion: $cv, datasetId: $di, datasetVersion: $dv, stepsFile: $sf, approvedCostRef: $ref, steps: $steps,
    loader: $loader}')"
printf '==> INPUT %s\n' "$INPUT"

# --- run record: written on every exit path once the execution has started ------------------
RECORD_DIR="${SCHOLARCHAIN_RUN_RECORD_DIR:-${TMPDIR:-/tmp}/scholarchain-run-records}"
EXEC_ARN=""
STARTED=""
STATUS="NOT_STARTED"
RECORD_WRITTEN=false
STEPS_SUM="$(sha256sum "$STEPS_FILE" | cut -d' ' -f1)"

write_run_record() {
  local finished record local_file uri
  finished="$(date -u +%Y-%m-%dT%H:%M:%SZ)"
  record="$(jq -nc --arg run "$RUN_ID" --arg exec "$EXEC_ARN" --arg cv "$SHA" \
    --arg loaderTag "$LOADER_IMAGE_TAG" --arg loaderTd "$LOADER_TD_ARN" --arg deployedTag "$DEPLOYED_TAG" \
    --arg di "$DATASET_ID" --arg dv "$DATASET_VERSION" \
    --arg sf "$STEPS_FILE" --arg sfsum "$STEPS_SUM" --arg ref "$COST_REF" \
    --arg st "$STATUS" --arg t0 "$STARTED" --arg t1 "$finished" --arg env "$ENVIRONMENT" \
    --argjson input "$INPUT" --argjson jars "$JARS" --argjson outputs "$OUTPUTS" \
    '{runId: $run, environment: $env, executionArn: $exec,
      codeVersion: $cv, jobsCodeVersion: $cv, jobJars: $jars, loaderImageTag: $loaderTag,
      loaderTaskDefinitionArn: (if $loaderTd == "" then null else $loaderTd end), deployedImageTag: $deployedTag,
      datasetId: $di, datasetVersion: $dv, datasetVersionSource: "operator-supplied (no per-dataset version field in datasets/dataset-manifest.yaml)",
      stepsFile: $sf, stepsFileSha256: $sfsum, approvedCostRef: $ref,
      executionInput: $input,
      outputs: $outputs,
      outputsSource: "data-bucket URIs under the output prefixes found in the rendered step args (a superset: may include paths a step only reads)",
      status: $st, startedAt: $t0, finishedAt: $t1}')" || {
    printf '==> FAIL could not render the run record for %s (execution %s)\n' "$RUN_ID" "$EXEC_ARN" >&2
    return 1
  }
  printf '==> RUN RECORD %s\n' "$record"
  mkdir -p "$RECORD_DIR" && local_file="$RECORD_DIR/$RUN_ID.json" && printf '%s\n' "$record" >"$local_file" &&
    printf '==> RUN RECORD FILE %s\n' "$local_file" ||
    printf '==> FAIL could not write the local run record under %s\n' "$RECORD_DIR" >&2
  uri="s3://$DATA_BUCKET/${REPORTS_PREFIX}runs/$RUN_ID/run-record.json"
  if printf '%s\n' "$record" | aws s3 cp - "$uri" --only-show-errors; then
    printf '==> RUN RECORD URI %s\n' "$uri"
  else
    printf '==> FAIL could not write %s; the local copy and the printed record above are the evidence\n' "$uri" >&2
    return 1
  fi
}

on_exit() {
  local rc=$?
  if [ -n "$EXEC_ARN" ] && [ "$RECORD_WRITTEN" = false ]; then
    RECORD_WRITTEN=true
    [ "$STATUS" != "RUNNING" ] || STATUS="SCRIPT_ABORTED_WHILE_RUNNING"
    printf '==> FAIL script ended early (exit %s); execution %s may still be running (the state machine still enforces its run budget)\n' "$rc" "$EXEC_ARN" >&2
    write_run_record || true
  fi
}
trap on_exit EXIT

sc_step "start-execution"
EXEC_ARN="$(aws stepfunctions start-execution --state-machine-arn "$SM_ARN" --name "$RUN_ID" --input "$INPUT" --query executionArn --output text)" ||
  sc_die "start-execution failed"
STARTED="$(date -u +%Y-%m-%dT%H:%M:%SZ)"
STATUS="RUNNING"
printf '==> EXECUTION %s\n' "$EXEC_ARN"

sc_step "wait"
DEADLINE=$(($(date +%s) + TIMEOUT_MIN * 60))
ERRORS=0
while [ "$STATUS" = "RUNNING" ]; do
  if [ "$(date +%s)" -ge "$DEADLINE" ]; then
    STATUS="WAIT_TIMEOUT"
    break
  fi
  sleep 30
  if NEW="$(aws stepfunctions describe-execution --execution-arn "$EXEC_ARN" --query status --output text 2>&1)"; then
    STATUS="$NEW"
    ERRORS=0
    sc_info "$(date -u +%H:%M:%SZ) status=$STATUS"
  else
    ERRORS=$((ERRORS + 1))
    printf '==> WARN describe-execution failed (%s/10): %s\n' "$ERRORS" "$NEW" >&2
    if [ "$ERRORS" -ge 10 ]; then
      STATUS="UNKNOWN_DESCRIBE_FAILED"
      break
    fi
  fi
done

if [ "$STATUS" != "SUCCEEDED" ]; then
  sc_step "failure-evidence"
  aws stepfunctions get-execution-history --execution-arn "$EXEC_ARN" --reverse-order --max-items 25 \
    --query 'events[].{id:id,type:type,error:executionFailedEventDetails.error,cause:executionFailedEventDetails.cause,taskFailed:taskFailedEventDetails.cause}' \
    --output json || printf '==> WARN get-execution-history failed\n' >&2
  sc_info "EMR step logs: s3://$(jq -r '.bucket_names.value.logs // "<logs bucket>"' <<<"$SC_OUTPUTS")/emr/"
fi

sc_step "run-record"
RECORD_WRITTEN=true
write_run_record || sc_die "run record upload failed for $RUN_ID (local copy and printed record above)"

case "$STATUS" in
  SUCCEEDED) printf '==> RESULT pipeline run %s succeeded\n' "$RUN_ID" ;;
  WAIT_TIMEOUT) sc_die "stopped waiting after $TIMEOUT_MIN minutes; execution $EXEC_ARN is still running and ends within the state machine's run budget" ;;
  UNKNOWN_DESCRIBE_FAILED) sc_die "lost track of execution $EXEC_ARN after 10 failed describe-execution calls; check it with the pipeline-operator role" ;;
  *) sc_die "pipeline run $RUN_ID ended with status $STATUS (evidence above)" ;;
esac
