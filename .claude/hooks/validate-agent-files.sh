#!/usr/bin/env bash
# .claude/hooks/validate-agent-files.sh
#
# ScholarChain agent-system validator.
#
# Usage
#   bash .claude/hooks/validate-agent-files.sh --all
#       Validate everything; print findings; exit 0 if clean, 1 otherwise.
#   (no argument, payload on stdin)
#       PostToolUse(Write|Edit|MultiEdit) hook. Runs the full validation only when
#       the edited file is under .claude/agents/, .claude/commands/ or is
#       docs/agents.md; exit 2 with findings (shown to the agent) if invalid.
#
# Checks
#   1. every .claude/agents/*.md has a frontmatter block delimited by '---' lines;
#   2. exactly one 'name:', 'description:' and 'tools:' key, all non-empty;
#   3. name is lower-kebab-case and equals the file name;
#   4. plain-scalar values contain no ': ' or ' #' (would break YAML) unless quoted;
#   5. tools is an explicit comma list of known tool names; no '*', no Task/Agent
#      (subagents never invoke one another);
#   6. reviewer / auditor / verifier agents have no Write, Edit, MultiEdit,
#      NotebookEdit or Bash;
#   7. agent names are unique;
#   8. roster: every agent file is in the docs/agents.md roster table and every
#      roster row has an agent file;
#   9. every .claude/commands/*.md names a 'Responsible agent' that exists.
# No jq. bash, sed, grep, tr, awk only.

export LC_ALL=C   # byte-oriented, predictable and fast matching under Git Bash

to_unix_path() {
  if command -v cygpath >/dev/null 2>&1; then cygpath -u "$1" 2>/dev/null || printf '%s' "$1"
  else printf '%s' "$1" | sed -E 's#\\#/#g; s#^([A-Za-z]):#/\L\1#'
  fi
}

mode=hook
[ "${1:-}" = "--all" ] && mode=all

if [ "$mode" = hook ]; then
  payload=$(cat 2>/dev/null | tr '\r\n' '  ')
  file=$(printf '%s' "$payload" | sed -nE 's/.*"file_path"[[:space:]]*:[[:space:]]*"((\\.|[^"\\])*)".*/\1/p' | tr '\\' '/')
  case "$file" in
    *.claude/agents/*|*.claude/commands/*|*docs/agents.md) ;;
    *) exit 0 ;;
  esac
fi

root="${CLAUDE_PROJECT_DIR:-}"
[ -n "$root" ] || root=$(git rev-parse --show-toplevel 2>/dev/null) || root=$(cd "$(dirname "$0")/../.." && pwd)
root=$(to_unix_path "$root")

errors=()
err() { errors+=("$1"); }

KNOWN='^(Read|Grep|Glob|Write|Edit|MultiEdit|Bash|NotebookEdit|WebFetch|WebSearch|TodoWrite|mcp__[a-z0-9-]+__[a-z0-9_]+)$'
WRITE_TOOLS='^(Write|Edit|MultiEdit|NotebookEdit|Bash)$'

declare -A seen
names=()
shopt -s nullglob
agent_files=("$root"/.claude/agents/*.md)
[ ${#agent_files[@]} -gt 0 ] || err ".claude/agents/ contains no agent files"

for f in "${agent_files[@]}"; do
  # Pure-bash parsing (no forks): under Git Bash each fork costs tens of ms.
  rel=".claude/agents/${f##*/}"
  base=${f##*/}; base=${base%.md}
  ln=0; closed=0; first=""
  name=""; desc=""; tools=""; n_name=0; n_description=0; n_tools=0
  while IFS= read -r line || [ -n "$line" ]; do
    line=${line%$'\r'}
    ln=$((ln + 1))
    if [ $ln = 1 ]; then first=$line; [ "$line" = "---" ] || break; continue; fi
    if [[ $line =~ ^---[[:space:]]*$ ]]; then closed=1; break; fi
    if [[ $line =~ ^name:[[:space:]]*(.*)$ ]]; then n_name=$((n_name + 1)); [ $n_name = 1 ] && name=${BASH_REMATCH[1]}; fi
    if [[ $line =~ ^description:[[:space:]]*(.*)$ ]]; then n_description=$((n_description + 1)); [ $n_description = 1 ] && desc=${BASH_REMATCH[1]}; fi
    if [[ $line =~ ^tools:[[:space:]]*(.*)$ ]]; then n_tools=$((n_tools + 1)); [ $n_tools = 1 ] && tools=${BASH_REMATCH[1]}; fi
  done < "$f"
  if [ "$first" != "---" ]; then err "$rel: first line must be '---' (frontmatter start)"; continue; fi
  if [ $closed != 1 ]; then err "$rel: frontmatter has no closing '---'"; continue; fi
  [ $n_name = 1 ] || err "$rel: expected exactly one 'name:' key, found $n_name"
  [ $n_description = 1 ] || err "$rel: expected exactly one 'description:' key, found $n_description"
  [ $n_tools = 1 ] || err "$rel: expected exactly one 'tools:' key, found $n_tools"
  name="${name%"${name##*[![:space:]]}"}"
  tools="${tools%"${tools##*[![:space:]]}"}"

  [ -n "$name" ] || err "$rel: name is empty"
  [[ $name =~ ^[a-z][a-z0-9]*(-[a-z0-9]+)*$ ]] || err "$rel: name '$name' is not lower-kebab-case"
  [ "$name" = "$base" ] || err "$rel: name '$name' does not match file name '$base'"
  [ -n "$desc" ] || err "$rel: description is empty"
  [ -n "$tools" ] || err "$rel: tools is missing or empty (an omitted tools field inherits every tool)"

  for v in "$desc" "$tools"; do
    case "$v" in
      \"*\"|\'*\') ;;
      *) if [[ $v == *": "* || $v == *" #"* ]]; then err "$rel: unquoted value contains ': ' or ' #', which is invalid in a YAML plain scalar"; fi ;;
    esac
  done

  if [ -n "$tools" ]; then
    IFS=',' read -r -a tl <<< "$tools"
    for t in "${tl[@]}"; do
      t="${t#"${t%%[![:space:]]*}"}"; t="${t%"${t##*[![:space:]]}"}"   # trim, no fork
      [ -n "$t" ] || { err "$rel: empty entry in tools list"; continue; }
      case "$t" in
        *'*'*) err "$rel: wildcard tool grant '$t' is not allowed" ;;
        Task|Agent) err "$rel: tool '$t' lets a subagent invoke other agents; all routing goes through the orchestrator" ;;
      esac
      [[ $t =~ $KNOWN ]] || err "$rel: unknown tool name '$t'"
      if [[ $name =~ (reviewer|auditor|verifier) ]] && [[ $t =~ $WRITE_TOOLS ]]; then
        err "$rel: reviewer/auditor/verifier agent must not have write-capable tool '$t'"
      fi
    done
  fi

  if [ -n "$name" ]; then
    if [ -n "${seen[$name]:-}" ]; then err "$rel: duplicate agent name '$name' (also in ${seen[$name]})"; else seen[$name]=$rel; names+=("$name"); fi
  fi
done

# Roster cross-check against docs/agents.md
matrix="$root/docs/agents.md"
if [ ! -f "$matrix" ]; then
  err "docs/agents.md does not exist (authority matrix missing)"
else
  roster=$(awk '/<!-- roster:begin -->/{on=1; next} /<!-- roster:end -->/{on=0} on' "$matrix" | tr -d '\r' \
           | sed -nE 's/^\|[[:space:]]*`?([a-z][a-z0-9-]*)`?[[:space:]]*\|.*/\1/p')
  [ -n "$roster" ] || err "docs/agents.md: no roster rows found between <!-- roster:begin --> and <!-- roster:end -->"
  dup=$(printf '%s\n' "$roster" | sort | uniq -d)
  [ -z "$dup" ] || err "docs/agents.md: roster lists these agents more than once: $(echo $dup)"
  for n in "${names[@]}"; do
    printf '%s\n' "$roster" | grep -qx -- "$n" || err "orphan agent file: .claude/agents/$n.md is not in the docs/agents.md roster"
  done
  while IFS= read -r r; do
    [ -n "$r" ] || continue
    [ -n "${seen[$r]:-}" ] || err "orphan roster entry: '$r' is in docs/agents.md but .claude/agents/$r.md does not exist"
  done <<< "$roster"
fi

# Commands must name an existing responsible agent
for c in "$root"/.claude/commands/*.md; do
  rel=".claude/commands/$(basename "$c")"
  resp=$(tr -d '\r' < "$c" | sed -nE 's/^Responsible agent:[[:space:]]*`?([a-z][a-z0-9-]*)`?.*/\1/p' | head -n 1)
  if [ -z "$resp" ]; then err "$rel: no 'Responsible agent:' line"
  elif [ -z "${seen[$resp]:-}" ]; then err "$rel: responsible agent '$resp' has no agent file"
  fi
done

if [ ${#errors[@]} -eq 0 ]; then
  [ "$mode" = all ] && echo "validate-agent-files: OK (${#names[@]} agent files, roster and commands consistent)"
  exit 0
fi

{
  echo "validate-agent-files: ${#errors[@]} problem(s) in the agent system:"
  for e in "${errors[@]}"; do echo "  - $e"; done
  echo "  What to do: fix the listed files (factory-engineer only, then human ratification). Re-check with: bash .claude/hooks/validate-agent-files.sh --all"
} >&2
[ "$mode" = all ] && exit 1
exit 2
