#!/usr/bin/env bash
# scripts/reproduce/test-stage-local-graph-run.sh: offline self-test of stage-local-graph-run.sh.
#
# Builds a tiny synthetic run directory (fake Parquet bytes, compact load manifests with a file:
# outputRoot) in a temporary directory OUTSIDE the repository and checks the staging script's
# behaviour. No AWS, no network, no Terraform; nothing is written inside the repository.
#
# Usage: bash scripts/reproduce/test-stage-local-graph-run.sh
# Exit 0 when every case passes, 1 otherwise.
set -uo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd -P)"
REPO_ROOT="$(cd "$SCRIPT_DIR/../.." && pwd -P)"
SUT="$SCRIPT_DIR/stage-local-graph-run.sh"

TMP="$(mktemp -d)"
TMP="$(cd "$TMP" && pwd -P)"
case "$(printf '%s' "$TMP/" | tr 'A-Z' 'a-z')" in
  "$(printf '%s' "$REPO_ROOT/" | tr 'A-Z' 'a-z')"*) echo "temporary dir $TMP is inside the repository; set TMPDIR elsewhere" >&2; exit 1 ;;
esac
cleanup() { rm -rf -- "$TMP"; }
trap cleanup EXIT

PASS=0
FAIL=0
ok() { PASS=$((PASS + 1)); echo "PASS $1"; }
bad() { FAIL=$((FAIL + 1)); echo "FAIL $1"; }

HEX="0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
BUCKET="scholarchain-dev-data-example"
PREFIX="graph/"
EXPECT_ROOT="s3://$BUCKET/${PREFIX}runs/run-$HEX"

# make_run <parent> <dir name> [codeVersion] [extra provenance parameter value]
make_run() {
  local parent="$1" name="$2" cv="${3:-a7fd0dabec3c23bbf22ce313550fc67c5341f383}" extra="${4:-/local/input}"
  local d="$parent/$name" root
  mkdir -p "$d/nodes_work/bucket=0" "$d/edges_authored" "$d/load-manifests"
  head -c 300 /dev/urandom >"$d/nodes_work/bucket=0/part-00000-x.c000.snappy.parquet"
  head -c 200 /dev/urandom >"$d/edges_authored/part-00000-y.c000.snappy.parquet"
  : >"$d/nodes_work/_SUCCESS"
  printf '{"schemaVersion":1,"manifest":{"runId":"run:%s"}}' "$HEX" >"$d/_RUN.json"
  root="file:/C:/synthetic/$name"
  for t in neptune s3vectors; do
    printf '{"manifestFormat":"scholarchain-load-manifest","formatVersion":1,"target":"%s","runId":"run:%s","outputRoot":"%s","runRecordPath":"_RUN.json","provenance":{"schemaVersion":1,"datasetId":"synthetic","datasetVersion":"v1","codeVersion":"%s","parameters":{"input.work.path":"%s"},"outputLocation":"C:/synthetic"},"tables":[{"table":"nodes_work","path":"nodes_work","rows":12345678901}],"notes":["n"]}' \
      "$t" "$HEX" "$root" "$cv" "$extra" >"$d/load-manifests/$t.json"
  done
  printf '%s' "$d"
}

run_sut() { bash "$SUT" "$@" >"$TMP/out.txt" 2>&1; }

# --- 1. happy path: rewrite done, parquet unchanged, run ID unchanged, record written
SRC="$(make_run "$TMP/src1" "run-$HEX")"
ST="$TMP/stage1"
if run_sut dev --run-dir "$SRC" --data-bucket "$BUCKET" --graph-prefix "$PREFIX" --staging-dir "$ST"; then
  ok "stages a valid run (exit 0)"
else
  bad "stages a valid run (exit $?): $(tail -3 "$TMP/out.txt")"
fi
M="$ST/run-$HEX/load-manifests/neptune.json"
if [ "$(jq -r .outputRoot "$M" 2>/dev/null)" = "$EXPECT_ROOT" ] &&
  [ "$(jq -r .outputRoot "$ST/run-$HEX/load-manifests/s3vectors.json" 2>/dev/null)" = "$EXPECT_ROOT" ]; then
  ok "outputRoot rewritten to $EXPECT_ROOT in every manifest"
else
  bad "outputRoot rewritten (got '$(jq -r .outputRoot "$M" 2>/dev/null)')"
fi
if cmp -s <(jq -S 'del(.outputRoot)' "$SRC/load-manifests/neptune.json") <(jq -S 'del(.outputRoot)' "$M" 2>/dev/null) &&
  [ "$(jq -r .runId "$M" 2>/dev/null)" = "run:$HEX" ] && grep -q '"rows":12345678901' "$M" 2>/dev/null; then
  ok "only outputRoot changed (runId, provenance, rows bytes kept)"
else
  bad "only outputRoot changed"
fi
same=1
for p in nodes_work/bucket=0/part-00000-x.c000.snappy.parquet edges_authored/part-00000-y.c000.snappy.parquet _RUN.json nodes_work/_SUCCESS; do
  [ "$(sha256sum "$SRC/$p" | cut -d' ' -f1)" = "$(sha256sum "$ST/run-$HEX/$p" 2>/dev/null | cut -d' ' -f1)" ] || same=0
done
[ "$same" = 1 ] && ok "parquet and other files byte-identical to the source" || bad "parquet and other files byte-identical"
[ "$(jq -r .outputRoot "$SRC/load-manifests/neptune.json")" = "file:/C:/synthetic/run-$HEX" ] &&
  ok "source manifest left unchanged" || bad "source manifest left unchanged"
R="$ST/STAGING-RECORD.txt"
if [ -f "$R" ] && grep -q "neptune.json original  $(sha256sum "$SRC/load-manifests/neptune.json" | cut -d' ' -f1)" "$R" &&
  grep -q "neptune.json rewritten $(sha256sum "$M" | cut -d' ' -f1)" "$R" && grep -q "^+  \"outputRoot\": \"$EXPECT_ROOT\"" "$R" &&
  grep -q -- "--graph-run\",\"run-$HEX\"" "$R" && grep -q "services_graph_run_id = \"run-$HEX\"" "$R" &&
  [ ! -e "$ST/STAGING-FAILED.txt" ]; then
  ok "STAGING-RECORD.txt has both manifest sha256s, the diff, and the loader and tfvars commands"
else
  bad "STAGING-RECORD.txt content"
fi
grep -q "aws ecs run-task" "$TMP/out.txt" && grep -q "assignPublicIp=DISABLED" "$TMP/out.txt" &&
  grep -q '"name":"loader"' "$TMP/out.txt" && grep -q "SCHOLARCHAIN_RUN_ID" "$TMP/out.txt" &&
  ok "prints the run-task command with the state machine's override and network settings" ||
  bad "prints the run-task command"
grep -qF '"--stages","neptune"]' "$TMP/out.txt" && ! grep -q 's3vectors"\]' "$TMP/out.txt" &&
  grep -q "Stages: neptune only (no model call" "$TMP/out.txt" && grep -q "^loader_stages:    neptune$" "$R" &&
  ! grep -q "SCHOLARCHAIN_LIMIT_MAX_EMBED_TOKENS" "$TMP/out.txt" &&
  ok "default stages: the printed run-task loads neptune only, no s3vectors, no embedding" ||
  bad "default stages neptune only"
grep -qF 'echo "loader task definition revision to use: $TASKDEF"' "$TMP/out.txt" &&
  grep -qF 'task-definition/"$FAMILY":[0-9]*) echo "revision ARN OK"' "$TMP/out.txt" &&
  grep -qF 'if [ "${LOADER_IMAGE##*:}" = "$IMAGE_TAG" ]; then echo "image tag OK' "$TMP/out.txt" &&
  grep -qF -- '--task-definition "$TASKDEF" \' "$TMP/out.txt" &&
  ok "prints the pinned revision ARN and an automatic image-tag check; run-task uses that ARN" ||
  bad "pinned revision ARN and image-tag check"
grep -qF 'out-of-repo local tfvars ($SCHOLARCHAIN_LOCAL_TFVARS)' "$TMP/out.txt" && ! grep -q "git-ignored" "$TMP/out.txt" &&
  ok "names the local tfvars by \$SCHOLARCHAIN_LOCAL_TFVARS, not as git-ignored" || bad "local tfvars wording"

# --- 2. refuses a staging dir inside the repository (and creates nothing there)
INREPO="$REPO_ROOT/stage-selftest-$$-should-not-exist"
if run_sut dev --run-dir "$SRC" --data-bucket "$BUCKET" --graph-prefix "$PREFIX" --staging-dir "$INREPO"; then
  bad "refuses a staging dir inside the repository (exit 0)"
elif grep -q "inside the repository" "$TMP/out.txt" && [ ! -e "$INREPO" ]; then
  ok "refuses a staging dir inside the repository; nothing created"
else
  bad "refuses a staging dir inside the repository: $(tail -2 "$TMP/out.txt")"
fi

# --- 3. refuses an existing staging dir (and leaves it untouched)
EXIST="$TMP/existing"
mkdir "$EXIST"
echo keep >"$EXIST/keep.txt"
if run_sut dev --run-dir "$SRC" --data-bucket "$BUCKET" --graph-prefix "$PREFIX" --staging-dir "$EXIST"; then
  bad "refuses an existing staging dir (exit 0)"
elif grep -q "already exists" "$TMP/out.txt" && [ "$(ls -A "$EXIST")" = keep.txt ]; then
  ok "refuses an existing staging dir; it is untouched"
else
  bad "refuses an existing staging dir: $(tail -2 "$TMP/out.txt")"
fi

# --- 4. refuses a dir that is not run-<64 hex>
BADSRC="$(make_run "$TMP/src4" "run-abc123")"
if run_sut dev --run-dir "$BADSRC" --data-bucket "$BUCKET" --graph-prefix "$PREFIX" --staging-dir "$TMP/stage4"; then
  bad "refuses a non run-<64 hex> dir (exit 0)"
elif grep -q "not run-<64 lowercase hex>" "$TMP/out.txt" && [ ! -e "$TMP/stage4" ]; then
  ok "refuses a non run-<64 hex> dir"
else
  bad "refuses a non run-<64 hex> dir: $(tail -2 "$TMP/out.txt")"
fi
UPPER="$(make_run "$TMP/src4b" "run-$(printf '%s' "$HEX" | tr 'a-f' 'A-F')")"
if run_sut dev --run-dir "$UPPER" --data-bucket "$BUCKET" --graph-prefix "$PREFIX" --staging-dir "$TMP/stage4b"; then
  bad "refuses an upper-case hex run dir (exit 0)"
else
  ok "refuses an upper-case hex run dir"
fi

# --- 5. further refusals (each before anything is written)
expect_refused() { # expect_refused <label> <pattern> <staging dir> <args...>
  local label="$1" pat="$2" st="$3"
  shift 3
  if run_sut "$@" --staging-dir "$st"; then
    bad "$label (exit 0)"
  elif grep -q -- "$pat" "$TMP/out.txt" && [ ! -e "$st" ]; then
    ok "$label"
  else
    bad "$label: $(tail -2 "$TMP/out.txt")"
  fi
}
expect_refused "refuses an environment other than dev" "not approved" "$TMP/st5a" \
  local --run-dir "$SRC" --data-bucket "$BUCKET" --graph-prefix "$PREFIX"
DIRTY="$(make_run "$TMP/src5b" "run-$HEX" "a7fd0dabec3c-dirty")"
expect_refused "refuses a -dirty provenance code version" "not clean hex" "$TMP/st5b" \
  dev --run-dir "$DIRTY" --data-bucket "$BUCKET" --graph-prefix "$PREFIX"
OTHERFILE="$(make_run "$TMP/src5c" "run-$HEX" "" "file:/C:/elsewhere")"
expect_refused "refuses a manifest with another file: string" "other than outputRoot" "$TMP/st5c" \
  dev --run-dir "$OTHERFILE" --data-bucket "$BUCKET" --graph-prefix "$PREFIX"
expect_refused "refuses a graph prefix without trailing /" "must be a relative key prefix" "$TMP/st5d" \
  dev --run-dir "$SRC" --data-bucket "$BUCKET" --graph-prefix "graph"
expect_refused "refuses a graph prefix with a .. segment" "'.' or '..'" "$TMP/st5e" \
  dev --run-dir "$SRC" --data-bucket "$BUCKET" --graph-prefix "graph/../x/"
expect_refused "refuses a non-plain bucket name" "plain S3 bucket name" "$TMP/st5f" \
  dev --run-dir "$SRC" --data-bucket "Bad_Bucket" --graph-prefix "$PREFIX"
expect_refused "refuses a staging dir inside the source run dir" "inside the source run dir" "$SRC/stage-inside" \
  dev --run-dir "$SRC" --data-bucket "$BUCKET" --graph-prefix "$PREFIX"

# --- 6. --stages and --approved-cost-ref
expect_refused "refuses s3vectors without --approved-cost-ref" "needs --approved-cost-ref" "$TMP/st6a" \
  dev --run-dir "$SRC" --data-bucket "$BUCKET" --graph-prefix "$PREFIX" --stages neptune,s3vectors
expect_refused "refuses --approved-cost-ref with neptune only" "only for --stages neptune,s3vectors" "$TMP/st6b" \
  dev --run-dir "$SRC" --data-bucket "$BUCKET" --graph-prefix "$PREFIX" --approved-cost-ref gate-x
expect_refused "refuses an unknown --stages value" "must be neptune or neptune,s3vectors" "$TMP/st6c" \
  dev --run-dir "$SRC" --data-bucket "$BUCKET" --graph-prefix "$PREFIX" --stages s3vectors
expect_refused "refuses a cost ref with a space" "must be 1-200 characters" "$TMP/st6d" \
  dev --run-dir "$SRC" --data-bucket "$BUCKET" --graph-prefix "$PREFIX" --stages neptune,s3vectors --approved-cost-ref "a b"
NOVEC="$(make_run "$TMP/src6e" "run-$HEX")"
rm -f "$NOVEC/load-manifests/s3vectors.json"
expect_refused "refuses s3vectors when the run has no s3vectors manifest" "s3vectors.json is missing" "$TMP/st6e" \
  dev --run-dir "$NOVEC" --data-bucket "$BUCKET" --graph-prefix "$PREFIX" --stages neptune,s3vectors --approved-cost-ref gate-x
CAP="$(jq -r '.values["limits.maxEmbedTokens"]' "$REPO_ROOT/modules/core/src/main/resources/scholarchain-defaults.json" | tr -d '\r')"
REF="docs/agent-runs/phase-17/human-gate.md#cost"
if run_sut dev --run-dir "$SRC" --data-bucket "$BUCKET" --graph-prefix "$PREFIX" --staging-dir "$TMP/st6f" \
  --stages neptune,s3vectors --approved-cost-ref "$REF" &&
  grep -qF '"--stages","neptune,s3vectors"]' "$TMP/out.txt" &&
  grep -qF "Approved cost reference: $REF" "$TMP/out.txt" &&
  grep -qF "limits.maxEmbedTokens = $CAP tokens per loader run (modules/core/src/main/resources/scholarchain-defaults.json" "$TMP/out.txt" &&
  grep -qF "SCHOLARCHAIN_LIMIT_MAX_EMBED_TOKENS\`].value' --output text" "$TMP/out.txt" &&
  grep -qF "approved_cost_ref=$REF; embed cap limits.maxEmbedTokens=$CAP" "$TMP/st6f/STAGING-RECORD.txt"; then
  ok "s3vectors with a cost ref: prints the stage, the ref, the cap ($CAP) and its source, and a cap-override check"
else
  bad "s3vectors with a cost ref: $(tail -3 "$TMP/out.txt")"
fi

# --- 7. a pretty-printed manifest (valid format, file: outputRoot) is rewritten in place;
# a plain-path outputRoot and the older scholarchain-spark-load-v1 format (the form of
# modules/spark/target/real-run-1..3) are refused with a clear message.
PRETTY="$(make_run "$TMP/src7a" "run-$HEX")"
for t in neptune s3vectors; do
  jq . "$PRETTY/load-manifests/$t.json" >"$TMP/p.json" && mv "$TMP/p.json" "$PRETTY/load-manifests/$t.json"
done
if run_sut dev --run-dir "$PRETTY" --data-bucket "$BUCKET" --graph-prefix "$PREFIX" --staging-dir "$TMP/st7a"; then
  PM="$TMP/st7a/run-$HEX/load-manifests/neptune.json"
  if [ "$(jq -r .outputRoot "$PM")" = "$EXPECT_ROOT" ] && grep -qF "\"outputRoot\": \"$EXPECT_ROOT\"" "$PM" &&
    cmp -s <(sed 's#"outputRoot": "[^"]*"#ROOT#' "$PRETTY/load-manifests/neptune.json") <(sed 's#"outputRoot": "[^"]*"#ROOT#' "$PM"); then
    ok "pretty-printed manifest: outputRoot rewritten, pretty layout and every other byte kept"
  else
    bad "pretty-printed manifest rewrite"
  fi
else
  bad "pretty-printed manifest staged (exit $?): $(tail -2 "$TMP/out.txt")"
fi
PLAIN="$(make_run "$TMP/src7b" "run-$HEX")"
for t in neptune s3vectors; do
  sed 's#"outputRoot":"file:/C:/#"outputRoot":"C:/#' "$PLAIN/load-manifests/$t.json" >"$TMP/p.json" && mv "$TMP/p.json" "$PLAIN/load-manifests/$t.json"
done
expect_refused "refuses a plain-path outputRoot with a clear message" "is not a file: URI (Spark --local writes file:" "$TMP/st7b" \
  dev --run-dir "$PLAIN" --data-bucket "$BUCKET" --graph-prefix "$PREFIX"
OLDF="$(make_run "$TMP/src7c" "run-$HEX")"
for t in neptune s3vectors; do
  jq '.manifestFormat = "scholarchain-spark-load-v1" | del(.formatVersion) | .outputRoot |= sub("^file:/"; "")' \
    "$OLDF/load-manifests/$t.json" >"$TMP/p.json" && mv "$TMP/p.json" "$OLDF/load-manifests/$t.json"
done
expect_refused "refuses the older scholarchain-spark-load-v1 format (real-run-1..3 form)" "is not scholarchain-load-manifest 1" "$TMP/st7c" \
  dev --run-dir "$OLDF" --data-bucket "$BUCKET" --graph-prefix "$PREFIX"

# --- 8. a nested load-manifests/<dir>/x.json is byte-checked and counted, not treated as rewritten
NEST="$(make_run "$TMP/src8" "run-$HEX")"
mkdir -p "$NEST/load-manifests/sub"
printf '{"outputRoot":"file:/C:/not-a-manifest"}' >"$NEST/load-manifests/sub/extra.json"
NFILES="$(find "$NEST" -type f | wc -l | tr -d ' ')"
if run_sut dev --run-dir "$NEST" --data-bucket "$BUCKET" --graph-prefix "$PREFIX" --staging-dir "$TMP/st8" &&
  grep -q "^files:            $NFILES (2 parquet byte-identical, $((NFILES - 4)) other byte-identical, 2 manifests rewritten)$" "$TMP/st8/STAGING-RECORD.txt" &&
  grep -q "  load-manifests/sub/extra.json$" "$TMP/st8/STAGING-RECORD.txt" &&
  cmp -s "$NEST/load-manifests/sub/extra.json" "$TMP/st8/run-$HEX/load-manifests/sub/extra.json"; then
  ok "nested load-manifests/sub/extra.json: byte-identical, counted ($NFILES files), not marked rewritten"
else
  bad "nested manifest dir: $(grep '^files:' "$TMP/st8/STAGING-RECORD.txt" 2>/dev/null) / $(tail -2 "$TMP/out.txt")"
fi

echo "self-test: $PASS passed, $FAIL failed"
[ "$FAIL" = 0 ]
