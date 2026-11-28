# ScholarChain load tests

Owner: experiment-engineer (`docs/agents.md` section 2; manifests and collectors stay inside
`load-tests/**`, section 3). Status: DRAFT, written 2026-11-28 at HEAD `9606331`. Not reviewed, not
approved, not run against any live target. Every number below is either read from the committed
code (with its source) or marked INFERRED. No result exists yet.

| Experiment | Directory | State |
|---|---|---|
| D. query-api elasticity load test | `experiment-d/` | runner, collector, question set and offline self-test ready; manifest DRAFT; the offline self-test passes; **not run** |

## Experiment D files

- `experiment-d/manifest.txt`: the manifest, in the flat `key: value` layout of `experiments/README.md`. Its comments record the hypothesis, dataset, commit, parameters, environment, repetitions, metrics and cost. `runner: human-alb` (see D1).
- `experiment-d/questions.txt`: the fixed question set (10 questions, sha256 `5488bff8...`). Printable ASCII, at most 500 characters per question, no person names.
- `experiment-d/run-load-d.sh`: the runner (bash, curl, GNU date, awk, sort, sha256sum, git; no other tool). `--help` prints its full contract.
- `experiment-d/collect-load-d.sh`: the collector. It computes the derived tables only from `raw/`, after checking `raw/SHA256SUMS`.
- `experiment-d/selftest/selftest-load-d.sh` and `experiment-d/selftest/bin/curl`: the offline self-test and its stub curl. They make no network connection.

## Decisions for the human

- **D1. Human-run, not a `run-experiment.sh` run.** `docs/agents.md` section 7 says every LOCAL experiment run by experiment-engineer goes through `scripts/experiment/run-experiment.sh`, and in `dev` only deploy-engineer runs that script. Experiment D does neither. Under the human's order it is run by the human, from the human's own machine, against the dev ALB, with `run-load-d.sh` directly. No agent runs it live. The human decides whether this is acceptable as is, needs a recorded approval line, or should go through deploy-engineer and an approved script under `scripts/experiment/**` (infra-engineer), which would need a matrix or script change.
- **D2. The cap.** The default `--max-total-requests` is **84** (derivation under "Default cap"). The smallest plan that actually reaches every level's concurrency is one request per worker, 1 + 10 + 25 + 50 = **86**. With all defaults, the runner therefore **refuses** (exit 4). This is deliberate: the full plan exceeds the code's worst-case input budget for one process by about 2 %. To run it, the human passes `--max-total-requests 86` or more, knowing the risk described under "Default cap".
- **D3. Elasticity may not be observable.** Scaling is CPU target tracking at 60 % with a 60 s scale-out cooldown (`infra/terraform/modules/runtime/main.tf:364-380`). Query work mostly waits on the model provider, so CPU may stay low. A run capped at 84 to 86 requests lasts a few minutes. Scale-out within the run is therefore UNVERIFIED and may not happen at all. A longer run (`--duration-s`) needs more requests than one process's spend caps allow (see "Caps"). That is a cost and scale decision for the human. All Terraform citations are to HEAD `9606331`. The working tree at the time of writing holds uncommitted infra-engineer changes that switch to request-count target tracking (`aws_appautoscaling_policy.requests`, `query_api_requests_per_target`), still with `max_count <= 1`. If those changes are committed, re-read D3 and D4 against them.
- **D4. Replica count drift.** The order says autoscaling is approved at a maximum of 3. The committed Terraform refuses any `max_count` above 1 for query-api (`infra/terraform/variables.tf:552`; `modules/runtime/main.tf:6-8`, "jobs and idempotency records live in memory per process"). Until infra-engineer changes this, the dev service runs at most 1 task, and a "1 to 3 replica" experiment cannot happen. The runner uses only sync queries with no `Idempotency-Key`, so it does not depend on in-memory job state. Owner: infra-engineer, through the orchestrator.
- **D5. Fresh process before a run.** The spend caps count per process, from process start, and nothing exposes their state (no `/metrics` gauge). Earlier smoke or demo queries on the same task reduce what is left. The human decides whether to restart the task before the run (through deploy-engineer) or accept that risk.

## How the human runs it

From the repository root, with the token in an environment variable (never on the command line):

```
bash load-tests/experiment-d/run-load-d.sh --target https://<alb host> --dry-run
bash load-tests/experiment-d/run-load-d.sh --target https://<alb host> --max-total-requests 86
```

- The dry run validates everything, prints the plan and the INFERRED cost arithmetic, sends nothing and writes nothing.
- The token is read from `SCHOLARCHAIN_API_TOKEN` (change with `--token-env NAME`). The scheme is `--auth-scheme bearer|api-key`, matching `SCHOLARCHAIN_SERVICES_AUTH_SCHEME` (`ServiceSettings.scala:6-21`).
- The token is unexported from every child process. It reaches curl only on stdin, as a `curl -K -` config line, so it is never in a command line, file, log or raw output. The self-test checks all four.
- Before the first query, the runner calls `GET /readyz` (no auth, no model spend) and records the result. It refuses to start unless the answer is 200 (`--allow-not-ready` overrides; the refusal is still recorded).
- Each level runs its requests with that many parallel workers, then pauses `--pause-s` (default 10). Optional `--duration-s N` also ends a level after N seconds. The per-level counts stay the upper bound, so the cap check still holds.
- Requests are `POST /v1/query` with `Content-Type: application/json` and body `{"question": <q>, "mode": "sync"}` (`docs/api-routes.md` 3.1; `Application.scala:76-88`). Each request carries `X-Request-Id: <run id>-c<level>-<seq>`, which matches `[A-Za-z0-9._-]{1,64}`, so the service echoes it and logs can be joined (`Http.scala:103-116`). Redirects are not followed.

## Raw output (immutable) and derived tables

The run directory is `load-tests/experiment-d/runs/<run id>/` (change with `--out-root`). The run ID is `d-<UTC yyyymmddThhmmssZ>`. The directory is created with `mkdir`, and an existing directory is refused (exit 5, nothing touched).

| File | Written | Content |
|---|---|---|
| `run-record.json` | before the first request, then read-only | target URL (scheme and host only; user info, path and query refused), git commit and dirty-path count, runner and collector sha256, question-set path, sha256 and count, levels, per-level counts, cap, every parameter, the token variable NAME, client OS and curl version, INFERRED cost bound |
| `raw/preflight.tsv` | once | `/readyz` UTC time, curl exit, status, first 512 bytes of the body |
| `raw/requests-c<C>-w<W>.tsv` | one line per request, by its worker | level, worker, seq, question index, request ID, start and end UTC (ms), start and end epoch ms, curl exit, HTTP status, curl `time_total`, error code from a non-200 body. Response bodies are not kept. |
| `raw/levels.tsv` | one line per level | level, planned count, duration, start and end UTC and epoch ms, status (`complete` or `interrupted`) |
| `raw/SHA256SUMS` | after the last request | sha256 of every raw file. All raw files are then `chmod a-w` (on Windows this sets the read-only attribute; the self-test confirmed it under Git Bash). |
| `run-end.json`, `RECORD-SHA256SUMS` | at the end | status (`complete`, `interrupted`, `refused-not-ready`), exit code, end time; hashes of the two records and `raw/SHA256SUMS` |
| `derived/summary.tsv`, `derived/errors.tsv`, `derived/summary.md` | by the collector | the tables below |

- An interrupted run (Ctrl-C) keeps its partial raw lines, marks the level `interrupted`, and still writes the hashes. Nothing is retried, and nothing is dropped.
- Re-deriving later: `bash load-tests/experiment-d/collect-load-d.sh <run dir> --out <new dir>`, then `cmp`. The collector refuses raw files that do not match `SHA256SUMS`, refuses an unlisted requests file, and never overwrites.

Definitions (the collector header is authoritative):
- ok = curl exit 0 and HTTP 200.
- Latency = curl `time_total` in ms.
- Percentiles are nearest rank (the ceil(p/100 x n)-th smallest value), reported over ok requests and over all requests with an HTTP response.
- Throughput = ok / level wall time, with responses per second next to it.
- Error rate = (sent - ok) / sent, broken down as `http_<status>`, `timeout` (curl exit 28, the client `--max-time`) and `curl_exit_<n>` (transport).
- A level with no ok request shows `-`, which `summary.md` prints as NO RESULT.

## Caps read from the code (per process)

| Cap | Value | Source |
|---|---|---|
| Generation HTTP calls | 300 (ceiling 600) | `scholarchain-defaults.json` `limits.maxModelCalls`; `Config.scala:376-381`, `:607` |
| Generation input tokens | 1,500,000 (ceiling 3,000,000) | `limits.maxInputTokens`; `Config.scala:608` |
| Generation output tokens | 300,000 (ceiling 600,000) | `limits.maxOutputTokens`; `Config.scala:609` |
| Embedding tokens | 20,000,000 (ceiling 50,000,000) | `limits.maxEmbedTokens`; `Config.scala:610`; `Embedders.scala:479-523` |
| Model request timeout, retries | 30,000 ms, 2 (so at most 3 HTTP attempts per `complete`) | `models.requestTimeoutMs`, `models.maxRetries`; `AnthropicLlm.scala:139-143` |
| LLM stages per query | 2 (planner, synthesis), each up to `llmMaxAttempts` 3 | `Planner.scala:413-420`; `Synthesis.scala:115-122`; `RuntimeSettings.scala:105` |
| `max_tokens` per call | 1,500 | `RagLimits.default.maxOutputTokens`, `RuntimeSettings.scala:104`; `AnthropicLlm.scala:244` |
| Synthesis input bound | 12,000 tokens estimated as chars / 4, so at most 48,000 chars | `contextTokenBudget`, `RuntimeSettings.scala:103`; `Runtime.scala:649`; `Evidence.scala:306` |
| Service token accounting | input estimate = UTF-8 bytes of system + data / 3; output reservation = `max_tokens`; replaced by reported usage after a 2xx | `AnthropicLlm.scala:119-132`; `Embedders.scala:509-516` |
| Admission | 14 admitted, 8 sync waits, 4 query workers + 32 queued, sync timeout 30 s | `ServiceSettings.scala:61-73`; `docs/api-routes.md` section 1 |

The caps count per process. "Per run" means per process lifetime, and a restart gives a fresh budget (`Config.scala:603-605`; `AnthropicLlm.scala:32-35`; `Embedders.scala:481-483`). With N replicas, the service-side limit is N times each cap: at 3 replicas, 900 calls, 4.5 M input and 0.9 M output tokens. The runner's `--max-total-requests` is the only per-run bound, and the provider-side spend limit is the true hard cap (`Config.scala:603-605`).

## Default cap: 84 requests per run

Worst-case first-attempt generation input per query, in the service's own estimate (bytes / 3):
- Planner: system prompt about 1,272 bytes, plus planner data of at most about 1,600 bytes (a question of at most 500 characters, about 13 operations, the rankable metrics and the windows). (1,272 + 1,600) / 3 = 957 tokens. The data size is INFERRED and the window count is UNVERIFIED.
- Synthesis: system prompt about 2,023 bytes, plus data of at most 48,000 characters (ASCII assumed). (2,023 + 48,000) / 3 = 16,675 tokens.
- Total: 957 + 16,675 = 17,632, rounded up to **17,700 input tokens per query**.

Per-query output reservation: 2 calls x 1,500 = **3,000 tokens**. HTTP calls: **2**. Embedding: the longest question in the set is 100 bytes, so ceil(100 / 3) = **34 tokens**.

For one process, the tightest cap, assuming everything lands on one replica (the 1-replica case is the binding one; with 3 replicas, the same run spreads over three budgets):

| Cap | Arithmetic | Queries |
|---|---|---|
| input tokens | 1,500,000 / 17,700 = 84.7 | **84** |
| output tokens | 300,000 / 3,000 | 100 |
| model calls | 300 / 2 | 150 |
| embedding tokens | 20,000,000 / 34 | 588,235 |

So the default cap is **84**. With it, one run stays under every per-process cap even if every query fills the whole synthesis context and all requests land on one replica. This holds for any replica count from 1 to 3.

Not covered by this bound (stated, not hidden):
- **Retries.** With `llmMaxAttempts` 3 per stage and 3 HTTP attempts per `complete`, the absolute worst case is 18 HTTP calls and 3 x 17,700 input tokens per query. The caps then bind after about 16 queries (300 / 18). The service refuses further calls itself (`AnthropicLlm.CapReached`, then `/readyz` fails). Spend stays bounded by the caps (next section), but the measured error rate would be the caps, not the load.
- **Non-ASCII questions.** The question set is ASCII only, but graph text in the bundle may not be.
- **Overshoot.** The service's token caps are soft by at most one call (`AnthropicLlm.scala:129-132`).

**Risk of going to 86 (decision D2).** If, and only if, nearly every query fills the 12,000-token context, the 85th or 86th query on one process could hit the input cap. That process then refuses model calls, and `/readyz` turns 503. The ALB then marks the target unhealthy, and ECS may replace the task (`modules/runtime/main.tf:14-22`), which resets the budget. Requests shed with 503 `overloaded` (beyond 8 sync waits per replica) cost nothing. A sync 504 does not stop the query, so it still spends.

## INFERRED cost per run

Prices are INFERRED list prices from memory, with no live lookup:

| Item | Price |
|---|---|
| Anthropic Haiku-class input | 1.00 USD per million tokens |
| Anthropic Haiku-class output | 5.00 USD per million tokens |
| Voyage lite embedding | 0.02 USD per million tokens |
| Fargate us-east-1 x86 | 0.04048 USD per vCPU-hour and 0.004445 USD per GB-hour, so a 0.5 vCPU / 1 GiB task costs 0.024685 USD per hour |
| ALB | 0.0225 USD per hour, plus 0.008 USD per LCU-hour (1 LCU assumed) |

Full plan, 86 requests (the runner's `--dry-run` prints the same arithmetic):

| Item | Arithmetic | USD |
|---|---|---|
| generation input | 86 x 17,700 = 1,522,200 tokens x 1.00 / 1e6 | 1.5222 |
| generation output | 86 x 3,000 = 258,000 tokens x 5.00 / 1e6 | 1.2900 |
| embedding | 86 x 34 = 2,924 tokens x 0.02 / 1e6 | 0.0001 |
| Fargate | run-time bound 770 s, which is 4 levels x 35 s client timeout + 3 x 10 s pauses + 600 s scale-out and scale-in allowance (INFERRED), so 0.2139 h; x 3 tasks x 0.024685 | 0.0158 |
| ALB | 0.2139 h x (0.0225 + 0.008) | 0.0065 |
| **total (upper bound)** | | **2.8346** |

For 84 requests, generation is 84 x (0.0177 + 0.0150) = 2.7468 USD, plus the same infrastructure lines, so about 2.77 USD.

- **Realistic cost is likely lower.** Most bundles will not fill 12,000 tokens. Provider tokens are usually fewer than bytes / 3 for English text (INFERRED). Requests shed with 503 call no model. Abstentions with no evidence skip synthesis. None of this is measured.
- **Retry worst case, bounded by the service's caps.** Per process, the most the caps allow is 1.5 M x 1.00 + 0.3 M x 5.00 + 20 M x 0.02 = 3.40 USD, plus one call of overshoot. With 3 replicas that is 10.20 USD. The provider-side spend limit is the true hard cap, and its setting is UNVERIFIED.
- **Infrastructure runs anyway.** The ALB and the first task are a standing cost that exists without the test. Only the scale-out tasks are caused by the run.

## Offline self-test

```
bash load-tests/experiment-d/selftest/selftest-load-d.sh [<new empty work dir>]
```

It puts the stub curl first on PATH and targets `http://127.0.0.1:9`, which the stub never connects to. It checks:
- cap refusal: the default plan of 86 against the default cap of 84, an 11-over-10 plan, duration mode, and a level with fewer requests than its concurrency;
- dry run;
- target and token refusals;
- overwrite refusal;
- readiness refusal, which is still recorded;
- an end-to-end stub run: hashes, read-only raw files, per-request UTC timestamps, the run record, and the summary and error breakdown against values derived by hand from the stub's rule;
- secret non-echo: the token is delivered on stdin for every query, and appears in no argv, no output and no file;
- nearest-rank percentiles against known values (1..100 ms gives p50 50, p95 95, p99 99; 10..100 ms gives 50, 100, 100; no ok request gives NO RESULT);
- collector refusals: an altered raw line, an unlisted raw file, and an overwrite;
- a byte-identical re-derivation, and the summary against an independent count of the raw lines.

## UNVERIFIED

- Nothing has been sent to the dev ALB. The live routes, auth and `/readyz` behaviour, the TLS certificate (`--cacert` is available), and ALB idle timeout effects on 30 s requests are all unverified.
- Whether the questions are answered or abstained on the served graph run is unverified.
- The planner data size, the window count, and the provider tokenization relative to the service's bytes / 3 estimate are unverified.
- Every price is INFERRED.
- Client-side effects at concurrency 50 are unmeasured. Each request forks curl and date; on Windows, process start costs tens of ms (INFERRED). Latency uses curl's own `time_total`, but throughput includes client overhead.
- Read-only raw files are verified only on this machine (Windows 11, Git Bash), not on other platforms.
