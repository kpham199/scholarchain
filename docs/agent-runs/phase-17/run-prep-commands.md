# Phase 17: run-prep.ps1 commands (dry run and real run)

Written by documentation-engineer from the repository files only. No command was run. No AWS or provider call was made. Line numbers cite the working tree on 2026-11-29. Anything not shown in a file is marked UNVERIFIED with the file and line that decided the best choice.

Script: `scripts/deploy/run-prep.ps1` (untracked at the time of writing, per git status).

## 1. Values to pass

| Parameter | Best choice | Source | Status |
|---|---|---|---|
| `-EmbeddingModelId` | `voyage-4-lite` | The code never fixes a model: `scholarchain-defaults.json` has no `models.embeddingModelId`, `models.embeddingDimensions` or `models.generationModelId` (its `models.*` keys are only provider, endpoint, key-env-var, timeout and retries, lines 9-16). `voyage-4-lite` is the only model name that code, tests and docs treat as the intended one: `modules/core/src/main/scala/Config.scala:622-623`, `modules/storage/src/main/scala/Embedders.scala:64`, `docs/data-lineage.md:88`, tests `VoyageEmbedderSpec.scala:64,91,163`, `ModelClientConfigSpec.scala:221,541`. | The name is UNVERIFIED against Voyage docs (Config.scala:623 and Embedders.scala:64 say so). No allowlist, no price table and no validation of the name exists. The only checks are the script's shape regex `^[A-Za-z0-9][A-Za-z0-9._:\-]{0,127}$` (`run-prep.ps1:104,626`) and a credential-shape canary in Config. Not found anywhere: `voyage-3.5-lite` appears only in the older `prep-commands.md:92,98,475`, marked UNVERIFIED there. Prefer `voyage-4-lite`. |
| `-EmbeddingDimensions` | `1024` | `Config.scala:622-623` and `Embedders.scala:64` ("Default dimension 1024 for voyage-4-lite is also UNVERIFIED"); test fixtures use 1024 (`ConfigContractSpec.scala:21`, `infra/terraform/tests/root.tftest.hcl:95`). | UNVERIFIED. Terraform accepts any integer 1..4096 (`infra/terraform/variables.tf:282-290`). Step 2 checks the real length (see section 5). |
| `-GenerationModelId` | `claude-haiku-5-5` (the human's choice) | The defaults file has none and Config.scala gives none (`run-prep.ps1:54-56`). Passes every check in the repo: the script regex (`run-prep.ps1:104,635`), the only code rule `AnthropicLlm.isHaikuClass` = the ID contains `haiku`, any case (`modules/services/src/main/scala/AnthropicLlm.scala:165-166,370-372`), and Terraform (`variables.tf:363-371` only requires it for `bedrock`). The core Config has no allowlist; it only rejects credential-shaped strings (`ModelClientConfigSpec.scala:565-581`). | Whether Anthropic serves this ID is UNVERIFIED (no file lists valid Anthropic IDs). |
| distance metric | `cosine` (not a parameter) | Hard-coded `run-prep.ps1:129`; Terraform accepts `cosine` or `euclidean` (`variables.tf:292-299`). No module code names a metric, so the index metric and the embedder are not cross-checked. | Whether cosine suits the Voyage model is UNVERIFIED. |

Vector length checks that exist in code: the embedder rejects a vector whose length is not `embeddingDimensions` (`Embedders.scala:78`), the load refuses embedder dimensions different from config (`modules/storage/src/main/scala/Vectors.scala:209-212`), and each record is rejected as `bad_dimensions` (`Vectors.scala:443-444`). The embedder sends `output_dimension` in the request (`Embedders.scala:192`).

## 2. Preconditions

1. Windows PowerShell 5.1 (`#Requires -Version 5.1`, `run-prep.ps1:1`), a normal terminal of your own. The script refuses inside an agent session: `CLAUDECODE=1` gives `REFUSED` and exit 3 (`run-prep.ps1:1405-1409`).
2. Start from the repository root, `C:\Users\kalvi\scholarchain`. The script finds the root from its own location (`:1413-1415`).
3. `infra/terraform` has no uncommitted or untracked change, otherwise `REFUSED` exit 3 (`:1441-1447`) and step 1 fails (`:677-690`).
4. Tools on PATH, even for the dry run (step 1 runs them locally, `:561-593`): `git`, `terraform` 1.10 or later, `jq`, `aws`, `bash` 4.4 or later (Git Bash is preferred, `:311-321`), and `curl.exe` 7.55 or later unless `-SkipProbe`. Docker is not needed by this script (docker build is step 8, not in this script, `:21`).
5. In THIS window set both keys, in the session only (names fixed at `:604-610`): `VOYAGE_API_KEY` and `ANTHROPIC_API_KEY`. Their values must never go in a file or on a command line. Step 1 throws if one is missing, including in a dry run (`:641-653`; `$probeRuns` is true unless `-SkipProbe`, and `$needAnthropic` is true whenever step 5 runs and `-SkipSecrets` is not given). A dry run therefore also needs both set; dummy values are enough only for the dry run. Set them without echoing, for example `$env:VOYAGE_API_KEY = Read-Host` is NOT advised (it echoes); use `$sec = Read-Host -AsSecureString` and convert, or paste into the window yourself.
6. No `TF_VAR_*`, `TF_CLI_ARGS*` or `TF_WORKSPACE` variable in the window (`:596-597`).
7. AWS credentials work through the default chain (`aws sts get-caller-identity` is called, `:667-669`). The script forces region `us-east-2` (`:106,660-662`). If you use a named profile, set `$env:AWS_PROFILE` first (UNVERIFIED: the script never clears it, so child `aws` processes inherit it; no line sets it).
8. For a real run: the AWS identity must be allowed to create an S3 bucket and three secrets (these are the only mutations, `:27-30`).

## 3. Commands

`-ExecutionPolicy Bypass` is needed unless your machine policy already allows unsigned local scripts. Windows PowerShell 5.1 on a client OS defaults to `Restricted` (UNVERIFIED: no file states your machine policy). The form that avoids changing policy, for this one process only:

DRY RUN (prints commands, no AWS call, no file written, no prompt; `run-prep.ps1:37-39`):

```
powershell -NoProfile -ExecutionPolicy Bypass -File scripts\deploy\run-prep.ps1 -DryRun -EmbeddingModelId voyage-4-lite -EmbeddingDimensions 1024 -GenerationModelId claude-haiku-5-5
```

REAL RUN:

```
powershell -NoProfile -ExecutionPolicy Bypass -File scripts\deploy\run-prep.ps1 -EmbeddingModelId voyage-4-lite -EmbeddingDimensions 1024 -GenerationModelId claude-haiku-5-5
```

No other parameter is required. The window variables the script sets for later steps (`SCHOLARCHAIN_BACKEND_CONFIG`, `SCHOLARCHAIN_LOCAL_TFVARS`, region) are set inside the child `powershell` process only, so they do not survive in your window; if you need them afterwards, run the script as `.\scripts\deploy\run-prep.ps1 ...` in the same window instead (needs a policy that allows it, or `Set-ExecutionPolicy -Scope Process Bypass` first). `run-prep.ps1:1397` says the window "still has" them, which is only true in that second form.

Optional switches: `-SkipProbe` (no Voyage call, dimensions then NOT verified, `:697-698`), `-SkipSecrets` (skip step 5; `:44-45`), `-ReuseExistingSecrets`, `-Force`, `-StartAt`, `-Only` (see section 7).

## 4. What the script asks you

Only one prompt, in a real run, step 4: `Read-Host -AsSecureString 'Email for budget and alarm notifications (input hidden, never printed)'` (`:541`). Why: it becomes `budget_notification_emails` and `alarm_emails` in `dev.local.tfvars` (`:954-955`). It is not asked in a dry run (`:517-522`), nor when the address is cached in `$global:ScPrepNotifyMail` from this session (`:523-529`) or already in the existing tfvars (`:530-539`). A bad shape re-asks with `That does not look like a plain ASCII email address. Try again (Ctrl+C to quit).` (`:552`). Nothing else is prompted.

## 5. Expected output (quote of the script's own formats)

Per step: `=== STEP {id}: {name} ===` (`:448`), then on success `{status} step {id}: {detail}` (`:463`); on failure `FAIL: {message}` (`:453`). Final table: `SUMMARY` header (`:1371`), one row per step `{id,-3} {name,-44} {status}` (`:1373`), then the detail indented six spaces. Statuses used: `PASS`, `SKIP`, `NOT RUN` (`:1484`), `FAIL`, `FAIL (optional, continued)` (`:455`), `PASS-WITH-EVIDENCE` and `FAIL-EVIDENCE` (step 7a, `:1360,1362`). Exit code: 0 all good, 1 a required step failed (`:1486`), 3 refused (`:1407,1446`). A dry run ends with `This was a DRY RUN: nothing was written and no AWS call was made.` (`:1398`).

Expected PASS lines:

| Step | Name | Success line detail | Cite |
|---|---|---|---|
| 1 | Preflight and derived config | `PASS step 1: tools, clean tree, key variables, identity and derived config are in place`; earlier log line `embedding model: voyage-4-lite; dimensions: 1024; distance metric: cosine; key variables: VOYAGE_API_KEY, ANTHROPIC_API_KEY` and `generation model: claude-haiku-5-5` | `:637-638,674` |
| 2 | Voyage probe | `PROBE OK: HTTP 200; embedding vector length 1024; model voyage-4-lite`, then `PASS step 2: HTTP 200, vector length 1024, model voyage-4-lite`. With `-SkipProbe`: `SKIP step 2: requested with -SkipProbe; dimensions NOT verified against the model`. Dry run: `PASS ... dry run: probe not made`. | `:736,740,698,710` |
| 3 | State bucket, backend file, init | `PASS step 3: set: create-bucket, versioning, ... ; init done; infra/terraform still clean` or `nothing missing; bucket and settings already in place; init done; ...` | `:902-904` |
| 4 | dev.local.tfvars | `PASS step 4: written, validated by common.sh; Neptune <ver> / <family>; dimensions 1024; metric cosine` (`already written` or `merged ...` on reruns) | `:1077` |
| 5 | Secrets | `PASS step 5: created: voyage, anthropic, token; ARNs in the local tfvars; token file <path>`, or `created: none (all reused)` | `:1246-1248` |
| 6 | plan.sh dev | `PASS step 6: plan file written, checksum recorded; <summary>`. Review lines: `DESTRUCTIVE lines: N (expected 0 on a first plan); SAFETY-REDUCING lines: N (expected 0)`, security changes by type, and costly resources (expected: 1 NAT gateway, 1 Neptune cluster and instance, no load balancer, no ECS service, no EMR). If DESTRUCTIVE or SAFETY-REDUCING is above 0 the detail says `BUT it has DESTRUCTIVE or SAFETY-REDUCING lines: do not approve it without reading them`. | `:1317,1325,1332,1336-1337` |
| 7a | EMR describe-release-label (OPTIONAL) | `PASS-WITH-EVIDENCE step 7a: documented evidence, not a blocker; Hadoop is in the Applications list; file <path>`. A failure is `FAIL-EVIDENCE` and does not stop the run. | `:1360,1362` |

Loud WARN to expect if `-GenerationModelId` were omitted: `!!!! WARN: generation_model_id is NOT set ...` (`:1037,1386`). With the value given it does not appear.

Files written: logs under `docs/agent-runs/phase-17/logs/` (`prep-run-<utc>.log`, `plan-first-dev.log`, `plan-checksum.txt`, `emr-describe-release-label.txt`, `prep-run-summary.txt`); the `.txt` files are untracked and NOT git-ignored, review before committing (`:1389-1391`). Private files outside the repo: `%USERPROFILE%\sc-private\dev.backend.hcl`, `dev.local.tfvars`, `api-token.txt` (`:1433-1436,1161`).

## 6. Each failure message and what to do

All are printed as `FAIL: <message>` and stop the run (except 7a, which continues). The script's step functions, with line numbers:

| Message (start) | Line | What to do |
|---|---|---|
| `REFUSED: CLAUDECODE=1` | 1406 | Run it in your own terminal, not from an agent session. |
| `REFUSED: uncommitted changes under infra/terraform` | 1444 | Commit or revert them yourself, rerun. |
| `-StartAt and -Only cannot be used together` / `unknown step "..."` | 1423, 511 | Use one of them; steps are 1 to 6, 7a, or preflight, probe, bucket, tfvars, secrets, plan, emr. |
| `the private directory would be inside the repository` | 1438 | Do not run with a USERPROFILE inside the repo. |
| `required tool not found on PATH: <tool>` / `tool ... resolves to a ... file` | 327, 329 | Install it or fix PATH (git, terraform, jq, aws, bash, curl.exe); `.cmd` or `.bat` shims are refused, use the real `.exe`. |
| `terraform version failed...` / `Terraform 1.10 or later is required` / `jq --version failed` / `bash 4.4 or later is required` / `aws --version failed` / `curl 7.55 or later is required` | 569-591 | Install or upgrade that tool. |
| `remove these environment variables first (Remove-Item Env:\<name>): ...` | 597 | Remove the named `TF_VAR_*`, `TF_CLI_ARGS*` or `TF_WORKSPACE`. |
| `uncommitted changes under infra/terraform ... (plan.sh would refuse)` | 688 | Commit or revert. If `.terraform.lock.hcl` changed, run the `providers lock` command the script prints (`:686`) and commit. |
| `scholarchain-defaults.json not found` / `has no "values" object` / `defaults file lacks ...` / `names other key variables ...` | 473, 476, 607, 611, 609 | A repo defect; stop and ask the owners (factory-engineer or domain-engineer via the orchestrator). |
| `scholarchain-defaults.json has no models.embeddingModelId and/or models.embeddingDimensions ...` | 623 | Pass `-EmbeddingModelId` and `-EmbeddingDimensions` (the commands above do). |
| `parameter -EmbeddingModelId / -EmbeddingDimensions / -GenerationModelId differs from the defaults file` | 616, 620, 634 | Drop the parameter or fix the defaults file. Not expected today (the file has none). |
| `embedding model ID has characters outside [A-Za-z0-9._:-]` / `generation model ID has characters ...` / `embedding dimensions must be an integer 1..4096` | 626, 635, 627 | Correct the value. |
| `<VAR> is MISSING in this PowerShell window ...` | 650 | Set `VOYAGE_API_KEY` or `ANTHROPIC_API_KEY` in this window (a new window does not inherit). |
| `aws sts get-caller-identity failed (credentials or profile?) ...` | 669 | Fix your AWS credentials or profile; region is forced to us-east-2. |
| `the configured embedding endpoint is not https://api.voyageai.com` | 703 | The defaults file endpoint was changed; restore it. Other hosts need a code change by the owners. |
| `HTTP 401/403 from api.voyageai.com ...` | 726 | See section 7. |
| `the probe could not complete (curl exit N)` | 723 | Network or TLS problem on your side; retry, or `-SkipProbe` (then dimensions are unverified). |
| `HTTP <code> from api.voyageai.com (not 2xx) ...` | 729 | Body is deliberately not printed. Check the model name (see section 7), quota and Voyage status, then rerun with `-StartAt probe`. |
| `HTTP 2xx but the response has no data array` / `data[0] has no embedding` | 732, 734 | Unexpected response shape; report it to the owners (storage-engineer). |
| `the embedding vector length is N but embedding_dimensions would be D ...` | 738 | Rerun with `-EmbeddingDimensions N` if N is the dimension you want (see the caveat in section 7). Do not continue past this with a wrong value: it later forces replacing all five vector indexes. |
| `head-bucket failed: ... (403 usually means ...)` | 808 | Name belongs to another account or you lack S3 access; stop and fix access. |
| `create-bucket / put-bucket-versioning / put-bucket-encryption / put-public-access-block / put-bucket-policy failed: ...` | 813, 822, 834, 842, 866 | Read the AWS error (usually permissions), fix, rerun `-StartAt 3` (idempotent). |
| `get-bucket-versioning / get-public-access-block / get-bucket-encryption / get-bucket-policy failed` | 776, 786, 831, 856 | AWS read permission or network; fix and rerun `-StartAt 3`. |
| `the state bucket already has a bucket policy that differs from the TLS-only policy ...` | 853 | Not overwritten. Compare with `aws s3api get-bucket-policy` yourself and decide. |
| `verification failed: versioning is not Enabled` / `public access block is not fully on` | 875, 876 | Fix the bucket yourself or rerun `-StartAt 3`. |
| `the backend file already exists with different content ...` | 889 | Rerun with `-Force` or move the file aside. |
| `terraform init through scripts/deploy/lib/common.sh failed (output above)` | 900 | Read the output above it; usually credentials, Terraform version or network. |
| `describe-db-engine-versions failed` / `no Neptune engine version >= 1.2.0.1 ...` | 918, 933 | AWS read permission for Neptune, or region problem. |
| `internal check: ... placeholder` / `the merged tfvars would contain a template placeholder` | 1042, 1062 | Fix the tfvars file by hand (an uncommitted `<...>` line). |
| `the local tfvars has N lines for <key>` / `multi-line value for <key>` | 988, 990, 1003 | Edit `%USERPROFILE%\sc-private\dev.local.tfvars` by hand. |
| `the local tfvars file already exists and differs from the generated text ...` | 1057 | Rerun with `-Force` (merges; keeps hand-added keys) or move the file aside. |
| `common.sh sc_local_tfvars rejected the file (output above)` | 1074 | Read the output above; a required key or placeholder is wrong. |
| `the local tfvars file does not exist yet ... Run step 4 first` | 1159 | Rerun with `-StartAt 4`. |
| `secret <name> is scheduled for deletion ...` | 1090 | Restore or purge it yourself; nothing was created. |
| `secret <name> already exists and is NOT overwritten ...` | 1171 | Rerun with `-ReuseExistingSecrets`, or resolve the secret yourself. |
| `the token secret exists but there is no token file ...` | 1176 | Needs the token file from the earlier run; otherwise handle the secret yourself. |
| `a token file already exists ... but the token secret does not` | 1179 | Move the token file aside and rerun. |
| `create-secret failed for <name>` / `returned no full ARN` | 1109, 1111 | Check Secrets Manager permission; check which secrets now exist, then rerun `-StartAt 5 -ReuseExistingSecrets`. |
| `the local tfvars already has a different value for <key>` / `non-standard line` / `only some of the secret ARN keys ...` | 1141, 1144, 1148 | Fix those ARN lines in the tfvars by hand. |
| `no valid full ARN for the <X> secret; tfvars not changed` / `describe-secret verification failed` | 1234, 1243 | Check the secret in Secrets Manager (names only), then rerun `-StartAt 5 -ReuseExistingSecrets`. |
| `SCHOLARCHAIN_BACKEND_CONFIG and SCHOLARCHAIN_LOCAL_TFVARS must both be set (steps 3 and 4)` | 1258 | Rerun from `-StartAt 3`, so both are set. |
| `plan.sh dev exited with N. ... (see the redacted transcript ...)` | 1273 | Read the `==> FAIL` line and the transcript in `docs/agent-runs/phase-17/logs/plan-first-dev.log` (git-ignored), fix, rerun `-StartAt 6`. |
| `plan.sh succeeded but no plan file was found` | 1293 | Check `infra/terraform/plans/`; rerun `-StartAt 6`. |
| `FAIL (unexpected): ...` | 1498 | Any other exception; read the message, report it. |
| Step 7a `FAIL-EVIDENCE` | 1362 | Not a blocker; the file records the AWS error (EMR label evidence). |

## 7. If the Voyage probe answers 401 or 403

1. The key may not be valid at `api.voyageai.com`. The script says it may need another host (for example `ai.mongodb.com`), which this repository does not support: only `api.voyageai.com` is allowed (`Config.scala:651-652`, script text `:726-727`). Widening the host is a code change by the owners, not a setting, so STOP and route it through the orchestrator.
2. Check, in your own browser, that the key belongs to the right Voyage account and the model is enabled for it (UNVERIFIED: no file describes the Voyage dashboard).
3. The key was read from `VOYAGE_API_KEY` of this window (`:718`). Check you set it in THIS window, with no stray whitespace.
4. A non-401/403 non-2xx (for example 400 or 404) can mean the model name is wrong. The script does not print the body. The model name `voyage-4-lite` is UNVERIFIED (see section 1).
5. Caveat to decide before accepting step 2: the probe sends only `{"input":["hello"],"model":"<id>"}` and does NOT send `output_dimension` (`:705`), whereas the runtime embedder does send `output_dimension` (`Embedders.scala:192`). So step 2 reports the model's DEFAULT vector length. If that differs from 1024, the script stops (`:738`). Rerunning with the printed length makes the tfvars match the default, but the repo does not show that the model supports that length as an `output_dimension` (UNVERIFIED).
6. `-SkipProbe` avoids the call but leaves the dimension unverified (`:697`).

## 8. Rerunning after a partial failure

Steps 2 to 6 are idempotent (`:63-64`). Step 1 always runs (`:58-59`), so the two key variables, clean tree and AWS identity are rechecked each time.

- `-StartAt <step>`: runs step 1 plus every step from that step on; earlier steps print `SKIP ... not selected by -StartAt or -Only` (`:57-59,1424-1428,1483`). Typical, from the script: `.\scripts\deploy\run-prep.ps1 -StartAt 5 -ReuseExistingSecrets` (`:68-69`).
- `-Only <step>`: runs step 1 plus exactly that one step; cannot be combined with `-StartAt` (`:60-61,1423,1429-1432`). Step values: `1`-`6`, `7a`, or `preflight`, `probe`, `bucket`, `tfvars`, `secrets`, `plan`, `emr` (`:499-511`).
- Each rerun must repeat all the parameters (`-EmbeddingModelId`, `-EmbeddingDimensions`, `-GenerationModelId`): step 1 reads them every time (`:612-636`).
- `-Force`: lets step 3 replace a differing `dev.backend.hcl` (`:889`) and step 4 MERGE a differing `dev.local.tfvars`: it replaces only the keys the script generates and keeps all others, such as a hand-added `services_graph_run_id` and the secret ARN lines (`:63-66,1057-1060`). A hand-set `alarm_emails` is kept (`:1004,1051`).
- `-ReuseExistingSecrets`: by default an existing secret makes step 5 fail (`:1171`). With it, an existing secret's ARN is used and its value is left untouched (`:46-48`). For the token secret it also needs `%USERPROFILE%\sc-private\api-token.txt` from the earlier run (`:1176`), and the script cannot verify that file matches the secret (`:1177`). Secrets are never overwritten.
- Skipped steps pick up earlier files: `dev.backend.hcl` and `dev.local.tfvars` are located again when step 3 or 4 is skipped (`:1468-1469`). Step 5 needs the tfvars to exist (`:1158`).
- The notification address is asked again only if step 4 runs and it is neither cached in this PowerShell session nor in the existing tfvars (`:63-68`).

## 9. Cost: does claude-haiku-5-5 keep the 7.81 USD worst-case bound?

Where the numbers live: manifest `load-tests/experiment-d/manifest.txt:54-61,86` (`max_cost_usd: 7.81`, `approval: draft`, line 71); runner constants `load-tests/experiment-d/run-load-d.sh:204-223` and arithmetic `:396-440`; table `load-tests/README.md:113-139`; also `docs/results.md:197`, `docs/runbook-sunday.md:23,150-152`, `docs/preflight-checklist.md:38`, `docs/runbook.md:166,173`.

What the estimate assumes (all INFERRED, "list prices from memory", `run-load-d.sh:204`; `README.md:115`): generation model "Anthropic Haiku-class", 1.00 USD per MTok input and 5.00 USD per MTok output (`run-load-d.sh:208-209`); embedding "Voyage lite model" 0.02 USD per MTok (`:210`). No file names a specific Anthropic or Voyage model in the cost block. Token counts: 17,700 input tokens per query (`:217`), 1,500 output tokens per HTTP call (`:218`), 2 LLM stages (`:219`), 3 BoundedLlm attempts x 3 HTTP attempts = 9 billed calls per stage (`:220-221`), 26 queries (`README.md:107`).

Worst-case arithmetic (the repo's own, `README.md:130-136`):

- Generation input: 26 x 9 x 17,700 x P_in / 1e6 = 4.1418 x P_in (USD, P_in in USD/MTok). At 1.00: 4.1418.
- Generation output: 26 x 2 x 9 x 1,500 x P_out / 1e6 = 0.702 x P_out. At 5.00: 3.5100.
- Not dependent on the generation model: embedding 0.0001, query Fargate+ALB 0.0307 + 0.0126, scale phase 0.1136. Fixed part = 7.8087 - 4.1418 - 3.5100 = 0.1569.
- Total: 4.1418 x P_in + 0.702 x P_out + 0.1569 = 7.8087 at the assumed prices.

So the bound has only 0.0013 USD margin (`manifest.txt:57`; `README.md:139`). The condition for 7.81 to still hold is:

4.1418 x P_in + 0.702 x P_out <= 7.81 - 0.1569 = 7.6531

- Break-even with the 1:5 input:output ratio kept: both prices may be at most 1.00017 times the assumed ones, that is P_in <= 1.0002 USD/MTok and P_out <= 5.0009 USD/MTok. Any price at or below 1.00 input and 5.00 output keeps the bound; any price above those exceeds the 7.81 USD figure.
- Against the 8 USD per-run decision (`README.md:105`) the margin is wider: 4.1418 x P_in + 0.702 x P_out <= 8 - 0.1569 = 7.8431, which is 1.025 times the assumed prices (P_in <= 1.025, P_out <= 5.125 if the ratio is kept).
- UNVERIFIED, the one number not in any file: the actual per-token price of `claude-haiku-5-5` (input and output USD/MTok). No file states it. Compare it with the Anthropic price page: if P_in > 1.00 or P_out > 5.00, the 7.81 figure is no longer an upper bound and the runner's refusal threshold (it uses the hard-coded constants `run-load-d.sh:208-209`, not the real price) will not warn you.
- Other assumptions that also break the bound, regardless of the model price (`README.md:139`): input tokens counted as UTF-8 bytes / 3 (true for ASCII English only), every attempt billed in full, the ALB within 1 LCU, no replaced task. Excluded from the figure: NAT data processing, S3 Vectors queries, DynamoDB writes, Neptune, CloudWatch, data transfer (`run-load-d.sh:206-207`).
- The embedding price (voyage-4-lite is also UNVERIFIED) matters little here: its worst-case line is 0.0001 USD at 0.02 USD/MTok (`README.md:132`).
- This run-prep script itself makes one embedding call of one short input; its cost is not in any file (UNVERIFIED, negligible by size only).

## 10. Gaps and owners

- Model names and dimension: only UNVERIFIED comments exist (`Config.scala:623`, `Embedders.scala:64`). Owner of the check: the human against the provider docs; storage-engineer owns the code comment.
- The probe does not send `output_dimension` while the runtime embedder does (`run-prep.ps1:705` vs `Embedders.scala:192`): a matching probe length shows the model default only. Owner: infra-engineer (script), decision by the human.
- `run-prep.ps1:1397` says the window "still has" the session variables, which is false when started through `powershell -File`: documentation noted here, script owner is infra-engineer.
- `scripts/deploy/run-prep.ps1` and `prep-commands.md` ownership notes: `scripts/prep` has no owner (`run-prep.ps1:8-11`).
- Real `claude-haiku-5-5` price: not in the repository. Owner: the human (Anthropic price page); experiment-engineer must update the runner constants and manifest if the price differs, which changes `script_sha256` and needs re-approval (`manifest.txt:71,75`).
