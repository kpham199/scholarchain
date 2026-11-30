# Phase 17 afternoon report (orchestrator, 2026-11-29)

Time note: the order said "stop all new work by 16:30 local". When you told me to run the chain the clock already read about 19:05, so I treated your later message as the instruction and ran tasks 1 to 4 between 19:05 and about 20:30. Nothing is pushed. No aws, terraform, docker push or provider call was made. No sbt or java process is running at the end.

## Commits of this chain (oldest first)

| Commit | What |
|---|---|
| `f29a82a` | Evidence: your step 6 re-run at HEAD `b8adf9d` (second plan, `add=130`, no destructive or safety-reducing lines; plan sha256 `fb610743…471c`). No apply. |
| `73b2d51` | Task 2: the three open prep-script findings fixed (kept Neptune pair validated; dry run accepts a well-formed version; regression test for the PowerShell 5.1 array pitfall). Tests: Neptune 23/23, cost count 13/13. |
| `2c65d24` | Task 1: final report and demo polished; stale text removed; live-AWS sections now name the exact evidence files from the Sunday commands; README and deliverables drift fixed; `sunday-commands.md` added after a review (one MAJOR and eight smaller findings fixed). |
| `11081de` | Task 3: the second fresh-clone rehearsal, recorded as INCOMPLETE (below). |
| next | Task 4: the release manifest (last commit). Task 5 is this report. |

## Failed or skipped

- **Task 3, fresh-clone rehearsal at HEAD `2c65d24`: INCOMPLETE, neither pass nor fail.** Every gate before the build passed (constitution, json, hooks, shell syntax, dataset schema, terraform fmt, init and validate). The sbt step had two project summaries complete (375 and 64 succeeded, 0 failed) when Claude Code stopped the command for low system memory (free commit space was about 2.4 GB; Roblox Studio was likely the cause earlier). I did not restart it, as the stop notice says. I stopped the two sbt JVMs it left behind (they were mine). The earlier full rehearsal (`ba29d1f`, 2,183 tests) and the `sbt clean check` in the main repository still stand, and no Scala, build or module file changed since `ba29d1f`.
- **The clone was not removed.** An earlier `rm -rf` of a different path in this chain was refused by the removal safety check and I did not work around it. Remove the clone yourself: `rm -rf /c/Users/kalvi/sc2` (and the older `/c/Users/kalvi/fresh-scholarchain`, `needs-human.md` task 7).
- Nothing else failed. Open items unchanged: `needs-human.md` items 1 to 22.

## Commands for you

Rerun the rehearsal when memory is free (close Roblox Studio first; check `Get-Process java` shows nothing):
```
cd C:\Users\kalvi\sc2
bash scripts/check.sh
```
The Sunday sequence is in `docs/agent-runs/phase-17/sunday-commands.md` (commit-clean tree first; it needs a new plan at the HEAD you deploy from). Group 2 second run: `needs-human.md` item 18. The prep script's step 6 can be re-run at any HEAD:
```
powershell -NoProfile -ExecutionPolicy Bypass -File scripts\deploy\run-prep.ps1 -Only 6 -EmbeddingModelId voyage-4-lite -EmbeddingDimensions 1024 -GenerationModelId claude-haiku-5-5
```

## HEAD

This report is committed first. The release manifest is then generated at that commit (the second-to-last commit of the chain) and committed last, so the final HEAD is the manifest commit (`git log -2` shows both). The manifest names the commit it was generated from, so it cannot list itself.
