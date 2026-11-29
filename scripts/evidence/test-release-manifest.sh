#!/usr/bin/env bash
# scripts/evidence/test-release-manifest.sh: offline self-test of scripts/evidence/release-manifest.sh.
#
# It builds a throw-away git repository in a temporary directory outside this repository
# (removed on exit) and runs release-manifest.sh against it. It makes no network, AWS or
# terraform call and writes nothing inside this repository.
#
# Usage: bash scripts/evidence/test-release-manifest.sh
# Exit status: 0 when every check passes, 1 otherwise.

set -uo pipefail
export LC_ALL=C

HERE="$(cd "$(dirname -- "${BASH_SOURCE[0]}")" && pwd -P)"
SCRIPT="$HERE/release-manifest.sh"
[ -f "$SCRIPT" ] || { echo "missing $SCRIPT" >&2; exit 1; }
SELF_ROOT="$(cd "$HERE/../.." && pwd -P)"

T="$(mktemp -d "${TMPDIR:-/tmp}/test-release-manifest.XXXXXX")" || { echo "mktemp failed" >&2; exit 1; }
T="$(cd "$T" && pwd -P)"
case "$T/" in "$SELF_ROOT"/*) echo "temp dir $T is inside the repository; aborting" >&2; exit 1 ;; esac
cleanup() {
  case "$T" in
    */test-release-manifest.*) rm -rf -- "$T" ;;
  esac
}
trap cleanup EXIT

PASS=0
FAILN=0
SKIPN=0
ok() { PASS=$((PASS + 1)); printf 'PASS %s\n' "$1"; }
ko() { FAILN=$((FAILN + 1)); printf 'FAIL %s\n' "$1"; }
check() { if eval "$2"; then ok "$1"; else ko "$1"; fi; }

# Record this repository's status so we can prove the test wrote nothing in it.
SELF_STATUS_BEFORE="$(git -C "$SELF_ROOT" status --porcelain=v1 --untracked-files=all --ignored 2>/dev/null | LC_ALL=C sort)"

R="$T/repo"
mkdir -p "$R"
g() { git -C "$R" -c user.name=selftest -c user.email=selftest@example.invalid -c core.autocrlf=false -c commit.gpgsign=false "$@"; }
g init -q
g config core.autocrlf false

mk() { mkdir -p "$(dirname -- "$R/$1")"; printf '%s\n' "$2" >"$R/$1"; }
# selected
mk README.md "readme"
mk docs/a.md "doc a"
mk "docs/with space.md" "spaced"
mk docs/agents.md "matrix"
mk docs/agent-runs/p1/human-gate.md "gate"
mk docs/agent-runs/p1/commit.txt "abc"
mk scripts/b.sh "echo b"
mk scripts/Zed.sh "echo Z"
mk scripts/_u.sh "echo u"
mk experiments/e.txt "e"
mk load-tests/l.txt "l"
mk infra/terraform/main.tf "terraform {}"
mk infra/terraform/environments/dev.tfvars.example "x = 1"
mk infra/terraform/.terraform.lock.hcl "lock"
mk build.sbt "lazy val x = 1"
mk project/Dependencies.scala "object D"
mk project/build.properties "sbt.version=1.0.0"
mk packaging/Dockerfile "FROM scratch"
mk project/plugins.sbt "addSbtPlugin"
mk .scalafmt.conf "version = 3"
mk .gitattributes "*.bin binary"
mk .dockerignore "target"
mk compose.yaml "services: {}"
mk docker-compose.yml "services: {}"
mk .github/workflows/ci.yml "on: push"
# not selected
mk sub/compose.yaml "services: {}"
mk .github/CODEOWNERS "* @nobody"
mk docs/agent-runs/p1/report.md "report"
mk docs/agent-runs/p1/logs/run.txt "log"
mk infra/terraform/environments/dev.tfvars "x = 2"
mk infra/terraform/notes.md "notes"
mk project/sub/X.scala "object X"
mk modules/core/A.scala "object A"
mk other.txt "other"
mk .gitignore "ignored/"
g add -A
g commit -q -m fixture

EXPECTED="$(printf '%s\n' README.md build.sbt docs/a.md docs/agent-runs/p1/commit.txt \
  docs/agent-runs/p1/human-gate.md docs/agents.md "docs/with space.md" experiments/e.txt \
  infra/terraform/.terraform.lock.hcl infra/terraform/environments/dev.tfvars.example \
  infra/terraform/main.tf load-tests/l.txt packaging/Dockerfile project/Dependencies.scala \
  project/build.properties scripts/Zed.sh scripts/_u.sh scripts/b.sh \
  project/plugins.sbt .scalafmt.conf .gitattributes .dockerignore compose.yaml docker-compose.yml \
  .github/workflows/ci.yml | LC_ALL=C sort)"

run() { (cd "$R" && bash "$SCRIPT" "$@"); }
paths_of() { grep -v '^#' "$1" | cut -c67-; }

run >"$T/o1" 2>"$T/e1"; rc1=$?
run >"$T/o2" 2>"$T/e2"; rc2=$?
check "exit 0 on a fixture repo" '[ "$rc1" -eq 0 ] && [ "$rc2" -eq 0 ]'
check "two runs are byte-identical" 'cmp -s "$T/o1" "$T/o2"'
check "selection matches the rule exactly" '[ "$(paths_of "$T/o1")" = "$EXPECTED" ]'
check "body is sorted by path with LC_ALL=C" '[ "$(paths_of "$T/o1")" = "$(paths_of "$T/o1" | LC_ALL=C sort)" ]'
check "line format is <sha256><2 spaces><path>" '! grep -v "^#" "$T/o1" | grep -Evq "^[0-9a-f]{64}  [^ ].*$"'
HEADC="$(g rev-parse HEAD)"
check "header names the commit" 'grep -qx "# commit: $HEADC" "$T/o1"'
check "header carries the DRAFT marker" 'head -n1 "$T/o1" | grep -qF "DRAFT release manifest; not a release record (release records are deploy-engineer'"'"'s, reports/releases/**)"'
check "header states the file count" 'grep -qx "# files: $(printf "%s\n" "$EXPECTED" | wc -l | tr -d " ")" "$T/o1"'
want="$(printf 'readme\n' | sha256sum | cut -d' ' -f1)"
check "hash equals sha256 of the committed bytes" 'grep -qx "$want  README.md" "$T/o1"'

# Working-tree and index changes must not change the output.
printf 'changed in working tree\n' >"$R/README.md"
printf 'changed\n' >>"$R/scripts/b.sh"
g add scripts/b.sh
rm -f -- "$R/docs/a.md"
run >"$T/o3" 2>/dev/null
check "modified, staged and deleted working-tree files do not change the output" 'cmp -s "$T/o1" "$T/o3"'
# Untracked files are not listed.
mk scripts/new-untracked.sh "echo new"
mk docs/untracked.md "u"
run >"$T/o4" 2>/dev/null
check "untracked files are not listed" 'cmp -s "$T/o1" "$T/o4" && ! grep -q "untracked" "$T/o4"'

# Refusal outside a git work tree.
mkdir -p "$T/plain"
(cd "$T/plain" && GIT_CEILING_DIRECTORIES="$T" bash "$SCRIPT") >"$T/o5" 2>"$T/e5"; rc=$?
check "refuses outside a git work tree (non-zero, no output)" '[ "$rc" -ne 0 ] && [ ! -s "$T/o5" ]'
# Refusal inside .git (not a work tree).
(cd "$R/.git" && bash "$SCRIPT") >/dev/null 2>&1; rc=$?
check "refuses inside .git (not a work tree)" '[ "$rc" -ne 0 ]'

# --out refusals.
printf 'keep me\n' >"$T/existing.txt"
run --out "$T/existing.txt" >/dev/null 2>&1; rc=$?
check "--out refuses an existing file and leaves it unchanged" '[ "$rc" -ne 0 ] && [ "$(cat "$T/existing.txt")" = "keep me" ]'
run --out "$R/scripts/b.sh" >/dev/null 2>&1; rc=$?
check "--out refuses an existing tracked path" '[ "$rc" -ne 0 ] && grep -q "^echo b" "$R/scripts/b.sh"'
run --out "$R/docs/a.md" >/dev/null 2>&1; rc=$?
check "--out refuses a tracked path missing from the working tree" '[ "$rc" -ne 0 ] && [ ! -e "$R/docs/a.md" ]'
run --out "$R/fresh.txt" >/dev/null 2>&1; rc=$?
check "--out refuses a new path inside the repo that git does not ignore" '[ "$rc" -ne 0 ] && [ ! -e "$R/fresh.txt" ]'
run --out "$T/nodir/x.txt" >/dev/null 2>&1; rc=$?
check "--out refuses a missing parent directory" '[ "$rc" -ne 0 ] && [ ! -e "$T/nodir" ]'
run --bogus >/dev/null 2>&1; rc=$?
check "unknown argument is refused" '[ "$rc" -eq 2 ]'
run --out "$R/.git/m.txt" >/dev/null 2>"$T/e-git"; rc=$?
check "--out inside .git/ is refused" '[ "$rc" -eq 2 ] && [ ! -e "$R/.git/m.txt" ] && grep -q "inside .git/" "$T/e-git"'
run --out "$T/tab"$'\t'"x.txt" >/dev/null 2>"$T/e-tab"; rc=$?
check "--out with a tab is refused" '[ "$rc" -eq 2 ] && grep -q "tab or a newline" "$T/e-tab"'
run --out "$T/nl"$'\n'"x.txt" >/dev/null 2>"$T/e-nl"; rc=$?
check "--out with a newline is refused" '[ "$rc" -eq 2 ] && grep -q "tab or a newline" "$T/e-nl"'
# A dangling symlink as --out: refused, and its target is not created. Needs real symlinks
# (on Windows: MSYS=winsymlinks:nativestrict and symlink rights); otherwise reported as SKIP.
MSYS=winsymlinks:nativestrict ln -s "$T/dangle-target.txt" "$T/dangle" 2>/dev/null || true
if [ -L "$T/dangle" ]; then
  run --out "$T/dangle" >/dev/null 2>&1; rc=$?
  check "--out on a dangling symlink is refused and its target not created" '[ "$rc" -eq 2 ] && [ ! -e "$T/dangle-target.txt" ]'
else
  printf 'SKIP --out on a dangling symlink (this system cannot create a symlink)\n'
  SKIPN=$((SKIPN + 1))
fi

# --out accepted outside the repo and on an ignored path; content equals stdout.
run --out "$T/manifest.txt" >"$T/o6" 2>/dev/null; rc=$?
check "--out outside the repo writes the same bytes as stdout, nothing on stdout" '[ "$rc" -eq 0 ] && cmp -s "$T/o1" "$T/manifest.txt" && [ ! -s "$T/o6" ]'
run --out "$T/manifest.txt" >/dev/null 2>&1; rc=$?
check "--out second run to the same file is refused" '[ "$rc" -ne 0 ] && cmp -s "$T/o1" "$T/manifest.txt"'
mkdir -p "$R/ignored"
run --out "$R/ignored/m.txt" >/dev/null 2>&1; rc=$?
check "--out on a git-ignored path inside the repo is accepted" '[ "$rc" -eq 0 ] && cmp -s "$T/o1" "$R/ignored/m.txt"'

# A new commit changes the commit line (output tracks the commit, not the clock).
g commit -q -m second
run >"$T/o7" 2>/dev/null
check "a new commit is reflected in the header" 'grep -qx "# commit: $(g rev-parse HEAD)" "$T/o7"'

# TMPDIR inside the repository: the temporary files go to /tmp instead; same output.
mkdir -p "$R/ignored/tmp"
(cd "$R" && TMPDIR="$R/ignored/tmp" bash "$SCRIPT") >"$T/o8" 2>"$T/e8"; rc=$?
check "TMPDIR inside the repository is not used for temporary files" '[ "$rc" -eq 0 ] && cmp -s "$T/o7" "$T/o8" && [ -z "$(ls -A "$R/ignored/tmp")" ] && grep -q "inside the repository; using /tmp" "$T/e8"'

# A selected path with a tab (committed through the index; no such file in the work tree).
R2="$T/repo-tab"
mkdir -p "$R2"
g2() { git -C "$R2" -c core.protectNTFS=false -c user.name=selftest -c user.email=selftest@example.invalid -c core.autocrlf=false -c commit.gpgsign=false "$@"; }
g2 init -q
oid="$(printf 'x\n' | g2 hash-object -w --stdin)"
if g2 update-index --add --cacheinfo "100644,$oid,scripts/a"$'\t'"b.sh" 2>/dev/null && g2 commit -q -m tab 2>/dev/null; then
  (cd "$R2" && bash "$SCRIPT") >"$T/o9" 2>"$T/e9"; rc=$?
  check "a selected path with a tab fails the run (exit 1, no manifest)" '[ "$rc" -eq 1 ] && [ ! -s "$T/o9" ] && grep -q "tab or a newline" "$T/e9"'
else
  printf 'SKIP a selected path with a tab (git here refuses such a path)\n'
  SKIPN=$((SKIPN + 1))
fi

SELF_STATUS_AFTER="$(git -C "$SELF_ROOT" status --porcelain=v1 --untracked-files=all --ignored 2>/dev/null | LC_ALL=C sort)"
# Other agents or the human may edit the repository while this test runs, so the check is on
# the names this test creates: none of them may appear among the changed status entries. Any
# other difference is printed as INFO and is not attributed to this test.
NEW_ENTRIES="$(diff <(printf '%s\n' "$SELF_STATUS_BEFORE") <(printf '%s\n' "$SELF_STATUS_AFTER") | grep '^[<>]' || true)"
# Everything this test creates (the fixture repository, its files such as manifest.txt,
# fresh.txt or m.txt, and every --out target) lives under its own mktemp directory $T, and
# release-manifest.sh writes its temporary files under its own mktemp directory. So an entry is
# attributed to this test only when one of its path components is such a temporary directory
# (compared per component with the mktemp template glob). A file name like manifest.txt is
# never matched by its base name alone, so an unrelated repository file with the same name
# (for example load-tests/experiment-d/manifest.txt) is not reported. No regular expression is
# built.
CREATED_DIR_GLOBS=("test-release-manifest.??????" "release-manifest.??????")
created_by_this_test() { # created_by_this_test <one "< XY path" / "> XY path" diff line>
  local p="${1:5}" comp g comps
  p="${p##* -> }"     # a rename "old -> new": the new path
  p="${p#\"}"
  p="${p%\"}"         # git quotes unusual paths
  p="${p%/}"          # an untracked or ignored directory ends in /
  IFS=/ read -r -a comps <<<"$p"
  for comp in "${comps[@]}"; do
    for g in "${CREATED_DIR_GLOBS[@]}"; do
      # shellcheck disable=SC2053 # $g is a glob on purpose
      [[ "$comp" == $g ]] && return 0
    done
  done
  return 1
}
# The attribution rule itself, on synthetic status lines.
check "leak rule: a same-named file outside the temp dirs is not attributed" \
  '! created_by_this_test "> M  load-tests/experiment-d/manifest.txt" && ! created_by_this_test "> ?? m.txt"'
check "leak rule: a file inside this test's temp dir is attributed" \
  'created_by_this_test "> ?? tmp/test-release-manifest.AbC123/manifest.txt" && created_by_this_test "> !! x/release-manifest.Zz9_aB/"'
LEAKED=""
while IFS= read -r entry; do
  [ -n "$entry" ] || continue
  created_by_this_test "$entry" && LEAKED="$LEAKED${entry:5}; "
done <<<"$NEW_ENTRIES"
check "nothing this test creates appears in this repository" '[ -z "$LEAKED" ]'
[ -z "$LEAKED" ] || printf '      created inside the repository: %s\n' "$LEAKED"
if [ -n "$NEW_ENTRIES" ]; then
  echo "INFO: status of this repository changed during the test (concurrent activity, not created by this test):"
  printf '%s\n' "$NEW_ENTRIES" | head -n 20
fi

printf 'RESULT: %d passed, %d failed, %d skipped\n' "$PASS" "$FAILN" "$SKIPN"
[ "$FAILN" -eq 0 ]
