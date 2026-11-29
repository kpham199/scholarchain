# ScholarChain load tests

Owner: experiment-engineer (`docs/agents.md` section 2; manifests and collectors stay inside
`load-tests/**`, section 3). Status: DRAFT, revised 2026-11-28. Check every file:line citation
against the approved commit before a run. Not reviewed, not approved, not run against
any live target. Every number below is read from the code (with its source), printed by the
runner's `--dry-run`, or marked INFERRED. No result exists yet.

| Experiment | Directory | State |
|---|---|---|
| D. query-api elasticity load test | `experiment-d/` | runner, collector, question set and offline self-test ready; manifest DRAFT; offline self-test passing on 2026-11-28 (162 passed, 0 failed, exit 0, on stubs, after the A9 `--cacert`/`--connect-to` change and the `caCertPath` home-redaction NIT; output filed at `experiment-d/selftest/selftest-load-d-2026-11-28-r2.txt`; the earlier 142-pass output `experiment-d/selftest/selftest-load-d-2026-11-28.txt` is for the previous runner and collector); **not run** |

## Experiment D files

- `experiment-d/manifest.txt`: the manifest (flat `key: value` layout of `experiments/README.md`). Hypothesis, dataset, commit, parameters, environment, repetitions, metrics and cost are in its comments. The runner reads `max_requests`, `scale_max_requests`, `max_cost_usd` and `max_runtime_minutes` from it and refuses (exit 4) any plan over them.
- `experiment-d/questions.txt`: the fixed question set (10 questions, sha256 `5488bff8...`). Printable ASCII, at most 500 characters per question, no person names.
- `experiment-d/run-load-d.sh`: the runner (bash, curl, GNU date, awk, sort, sha256sum, git). `--help` prints its full contract.
- `experiment-d/collect-load-d.sh`: the collector. It computes the derived tables only from `raw/`, after checking `raw/SHA256SUMS`.
- `experiment-d/selftest/selftest-load-d.sh`, `selftest/bin/curl`, `selftest/bin/git`: the offline self-test, its stub curl and a logging git wrapper. No network connection.

## Decisions (as relayed to experiment-engineer on 2026-11-28)

- **D1. The window.** dev keeps `query_api_max_capacity = 1` and ingress off (`infra/terraform/environments/dev.tfvars:77`, `:91-92`). For the Experiment D window only, the infra-engineer overlay `infra/terraform/environments/dev.experiment-d.tfvars.example` (`:73-76`: `query_api_max_capacity = 3`, `ingress_enabled = true`, a human-supplied /32 and certificate ARN) raises the max to 3 and opens ingress to one human-supplied /32. Applying it is a human `terraform apply`.
- **D2. The policy.** ALBRequestCountPerTarget target tracking, target value `var.query_api_requests_per_target` (default 20 requests per target per minute, `infra/terraform/variables.tf:604-607`; dev.tfvars does not set it), scale-out cooldown 60 s, scale-in cooldown 120 s (`infra/terraform/modules/runtime/main.tf:398-399`).
- **D3. Two phases with separate jobs.** Scale evidence comes only from the **scale phase**: a paced `GET /healthz` burst, then an idle period with a slow paced trickle. Latency comes only from the **query phase**: the real query path, at low volume. See "Scale phase" and "What each phase can and cannot show".
- **D5. The human runs it directly.** The human runs `run-load-d.sh` from their own machine against the dev ALB. It does not go through `scripts/experiment/run-experiment.sh` or deploy-engineer, and no agent runs it against a live target. Agents run only the offline self-test.
- **Cost (human decision, 2026-11-28).** The course cap is 25 USD cumulative. This run's INFERRED worst case must be at most 8 USD: query cap 26, worst case 7.8087 USD, first attempts 1.0071 USD, manifest `max_cost_usd` 7.81. The 25 and 50 levels are dropped. See "Default cap".
- D4 was not part of the brief for this revision and is not restated here.

## How the human runs it

From the repository root, with the token in an environment variable (never on the command line):

```
bash load-tests/experiment-d/run-load-d.sh --target https://<alb host> --graph-run-id <served run id> --phases query,scale --dry-run
bash load-tests/experiment-d/run-load-d.sh --target https://<alb host> --graph-run-id <served run id> --phases query,scale
```

- `--graph-run-id` is required: `run:<64 lower-case hex>` or `run-<64 lower-case hex>` (core `Ids.scala`), the value of `SCHOLARCHAIN_SERVICES_GRAPH_RUN_ID` on the deployment. It is recorded as given and normalized to `run:<hex>`. It is not checked against the service (`graphRunIdVerified: false`).
- The dry run validates everything, prints the plan and the INFERRED cost arithmetic, sends nothing and writes nothing.
- TLS pinning (decision A9, human, Phase 17): with a self-signed certificate imported into ACM, add `--cacert <pem> --connect-to <name>:443:<alb dns>:443` and use `--target https://<name>`. Both flags are optional (default: neither, behaviour unchanged) and are passed to every curl call (`/readyz`, query and `/healthz`). `--cacert` must contain a `BEGIN CERTIFICATE` line. `--connect-to` must be `HOST:PORT:CONNECT_HOST:CONNECT_PORT` whose `HOST:PORT` is the target host and port (443 for https when the target names none), otherwise it is refused (curl would silently ignore it). The dry run prints the pem path, its sha256 and the spec; `run-record.json` records `caCertPath`, `caCertSha256` and `connectTo`, never the pem contents. The printed and recorded pem path is repo-relative inside the repository, else shown with `$HOME` as `~` (no local username in evidence); `caCertSha256` is the identity.
- The token is read from `SCHOLARCHAIN_API_TOKEN` (change with `--token-env NAME`; not needed for `--phases scale`). The scheme is `--auth-scheme bearer|api-key`. The token is unset from the environment before any child process starts. It reaches curl only on stdin as a `curl -K -` config line, so it is never in a command line, file, log or raw output. `/healthz` and `/readyz` get no token.
- Before the first request, the runner calls `GET /readyz` (no auth, no model spend) and records the result. It refuses to start unless the answer is 200 (`--allow-not-ready` overrides; the refusal is still recorded).
- Ctrl-C or TERM at any point, including during the 1800 s idle or a pause between levels, ends the run within seconds. The self-test fails if it takes more than 15 s; the author's runs took 1.3 to 5.5 s (reported by the author; log not filed in the repo). The run is marked `interrupted` and the partial raw output is hashed.
- After the run, pass the phase windows in `run-end.json` to the infra-engineer collectors under `scripts/evidence/` for the ECS task counts and the ALB RequestCountPerTarget.

## Query phase (latency, real query path, low volume)

- `POST /v1/query`, sync mode, body `{"question": <q>, "mode": "sync"}`, `X-Request-Id: <run id>-c<level>-<seq>`. No `Idempotency-Key`, no job, explain or evidence follow-up. Redirects are not followed and nothing is retried.
- Levels 1 and 10 in order (`--levels 1,10`), with 6 and 20 requests (`--requests 6,20`), 26 in total: 6 latency samples at concurrency 1 (sequential) and 20 at concurrency 10 (2 rounds). The 25 and 50 levels are dropped by the cost decision (see "Default cap"). Pause 10 s between levels. Client `--max-time` 35 s. A level may appear only once (raw files are keyed by it). If `--levels` is given, `--requests` must be given too; the default 6,20 belongs only to the default levels.
- Each level is one burst that then drains, not a sustained rate. With the default plan, n = 6 at concurrency 1 and n = 20 at concurrency 10 (fewer if some requests fail). Percentiles are nearest rank, the ceil(p x n / 100)-th smallest value. At n = 6, p95 (rank 6) and p99 (rank 6) are both the maximum. At n = 20, p95 is the 19th value, not the maximum, and p99 (rank 20) is the maximum. The summary marks a maximum as `=max`.

## Scale phase (scale evidence, no LLM)

- `GET /healthz` is liveness only: no auth, no admission, no LLM call and no embedding (`modules/services/src/main/scala/Application.scala:16`, `:131-138`). The ALB forwards `/*` to query-api (`infra/terraform/modules/runtime/ingress.tf:135-150`) and health-checks `/readyz`, not `/healthz` (`ingress.tf:49-50`). So the burst reaches the targets, costs no model spend, and its requests count in RequestCountPerTarget (INFERRED).
- Burst defaults: rate 6 x target value = **120 requests/min**, from 4 paced workers, for **900 s**, so 120 x 900 / 60 = **1,800 requests**. Client `--max-time` 5 s, no retries, no redirects.
- Idle defaults: **1,800 s** with a paced **trickle of 2 requests/min** from one sender (`--scale-idle-rate-per-min`, 0..60), so 2 x 1,800 / 60 = **60 requests**. That is under 1 request per target per minute at 3 tasks, and 2 at 1 task, far below the target of 20. The runner refuses a trickle rate that is not below the target value. Why a trickle: with no requests at all, the ALB may publish no RequestCountPerTarget datapoints, and the scale-in alarm may sit in INSUFFICIENT_DATA and never scale in (INFERRED). `--scale-idle-rate-per-min 0` restores a silent idle.
- Scale cap: burst plus trickle, 1,800 + 60 = **1,860** (`--scale-max-requests 1860`, hard maximum 3,600; manifest `scale_max_requests: 1860`). The trickle is recorded as its own `scale-idle` row in `raw/phases.tsv` with UTC start and end, in `raw/scale-idle-w0.tsv` per request, and as its own `idle` rows in the derived scale tables.
- Scale-out reasoning (INFERRED): with 1 task, RequestCountPerTarget is about the client rate, 120 per minute against a target of 20. Target tracking asks for ceil(120 / 20) = 6 tasks, capped at 3. At 3 tasks the metric is about 40, still above 20, so it stays at 3. Scale-out needs a few one-minute datapoints plus the 60 s cooldown plus task start and the 120 s health-check grace (`infra/terraform/modules/runtime/main.tf:53`). 900 s leaves room for that, but the timing is UNVERIFIED.
- Scale-in reasoning (INFERRED): after the burst the metric drops to the trickle, about 0.7 to 2 per target per minute. The Terraform comment estimates scale-in at "roughly 15-17 minutes after the load drops" (`infra/terraform/modules/runtime/main.tf:385-386`). The 1,800 s idle covers that, but whether it completes inside the window is UNVERIFIED.
- Usage line: `run-load-d.sh --target URL --graph-run-id ID --phases scale [--scale-target-value 20] [--scale-rate-per-min 120] [--scale-duration-s 900] [--scale-max-requests 1860] [--scale-idle-s 1800] [--scale-idle-rate-per-min 2] [--scale-workers 4] [--scale-max-time-s 5]`

## What each phase can and cannot show

- The scale phase shows whether request-count target tracking adds and removes tasks under load. It says nothing about query latency or about the LLM path, because `/healthz` does no query work.
- The query phase measures the real query path (planner and synthesis LLM calls, one query embedding), but only at low volume: 26 requests at concurrency 1 and 10. That is too few and too short to drive or observe scaling.
- If the human runs `--phases query,scale`, the query phase runs first, on the task count dev had at the start (normally 1). Its latency is therefore single-replica latency unless tasks from an earlier run are still up.

## Multi-replica caveat

Jobs, query records and idempotency keys are held in memory per replica (`modules/services` `Stores.scala:52`, `:138`, `:185`). The ALB has no stickiness. With more than one replica, job, explain and evidence follow-ups and idempotency replays may reach another replica and fail. The query phase uses none of them. The LLM and embedding spend caps count per process, so with N replicas the service-side limit is N times each cap, and a replaced task starts with a fresh budget.

## Raw output (immutable) and derived tables

The run directory is `load-tests/experiment-d/runs/<run id>/` (change with `--out-root`), created with `mkdir`. An existing directory is refused (exit 5, nothing touched). From then on an EXIT trap guarantees that `run-end.json`, `raw/SHA256SUMS` and `RECORD-SHA256SUMS` are written and the raw files are made read-only, whatever ends the run. An unexpected failure is recorded as status `failed` with its exit code (self-tested).

| File | Content |
|---|---|
| `run-record.json` | the plan, before the first request: target, graph run ID, commit and dirty-path count, runner and collector sha256, manifest sha256 and bounds, question set sha256, every parameter, token variable NAME, client, INFERRED costs |
| `raw/preflight.tsv` | `/readyz` time, curl exit, status, first 512 body bytes |
| `raw/phases.tsv` | per phase (`query`, `scale-burst`, `scale-idle`): planned, UTC start and end, status |
| `raw/levels.tsv`, `raw/requests-c<C>-w<W>.tsv` | query levels and one line per query request (UTC and epoch ms, curl exit, status, `time_total`, error code token). Bodies are not kept. |
| `raw/scale-w<W>.tsv`, `raw/scale-idle-w0.tsv` | one line per `/healthz` request of the burst and of the idle trickle: due time, UTC and epoch ms, curl exit, status, `time_total` |
| `raw/SHA256SUMS`, `run-end.json`, `RECORD-SHA256SUMS` | hashes, final status, exit code and phase windows |
| `derived/` | by the collector: `summary.tsv`, `errors.tsv`, `scale-summary.tsv` and `scale-per-minute.tsv` (separate `burst` and `idle` rows), `summary.md` |

Re-derive with `bash load-tests/experiment-d/collect-load-d.sh <run dir> --out <new dir>`, then `cmp`. The collector refuses raw files that do not match `SHA256SUMS`, refuses unlisted raw files, and never overwrites. Definitions are in the collector header.

## Caps read from the code (per process)

| Cap | Value | Source |
|---|---|---|
| Generation HTTP calls | 300 | `limits.maxModelCalls`; default `modules/core/src/main/resources/scholarchain-defaults.json:17`; ceiling 600 at `modules/core/src/main/scala/Config.scala:607` |
| Generation input tokens | 1,500,000 | `limits.maxInputTokens`; default `modules/core/src/main/resources/scholarchain-defaults.json:18`; ceiling 3,000,000 at `modules/core/src/main/scala/Config.scala:608` |
| Generation output tokens | 300,000 | `limits.maxOutputTokens`; default `modules/core/src/main/resources/scholarchain-defaults.json:19`; ceiling 600,000 at `modules/core/src/main/scala/Config.scala:609` |
| Embedding tokens | 20,000,000 | `limits.maxEmbedTokens`; default `modules/core/src/main/resources/scholarchain-defaults.json:20`; ceiling 50,000,000 at `modules/core/src/main/scala/Config.scala:610` |
| HTTP attempts per `complete` | 3 (`models.maxRetries` 2 + 1) | `AnthropicLlm.scala:172` |
| LLM stages per query, attempts per stage | 2 (planner, synthesis), 3 each | `Planner.scala:413`; `Synthesis.scala:115`; `RuntimeSettings.scala:105` |
| `max_tokens` per call | 1,500 | `RuntimeSettings.scala:104` |
| Synthesis input bound | 48,000 chars | `RuntimeSettings.scala:103`; `Evidence.scala:306` |
| Admission | 8 sync waits, 4 query workers per replica | `ServiceSettings.scala:61-73` |

## Default cap: 26 query requests per run (cost decision)

**Human decision, 2026-11-28:** the course cap is 25 USD cumulative across AWS and external APIs, so this run's INFERRED worst case, with retries billed in full, must be at most **8 USD**, including the scale phase and the Fargate and ALB lines.

- Each query's worst case is 9 billed calls per stage, the same assumption as before. That is 9 x 17,700 x 1.00 / 1e6 = 0.1593 USD input, plus 2 x 9 x 1,500 x 5.00 / 1e6 = 0.1350 USD output, so about 0.2943 USD per query. 26 queries give a total worst case of 7.8087 USD and 27 give 8.1040 USD, so the cap is **26** (`--max-total-requests 26`). The runner's hard maximum (`HARD_MAX_TOTAL`) is also 26, so going above it needs a reviewed script change. The manifest's `max_requests` is 26.
- **The 25 and 50 concurrency levels are dropped.** 26 requests cannot reach those levels and still give every level at least 5 latency samples. The cap was not raised to fit them, and nothing was merged into them. The default plan keeps two levels: **concurrency 1 x 6 requests (6 samples)** and **concurrency 10 x 20 requests (2 rounds, 20 samples)**. Both have at least 5 samples. There will be no result at concurrency 25 or 50.
- Alternative, not the default: `--levels 25 --requests 25` stays inside the cap (dry run: worst case 7.5070 USD, first attempts 0.9669 USD). It gives one level with 25 samples and no concurrency-1 baseline. The choice between the two is the human's.

Per-query input bound, in the service's own estimate (bytes / 3): planner (1,272 + 1,600) / 3 = 957 tokens (planner data size INFERRED), synthesis (2,023 + 48,000) / 3 = 16,675 tokens, total 17,632, rounded up to **17,700**. Output: 2 calls x 1,500 = **3,000**. Embedding: ceil(100 / 3) = **34** tokens (longest question 100 bytes). With 26 queries no per-process cap binds on first attempts (26 x 17,700 = 460,200 of 1,500,000 input tokens). With every retry, 26 x 18 = 468 billed calls exceeds the 300-call cap of one process. The service then refuses further calls itself, so the measured error rate would reflect the cap, not the load.

## INFERRED cost (defaults, `--phases query,scale`)

Prices are INFERRED list prices from memory, with no live lookup. us-east-2 (dev) is assumed equal to us-east-1. Haiku-class 1.00 USD/MTok input and 5.00 output; Voyage lite 0.02 USD/MTok; Fargate 0.5 vCPU / 1 GiB 0.024685 USD/h; ALB 0.0225 USD/h + 0.008 USD per LCU-hour (1 LCU assumed). Excluded, not estimated: NAT data processing, S3 Vectors queries, DynamoDB audit writes, Neptune NCU, CloudWatch, data transfer. These are the figures `--dry-run` printed on 2026-11-28.

Planned wall time, enforced against the manifest `max_runtime_minutes`: 10 s `/readyz` preflight + query 290 s (level 1: 6 rounds x 35 s; level 10: 2 rounds x 35 s; one 10 s pause) + scale 2,710 s (900 + 5 + 1,800 + 5) = 3,010 s, rounded up to **51 min**. The manifest sets **60 min**, a 9 min (18 %) margin for client process overhead and the collector. The runner refuses (exit 4) a plan whose planned minutes exceed it.

Billed run-time bounds, at 3 tasks (each phase adds a 1,200 s scale-in allowance, INFERRED):
- Query: 290 s + 1,200 s = 1,490 s = 0.4139 h.
- Scale: 900 s + 5 s + 1,800 s idle + 5 s + 1,200 s allowance = 3,910 s = 1.0861 h.

| Item | Arithmetic | USD |
|---|---|---|
| query, first attempt: input | 26 x 17,700 x 1.00 / 1e6 | 0.4602 |
| query, first attempt: output | 26 x 2 x 1,500 x 5.00 / 1e6 | 0.3900 |
| query: embedding | 26 x 34 x 0.02 / 1e6 | 0.0000 |
| query: Fargate + ALB | 3 x 0.4139 x 0.024685 + 0.4139 x 0.0305 | 0.0307 + 0.0126 |
| **query, first-attempt total** | | **0.8935** |
| query, worst case: input | 26 x 9 billed calls (3 BoundedLlm x 3 HTTP) x 17,700 x 1.00 / 1e6. Valid only if provider tokens <= UTF-8 bytes / 3, i.e. ASCII English text (INFERRED) | 4.1418 |
| query, worst case: output | 26 x 2 stages x 9 x 1,500 x 5.00 / 1e6 | 3.5100 |
| query, worst case: embedding | 26 x 3 attempts x 34 x 0.02 / 1e6 | 0.0001 |
| **query, worst-case total** | + Fargate and ALB as above | **7.6951** |
| scale: Fargate + ALB | 3 x 1.0861 x 0.024685 + 1.0861 x 0.0305 | 0.0804 + 0.0331 |
| **scale total** (1,860 `/healthz` requests: 1,800 burst + 60 trickle; no LLM, no embedding; ALB load within 1 LCU, INFERRED) | | **0.1136** |
| **WORST-CASE TOTAL** (provider tokens <= bytes / 3: ASCII English text, INFERRED) | 7.6951 + 0.1136 | **7.8087** |
| **first-attempt total** | 0.8935 + 0.1136 | **1.0071** |

The manifest's `max_cost_usd` is **7.81**, the worst case rounded up to the cent, a margin of 0.0013 USD. The runner refuses any plan whose INFERRED worst case exceeds it. The worst case holds only while the provider bills at most UTF-8 bytes / 3 input tokens, which is true for ASCII English text (INFERRED); non-ASCII graph text in a bundle could exceed it. It also assumes every attempt is billed in full, including timed-out ones (INFERRED). The ALB and the first task are standing costs whether or not the test runs. The provider-side spend limit is the true hard cap, and its setting is UNVERIFIED. The 25 USD course cap is cumulative, so other spend counts against it too; this figure is for this run only.

## Offline self-test

```
bash load-tests/experiment-d/selftest/selftest-load-d.sh <new empty work dir outside the repo>
```

It puts the stub curl and the git wrapper first on PATH and targets `http://127.0.0.1:9`, which the stub never connects to. It covers:
- query and scale caps (burst plus idle trickle) against the runner defaults, the hard maximums and the manifest bounds, the INFERRED worst case against `max_cost_usd`, and the planned run time against `max_runtime_minutes`;
- `--graph-run-id` validation and normalization, a repeated level, the dry run, target and token refusals (including `--token-env TOKEN`), overwrite refusal, readiness refusal;
- an end-to-end query + scale stub run (hashes, read-only raw files, timestamps, run record, phase windows, burst and idle-trickle pacing and counts, summary and error breakdown against hand-derived values);
- `--cacert` and `--connect-to`: dry-run print (pem path and sha256, spec), refusal of a malformed or non-matching `--connect-to` and of a non-PEM `--cacert`, both passed to every curl call of a stub run and recorded in `run-record.json` (a pem under `$HOME` recorded as `~/...`), and absent by default;
- a scale-only run with no token, and `/healthz` requests carrying no token;
- an injected failure after the run directory exists (EXIT trap: status `failed`, hashes written);
- a trickle rate not below the target value refused; TERM during the scale idle (with the trickle running) and during a pause between levels (exit 130 within 15 s, status `interrupted`);
- the token absent from every child environment (git wrapper and curl stub logs, each with a positive control), from argv, files and output;
- nearest-rank percentiles against known values, collector refusals and a byte-identical re-derivation.

## UNVERIFIED

- Nothing has been sent to the dev ALB: live routes, auth, `/readyz`, the TLS certificate, and ALB idle-timeout effects on 30 s requests.
- Every file:line citation to `infra/terraform` (overlay, cooldowns, policy) is to be re-checked against the approved commit.
- Whether `/healthz` requests count in RequestCountPerTarget as assumed, whether the 2/min trickle keeps the scale-in alarm out of INSUFFICIENT_DATA, and whether scale-out and scale-in complete inside 900 s and 1,800 s.
- Whether the questions are answered or abstained on the served graph run, and the graph run ID itself.
- Planner data size and provider tokenization relative to bytes / 3. Every price.
- Client-side overhead at concurrency 10 (each request forks curl and date; on Windows tens of ms each, INFERRED).
- Read-only raw files and signal handling are verified only on this machine (Windows 11, Git Bash 5.3).
