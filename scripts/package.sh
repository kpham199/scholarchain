#!/usr/bin/env bash
# scripts/package.sh: build the deployable artifacts of one commit and record their checksums.
#
# WHO RUNS IT: anyone (agents, the human, a grader). It needs no AWS credentials and makes no
#   AWS call. Publishing is a separate, approved step: scripts/deploy/deploy.sh publish-jobs
#   (job jars) and build-push (images), run by deploy-engineer after recorded human approval.
#
# Usage:
#   scripts/package.sh [--allow-dirty] [--skip-image] [--require-image] [--out <dir>] [--dry-run]
#     --allow-dirty    package a working tree with uncommitted changes. The tag becomes
#                      <sha>-dirty and the record says deployable=false. That flag is advice to
#                      the operator: nothing reads this record automatically. deploy.sh
#                      build-push builds and tags its own images and publish-jobs takes jar
#                      paths as arguments; both refuse a dirty tree themselves.
#     --skip-image     do not try docker build even if a Docker daemon is available
#     --require-image  exit 3 if no Docker daemon is available (default: record UNVERIFIED, exit 0)
#     --out <dir>      parent directory for the package record (default target/package).
#                      Resolved with pwd -P; refused inside .claude/, docs/, modules/, .git/, datasets/, .terraform/,
#                      and refused inside the repository unless git ignores it.
#     --dry-run        print what would run; build nothing, write nothing
#
# WARNING: the default --out is under the repository's target/, which `sbt clean` empties (sbt
#   deletes the root project's target/ except its own keep list). Pass --out outside the
#   repository for a package record you must keep.
#
# Steps ("==> STEP" markers; one "==> CHECK <name> PASS|FAIL|SKIP <evidence>" per result):
#   preflight     clean tree (unless --allow-dirty); tag = full Git commit SHA of HEAD
#   sbt-build     one sbt JVM: packageJobs (hadoop/assembly, sparkAnalytics/assembly; jar names
#                 scholarchain-hadoop-job.jar and scholarchain-spark-job.jar) and
#                 services/Docker/stage (sbt-native-packager writes the image context with its
#                 Dockerfile to modules/services/target/docker/stage; no daemon needed)
#   jars          the two assembly jars under modules/{hadoop,spark}/target/scala-*/, copied to
#                 <record dir>/jobs/ with SHA-256 and size
#   image-context SHA-256 of every staged file, and one context digest over that sorted list
#   image         docker build -t scholarchain-services:<tag> <stage dir> ONLY when a Docker
#                 daemon answers `docker info`; otherwise SKIP and the image is recorded as
#                 UNVERIFIED (nothing is installed). The local image ID is recorded; the
#                 registry digest exists only after deploy.sh build-push.
#   record        <record dir>/package-record.json and <record dir>/SHA256SUMS
#
# Output: <out>/<tag>-<utc>/ (a new directory per run, never overwritten) and <out>/LATEST,
#   a one-line pointer to the newest record directory.
#
# Images: Terraform defines two ECR repositories (query-api and loader). Only the services image
#   (sbt-native-packager, packageName scholarchain-services) has a build definition. There is no
#   loader image build, and deploy.sh build-push still expects packaging/docker/<image>/Dockerfile
#   (Phase 12 gate condition 11, routed to build-engineer). The record lists both facts.
#
# Exit status: 0 packaged (image may be UNVERIFIED, see the record); 1 failure; 2 usage error;
#   3 --require-image and no Docker daemon.
#
# Environment variables (optional, by name only):
#   SCHOLARCHAIN_DOCKER_INFO_TIMEOUT  seconds allowed for `docker info` (default 20)
# Requires: bash >= 4.4, git, sbt, JDK 17, sha256sum, find, sort, GNU coreutils timeout (only
#   checked when the docker CLI is present); docker only for the image build.
set -euo pipefail

if [ "${BASH_VERSINFO[0]}" -lt 4 ] || { [ "${BASH_VERSINFO[0]}" -eq 4 ] && [ "${BASH_VERSINFO[1]}" -lt 4 ]; }; then
  printf '==> FAIL bash >= 4.4 is required (this is %s)\n' "$BASH_VERSION" >&2
  exit 2
fi

REPO_ROOT="$(git rev-parse --show-toplevel)"
cd "$REPO_ROOT"
REPO_ROOT_P="$(pwd -P)"
REPO_ROOT_M="$REPO_ROOT_P"
if command -v cygpath >/dev/null 2>&1; then REPO_ROOT_M="$(cygpath -m "$REPO_ROOT_P")"; fi

usage() { sed -n '2,/^set -euo pipefail/p' "$0" | tr -d '\r' | sed -e '$d' -e 's/^# \{0,1\}//'; }
step() { printf '==> STEP %s\n' "$*"; }
info() { printf '    %s\n' "$*"; }
check() { printf '==> CHECK %s %s %s\n' "$1" "$2" "${3:-}"; }
die() {
  printf '==> FAIL %s\n' "$*" >&2
  exit 1
}
usage_die() {
  printf '==> FAIL %s (see --help)\n' "$*" >&2
  exit 2
}
trap 'rc=$?; [ "${BASH_SUBSHELL:-0}" -eq 0 ] && printf "==> FAIL %s line %s: exit status %s from: %s\n" "${0##*/}" "$LINENO" "$rc" "$BASH_COMMAND" >&2' ERR
set -o errtrace

ALLOW_DIRTY=false
SKIP_IMAGE=false
REQUIRE_IMAGE=false
DRY_RUN=false
OUT_PARENT="target/package"
while [ $# -gt 0 ]; do
  case "$1" in
    --allow-dirty) ALLOW_DIRTY=true ;;
    --skip-image) SKIP_IMAGE=true ;;
    --require-image) REQUIRE_IMAGE=true ;;
    --dry-run) DRY_RUN=true ;;
    --out)
      [ $# -ge 2 ] && [ -n "${2:-}" ] && [[ "$2" != --* ]] || usage_die "--out needs a directory"
      OUT_PARENT="$2"
      shift
      ;;
    -h | --help)
      usage
      exit 0
      ;;
    *) usage_die "unknown argument: $1" ;;
  esac
  shift
done
! { $SKIP_IMAGE && $REQUIRE_IMAGE; } || usage_die "--skip-image and --require-image exclude each other"

# resolve_out_dir <path> <flag>: absolute physical path of an output directory (it may not exist
# yet). Refuses backslashes, .., paths inside .claude/, docs/, modules/, .git/, datasets/ or a
# .terraform/ directory (compared case-insensitively in canonical C:/ form), the repository root, and
# any other in-repository path that git does not ignore.
resolve_out_dir() {
  local p="$1" flag="$2" base rest="" abs absm absc rootc rel
  case "$p" in *\\*) usage_die "$flag must use forward slashes, not backslashes" ;; esac
  case "/$p/" in */../*) usage_die "$flag must not contain '..'" ;; esac
  case "$p" in /* | [A-Za-z]:/*) ;; *) p="$REPO_ROOT_P/$p" ;; esac
  p="${p%/}"
  base="$p"
  while [ ! -d "$base" ]; do
    rest="/$(basename "$base")$rest"
    base="$(dirname "$base")"
  done
  abs="$(cd "$base" && pwd -P)" || usage_die "$flag: cannot resolve the directory $base"
  [ -n "$abs" ] || usage_die "$flag: cannot resolve the directory $base"
  abs="$abs$rest"
  # MSYS keeps the case the caller typed (cd /c/USERS/... && pwd -P prints /c/USERS/...), and
  # Windows paths are case-insensitive, so the comparison uses canonical lower-cased C:/ form.
  absm="$abs"
  if command -v cygpath >/dev/null 2>&1; then absm="$(cygpath -m "$abs")"; fi
  absc="${absm,,}"
  rootc="$REPO_ROOT_M"
  rootc="${rootc,,}"
  case "$absc/" in
    "$rootc"/*)
      rel="${absm:${#rootc}}"
      rel="${rel#/}"
      [ -n "$rel" ] || usage_die "$flag must not be the repository root"
      case "${rel,,}/" in
        .claude/* | docs/* | modules/* | .git/* | datasets/* | .terraform/* | */.terraform/*)
          usage_die "$flag must not be inside .claude/, docs/, modules/, .git/, datasets/ or a .terraform/ directory ($rel)"
          ;;
      esac
      git check-ignore -q --no-index -- "$rel/" || usage_die "$flag $rel is inside the repository but not ignored by git"
      ;;
  esac
  printf '%s' "$abs"
}
OUT_PARENT="$(resolve_out_dir "$OUT_PARENT" --out)" || exit 2

DOCKER_TIMEOUT="${SCHOLARCHAIN_DOCKER_INFO_TIMEOUT:-20}"
[[ "$DOCKER_TIMEOUT" =~ ^[0-9]+$ ]] || usage_die "SCHOLARCHAIN_DOCKER_INFO_TIMEOUT must be a whole number of seconds"

for c in git sbt sha256sum find sort; do
  command -v "$c" >/dev/null 2>&1 || die "required command not found on PATH: $c"
done

# JSON string: escapes backslash, quote and every control character.
json_str() {
  local s="$1" out="" c i
  s="${s//\\/\\\\}"
  s="${s//\"/\\\"}"
  if [[ "$s" == *[[:cntrl:]]* ]]; then
    for ((i = 0; i < ${#s}; i++)); do
      c="${s:i:1}"
      case "$c" in [[:cntrl:]]) printf -v c '\\u%04x' "'$c" ;; esac
      out+="$c"
    done
    s="$out"
  fi
  printf '"%s"' "$s"
}

# --- preflight ----------------------------------------------------------------------------------
step "preflight"
SHA="$(git rev-parse --verify 'HEAD^{commit}')"
[[ "$SHA" =~ ^[0-9a-f]{40}$ ]] || die "HEAD is not a 40-character commit SHA: $SHA"
DIRTY_LIST="$(git status --porcelain --untracked-files=normal)"
if [ -n "$DIRTY_LIST" ]; then
  if $ALLOW_DIRTY; then
    TAG="$SHA-dirty"
    DEPLOYABLE=false
    info "working tree has uncommitted changes (--allow-dirty): tag $TAG, deployable=false"
  else
    printf '%s\n' "$DIRTY_LIST" >&2
    die "working tree is not clean (listed above); commit first, or pass --allow-dirty for a non-deployable local package"
  fi
else
  TAG="$SHA"
  DEPLOYABLE=true
fi
STAMP="$(date -u +%Y%m%dT%H%M%SZ)"
RECORD_DIR="$OUT_PARENT/$TAG-$STAMP"
STAGE_DIR="modules/services/target/docker/stage"
IMAGE_NAME="scholarchain-services"
info "commit $SHA"
info "tag $TAG"
info "record directory $RECORD_DIR"

# Docker is detected before the (long) sbt build, so --require-image fails fast.
DOCKER_OK=false
if $SKIP_IMAGE; then
  DOCKER_NOTE="skipped by --skip-image"
elif ! command -v docker >/dev/null 2>&1; then
  DOCKER_NOTE="docker CLI not found on PATH; docker build not run"
elif [[ "$(timeout --version 2>/dev/null)" != *"GNU coreutils"* ]]; then
  die "timeout on PATH is not GNU coreutils timeout (Windows timeout.exe first on PATH?); needed to bound docker info"
elif ! timeout "$DOCKER_TIMEOUT" docker info >/dev/null 2>&1; then
  DOCKER_NOTE="no Docker daemon answered docker info within ${DOCKER_TIMEOUT}s; docker build not run"
else
  DOCKER_OK=true
  DOCKER_NOTE="Docker daemon available"
fi
info "docker: $DOCKER_NOTE"
if ! $DOCKER_OK && $REQUIRE_IMAGE; then
  printf '==> FAIL --require-image: %s\n' "$DOCKER_NOTE" >&2
  exit 3
fi

if $DRY_RUN; then
  step "dry-run (nothing is built or written)"
  info "would run: sbt -batch -no-colors packageJobs services/Docker/stage"
  info "would copy and checksum: scholarchain-hadoop-job.jar, scholarchain-spark-job.jar -> $RECORD_DIR/jobs/"
  info "would checksum the image context: $STAGE_DIR"
  if $SKIP_IMAGE; then
    info "would skip the image build (--skip-image)"
  else
    info "would run, only if a Docker daemon answers: docker build -t $IMAGE_NAME:$TAG --label org.opencontainers.image.revision=$SHA $STAGE_DIR"
  fi
  info "would write: $RECORD_DIR/package-record.json, $RECORD_DIR/SHA256SUMS, $OUT_PARENT/LATEST"
  printf '==> RESULT DRY-RUN tag %s; nothing was built\n' "$TAG"
  exit 0
fi

[ ! -e "$RECORD_DIR" ] || die "$RECORD_DIR already exists; refusing to overwrite"
mkdir -p "$RECORD_DIR/jobs"

# --- sbt build ----------------------------------------------------------------------------------
step "sbt-build (packageJobs; services/Docker/stage)"
sbt -batch -no-colors packageJobs services/Docker/stage || die "sbt packageJobs services/Docker/stage failed (output above)"
check sbt-build PASS "packageJobs services/Docker/stage"

# --- jars ---------------------------------------------------------------------------------------
step "jars"
# find_built <module dir> <jar name>: the single jar of that name under <module>/target/scala-*/
# (sbt assembly has just brought it up to date; an unchanged jar is not rewritten, so the
# modification time is not used).
find_built() {
  local found
  found="$(find "$1/target" -mindepth 2 -maxdepth 2 -type f -path "$1/target/scala-*/$2" -print 2>/dev/null | sort)"
  [ -n "$found" ] || die "$2 not found under $1/target/scala-*/ after sbt assembly"
  [ "$(printf '%s\n' "$found" | wc -l | tr -d ' ')" -eq 1 ] || die "more than one $2 under $1/target/scala-*/ (stale Scala version directory?): $found"
  printf '%s' "$found"
}
JAR_JSON=""
for spec in "hadoop=modules/hadoop=scholarchain-hadoop-job.jar" "spark=modules/spark=scholarchain-spark-job.jar"; do
  IFS='=' read -r jname jmod jfile <<<"$spec"
  src="$(find_built "$jmod" "$jfile")"
  cp -- "$src" "$RECORD_DIR/jobs/$jfile"
  sum="$(sha256sum "$RECORD_DIR/jobs/$jfile" | cut -d' ' -f1)"
  bytes="$(wc -c <"$RECORD_DIR/jobs/$jfile" | tr -d ' ')"
  check "jar-$jname" PASS "$jfile sha256=$sum bytes=$bytes"
  JAR_JSON="$JAR_JSON${JAR_JSON:+,}{\"name\":$(json_str "$jname"),\"file\":$(json_str "jobs/$jfile"),\"builtFrom\":$(json_str "$src"),\"sha256\":\"$sum\",\"bytes\":$bytes}"
done

# --- image context ------------------------------------------------------------------------------
step "image-context"
[ -f "$STAGE_DIR/Dockerfile" ] || die "$STAGE_DIR/Dockerfile is missing after services/Docker/stage"
(cd "$STAGE_DIR" && find . -type f -print0 | LC_ALL=C sort -z | xargs -0 sha256sum) >"$RECORD_DIR/image-context.sha256"
CONTEXT_FILES="$(wc -l <"$RECORD_DIR/image-context.sha256" | tr -d ' ')"
CONTEXT_SHA="$(sha256sum "$RECORD_DIR/image-context.sha256" | cut -d' ' -f1)"
check image-context PASS "$STAGE_DIR files=$CONTEXT_FILES context_sha256=$CONTEXT_SHA"

# --- image --------------------------------------------------------------------------------------
step "image"
IMAGE_STATUS="UNVERIFIED"
IMAGE_NOTE="$DOCKER_NOTE"
IMAGE_ID=""
if $DOCKER_OK; then
  docker build -t "$IMAGE_NAME:$TAG" \
    --label "org.opencontainers.image.revision=$SHA" \
    --label "org.opencontainers.image.source=scholarchain" \
    "$STAGE_DIR" || die "docker build failed for $IMAGE_NAME:$TAG"
  IMAGE_ID="$(docker image inspect --format '{{.Id}}' "$IMAGE_NAME:$TAG")" || die "docker image inspect failed"
  IMAGE_STATUS="BUILT"
  IMAGE_NOTE="local build; registry digest is recorded by deploy.sh build-push"
  check image PASS "$IMAGE_NAME:$TAG id=$IMAGE_ID"
else
  check image SKIP "UNVERIFIED: $IMAGE_NOTE"
fi

# --- record -------------------------------------------------------------------------------------
step "record"
JAVA_VERSION="$(java -version 2>&1 | head -n 1 || true)"
cat >"$RECORD_DIR/package-record.json" <<EOF
{
  "recordType": "scholarchain-package",
  "commit": "$SHA",
  "tag": $(json_str "$TAG"),
  "deployable": $DEPLOYABLE,
  "builtAtUtc": "$STAMP",
  "javaVersion": $(json_str "$JAVA_VERSION"),
  "sbtCommand": "sbt -batch -no-colors packageJobs services/Docker/stage",
  "jobJars": [$JAR_JSON],
  "images": [
    {
      "name": "$IMAGE_NAME",
      "tag": $(json_str "$TAG"),
      "contextDir": "$STAGE_DIR",
      "contextFiles": $CONTEXT_FILES,
      "contextSha256": "$CONTEXT_SHA",
      "status": "$IMAGE_STATUS",
      "localImageId": $(json_str "$IMAGE_ID"),
      "note": $(json_str "$IMAGE_NOTE"),
      "ecrRepository": "UNRESOLVED: mapping of this image to the Terraform ECR repositories (query-api, loader) is Phase 12 gate condition 11 (build-engineer)"
    },
    {
      "name": "loader",
      "status": "NOT BUILT",
      "note": "no build definition exists for the loader image"
    }
  ],
  "checksumsFile": "SHA256SUMS"
}
EOF
check record PASS "$RECORD_DIR/package-record.json"
SUMS_TMP="$(mktemp)"
(cd "$RECORD_DIR" && find . -type f ! -name SHA256SUMS -print0 | LC_ALL=C sort -z | xargs -0 sha256sum) >"$SUMS_TMP"
mv -- "$SUMS_TMP" "$RECORD_DIR/SHA256SUMS"
printf '%s\n' "$RECORD_DIR" >"$OUT_PARENT/LATEST"
# (--require-image without Docker already exited with status 3 before the build.)
printf '==> RESULT packaged tag %s (jars PASS, image %s) record %s\n' "$TAG" "$IMAGE_STATUS" "$RECORD_DIR"
exit 0
