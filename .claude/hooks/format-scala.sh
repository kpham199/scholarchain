#!/usr/bin/env bash
# .claude/hooks/format-scala.sh
#
# ScholarChain PostToolUse formatter (floor invariant: formatter behavior).
# Registered for Write|Edit|MultiEdit.
#
# Scope: exactly one file per call, the file the tool just wrote, and only if it
#   - ends in .scala or .sbt,
#   - exists inside the repository,
#   - is not under target/, .bsp/, .bloop/, .metals/, .git/ or .claude/.
# Behavior (non-destructive):
#   - uses the repository .scalafmt.conf (owned by build-engineer); if it does not
#     exist yet, the hook does nothing (scalafmt cannot run without a pinned version);
#   - runs the scalafmt CLI on that single file only; never runs sbt, never
#     touches other files;
#   - keeps a backup and restores it if scalafmt fails or leaves an empty file.
# Exit 0 = nothing to report. Exit 2 = feedback shown to the agent (the edit is
# never undone by this hook).
# No jq. bash, sed, tr, cmp, cp only.

export LC_ALL=C   # byte-oriented, predictable and fast matching under Git Bash

to_unix_path() {
  if command -v cygpath >/dev/null 2>&1; then cygpath -u "$1" 2>/dev/null || printf '%s' "$1"
  else printf '%s' "$1" | sed -E 's#\\#/#g; s#^([A-Za-z]):#/\L\1#'
  fi
}

payload=$(cat 2>/dev/null | tr '\r\n' '  ')
file=$(printf '%s' "$payload" | sed -nE 's/.*"file_path"[[:space:]]*:[[:space:]]*"((\\.|[^"\\])*)".*/\1/p' \
       | sed -e 's/\\"/"/g' -e 's/\\\\/\\/g')
[ -n "$file" ] || exit 0

case "$file" in
  *.scala|*.sbt) ;;
  *) exit 0 ;;
esac

root="${CLAUDE_PROJECT_DIR:-}"
[ -n "$root" ] || root=$(git rev-parse --show-toplevel 2>/dev/null) || exit 0
root=$(to_unix_path "$root")
file=$(to_unix_path "$file")
case "$file" in /*) ;; *) file="$root/$file" ;; esac

root_lc=$(printf '%s' "$root" | tr 'A-Z' 'a-z')
file_lc=$(printf '%s' "$file" | tr 'A-Z' 'a-z')
case "$file_lc" in
  "$root_lc"/*) ;;
  *) exit 0 ;;   # outside the repository: never touch
esac
case "$file_lc" in
  */target/*|*/.bsp/*|*/.bloop/*|*/.metals/*|*/.git/*|*/.claude/*) exit 0 ;;
esac
[ -f "$file" ] || exit 0

conf="$root/.scalafmt.conf"
if [ ! -f "$conf" ]; then
  echo "format-scala: skipped $file (no .scalafmt.conf yet; build-engineer creates it in lifecycle stage 2)"
  exit 0
fi

fmt=""
for c in scalafmt scalafmt.bat scalafmt.cmd scalafmt.exe; do
  if command -v "$c" >/dev/null 2>&1; then fmt=$c; break; fi
done
if [ -z "$fmt" ]; then
  {
    echo "format-scala: $file was NOT formatted."
    echo "  Why: the scalafmt CLI is not on PATH."
    echo "  What to do instead: run 'sbt scalafmtAll' (or install the CLI with 'cs install scalafmt'), then 'sbt check'. 'sbt check' fails on unformatted code."
  } >&2
  exit 2
fi

backup=$(mktemp 2>/dev/null) || { echo "format-scala: could not create a backup, so $file was left unformatted; run 'sbt scalafmtAll'." >&2; exit 2; }
cp -p "$file" "$backup" || { rm -f "$backup"; echo "format-scala: could not back up $file, so it was left unformatted; run 'sbt scalafmtAll'." >&2; exit 2; }

out=$("$fmt" --config "$conf" --non-interactive "$file" 2>&1)
rc=$?
if [ $rc -ne 0 ] || [ ! -s "$file" ]; then
  cmp -s "$file" "$backup" || cp -p "$backup" "$file"
  rm -f "$backup"
  {
    echo "format-scala: scalafmt could not format $file (exit $rc); the file was left exactly as you wrote it."
    echo "  scalafmt output (first 20 lines):"
    printf '%s\n' "$out" | head -n 20 | sed 's/^/    /'
    echo "  What to do instead: fix the syntax error reported above, then save the file again."
  } >&2
  exit 2
fi
rm -f "$backup"
exit 0
