# Phase 17: tonight's preparation commands (HUMAN-RUN, DRAFT)

Status: DRAFT, written by documentation-engineer on 2026-11-29 from the repository files only, on the human's order. **Nothing here has been run.** Every command is for the human to paste into their own Windows PowerShell 5.1 terminal, from the repository root `C:\Users\kalvi\scholarchain`. No agent runs any of it. Anything a file does not confirm is marked **UNVERIFIED**; a figure I computed or took from memory rather than from a file is marked **INFERRED**.

Safety note. No step in this file costs money until you run `terraform apply`, with one exception that the order did not expect: step 5 creates three Secrets Manager secrets, which Terraform does not create and which bill per secret (INFERRED, no repo file prices them). Step 5 can wait until just before the deploying plan. Steps 2 and 3 create or use small pay-per-use resources (one S3 bucket, one optional provider call) whose cost is negligible (INFERRED). The two provider keys are read from your environment only: never type a key into a command line, a file in the repository, or a chat. Where a key must reach a file (steps 2 and 5) the file is outside the repository, is created with no trailing newline, and is deleted in the same block. After you finish, nothing here is committed by an agent; the files this order writes into `docs/agent-runs/phase-17/logs/` are yours to commit or ignore (see "Dirty tree" below).

## Order of the evening

| Step | What | REQUIRED / OPTIONAL | Costs money? | After the apply? |
|---|---|---|---|---|
| 1 | Key variable names, presence check, session setup | REQUIRED | none | no |
| 2 | Voyage host: find out which host the key needs | OPTIONAL (the decision is REQUIRED; the probe is optional) | negligible if you run the probe (INFERRED) | no |
| 3 | Terraform state bucket, backend file, `terraform init` | REQUIRED | S3 storage and requests, negligible (INFERRED) | no |
| 4 | `dev.local.tfvars` outside the repository | REQUIRED | none | no (some values arrive later, see the table) |
| 5 | Three Secrets Manager secrets | REQUIRED FOR DEPLOY (needed before the deploying plan, not before the first plan) | **costs money, small** (INFERRED) | no: Terraform does not create them, so they can exist before the apply |
| 6 | `plan.sh dev` and the plan checksum | REQUIRED | none (no resource is created) | no |
| 7 | `describe-release-label` and `test-state` | OPTIONAL (13b condition 3 evidence; a failure is evidence) | `describe` none; `test-state` price UNVERIFIED | no |
| 8 | First local `docker build` of query-api and loader | REQUIRED FOR DEPLOY | none | build: no. **Push to ECR: yes, after the apply** |

The numbering differs from the order's area list because the secrets (area 4 in the order) sit after the tfvars (area 3) and before the plan; the headings below say which order-area each is.

Dirty tree. `plan.sh` refuses uncommitted changes only under `infra/terraform` (`scripts/deploy/plan.sh:69`). `deploy.sh build-push` and `deploy.sh plan` refuse any dirty tree (`scripts/deploy/deploy.sh:165`, `:308`; `scripts/deploy/lib/common.sh:127-144`). Your `git status` at the start of today showed `docs/agent-runs/phase-17/needs-human.md` modified and untracked Phase 16 directories. Resolve that (commit, or delete the untracked directories yourself) before step 8's push. Any file this order writes under `docs/` (for example `emr-describe-release-label.txt`) is also untracked. Note: `needs-human.md` item 18 says a commit after `94cc5d7` outside the manifest and gate counts as drift for the graph-fixture experiment approval, so committing evidence changes that approval path.

---

## 1. Key variable names, presence check, session setup (order area 1)

**REQUIRED FOR DEPLOY.** COST: none.

Names the code reads (no mismatch with the names you set):

| Key | Name read | Source |
|---|---|---|
| Voyage API key | `VOYAGE_API_KEY` | default `models.embeddingApiKeyEnvVar` at `modules/core/src/main/resources/scholarchain-defaults.json:13`; read at `modules/storage/src/main/scala/Embedders.scala:147` (loader and query-api); ECS injection `infra/terraform/main.tf:102,107` |
| Anthropic API key | `ANTHROPIC_API_KEY` | `scholarchain-defaults.json:14`; read at `modules/services/src/main/scala/AnthropicLlm.scala:188`; ECS injection `main.tf:103` |
| query-api bearer token | `SCHOLARCHAIN_API_TOKEN` | `modules/services/src/main/scala/ServiceSettings.scala:87`; ECS injection `main.tf:104` |
| Voyage host setting | `models.embeddingEndpoint`, environment override `SCHOLARCHAIN_EMBEDDING_ENDPOINT`, default `https://api.voyageai.com/v1/embeddings` | `Config.scala:67,352`; `scholarchain-defaults.json:11`; default used at `Embedders.scala:121` |

Facts that matter tonight:

- **Nothing in the repository scripts reads `VOYAGE_API_KEY` or `ANTHROPIC_API_KEY` on your machine.** The only readers are the containers, which get them from Secrets Manager at task start (`docs/runbook.md:59-60`). Your PowerShell copies are used only by steps 2 and 5 below.
- The variable names are config values and can be renamed by `SCHOLARCHAIN_EMBEDDING_API_KEY_ENV_VAR` and `SCHOLARCHAIN_GENERATION_API_KEY_ENV_VAR`, but a name may not start with `AWS_` or `SCHOLARCHAIN_` (names at `Config.scala:67-68`, `:356`, `:361`; prefix rule at `:659` and `:1379-1380`). Terraform sets neither override (the only embedding setting it can set is `SCHOLARCHAIN_EMBEDDING_PROVIDER`, `main.tf:76`), so the defaults apply. No copy command is needed.
- Terraform never sets `SCHOLARCHAIN_EMBEDDING_ENDPOINT` (search of `infra/` found none), so in AWS the default host `api.voyageai.com` is used.

```powershell
Set-Location C:\Users\kalvi\scholarchain

# Session setup. us-east-2 is dev.tfvars:15. deploy.sh calls `aws ecr ...` without --region (deploy.sh:101), so the default region must be set.
$env:AWS_REGION = 'us-east-2'
$env:AWS_DEFAULT_REGION = 'us-east-2'

# Private directory OUTSIDE the repository. Keep the name free of the repo name: common.sh refuses any path under the repo root (common.sh:170-172).
$priv  = 'C:\Users\kalvi\sc-private'
$privF = $priv -replace '\\','/'        # forward slashes: the bash scripts use basename/dirname on these paths (common.sh:165-166)
New-Item -ItemType Directory -Force $priv | Out-Null

# Presence check, never prints a value.
foreach ($n in 'VOYAGE_API_KEY','ANTHROPIC_API_KEY') {
  $v = [Environment]::GetEnvironmentVariable($n)
  if ($v) { "$n set, length " + $v.Length } else { "$n MISSING" }
}

# Ambient Terraform settings the scripts refuse (common.sh:231-238). Prints names only. Expected: nothing.
Get-ChildItem Env: | Where-Object { $_.Name -like 'TF_VAR_*' -or $_.Name -like 'TF_CLI_ARGS*' -or $_.Name -eq 'TF_WORKSPACE' } | ForEach-Object { $_.Name }

# Your AWS identity (the dev account) and the tools the scripts need (preflight L1-L7).
aws sts get-caller-identity --query Account --output text
terraform version
jq --version
bash --version | Select-Object -First 1
```

EXPECTED OUTPUT: `VOYAGE_API_KEY set, length <n>` and `ANTHROPIC_API_KEY set, length <n>`; nothing from the `Get-ChildItem Env:` line; a 12-digit account ID; Terraform 1.10 or later (`infra/terraform/versions.tf:11`); a jq version; bash 4.4 or later.

FAILURE: `MISSING` means the variable is not set in this PowerShell window (a new window does not inherit it). Set it again in this window; do not paste it into a file. Any `TF_VAR_*` line: remove it with `Remove-Item Env:\<name>`, because the scripts refuse to run. `jq` not found: install it (the scripts require it, `plan.sh:66`; `docs/runbook.md` step 5.3 says jq was missing earlier). Wrong account ID: stop and fix your AWS profile before anything else.

---

## 2. Voyage host: does the key need `api.voyageai.com` or `ai.mongodb.com`? (order area 1, second part)

**OPTIONAL probe; REQUIRED decision** (preflight W8b is NO-GO for any query or loader step if the host differs, `docs/preflight-checklist.md:41`). COST: none for the reading; the optional probe is one tiny model-provider request that **you** make (negligible, INFERRED; the repo prices nothing for it).

What the files say:

- The code accepts exactly one non-loopback embedding host, `api.voyageai.com`, over https (`Config.scala:651-652`; the check is `Config.scala:1283-1288`; doc `docs/architecture.md:29`). The host name itself is marked UNVERIFIED against Voyage's documentation (`Config.scala:341-342,347`).
- Consequence: **if your key is only valid on `ai.mongodb.com`, the current code cannot use it, and no environment variable fixes that.** A `SCHOLARCHAIN_EMBEDDING_ENDPOINT` with another host fails config validation ("host must be api.voyageai.com or a loopback host"). Widening the allowlist is a code and constitution-adjacent change (`CLAUDE.md` outbound-HTTP rule names "the configured embedding-provider host"); it would be routed through the orchestrator to domain-engineer (`Config.scala`) and storage-engineer, and is not something to do tonight.
- Nothing in the code, config or docs says how to tell which host a given key needs. The documents only say to check "from the key's own documentation" (`phase-13b/human-gate.md:9`, `preflight-checklist.md:41`).

Cheapest safe ways to find out:

1. Look at the Voyage dashboard page where the key was created: it may show the key's endpoint or "base URL" (UNVERIFIED; I have not seen that page).
2. (Optional, your own call.) One request to the default host. The key goes in a header file read from the environment, never on the command line. The model name `voyage-3.5-lite` is **UNVERIFIED**; the interpretation below uses only the HTTP status. The request shape follows `Embedders.scala:207` (`Authorization: Bearer`), whose header shape the code itself marks UNVERIFIED.

```powershell
$h = Join-Path $priv 'probe.hdr'
$b = Join-Path $priv 'probe.json'
[IO.File]::WriteAllText($h, 'Authorization: Bearer ' + $env:VOYAGE_API_KEY)
[IO.File]::WriteAllText($b, '{"input":["hello"],"model":"voyage-3.5-lite"}')
curl.exe -s -o NUL -w "HTTP %{http_code}`n" -X POST https://api.voyageai.com/v1/embeddings -H "@$h" -H "Content-Type: application/json" --data-binary "@$b"
Remove-Item $h, $b
```

EXPECTED OUTPUT: one line, `HTTP 200` (key accepted at this host). `HTTP 400` or `HTTP 422` most likely means the key was accepted but the model name or body was not (INFERRED). The response body is discarded (`-o NUL`).

FAILURE: `HTTP 401` or `HTTP 403`: the key is not valid at `api.voyageai.com`. Only then, and only if you accept sending the same key to the second host (same vendor family, INFERRED), repeat with `https://ai.mongodb.com/v1/embeddings` (that path is **UNVERIFIED**). If it works there, report it: it is a blocker that needs a code change by the owners, not a setting. `HTTP 000` or a curl error: a network or TLS problem on your side. Delete `probe.hdr` if the block was interrupted (`Remove-Item $priv\probe.*`).

---

## 3. Terraform state bucket, backend file, `terraform init` (order area 2)

**REQUIRED FOR DEPLOY.** COST: S3 storage and requests for a small state file, negligible (INFERRED; no repo figure).

What the files say:

- The backend is `backend "s3" {}` with every value from a backend-config file outside the repository (`infra/terraform/backend.tf:33-35`, `:14-22`).
- **Locking uses S3 lock files (`use_lockfile = true`, Terraform 1.10 or later). There is no DynamoDB lock table to create** (`backend.tf:11-12`; `environments/dev.backend.hcl.example:15`).
- The bucket must be created by you, outside Terraform: versioning on, default encryption on, all public access blocked, TLS-only bucket policy (`backend.tf:3-9`; `dev.backend.hcl.example:8-9`).
- No exact bucket name is in any file (the example has `<state bucket name>`, `dev.backend.hcl.example:11`). The name below is my suggestion. S3 names are global; pick another if it is taken. The key is `scholarchain/dev/terraform.tfstate` (`dev.backend.hcl.example:12`).
- Scripts read `SCHOLARCHAIN_BACKEND_CONFIG` (`common.sh:20-22,176-178`). The file must be named `dev.backend.hcl` and lie outside the repository (`common.sh:160-174`).
- S3 outside `us-east-1` needs `--create-bucket-configuration LocationConstraint=us-east-2`.

```powershell
$acct   = (aws sts get-caller-identity --query Account --output text).Trim()
$bucket = "scholarchain-tfstate-$acct-use2"

aws s3api create-bucket --bucket $bucket --region us-east-2 --create-bucket-configuration LocationConstraint=us-east-2
aws s3api put-bucket-versioning --bucket $bucket --region us-east-2 --versioning-configuration Status=Enabled
aws s3api put-bucket-encryption --bucket $bucket --region us-east-2 --server-side-encryption-configuration 'Rules=[{ApplyServerSideEncryptionByDefault={SSEAlgorithm=AES256}}]'
aws s3api put-public-access-block --bucket $bucket --region us-east-2 --public-access-block-configuration 'BlockPublicAcls=true,IgnorePublicAcls=true,BlockPublicPolicy=true,RestrictPublicBuckets=true'

# TLS-only policy (written outside the repository, applied, kept in $priv).
$pol = @"
{"Version":"2012-10-17","Statement":[{"Sid":"DenyInsecureTransport","Effect":"Deny","Principal":"*","Action":"s3:*","Resource":["arn:aws:s3:::$bucket","arn:aws:s3:::$bucket/*"],"Condition":{"Bool":{"aws:SecureTransport":"false"}}}]}
"@
[IO.File]::WriteAllText("$priv\tls-policy.json", $pol)
aws s3api put-bucket-policy --bucket $bucket --region us-east-2 --policy "file://$privF/tls-policy.json"

# Verify (preflight T4 also runs head-bucket).
aws s3api head-bucket --bucket $bucket --region us-east-2
aws s3api get-bucket-versioning --bucket $bucket --region us-east-2
aws s3api get-public-access-block --bucket $bucket --region us-east-2

# Backend config file (no secrets: bucket, key, region). LF line endings.
$be = @"
bucket       = "$bucket"
key          = "scholarchain/dev/terraform.tfstate"
region       = "us-east-2"
encrypt      = true
use_lockfile = true
"@
[IO.File]::WriteAllText("$priv\dev.backend.hcl", ($be -replace "`r`n","`n"))

# The variable common.sh expects: a path with forward slashes.
$env:SCHOLARCHAIN_BACKEND_CONFIG = "$privF/dev.backend.hcl"

# Manual init (backend.tf:21-22). plan.sh runs its own `init -reconfigure` anyway (common.sh:246); doing it now gives an early failure.
terraform -chdir=infra/terraform init "-backend-config=$env:SCHOLARCHAIN_BACKEND_CONFIG"
```

EXPECTED OUTPUT: `create-bucket` prints a JSON `Location`; `head-bucket` prints nothing or the region JSON with exit 0; `get-bucket-versioning` shows `"Status": "Enabled"`; `get-public-access-block` shows four `true` values. `init` ends with "Terraform has been successfully initialized" and reports the s3 backend configured (standard Terraform text, INFERRED; not in the repo).

FAILURE: `BucketAlreadyExists`: choose another name. `BucketAlreadyOwnedByYou`: the bucket is yours, but the following `put-bucket-versioning`, `-encryption`, `-public-access-block` and `-policy` calls would OVERWRITE any settings it already has. Look first (`aws s3api get-bucket-versioning`, `get-bucket-policy`, `get-bucket-encryption`, `get-public-access-block`, each with `--bucket $bucket --region us-east-2`) and skip the commands already applied. `IllegalLocationConstraintException`: the `--create-bucket-configuration` argument was dropped; rerun exactly as written. `AccessDenied` on any call: your profile lacks S3 admin; stop. `init` error about credentials or bucket: re-check `$env:SCHOLARCHAIN_BACKEND_CONFIG` (`Get-Content $env:SCHOLARCHAIN_BACKEND_CONFIG` shows the file; it holds no secret). If `git status infra/terraform` now lists `.terraform.lock.hcl`, `plan.sh` will refuse (`common.sh:135-142`); the human fix is the `terraform providers lock -platform=...` command printed there, then a commit. The state bucket itself is not managed by Terraform and the teardown plan must never include it (`runbook-sunday.md:164`).

---

## 4. `dev.local.tfvars`, outside the repository (order area 3)

**REQUIRED FOR DEPLOY.** COST: none.

What the files say:

- Path: `SCHOLARCHAIN_LOCAL_TFVARS`; the file must be called `dev.local.tfvars` and lie outside the repository; `plan.sh`, `deploy.sh plan`, `rollback.sh plan` and `cleanup.sh` refuse otherwise, and also refuse a leftover `<...>` placeholder (`common.sh:160-174,224-226`; template `infra/terraform/environments/dev.local.tfvars.example:3-17`).
- The local file wins over `environments/dev.tfvars` on overlapping keys (`dev.local.tfvars.example:8-9`).
- `allowed_account_ids` is local-only. `dev.tfvars` leaves `neptune_engine_version`, `neptune_parameter_group_family`, `embedding_dimensions` and `vector_distance_metric` commented out, so they must be set here (`dev.tfvars:33-48`; `common.sh:70` lists them as required in either file).
- `image_tag` is never a file field: `plan.sh --image-tag <40-hex>` or `deploy.sh dev plan` passes it as `-var=image_tag=<HEAD sha>` (`plan.sh:125`; `deploy.sh:319`).

Every field of `dev.local.tfvars.example`:

| Field | Status | Value or action |
|---|---|---|
| `allowed_account_ids` | FROM THE HUMAN | `["<your 12-digit account>"]` from `aws sts get-caller-identity` (the block below does it) |
| `neptune_engine_version` | FROM THE HUMAN | four-part version at least `1.2.0.1` (`variables.tf:224-230`). The repo has no verified value: `1.10.0.0` appears only in a Terraform test fixture (`docs/agent-runs/phase-12/repair4-infra-engineer.md:38`). Read the Neptune engine release notes. **UNVERIFIED** |
| `neptune_parameter_group_family` | FROM THE HUMAN | the `neptuneX.Y` family that matches the engine version. No verified value in the repo; the test fixture pairs `neptune1.4` with 1.10.0.0, which its own review calls a mismatch (`phase-12/review-report-r3.md:44`). **UNVERIFIED** |
| `embedding_dimensions` | FROM THE HUMAN | integer 1..4096 (`variables.tf:286-288`) equal to the output size of the Voyage model you will use. The repo does not name the model or the size. **Decide once:** changing it later replaces all five S3 Vectors indexes (`phase-12/step1-infra-engineer.md:156`) |
| `vector_distance_metric` | FROM THE HUMAN | `cosine` or `euclidean` (`variables.tf:296-298`). Not decided in the repo (`phase-07/step4-storage-engineer.md:272` says it needs a human decision) |
| `budget_notification_emails` | FROM THE HUMAN | your address. Keep it for the life of the environment, or `plan.sh` flags SAFETY-REDUCING (`dev.local.tfvars.example:29-32`) |
| `alarm_emails` | FROM THE HUMAN | your address; confirm the SNS subscription mail |
| `terraform_state_bucket_name`, `terraform_state_key`, `terraform_state_kms_key_arn` | OPTIONAL, leave out | only scope the operator roles (`variables.tf:834-855`); with no principal lists no role is created |
| `plan_principal_arns`, `deployment_principal_arns`, `pipeline_operator_principal_arns`, `vector_admin_principal_arns` | OPTIONAL, leave out | empty means the role is not created (`variables.tf:857-873`). Each is a security change needing your approval. Leaving them out means you run everything with your own credentials |
| `voyage_api_key_secret_arn`, `anthropic_api_key_secret_arn`, `api_token_secret_arn` | DEFERRED to step 5 | full ARNs with the 6-character suffix; needed only when `image_tag` is set (`plan.sh:113-118`; `variables.tf:408-410`). With `image_tag` null they have no effect (`main.tf:100`) |
| `services_graph_run_id` | FROM THE HUMAN, after the graph is staged | `run-<64 lowercase hex>`; can sit here or in `dev.tfvars`; needed for a deploying plan (`plan.sh:113-117`; `runbook-sunday.md:26`) |
| `ingress_certificate_arn` | DEFERRED to the Experiment D overlay (A9) | see below |
| `ingress_allowed_cidr` | DEFERRED to the overlay | see below. `dev.tfvars:81` already sets it to `null`, which satisfies the required-key check (`common.sh:70`, `:220-222`) |

Your public address as a /32, and the file. The first command is an outbound call to an AWS host that shows your public IP to that host, not to any AWS API. The CIDR goes into the file only at the overlay (see below); the variable is kept for then.

```powershell
$cidr = (Invoke-RestMethod https://checkip.amazonaws.com).Trim() + '/32'
$cidr          # IPv4 only: variables.tf:671 rejects anything that is not an IPv4 CIDR

$acct = (aws sts get-caller-identity --query Account --output text).Trim()
$mail = Read-Host 'Email for budget and alarm notifications'

$tfv = @"
allowed_account_ids = ["$acct"]

# FROM THE HUMAN: replace every <...> before planning (plan.sh refuses placeholders, common.sh:224-226).
neptune_engine_version         = "<x.y.z.w, at least 1.2.0.1>"
neptune_parameter_group_family = "<neptuneX.Y matching the engine version>"
embedding_dimensions           = <integer 1..4096>
vector_distance_metric         = "<cosine|euclidean>"

budget_notification_emails = ["$mail"]
alarm_emails               = ["$mail"]

# DEFERRED (do not uncomment tonight):
# services_graph_run_id   = "run-<64 hex>"                    # after the graph is staged
# ingress_certificate_arn = "<ACM arn>"                       # only inside the Experiment D window (overlay)
# ingress_allowed_cidr    = "$cidr"                           # only inside the Experiment D window (overlay)
"@
[IO.File]::WriteAllText("$priv\dev.local.tfvars", ($tfv -replace "`r`n","`n"))
$env:SCHOLARCHAIN_LOCAL_TFVARS = "$privF/dev.local.tfvars"

# Open the file and replace the four <...> lines (neptune x2, embedding_dimensions, metric). No secrets in this file.
notepad "$priv\dev.local.tfvars"
```

(`Set-Content -Encoding ascii` would also work; LF versus CRLF does not matter to Terraform, and the script's greps tolerate CR, `common.sh:183-190`.) If `$mail` contains a character outside ASCII, edit the file by hand.

EXPECTED OUTPUT: `$cidr` prints like `203.0.113.7/32`; `notepad` opens the file. After you replace the four placeholders: `grep -E '^[^#]*<[^<>]+>' dev.local.tfvars` must find nothing. Check from PowerShell: `bash -c 'grep -cE "^[^#]*<[^<>]+>" "$SCHOLARCHAIN_LOCAL_TFVARS"'` prints `0`.

FAILURE: `plan.sh` later fails with "required key(s) not set or not valid" (`common.sh:223`): add the named key. "still contains a template placeholder" (`common.sh:225`): a `<...>` remains on an uncommented line. "is inside the repository working tree" (`common.sh:171`): the path is under the repo root. "must name a file called dev.local.tfvars" (`common.sh:165`): the file name is wrong, or the variable has backslashes (use the forward-slash form above).

**The A9 certificate ARN and ingress.** Keep the certificate ARN and the `ingress_allowed_cidr` out of this file until the Experiment D overlay (`runbook-sunday.md:97`, C3; overlay `dev.experiment-d.tfvars.example:72-76`). Two reasons, both from the files:

- The overlay appends its own `ingress_certificate_arn` and `ingress_allowed_cidr` lines. A second copy of a key makes Terraform fail ("Attribute redefined", `runbook-sunday.md:97`), and the revert check at the end of the window greps for those keys and must print nothing (`overlay:48-50`).
- `ingress_enabled = true` is a network-exposure change that creates the ALB, its HTTPS listener, the target group and one 443 security-group rule from the single /32, plus the request-count scaling policy (`overlay:5-9`; `modules/runtime/ingress.tf:14,62,104`; `modules/network/security_groups.tf:80`). It needs a certificate ARN (`variables.tf:698-700`) and a `/32` (`variables.tf:687-689`). With ingress on, the target group accepts only HTTP 200 from `/readyz`; a 503 fails the deployment and rolls it back (`deploy.sh:48-53`; `dev.tfvars:72-76`). Cost while open, INFERRED from list prices: about 0.0225 USD/hour for the load balancer plus per-request charges, and up to 3 tasks at about 0.074 USD/hour (`overlay:24-27`).
- With `ingress_enabled = false` (`dev.tfvars:77`), a CIDR in the file would create no rule (`security_groups.tf:80`, `count = var.ingress_enabled ? 1 : 0`), but it would still collide with the overlay as above.

OPTIONAL, local, no AWS call: make the self-signed certificate now (the script refuses without the flag and inside a Claude Code session, `make-selfsigned-cert.sh:14-19`). Importing it into ACM is the printed `aws acm import-certificate` command, a security change that needs your approval; it is in `docs/runbook-sunday.md` section "A9 steps", C2, and is not repeated here.

```powershell
$env:SELFSIGNED_CERT_HUMAN_RUN = '1'
bash scripts/deploy/make-selfsigned-cert.sh dev --out-dir "$privF/cert"
Remove-Item Env:\SELFSIGNED_CERT_HUMAN_RUN
```

COST of the certificate step: none (local; the script header says nothing is sent to AWS, `:3-4`).

---

## 5. The three Secrets Manager secrets (order area 4)

**REQUIRED FOR DEPLOY** (before the deploying plan, not before the first plan). COST: **costs money, small.** The repo prices nothing; the usual list price is about 0.40 USD per secret per month, prorated (INFERRED from memory, not checked). Three secrets are about 1.20 USD/month, a few cents per day. No budget exists before the apply (preflight W6), so nothing alerts on this. You may postpone this whole step to the evening you plan the deploy.

**Are the secret containers created by Terraform? No.** Terraform has no `aws_secretsmanager_*` resource. It only takes the ARNs as input and grants the ECS execution role `secretsmanager:GetSecretValue` on exactly those ARNs (`infra/terraform/main.tf:97-110`; `modules/identity/main.tf:169-182`; `variables.tf:407`: "The human creates every secret and its value; Terraform sees only the ARN"). So you create them yourself, before or after the apply. They are needed only when `image_tag` is set (`variables.tf:408-410`).

Exact format (`variables.tf:405-419`; `dev.local.tfvars.example:47-58`):

- **Plain string, value only. Not JSON.** ECS injects the full string value into the env var; no JSON key selector is used (`modules/runtime/main.tf:190-193`, `valueFrom` is the bare ARN).
- Encrypted with the default AWS managed key `aws/secretsmanager`: do **not** pass `--kms-key-id`. The ECS execution role has no `kms:Decrypt` for any customer-managed key (`variables.tf:416-417`; `identity/main.tf:169`).
- The ARN you paste into the tfvars must be the **full** ARN including the 6-character suffix (`variables.tf:412-414`; regex `common.sh:189`).
- Names are free (no file fixes them). My suggestions, within the characters the ARN check allows: `scholarchain/dev/voyage-api-key`, `scholarchain/dev/anthropic-api-key`, `scholarchain/dev/query-api-token`.
- The Voyage secret feeds `VOYAGE_API_KEY` of query-api and loader; the Anthropic secret feeds `ANTHROPIC_API_KEY` of query-api only; the token feeds `SCHOLARCHAIN_API_TOKEN` of query-api only (`main.tf:100-109`).
- The token's server-side length rule: none found (no match in `modules/services`). `scripts/smoke/query-smoke.sh:116-126` refuses a token shorter than 16 characters or containing whitespace, a quote, a backslash or a control character, so use the 64-hex form below.

Each value goes to a file outside the repository (no trailing newline), is passed as `file://`, and the file is deleted at once. Passing it as `--secret-string $env:VOYAGE_API_KEY` instead would put the value on the `aws.exe` command line, where other local processes can see it.

```powershell
# New query-api token. It exists ONLY in this window's environment until you save it (see "SAVE THE TOKEN" below).
$bytes = New-Object byte[] 32
[Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($bytes)
$env:SC_PREP_API_TOKEN = -join ($bytes | ForEach-Object { $_.ToString('x2') })

# SAVE THE TOKEN NOW, before anything else: copy it to the clipboard without printing it, paste it into your password
# manager (outside the repository), then clear the clipboard. The only other way to read it back is your own get-secret-value.
Set-Clipboard -Value $env:SC_PREP_API_TOKEN
Read-Host 'Token is on the clipboard. Paste it into your password manager, then press Enter'
Set-Clipboard -Value ' '

function New-Sec([string]$Name, [string]$EnvName) {
  $v = [Environment]::GetEnvironmentVariable($EnvName)
  if (-not $v) { throw "$EnvName is not set" }
  $f = Join-Path $priv ('secret-' + ($Name -replace '/','_') + '.tmp')
  [IO.File]::WriteAllText($f, $v)
  try {
    $arn = aws secretsmanager create-secret --name $Name --secret-string ('file://' + ($f -replace '\\','/')) --region us-east-2 --query ARN --output text
    if ($LASTEXITCODE -ne 0 -or -not $arn) { throw "create-secret failed for $Name (exit $LASTEXITCODE)" }
    $arn.Trim()
  } finally { Remove-Item $f -ErrorAction SilentlyContinue }
}

$arnV = New-Sec 'scholarchain/dev/voyage-api-key'     'VOYAGE_API_KEY'
$arnA = New-Sec 'scholarchain/dev/anthropic-api-key'  'ANTHROPIC_API_KEY'
$arnT = New-Sec 'scholarchain/dev/query-api-token'    'SC_PREP_API_TOKEN'
$arnV; $arnA; $arnT      # ARNs are not secrets

# The token is now in Secrets Manager and in your password manager. Remove it from this environment: otherwise every
# child process you start later (bash, run-load-d.sh, query-smoke.sh) inherits the variable.
Remove-Item Env:\SC_PREP_API_TOKEN

# Put the three ARNs in the local tfvars (they embed the account ID; the file is outside the repo).
# APPEND ONCE. If any New-Sec above threw, do NOT run this: empty values would be written, and a rerun appends duplicate keys,
# which Terraform rejects. Before any rerun, check: Select-String -Path "$priv\dev.local.tfvars" -Pattern '_secret_arn'
Add-Content -Path "$priv\dev.local.tfvars" -Encoding ascii -Value @(
  '',
  "voyage_api_key_secret_arn    = `"$arnV`"",
  "anthropic_api_key_secret_arn = `"$arnA`"",
  "api_token_secret_arn         = `"$arnT`""
)

# Check they exist (never run get-secret-value; preflight W7). Names and ARNs only.
aws secretsmanager describe-secret --secret-id $arnV --region us-east-2 --query '{Name:Name,DeletedDate:DeletedDate}'
aws secretsmanager describe-secret --secret-id $arnA --region us-east-2 --query '{Name:Name,DeletedDate:DeletedDate}'
aws secretsmanager describe-secret --secret-id $arnT --region us-east-2 --query '{Name:Name,DeletedDate:DeletedDate}'
```

EXPECTED OUTPUT: three lines of the form `arn:aws:secretsmanager:us-east-2:<account>:secret:scholarchain/dev/<name>-AbCdEf`; then three `describe-secret` results with the name and `DeletedDate: null`.

FAILURE: `ResourceExistsException` means the name already exists. To change its value instead, use `aws secretsmanager put-secret-value --secret-id <name> --secret-string file://<file outside the repo> --region us-east-2` with the same file-and-delete pattern. A name scheduled for deletion cannot be reused until restored or purged (UNVERIFIED how long; check the AWS docs). `AccessDeniedException`: your profile cannot create secrets. A stray `secret-*.tmp` in `$priv`: delete it. If a `New-Sec` threw, the earlier ones already exist: rerun only the failed one and edit the tfvars by hand. The token must be in your password manager (saved in the block above): `query-smoke.sh` and `run-load-d.sh` need it later (`scripts/smoke/query-smoke.sh:44`; `load-tests/experiment-d/run-load-d.sh:144`); set it again then with `$env:SCHOLARCHAIN_API_TOKEN = Read-Host` style input, never typed on a command line. A rotated value reaches containers only when a new task starts (`variables.tf:418-419`).

---

## 6. `plan.sh dev` and the plan checksum (order area 5)

**REQUIRED FOR DEPLOY.** COST: none. It creates no resource. It runs `terraform init`, takes an S3 lock file in the state bucket for the duration (`preflight-checklist.md:27`), and writes a git-ignored plan file. The repo has no cost estimate of the plan itself.

Command and arguments (header, `scripts/deploy/plan.sh:14-15`): `scripts/deploy/plan.sh <env> [--image-tag <40-hex sha>]`. Tonight there is no image yet, so no `--image-tag`: the script then reports "image_tag not given and none in state: runtime task definitions and services stay absent" (`plan.sh:110`). Prerequisites it checks: terraform, jq, git, aws on PATH (`plan.sh:66`); `SCHOLARCHAIN_BACKEND_CONFIG` and `SCHOLARCHAIN_LOCAL_TFVARS` set; no uncommitted change under `infra/terraform` (`plan.sh:69`); `terraform fmt -check`, init, validate (`plan.sh:77-84`).

The transcript goes through `bash -c ... | tee` because Windows PowerShell 5.1 would re-encode a redirected log as UTF-16. The full plan prints account IDs and email addresses (`plan.sh:170-172`), so **redact it before filing** (`preflight-checklist.md:3`). `*.log` is git-ignored (`.gitignore:4`) and the plan file ends in `.tfplan`, also ignored (`.gitignore:34`).

```powershell
bash -c 'set -o pipefail; scripts/deploy/plan.sh dev 2>&1 | tee docs/agent-runs/phase-17/logs/plan-first-dev.log'

# The plan file is named in the "==> PLAN FILE" line: infra/terraform/plans/dev-<sha12>-<utc>.tfplan (plan.sh:122,230).
$plan = Get-ChildItem infra\terraform\plans\dev-*.tfplan | Sort-Object LastWriteTime | Select-Object -Last 1
$plan.FullName

# Record the checksum (logs/*.log is git-ignored, so this stays local; force-add it yourself if you want it filed).
Get-FileHash -Algorithm SHA256 $plan.FullName | Format-List Algorithm,Hash,Path | Out-String |
  Set-Content -Encoding ascii docs\agent-runs\phase-17\logs\plan-sha256.log
Get-Content docs\agent-runs\phase-17\logs\plan-sha256.log
```

EXPECTED OUTPUT, in order: `==> CHECK state SKIP no outputs in state: first plan for dev ...` (`plan.sh:91`); `==> PLAN SUMMARY add=<n> change=0 delete=0 replace=0` (a first plan should only add; INFERRED); `==> PLAN SAFETY none`; `==> PLAN SECURITY <n> security change(s): human approval required` (many on a first apply: IAM, KMS, security groups, bucket policies, `plan.sh:196-228`); `==> PLAN FILE .../plans/dev-<sha12>-<utc>.tfplan`; `==> RESULT plan file written for human review`. The checksum file shows `Algorithm : SHA256`, a 64-hex `Hash`, and the `Path`.

What to look for in the full plan (each item from the files; confirm in the printed plan):

| Item | Expected | Source |
|---|---|---|
| IAM roles and policies | Task, execution, Neptune loader and similar roles; **no operator roles** (principal lists empty) and **no EMR roles** | `modules/identity/main.tf`; `variables.tf:857-873`; `modules/identity/pipeline_roles.tf:5` |
| KMS | the data and ops keys (each is a `==> SECURITY-CHANGE` line) | `modules/foundation`, `modules/data_lake/main.tf:63-71`; `plan.sh:204` |
| Security groups | app, loader and similar; **no ALB 443 rule from any CIDR** | `modules/network/security_groups.tf:80` (`count = var.ingress_enabled ? 1 : 0`); `dev.tfvars:77` |
| Load balancer | **none** (ingress off) | `modules/runtime/ingress.tf:14`; `dev.tfvars:77` |
| Neptune | one cluster instance, class `db.serverless`, 1 to 4 NCU, instance count 1 | `modules/neptune/main.tf:83`; `dev.tfvars:39-41` |
| NAT gateway | exactly one (`nat_gateway_mode = "single"`) | `modules/network/main.tf:104`; `dev.tfvars:28-30` |
| ECR | two repositories, `scholarchain-dev/query-api` and `scholarchain-dev/loader` | `modules/runtime/main.tf:58`; `locals.tf:20` |
| ECS services and task definitions | **none** (`image_tag` null) | `dev.tfvars:65-67`; `plan.sh:110` |
| EMR and the pipeline state machine | **none**: `emr_enabled = false` | `dev.tfvars:104`; `modules/pipeline/main.tf:489` (`count = local.enabled`) |
| Budget | 25 USD with your two address lists | `dev.tfvars:25`; `modules/foundation/main.tf:132-137` |
| S3 Vectors bucket and five indexes, five DynamoDB tables, data bucket | present | `phase-08/human-gate.md:117` |
| DESTRUCTIVE or SAFETY-REDUCING lines | none on a first plan; `cleanup_mode` stays `false` | `plan.sh:145,187-193`; `dev.tfvars:19` |

Estimated running cost, as the repo states it: "the dev baseline is about 155-170 USD/month (INFERRED list prices), so tear the stack down the same day it is stood up" (`dev.tfvars:21-25`). My own arithmetic on that figure is about 0.21 to 0.23 USD per hour (INFERRED). The budget is 25 USD and only alerts; it does not stop spending (`dev.tfvars:21-23`). One query-api task adds about 18 USD/month when `image_tag` is set (`dev.tfvars:67-69`, INFERRED). No cost for this exact plan is estimated in the repo.

FAILURE: any line starting `==> FAIL` is the stop. Common causes: `SCHOLARCHAIN_BACKEND_CONFIG is not set` or the file missing (`common.sh:163-164`); a changed `.terraform.lock.hcl` under `infra/terraform` (`common.sh:135-142`); `terraform fmt -check failed` (`plan.sh:78`); the provider refusing the account (`allowed_account_ids`, `providers.tf:6`); a variable validation, for example a Neptune version below `1.2.0.1` (`variables.tf:229`); `jq` not found. Do not apply a plan with an unexpected DESTRUCTIVE, SAFETY-REDUCING or SECURITY-CHANGE line you have not approved. **The apply is yours: `terraform -chdir=infra/terraform apply plans/<that file>.tfplan` (`plan.sh:10`). Billing starts there.**

---

## 7. `describe-release-label` and `stepfunctions test-state` (order area 6)

**OPTIONAL** (13b condition 3 lists both, `docs/agent-runs/phase-13b/human-gate.md:9`; a failure is documented evidence, not a blocker, `runbook-sunday.md:36`).

### 7a. EMR release label

COST: none. It reads a public EMR catalogue entry.

PowerShell 5.1 redirection (`>` and `2>&1`) writes UTF-16 and wraps errors, so the redirect runs in Git Bash:

```powershell
bash -c 'aws emr describe-release-label --release-label emr-spark-8.1.0 --region us-east-2 > docs/agent-runs/phase-17/logs/emr-describe-release-label.txt 2>&1; echo exit=$?'
Get-Content docs\agent-runs\phase-17\logs\emr-describe-release-label.txt -TotalCount 60
```

EXPECTED OUTPUT: `exit=0` and a JSON document with the release label and an `Applications` list (`preflight-checklist.md:34`). If Hadoop is not in the list, record that MapReduce availability on this label is UNVERIFIED (`preflight-checklist.md:34`).

FAILURE: any non-zero exit or an error text in the file is itself the evidence; keep the file. `.txt` is not git-ignored, so the file shows as untracked: force-add or commit it yourself (`needs-human.md:67`). The EMR steps after this one are blocked by B1-B6 (`scripts/reproduce/steps/README.md:14-23`).

### 7b. `aws stepfunctions test-state` on a Pass or a Choice state only

COST: AWS's price for `TestState` is **UNVERIFIED** (no repo file); expect none or negligible (INFERRED). It is not a get or describe call: it executes the state you give it, so a Task state would call the real service (`needs-human.md:46`; `preflight-checklist.md:35`, both INFERRED, not checked against AWS docs). **Never pass a Task state.**

Which of the project's real states are Pass or Choice (`infra/terraform/modules/pipeline/main.tf`):

- `ValidateInput`: Choice, JSONata (`:276-284`).
- `MaybeLoad`: Choice, JSONPath (`:391-402`).
- There is **no Pass state**. All others are Task, Map, Fail or Succeed.
- The real state machine does not exist until `emr_enabled` is true (`:489`, `count = local.enabled`; `dev.tfvars:104`). So tonight you test a stand-in definition, not the real one. The file's own note says the JSONata was never executed and that the check to run is `test-state` on `ValidateInput` with a one-step input, to confirm `$lookup` keeps a one-element array (`main.tf:86-88`, `:178-182`). The Choice example below tests exactly that expression on a stand-in. The real `ValidateInput` is not testable without the rendered definition (`aws stepfunctions validate-state-machine-definition` is a read-only API the file mentions, `:86-88`; whether it applies to the unapplied definition: UNVERIFIED).

Whether `test-state` needs a role ARN for a Pass or Choice state: **UNVERIFIED** (no repo file says; I believe it is optional for states that call no service, from memory only). Try without it first.

```powershell
# Stand-in states, written OUTSIDE the repository.
@'
{"Type":"Pass","Result":{"checked":true},"End":true}
'@ | Set-Content -Encoding ascii "$priv\pass-state.json"

@'
{"Type":"Choice","QueryLanguage":"JSONata","Choices":[{"Condition":"{% $type($lookup($states.input, 'steps')) = 'array' %}","Next":"Yes"}],"Default":"No"}
'@ | Set-Content -Encoding ascii "$priv\choice-state.json"

@'
{"steps":[{"name":"one"}]}
'@ | Set-Content -Encoding ascii "$priv\one-step-input.json"

# Pass state.
aws stepfunctions test-state --definition "file://$privF/pass-state.json" --input "file://$privF/one-step-input.json" --region us-east-2

# Choice state (the one-element-array check from main.tf:178-182).
aws stepfunctions test-state --definition "file://$privF/choice-state.json" --input "file://$privF/one-step-input.json" --region us-east-2
```

EXPECTED OUTPUT: JSON with `"status": "SUCCEEDED"`; for the Pass state an `output` of `{"checked":true}`; for the Choice state `"nextState": "Yes"` if `$lookup` kept the one-element array, `"No"` if it did not (those field names are from memory: UNVERIFIED). Save what you see in `docs/agent-runs/phase-17/logs/`, redacted.

FAILURE: an error saying a role is required: add `--role-arn <ARN of an existing IAM role Step Functions can assume>`. Terraform's state-machine role exists only with `emr_enabled` (`modules/identity/main.tf:11`; `pipeline_roles.tf:2-5`), so before the apply you have none; in that case stop and record the JSONata check as UNVERIFIED (`preflight-checklist.md:35`). An error that the definition's `Next` state does not exist: UNVERIFIED how `test-state` treats it; record it. An `AccessDenied` from a read-only profile is expected (INFERRED, `preflight-checklist.md:35`); use your own admin credentials.

---

## 8. First local `docker build` of query-api and loader (order area 7)

**REQUIRED FOR DEPLOY.** COST: none for the build (local; the base-image pull is a public download, `deploy.sh:194`). **Pushing to ECR is after the apply and costs money** (ECR storage, scan and NAT data transfer: the repo gives no figure, INFERRED small).

How the images are built (nothing here is invented): there is no hand-written Dockerfile. `packaging/images.tsv:4-8` says: run `sbt -batch -no-colors <sbt_project>/Docker/stage`, then `docker build -t <repository url>:<tag> <context_dir>`. The rows (`images.tsv:11-12`):

| image | sbt project | context dir | entrypoint |
|---|---|---|---|
| query-api | services | `modules/services/target/docker/stage` | `/opt/docker/bin/query-api` |
| loader | storage | `modules/storage/target/docker/stage` | `/opt/docker/bin/loader --` |

`deploy.sh build-push` runs exactly `sbt -batch -no-colors services/Docker/stage storage/Docker/stage` and then `docker build --pull --label org.opencontainers.image.revision=<sha> ... -t <url>:<sha> <context>` (`deploy.sh:197-200`, `:220-224`). `sbt dockerStage` is an alias for both stage tasks (`build.sbt:219`). `scripts/package.sh` does the same plus the two job jars and checksums, and refuses a dirty tree unless `--allow-dirty` (`package.sh:10-14`, `:230-231`, `:408`); it is not needed for this first build.

Local prerequisites (preflight L1-L7): Docker Desktop running; JDK 17; sbt; **free space on C:** several GB. No figure is recorded in the repo (`preflight-checklist.md:50`); `needs-human.md:95-99` records C: falling to 2.9 GB and a JVM abort for "paging file too small" on attempt 4, so check space and free memory first. **One sbt at a time**: start no other sbt while this runs (`CLAUDE.md`). The stage time is not recorded anywhere; sbt packaging is a long run (a full `sbt check` takes about 15 minutes, `CLAUDE.md`).

```powershell
docker version                              # needs BOTH Client and Server sections (daemon running)
Get-PSDrive C | Select-Object Used, Free    # Free is bytes
$sha = (git rev-parse HEAD).Trim()

sbt -batch -no-colors services/Docker/stage storage/Docker/stage

docker build --pull --label "org.opencontainers.image.revision=$sha" --label "org.opencontainers.image.source=scholarchain" --label "org.opencontainers.image.title=query-api" -t "scholarchain-query-api:prep-$($sha.Substring(0,12))" modules/services/target/docker/stage
docker build --pull --label "org.opencontainers.image.revision=$sha" --label "org.opencontainers.image.source=scholarchain" --label "org.opencontainers.image.title=loader"    -t "scholarchain-loader:prep-$($sha.Substring(0,12))"    modules/storage/target/docker/stage

# The contract deploy.sh enforces before any push (deploy.sh:139-159).
docker image inspect --format '{{json .Config}}' "scholarchain-query-api:prep-$($sha.Substring(0,12))"
docker image inspect --format '{{json .Config}}' "scholarchain-loader:prep-$($sha.Substring(0,12))"
```

EXPECTED OUTPUT: sbt ends with `[success]` for both stage tasks and each `.../stage/Dockerfile` exists. Two `docker build` runs end with `naming to docker.io/library/scholarchain-...`. The inspect output shows, for query-api: `"Entrypoint":["/opt/docker/bin/query-api"]`, `"User":"1001:0"`, `"ExposedPorts":{"8080/tcp":{}}`, the revision label equal to `$sha`; for loader: `"Entrypoint":["/opt/docker/bin/loader","--"]`, `"User":"1001:0"`, no exposed port, the revision label (`deploy.sh:139-159`; `images.tsv:11-12`). Any other value is what `deploy.sh` would refuse before a push. (The `prep-` tags are local names only: they are never pushed. `deploy.sh` rebuilds and tags its own images, `package.sh:12-14`; `docs/runbook.md:45`.) The first real `docker build` has never run: UNVERIFIED so far (`docs/runbook.md:45`; `phase-13b/human-gate.md:9`). A success tonight is the evidence; keep the sbt and docker output (redacted).

FAILURE: `docker version` shows no Server: start Docker Desktop. sbt out of memory or "paging file too small": close heavy programs, free C:, retry (`needs-human.md:98-99`). `docker build` cannot pull the base image `eclipse-temurin:17.0.21_9-jre` (`deploy.sh:194`): a network problem. A `Dockerfile is missing` message: the stage step did not finish. Stale stage directories already exist from earlier runs; `Docker/stage` recreates them (INFERRED from the stager, `deploy.sh:195-196`). A different `Entrypoint`, `User`, or port set: report to build-engineer through the orchestrator; do not push.

**The push (after the apply only).** The ECR repositories are created by the apply (`modules/runtime/main.tf:58`) and `build-push` reads them from Terraform state (`deploy.sh:170-178`), so it cannot run before the apply. Then, with a clean working tree (`deploy.sh:165`) and your credentials:

```powershell
bash scripts/deploy/deploy.sh dev build-push
```

It rebuilds with the staged context, pushes `<ecr url>:<full HEAD sha>`, waits for the scan and fails on any CRITICAL finding (`deploy.sh:16-27`, `:229-239`). The push and the scan are yours to run (agents only run it after a recorded approval, `deploy.sh:6-9`). COST: ECR storage and scan; no figure in the repo (INFERRED small). Next, still after the apply: `bash scripts/deploy/deploy.sh dev plan` (needs the three secret ARNs from step 5 and `services_graph_run_id`, `plan.sh:113-118`), review, your apply, then `deploy.sh dev verify`. The graph load (A8(b)) and the overlay are in `docs/runbook-sunday.md`.

---

## Gaps and things I could not confirm from files (UNVERIFIED)

- The Voyage host a given key needs (step 2), the model name `voyage-3.5-lite`, the `ai.mongodb.com` path, and Voyage's request and response shapes (`Embedders.scala:207`; `phase-13b/human-gate.md:91-94`).
- Neptune engine version and parameter-group family, the Voyage model and `embedding_dimensions`, and the distance metric: no verified value in the repo (step 4).
- Whether `test-state` needs a role ARN for a Pass or Choice state, its price, and its output field names (step 7b).
- Secrets Manager, ECR and ACM pricing: no repo file; every figure marked INFERRED is from memory.
- Whether a Windows-style backslash path would also work for `SCHOLARCHAIN_*` variables under Git Bash: I used forward slashes because `common.sh:165-166` applies `basename` and `dirname` (INFERRED; not run).
- `curl.exe -H @file` (step 2) needs curl 7.55 or later: check `curl.exe --version`. Not checked.
- `aws --version`: whether your AWS CLI accepts `--secret-string file://...` on Windows paths (step 5). Not checked.
- `git status infra/terraform` after `terraform init` (step 3): init may rewrite `.terraform.lock.hcl`, and then `plan.sh` refuses (`common.sh:135-142`). Not checked.
- The first run of any command in this file: none has been run.
