#!/usr/bin/env bash
# .claude/hooks/guard-dangerous.sh
#
# ScholarChain PreToolUse guard (floor invariant: dangerous-command guard).
# Registered in .claude/settings.json for: Bash, mcp__aws-api__call_aws.
#
# Contract
#   stdin : Claude Code hook payload (JSON).
#   exit 0: allow.   exit 2: block (stderr is shown to the agent).
#   Fails closed: an unreadable payload, a missing tool, or an unextractable
#   command blocks. settings.json also converts any other non-zero exit into a
#   block, so a crash or a missing script never fails open.
#
# Constraints: bash builtins, grep, sed, tr only. No jq. Must run under Git Bash
# on Windows.
#
# What it blocks (each message says what, why, and what to do instead):
#   1. terraform/tofu/terragrunt apply or destroy, -auto-approve, state mutation,
#      and non-Terraform infrastructure deployers (CloudFormation, CDK, Pulumi...).
#   2. git force push in every form, ref-deleting pushes, git reset --hard.
#   3. recursive deletes of /, ~, the repo root, drive roots, .git, .claude.
#   4. disk / format / partition / wipe operations, fork bombs.
#   5. piping or substituting a remote download into a shell or interpreter.
#   6. destructive AWS CLI/SDK calls (delete/terminate/remove/purge/deregister,
#      s3 rb/rm/mv, s3 sync --delete, KMS key deletion, IAM mutation, EMR
#      terminate and scale changes), and secret-value reads via AWS CLI.
#   7. shell reads of secrets (.env*, credential files, private keys, env dumps).
#   8. shell mutation of constitutional files and any touch of the test marker.
#   Rules 1-6 are also applied to the contents of local scripts (*.sh, *.bash,
#   *.ps1) and the Makefile that a command executes, up to 3 levels deep.

export LC_ALL=C   # byte-oriented, predictable and fast matching

block() {
  printf 'BLOCKED by .claude/hooks/guard-dangerous.sh\n  What was blocked: %s\n  Why: %s\n  What to do instead: %s\n' "$1" "$2" "$3" >&2
  exit 2
}

for t in grep sed tr cat; do
  command -v "$t" >/dev/null 2>&1 || block "every guarded tool call" \
    "required tool '$t' is not on PATH, so the guard cannot evaluate the command (fail closed)" \
    "run Claude Code with Git Bash so that $t is available, or ask the human to run the command manually"
done

set -f   # never glob-expand words taken from the command

payload=$(cat) || block "this tool call" "the hook payload could not be read (fail closed)" "retry once; if it repeats, ask the human to check the hook configuration"
[ -n "$payload" ] || block "this tool call" "the hook payload was empty (fail closed)" "retry once; if it repeats, ask the human to check the hook configuration"
payload=$(printf '%s' "$payload" | tr '\r\n' '  ')

# --- helpers -----------------------------------------------------------------

json_str() { # last JSON string value for key $1 in $payload (still JSON-escaped)
  printf '%s' "$payload" | sed -nE 's/.*"'"$1"'"[[:space:]]*:[[:space:]]*"((\\.|[^"\\])*)".*/\1/p'
}

unescape() {
  sed -e 's/\\\\/\x01/g' -e 's/\\"/"/g' -e 's/\\n/\n/g' -e 's/\\t/ /g' -e 's/\\r//g' \
      -e 's#\\/#/#g' -e 's/\\u0026/\&/g' -e 's/\\u003[cC]/</g' -e 's/\\u003[eE]/>/g' \
      -e "s/\\\\u0027/'/g" -e 's/\x01/\\/g'
}

# m <ERE> <single-line text>. Uses bash's in-process regex matcher. Do not switch
# to grep: under Git Bash with a UTF-8 locale, GNU grep -E took more than 40 s
# (it effectively hung) on the combined rule-5 pattern, and a hook that hangs
# past the harness timeout fails open.
m() { [[ $2 =~ $1 ]]; }

to_unix_path() {
  if command -v cygpath >/dev/null 2>&1; then cygpath -u "$1" 2>/dev/null || printf '%s' "$1"
  else printf '%s' "$1" | sed -E 's#\\#/#g; s#^([A-Za-z]):#/\L\1#'
  fi
}

# strip_prefix <segment>: remove leading VAR=value assignments and transparent
# wrappers (sudo, env [-flags], command, exec, nohup, time, nice) so that the
# real command word is first. Prints the result in $SEG.
strip_prefix() {
  SEG=$1
  local changed=1
  while [ $changed = 1 ]; do
    changed=0
    if [[ $SEG =~ ^[A-Za-z_][A-Za-z0-9_]*=[^\ ]*\ +(.*)$ ]]; then SEG=${BASH_REMATCH[1]}; changed=1; fi
    if [[ $SEG =~ ^(sudo|command|exec|nohup|time|nice|env)(\ +-[^\ ]+)*\ +(.*)$ ]]; then SEG=${BASH_REMATCH[3]}; changed=1; fi
    # inline shells: bash -c CMD, sh -lc CMD, pwsh -Command CMD, cmd /c CMD
    if [[ $SEG =~ ^(bash|sh|zsh|dash|ksh)(\.exe)?(\ +-[a-z]+)*\ +-[a-z]*c\ +(.*)$ ]]; then SEG=${BASH_REMATCH[4]}; changed=1; fi
    if [[ $SEG =~ ^(pwsh|powershell)(\.exe)?(\ +-[a-z]+)*\ +-(c|command)\ +(.*)$ ]]; then SEG=${BASH_REMATCH[5]}; changed=1; fi
    if [[ $SEG =~ ^cmd(\.exe)?\ +/[ck]\ +(.*)$ ]]; then SEG=${BASH_REMATCH[2]}; changed=1; fi
  done
}

# --- context -----------------------------------------------------------------

tool_name=$(json_str tool_name)
root="${CLAUDE_PROJECT_DIR:-}"
[ -n "$root" ] || root=$(git rev-parse --show-toplevel 2>/dev/null) || root=$PWD
root=$(to_unix_path "$root")
# lower-case forms of the repo root as they appear after normalisation:
# unix (/c/users/...), mixed (c:/users/...), and windows with backslashes stripped
root_lc=$(printf '%s' "$root" | tr 'A-Z' 'a-z')
root_mx=$( (cygpath -m "$root" 2>/dev/null || printf '%s' "$root") | tr 'A-Z' 'a-z')
root_nb=$(printf '%s' "$root_mx" | tr -d '/')
cwd=$(json_str cwd | unescape)
[ -n "$cwd" ] && cwd=$(to_unix_path "$cwd") || cwd=$PWD

case "$tool_name" in
  Bash)
    raw=$(json_str command | unescape)
    [ -n "$raw" ] || block "this Bash call" \
      "the guard could not extract the command from the payload (fail closed)" \
      "rewrite the command more simply (no unusual escaping) and retry, or ask the human to run it"
    ;;
  mcp__aws-api__*)
    raw=$(json_str cli_command | unescape)
    [ -n "$raw" ] || raw=$(printf '%s' "$payload" | unescape)
    ;;
  *)
    raw=$(printf '%s' "$payload" | unescape)
    ;;
esac

# --- rules -------------------------------------------------------------------
# check_text <text> <where> <full|script>
#   full   : all rules (a command typed by the agent)
#   script : rules 1-6 (contents of a script the command executes)

INFRA_INSTEAD="Terraform is plan-only for agents. Run 'terraform plan -out=<file>' (infra-engineer), attach the plan to the report, and ask the human to review and apply it. All AWS infrastructure changes go through Terraform plus human apply."

check_text() {
  local text where kind lc flat norm segs seg tok first prot
  text=$1; where=$2; kind=$3
  lc=$(printf '%s' "$text" | tr 'A-Z' 'a-z' | tr '\t\r' '  ')
  flat=$(printf '%s' "$lc" | tr '\n' ' ' | tr -s ' ')
  norm=$(printf '%s' "$flat" | tr -d "\"'\\\\\`")
  # one shell segment per line: split on ; && || | & ( ) $( and backticks
  # (deliberately NOT quote-aware: separators inside quotes also split, so that
  #  bash -c "cd x && rm -rf /" still yields a segment starting with rm; this
  #  over-blocks some quoted arguments, which is the fail-closed direction)
  segs=$(printf '%s\n' "$lc" | tr -d "\"'\\\\" | sed -E 's/(\|\||&&|;|\||&|\$\(|\(|\)|`)/\n/g' | tr -s ' ' | sed -E 's/^[[:space:]]+//; s/[[:space:]]+$//' | grep -v '^$')

  # Rule 1: Terraform apply/destroy and other infrastructure deployers
  if m '(^|[^a-z0-9_-])(terraform|tofu|terragrunt|cdktf)([^a-z0-9_-]|$)|(^|[ ;&|(])tf( |$)' "$norm"; then
    if m '(^|[^a-z0-9_-])(apply|destroy)([^a-z0-9_-]|$)' "$norm" || m '-auto-approve' "$norm"; then
      block "terraform/tofu/terragrunt apply or destroy ($where)" \
        "terraform apply and terraform destroy are denied for every agent in every form and through every wrapper (floor invariant)" "$INFRA_INSTEAD"
    fi
    if m '(terraform|tofu|terragrunt).*( state +(rm|mv|push|replace-provider)|( |^)import( |$)|( |^)taint( |$)|( |^)untaint( |$)|force-unlock|workspace +delete)' "$norm"; then
      block "Terraform state mutation ($where)" \
        "state rm/mv/push, import, taint and force-unlock change live infrastructure state outside a reviewed plan" \
        "describe the needed state change in your report as BLOCKED-ON with the human as required owner"
    fi
  fi
  if m '(^| )(pulumi +(up|destroy|refresh)|cdk +(deploy|destroy)|sam +(deploy|delete)|(serverless|sls) +(deploy|remove)|eksctl +(create|delete)|copilot( [a-z-]+)* +(deploy|delete))( |$)|aws +cloudformation +(deploy|create-stack|update-stack|delete-stack|execute-change-set)' "$norm"; then
    block "a non-Terraform infrastructure deployment ($where)" \
      "all AWS infrastructure must be managed through Terraform, and agents never apply it" "$INFRA_INSTEAD"
  fi

  # Rules 2-6 work per segment
  while IFS= read -r seg; do
    [ -n "$seg" ] || continue
    strip_prefix "$seg"; seg=$SEG
    first=${seg%% *}

    # Rule 2: force push, ref-deleting push, hard reset
    if m '(^| )git( .*)? push( |$)' "$seg"; then
      if m '( |^)(-[a-z]*f[a-z]*|--force[a-z-]*(=[^ ]*)?|--mirror|--delete|--prune|-d)( |$)|( |^)\+[^ ]+|( |^):[^ ]+' "$seg"; then
        block "git force push or ref-deleting push: '$seg' ($where)" \
          "--force, --force-with-lease, --force-if-includes, -f, +refspec, --mirror and branch deletion via push are denied (floor invariant); they rewrite or destroy shared history" \
          "push normally (fast-forward only). If history really must be rewritten, stop and report BLOCKED-ON with the human as required owner"
      fi
    fi
    if m '(^| )git( .*)? reset( .*)? --hard( |$)' "$seg"; then
      block "git reset --hard ($where)" \
        "it discards work irreversibly and can move shared refs" \
        "use 'git stash' or 'git restore <path>' on files you own, or report BLOCKED-ON and let the human decide"
    fi

    # Rule 3: recursive delete of root-like targets
    if m '^(sudo +)?(rm|remove-item|ri|rd|rmdir|del|erase)( |$)' "$seg" && \
       m '( |^)(-[a-z]*r[a-z]*|--recursive|-recurse|/s)( |$)' "$seg"; then
      if m '( |^)(/|/\*|~|~/|~/\*|\$home/?\*?|\$\{home\}/?\*?|\$userprofile/?|\.|\./|\./\*|\.\.|\.\./|\*|[a-z]:/?\*?|/[a-z]/?|/[a-z]/users(/[^ /]+)?/?|\$pwd/?|\$\{?claude_project_dir\}?/?|\.git/?|/home(/[^ /]+)?/?|/users(/[^ /]+)?/?|\.claude(/[^ ]*)?|~/\.[a-z0-9_-]+/?)( |$)' "$seg" || \
         [[ " $seg " == *" $root_lc "* || " $seg " == *" $root_lc/ "* || \
            " $seg " == *" $root_mx "* || " $seg " == *" $root_mx/ "* || \
            " $seg " == *" $root_nb "* ]]; then
        block "recursive delete of a root, home, repository, .git or .claude directory: '$seg' ($where)" \
          "recursive deletes of the filesystem root, home directory, repository root, .git or the agent constitution are irreversible (floor invariant)" \
          "delete only specific build outputs inside your own artifact paths (for example 'rm -r modules/<yours>/target'), or ask the human"
      fi
    fi
    if m '^find .*( |^)(/|~|\.|\$home|[a-z]:)( .*)? -delete( |$)' "$seg"; then
      block "find ... -delete over a root-like directory ($where)" "it can recursively delete the repository or home directory" \
        "list matches first and delete specific paths inside your own artifacts, or ask the human"
    fi

    # Rule 4: disk / format / wipe
    if m '^(sudo +)?(mkfs(\.[a-z0-9]+)?|diskpart|fdisk|sfdisk|parted|wipefs|shred|format-volume|clear-disk|initialize-disk|remove-partition)( |$)|^(sudo +)?dd .*of=/dev/|^format(\.com)? +[a-z]:|>+ */dev/(sd|nvme|hd|disk)|^cipher +/w|^vssadmin +delete' "$seg"; then
      block "a disk, partition, format or wipe operation: '$seg' ($where)" \
        "these destroy data outside the repository (floor invariant)" "this is never an agent task; report BLOCKED-ON with the human as required owner"
    fi

    # Rule 6: destructive AWS CLI calls
    if m '(^| )aws( |$)' "$seg"; then
      for tok in $seg; do
        if [[ $tok =~ ^([a-z0-9]+-)*(delete|terminate|remove|purge|deregister|destroy)(-[a-z0-9]+)*$ ]]; then
          block "destructive AWS operation '$tok': '$seg' ($where)" \
            "delete/terminate/remove/purge/deregister operations on AWS resources are denied for agents (floor invariant; covers S3, S3 Vectors, DynamoDB, Neptune, ECR, EMR and all other services)" \
            "if a resource must be removed, change Terraform and produce a plan (infra-engineer), then ask the human to apply it; for data recovery use /incident"
        fi
      done
      if m '(^| )s3 +(rb|rm|mv)( |$)|(^| )s3 +sync( .*)? --delete( |$)|(^| )s3api +put-bucket-lifecycle' "$seg"; then
        block "destructive S3 operation: '$seg' ($where)" \
          "s3 rb (bucket removal), s3 rm (including --recursive), s3 mv and s3 sync --delete destroy stored objects (floor invariant)" \
          "copy without deleting ('aws s3 cp' / 'aws s3 sync' without --delete) or ask the human"
      fi
      if m '(^| )kms +(schedule-key-deletion|disable-key|put-key-policy|disable-key-rotation)( |$)' "$seg"; then
        block "KMS key deletion or disablement: '$seg' ($where)" \
          "scheduling key deletion or disabling a key can make encrypted data permanently unreadable" \
          "change the key through Terraform plan and human apply"
      fi
      if m '(^| )(iam|sso-admin|identitystore|organizations) +(create|delete|put|attach|detach|update|add|remove|tag|untag|upload|set|change|reset|enable|disable|deactivate|resync)-' "$seg"; then
        block "IAM / identity mutation: '$seg' ($where)" \
          "IAM mutation is a security change and is denied for agents (floor invariant)" \
          "express the change in Terraform (infra-engineer), produce a plan, and escalate to the human as a security change"
      fi
      if m '(^| )emr +(terminate-clusters|modify-instance-groups|modify-instance-fleet|add-instance-groups|add-instance-fleet|put-managed-scaling-policy|put-auto-scaling-policy|modify-cluster|set-termination-protection|create-cluster|run-job-flow)( |$)|(^| )autoscaling +(set-desired-capacity|update-auto-scaling-group)( |$)' "$seg"; then
        block "EMR / Auto Scaling termination or scale change: '$seg' ($where)" \
          "terminating clusters and changing cluster or fleet size are unreviewed expensive scale changes" \
          "write the requested change and its cost estimate into your report as BLOCKED-ON; the human reviews it and runs it or approves a Terraform change"
      fi
      if m '(^| )secretsmanager +(get-secret-value|batch-get-secret-value)( |$)|(^| )ssm +get-parameters?(-by-path)?( .*)? --with-decryption|(^| )kms +decrypt( |$)|(^| )configure +(get|export-credentials)( |$)' "$seg"; then
        block "reading a secret value through the AWS CLI: '$seg' ($where)" \
          "secrets are read only by the running application through Secrets Manager, never printed into an agent session (floor invariant)" \
          "reference the secret by its ARN or name in config and let the application resolve it at runtime"
      fi
    fi
  done <<< "$segs"

  # Rule 5: remote script into a shell
  if m '(curl|wget|iwr|irm|invoke-webrequest|invoke-restmethod)( [^|]*)?\| *(sudo +)?(sh|bash|zsh|ksh|dash|fish|python[0-9.]*|node|perl|ruby|php|pwsh|powershell|iex|invoke-expression|source)( |$)|(sh|bash|zsh|source|\.) +<\( *(curl|wget)|(iex|invoke-expression)[ (]+.*(iwr|irm|invoke-webrequest|invoke-restmethod|downloadstring|net\.webclient)|(sh|bash|zsh) +-c +.*\$\( *(curl|wget)' "$flat$norm"; then
    block "piping or substituting a remote download into a shell or interpreter ($where)" \
      "it executes unreviewed remote code (floor invariant)" \
      "download the file, inspect it, and ask the human to approve it; dependencies come through sbt or pinned tooling"
  fi
  if m '(^| )(aws-nuke|cloud-nuke)( |$)' "$norm" || \
     { m '(boto3|aws-sdk|@aws-sdk|awssdk|software\.amazon)' "$norm" && m '(delete|terminate|remove|purge|deregister)[a-z_]*[ ]*\(' "$norm"; }; then
    block "destructive AWS SDK or nuke-tool call ($where)" \
      "destructive AWS SDK operations are denied just like CLI ones (floor invariant)" \
      "change Terraform and request a plan review, or report BLOCKED-ON with the human as required owner"
  fi

  # Rule 8 (scripts): a script the command executes must not mention the test marker,
  # unless it is this repository's own .claude/hooks/verify-tests-ran.sh.
  if [ "$kind" = script ] && m 'last-test-run' "$(printf '%s' "$flat" | tr '\\' '/')" && \
     [ "$(printf '%s' "$CUR_SCRIPT" | tr 'A-Z' 'a-z')" != "$root_lc/.claude/hooks/verify-tests-ran.sh" ]; then
    block "executing a script that references .claude/.last-test-run ($where)" \
      "the test marker is written only by .claude/hooks/verify-tests-ran.sh; any other script that writes, copies or deletes it would defeat the Stop hook" \
      "run 'bash .claude/hooks/verify-tests-ran.sh run' from the repository root"
  fi

  [ "$kind" = full ] || return 0

  # Rule 7: shell reads of secrets. Checked on $norm and on $slash (Windows
  # backslashes turned into '/', so C:\Users\me\.aws\credentials is caught).
  local slash=${flat//\\//}; slash=${slash//\"/}; slash=${slash//\'/}
  local RE7='(^|[ /=<:])\.env(\.[a-z0-9_.-]+|rc)?( |$|[;|&)>])|\.aws/(credentials|sso/cache)|(^|[ /])id_(rsa|dsa|ecdsa|ed25519)|\.(pem|p12|pfx|jks|keystore|ppk|key)( |$|[;|&)>])|\.git-credentials|(^|[ /])[._]netrc|\.docker/config\.json|gh/hosts\.yml|\.kube/config|\.tfstate|credentials\.tfrc|(^| )printenv( |$)|(^|[;&|] *)(env|set) *($|[;&|>])|/proc/[^ ]*/environ|aws_secret_access_key|aws_session_token|(get-childitem|gci|ls|dir) +env:|git +credential|credential-manager'
  if m "$RE7" "$norm" || m "$RE7" "$slash"; then
    block "a shell command that reads or exposes secrets, .env files, credentials or private keys" \
      "secret reads are denied (floor invariant); secrets come only from Secrets Manager or approved local placeholder files" \
      "use committed placeholder files with dummy values (for example local.env.example inside your own artifact paths) or reference the secret by name; ask the human if a real credential is needed"
  fi

  # Rule 8: constitutional files and the test marker
  prot=$(printf '%s' "$flat" | tr '\\' '/')
  if m 'last-test-run' "$prot"; then
    block "a shell command that references .claude/.last-test-run" \
      "the test marker is written only by .claude/hooks/verify-tests-ran.sh after it observes a successful 'sbt check'; touching, writing, copying or deleting it by hand would defeat the Stop hook" \
      "run 'bash .claude/hooks/verify-tests-ran.sh run' from the repository root; it runs 'sbt check' and records the marker itself"
  fi
  # Rule 8b: the test hook may be executed with arguments only as the exact sanctioned
  # command, from the repository root, with nothing before or after it. This keeps
  # BASH_ENV=, exported functions, wrappers, other working directories and other
  # copies of the script out of the run that writes the marker.
  if m 'verify-tests-ran\.sh[^ ;&|<>]* +[^ ;&|<>]' "$prot"; then
    if ! m '^bash \.claude/hooks/verify-tests-ran\.sh run$' "$(printf '%s' "$prot" | sed -E 's/^ +//; s/ +$//')" || \
       [ "$(printf '%s' "${cwd%/}" | tr 'A-Z' 'a-z')" != "${root_lc%/}" ]; then
      block "executing .claude/hooks/verify-tests-ran.sh in a form other than the sanctioned one: '$flat'" \
        "the run that writes the test marker must not be influenced by environment assignments, wrappers, another working directory or another copy of the script (fail closed)" \
        "run exactly 'bash .claude/hooks/verify-tests-ran.sh run' as its own Bash call; if your shell is elsewhere, first run 'cd <repository root>' as a separate call; to read the script use the Read or Grep tool"
    fi
  fi
  local P='(\.claude/(hooks|settings[a-z.]*|agents|commands)|claude\.md|\.mcp\.json|docs/agents\.md)'
  while IFS= read -r seg; do
    seg=${seg//\\//}
    strip_prefix "$seg"; seg=$SEG
    m "$P" "$seg" || continue
    first=${seg%% *}
    if m '^chmod +(\+x|u\+x|a\+x|0?755)( +[^ ]*\.claude/hooks/[a-z0-9_.-]+\.sh)+ *$' "$seg"; then continue; fi
    if m '^(sudo +)?(rm|mv|cp|ln|truncate|tee|dd|touch|install|rsync|unlink|chmod|chown|chattr|attrib|icacls|remove-item|ri|del|erase|move-item|copy-item|set-content|add-content|out-file|new-item|rename-item|clear-content)( |$)' "$seg" || \
       m '(^| )sed( .*)? -[a-z]*i|(^| )perl( .*)? -[a-z]*i|>+ *[^ ]*'"$P"'|(^| )git( .*)? (checkout|restore|rm|mv|stash|clean|reset|apply|am)( |$)' "$seg" || \
       { m '(^| )(python[0-9.]*|node|perl|ruby|pwsh|powershell)( |$)' "$seg" && m '(open\(|writefile|write_text|unlink|remove|rename|set-content|out-file)' "$seg"; }; then
      block "a shell command that modifies a constitutional file: '$seg'" \
        "CLAUDE.md, docs/agents.md, .mcp.json and .claude/{agents,hooks,commands,settings*} change only through factory-engineer edits (Write/Edit tools) followed by human ratification" \
        "if you are factory-engineer use the Write or Edit tool; anyone else must route the change to factory-engineer through the orchestrator"
    fi
  done <<< "$(printf '%s\n' "$lc" | sed -E 's/(\|\||&&|;|\||&|\$\(|\(|\)|`)/\n/g' | tr -d "\"'" | tr -s ' ' | sed -E 's/^[[:space:]]+//' | grep -v '^$')"
  return 0
}

# --- scripts executed by the command --------------------------------------------

resolve_file() { # resolve a path token relative to cwd, then repo root
  local f=$1
  f=$(to_unix_path "$f")
  case "$f" in
    /*) [ -f "$f" ] && { printf '%s' "$f"; return 0; } ;;
    *) for base in "$cwd" "$root" "$PWD"; do
         [ -f "$base/$f" ] && { printf '%s' "$base/$f"; return 0; }
       done ;;
  esac
  return 1
}

scan_scripts() { # scan_scripts <text> <depth>
  local text=$1 depth=$2 seg tok first path content segs
  [ "$depth" -le 3 ] || block "a chain of nested scripts deeper than 3 levels" \
    "the guard cannot inspect it fully (fail closed)" "run the inner script directly so it can be inspected"
  segs=$(printf '%s\n' "$text" | tr -d "\"'" | sed -E 's/(\|\||&&|;|\||&|\$\(|\(|\)|`)/\n/g' | sed -E 's/^[[:space:]]+//' | grep -v '^$')
  while IFS= read -r seg; do
    [ -n "$seg" ] || continue
    strip_prefix "$seg"; seg=$SEG
    first=${seg%% *}
    # 'bash -n file' / 'sh -n file' only parses the file; it executes nothing
    if [[ $seg =~ ^(bash|sh)\ +-n(\ |$) ]]; then continue; fi
    case "$first" in
      make|gmake|mingw32-make)
        for path in "$cwd/Makefile" "$cwd/makefile" "$cwd/GNUmakefile"; do
          if [ -f "$path" ]; then
            [ -r "$path" ] || block "make" "the Makefile could not be read for inspection (fail closed)" "ask the human"
            case "$SCANNED" in *" $path "*) continue ;; esac
            SCANNED="$SCANNED$path "
            content=$(grep -v '^[[:space:]]*#' "$path"; true)
            CUR_SCRIPT=$path
            check_text "$content" "Makefile $path" script
            scan_scripts "$content" $((depth + 1))
          fi
        done
        continue ;;
    esac
    for tok in $seg; do
      case "$tok" in
        *=*) continue ;;            # an assignment such as G=path/x.sh executes nothing
        *.sh|*.bash|*.ps1) ;;
        *) continue ;;
      esac
      case "$first" in
        bash|sh|zsh|dash|ksh|source|.|pwsh|powershell|pwsh.exe|powershell.exe|exec|nohup|env|time|xargs|sudo) ;;
        *) [ "$tok" = "$first" ] || continue ;;
      esac
      path=$(resolve_file "$tok") || block "executing script '$tok'" \
        "the guard could not find the script to inspect it for denied operations (fail closed)" \
        "invoke the script with a path relative to the repository root, for example 'bash scripts/smoke/check.sh'"
      [ -r "$path" ] || block "executing script '$tok'" "the script could not be read for inspection (fail closed)" "ask the human"
      case "$SCANNED" in *" $path "*) continue ;; esac   # each file is inspected once
      SCANNED="$SCANNED$path "
      content=$(grep -v '^[[:space:]]*#' "$path"; true)   # full-line comments are not executed
      CUR_SCRIPT=$path
      check_text "$content" "inside script $tok" script
      scan_scripts "$content" $((depth + 1))
    done
  done <<< "$segs"
}

SCANNED=" "
CUR_SCRIPT=""
check_text "$raw" "command" full
[ "$tool_name" = Bash ] && scan_scripts "$raw" 1
exit 0
