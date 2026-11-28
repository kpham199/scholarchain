# domain-engineer a1bb1827f4b16e60d

- Agent id: a1bb1827f4b16e60d
- Agent type: domain-engineer
- Task description (meta.json): Core round: audit keys, ceilings, minors
- Start time (first prompt, UTC): 2026-11-27T08:01:57.967Z
- Final report time (UTC): 2026-11-27T08:13:09.981Z
- Commit(s) named in prompt: NOT FOUND (no "HEAD <sha>" in prompt)
- Number of returned reports (SubagentHandback calls): 1
- Source: subagents/agent-a1bb1827f4b16e60d.jsonl, last SubagentHandback message

## Prompt, first 40 lines (verbatim)

> ScholarChain, repo root C:\Users\kalvi\scholarchain, Phase 13b core round. Human-approved (2026-11-27). Edit only modules/core/**. Do NOT run sbt or any JVM (the orchestrator runs one `sbt check` after this batch; storage-engineer is concurrently editing modules/storage — do not touch it). If the PostToolUse formatter says scalafmt is not on PATH, format by hand to repo style. If SubagentStop refuses because the check hasn't run, say so and stop.
> 
> The core changes already in the working tree (uncommitted, `git diff modules/core`) are yours from earlier in 13b: model client config (`models.*`), spend caps (`limits.*`, `SpendCaps` in `Config.scala` ~lines 364-372, 569-622, 1264-1353), `ModelClientConfigSpec.scala`.
> 
> Tasks:
> 1. Audit config keys, following the existing DynamoDB table/TTL key pattern (`storage.ttl.querySessionSeconds`, `Config.scala` ~269-273, 502-509, 1005, 1100): add `storage.table.audit` / env `SCHOLARCHAIN_DYNAMO_TABLE_AUDIT` and `storage.ttl.auditSeconds` / env `SCHOLARCHAIN_DYNAMO_TTL_AUDIT_SECONDS`, with default TTL **2592000** (30 days) in `scholarchain-defaults.json`; validated positive. Storage's `Audit.scala:31-34` documents these exact names as requested from you. Follow how the other table names get their defaults/templates.
> 2. Tighten the spend-cap ceilings in `SpendCaps` to exactly: MaxModelCallsCeiling 600, MaxInputTokensCeiling 3_000_000, MaxOutputTokensCeiling 600_000, MaxEmbedTokensCeiling 50_000_000. Keep the current defaults (300 / 1.5M / 300k / 20M), which stay within the new ceilings. Update the comment that says the ceilings are "at least 10x the approved default" to match reality (ceilings are 2x / 2x / 2x / 2.5x the defaults). Caps are per process; the provider-side spend limit is the true hard cap — say so in the doc comment if not already.
> 3. Four minor findings from the code review of your earlier 13b work:
>    (a) the `pa-` credential-like pattern could reject a hyphenated legitimate label someday — FIX: narrow it so it cannot reject a hyphenated label while still catching the credential shape it targets.
>    (b) one weak negative test — FIX: find the negative test in ConfigContractSpec/ModelClientConfigSpec that would pass even if the check were removed and make it assert the specific error key/code.
>    (c) the API-key env-var name rule is a denylist, not an allowlist — FIX IF SMALL: require `^[A-Z][A-Z0-9_]{2,63}$` AND keep the existing denylist.
>    (d) endpoint strings are still required when bedrock is selected — FIX ONLY IF TRIVIAL; otherwise leave it and say so (it will be carried to the gate as an open MINOR).
>    If you cannot identify which code (a) or (b) refers to with confidence, say what you chose and why.
> 
> Every behavior change needs a feature test that fails without it (audit keys + default, each ceiling boundary at value and value+1, (a) hyphenated label accepted and credential shape still rejected, (c) lowercase/too-short/too-long names rejected).
> 
> Report (short): files changed; each item done / not done with reason; tests added and what each proves; anything carried open.

## Final returned message (verbatim)

<!-- BEGIN VERBATIM -->
1. **STATUS:** BLOCKED-ON. All edits are done, but `sbt check` has not been run. You told me not to run it, so nothing is tested yet. The work becomes COMPLETE once your single `bash .claude/hooks/verify-tests-ran.sh run` passes.

2. **REQUEST:** Phase 13b core round: audit config keys, tighter spend-cap ceilings, and review findings (a) to (d).

3. **FILES CHANGED:** all are inside modules/core.
- Modified: `C:\Users\kalvi\scholarchain\modules\core\src\main\scala\Config.scala`
- Modified: `C:\Users\kalvi\scholarchain\modules\core\src\main\resources\scholarchain-defaults.json`
- Modified: `C:\Users\kalvi\scholarchain\modules\core\src\test\scala\ConfigContractSpec.scala`
- Modified (untracked, from earlier in 13b): `C:\Users\kalvi\scholarchain\modules\core\src\test\scala\ModelClientConfigSpec.scala`
- Created: `C:\Users\kalvi\scholarchain\modules\core\src\test\scala\AuditTableConfigSpec.scala`

**Items:**
- **1. Audit keys: done, with one change from the requested pattern.**
  - Added `storage.table.audit` (env `SCHOLARCHAIN_DYNAMO_TABLE_AUDIT`) and `storage.ttl.auditSeconds` (env `SCHOLARCHAIN_DYNAMO_TTL_AUDIT_SECONDS`).
  - The TTL default is `2592000`, in the defaults file. It must be >= 1.
  - The table name is required and has no default, like the other table names. It must follow the DynamoDB name rule, and it must differ from any other `storage.table.*` name that is set.
  - Change from the pattern: I did not add the keys to `DynamoTables` or `storage()`. They are read only by a new `ConfigLoader.auditTable(cfg): Either[List[ValidationError], AuditTableSettings(tableName, ttlSeconds)]`. Making the table key required in `storage()` would have broken the full-config fixtures in `modules/rag` (RagFixtures), `tests/` (RagAdv) and `modules/storage` (StorageFixtures), none of which are mine. This is the same approach as `modelClients`, and it leaves `StorageSettings` unchanged.
  - Storage needs to call `ConfigLoader.auditTable` to feed `DynamoAuditStore`.
- **2. Ceilings: done.**
  - The ceilings are now 600 / 3_000_000 / 600_000 / 50_000_000. The defaults are unchanged.
  - The doc comment now says the ceilings are 2x / 2x / 2x / 2.5x the defaults, human-approved on 2026-11-27. It also says the caps are counted per process and are not a global limit, and that the spend limit set with each provider is the true hard cap.
- **(a) `pa-` pattern: done.**
  - A `pa-` token is now treated as a credential only if it also contains an upper-case letter or `_`. A lower-case hyphenated label (a-z, 0-9 and `-`, the repo's naming style) can therefore never be rejected. Mixed-case keys and the existing canaries are still caught. `sk-ant-` is unchanged.
  - Trade-off: an all-lower-case Voyage key would no longer be caught. I have not checked Voyage's key format against vendor docs (UNVERIFIED), and the doc comment says so.
- **(b) Weak negative test: done.**
  - I chose the `isLeft`-only assertion in ModelClientConfigSpec's "modelClients reads no aws, storage…" test. Its bad `limits.maxModelCalls` value made the loader return early, so the other four bad values were never checked, and removing any single check still passed.
  - That was the only `isLeft`-only negative test in the 13b work. The other one, at ConfigContractSpec:128, existed before 13b.
  - It now asserts the exact error code and the exact set of failing keys. A separate check covers the cap error.
- **(c) Env var name allowlist: done.** Names must match `[A-Z][A-Z0-9_]{2,63}`, and the `AWS_` / `SCHOLARCHAIN_` denylist still applies. I updated an existing test value from `_EXAMPLE_GEN_KEY_VAR_2` to `EXAMPLE_GEN_KEY_VAR_2`.
- **(d) Bedrock endpoint: done, because the fix was small.** An endpoint key is now read only when its provider is selected (new `Extract.strIf`). If voyage or anthropic is selected and its endpoint is missing, loading still fails with MissingRequired.

**Tests added:**
- **AuditTableConfigSpec:**
  - The env var names are as requested.
  - The TTL default is 2592000 and comes from the defaults layer.
  - Both keys load the same from the config file, env vars and overrides.
  - A missing table name gives MissingRequired, naming the env var.
  - A TTL of 0, a negative number, a non-integer or an Int overflow is rejected.
  - The table name rule holds at both edges: 3 and 255 characters are accepted, 2 and 256 are rejected.
  - The audit name must differ from each other table name.
  - Bad values in other keys do not affect `auditTable`.
  - A credential-shaped value is rejected and not echoed.
- **ConfigContractSpec:** the defaults file now contains exactly `storage.ttl.auditSeconds` = 2592000 and no other storage or aws key.
- **ModelClientConfigSpec:**
  - The ceilings are pinned to the new numbers.
  - Each ceiling is accepted at its value and rejected at value+1, using literal numbers, with the exact error code and key, through both `spendCaps` and `modelClients`. The defaults are exactly 1/2 of each ceiling (2/5 for embedding tokens).
  - Four lower-case hyphenated `pa-` labels are accepted in model IDs and endpoint paths (the old pattern rejected them).
  - Credential shapes are still rejected: the canary, a mixed-case token, an underscore token, and a token whose only capital is its last letter. They are not echoed. Tokens shorter than 16 characters, or glued to a preceding letter, are not treated as credentials.
  - Names that are lower case, mixed case, start with `_` or a digit, or are 1, 2, 65 or 128 characters long are rejected. 3 and 64 characters are accepted. The denylist still applies.
  - With bedrock selected and no endpoint keys, loading succeeds. With voyage or anthropic selected and no endpoint, it fails with MissingRequired on exactly that endpoint key.

4. **COMMANDS RUN:** only read-only git, grep, sed and awk checks, plus sed edits to Config.scala, all exit 0. One `python3` call failed because Python is not installed and changed nothing. No sbt or JVM was run.

5. **TESTS:** NOT RUN, as you instructed. The orchestrator's single `sbt check` is still pending. scalafmt is not on PATH, so the PostToolUse formatter reported "NOT formatted" on every edit. I formatted by hand to repo style: no new lines over 100 columns, and docstrings checked against greedy 100-column fill with a scratch awk script. If `scalafmtCheck` fails, one round of `sbt scalafmtAll` on modules/core should fix it.

6. **PROVENANCE:** based on the working tree at HEAD c14a61f plus the uncommitted 13b changes. The ceilings, the TTL default and the key names come from your task message. The names match the storage request in `modules/storage/src/main/scala/Audit.scala:31-34`.

7. **ROUTED OUT:**
- storage-engineer: wire `ConfigLoader.auditTable` into the audit store or loader, and update the "No core config key exists" comment in `Audit.scala:31-34`.
- infra-engineer: add `SCHOLARCHAIN_DYNAMO_TABLE_AUDIT` to the env map in `infra/terraform/main.tf`, next to the other table names on lines 50-54.

8. **BLOCKED-ON:** `sbt check` has not run (orchestrator). If SubagentStop refuses completion, that is the reason.

9. **RISKS AND FOLLOW-UPS:**
- These are contract changes for other modules: a stricter API key env var name rule, lower ceilings, and an endpoint now required only for the selected provider. I searched the other modules' sources and found no config value that the new rules reject. Storage's canary `pa-CANARYcanary…` is still rejected.
- The `pa-` narrowing assumes Voyage keys are mixed case (UNVERIFIED).
- Nothing is carried open as a MINOR.
<!-- END VERBATIM -->
