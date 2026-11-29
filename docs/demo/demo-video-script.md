# Demo video script (DRAFT, 9 min 10 s)

Status: DRAFT, written by documentation-engineer on 2026-11-28. Not rehearsed. Every command uses a script or flag that exists in the repository (checked against the script headers cited). Shots marked **PENDING (Sunday)** show outputs that do not exist yet; record them from the saved Sunday logs, not live. Run every command from the repository root in Git Bash.

Before recording:

- Set `R1=docs/agent-runs/phase-16/er-gold-runs/phase16-er-gold-20261128T145203Z-3403d111bdeb` and `R2=docs/agent-runs/phase-16/er-gold-runs/phase16-er-gold-20261128T145301Z-3403d111bdeb`.
- Never show a token, a secret ARN or an AWS account ID. The scale-window collector output is account-identifying (`scripts/evidence/collect-scale-window.sh`, header section "Output"); crop it.

| # | Time | Duration | Command | What to show | Evidence state |
|---|---|---|---|---|---|
| 1 | 0:00 | 0:30 | `sed -n '20,60p' README.md` | project summary and the module dependency table | exists |
| 2 | 0:30 | 0:30 | `sed -n '17,40p' docs/agents.md` | the one-owner artifact table; say that only the human applies Terraform | exists |
| 3 | 1:00 | 0:40 | `git log --oneline -6` then `cat docs/agent-runs/phase-16/human-gate.md` | gate commits; the signed `APPROVED-EXPERIMENT ... env=local` line and `Decision: ACCEPT` | exists |
| 4 | 1:40 | 0:30 | `tail -n 12 docs/agent-runs/phase-16/logs/sbt-check-run01-bx4vppgc4.log` | `Tests: succeeded ... failed 0` lines and `[success] Total time: 1215 s` (log line 6415). Say it is the saved log; a live run takes 15+ minutes | exists |
| 5 | 2:10 | 1:00 | `cat "$R1/derived/summary.md"` | TEST researcher and work rows with intervals; the "small, filtered base" caveat (127 unsure excluded, 18 `different` in TEST). Say: exploratory, not reported | exists |
| 6 | 3:10 | 0:40 | `diff "$R1/derived/summary.csv" "$R2/derived/summary.csv" && echo identical`, then `bash experiments/phase16-er-gold/collect-er-eval.sh "$R1" --out "$TEMP/er-rederive"` and `cmp "$R1/derived/summary.csv" "$TEMP/er-rederive/summary.csv"` | two runs, same derived table; a fresh re-derivation matches. `--out <dir>` is where the tables are written; it never overwrites (`collect-er-eval.sh:5-9`). Not rehearsed | exists (rehearse) |
| 7 | 3:50 | 0:30 | `sed -n '7,10p' docs/agent-runs/phase-16/er-gold-diagnosis.md` | why the numbers differ from Phase 5: commit `caca4c2`, already accepted at Phase 11b | exists |
| 8 | 4:20 | 0:20 | `bash load-tests/experiment-d/run-load-d.sh --help` | the two phases, the 26-request cap, levels 1 and 10 | exists (`run-load-d.sh:40`) |
| 9 | 4:40 | 0:40 | saved output of `scripts/deploy/deploy.sh dev verify --sha <sha>` | `==> CHECK ... PASS` lines, rolloutState COMPLETED | **PENDING (Sunday)**, runbook-sunday B6 |
| 10 | 5:20 | 0:30 | saved output of `scripts/smoke/smoke-test.sh dev --expect-sha <sha> --base-url https://<host>` | target health by `/readyz` 200 with ingress on | **PENDING (Sunday)**, B9 |
| 11 | 5:50 | 0:45 | saved output of `SMOKE_HUMAN_RUN=1 scripts/smoke/query-smoke.sh dev --base-url https://<host> --question "<question>"` | one real answer; the `citations` and `audit` checks PASS (evidence IDs per claim) | **PENDING (Sunday)**, B10; not available under A8 branch (c) |
| 12 | 6:35 | 0:50 | `cat load-tests/experiment-d/runs/<run id>/derived/summary.md` | p50/p95/p99 at concurrency 1 and 10, error classes (only if the A8 branch keeps the query phase); scale burst and idle per minute. The human's collector writes to the default `<run dir>/derived` | **PENDING (Sunday)**, B12-B13a |
| 13 | 7:25 | 0:45 | `jq '.ScalingActivities[] \| {StartTime, StatusCode, Description}' <collector out>/raw/autoscaling-scaling-activities.json` | desired count 1 -> 3 -> 1 with UTC times (if it happened) | **PENDING (Sunday)**, B13b. JSON field names are the AWS CLI's, INFERRED |
| 14 | 8:10 | 0:30 | saved output of `terraform -chdir=infra/terraform output -json ingress_dns_name` and the `describe-scalable-targets` check | `null`; min 1, max 1: the window is closed | **PENDING (Sunday)**, B15 |
| 15 | 8:40 | 0:30 | `sed -n '1,40p' docs/results.md` | status at a glance: what was measured (G1 two runs; G2 one run, 82 of 82 MATCH, second run open; both exploratory); built but not run (Exp A local, D, F, G4); not run (Exp A on EMR, which is denied by an organization policy, B, C, E; G3). Say: nothing is pushed or applied; the first Terraform plan exists, with no apply | exists (update after Sunday) |

Total: 9 min 10 s. In shot 13, type a plain `|` (the `\|` only escapes the table).

If the Sunday window does not happen, cut shots 9-14 (4 min 0 s) and say so on screen. Do not stage or simulate those outputs.
