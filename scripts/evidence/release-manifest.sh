#!/usr/bin/env bash
# scripts/evidence/release-manifest.sh: print a DRAFT release manifest, the SHA-256 of every
# selected document and script as committed at HEAD.
#
# DRAFT release manifest; not a release record (release records are deploy-engineer's,
# reports/releases/**).
#
# WHO RUNS IT: anyone (agents, the human), in the `local` environment. It makes NO network call,
#   NO AWS call and NO terraform call. It only reads git objects of the current repository.
#   It never writes inside the repository except to a git-ignored --out path, and it never
#   overwrites an existing file.
#
# Usage:
#   scripts/evidence/release-manifest.sh [--out <file>]
#     (no option)   print the manifest to stdout
#     --out <file>  write the manifest to <file>. The file must not exist, its parent
#                   directory must exist, and it must be outside the repository or a path
#                   git ignores that is not tracked.
#
# Run it from inside the git work tree whose HEAD you want listed. It refuses (exit 2) outside
# a git work tree or when HEAD has no commit.
#
# SELECTION RULE (applied to the paths in the HEAD tree, `git ls-tree -r HEAD`, so only
# committed, tracked files are listed; the index and working tree are never read):
#   README.md
#   docs/**                    except docs/agent-runs/**, of which only files named
#                              human-gate.md or commit.txt are kept
#   scripts/**
#   experiments/**
#   load-tests/**
#   infra/terraform/**         only *.tf, *.tfvars.example and *.hcl
#   build.sbt
#   project/*.scala            direct children of project/ only
#   project/build.properties
#   project/plugins.sbt
#   .scalafmt.conf, .gitattributes, .dockerignore   (repository root only)
#   compose*.yml, compose*.yaml, docker-compose*.yml, docker-compose*.yaml   (root only)
#   packaging/**
#   .github/workflows/**
# (Build and deploy inputs are included: the files that decide what is built, formatted,
# packaged and run in CI.) A selected path containing a tab or a newline makes the run fail
# (exit 1); --out containing one is refused (exit 2).
# Temporary files: under $TMPDIR (default /tmp), but never inside the repository: if $TMPDIR
# resolves inside it, /tmp is used instead, and the run fails if that is inside it too.
# Only blob entries are listed (a submodule entry is skipped; a symlink is hashed as its
# committed link text). Each hash is the SHA-256 of the committed blob bytes
# (`git cat-file blob <oid>`), so the output depends only on the commit.
#
# OUTPUT: '#' header lines (marker, commit, commit date in UTC, selection rule, file count),
#   then one line per file, `<sha256>  <path>`, sorted by path with LC_ALL=C. The date is the
#   committer date of HEAD, not the wall clock, so two runs at the same commit are
#   byte-identical.
#
# Exit status: 0 success, 2 usage or refusal, 1 other failure.

set -euo pipefail
export LC_ALL=C

die() {
  printf 'release-manifest: %s\n' "$*" >&2
  exit 2
}
fail() {
  printf 'release-manifest: %s\n' "$*" >&2
  exit 1
}

OUT=""
while [ "$#" -gt 0 ]; do
  case "$1" in
    --out)
      [ "$#" -ge 2 ] || die "--out needs a file argument"
      [ -n "$2" ] || die "--out needs a non-empty file argument"
      OUT="$2"
      shift 2
      ;;
    -h | --help)
      sed -n '2,/^set -euo pipefail/p' "$0" | sed '$d'
      exit 0
      ;;
    *) die "unknown argument: $1 (usage: release-manifest.sh [--out <file>])" ;;
  esac
done

command -v git >/dev/null 2>&1 || fail "git is not on PATH"
if command -v sha256sum >/dev/null 2>&1; then
  sha256_stdin() { sha256sum | cut -d' ' -f1; }
elif command -v shasum >/dev/null 2>&1; then
  sha256_stdin() { shasum -a 256 | cut -d' ' -f1; }
else
  fail "neither sha256sum nor shasum is on PATH"
fi

[ "$(git rev-parse --is-inside-work-tree 2>/dev/null || true)" = "true" ] ||
  die "not inside a git work tree (run it from the repository to be listed)"
COMMIT="$(git rev-parse --verify --quiet 'HEAD^{commit}' 2>/dev/null)" ||
  die "HEAD has no commit"
[ -n "$COMMIT" ] || die "HEAD has no commit"
REPO_ROOT="$(cd "$(git rev-parse --show-toplevel)" && pwd -P)" || fail "cannot resolve the repository root"

to_cmp_form() {
  # Canonical form for path comparison. On Windows (MSYS/Cygwin) use C:/ form, lower-cased,
  # because Windows paths are case-insensitive.
  local p="$1"
  if command -v cygpath >/dev/null 2>&1; then
    p="$(cygpath -m "$p")"
    p="${p,,}"
  fi
  printf '%s' "$p"
}

# --out checks, all before anything is generated.
if [ -n "$OUT" ]; then
  case "$OUT" in *$'\t'* | *$'\n'*) die "--out must not contain a tab or a newline" ;; esac
  case "$OUT" in */) die "--out must name a file, not a directory: $OUT" ;; esac
  [ ! -e "$OUT" ] && [ ! -L "$OUT" ] || die "--out $OUT already exists; refusing to overwrite"
  out_dir="$(dirname -- "$OUT")"
  out_base="$(basename -- "$OUT")"
  [ -d "$out_dir" ] || die "--out: the parent directory $out_dir does not exist"
  case "$out_base" in . | ..) die "--out must name a file: $OUT" ;; esac
  out_dir_abs="$(cd -- "$out_dir" && pwd -P)" || die "--out: cannot resolve $out_dir"
  OUT_ABS="${out_dir_abs%/}/$out_base"
  outc="$(to_cmp_form "$OUT_ABS")"
  rootc="$(to_cmp_form "$REPO_ROOT")"
  case "$outc" in
    "$rootc"/*)
      rel="${outc:$((${#rootc} + 1))}"
      # Hand git the caller's case (the comparison above was case-folded on Windows only).
      out_m="$OUT_ABS"
      if command -v cygpath >/dev/null 2>&1; then out_m="$(cygpath -m "$OUT_ABS")"; fi
      rel_orig="${out_m:$((${#rootc} + 1))}"
      case "$rel/" in
        .git/*) die "--out must not be inside .git/ ($rel_orig)" ;;
      esac
      if git -C "$REPO_ROOT" ls-files --error-unmatch -- ":(literal)$rel_orig" >/dev/null 2>&1 ||
        git -C "$REPO_ROOT" cat-file -e "$COMMIT:$rel_orig" 2>/dev/null; then
        die "--out $rel_orig is a tracked path in the repository; refusing"
      fi
      git -C "$REPO_ROOT" check-ignore -q --no-index -- "$rel_orig" ||
        die "--out $rel_orig is inside the repository but not ignored by git; refusing"
      ;;
  esac
fi

selected() {
  local p="$1"
  case "$p" in
    README.md | build.sbt | project/build.properties | project/plugins.sbt) return 0 ;;
    .scalafmt.conf | .gitattributes | .dockerignore) return 0 ;;
    compose*.yml | compose*.yaml | docker-compose*.yml | docker-compose*.yaml)
      case "$p" in */*) return 1 ;; esac
      return 0
      ;;
    .github/workflows/*) return 0 ;;
    docs/agent-runs/*)
      case "${p##*/}" in human-gate.md | commit.txt) return 0 ;; esac
      return 1
      ;;
    docs/* | scripts/* | experiments/* | load-tests/* | packaging/*) return 0 ;;
    infra/terraform/*)
      case "$p" in *.tf | *.tfvars.example | *.hcl) return 0 ;; esac
      return 1
      ;;
    project/*.scala)
      case "${p#project/}" in */*) return 1 ;; esac
      return 0
      ;;
  esac
  return 1
}

inside_repo() { # <path>: true if it resolves inside the repository
  local d c
  d="$(cd -- "$1" 2>/dev/null && pwd -P)" || return 1
  c="$(to_cmp_form "$d")"
  case "$c/" in "$(to_cmp_form "$REPO_ROOT")"/*) return 0 ;; esac
  return 1
}
TMP_BASE="${TMPDIR:-/tmp}"
if inside_repo "$TMP_BASE"; then
  printf 'release-manifest: TMPDIR %s is inside the repository; using /tmp\n' "$TMP_BASE" >&2
  TMP_BASE=/tmp
fi
WORK="$(mktemp -d "$TMP_BASE/release-manifest.XXXXXX")" || fail "mktemp failed"
if inside_repo "$WORK"; then
  rmdir -- "$WORK" 2>/dev/null || true
  fail "the temporary directory would be inside the repository; refusing"
fi
cleanup() { rm -f -- "$WORK/list" "$WORK/sorted" "$WORK/body" "$WORK/manifest"; rmdir -- "$WORK" 2>/dev/null || true; }
trap cleanup EXIT

# Entries: "<mode> <type> <oid>\t<path>", NUL-terminated, from the pinned commit.
: >"$WORK/list"
while IFS= read -r -d '' entry; do
  meta="${entry%%$'\t'*}"
  path="${entry#*$'\t'}"
  type="$(printf '%s' "$meta" | cut -d' ' -f2)"
  oid="$(printf '%s' "$meta" | cut -d' ' -f3)"
  [ "$type" = "blob" ] || continue
  selected "$path" || continue
  case "$path" in *$'\n'* | *$'\t'*) fail "a selected path contains a tab or a newline; cannot list it safely" ;; esac
  printf '%s\t%s\n' "$path" "$oid" >>"$WORK/list"
done < <(git -C "$REPO_ROOT" ls-tree -r -z --full-tree "$COMMIT")

sort -t "$(printf '\t')" -k1,1 "$WORK/list" >"$WORK/sorted"

: >"$WORK/body"
count=0
while IFS=$'\t' read -r path oid; do
  h="$(git -C "$REPO_ROOT" cat-file blob "$oid" | sha256_stdin)" || fail "cannot hash $path"
  [ "${#h}" -eq 64 ] || fail "bad hash for $path"
  printf '%s  %s\n' "$h" "$path" >>"$WORK/body"
  count=$((count + 1))
done <"$WORK/sorted"

COMMIT_DATE="$(TZ=UTC git -C "$REPO_ROOT" show -s --format=%cd --date=format-local:%Y-%m-%dT%H:%M:%SZ "$COMMIT")"

{
  printf '# DRAFT release manifest; not a release record (release records are deploy-engineer'"'"'s, reports/releases/**)\n'
  printf '# generator: scripts/evidence/release-manifest.sh\n'
  printf '# commit: %s\n' "$COMMIT"
  printf '# date: %s (committer date of the commit, UTC)\n' "$COMMIT_DATE"
  printf '# content: SHA-256 of the committed blob bytes at the commit (not the working tree)\n'
  printf '# selection: tracked files in the commit tree matching README.md; docs/** except docs/agent-runs/** (of which only human-gate.md and commit.txt are kept); scripts/**; experiments/**; load-tests/**; infra/terraform/** (*.tf, *.tfvars.example, *.hcl only); build.sbt; project/*.scala (direct children); project/build.properties; project/plugins.sbt; root .scalafmt.conf, .gitattributes, .dockerignore; root compose*.yml, compose*.yaml, docker-compose*.yml, docker-compose*.yaml; packaging/**; .github/workflows/**\n'
  printf '# order: by path, LC_ALL=C\n'
  printf '# files: %d\n' "$count"
  cat "$WORK/body"
} >"$WORK/manifest"

if [ -z "$OUT" ]; then
  cat "$WORK/manifest"
else
  set -o noclobber
  cat "$WORK/manifest" >"$OUT" || die "--out $OUT could not be created (it may have appeared meanwhile); not overwritten"
  set +o noclobber
  printf 'release-manifest: wrote %s (%d files, commit %s)\n' "$OUT" "$count" "$COMMIT" >&2
fi
