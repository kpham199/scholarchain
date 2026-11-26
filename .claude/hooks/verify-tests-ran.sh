#!/usr/bin/env bash
# .claude/hooks/verify-tests-ran.sh
#
# ScholarChain test-stop hook (floor invariant: test-stop hook), three modes.
#
#   run     The sanctioned way to run the repository test command, for a human in a
#           terminal or for an agent through the Bash tool. Agents must use exactly
#           'bash .claude/hooks/verify-tests-ran.sh run' from the repository root
#           (guard-dangerous.sh rule 8b enforces the form). Runs the real 'sbt check'
#           and writes the marker only if sbt exits 0, the output shows sbt success
#           and no error marker, and the source fingerprint is unchanged between
#           start and end of the run. The marker is written by this script, not by
#           an observer hook, so it still works when the harness moves the command
#           to the background. Same marker format as record plus run-started-utc.
#
#   record  PostToolUse(Bash). If the Bash command that just ran was exactly the
#           repository test command (sbt check, optionally prefixed by
#           'cd <dir> &&', optionally with sbt flags or a leading 'clean') AND its
#           output shows sbt success and no sbt error, write .claude/.last-test-run
#           containing a fingerprint of the current source state. Never blocks.
#           A command the harness moves to the background (longer than about
#           180 s, which includes every full 'sbt check' today) reaches this hook
#           without sbt output, so it records nothing; use 'run' instead.
#
#   check   Stop and SubagentStop. If any source file differs from HEAD (modified,
#           added, deleted or untracked), completion is refused (exit 2) unless the
#           marker exists, its fingerprint equals the current source fingerprint,
#           and no changed source file is newer than the marker. The message names
#           the exact test command. Works before build.sbt exists (Phase 2).
#           Fails closed: if git or the repository cannot be read, it blocks.
#
# "Source" = *.scala, *.sbt, *.java, *.sc, .scalafmt.conf, and anything under
# modules/, project/ or tests/, excluding target/, .bsp/, .bloop/, .metals/,
# .idea/ and project/project/.
#
# Anti-forgery (see docs/agents.md "Enforcement limits" for residual limits):
#   - the marker holds a content fingerprint (HEAD + path + git blob hash of every
#     changed source file), so touching or back-dating the file does not satisfy
#     the check; it must match the exact source content that was tested;
#   - guard-dangerous.sh blocks every Bash command that mentions the marker;
#     it also blocks executed scripts that mention it (except this file), and
#     rule 8b lets an agent execute this file with arguments only as the exact
#     command 'bash .claude/hooks/verify-tests-ran.sh run' from the repository
#     root (no BASH_ENV= or other prefix, no wrapper, no other segment);
#   - settings.json denies Write/Edit of the marker.
#
# No jq. bash, git, grep, sed, tr, date only.

export LC_ALL=C   # byte-oriented, predictable and fast matching under Git Bash
# Defence in depth: drop inherited shell functions and aliases (for example an
# exported 'sbt' or 'git' function) so that only executables on PATH are used.
builtin unset -f $(builtin compgen -A function) 2>/dev/null; builtin unalias -a 2>/dev/null
TEST_CMD="sbt check"
MARKER_REL=".claude/.last-test-run"
mode="${1:-check}"

say_block() {
  printf '%s\n' "$@" >&2
  exit 2
}

to_unix_path() {
  if command -v cygpath >/dev/null 2>&1; then cygpath -u "$1" 2>/dev/null || printf '%s' "$1"
  else printf '%s' "$1" | sed -E 's#\\#/#g; s#^([A-Za-z]):#/\L\1#'
  fi
}

if [ "$mode" = run ]; then
  payload=""   # run mode is not a hook: never wait for hook JSON on stdin
else
  payload=$(cat 2>/dev/null)
fi
payload=$(printf '%s' "$payload" | tr '\r\n' '  ')

root="${CLAUDE_PROJECT_DIR:-}"
[ -n "$root" ] || root=$(git rev-parse --show-toplevel 2>/dev/null) || root=""
[ -n "$root" ] && root=$(to_unix_path "$root")

repo_ok=1
if [ -z "$root" ] || ! cd "$root" 2>/dev/null || ! command -v git >/dev/null 2>&1 || \
   ! git rev-parse --is-inside-work-tree >/dev/null 2>&1; then
  repo_ok=0
fi

changed_sources() {
  {
    if git rev-parse -q --verify HEAD >/dev/null 2>&1; then
      git -c core.quotepath=off diff --name-only HEAD -- 2>/dev/null
    else
      git -c core.quotepath=off ls-files --cached 2>/dev/null
    fi
    git -c core.quotepath=off ls-files --others --exclude-standard 2>/dev/null
  } | tr -d '\r' | sort -u \
    | grep -E '(\.scala|\.sbt|\.java|\.sc)$|^(modules|project|tests)/|(^|/)\.scalafmt\.conf$' \
    | grep -Ev '(^|/)(target|\.bsp|\.bloop|\.metals|\.idea)/|^project/project/'
}

fingerprint() { # fingerprint <newline-separated changed paths>
  {
    printf 'head=%s\n' "$(git rev-parse -q --verify HEAD 2>/dev/null || echo none)"
    while IFS= read -r f; do
      [ -n "$f" ] || continue
      if [ -f "$f" ]; then printf '%s %s\n' "$f" "$(git hash-object -- "$f" 2>/dev/null || echo unreadable)"
      else printf '%s DELETED\n' "$f"
      fi
    done <<< "$1"
  } | git hash-object --stdin
}

case "$mode" in
# ---------------------------------------------------------------------------
record)
  [ "$repo_ok" = 1 ] || exit 0
  case "$payload" in *'"tool_name":"Bash"'*|*'"tool_name": "Bash"'*) ;; *) exit 0 ;; esac
  cmd=$(printf '%s' "$payload" | sed -nE 's/.*"command"[[:space:]]*:[[:space:]]*"((\\.|[^"\\])*)".*/\1/p' \
        | sed -e 's/\\"/"/g' -e 's/\\\\/\\/g')
  cmd=$(printf '%s' "$cmd" | sed -E 's/^[[:space:]]+//; s/[[:space:]]+$//')
  # Only the exact test command counts. No pipes, redirects, ;, ||, $(), or backticks.
  re='^(cd[[:space:]]+[^;&|<>`$()]+[[:space:]]*&&[[:space:]]*)?sbt([[:space:]]+-[-A-Za-z0-9.=_:/]+)*[[:space:]]+("?clean"?[[:space:]]+)?"?check"?$'
  [[ $cmd =~ $re ]] || exit 0
  # Interrupted or explicit non-zero exit status: do not record.
  printf '%s' "$payload" | grep -Eq '"interrupted"[[:space:]]*:[[:space:]]*true' && exit 0
  printf '%s' "$payload" | grep -Eq '"(exit_code|exitCode|returnCode)"[[:space:]]*:[[:space:]]*[1-9]' && exit 0
  # Output must show sbt success and no sbt error (ANSI colour codes tolerated).
  ansi='(\\u001[bB]\[[0-9;]*m)*'
  printf '%s' "$payload" | grep -Eq "\[${ansi}success${ansi}\]" || exit 0
  printf '%s' "$payload" | grep -Eq "\[${ansi}error${ansi}\]|TestsFailedException|Compilation failed" && exit 0
  changed=$(changed_sources)
  fp=$(fingerprint "$changed") || exit 0
  [ -n "$fp" ] || exit 0
  mkdir -p .claude || exit 0
  tmp="$MARKER_REL.tmp.$$"
  {
    printf 'recorded-by=.claude/hooks/verify-tests-ran.sh record\n'
    printf 'test-command=%s\n' "$TEST_CMD"
    printf 'observed-command=%s\n' "$cmd"
    printf 'recorded-utc=%s\n' "$(date -u +%Y-%m-%dT%H:%M:%SZ)"
    printf 'head=%s\n' "$(git rev-parse -q --verify HEAD 2>/dev/null || echo none)"
    printf 'changed-source-files=%s\n' "$(printf '%s\n' "$changed" | grep -c .)"
    printf 'fingerprint=%s\n' "$fp"
  } > "$tmp" && mv -f "$tmp" "$MARKER_REL"
  rm -f "$tmp" 2>/dev/null
  echo "verify-tests-ran: recorded a successful '$TEST_CMD' run in $MARKER_REL"
  exit 0
  ;;
# ---------------------------------------------------------------------------
check)
  if [ "$repo_ok" != 1 ]; then
    say_block "BLOCKED by .claude/hooks/verify-tests-ran.sh (Stop hook)" \
      "  What was blocked: completing this run." \
      "  Why: the hook could not open the git repository to see whether source files changed, so it fails closed." \
      "  What to do instead: make sure the session runs inside the ScholarChain repository with git on PATH, then run '$TEST_CMD' from the repository root. If that is impossible, state BLOCKED-ON (owner: human) in your reply and wait for the human."
  fi
  changed=$(changed_sources)
  [ -n "$changed" ] || exit 0

  marker="$MARKER_REL"
  reason=""
  if [ ! -f "$marker" ]; then
    reason="no successful '$TEST_CMD' run has been recorded ($MARKER_REL does not exist)."
  else
    recorded=$(sed -n 's/^fingerprint=//p' "$marker" | tr -d '\r' | head -n 1)
    current=$(fingerprint "$changed")
    if [ -z "$recorded" ] || [ "$recorded" != "$current" ]; then
      reason="the source files changed after the last recorded successful '$TEST_CMD' run (the marker is stale)."
    else
      newer=""
      while IFS= read -r f; do
        [ -f "$f" ] && [ "$f" -nt "$marker" ] && newer="$newer $f"
      done <<< "$changed"
      [ -z "$newer" ] || reason="these source files were modified after the last recorded successful run:$newer"
    fi
  fi
  [ -n "$reason" ] || exit 0

  list=$(printf '%s\n' "$changed" | head -n 10 | sed 's/^/      /')
  total=$(printf '%s\n' "$changed" | grep -c .)
  extra=""
  if [ ! -f build.sbt ]; then
    extra="  Note: build.sbt does not exist yet, so '$TEST_CMD' cannot pass. The sbt build is created by build-engineer (lifecycle stage 2). Do not create build files yourself; state BLOCKED-ON (owner: build-engineer, via the orchestrator) in your reply."
  fi
  say_block "BLOCKED by .claude/hooks/verify-tests-ran.sh (Stop hook)" \
    "  What was blocked: completing this run with untested source changes." \
    "  Why: $reason" \
    "  Changed source files ($total, first 10 shown):" \
    "$list" \
    "  What to do instead: run exactly this command with the Bash tool, from the repository root, as its own call:" \
    "      bash .claude/hooks/verify-tests-ran.sh run" \
    "  It runs '$TEST_CMD' and writes the marker itself if the check passes and no source file changed during the run. The harness may move it to the background (a full check takes about 15 minutes); wait for it to finish, start no other sbt meanwhile, and edit no source file until it ends." \
    "  Do not create, touch or edit $MARKER_REL. If tests fail, fix them inside your own artifacts, or state BLOCKED-ON with evidence and the required owner." \
    "  A plain foreground '$TEST_CMD' is still recorded only if it finishes before the harness moves it to the background." \
    ${extra:+"$extra"}
  ;;
# ---------------------------------------------------------------------------
run)
  # Sanctioned test run (human terminal or agent Bash tool, exact form enforced by
  # guard rule 8b): runs the real test command from the repository root and writes
  # the marker only if sbt exits 0, the output shows sbt success and no error
  # marker, and the source fingerprint is the same before and after the run. The
  # marker is written only by this script.
  if [ "$repo_ok" != 1 ]; then
    echo "verify-tests-ran run: cannot open the git repository; no marker written." >&2
    exit 1
  fi
  sbt_bin=$(type -P sbt 2>/dev/null)
  if [ -z "$sbt_bin" ]; then
    echo "verify-tests-ran run: no sbt executable on PATH; no marker written." >&2
    exit 1
  fi
  fp_before=$(fingerprint "$(changed_sources)") || fp_before=""
  if [ -z "$fp_before" ]; then
    echo "verify-tests-ran run: cannot compute the source fingerprint; no marker written." >&2
    exit 1
  fi
  out=$(mktemp 2>/dev/null) || { echo "verify-tests-ran run: mktemp failed; no marker written." >&2; exit 1; }
  started=$(date -u +%Y-%m-%dT%H:%M:%SZ)
  "$sbt_bin" check 2>&1 </dev/null | tee "$out"
  rc=${PIPESTATUS[0]}
  if [ "$rc" != 0 ]; then
    rm -f "$out"
    echo "verify-tests-ran run: '$TEST_CMD' exited with status $rc; no marker written." >&2
    exit 1
  fi
  esc=$(printf '\033')
  ansi="(${esc}\[[0-9;]*m)*"
  if ! grep -Eq "\[${ansi}success${ansi}\]" "$out"; then
    rm -f "$out"
    echo "verify-tests-ran run: sbt output shows no success line; no marker written." >&2
    exit 1
  fi
  if grep -Eq "\[${ansi}error${ansi}\]|TestsFailedException|Compilation failed" "$out"; then
    rm -f "$out"
    echo "verify-tests-ran run: sbt output contains error markers; no marker written." >&2
    exit 1
  fi
  rm -f "$out"
  changed=$(changed_sources)
  fp_after=$(fingerprint "$changed") || fp_after=""
  if [ -z "$fp_after" ] || [ "$fp_after" != "$fp_before" ]; then
    echo "verify-tests-ran run: source files changed during the run; no marker written. Run again." >&2
    exit 1
  fi
  mkdir -p .claude || exit 1
  tmp="$MARKER_REL.tmp.$$"
  {
    printf 'recorded-by=.claude/hooks/verify-tests-ran.sh run\n'
    printf 'test-command=%s\n' "$TEST_CMD"
    printf 'observed-command=%s\n' "$TEST_CMD"
    printf 'run-started-utc=%s\n' "$started"
    printf 'recorded-utc=%s\n' "$(date -u +%Y-%m-%dT%H:%M:%SZ)"
    printf 'head=%s\n' "$(git rev-parse -q --verify HEAD 2>/dev/null || echo none)"
    printf 'changed-source-files=%s\n' "$(printf '%s\n' "$changed" | grep -c .)"
    printf 'fingerprint=%s\n' "$fp_after"
  } > "$tmp" && mv -f "$tmp" "$MARKER_REL" || { rm -f "$tmp" 2>/dev/null; exit 1; }
  echo "verify-tests-ran: recorded a successful '$TEST_CMD' run in $MARKER_REL"
  exit 0
  ;;
*)
  say_block "BLOCKED by .claude/hooks/verify-tests-ran.sh" \
    "  What was blocked: an unknown hook mode '$mode'." \
    "  Why: the hook configuration is wrong, so the hook fails closed." \
    "  What to do instead: ask the human to check .claude/settings.json (expected 'record' or 'check')."
  ;;
esac
