# ScholarChain deliverable checklist (Phase 17, DRAFT)

Status: DRAFT, revised by documentation-engineer on 2026-11-28 from files on disk only. Not reviewed. Every path below was checked with a file search on 2026-11-28 before it was listed as existing. No git command was run, so this file cannot tell whether a path is committed.

The required deliverables D01-D20 and the Phase 17 document names are copied from the course specification as recorded in `docs/agent-runs/phase-17/spec-feasibility.md:25-27` (spec lines 2679-2704 and 2079-2095).

Status values:

- **EXISTS**: the artifact is on disk at the path given. Most are DRAFT or gated ACCEPT WITH CONDITIONS, and the note says which.
- **PARTIAL**: some required parts are on disk and others are missing. The note names the missing parts.
- **MISSING**: nothing is on disk at the required path.

Experiment and evaluation status words (BUILT NOT RUN and so on) are defined in `docs/results.md`.

## 1. Required deliverables D01-D20

| # | Deliverable (spec) | Path(s) | Status | Evidence / what is missing |
|---|---|---|---|---|
| D01 | Repository | `build.sbt`, `modules/{core,hadoop,entity-resolution,spark,storage,rag,services}/` | EXISTS | sources found under each module's `src/main/scala/` |
| D02 | Agentic constitution | `CLAUDE.md`, `docs/agents.md`, `.claude/agents/*.md` (18 files), `.claude/settings.json` | EXISTS | ratified 2026-11-27 (`docs/agents.md`, Status). Section 7 still holds rows marked PROPOSED. For the marker state, see `docs/agent-runs/phase-17/phase-audit.md:334` |
| D03 | Agent run evidence (prompt.md, agent-report.md, human-gate.md, commit.txt per phase) | `docs/agent-runs/phase-*/` | PARTIAL | Per `phase-audit.md:41-59`: no `prompt.md` for 12, 13b or 16. No `agent-report.md` for 07, 08, 11, 11b, 12, 13, 13b or 16 (other report files instead). No `commit.txt` for 16. No files at all for phases 14 and 15. Phase 17 has no `human-gate.md` |
| D04 | Deterministic build | `build.sbt`, `project/`, `scripts/check.sh` | EXISTS | Windows fresh clone of `ba29d1f` passed `scripts/check.sh` (`docs/agent-runs/phase-17/logs/fresh-clone-check.log` lines 6511-6513). Linux and CI are UNVERIFIED (`docs/agent-runs/phase-17/fresh-clone-rehearsal.md`, "Limits") |
| D05 | Dataset package | `datasets/dataset-manifest.yaml`, `datasets/**` | EXISTS | Phase 3-5 gates. The orcid sample is SYNTHETIC (`phase-audit.md:115`) |
| D06 | Hadoop | `modules/hadoop/` | EXISTS | `docs/agent-runs/phase-04/human-gate.md`. Local mode only: there is no cluster-mode driver (B2, `scripts/reproduce/steps/README.md:18`) |
| D07 | Entity resolution | `modules/entity-resolution/` | EXISTS | `phase-05/human-gate.md`. Phase 11b conditions 2 and 9 are open (`phase-audit.md:266,273`) |
| D08 | Spark | `modules/spark/` | EXISTS | `phase-06/human-gate.md`. The job jar has no `Main-Class` (B1, `steps/README.md:17`) |
| D09 | Storage | `modules/storage/` | EXISTS | Phase 7, 8 and 13b gates. Phase 7 M-A and M-B are open (`phase-audit.md:182`) |
| D10 | Runtime | `modules/rag/` | EXISTS | `phase-09/human-gate.md`. Phase 11 condition 1 (R-1, RR2-F1, RR2-F2) is open (`phase-audit.md:249`) |
| D11 | Microservices | `modules/services/` | EXISTS | Phase 10 and 13b gates. Phase 10 conditions 3-5 are open (`phase-audit.md:237-239`) |
| D12 | Terraform, with security scan results | `infra/terraform/**` | PARTIAL | Plan-only, never applied (`phase-12/human-gate.md`). **Security scan results are MISSING**: "Scanners (tfsec, trivy, checkov, shellcheck): not available" (`docs/agent-runs/phase-12/human-gate.md:118`) |
| D13 | Reproducibility scripts | `scripts/reproduce/run-bounded-pipeline.sh`, `scripts/reproduce/stage-local-graph-run.sh`, `scripts/reproduce/steps/` | PARTIAL | The scripts exist. `bounded-emr-steps.json` is DRAFT, NOT RUNNABLE, blocked by B1-B6 (`scripts/reproduce/steps/README.md:6-22`). `stage-local-graph-run.sh` has not been run against `dev` (`docs/runbook-sunday.md:5`) |
| D14 | Deployment package (release manifest, image digests, smoke, rollback evidence) | `scripts/deploy/`, `scripts/smoke/`, `docs/agent-runs/phase-17/release-manifest-DRAFT.txt`, `reports/deployments/`, `reports/releases/` | PARTIAL | Scripts and a DRAFT release manifest exist. **Image digests, smoke evidence and rollback evidence are MISSING**: `reports/deployments/` and `reports/releases/` hold only `.gitkeep` |
| D15 | Experiment package (manifests, load generators, raw metrics, plots, elasticity evidence, failure run) | `experiments/**`, `load-tests/experiment-d/**` | PARTIAL | Manifests, runners, collectors and self-tests exist for A (local substitute), D, F (behaviour only), G2 and G4 (fake-backed). Only G1 has raw metrics. **Plots, elasticity evidence (no scale-out or scale-in event) and a failure run are MISSING** (`docs/results.md`, "Status at a glance") |
| D16 | Evaluation package (entity, graph, retrieval, answer, performance, factory, reproducibility) | `docs/results.md`, `docs/agent-runs/phase-16/er-gold-runs/`, `docs/factory-statistics.md` | PARTIAL | G1 DONE (exploratory). G6 DONE (draft, Phases 0-13 and 11b only). G7 DONE for the Windows clean build only. G2 DONE (exploratory; one run, 82 of 82 MATCH; byte-identical second run open). G4 (fake-backed) and G5 are BUILT NOT RUN. G3 is NOT RUN / NOT BUILT |
| D17 | Documentation (README, architecture, data lineage, threat model, service limits, runbook, evaluation, API reference) | see section 2 | PARTIAL | six of eight exist (DRAFT). **`docs/service-limits.md` and `docs/evaluation.md` are MISSING** |
| D18 | Final report | `reports/final-report.md` | PARTIAL | A DRAFT exists at that path (committed `e9d0abc`, polished later). Not reviewed by the human. The live-AWS sections are `TODO (human, live AWS)`. `docs/final-report/` (the path bound in `docs/agents.md` section 3) holds only `.gitkeep`. Path conflict: see section 4 |
| D19 | Demonstration video | none | MISSING | only the script exists, `docs/demo/demo-video-script.md` (DRAFT; Sunday shots PENDING) |
| D20 | Cleanup evidence | `scripts/cleanup/cleanup.sh` | PARTIAL | The script exists (human only, `docs/runbook.md` section 9). **No cleanup run evidence exists**, because nothing has been deployed |

## 2. Phase 17 named documents

| Document (spec name) | Repository path | Status | Note |
|---|---|---|---|
| README | `README.md` | EXISTS | DRAFT. Not reviewed at a gate |
| Architecture | `docs/architecture.md` | EXISTS | DRAFT |
| Data lineage | `docs/data-lineage.md` | EXISTS | DRAFT |
| Threat model | `docs/threat-model.md` | EXISTS | DRAFT |
| Runbook | `docs/runbook.md`, `docs/runbook-sunday.md`, `docs/preflight-checklist.md` | EXISTS | DRAFT. The live steps have not been run |
| Service limits, `docs/service-limits.md` | none | MISSING | no file |
| Evaluation, `docs/evaluation.md` | none (`docs/results.md` holds the per-item results) | MISSING | `docs/results.md` is not the spec-named file |
| API reference | `docs/api-routes.md` | EXISTS | DRAFT |
| Final report, `reports/final-report.md` | `reports/final-report.md` | PARTIAL | DRAFT, not reviewed; live-AWS sections are TODO. See D18 |
| Demo script, `docs/demo-script.md` | `docs/demo/demo-video-script.md` | PARTIAL | The spec path is missing. The script is under the path bound in `docs/agents.md` section 3 (`docs/demo/**`). DRAFT |
| Release manifest | `docs/agent-runs/phase-17/release-manifest-DRAFT.txt` (generator `scripts/evidence/release-manifest.sh`) | PARTIAL | A DRAFT, not a release record. It has no image digests. `reports/releases/` holds only `.gitkeep` |
| Diagrams | `docs/diagrams/` | MISSING | only `.gitkeep` |

## 3. Supporting Phase 17 records

| Record | Path | Status |
|---|---|---|
| Spec definitions and feasibility | `docs/agent-runs/phase-17/spec-feasibility.md` | EXISTS |
| Phase 15/16 status survey | `docs/agent-runs/phase-17/phase15-16-status.md` | EXISTS. Stale for A, F and G4 (lines 11, 16, 20): those directories now exist |
| Phase gate audit | `docs/agent-runs/phase-17/phase-audit.md` | EXISTS |
| Fresh-clone rehearsal | `docs/agent-runs/phase-17/fresh-clone-rehearsal.md` | EXISTS (Windows only) |
| Secret and privacy scan | `docs/agent-runs/phase-17/secret-scan.md` | EXISTS. Two scans are left for the human (`needs-human.md`) |
| Progress log, needs-human list | `docs/agent-runs/phase-17/progress.md`, `needs-human.md` | EXISTS (DRAFT) |
| Phase 17 gate | `docs/agent-runs/phase-17/human-gate.md` | MISSING (only the human writes it) |

## 4. MISSING list and path conflicts

MISSING: Terraform security scan results (D12). Image digests, smoke evidence and rollback evidence (D14). Plots, elasticity evidence and a failure run (D15). `docs/service-limits.md` and `docs/evaluation.md` (D17). The live-AWS sections of `reports/final-report.md` (D18, a DRAFT exists). The demonstration video (D19). Cleanup run evidence (D20). `docs/demo-script.md` at the spec path. `docs/diagrams/` content. Phase 14 and 15 run records, and the D03 per-phase files listed above.

Path conflicts (ownership, not decided here):

- The spec names `reports/final-report.md`. `docs/agents.md` section 3 binds the final report to `docs/final-report/**`. No section binds a `reports/final-report.md`.
- The spec names `docs/demo-script.md`. The bound demo path is `docs/demo/**`.

Resolving either conflict is a matrix question for factory-engineer and the human.
