#!/usr/bin/env bash
# scripts/reproduce/stage-local-graph-run.sh: stage one LOCAL graph run (Spark `Main --local`
# output, `run-<64 hex>/`) for upload to the dev data bucket, so that LoaderMain can load it and
# query-api can serve it (Phase 17, human decision A8 option (b)).
#
# WHO RUNS IT: the human. The script itself is OFFLINE: it reads a local run directory, writes a
# NEW staging directory outside the repository, and PRINTS the AWS and Terraform commands for the
# human to run in their own terminal. It makes no AWS call, no network call and no Terraform call,
# so it has no mode that needs the CLAUDECODE=1 refusal; an agent may run it for testing
# (scripts/reproduce/test-stage-local-graph-run.sh does).
#
# Usage:
#   scripts/reproduce/stage-local-graph-run.sh <env>
#       --run-dir <local path ending in run-<64 hex>>
#       --data-bucket <data bucket name>          (terraform output bucket_names -> .data)
#       --graph-prefix <graph key prefix>/        (terraform output data_prefixes -> .graph)
#       --staging-dir <NEW directory outside the repository>
#       [--stages neptune | --stages neptune,s3vectors]     (default: neptune)
#       [--approved-cost-ref <ref>]       (required with, and only with, --stages neptune,s3vectors)
#   <env> must be dev (the only approved AWS environment, docs/agents.md section 7).
#
# --stages selects the LoaderMain stages in the PRINTED run-task command. The default, neptune,
# makes no model call and is what /readyz needs: readiness checks auth, queryEngine (generation
# and embedding key present and budget left, no provider request) and graphStore (a graph reader
# for services_graph_run_id, whose neptune load manifest the wiring reads at startup)
# (modules/services Application.scala:256-257, Wiring.scala:73-74 and 209-227); none of them
# reads the s3vectors manifest or the vector index. The query path's semantic step does query
# the vector index (Wiring.scala:348-359); what it returns for a run with no loaded vectors is
# UNVERIFIED.
# --stages neptune,s3vectors adds the s3vectors stage, which EMBEDS every summary through the
# billed embedding provider. It needs --approved-cost-ref <ref> (the human's recorded cost
# approval, for example a gate file path and section; letters, digits and ._:/#- only), and the
# script prints the embedding spend cap and where it comes from: limits.maxEmbedTokens in
# modules/core/src/main/resources/scholarchain-defaults.json (read at run time), overridable by
# SCHOLARCHAIN_LIMIT_MAX_EMBED_TOKENS (modules/core Config.scala:384), enforced by the loader's
# EmbedBudget (modules/storage LoaderMain.scala:460) and reported as embedTokenCap= in its summary.
#
# What it does:
#   1. Copies <run-dir> to <staging-dir>/run-<hex>/ (byte for byte; symlinks are refused).
#   2. In every <staging-dir>/run-<hex>/load-manifests/*.json (top level only), rewrites ONLY the
#      value of `outputRoot` (a file: URI written by Spark --local, modules/spark Export.scala rootUri) to
#        s3://<data-bucket>/<graph-prefix>runs/run-<hex>
#      which is the key layout LoaderMain and query-api read (modules/storage ObjectStore.scala
#      S3Keys.graphLoadManifest: <graph>runs/<run-seg>/load-manifests/<target>.json). The
#      rewrite is a single literal substitution of the `"outputRoot":<old>` member (compact
#      uPickle form) or the `"outputRoot": <old>` member (pretty-printed form, one space); every
#      other byte of the manifest is kept, and the script checks with jq that nothing else changed.
#      Table `path`s are relative to outputRoot (LoadManifest.resolve), so they need no change.
#   3. Leaves runId, runRecordPath and provenance (including provenance.outputLocation, the
#      historical local location) unchanged. runId is a stored manifest field that the load
#      manifest validation only checks for shape (modules/core LoadManifestChecks.scala:410);
#      RunId.compute over provenance is checked only for _RUN.json (Records.scala:624), which is
#      copied unchanged. So the rewrite does not change or invalidate the run ID.
#   4. Verifies that every file other than the rewritten manifests (every Parquet file, _SUCCESS,
#      _RUN.json, run-details.json) is byte-identical (sha256) to the source, and that the file
#      lists match.
#   5. Writes <staging-dir>/STAGING-RECORD.txt (source path, sha256 of every original and
#      rewritten manifest, the rewrite diff, sha256 of every staged file, the printed commands)
#      and prints the ordered human command list.
#
# Refusals before anything is written: env other than dev; run dir name not
# run-<64 hex>; missing load-manifests/neptune.json (or s3vectors.json with that stage); a bad
# --stages value, or s3vectors without --approved-cost-ref; a manifest that is not
# scholarchain-load-manifest formatVersion 1 (older Spark output such as the
# scholarchain-spark-load-v1 manifests of modules/spark/target/real-run-1..3 is refused: the loader
# rejects any other manifestFormat, modules/core LoadManifestChecks.scala:399-400), whose runId is not this run, whose target is not its file name, whose
# outputRoot is not a file: URI (a plain path is refused, not guessed), whose provenance.codeVersion
# is not clean hex (LoadGuard refuses -dirty code versions in production), or that holds any
# other file: string; staging dir that exists, whose parent does not exist, or that lies inside
# the repository or inside the source run dir; a bad bucket name or graph prefix.
#
# Requires: bash, jq, sha256sum, find, sort, diff. No secrets are read or written.
set -euo pipefail

die() {
  echo "stage-local-graph-run: REFUSED: $*" >&2
  exit 2
}

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd -P)"
REPO_ROOT="$(cd "$SCRIPT_DIR/../.." && pwd -P)"

for tool in jq sha256sum find sort diff; do
  command -v "$tool" >/dev/null 2>&1 || die "$tool is required"
done

[ $# -ge 1 ] || die "usage: $0 <env> --run-dir <run-<64 hex>> --data-bucket <name> --graph-prefix <prefix/> --staging-dir <new dir> [--stages neptune|neptune,s3vectors] [--approved-cost-ref <ref>]"
ENVIRONMENT="$1"
shift
[ "$ENVIRONMENT" = dev ] || die "environment '$ENVIRONMENT' is not approved for this script (only dev)"

RUN_DIR=""
BUCKET=""
PREFIX=""
STAGING=""
STAGES="neptune"
COST_REF=""
while [ $# -gt 0 ]; do
  case "$1" in
    --run-dir | --data-bucket | --graph-prefix | --staging-dir | --stages | --approved-cost-ref)
      [ $# -ge 2 ] && [ -n "$2" ] || die "$1 needs a value"
      case "$1" in
        --run-dir) RUN_DIR="$2" ;;
        --data-bucket) BUCKET="$2" ;;
        --graph-prefix) PREFIX="$2" ;;
        --staging-dir) STAGING="$2" ;;
        --stages) STAGES="$2" ;;
        --approved-cost-ref) COST_REF="$2" ;;
      esac
      shift 2
      ;;
    *) die "unknown argument: $1" ;;
  esac
done
[ -n "$RUN_DIR" ] || die "--run-dir is required"
[ -n "$BUCKET" ] || die "--data-bucket is required"
[ -n "$PREFIX" ] || die "--graph-prefix is required"
[ -n "$STAGING" ] || die "--staging-dir is required"

# --- loader stages and, for s3vectors, the cost approval and the embedding spend cap
EMBED_CAP=""
DEFAULTS_REL="modules/core/src/main/resources/scholarchain-defaults.json"
case "$STAGES" in
  neptune)
    [ -z "$COST_REF" ] || die "--approved-cost-ref is only for --stages neptune,s3vectors (the neptune stage makes no model call)"
    ;;
  neptune,s3vectors)
    [ -n "$COST_REF" ] || die "--stages neptune,s3vectors makes billed embedding calls; it needs --approved-cost-ref <the human's recorded cost approval>"
    [ "${#COST_REF}" -le 200 ] && [[ "$COST_REF" =~ ^[A-Za-z0-9][A-Za-z0-9._:/#-]*$ ]] ||
      die "--approved-cost-ref '$COST_REF' must be 1-200 characters of letters, digits and ._:/#-"
    EMBED_CAP="$(jq -r '.values["limits.maxEmbedTokens"] // empty' "$REPO_ROOT/$DEFAULTS_REL" 2>/dev/null || true)"
    EMBED_CAP="${EMBED_CAP%$'\r'}"
    [[ "$EMBED_CAP" =~ ^[1-9][0-9]*$ ]] || die "cannot read limits.maxEmbedTokens from $DEFAULTS_REL (got '$EMBED_CAP')"
    ;;
  *) die "--stages must be neptune or neptune,s3vectors (got '$STAGES')" ;;
esac

# --- bucket and prefix (the rules of LoadManifestChecks.outputRoot and the data_prefixes variable)
[[ "$BUCKET" =~ ^[a-z0-9][a-z0-9.-]{1,61}[a-z0-9]$ ]] || die "--data-bucket '$BUCKET' is not a plain S3 bucket name"
[[ "$BUCKET" != *..* ]] || die "--data-bucket must not contain '..'"
[[ ! "$BUCKET" =~ ^[0-9]+\.[0-9]+\.[0-9]+\.[0-9]+$ ]] || die "--data-bucket must not look like an IP address"
[ "${#PREFIX}" -le 1002 ] && [[ "$PREFIX" =~ ^[A-Za-z0-9][A-Za-z0-9._=/-]*/$ ]] || die "--graph-prefix '$PREFIX' must be a relative key prefix ending in /"
[[ "$PREFIX" != *//* ]] || die "--graph-prefix must not contain //"
IFS=/ read -r -a prefix_segments <<<"${PREFIX%/}"
for s in "${prefix_segments[@]}"; do
  [ "$s" != . ] && [ "$s" != .. ] || die "--graph-prefix must not contain a '.' or '..' segment"
done

# --- source run directory
[ -d "$RUN_DIR" ] || die "run dir '$RUN_DIR' does not exist"
SRC="$(cd "$RUN_DIR" && pwd -P)"
SEG="$(basename "$SRC")"
[[ "$SEG" =~ ^run-[0-9a-f]{64}$ ]] || die "run dir name '$SEG' is not run-<64 lowercase hex>"
HEX="${SEG#run-}"
RUN_ID="run:$HEX"
[ -f "$SRC/load-manifests/neptune.json" ] || die "$SRC/load-manifests/neptune.json is missing (query-api and the neptune stage need it)"
if [ "$STAGES" = neptune,s3vectors ]; then
  [ -f "$SRC/load-manifests/s3vectors.json" ] || die "$SRC/load-manifests/s3vectors.json is missing (the s3vectors stage needs it)"
fi
[ -z "$(find "$SRC" -type l -print -quit)" ] || die "the run dir contains symbolic links; refusing to follow them"
find "$SRC" -type f -name '*.parquet' -print -quit | grep -q . || die "the run dir contains no .parquet file"

# --- staging directory: new, parent exists, outside the repository and the source
case "$STAGING" in */) STAGING="${STAGING%/}" ;; esac
ST_BASE="$(basename "$STAGING")"
[ "$ST_BASE" != . ] && [ "$ST_BASE" != .. ] && [ -n "$ST_BASE" ] || die "--staging-dir must name a new directory"
[ ! -e "$STAGING" ] && [ ! -L "$STAGING" ] || die "staging dir '$STAGING' already exists; staged outputs are never overwritten"
ST_PARENT_IN="$(dirname "$STAGING")"
[ -d "$ST_PARENT_IN" ] || die "parent of the staging dir '$ST_PARENT_IN' does not exist"
ST_PARENT="$(cd "$ST_PARENT_IN" && pwd -P)"
ST="$ST_PARENT/$ST_BASE"
lc() { printf '%s' "$1" | tr 'A-Z' 'a-z'; }
inside() { # inside <path> <dir>: true when path equals dir or lies below it (case-insensitive)
  local p d
  p="$(lc "$1")/"
  d="$(lc "$2")/"
  [[ "$p" == "$d"* ]]
}
inside "$ST" "$REPO_ROOT" && die "staging dir '$ST' is inside the repository ($REPO_ROOT); choose a directory outside it"
inside "$ST" "$SRC" && die "staging dir '$ST' is inside the source run dir"

# --- check every manifest before writing anything
NEW_ROOT="s3://$BUCKET/${PREFIX}runs/$SEG"
MANIFESTS=()
while IFS= read -r -d '' f; do MANIFESTS+=("$f"); done < <(find "$SRC/load-manifests" -maxdepth 1 -type f -name '*.json' -print0 | LC_ALL=C sort -z)
for f in "${MANIFESTS[@]}"; do
  name="$(basename "$f" .json)"
  jq -e 'type == "object"' "$f" >/dev/null 2>&1 || die "$f is not a JSON object"
  jq -e '.manifestFormat == "scholarchain-load-manifest" and .formatVersion == 1' "$f" >/dev/null ||
    die "$f: manifestFormat '$(jq -r '.manifestFormat // "<none>"' "$f")' formatVersion '$(jq -r '.formatVersion // "<none>"' "$f")' is not scholarchain-load-manifest 1, the only format the loader reads (older Spark output such as scholarchain-spark-load-v1 cannot be staged; rerun Spark --local at the current commit)"
  jq -e --arg t "$name" --arg r "$RUN_ID" '.target == $t and .runId == $r' "$f" >/dev/null ||
    die "$f: not the $name load manifest of $RUN_ID (target or runId differs)"
  jq -e '.outputRoot | type == "string" and startswith("file:")' "$f" >/dev/null ||
    die "$f: outputRoot '$(jq -r '.outputRoot // "<none>"' "$f")' is not a file: URI (Spark --local writes file:...; a plain path is refused, not guessed)"
  cv="$(jq -r '.provenance.codeVersion // ""' "$f")"
  [[ "$cv" =~ ^[0-9a-f]{7,40}$ ]] || die "$f: provenance.codeVersion '$cv' is not clean hex; the loader refuses it (modules/storage LoadGuard.scala)"
  others="$(jq -r '[paths(type == "string") as $p | select($p != ["outputRoot"]) | getpath($p) | select(startswith("file:"))] | length' "$f")"
  [ "$others" = 0 ] || die "$f: $others string(s) other than outputRoot hold a file: URI; the rewrite would be incomplete"
done

# --- copy. From here on a refusal leaves a partial staging dir; the EXIT trap marks it so it is
# never uploaded by mistake (STAGING-FAILED.txt, and no STAGING-RECORD.txt).
mkdir "$ST"
STAGED_OK=0
mark_failed() {
  [ "$STAGED_OK" = 1 ] || echo "INCOMPLETE: staging failed; do not upload this directory" >"$ST/STAGING-FAILED.txt"
}
trap mark_failed EXIT
cp -R -p "$SRC" "$ST/$SEG"
DST="$ST/$SEG"

# --- rewrite outputRoot in every manifest (literal substitution of exactly one member)
DIFFS=""
MAN_SUMS=""
for f in "${MANIFESTS[@]}"; do
  rel="load-manifests/$(basename "$f")"
  out="$DST/$rel"
  old_json="$(jq -c '.outputRoot' "$f")"
  new_json="$(jq -cn --arg v "$NEW_ROOT" '$v')"
  IFS= read -r -d '' content <"$f" || true
  # The member in the compact uPickle form ("outputRoot":<v>) or the pretty form ("outputRoot": <v>).
  occurrences() { local rest="${content//"$1"/}"; printf '%s' $(((${#content} - ${#rest}) / ${#1})); }
  n_compact="$(occurrences "\"outputRoot\":$old_json")"
  n_pretty="$(occurrences "\"outputRoot\": $old_json")"
  if [ "$n_compact" = 1 ] && [ "$n_pretty" = 0 ]; then
    sep=""
  elif [ "$n_compact" = 0 ] && [ "$n_pretty" = 1 ]; then
    sep=" "
  else
    die "$f: expected exactly one '\"outputRoot\":<value>' or '\"outputRoot\": <value>' member, found $n_compact compact and $n_pretty pretty"
  fi
  needle="\"outputRoot\":$sep$old_json"
  printf '%s' "${content/"$needle"/"\"outputRoot\":$sep$new_json"}" >"$out"
  jq -e --arg v "$NEW_ROOT" '.outputRoot == $v' "$out" >/dev/null || die "$out: rewritten outputRoot does not read back"
  cmp -s <(jq -S 'del(.outputRoot)' "$f") <(jq -S 'del(.outputRoot)' "$out") ||
    die "$out: something other than outputRoot changed"
  o_sum="$(sha256sum "$f" | cut -d' ' -f1)"
  n_sum="$(sha256sum "$out" | cut -d' ' -f1)"
  MAN_SUMS+="$rel original  $o_sum"$'\n'"$rel rewritten $n_sum"$'\n'
  DIFFS+="$(diff -u --label "original/$rel" --label "staged/$rel" <(jq . "$f") <(jq . "$out") || true)"$'\n'
done

# --- byte identity of everything else
list_files() { (cd "$1" && find . -type f -print | LC_ALL=C sort); }
[ "$(list_files "$SRC")" = "$(list_files "$DST")" ] || die "the staged file list differs from the source"
PARQUET=0
OTHER=0
FILE_SUMS=""
# Exactly the rewritten manifests (top-level load-manifests/*.json) skip the byte check; any other
# file, including a nested load-manifests/<dir>/x.json, is byte-compared and counted.
declare -A REWRITTEN=()
for f in "${MANIFESTS[@]}"; do REWRITTEN["./load-manifests/$(basename "$f")"]=1; done
while IFS= read -r p; do
  if [ -n "${REWRITTEN[$p]:-}" ]; then
    FILE_SUMS+="$(sha256sum "$DST/$p" | cut -d' ' -f1)  ${p#./} (rewritten)"$'\n'
    continue
  fi
  a="$(sha256sum "$SRC/$p" | cut -d' ' -f1)"
  b="$(sha256sum "$DST/$p" | cut -d' ' -f1)"
  [ "$a" = "$b" ] || die "$p differs after the copy (source $a, staged $b)"
  case "$p" in *.parquet) PARQUET=$((PARQUET + 1)) ;; *) OTHER=$((OTHER + 1)) ;; esac
  FILE_SUMS+="$b  ${p#./}"$'\n'
done < <(list_files "$SRC")
TOTAL=$((PARQUET + OTHER + ${#MANIFESTS[@]}))

# --- the ordered human command list
if command -v cygpath >/dev/null 2>&1; then UPLOAD_SRC="$(cygpath -m -- "$DST")"; else UPLOAD_SRC="$DST"; fi
DEST="s3://$BUCKET/${PREFIX}runs/$SEG/"
PIPE_RUN="stage-local-${HEX:0:12}"
if [ "$STAGES" = neptune ]; then
  STAGE_NOTE="#    Stages: neptune only (no model call; enough for /readyz). The s3vectors stage is not run:
#    it makes billed embedding calls and needs --stages neptune,s3vectors --approved-cost-ref <ref>."
  CAP_CHECK=""
else
  STAGE_NOTE="#    Stages: neptune,s3vectors. COST: s3vectors embeds every staged summary through the billed
#    embedding provider. Approved cost reference: $COST_REF
#    Spend cap: limits.maxEmbedTokens = $EMBED_CAP tokens per loader run ($DEFAULTS_REL, shipped
#    default), unless the task definition sets SCHOLARCHAIN_LIMIT_MAX_EMBED_TOKENS (modules/core
#    Config.scala:384). The loader enforces it (EmbedBudget, modules/storage LoaderMain.scala:460) and
#    prints embedTokensUsed=, embedTokensRemaining= and embedTokenCap= in its summary line."
  CAP_CHECK="# 5b. The embedding cap override of that revision (expect NO output: the default cap $EMBED_CAP applies;
#     any value printed here is the cap instead, and must be covered by the approval $COST_REF):
aws ecs describe-task-definition --region \"\$REGION\" --task-definition \"\$TASKDEF\" --query 'taskDefinition.containerDefinitions[?name==\`loader\`].environment[] | [?name==\`SCHOLARCHAIN_LIMIT_MAX_EMBED_TOKENS\`].value' --output text
"
fi
COMMANDS="$(
  cat <<EOF
# Run from the repository root, in your own terminal, with your dev credentials (never in an
# agent session). Terraform: only init and output (read-only).
terraform -chdir=infra/terraform init -backend-config="\$SCHOLARCHAIN_BACKEND_CONFIG"
REGION="\$(terraform -chdir=infra/terraform output -raw aws_region)"
test "\$(terraform -chdir=infra/terraform output -json bucket_names | jq -r .data)" = "$BUCKET" && echo bucket OK
test "\$(terraform -chdir=infra/terraform output -json data_prefixes | jq -r .graph)" = "$PREFIX" && echo prefix OK
CLUSTER="\$(terraform -chdir=infra/terraform output -raw ecs_cluster_name)"
FAMILY="\$(terraform -chdir=infra/terraform output -raw loader_task_family)"
NAME_PREFIX="\$(terraform -chdir=infra/terraform output -raw name_prefix)"
IMAGE_TAG="\$(terraform -chdir=infra/terraform output -raw image_tag)"
# 1. The destination must be empty (expect NO output; never overwrite a run):
aws s3 ls "$DEST" --region "\$REGION"
# 2. Upload the staged run (copy only):
aws s3 cp --recursive "$UPLOAD_SRC" "$DEST" --region "\$REGION"
# 3. Expect $TOTAL objects:
aws s3 ls --recursive "$DEST" --region "\$REGION" | wc -l
# 4. Network configuration of the state machine's LoadStores state (modules/pipeline main.tf:
#    Subnets = module.network.app_subnet_ids, SecurityGroups = [security_group_ids.loader],
#    AssignPublicIp = DISABLED). There is no root output for them, so read them by their
#    Terraform-set names (modules/network: <name_prefix>-app-<az>, Tier=app; <name_prefix>-loader):
SUBNETS="\$(aws ec2 describe-subnets --region "\$REGION" --filters "Name=tag:Name,Values=\$NAME_PREFIX-app-*" "Name=tag:Tier,Values=app" --query 'Subnets[].SubnetId' --output text | tr -s '\t ' ',')"
SG="\$(aws ec2 describe-security-groups --region "\$REGION" --filters "Name=group-name,Values=\$NAME_PREFIX-loader" --query 'SecurityGroups[].GroupId' --output text)"
echo "subnets=\$SUBNETS sg=\$SG"   # expect one subnet per AZ and exactly one sg-...
# 5. Pin ONE loader task definition revision (a full ARN ending in :<revision>), print it, and
#    check that its loader image tag equals IMAGE_TAG. This script is offline, so it cannot know
#    the revision: use exactly the ARN printed here, and stop on STOP.
TASKDEF="\$(aws ecs describe-task-definition --region "\$REGION" --task-definition "\$FAMILY" --query 'taskDefinition.taskDefinitionArn' --output text)"
echo "loader task definition revision to use: \$TASKDEF"
case "\$TASKDEF" in arn:aws*:ecs:*:task-definition/"\$FAMILY":[0-9]*) echo "revision ARN OK" ;; *) echo "STOP: '\$TASKDEF' is not a revision ARN of \$FAMILY" ;; esac
LOADER_IMAGE="\$(aws ecs describe-task-definition --region "\$REGION" --task-definition "\$TASKDEF" --query 'taskDefinition.containerDefinitions[?name==\`loader\`].image | [0]' --output text)"
if [ "\${LOADER_IMAGE##*:}" = "\$IMAGE_TAG" ]; then echo "image tag OK: \$LOADER_IMAGE"; else echo "STOP: \$TASKDEF runs '\$LOADER_IMAGE', not image tag '\$IMAGE_TAG'"; fi
${CAP_CHECK}# 6. Run the loader with the state machine's container override (Name=loader, Command = LoaderMain
#    arguments, SCHOLARCHAIN_RUN_ID set), on exactly the revision pinned in step 5.
$STAGE_NOTE
TASK="\$(aws ecs run-task --region "\$REGION" --cluster "\$CLUSTER" --launch-type FARGATE --task-definition "\$TASKDEF" \\
  --network-configuration "awsvpcConfiguration={subnets=[\$SUBNETS],securityGroups=[\$SG],assignPublicIp=DISABLED}" \\
  --overrides '{"containerOverrides":[{"name":"loader","command":["--graph-run","$SEG","--stages","$STAGES"],"environment":[{"name":"SCHOLARCHAIN_RUN_ID","value":"$PIPE_RUN"}]}]}' \\
  --query 'tasks[0].taskArn' --output text)"
echo "task=\$TASK"   # if it is empty or None, read the failures in the run-task output and stop
aws ecs wait tasks-stopped --region "\$REGION" --cluster "\$CLUSTER" --tasks "\$TASK"   # repeat if the waiter times out (10 min)
aws ecs describe-tasks --region "\$REGION" --cluster "\$CLUSTER" --tasks "\$TASK" --query 'tasks[0].[lastStatus,stopReason,containers[0].exitCode]'
# Expect exit code 0; the loader prints one summary line per stage to its CloudWatch log stream.
# 7. In your out-of-repo local tfvars (\$SCHOLARCHAIN_LOCAL_TFVARS) set:
services_graph_run_id = "$SEG"
# then produce a plan with scripts/deploy/plan.sh dev --image-tag "\$IMAGE_TAG", review it, and run
# the reviewed plan yourself; afterwards check /readyz with the smoke script.
EOF
)"

{
  echo "STAGING RECORD (scripts/reproduce/stage-local-graph-run.sh)"
  echo "created_utc:      $(date -u +%Y-%m-%dT%H:%M:%SZ)"
  echo "environment:      $ENVIRONMENT"
  echo "script_sha256:    $(sha256sum "$SCRIPT_DIR/$(basename "${BASH_SOURCE[0]}")" | cut -d' ' -f1)"
  echo "repo_head:        $(git -C "$REPO_ROOT" rev-parse HEAD 2>/dev/null || echo unknown)"
  echo "source_run_dir:   $SRC"
  echo "staged_run_dir:   $DST"
  echo "run_id:           $RUN_ID"
  echo "new_outputRoot:   $NEW_ROOT"
  echo "destination:      $DEST"
  echo "loader_stages:    $STAGES"
  if [ "$STAGES" = neptune ]; then
    echo "cost:             no model call (neptune only)"
  else
    echo "cost:             billed embedding calls; approved_cost_ref=$COST_REF; embed cap limits.maxEmbedTokens=$EMBED_CAP ($DEFAULTS_REL)"
  fi
  echo "files:            $TOTAL ($PARQUET parquet byte-identical, $OTHER other byte-identical, ${#MANIFESTS[@]} manifests rewritten)"
  echo "unchanged fields: runId, runRecordPath, provenance (incl. outputLocation), tables"
  echo
  echo "== manifest sha256 (original, rewritten)"
  printf '%s' "$MAN_SUMS"
  echo
  echo "== rewrite diff (jq-pretty form)"
  printf '%s' "$DIFFS"
  echo
  echo "== sha256 of every staged file"
  printf '%s' "$FILE_SUMS"
  echo
  echo "== human commands"
  printf '%s\n' "$COMMANDS"
} >"$ST/STAGING-RECORD.txt"
STAGED_OK=1

echo "STAGED $RUN_ID"
echo "  source:  $SRC"
echo "  staged:  $DST"
echo "  record:  $ST/STAGING-RECORD.txt"
echo "  files:   $TOTAL ($PARQUET parquet unchanged, ${#MANIFESTS[@]} manifests rewritten to $NEW_ROOT)"
echo
printf '%s\n' "$COMMANDS"
