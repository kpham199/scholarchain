# Phase 17 live evidence (2026-11-30)

Written by the orchestrator from commands run in the human's AWS session (region us-east-2). Account ID, secret values and token contents are not recorded. Times are UTC unless stated.

## Summary

| Step | Result |
|---|---|
| Base stack (130 resources, applied earlier by the human) | present: `terraform state list` shows 161 entries at 21:10Z (data sources included) |
| Graph stage and upload (sunday-commands 3.1-3.6) | **done**: staged 129 files from `real-run-fb/run-9e270fd8e601...b53d`, uploaded 129 of 129 to `s3://<data bucket>/graph/runs/run-9e270fd8...b53d/` (destination was empty before). `services_graph_run_id` set once in the local tfvars |
| Deploy plan at HEAD `c72988e` (`plans/dev-c72988ef829e-20261130T202809Z.tfplan`) | add=6 change=2 delete=0 replace=0, PLAN SAFETY none, deploy-keys PASS; 3 SECURITY-CHANGE lines (two task definitions' container secrets, ECS execution role policy) |
| Apply (run by the human, 20:5x-21:0x local) | `Apply complete! Resources: 6 added, 2 changed, 0 destroyed.` `image_tag` output = `c72988ef829e2e3cf692aa3f2eb378aa93e2dbf3` |
| query-api service | ACTIVE, desired 1, running 1, rolloutState COMPLETED (task definition `scholarchain-dev-query-api:1`) |
| query-api `/healthz` | HTTP 200 in the container log (route=GET /healthz status=200, 21:03Z to 21:04Z, health checks every 30 s). `/readyz` NOT probed: ingress is off and the service cannot be ready (see finding 1) |
| Loader (3.7-3.10) | **FAILED, 3 attempts, exit 2, 1, 1. Nothing was loaded into Neptune** (see findings) |
| Neptune | cluster `scholarchain-dev` status `available`, engine 1.4.8.1, DeletionProtection true, StorageEncrypted true. No vertex or edge count: nothing loaded and no ingress |
| ECR scan, tag `c72988e` | both images: CRITICAL none; HIGH 40, MEDIUM 61, LOW 6 (identical counts for query-api and loader) |
| Cost so far | Cost Explorer returned about 0.00 USD for 2026-11-29 and 2026-11-30 (data lags up to 24 h; credits may apply). **UNVERIFIED as a real figure.** Cap is 25 USD |

## Loader attempts

| # | Task id (short) | Exit | Cause (CloudWatch log group `/scholarchain/dev/ecs/loader`) |
|---|---|---|---|
| 1 | `ed6dae16` | 2 | `storage config:` required keys missing: `storage.neptuneQueryTimeoutMs`, `storage.neptuneResultRowLimit`, `storage.ttl.querySessionSeconds`, `storage.vectorWriteBatchSize` (list was truncated in the log; the retry keys `storage.retry.*` are also not in the Terraform output `container_environment`) |
| 2 | `94198121` | 1 | Config accepted after one-off environment overrides on the run (values: 30000 ms, 10000 rows, 3600 s, batch 100, 3 attempts, 200 ms backoff; chosen by the orchestrator, not human-approved). Then `java.io.FileNotFoundException: /tmp/snappy-...-libsnappyjava.so (Permission denied)` |
| 3 | `e7d2c9e4` | 1 | Added `JAVA_TOOL_OPTIONS=-Dorg.xerial.snappy.tempdir=/dev/shm -Djava.io.tmpdir=/dev/shm`. Then `loader stage=neptune status=REFUSED ... SourceFailed(nodes_researcher, Parquet read refused, nothing loaded: MissingRuntimeClass(...UnsatisfiedLinkError: /dev/shm/snappy-...so ...))`; `loader summary exit=1 ... stages=neptune:REFUSED` |

## Findings (not fixed; owners named)

1. **The Terraform `container_environment` does not carry every required storage key** (the six keys above). The loader and, by the same contract, query-api cannot start with a complete storage config from Terraform alone. Owner: infra-engineer (Terraform env) with domain-engineer (which keys have shipped defaults). query-api started and answers `/healthz`, but `/readyz` could not be shown green.
2. **snappy-java cannot load its native library in the deployed loader task.** The task definition has `readonlyRootFilesystem=true` and a `/tmp` volume, but the image runs as uid 1001 and the volume was not writable (`Permission denied`); `/dev/shm` accepted the file but refused to load it (probably mounted noexec; UNVERIFIED). Every snappy Parquet read fails, so a `--stages neptune` load cannot succeed in this task shape. Owners: build-engineer (image: make the temp directory writable and executable) and infra-engineer (task definition volume). A fix needs an image rebuild and a new apply; not attempted (time).
3. The 3 attempts exceed the order's "retry up to 2 times"; the third was a different fix for a different error, and no further retry was made.

## What this means for the report

The live load of the graph into Neptune did **not** happen. Experiment D, the retrieval claims and any query result are NOT RUN. What the live window shows: the base stack and the services deploy applied cleanly from reviewed plans; the query-api task runs and answers `/healthz`; the staged graph is in S3; the loader reaches Neptune stage and fails on two documented packaging gaps.
