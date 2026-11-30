# Phase 17: Sunday commands (HUMAN-RUN, DRAFT)

Status: DRAFT, written by documentation-engineer on 2026-11-29 on the human's order, from the scripts and docs named in each comment. **Nothing here has been run.** Every command is for the human, in their own terminal. No agent runs any of it. All commands are Git Bash (bash 4.4 or later) from the repository root unless a block says PowerShell. `UNVERIFIED` marks anything the scripts and docs do not confirm. A cost or price not stated in a repo file is marked INFERRED.

## Cost and time (read first)

Costs money:
- **Step 1 (apply): billing starts.** The base plan recorded in `docs/agent-runs/phase-17/logs/plan-checksum.txt` is `add=130 change=0 delete=0 replace=0` (made by `run-prep.ps1`; the plan you apply must be re-made, see step 1). It creates the NAT gateway (one, `dev.tfvars:28-30`), one Neptune Serverless cluster (1 to 4 NCU, `dev.tfvars:39-41`), KMS keys, S3 Vectors, DynamoDB tables, ECR and a 25 USD budget. Repo figure: the dev baseline is about 155-170 USD/month, INFERRED list prices, "tear the stack down the same day" (`dev.tfvars:21-25`). That is about 0.21 to 0.23 USD per hour (arithmetic in `prep-commands.md:364`, INFERRED). The budget only alerts (`dev.tfvars:21-23`).
- Step 2: ECR storage and scan (no repo figure, INFERRED small). Deploy apply adds one query-api task, about 18 USD/month (`dev.tfvars:67-69`, INFERRED).
- Step 3: the loader task (Fargate; `--stages neptune` makes no model call, `stage-local-graph-run.sh:22-24`). `s3vectors` embeds through the billed provider and needs `--approved-cost-ref` (not used below).
- Step 4: free, except the optional `query-smoke.sh`, which spends model and embedding budget (`query-smoke.sh:13-15`).
- Step 5: the window adds the load balancer (about 0.0225 USD/h plus LCU) and up to 3 tasks (about 0.074 USD/h), INFERRED (`dev.experiment-d.tfvars.example:24-27`). Experiment D worst case 7.81 USD, INFERRED, against the 25 USD cumulative cap (`load-tests/README.md:27,135-139`).
- Step 6 costs nothing itself. Billing continues until the teardown apply ends. Three secrets cost about 0.40 USD each per month, INFERRED (`prep-commands.md:254`).

Time budget (offsets, not measurements; `docs/runbook-sunday.md`, sections B and D): base apply T+0:10, images T+0:30, deploy apply T+1:00, graph load T+1:15, window opens T+1:45, smoke T+2:00, Experiment D run planned 51 min (`load-tests/README.md:117`), teardown starts T+4:00 and ends about T+4:35.

**Order of execution (dependencies, not numbering):** preconditions, 1, 2.1-2.3, 3.1-3.6, 2.4-2.7, 3.7-3.12, 5.1-5.7, 4, 5.8-5.10, 6. Reasons: a deploying plan needs `services_graph_run_id` (`plan.sh:113-117`); query-api reads the neptune manifest once at start-up, so the upload must exist before the first task starts (`runbook-sunday.md:67-69`); the loader task definition exists only after the deploying apply (`runbook-sunday.md:66`); `/healthz` and `/readyz` are reachable only after the ALB exists (`smoke-test.sh:31-34`).

## Preconditions (before step 1)

```bash
cd <repository root>   # your own path

# P1. Clean tree AFTER this file (sunday-commands.md) is committed: expect NO output. The check is `git status --porcelain --untracked-files=normal` (common.sh:129-131), so an untracked file fails it too; deploy.sh refuses any dirty tree (deploy.sh:60,165,201,247,308); plan.sh only checks infra/terraform (plan.sh:69).
# terraform init can dirty infra/terraform/.terraform.lock.hcl (common.sh:135-141): if it shows here, run the providers lock command common.sh prints and commit.
git status --short
# plan-checksum.txt and prep-run-summary.txt are committed (commit f29a82a), so they no longer show as modified.

# P2. Plan commit = HEAD. The plan file name carries the first 12 characters of HEAD (plan.sh:70,122). Nothing else binds them: deploy.sh has no apply and takes no plan file (deploy.sh:35-41), and terraform apply does not compare commits.
git rev-parse HEAD
grep -o 'head: [0-9a-f]*' docs/agent-runs/phase-17/logs/plan-checksum.txt   # if this is not the HEAD above, that plan is from another commit: do not apply it
# The plan in plan-checksum.txt was made at HEAD b8adf9d. Every later commit changes HEAD, and a plan file name carries the HEAD sha12, so Step 1 makes a NEW plan at the HEAD you deploy from with: bash scripts/deploy/plan.sh dev

# P3. Environment, set in THIS window (a new window does not inherit). Forward slashes: the scripts use basename/dirname on these paths (common.sh:165-166); files must be outside the repo (common.sh:170-172).
export AWS_REGION=us-east-2 AWS_DEFAULT_REGION=us-east-2          # dev.tfvars:15; prep-commands.md:48
export SCHOLARCHAIN_BACKEND_CONFIG="$(cygpath -m "$USERPROFILE")/sc-private/dev.backend.hcl"   # common.sh:20-22,176-178
export SCHOLARCHAIN_LOCAL_TFVARS="$(cygpath -m "$USERPROFILE")/sc-private/dev.local.tfvars"    # common.sh:23-25; file name must be dev.local.tfvars (common.sh:165)
# export AWS_PROFILE=<your profile>   # only if you use a named profile; no script sets it (UNVERIFIED which profile run-prep.ps1 used; run-prep-commands.md:26)
U="$(cygpath -u "$USERPROFILE")"      # used by the blocks below

# P4. Check the files and that no ambient Terraform setting is set (common.sh:231-238). Expect: both Test lines print OK; env prints nothing.
test -f "$SCHOLARCHAIN_BACKEND_CONFIG" && echo backend OK
test -f "$SCHOLARCHAIN_LOCAL_TFVARS" && echo tfvars OK
env | grep -E '^(TF_VAR_|TF_CLI_ARGS|TF_WORKSPACE)' | cut -d= -f1

# P5. Tools. docker must show BOTH Client and Server (daemon running); deploy.sh build-push needs docker, sbt, sha256sum (deploy.sh:163); every script needs git, jq, aws, terraform (deploy.sh:74).
docker version | grep -E '^(Client|Server)'
aws --version; terraform version | head -1; jq --version; bash --version | head -1; git --version
command -v sbt sha256sum openssl curl
curl --version | head -1      # Git Bash curl; Windows curl (Schannel) with --cacert is UNVERIFIED (needs-human.md:74)
# C: free space: sbt Docker/stage and docker build need several GB (needs-human.md:95-99, prep-commands.md:442)

# P6. AWS session (needed by every script below except stage-local-graph-run.sh, make-selfsigned-cert.sh and run-load-d.sh). Prints the account to your screen only.
aws sts get-caller-identity --query Account --output text
```

Which commands need what:
- **AWS session (your own credentials):** `plan.sh`, `deploy.sh` (all subcommands), `smoke-test.sh`, `query-smoke.sh`, `cleanup.sh`, every `aws` and `terraform` command below (S3 backend read, `common.sh:36-42`). `stage-local-graph-run.sh` is offline (`:6-10`). `make-selfsigned-cert.sh` makes no AWS call (`:3-4`). `run-load-d.sh` needs no AWS credentials: it calls only the ALB, its usage lists only `--target`, `--graph-run-id`, `--phases`, `--cacert`, `--connect-to` and `--dry-run`, and a search of the file finds no `aws` (README:30-45).
- **Provider keys (`VOYAGE_API_KEY`, `ANTHROPIC_API_KEY`):** none of the commands below reads them. Only `run-prep.ps1` reads them on your machine, and the containers read them from Secrets Manager (`prep-commands.md:41`). Do not set them for this file.
- **API token (`%USERPROFILE%\sc-private\api-token.txt`, written by `run-prep.ps1`):** only `query-smoke.sh` (`SMOKE_API_TOKEN`, `query-smoke.sh:44-47`) and `run-load-d.sh` (`SCHOLARCHAIN_API_TOKEN`, `load-tests/README.md:42`). The commands below read it into a variable and never print it.

## 1. Base plan and apply (COSTS MONEY from the apply)

```bash
# 1.1 New plan at the current HEAD, no image tag, so no ECS service yet (plan.sh:14-15,104-112).
bash scripts/deploy/plan.sh dev
# Read the "==> PLAN FILE" line. Review: "==> PLAN SUMMARY add=... change=0 delete=0 replace=0" (the old plan: add=130), "==> PLAN SAFETY none", every "==> SECURITY-CHANGE" (plan.sh:140-228). Stop on any DESTRUCTIVE or SAFETY-REDUCING line.

# 1.2 The plan belongs to HEAD (name carries the 12-character sha) and its checksum.
PLAN="$(ls -t infra/terraform/plans/dev-*.tfplan | head -1)"; echo "$PLAN"
case "$PLAN" in *"dev-$(git rev-parse HEAD | cut -c1-12)-"*) echo "plan is from HEAD" ;; *) echo "STOP: plan is from another commit" ;; esac   # plan.sh:122
sha256sum "$PLAN"      # record it. The plan recorded in plan-checksum.txt (made at HEAD b8adf9d) had sha256 fb6107434be9b6eaf8c67382e401fe449b7f5f737141f96037d497a7a881471c; a plan made at a later HEAD has a different value, which is expected.

# 1.3 Apply. No confirmation argument: apply of a saved plan file takes none (plan.sh:7-10; deploy.sh:10-13). Human only.
terraform -chdir=infra/terraform apply "plans/$(basename "$PLAN")"
```

## 2. Images and the deploy (images first, services after)

```bash
# 2.1 Clean tree again (build-push refuses a dirty tree, deploy.sh:165). Expect no output.
git status --short

# 2.2 Build and push query-api and loader (rows of packaging/images.tsv:11-12). It also does the ECR login itself, so there is no separate login step (deploy.sh:203-206).
# It runs sbt services/Docker/stage storage/Docker/stage (deploy.sh:197-200), docker build, an image-contract check, docker push, then waits for the scan (deploy.sh:220-239). One sbt at a time. Long run.
bash scripts/deploy/deploy.sh dev build-push
# PITFALL (task2-docker-build-query-api-attempt1.txt; needs-human.md:102): a build can write only to the build cache and load no image. The script inspects the local image BEFORE pushing (deploy.sh:141,225-226): "==> FAIL docker image inspect failed" means nothing was pushed. Then:
docker images
bash scripts/deploy/deploy.sh dev build-push      # idempotent: an image whose tag exists in ECR is skipped (deploy.sh:184-185). Cause of the cache-only build: not diagnosed.

# 2.3 Check both tags exist in ECR (repository names scholarchain-dev/query-api and scholarchain-dev/loader: prep-commands.md:357).
for r in query-api loader; do aws ecr describe-images --repository-name "scholarchain-dev/$r" --image-ids "imageTag=$(git rev-parse HEAD)" --query 'imageDetails[0].imageDigest' --output text; done

# DO 3.1-3.6 NOW (stage and upload the graph, set services_graph_run_id), THEN CONTINUE HERE.

# 2.4 Deploy plan: checks the images exist for HEAD, then runs plan.sh --image-tag <HEAD sha> (deploy.sh:35-37,305-320). Needs the three secret ARNs and services_graph_run_id in the local tfvars (plan.sh:113-117; common.sh:210-219).
bash scripts/deploy/deploy.sh dev plan
# Review as in 1.1. Expect "==> CHECK deploy-keys PASS" and a SECURITY-CHANGE for the task definition's container secrets (plan.sh:117,218-220).

# 2.5 Apply the deploy plan (human only; wait_for_steady_state is false, deploy.sh:43-44).
PLAN="$(ls -t infra/terraform/plans/dev-*.tfplan | head -1)"; echo "$PLAN"
case "$PLAN" in *"dev-$(git rev-parse HEAD | cut -c1-12)-"*) echo "plan is from HEAD" ;; *) echo "STOP" ;; esac
terraform -chdir=infra/terraform apply "plans/$(basename "$PLAN")"

# 2.6 Verify: state tag = HEAD, query-api stable, rolloutState COMPLETED, then smoke-test.sh (deploy.sh:38-41,322-389). Ingress is off here, so /readyz is NOT probed (deploy.sh:44-47).
bash scripts/deploy/deploy.sh dev verify

# 2.7 Services run only after the images exist: deploy.sh plan refuses a missing image (deploy.sh:316).
```

## 3. Graph load (A8(b), `--stages neptune`)

Source directory, checked against the files:
- **The Group 2 fixture is not available.** `docs/agent-runs/phase-16/graph-fixture-runs/run2-SUCCEEDED-phase16-graph-fixture-20261129T035424Z-81f1d9efee76/` holds only `raw/`, `derived/`, `manifest.txt`, `run-record.json` and `run.log`. It has **no `pipeline-out/run-<hex>`**: the filed copy excluded `pipeline-out`, `checkpoints` and `fixture-input` (`needs-human.md:98`; the directory listing). The staging script needs `<run>/load-manifests/neptune.json` (`stage-local-graph-run.sh:156`). To use the fixture you must re-run the approved Group 2 experiment, which is blocked by re-approval (`needs-human.md:93,99`, item 18), or use the fallback below.
- **Fallback (checked in the backup):** `$USERPROFILE\sc-backup\pre-clean-2026-11-29\real-run-fb\run-9e270fd8e60121e2b155b5dd97f8aa200ca0ed9d018aa35e0e298d132d49b53d`. It holds `load-manifests/neptune.json` and `s3vectors.json`; `neptune.json` has manifestFormat `scholarchain-load-manifest`, formatVersion 1, runId `run:9e270fd8...b53d` (equal to the directory name), codeVersion `a7fd0dabec3c23bbf22ce313550fc67c5341f383` (clean hex). `real-run-1..3` in the same backup are the older format and are refused (`stage-local-graph-run.sh:64-66`).
- **Nothing needs copying back.** `--run-dir` takes any path whose last segment is `run-<64 hex>` (`:150-153`). The script copies it into a NEW staging directory outside the repository (`:163-171,203,209`), so the backup path can be passed directly. The original location (`modules/spark/target/real-run-fb/run-<hex>/`) matters only as the `source_run_dir` printed in the staging record (`:343`). Optional copy-back, not needed: `cp -r "$RUN" modules/spark/target/real-run-fb/` (Git Bash, after `mkdir -p modules/spark/target/real-run-fb`).
- Limitation to record: its Hadoop inputs were `-dirty` (`runbook-sunday.md:79`; `needs-human.md:78,80`, items 9 and 11): use it only as a load substrate.

```bash
# 3.1 Source run (the backup path; no copy back).
RUN="$U/sc-backup/pre-clean-2026-11-29/real-run-fb/run-9e270fd8e60121e2b155b5dd97f8aa200ca0ed9d018aa35e0e298d132d49b53d"
test -f "$RUN/load-manifests/neptune.json" && echo "source OK"
SEG="$(basename "$RUN")"      # this is the value of services_graph_run_id (stage-local-graph-run.sh:331)

# 3.2 Terraform reads (init and output only). Stage script :290-297.
terraform -chdir=infra/terraform init -backend-config="$SCHOLARCHAIN_BACKEND_CONFIG"
REGION="$(terraform -chdir=infra/terraform output -raw aws_region)"
BUCKET="$(terraform -chdir=infra/terraform output -json bucket_names | jq -r .data | tr -d '\r')"
PREFIX="$(terraform -chdir=infra/terraform output -json data_prefixes | jq -r .graph | tr -d '\r')"
echo "$BUCKET $PREFIX"      # the prefix must end in / (stage-local-graph-run.sh:142)

# 3.3 Stage. The staging dir must NOT exist, its parent must, and it must be outside the repo and the source (:163-180). Default --stages is neptune (:96). For s3vectors you would add --stages neptune,s3vectors --approved-cost-ref <ref> (:19,127-131): NOT used here.
STAGE="$U/sc-staging-graph"
bash scripts/reproduce/stage-local-graph-run.sh dev --run-dir "$RUN" --data-bucket "$BUCKET" --graph-prefix "$PREFIX" --staging-dir "$STAGE"
# Expect: "STAGED run:<hex>", "record: .../STAGING-RECORD.txt", "files: <N> (...)" (:371-377). On "REFUSED" (exit 2) stop. Never upload a directory that holds STAGING-FAILED.txt (:201-208).

# 3.4 The destination must be empty: expect NO output (:298-299).
DEST="s3://$BUCKET/${PREFIX}runs/$SEG/"
aws s3 ls "$DEST" --region "$REGION"

# 3.5 Upload (copy only, :300-301). Your principal needs s3:PutObject on the graph prefix and kms:GenerateDataKey on the data key (runbook-sunday.md:56).
aws s3 cp --recursive "$(cygpath -m "$STAGE/$SEG")" "$DEST" --region "$REGION"

# 3.6 Count: must equal <N> from the "files:" line (:302-303).
aws s3 ls --recursive "$DEST" --region "$REGION" | wc -l

# 3.6b Set the served graph run (stage :330-331). The key must appear once, uncommented, as run-<64 hex> (common.sh:183-185). Expect count 0 before.
grep -c '^[[:space:]]*services_graph_run_id' "$SCHOLARCHAIN_LOCAL_TFVARS"
printf '\nservices_graph_run_id = "%s"\n' "$SEG" >> "$SCHOLARCHAIN_LOCAL_TFVARS"
# NOW GO TO 2.4.

# --- after 2.6 passed (the loader task definition exists only while image_tag is set, runbook-sunday.md:59) ---

# 3.7 Loader network configuration and cluster names (stage :294-297,304-310). Expect one subnet per AZ and exactly one sg-.
CLUSTER="$(terraform -chdir=infra/terraform output -raw ecs_cluster_name)"
FAMILY="$(terraform -chdir=infra/terraform output -raw loader_task_family)"
NAME_PREFIX="$(terraform -chdir=infra/terraform output -raw name_prefix)"
IMAGE_TAG="$(terraform -chdir=infra/terraform output -raw image_tag)"
SUBNETS="$(aws ec2 describe-subnets --region "$REGION" --filters "Name=tag:Name,Values=$NAME_PREFIX-app-*" "Name=tag:Tier,Values=app" --query 'Subnets[].SubnetId' --output text | tr -s '\t ' ',')"
SG="$(aws ec2 describe-security-groups --region "$REGION" --filters "Name=group-name,Values=$NAME_PREFIX-loader" --query 'SecurityGroups[].GroupId' --output text)"
echo "subnets=$SUBNETS sg=$SG"

# 3.8 Pin ONE loader task definition revision and check its image tag equals IMAGE_TAG (stage :311-318). Stop on any STOP line.
TASKDEF="$(aws ecs describe-task-definition --region "$REGION" --task-definition "$FAMILY" --query 'taskDefinition.taskDefinitionArn' --output text)"
echo "loader task definition revision to use: $TASKDEF"
case "$TASKDEF" in arn:aws*:ecs:*:task-definition/"$FAMILY":[0-9]*) echo "revision ARN OK" ;; *) echo "STOP: '$TASKDEF' is not a revision ARN of $FAMILY" ;; esac
LOADER_IMAGE="$(aws ecs describe-task-definition --region "$REGION" --task-definition "$TASKDEF" --query 'taskDefinition.containerDefinitions[?name==`loader`].image | [0]' --output text)"
if [ "${LOADER_IMAGE##*:}" = "$IMAGE_TAG" ]; then echo "image tag OK: $LOADER_IMAGE"; else echo "STOP: $TASKDEF runs '$LOADER_IMAGE', not image tag '$IMAGE_TAG'"; fi

# 3.9 Run the loader on exactly that revision (stage :322-325). Costs a small Fargate run; no model call with neptune only.
PIPE_RUN="stage-local-$(echo "${SEG#run-}" | cut -c1-12)"
TASK="$(aws ecs run-task --region "$REGION" --cluster "$CLUSTER" --launch-type FARGATE --task-definition "$TASKDEF" \
  --network-configuration "awsvpcConfiguration={subnets=[$SUBNETS],securityGroups=[$SG],assignPublicIp=DISABLED}" \
  --overrides "{\"containerOverrides\":[{\"name\":\"loader\",\"command\":[\"--graph-run\",\"$SEG\",\"--stages\",\"neptune\"],\"environment\":[{\"name\":\"SCHOLARCHAIN_RUN_ID\",\"value\":\"$PIPE_RUN\"}]}]}" \
  --query 'tasks[0].taskArn' --output text)"
echo "task=$TASK"      # empty or None: read the failures in the run-task output and stop (:326)

# 3.10 Wait (repeat if the 10-minute waiter times out) and read the exit code: expect 0 (:327-329).
aws ecs wait tasks-stopped --region "$REGION" --cluster "$CLUSTER" --tasks "$TASK"
aws ecs describe-tasks --region "$REGION" --cluster "$CLUSTER" --tasks "$TASK" --query 'tasks[0].[lastStatus,stopReason,containers[0].exitCode]'

# 3.11 Re-plan after setting services_graph_run_id (stage :332-333). The ID was set in 3.6b before 2.4, so expect "plan reports no changes" (plan.sh:130). Keeps the deployed tag (plan.sh:104-108). If it shows a change, review and apply it yourself:
bash scripts/deploy/plan.sh dev
# 3.12 Apply only if 3.11 shows a change you approve (same apply line as 2.5). query-api reads the neptune manifest only at start-up (runbook-sunday.md:67); no script forces a new task: UNVERIFIED (runbook-sunday.md:69).
```

## 5 (part 1). Self-signed certificate and the one /32 ingress overlay (do before step 4)

```bash
# 5.1 Certificate, outside the repo (make-selfsigned-cert.sh:24-45). Default name scholarchain-dev.internal, 365 days. Refuses without the flag, and inside Claude Code (exit 3, :75-80). Writes <name>.key.pem (never print it) and <name>.crt.pem.
NAME=scholarchain-dev.internal
SELFSIGNED_CERT_HUMAN_RUN=1 bash scripts/deploy/make-selfsigned-cert.sh dev --out-dir "$U/sc-private/cert"
CRT="$(cygpath -m "$U/sc-private/cert/$NAME.crt.pem")"; KEY="$(cygpath -m "$U/sc-private/cert/$NAME.key.pem")"

# 5.2 Import into ACM: the command the script prints (:229-235). SECURITY CHANGE: needs your approval. The ARN is not a secret; keep it aside, NOT in the local tfvars until 5.4 (:237-243).
CERT_ARN="$(aws acm import-certificate --region us-east-2 --certificate "fileb://$CRT" --private-key "fileb://$KEY" --tags Key=Project,Value=scholarchain Key=Environment,Value=dev Key=ManagedBy,Value=human-exception-a9 --query CertificateArn --output text)"
echo "$CERT_ARN"

# 5.3 Your /32 (IPv4 only, variables.tf:671; this call shows your public IP to an AWS host: prep-commands.md:195).
MYIP="$(curl -s https://checkip.amazonaws.com | tr -d '\r\n')"; echo "$MYIP/32"

# 5.4 Open the window: back up the local tfvars, check no overlay key is there yet (expect NO output), append the four overlay keys (dev.experiment-d.tfvars.example:30-34,72-76; runbook-sunday.md:97).
cp "$SCHOLARCHAIN_LOCAL_TFVARS" "$SCHOLARCHAIN_LOCAL_TFVARS.pre-experiment-d"
grep -En '^[[:space:]]*(query_api_max_capacity|ingress_enabled|ingress_allowed_cidr|ingress_certificate_arn)[[:space:]]*=' "$SCHOLARCHAIN_LOCAL_TFVARS"
printf '\nquery_api_max_capacity  = 3\ningress_enabled         = true\ningress_allowed_cidr    = "%s/32"\ningress_certificate_arn = "%s"\n' "$MYIP" "$CERT_ARN" >> "$SCHOLARCHAIN_LOCAL_TFVARS"

# 5.5 Plan (keeps the deployed image tag; overlay:34-36). Expect creates for the ALB, listener(s), rules, target group, one 443 rule, tracking policy; an update of max 1 -> 3 and the service LB attachment; SECURITY-CHANGE lines for network exposure (overlay:37-41; plan.sh:201-227). Stop on any other destroy or replace. A non-/32 CIDR fails the plan (overlay:21-22).
bash scripts/deploy/plan.sh dev

# 5.6 Apply only after you explicitly approve the listed security changes (EXPENSIVE SCALE CHANGE and NETWORK EXPOSURE). Human only.
PLAN="$(ls -t infra/terraform/plans/dev-*.tfplan | head -1)"; echo "$PLAN"
terraform -chdir=infra/terraform apply "plans/$(basename "$PLAN")"

# 5.7 ALB DNS name (outputs.tf:31 per runbook-sunday.md:98).
ALB="$(terraform -chdir=infra/terraform output -raw ingress_dns_name)"; echo "$ALB"
```

## 4. /healthz and /readyz smoke (after 5.7; needs no token)

```bash
# 4.1 Direct probes, pinned to the self-signed certificate (make-selfsigned-cert.sh:10,248). Print only the status codes. Expect 200 and 200.
curl -sS -o /dev/null -w 'healthz %{http_code}\n' --cacert "$CRT" --connect-to "$NAME:443:$ALB:443" "https://$NAME/healthz"
curl -sS -o /dev/null -w 'readyz %{http_code}\n'  --cacert "$CRT" --connect-to "$NAME:443:$ALB:443" "https://$NAME/readyz"

# 4.2 The repo's smoke test (smoke-test.sh:12-22). --cacert must be an absolute path with a BEGIN CERTIFICATE line (:85-88); --connect-to must start with the --base-url host:443 (:109-114). Target health must be healthy by /readyz; /readyz not 200 FAILs on purpose (:36-41).
bash scripts/smoke/smoke-test.sh dev --expect-sha "$(git rev-parse HEAD)" --base-url "https://$NAME" --cacert "$CRT" --connect-to "$NAME:443:$ALB:443"

# 4.3 OPTIONAL, spends model and embedding budget: one real query (query-smoke.sh:20-40). Token read from the file into the command's environment only; never printed (the script unsets it and passes it to curl on stdin, :44-47). Needs your AWS creds with dynamodb:GetItem and kms:Decrypt on the data key (:48-53). The question is yours.
SMOKE_API_TOKEN="$(tr -d '\r\n' < "$U/sc-private/api-token.txt")" SMOKE_HUMAN_RUN=1 bash scripts/smoke/query-smoke.sh dev --base-url "https://$NAME" --question "<one question the loaded graph can answer>" --cacert "$CRT" --connect-to "$NAME:443:$ALB:443"
```

## 5 (part 2). Experiment D

```bash
# 5.8 Dry run: validates, prints the plan and INFERRED cost, sends and writes nothing (load-tests/README.md:35,40-41). Approval of manifest.txt is procedural, nothing checks it (runbook-sunday.md:20; needs-human.md:54).
bash load-tests/experiment-d/run-load-d.sh --target "https://$NAME" --cacert "$CRT" --connect-to "$NAME:443:$ALB:443" --graph-run-id "$SEG" --phases query,scale --dry-run

# 5.9 The run (planned 51 min, README:117). Token from the file into the environment, never on a command line; the runner unsets it before child processes (README:42). Ctrl-C ends it within seconds (README:44). It refuses unless /readyz answers 200 (README:43).
export SCHOLARCHAIN_API_TOKEN="$(tr -d '\r\n' < "$U/sc-private/api-token.txt")"
bash load-tests/experiment-d/run-load-d.sh --target "https://$NAME" --cacert "$CRT" --connect-to "$NAME:443:$ALB:443" --graph-run-id "$SEG" --phases query,scale
unset SCHOLARCHAIN_API_TOKEN

# 5.10 Derive tables from raw (runbook-sunday.md B13a). Scale-window evidence (B13b), archive (B13c) and the overlay revert B14-B15 are in runbook-sunday.md; step 6 below removes the ALB anyway, but restore the tfvars first (6.1).
bash load-tests/experiment-d/collect-load-d.sh load-tests/experiment-d/runs/<run id>

# Decision time: 12:00 in docs/runbook-sunday.md:34,128,130 and 13:00 in the human's latest order; the human decides; the default below is 13:00 per the human's order.
# DECISION RULE: skip Experiment D (do not run 5.8-5.10) if /readyz is not 200 by 13:00 local time, and report Experiment D and G5 as NOT RUN.
```

## 6. Teardown (human only; all data is lost; run the final cost check first)

```bash
# 6.0 Cost check while the budget still exists (runbook-sunday.md section C). Read-only.
aws budgets describe-budgets --account-id "$(aws sts get-caller-identity --query Account --output text)"

# 6.1 SKIP if runbook-sunday.md B14 already ran (B15 removes the .pre-experiment-d backup). Otherwise remove the overlay from the local tfvars; expect NO output from grep (overlay:47-50). The teardown plan then also removes the ALB, listener, target group and 443 rule: expect DESTRUCTIVE and SECURITY-CHANGE lines for them in 6.3.
cp "$SCHOLARCHAIN_LOCAL_TFVARS.pre-experiment-d" "$SCHOLARCHAIN_LOCAL_TFVARS"
grep -En '^[[:space:]]*(query_api_max_capacity|ingress_enabled|ingress_allowed_cidr|ingress_certificate_arn)[[:space:]]*=' "$SCHOLARCHAIN_LOCAL_TFVARS"

# 6.2 cleanup_mode = true, committed (plan.sh and cleanup.sh refuse a dirty infra/terraform: cleanup.sh:47-48,169). It lifts the safeguards and allows forced deletion of non-empty buckets and ECR repositories (cleanup.sh:49-53; runtime/main.tf:62 force_delete = var.cleanup_mode).
sed -i 's/^cleanup_mode = false/cleanup_mode = true/' infra/terraform/environments/dev.tfvars
git diff --stat
git add infra/terraform/environments/dev.tfvars
git commit -m "chore(infra): cleanup_mode = true for the dev teardown"

# 6.3 Plan and apply the safeguard change. Expect "==> SAFETY-REDUCING variable cleanup_mode=true" and the lifted safeguards (plan.sh:153-155,189-191). Human sign-off.
bash scripts/deploy/plan.sh dev
PLAN="$(ls -t infra/terraform/plans/dev-*.tfplan | head -1)"; echo "$PLAN"
terraform -chdir=infra/terraform apply "plans/$(basename "$PLAN")"

# 6.4 LIST mode: what a teardown would delete and what data is lost. Keep the output (cleanup.sh:15-17,54).
bash scripts/cleanup/cleanup.sh dev | tee "$U/sc-private/cleanup-list.txt"

# 6.5 Write the destroy PLAN (cleanup.sh does not destroy; it writes a plan file and prints the apply line, cleanup.sh:11-13,19-21,174-187). $ACCT is never printed here; the real check is cleanup.sh:165, which refuses unless it equals the account in state.
ACCT="$(aws sts get-caller-identity --query Account --output text)"
bash scripts/cleanup/cleanup.sh dev --prepare-teardown-plan --confirm-environment dev --confirm-account "$ACCT" --confirm-data-loss I-UNDERSTAND-ALL-DATA-IS-LOST
# Review the plan. Stop if it includes the Terraform state bucket (it should not, cleanup.sh:58-59).

# 6.6 THE DESTROY: the apply of the teardown plan, exactly as cleanup.sh prints it (cleanup.sh:56-57,185-186). Human only. No backup is kept (cleanup.sh:25-35). KMS keys are scheduled for deletion, not deleted at once (cleanup.sh:58).
TEARDOWN="$(ls -t infra/terraform/plans/dev-teardown-*.tfplan | head -1)"; echo "$TEARDOWN"
terraform -chdir=infra/terraform apply "plans/$(basename "$TEARDOWN")"
terraform -chdir=infra/terraform state list      # expect NO output

# 6.6b Revert the cleanup_mode commit from 6.2 on main, so the next plan is not a safeguards-off plan (the infra/terraform tree must be clean again). Do this after the destroy finished.
git revert --no-edit HEAD      # only if the 6.2 commit is still HEAD; otherwise git revert <that commit>
grep -n '^cleanup_mode' infra/terraform/environments/dev.tfvars      # expect cleanup_mode = false

# 6.7 The three Secrets Manager secrets (Terraform never created them: prep-commands.md:256; names: run-prep.ps1:153-157). Region us-east-2 (dev.tfvars:15).
# Option A, recovery window (7 to 30 days is the AWS CLI range, UNVERIFIED: no repo file; the name cannot be reused during the window, prep-commands.md:320):
for s in scholarchain/dev/voyage-api-key scholarchain/dev/anthropic-api-key scholarchain/dev/query-api-token; do
  aws secretsmanager delete-secret --secret-id "$s" --recovery-window-in-days 7 --region us-east-2
done
# Option B, explicit, immediate and not recoverable (use INSTEAD of A, never both):
#   aws secretsmanager delete-secret --secret-id "<name>" --force-delete-without-recovery --region us-east-2
# Gone? A shows a DeletedDate; B returns ResourceNotFoundException.
for s in scholarchain/dev/voyage-api-key scholarchain/dev/anthropic-api-key scholarchain/dev/query-api-token; do
  aws secretsmanager describe-secret --secret-id "$s" --region us-east-2 --query '{Name:Name,DeletedDate:DeletedDate}'
done

# 6.8 The Terraform state bucket (versioned; not managed by Terraform, backend.tf:3-9). Only AFTER 6.6 left an empty state. The name is read from your backend file (prep-commands.md:144-150), not hard-coded. cleanup.sh:58-59 says this bucket is KEPT by design: deleting it is your separate, deliberate choice, not part of the teardown.
SB="$(sed -n 's/^[[:space:]]*bucket[[:space:]]*=[[:space:]]*"\([^"]*\)".*/\1/p' "$SCHOLARCHAIN_BACKEND_CONFIG" | tr -d '\r')"; echo "$SB"
# Confirm the only key is this project's state (scholarchain/dev/terraform.tfstate per the backend file, plus its lock file) and that no other environment or project shares the bucket. Stop if any other key is listed.
aws s3 ls "s3://$SB" --recursive
aws s3api list-object-versions --bucket "$SB" --region us-east-2 --query '{versions:length(Versions||`[]`),markers:length(DeleteMarkers||`[]`)}'
# The next commands write del-versions.json and del-markers.json into sc-private (outside the repo; they hold only keys and version IDs). Delete every version, then every delete marker (each call handles up to 1000 keys; a state bucket is small, UNVERIFIED count). If a query prints {"Objects": null}, that kind is empty: skip its delete-objects.
aws s3api list-object-versions --bucket "$SB" --region us-east-2 --output json --query '{Objects:Versions[].{Key:Key,VersionId:VersionId}}' > "$U/sc-private/del-versions.json"
aws s3api delete-objects --bucket "$SB" --region us-east-2 --delete "file://$(cygpath -m "$U/sc-private/del-versions.json")"
aws s3api list-object-versions --bucket "$SB" --region us-east-2 --output json --query '{Objects:DeleteMarkers[].{Key:Key,VersionId:VersionId}}' > "$U/sc-private/del-markers.json"
aws s3api delete-objects --bucket "$SB" --region us-east-2 --delete "file://$(cygpath -m "$U/sc-private/del-markers.json")"
aws s3api delete-bucket --bucket "$SB" --region us-east-2
# NOTE: `aws s3 rb "s3://$SB" --force` removes only current objects, then the bucket; on a versioned bucket the old versions and delete markers keep it non-empty and the delete fails (AWS CLI behaviour, UNVERIFIED: no repo file). Use the commands above.
```

One line: **`terraform destroy` (the teardown plan) removes only `infra/terraform` resources.** These are separate, and each has a check that it is gone:
- **Secrets (6.7):** `describe-secret` shows `DeletedDate` or `ResourceNotFoundException`.
- **State bucket (6.8):** `aws s3api head-bucket --bucket "$SB" --region us-east-2` fails with 404 or `NoSuchBucket`.
- **Self-signed certificate in ACM** (it is not in Terraform; it can be deleted only after the ALB that used it is gone): use the `CERT_ARN` from 5.2 if that shell is still open (`echo "$CERT_ARN"`). Otherwise find it by the tag the import set (`Project=scholarchain`, `Environment=dev`, `ManagedBy=human-exception-a9`, `make-selfsigned-cert.sh:235`): list `aws acm list-certificates --region us-east-2 --query 'CertificateSummaryList[].CertificateArn' --output text`, check each with `aws acm list-tags-for-certificate --region us-east-2 --certificate-arn "<arn>"`, and never match by domain name alone. Then `aws acm delete-certificate --region us-east-2 --certificate-arn "$CERT_ARN"` and rerun the list: the ARN must be gone. Whether ACM refuses while a listener still uses it is UNVERIFIED (AWS behaviour, no repo file).
- **ECR images and repositories:** the repository module sets `force_delete = var.cleanup_mode` (`infra/terraform/modules/runtime/main.tf:62`), so the destroy removes non-empty repositories only because 6.2-6.3 applied `cleanup_mode = true` first. Check: `aws ecr describe-repositories --region us-east-2 --query 'repositories[].repositoryName'` lists no `scholarchain-dev/...`. Local Docker images stay: `docker images | grep -E 'query-api|loader'`, remove with `docker rmi` if you want.
- **Local files:** `$USERPROFILE/sc-private` (tfvars with the account ID and emails, backend file, the certificate key, `api-token.txt`: keep the token in your password manager first, `prep-commands.md:275-279`), `$USERPROFILE/sc-staging-graph`, and `infra/terraform/plans/*.tfplan` (git-ignored plan files with account details). First copy `cleanup-list.txt` (6.4, in sc-private) to your evidence folder, then guard against an empty variable and remove: `test -n "$USERPROFILE" && rm -rf "$U/sc-private" "$U/sc-staging-graph"`, then check with `ls "$U"`. The backup `sc-backup/pre-clean-2026-11-29` is yours to keep or delete.

## Sources

`scripts/deploy/deploy.sh`, `plan.sh`, `lib/common.sh`, `make-selfsigned-cert.sh`, `run-prep.ps1:153-157`; `scripts/reproduce/stage-local-graph-run.sh`; `scripts/smoke/smoke-test.sh`, `query-smoke.sh`; `scripts/cleanup/cleanup.sh`; `packaging/images.tsv`; `infra/terraform/environments/dev.tfvars`, `dev.experiment-d.tfvars.example`; `infra/terraform/modules/runtime/main.tf:62`; `load-tests/README.md`; `docs/runbook-sunday.md`; `docs/agent-runs/phase-17/prep-commands.md`, `run-prep-commands.md`, `needs-human.md`, `logs/plan-checksum.txt`.

## UNVERIFIED (collected)

- Windows or Git Bash curl `--cacert` pinning against a real ALB (`needs-human.md:74`); that the ALB listener accepts the imported self-signed certificate (`runbook-sunday.md:113`).
- No script forces a new query-api task after a manifest upload (`runbook-sunday.md:69`).
- Secrets Manager recovery-window range, `aws s3 rb --force` on a versioned bucket, and ACM delete while a listener uses the certificate: AWS behaviour, not in any repo file.
- The cause of the cache-only `docker build` (`needs-human.md:102`).
- `/v1/query` semantic step against a run with no loaded vectors (`stage-local-graph-run.sh:27-29`).
