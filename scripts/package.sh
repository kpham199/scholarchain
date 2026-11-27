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
#                 <project>/Docker/stage for every image in packaging/images.tsv
#                 (sbt-native-packager writes each image context with its generated Dockerfile
#                 to the row's context_dir; no daemon needed)
#   jars          the two assembly jars under modules/{hadoop,spark}/target/scala-*/, copied to
#                 <record dir>/jobs/ with SHA-256 and size
#   image-context SHA-256 of every staged file of every image (image-context.sha256, paths
#                 prefixed <image>/), and one context digest per image over its sorted list
#   dockerfile    the generated Dockerfiles carry the agreed contract: non-root USER 1001:0,
#                 the row's ENTRYPOINT and CMD [], EXPOSE 8080 and the bash /dev/tcp build
#                 check for query-api, no EXPOSE for loader
#   loader-args   runs the staged loader start script (merged bin/ and conf/ exactly as the
#                 image lays them out) under a stand-in `java` that prints its argv, with the
#                 ENTRYPOINT's "--" and awkward arguments, and requires LoaderMain to receive
#                 every argument verbatim after the conf/application.ini JVM options
#   image         docker build -t <image>:<tag> <context dir> per image ONLY when a Docker
#                 daemon answers `docker info`; otherwise SKIP and the images are recorded as
#                 UNVERIFIED (nothing is installed). The local image ID is recorded; the
#                 registry digest exists only after deploy.sh build-push.
#   record        <record dir>/package-record.json and <record dir>/SHA256SUMS
#
# Output: <out>/<tag>-<utc>/ (a new directory per run, never overwritten) and <out>/LATEST,
#   a one-line pointer to the newest record directory.
#
# Images: one per Terraform ECR repository, listed in packaging/images.tsv: query-api (sbt
#   project services, ServiceMain, port 8080) and loader (sbt project storage, LoaderMain).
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
# Temporary loader-args sandbox: removed on every exit (die, error, signal), not only on success.
SANDBOX_DIR=""
cleanup_sandbox() { [ -z "$SANDBOX_DIR" ] || rm -rf -- "$SANDBOX_DIR"; }
trap cleanup_sandbox EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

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
# Image layout: packaging/images.tsv (image, sbt project, context dir, entrypoint).
IMAGES_TSV="packaging/images.tsv"
[ -f "$IMAGES_TSV" ] || die "$IMAGES_TSV is missing"
IMG_NAMES=()
IMG_PROJECTS=()
IMG_CONTEXTS=()
IMG_ENTRYPOINTS=()
while IFS=$'\t' read -r iname iproj ictx ientry rest || [ -n "$iname" ]; do
  iname="${iname%$'\r'}"
  case "$iname" in '' | '#'*) continue ;; esac
  ientry="${ientry%$'\r'}"
  [ -n "$iproj" ] && [ -n "$ictx" ] && [ -n "$ientry" ] && [ -z "${rest:-}" ] ||
    die "$IMAGES_TSV: malformed row for image '$iname' (need image, sbt_project, context_dir, entrypoint)"
  [[ "$iname" =~ ^[a-z0-9][a-z0-9-]*$ ]] || die "$IMAGES_TSV: bad image name '$iname'"
  [[ "$iproj" =~ ^[A-Za-z][A-Za-z0-9]*$ ]] || die "$IMAGES_TSV: bad sbt project '$iproj'"
  case "/$ictx/" in */../* | //*) die "$IMAGES_TSV: bad context_dir '$ictx'" ;; esac
  IMG_NAMES+=("$iname")
  IMG_PROJECTS+=("$iproj")
  IMG_CONTEXTS+=("$ictx")
  IMG_ENTRYPOINTS+=("$ientry")
done <"$IMAGES_TSV"
[ "${#IMG_NAMES[@]}" -gt 0 ] || die "$IMAGES_TSV lists no image"
SBT_TASKS="packageJobs"
for p in "${IMG_PROJECTS[@]}"; do SBT_TASKS="$SBT_TASKS $p/Docker/stage"; done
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
  info "would run: sbt -batch -no-colors $SBT_TASKS"
  info "would copy and checksum: scholarchain-hadoop-job.jar, scholarchain-spark-job.jar -> $RECORD_DIR/jobs/"
  for i in "${!IMG_NAMES[@]}"; do
    info "would checksum and check the image context of ${IMG_NAMES[$i]}: ${IMG_CONTEXTS[$i]}"
  done
  info "would run the loader start script under a stand-in java to check argument pass-through"
  for i in "${!IMG_NAMES[@]}"; do
    if $SKIP_IMAGE; then
      info "would skip the image build of ${IMG_NAMES[$i]} (--skip-image)"
    else
      info "would run, only if a Docker daemon answers: docker build -t ${IMG_NAMES[$i]}:$TAG --label org.opencontainers.image.revision=$SHA ${IMG_CONTEXTS[$i]}"
    fi
  done
  info "would write: $RECORD_DIR/package-record.json, $RECORD_DIR/SHA256SUMS, $OUT_PARENT/LATEST"
  printf '==> RESULT DRY-RUN tag %s; nothing was built\n' "$TAG"
  exit 0
fi

[ ! -e "$RECORD_DIR" ] || die "$RECORD_DIR already exists; refusing to overwrite"
mkdir -p "$RECORD_DIR/jobs"

# --- sbt build ----------------------------------------------------------------------------------
step "sbt-build ($SBT_TASKS)"
# Word splitting of SBT_TASKS is intended: each task is one sbt command-line argument.
# shellcheck disable=SC2086
sbt -batch -no-colors $SBT_TASKS || die "sbt $SBT_TASKS failed (output above)"
check sbt-build PASS "$SBT_TASKS"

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
: >"$RECORD_DIR/image-context.sha256"
CONTEXT_FILES=()
CONTEXT_SHAS=()
for i in "${!IMG_NAMES[@]}"; do
  ctx="${IMG_CONTEXTS[$i]}"
  [ -f "$ctx/Dockerfile" ] || die "$ctx/Dockerfile is missing after ${IMG_PROJECTS[$i]}/Docker/stage"
  list="$( (cd "$ctx" && find . -type f -print0 | LC_ALL=C sort -z | xargs -0 sha256sum) | sed "s#  \./#  ${IMG_NAMES[$i]}/#")"
  printf '%s\n' "$list" >>"$RECORD_DIR/image-context.sha256"
  CONTEXT_FILES+=("$(printf '%s\n' "$list" | wc -l | tr -d ' ')")
  CONTEXT_SHAS+=("$(printf '%s\n' "$list" | sha256sum | cut -d' ' -f1)")
  check "image-context-${IMG_NAMES[$i]}" PASS "$ctx files=${CONTEXT_FILES[$i]} context_sha256=${CONTEXT_SHAS[$i]}"
done

# --- dockerfile contract ------------------------------------------------------------------------
step "dockerfile"
# json_words <words...>: the exec-form JSON array sbt-native-packager writes (["a", "b"]).
json_words() {
  local out="" w
  for w in "$@"; do out="$out${out:+, }\"$w\""; done
  printf '[%s]' "$out"
}
for i in "${!IMG_NAMES[@]}"; do
  name="${IMG_NAMES[$i]}"
  df="${IMG_CONTEXTS[$i]}/Dockerfile"
  read -ra ep <<<"${IMG_ENTRYPOINTS[$i]}"
  want_ep="ENTRYPOINT $(json_words "${ep[@]}")"
  tail2="$(grep -v '^[[:space:]]*$' "$df" | tr -d '\r' | tail -n 2)"
  [ "$tail2" = "$want_ep"$'\n'"CMD []" ] || die "$df must end with '$want_ep' and 'CMD []'; found: $tail2"
  last_user="$(tr -d '\r' <"$df" | grep '^USER ' | tail -n 1)"
  [ "$last_user" = "USER 1001:0" ] || die "$df: the final USER must be 1001:0 (non-root); found '$last_user'"
  case "$name" in
    query-api)
      grep -qx 'EXPOSE 8080' <(tr -d '\r' <"$df") || die "$df: EXPOSE 8080 missing"
      grep -q 'bash-dev-tcp-check' "$df" || die "$df: the bash /dev/tcp build check is missing"
      ;;
    *) ! grep -q '^EXPOSE' "$df" || die "$df: $name must not expose a port" ;;
  esac
  check "dockerfile-$name" PASS "$want_ep; CMD []; $last_user"
done

# --- loader argument pass-through ---------------------------------------------------------------
step "loader-args"
# The staged context splits /opt/docker over layer directories (<n>/opt/docker/{bin,conf,lib});
# the image merges them. Merge bin/ and conf/ the same way (lib/ is not needed: the stand-in
# java never loads a class), then run the ENTRYPOINT exactly as written in images.tsv.
LOADER_JVM_OPTS=""
for i in "${!IMG_NAMES[@]}"; do
  [ "${IMG_NAMES[$i]}" = "loader" ] || continue
  read -ra ep <<<"${IMG_ENTRYPOINTS[$i]}"
  sandbox="$(mktemp -d)" || die "loader-args: mktemp -d failed"
  SANDBOX_DIR="$sandbox"
  mkdir -p "$sandbox/opt/docker/lib" "$sandbox/fakejava/bin"
  while IFS= read -r layer; do
    for sub in bin conf; do
      [ -d "$layer/$sub" ] && cp -R -- "$layer/$sub" "$sandbox/opt/docker/"
    done
  done < <(find "${IMG_CONTEXTS[$i]}" -mindepth 3 -maxdepth 3 -type d -path '*/opt/docker' | LC_ALL=C sort)
  [ -f "$sandbox${ep[0]}" ] || die "loader-args: ${ep[0]} not found in the staged context"
  [ -f "$sandbox/opt/docker/conf/application.ini" ] || die "loader-args: conf/application.ini not found in the staged context"
  # Stand-in java: answers -version, otherwise prints its argv one per line.
  printf '%s\n' '#!/usr/bin/env bash' \
    'if [ "${1:-}" = "-version" ]; then echo "openjdk version \"17.0.0\"" >&2; exit 0; fi' \
    'for a in "$@"; do printf "%s\n" "$a"; done' >"$sandbox/fakejava/bin/java"
  chmod +x "$sandbox/fakejava/bin/java"
  hex="0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
  args=(--graph-run "run-$hex" --stages neptune,s3vectors -h -d -Dx=y -main Other -J-Xmx1g -- "a b" '')
  # Expected argv: application.ini options (-J stripped), -cp <classpath>, LoaderMain, then the
  # container arguments unchanged.
  mapfile -t ini < <(sed -e $'s/\r$//' -e '/^#/d' -e '/^[[:space:]]*$/d' "$sandbox/opt/docker/conf/application.ini")
  want=()
  for o in "${ini[@]}"; do
    case "$o" in -J*) want+=("${o:2}") ;; *) want+=("$o") ;; esac
  done
  LOADER_JVM_OPTS="${want[*]}"
  mapfile -t got < <(env -u JAVA_OPTS JAVA_HOME="$sandbox/fakejava" bash "$sandbox${ep[0]}" "${ep[@]:1}" "${args[@]}")
  n="${#want[@]}"
  [ "${#got[@]}" -eq $((n + 3 + ${#args[@]})) ] || die "loader-args: argv has ${#got[@]} entries, expected $((n + 3 + ${#args[@]})): ${got[*]}"
  [ "${got[*]:0:n}" = "${want[*]}" ] || die "loader-args: JVM options '${got[*]:0:n}' != application.ini '${want[*]}'"
  [ "${got[n]}" = "-cp" ] || die "loader-args: expected -cp after the JVM options, got '${got[n]}'"
  [ "${got[n + 2]}" = "scholarchain.storage.LoaderMain" ] || die "loader-args: main class is '${got[n + 2]}'"
  for j in "${!args[@]}"; do
    [ "${got[n + 3 + j]}" = "${args[$j]}" ] || die "loader-args: argument $j is '${got[n + 3 + j]}', expected '${args[$j]}'"
  done
  rm -rf -- "$sandbox"
  SANDBOX_DIR=""
  check loader-args PASS "LoaderMain received all ${#args[@]} arguments verbatim (incl. -h -d -D -main -J -- 'a b' ''); JVM options: $LOADER_JVM_OPTS"
done
[ -n "$LOADER_JVM_OPTS" ] || die "loader-args: no loader row in $IMAGES_TSV"

# --- image --------------------------------------------------------------------------------------
step "image"
IMAGE_STATUS="UNVERIFIED"
IMAGE_NOTE="$DOCKER_NOTE"
IMAGE_IDS=()
for i in "${!IMG_NAMES[@]}"; do
  name="${IMG_NAMES[$i]}"
  if $DOCKER_OK; then
    docker build -t "$name:$TAG" \
      --label "org.opencontainers.image.revision=$SHA" \
      --label "org.opencontainers.image.source=scholarchain" \
      "${IMG_CONTEXTS[$i]}" || die "docker build failed for $name:$TAG"
    iid="$(docker image inspect --format '{{.Id}}' "$name:$TAG")" || die "docker image inspect failed for $name:$TAG"
    IMAGE_IDS+=("$iid")
    check "image-$name" PASS "$name:$TAG id=${IMAGE_IDS[$i]}"
  else
    IMAGE_IDS+=("")
    check "image-$name" SKIP "UNVERIFIED: $IMAGE_NOTE"
  fi
done
if $DOCKER_OK; then
  IMAGE_STATUS="BUILT"
  IMAGE_NOTE="local build; registry digest is recorded by deploy.sh build-push"
fi
IMAGES_JSON=""
for i in "${!IMG_NAMES[@]}"; do
  IMAGES_JSON="$IMAGES_JSON${IMAGES_JSON:+,}
    {
      \"name\": $(json_str "${IMG_NAMES[$i]}"),
      \"ecrRepositoryKey\": $(json_str "${IMG_NAMES[$i]}"),
      \"tag\": $(json_str "$TAG"),
      \"sbtProject\": $(json_str "${IMG_PROJECTS[$i]}"),
      \"contextDir\": $(json_str "${IMG_CONTEXTS[$i]}"),
      \"entrypoint\": $(json_str "${IMG_ENTRYPOINTS[$i]}"),
      \"contextFiles\": ${CONTEXT_FILES[$i]},
      \"contextSha256\": \"${CONTEXT_SHAS[$i]}\",
      \"status\": \"$IMAGE_STATUS\",
      \"localImageId\": $(json_str "${IMAGE_IDS[$i]}"),
      \"note\": $(json_str "$IMAGE_NOTE")
    }"
done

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
  "sbtCommand": $(json_str "sbt -batch -no-colors $SBT_TASKS"),
  "jobJars": [$JAR_JSON],
  "loaderArgPassThrough": $(json_str "PASS; JVM options: $LOADER_JVM_OPTS"),
  "images": [$IMAGES_JSON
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
