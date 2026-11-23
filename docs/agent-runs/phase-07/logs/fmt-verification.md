# sbt fmt verification (orchestrator, 2026-11-22)

- Command: `sbt -batch -no-colors fmt` (log: `fmt.log`), rc=0. "Reformatted 8 Scala sources", "Reformatted 5 Scala sources".
- Before fmt, the 35 changed or untracked .scala/.sbt files were copied to the scratchpad.
- 13 files changed bytes (all under modules/storage).
- `git diff --no-index -w` flagged 12 files, because it counts line re-wrapping as a change.
- With all whitespace removed (`tr -d '[:space:]'`), 5 files differed. A word-level diff showed only scaladoc `*` margins, parentheses split across lines, and one comment word moved to the next line.
- With all whitespace and `*` removed (`tr -d '[:space:]*'`), 0 of 35 files differ. Conclusion: fmt changed layout and doc-comment margins only.
- No committed .scala/.sbt file outside the snapshot was modified by fmt.
