# Phase 11b routing: factory-engineer proposal for the backgrounded sbt check marker problem (NOT APPLIED, pending ratification)

factory-engineer, delivered 2026-11-26T06:00:32.708Z (UTC). Transcribed: extracted mechanically from the agent's SubagentHandback call in the Phase 11b session transcript, and reproduced exactly between the rules below. Not byte-verified against an agent-written original; the agent wrote no file. SHA-256 of the body (UTF-8, between the rules, excluding the newline after each rule): `e643d2cdd3a008f8dd88c07c9be00da7eaac26fdfeb4969ce07f89cb915aa6b4`.

---
## Factory-engineer report: Phase 11b, test-marker problem with backgrounded `sbt check` (proposal only)

I wrote and edited nothing. No sbt was run. I used only Read, Grep, Glob and read-only Bash. Not BLOCKED-ON: I could make the proposal without writing anything. The diffs below are hand-written against the current HEAD content. Run `git apply --check` on them after ratification.

The short version: the Stop hook only records a pass when it sees the sbt output, and a backgrounded command never shows it. My recommendation is that agents run `bash .claude/hooks/verify-tests-ran.sh run` themselves. That script writes the marker on its own, so it works in the background. A guard rule pins the exact form of that command.

### 1. Request
Find the root cause of the stale marker that Stop and SubagentStop reject after a long `sbt check` is moved to the background. Propose designs that keep the anti-forgery properties, give the exact diff for the recommended one plus any CLAUDE.md and docs/agents.md section 10 changes, and apply nothing.

### Root cause (file:line)
1. **The only recorder is a PostToolUse(Bash) observer** (`.claude/settings.json:177-185`). It fires once, when the tool call returns. When the harness moves a call to the background after about 180 s, the call returns early and the payload carries a background notice, not sbt output.
   - `verify-tests-ran.sh:111` requires `[success]` in the payload, so it exits 0 without writing anything, and says nothing about why.
   - No hook in settings.json runs when a background task finishes. I could not verify whether the harness offers such an event.
2. **Raising the timeout does not help.** The Bash tool timeout tops out at 600 000 ms (10 min), and a full check takes 15 to 16 min. `.claude/settings.json` has no setting that controls the move to the background.
3. **The one path that works is described as human-only.**
   - `verify-tests-ran.sh:6` says "Run by a human in a normal terminal".
   - `:54` says "started from a terminal".
   - `:175` says "Or run in a normal terminal".
   - spark-engineer declined to use it for this reason (`repair-r1-spark-engineer.md` section 8, line 59).
   - `run` writes the marker itself (`:220-230`), so being moved to the background does not matter. That is why only `final-verify-run.log` recorded one.
4. **The Stop message makes a promise that is false for long runs.** `verify-tests-ran.sh:172-174` says "The marker is written automatically when the hook sees that command succeed." Agents follow it and loop. The orchestrator's own Stop hook (`settings.json:187-195`) loops the same way.
5. **Existing forgery gap, found while checking the properties.**
   - Guard rule 8 (`guard-dangerous.sh:263-269`, the marker rule) runs only for commands typed directly. For the contents of scripts that a command executes, `check_text` returns early at `:251`.
   - The fingerprint (`verify-tests-ran.sh:83-93`) is just HEAD plus git blob hashes, so anyone with git can recompute it. It stops reuse of a stale result, but it does not stop deliberate forgery.
   - So an agent could Write a script that writes the marker and then run it. My design closes the literal-string case of this.

### Designs
**A (recommended): `run` becomes the approved way for agents to run tests, with the guard pinning its form.**
- Agents run exactly `bash .claude/hooks/verify-tests-ran.sh run` from the repo root, as its own Bash call. The script runs sbt and writes the marker itself, so moving to the background does no harm.
- Hardening:
  - New guard rule 8b: if `verify-tests-ran.sh` is executed with any argument, the whole command must be exactly that form, with the working directory at the repo root. This keeps out `BASH_ENV=`, `env` and other wrappers, a `cd` into a copy of the script, and extra segments.
  - The guard's marker rule is extended to scripts the command executes, except this repo's own `verify-tests-ran.sh`.
  - The hook drops inherited shell functions and aliases.
  - sbt is called by its resolved path from `type -P`.
  - The marker records the run start time, to help diagnose slow runs.
- Properties kept:
  - The content fingerprint is unchanged.
  - The marker is written only by the hook script. Write/Edit deny rules stay, and the guard's marker rule gets stronger.
  - It fails closed: no marker on non-zero exit, no success line, an error marker, a missing sbt, or a fingerprint that changed during the run.
- Trade-offs:
  - Benign shell reads such as `grep x .claude/hooks/verify-tests-ran.sh other.sh` are blocked. Use the Read or Grep tools instead.
  - No `cd` prefix is allowed. An agent first runs `cd <root>` as a separate call.
  - A permission prompt appears unless the optional allow rule (Part 2) is ratified.
  - The agent must wait for the background run to finish. I did not verify whether a background task survives the subagent ending.
- Remaining forgery risk:
  - A shadowed `sbt`, `bash` or `git` on PATH (this risk already exists).
  - `BASH_ENV` set in the user's shell profile.
  - Marker writes that are deliberately obfuscated in a script, for example a filename built from pieces.
  - Editing a file and reverting it while the run is in progress.

**B (not recommended): a record step that reads the background task's output file.**
- It would keep `sbt check` as the literal command.
- But it needs the undocumented background payload format: the task id and output path, such as `...\tasks\b1x83qiei.output` cited in the spark report.
- It needs a new pending-state file linking task, command and fingerprint, which would also have to be protected.
- It would trust an output file in a temp directory that any agent with Write can create, so forging `[success]` takes one Write.
- The exit status is not reliably recoverable from the file.
- Forgery risk is higher and it is fragile.

### 3. Constitutional diff (Part 1, recommended; NOT applied)
```diff
--- a/.claude/hooks/verify-tests-ran.sh
+++ b/.claude/hooks/verify-tests-ran.sh
@@ -3,9 +3,14 @@
 #
 # ScholarChain test-stop hook (floor invariant: test-stop hook), three modes.
 #
-#   run     Run by a human in a normal terminal. Runs the real 'sbt check' from the
-#           repository root and writes the marker only if sbt exits 0, the output
-#           shows sbt success and no error marker, and the source fingerprint is
-#           unchanged between start and end of the run. Same marker format as record.
+#   run     The sanctioned way to run the repository test command, for a human in a
+#           terminal or for an agent through the Bash tool. Agents must use exactly
+#           'bash .claude/hooks/verify-tests-ran.sh run' from the repository root
+#           (guard-dangerous.sh rule 8b enforces the form). Runs the real 'sbt check'
+#           and writes the marker only if sbt exits 0, the output shows sbt success
+#           and no error marker, and the source fingerprint is unchanged between
+#           start and end of the run. The marker is written by this script, not by
+#           an observer hook, so it still works when the harness moves the command
+#           to the background. Same marker format as record plus run-started-utc.
 #
 #   record  PostToolUse(Bash). If the Bash command that just ran was exactly the
@@ -13,5 +18,8 @@
 #           'cd <dir> &&', optionally with sbt flags or a leading 'clean') AND its
 #           output shows sbt success and no sbt error, write .claude/.last-test-run
 #           containing a fingerprint of the current source state. Never blocks.
+#           A command the harness moves to the background (longer than about
+#           180 s, which includes every full 'sbt check' today) reaches this hook
+#           without sbt output, so it records nothing; use 'run' instead.
 #
 #   check   Stop and SubagentStop. If any source file differs from HEAD (modified,
@@ -30,4 +38,8 @@
 #     changed source file), so touching or back-dating the file does not satisfy
 #     the check; it must match the exact source content that was tested;
 #   - guard-dangerous.sh blocks every Bash command that mentions the marker;
+#     it also blocks executed scripts that mention it (except this file), and
+#     rule 8b lets an agent execute this file with arguments only as the exact
+#     command 'bash .claude/hooks/verify-tests-ran.sh run' from the repository
+#     root (no BASH_ENV= or other prefix, no wrapper, no other segment);
 #   - settings.json denies Write/Edit of the marker.
@@ -37,3 +49,6 @@
 export LC_ALL=C   # byte-oriented, predictable and fast matching under Git Bash
+# Defence in depth: drop inherited shell functions and aliases (for example an
+# exported 'sbt' or 'git' function) so that only executables on PATH are used.
+builtin unset -f $(builtin compgen -A function) 2>/dev/null; builtin unalias -a 2>/dev/null
 TEST_CMD="sbt check"
 MARKER_REL=".claude/.last-test-run"
@@ -53,3 +68,3 @@
 if [ "$mode" = run ]; then
-  payload=""   # run mode is started from a terminal: do not wait for hook JSON on stdin
+  payload=""   # run mode is not a hook: never wait for hook JSON on stdin
 else
@@ -169,9 +184,10 @@
     "  Why: $reason" \
     "  Changed source files ($total, first 10 shown):" \
     "$list" \
-    "  What to do instead: run exactly this from the repository root:" \
-    "      $TEST_CMD" \
-    "  The marker is written automatically when the hook sees that command succeed. Do not create, touch or edit $MARKER_REL. If tests fail, fix them inside your own artifacts, or state BLOCKED-ON with evidence and the required owner." \
-    "  Or run in a normal terminal: bash .claude/hooks/verify-tests-ran.sh run" \
+    "  What to do instead: run exactly this command with the Bash tool, from the repository root, as its own call:" \
+    "      bash .claude/hooks/verify-tests-ran.sh run" \
+    "  It runs '$TEST_CMD' and writes the marker itself if the check passes and no source file changed during the run. The harness may move it to the background (a full check takes about 15 minutes); wait for it to finish, start no other sbt meanwhile, and edit no source file until it ends." \
+    "  Do not create, touch or edit $MARKER_REL. If tests fail, fix them inside your own artifacts, or state BLOCKED-ON with evidence and the required owner." \
+    "  A plain foreground '$TEST_CMD' is still recorded only if it finishes before the harness moves it to the background." \
     ${extra:+"$extra"}
   ;;
@@ -179,17 +195,24 @@
 run)
-  # Human-run (normal terminal) alternative to record: runs the real test command
-  # from the repository root and writes the marker only if sbt exits 0, the output
-  # shows sbt success and no error marker, and the source fingerprint is the same
-  # before and after the run. The marker is written only by this script.
+  # Sanctioned test run (human terminal or agent Bash tool, exact form enforced by
+  # guard rule 8b): runs the real test command from the repository root and writes
+  # the marker only if sbt exits 0, the output shows sbt success and no error
+  # marker, and the source fingerprint is the same before and after the run. The
+  # marker is written only by this script.
   if [ "$repo_ok" != 1 ]; then
     echo "verify-tests-ran run: cannot open the git repository; no marker written." >&2
     exit 1
   fi
+  sbt_bin=$(type -P sbt 2>/dev/null)
+  if [ -z "$sbt_bin" ]; then
+    echo "verify-tests-ran run: no sbt executable on PATH; no marker written." >&2
+    exit 1
+  fi
   fp_before=$(fingerprint "$(changed_sources)") || fp_before=""
   if [ -z "$fp_before" ]; then
     echo "verify-tests-ran run: cannot compute the source fingerprint; no marker written." >&2
     exit 1
   fi
   out=$(mktemp 2>/dev/null) || { echo "verify-tests-ran run: mktemp failed; no marker written." >&2; exit 1; }
-  sbt check 2>&1 </dev/null | tee "$out"
+  started=$(date -u +%Y-%m-%dT%H:%M:%SZ)
+  "$sbt_bin" check 2>&1 </dev/null | tee "$out"
   rc=${PIPESTATUS[0]}
@@ -222,6 +245,7 @@
   {
     printf 'recorded-by=.claude/hooks/verify-tests-ran.sh run\n'
     printf 'test-command=%s\n' "$TEST_CMD"
     printf 'observed-command=%s\n' "$TEST_CMD"
+    printf 'run-started-utc=%s\n' "$started"
     printf 'recorded-utc=%s\n' "$(date -u +%Y-%m-%dT%H:%M:%SZ)"
     printf 'head=%s\n' "$(git rev-parse -q --verify HEAD 2>/dev/null || echo none)"
--- a/.claude/hooks/guard-dangerous.sh
+++ b/.claude/hooks/guard-dangerous.sh
@@ -248,4 +248,13 @@
       "change Terraform and request a plan review, or report BLOCKED-ON with the human as required owner"
   fi
 
+  # Rule 8 (scripts): a script the command executes must not mention the test marker,
+  # unless it is this repository's own .claude/hooks/verify-tests-ran.sh.
+  if [ "$kind" = script ] && m 'last-test-run' "$(printf '%s' "$flat" | tr '\\' '/')" && \
+     [ "$(printf '%s' "$CUR_SCRIPT" | tr 'A-Z' 'a-z')" != "$root_lc/.claude/hooks/verify-tests-ran.sh" ]; then
+    block "executing a script that references .claude/.last-test-run ($where)" \
+      "the test marker is written only by .claude/hooks/verify-tests-ran.sh; any other script that writes, copies or deletes it would defeat the Stop hook" \
+      "run 'bash .claude/hooks/verify-tests-ran.sh run' from the repository root"
+  fi
+
   [ "$kind" = full ] || return 0
@@ -265,6 +274,18 @@
   if m 'last-test-run' "$prot"; then
     block "a shell command that references .claude/.last-test-run" \
       "the test marker is written only by .claude/hooks/verify-tests-ran.sh after it observes a successful 'sbt check'; touching, writing, copying or deleting it by hand would defeat the Stop hook" \
-      "run 'sbt check' from the repository root; the hook records the marker automatically"
+      "run 'bash .claude/hooks/verify-tests-ran.sh run' from the repository root; it runs 'sbt check' and records the marker itself"
   fi
+  # Rule 8b: the test hook may be executed with arguments only as the exact sanctioned
+  # command, from the repository root, with nothing before or after it. This keeps
+  # BASH_ENV=, exported functions, wrappers, other working directories and other
+  # copies of the script out of the run that writes the marker.
+  if m 'verify-tests-ran\.sh[^ ;&|<>]* +[^ ;&|<>]' "$prot"; then
+    if ! m '^bash \.claude/hooks/verify-tests-ran\.sh run$' "$(printf '%s' "$prot" | sed -E 's/^ +//; s/ +$//')" || \
+       [ "$(printf '%s' "${cwd%/}" | tr 'A-Z' 'a-z')" != "${root_lc%/}" ]; then
+      block "executing .claude/hooks/verify-tests-ran.sh in a form other than the sanctioned one: '$flat'" \
+        "the run that writes the test marker must not be influenced by environment assignments, wrappers, another working directory or another copy of the script (fail closed)" \
+        "run exactly 'bash .claude/hooks/verify-tests-ran.sh run' as its own Bash call; if your shell is elsewhere, first run 'cd <repository root>' as a separate call; to read the script use the Read or Grep tool"
+    fi
+  fi
   local P='(\.claude/(hooks|settings[a-z.]*|agents|commands)|claude\.md|\.mcp\.json|docs/agents\.md)'
@@ -319,4 +342,5 @@
             SCANNED="$SCANNED$path "
             content=$(grep -v '^[[:space:]]*#' "$path"; true)
+            CUR_SCRIPT=$path
             check_text "$content" "Makefile $path" script
             scan_scripts "$content" $((depth + 1))
@@ -341,5 +365,6 @@
       case "$SCANNED" in *" $path "*) continue ;; esac   # each file is inspected once
       SCANNED="$SCANNED$path "
       content=$(grep -v '^[[:space:]]*#' "$path"; true)   # full-line comments are not executed
+      CUR_SCRIPT=$path
       check_text "$content" "inside script $tok" script
       scan_scripts "$content" $((depth + 1))
@@ -350,2 +375,3 @@
 SCANNED=" "
+CUR_SCRIPT=""
 check_text "$raw" "command" full
```

### 4. CLAUDE.md and docs/agents.md changes (Part 1; NOT applied)
```diff
--- a/CLAUDE.md
+++ b/CLAUDE.md
@@ -28,3 +28,4 @@
 - `sbt check` is the repository definition of done. It must pass at the repository root before any agent reports implementation work as complete. The `check` command alias is defined in the sbt build by build-engineer, and it must cover formatting checks, compilation of every module, and all tests.
-- The Stop hook enforces this. After any source change, completion is refused until the hook has observed a successful `sbt check` against the exact current source content.
+- The Stop hook enforces this. After any source change, completion is refused until a successful `sbt check` has been recorded against the exact current source content.
+- Run the check as exactly `bash .claude/hooks/verify-tests-ran.sh run`, from the repository root, as its own Bash call. It runs `sbt check` and records the result itself. A full check takes about 15 minutes, and the harness moves any Bash command longer than about 180 s to the background: wait for it to finish, start no other sbt, and edit no source file until it ends. A plain `sbt check` is not recorded once it has been moved to the background.
 - Every behavior change needs a feature test that fails without the change and passes with it. A change without such a test is not done.
--- a/docs/agents.md
+++ b/docs/agents.md
@@ -14 +14 @@
-6. Tests must run before an agent reports implementation complete. The repository test command is `sbt check`, and the Stop hook enforces it.
+6. Tests must run before an agent reports implementation complete. The repository test command is `sbt check`. Agents run it as `bash .claude/hooks/verify-tests-ran.sh run` (see section 10), and the Stop hook enforces it.
@@ -166 +166 @@
-- PreToolUse `guard-dangerous.sh` runs on Bash and on `aws-api` `call_aws`. It fails closed, and it also inspects local scripts and Makefiles that a command executes.
+- PreToolUse `guard-dangerous.sh` runs on Bash and on `aws-api` `call_aws`. It fails closed, and it also inspects local scripts and Makefiles that a command executes. A script that a command executes may not mention the test marker unless it is `.claude/hooks/verify-tests-ran.sh` itself. An agent may run `verify-tests-ran.sh` with arguments only as exactly `bash .claude/hooks/verify-tests-ran.sh run`, from the repository root, with nothing before or after it.
@@ -169 +169,2 @@
-- PostToolUse `verify-tests-ran.sh record` and Stop/SubagentStop `verify-tests-ran.sh check` refuse completion after source changes unless a successful `sbt check` was observed for the exact current source content.
+- `verify-tests-ran.sh run`, started by an agent or the human, runs `sbt check` and writes the marker itself only if sbt exits 0, the output shows success and no error, and the source fingerprint is the same at the start and end of the run. It still works when the harness moves the call to the background. PostToolUse `verify-tests-ran.sh record` still records a plain `sbt check` that finishes in the foreground.
+- Stop/SubagentStop `verify-tests-ran.sh check` refuses completion after source changes unless the marker's fingerprint matches the exact current source content.
@@ -175 +176,2 @@
-- The test marker proves that a command shaped like `sbt check` printed sbt success for the current content. It cannot prove that the `check` alias is meaningful, or that the `sbt` on `PATH` is genuine. Build review covers the alias.
+- The test marker proves that `sbt check` printed sbt success for the current content. It cannot prove that the `check` alias is meaningful, or that the `sbt`, `bash` or `git` on `PATH` is genuine, and it cannot see code that a user-profile `BASH_ENV` runs before the hook script starts. The content fingerprint can be recomputed by anyone with git, so it stops reuse of a stale result but not a deliberate forgery; the marker deny rules and the guard stop forgery, within the limits of the obfuscation bullet above. Build review covers the alias.
+- The harness moves any Bash command longer than about 180 s to the background, and the Bash tool timeout cannot exceed 10 minutes. A full `sbt check` takes about 15 minutes, so PostToolUse `record` never sees its output. Use `verify-tests-ran.sh run`.
```

**Part 2 (optional, separate amendment): an allow rule so the run needs no permission prompt**
```diff
--- a/.claude/settings.json
+++ b/.claude/settings.json
@@ -4,4 +4,5 @@
     "allow": [
       "Bash(sbt check)",
       "Bash(sbt clean check)",
+      "Bash(bash .claude/hooks/verify-tests-ran.sh run)",
       "Bash(sbt test)",
```
If ratified, also add this sentence to the docs/agents.md section 10 guard bullet: "`Bash(bash .claude/hooks/verify-tests-ran.sh run)` is pre-allowed in `permissions.allow`."

### 2. Authority basis
- **Part 1:** the ratified section 2 makes factory-engineer the owner of `.claude/hooks/*`, `CLAUDE.md` and `docs/agents.md`. The change was requested through orchestrator routing, matching draft `human-gate.md` condition 6 (line 189). It grants no new tool or ownership and only tightens the guard.
- **Part 2:** `NONE`. It removes a prompt for every agent with Bash, which widens autonomy. The ratified matrix (section 2 covers ownership only) does not grant this. It is proposed only as an amendment.

### 5. Privilege delta
- **All agents, tools:** unchanged.
- **Ownership:** unchanged.
- **Guard:** narrowed. It adds blocks for non-exact runs of the hook and for executed scripts that mention the marker.
- **Autonomy, Part 1:** unchanged. Agents could already run `run`; the orchestrator did in Phase 11b. Part 1 now documents it as the approved path.
- **Autonomy, Part 2:** widened (the prompt is removed), for every agent with Bash. Pending a matrix amendment.

### 6. Floor invariants (proposed resulting state)
1. **Dangerous-command guard: HOLDS.** All rules are unchanged, two blocks are added, and the registration at `settings.json:152-162` is unchanged.
2. **Test-stop hook: HOLDS.** The Stop and SubagentStop entries (`settings.json:187-206`) are unchanged. Check-mode logic (`verify-tests-ran.sh:132-159`) is unchanged; only the message text changes. The fingerprint match is still required.
3. **Formatter: HOLDS.** `settings.json:163-176` and `format-scala.sh` are untouched.
4. **Secret-read denial: HOLDS.** `settings.json:40-71` is untouched.
5. **Terraform apply and destroy: HOLDS.** `settings.json:77-91` and guard rule 1 are untouched.
6. **Destructive AWS: HOLDS.** `settings.json:100-148` and guard rule 6 are untouched.
7. **Force-push: HOLDS.** `settings.json:93-97` and guard rule 2 are untouched.

### 7. Audits (current state, plus the proposal)
- **Collision: PASS.**
  - There are 18 agent files and 5 commands with unique names. No hook event or matcher is added.
  - The Part 2 allow rule overlaps no deny rule.
- **Orphan: PASS.**
  - The 18 agent files match the 18 rows in section 2.
  - The 5 commands match section 8.
  - The 4 hook scripts are referenced from settings.json (`:158`, `:169`, `:173`, `:182`, `:192`, `:202`), and all exist.
  - All 4 MCP servers (github, aws-api, terraform, aws-docs) are used by code-reviewer, dependency-updater, incident-responder, infra-engineer and storage-engineer.
- **One-writer: PASS.** Unchanged. Every touched file has factory-engineer as its only writer.

### 8. Validation (baseline only; the proposal was not written, so it could not be validated)
- `bash -n` passes for all 4 `.claude/hooks/*.sh`.
- `git ls-files -s .claude/hooks` shows all 4 at mode 100755.
- `python -m json.tool` failed with exit 49 because Python is not installed. I used node instead: `JSON.parse(.claude/settings.json)` gives node-json-ok, and `.mcp.json` parses.
- All 18 agents have frontmatter with `name:` and an explicit `tools:`.
- `git status` shows no uncommitted change under `.claude/`, `CLAUDE.md`, `docs/agents.md` or `.mcp.json`.
- After ratification, run:
  - `git apply --check`
  - `bash -n` on both hooks
  - `type -P sbt` under Git Bash, to confirm it resolves on the human's machine
  - one `bash .claude/hooks/verify-tests-ran.sh run` from a subagent
  - negative guard probes: `BASH_ENV=x bash .claude/hooks/verify-tests-ran.sh run` and `cd /tmp && bash .claude/hooks/verify-tests-ran.sh run` should both block

### 9. Open issues for the human
1. **The 3 h 49 min run.**
   - The log starts at 18:56 local time. The first Spark heartbeat timeout (`final-verify-run.log:1520`, 22:39:52, "Cannot receive any reply from 127.0.0.1:64666 in 10000 milliseconds") comes about 5 minutes before the end at 22:45:16.
   - A long silent stall followed by a heartbeat timeout fits the machine sleeping, or a starved JVM, for example leftover background sbt JVMs from the agents' runs. This is a hypothesis only.
   - Suggest checking the Windows sleep logs for that window, and checking for orphan java or sbt processes before each `run`. The new `run-started-utc` field will help next time.
2. **Comment in `build.sbt`.** `build.sbt:143-145` says the Stop hook records the marker "when it observes the exact `sbt check` succeed". It goes stale with this change and is owned by build-engineer; route it through the orchestrator.
3. **Agent files.** 15 agent files say "Run `sbt check` from the repository root". They stay correct in substance, and CLAUDE.md now carries the how. Changing them is optional and not included here.
4. **Residual forgery risk.** Code run by an obfuscated script, a shadowed PATH, and a profile-level `BASH_ENV` remain. Only an OS-level sandbox could close these.
5. **Until ratification and a restart**, the current system stays in force. Each phase still ends with one human or orchestrator `verify-tests-ran.sh run`, as in condition 6.

### 10. Ratification status
PENDING HUMAN RATIFICATION. Part 1 and Part 2 are separate decisions, and a session restart is required.

Files referenced:
- C:\Users\kalvi\scholarchain\.claude\hooks\verify-tests-ran.sh
- C:\Users\kalvi\scholarchain\.claude\hooks\guard-dangerous.sh
- C:\Users\kalvi\scholarchain\.claude\settings.json
- C:\Users\kalvi\scholarchain\CLAUDE.md
- C:\Users\kalvi\scholarchain\docs\agents.md
- C:\Users\kalvi\scholarchain\docs\agent-runs\phase-11b\repair-r1-spark-engineer.md
- C:\Users\kalvi\scholarchain\docs\agent-runs\phase-11b\logs\final-verify-run.log
- C:\Users\kalvi\scholarchain\build.sbt
---
