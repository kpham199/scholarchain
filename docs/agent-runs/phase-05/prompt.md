# Phase 5 prompt
Phase 5: entity resolution for ScholarChain.

You are the orchestrator in a fresh session. Route all work through the named subagents, one at a time. Subagents never call each other. Do not commit or push (the human commits). Do not weaken or edit any hook, and never write .claude/.last-test-run. I will be at the computer for the labeling step below.

CONTEXT
- Windows; hooks run in Git Bash. Java 17, sbt 1.13.1 (pinned), Scala 3.3.9. Docker, uv and the AWS CLI are NOT installed, and there is NO AWS or Bedrock access. Do not install anything. Disk space is tight: keep every local run small.
- Phases 3 and 4 are committed. Before anything else, read docs/agent-runs/phase-04/agent-report.md and review-report.md, modules/core (records, IDs, config, validation) and the committed samples. Use the REAL MatchCandidate fields, reject types, output paths and config keys from them. Do not guess. Existing wire formats and frozen examples must not change; additions must be additive, with their own schema version and frozen examples.
- The Stop hook blocks ending the session while source files are modified until a real `sbt check` has succeeded in Git Bash. Run `sbt fmt` before `sbt check`.
- STATUS values: COMPLETE | BLOCKED-ON | FAILED. BLOCKED-ON names the owning agent and attaches evidence.
- Ownership: entity-resolution-engineer owns modules/entity-resolution/** (including its gold set directory and evaluation code); domain-engineer owns modules/core/**; build-engineer owns build.sbt and project/**; dataset-engineer owns datasets/**; test-engineer owns tests/**. Nobody edits .claude/.
- Prefer small hand-written feature functions to new dependencies. If a library is truly needed, return BLOCKED-ON build-engineer.

STEP 1: entity-resolution-engineer, inventory first
Before writing code, return ONE BLOCKED-ON listing everything you need from other owners: core config keys (policy version, accept, reject and unresolved thresholds, feature weights, the LLM adjudication band, cache settings), any extra core types, and any build dependencies. For each config value propose a number and a reason; I approve values in the gate. I route domain-engineer and build-engineer once each, then resume.

STEP 2: entity-resolution-engineer, implementation (modules/entity-resolution)
Implement the subsystem against the Phase 3 contracts and the Phase 4 MatchCandidate records. Functions must be pure and serializable so they can be reused inside Spark later.
- Exact identifier rules for DOI, arXiv ID, ORCID, OpenAlex ID, Semantic Scholar ID and repository URL.
- Normalization for Unicode, punctuation, whitespace, title markup, initials, name order and DOI prefixes.
- Features: researcher-name similarity, initials, author order, coauthor overlap, affiliation compatibility, ORCID or external IDs, title similarity, year distance, venue compatibility, citation-neighborhood evidence when available, and source reliability.
- A versioned scoring policy with separate accepted, rejected and unresolved thresholds, all read from configuration.
- Conflict detection: when authoritative identifiers disagree, emit a conflict. Never merge silently.
- Outputs: accepted, rejected, unresolved and conflict, each with provenance and the policy version. Researcher-identity and work resolution are reported separately. A local runner reads the Phase 4 sample outputs and writes to a git-ignored path.
- LLM adjudication, WITHOUT any live call. There is no AWS or Bedrock access in this phase, and no network model call may be made. Build the port and everything around it: an adjudicator interface, a strict JSON schema with accept, reject and abstain outcomes (abstain is always allowed), a versioned prompt template, validation that rejects any output that creates an identifier not present in the candidates or alters a source record, restriction to a bounded unresolved band, and a cache keyed by input hash, prompt version, model version and policy version (local file-backed implementation). Test it only with a deterministic FAKE adjudicator that is clearly labelled as a test double. The real Bedrock-backed adapter is out of scope and must be disclosed as not implemented. The LLM-adjudicated path is therefore reported as NOT EVALUATED, never estimated.
- The review queue generator for gold labeling (see STEP 3).
- Unit and property-style tests for normalization, features, thresholds, conflict handling, abstention, the cache key and the schema validation. Run `sbt fmt`, then `sbt check`, in Git Bash.

STEP 3: gold set, with me labeling
1. entity-resolution-engineer generates a review queue of at least 200 candidate pairs from the committed Phase 4 linked samples, stratified across match paths (exact ID, deterministic bibliographic, probabilistic) and including near-threshold pairs and hard negatives (common names, same-name different people). The sampling is seeded, the seed is recorded, and every pair carries the source record IDs of both sides so each example is traceable. If the samples cannot support 200 pairs, report the real count; never invent pairs.
2. The queue is a plain file I can open in an editor (CSV or a Markdown table) showing the two records side by side with their evidence. It must NOT show the matcher's score, path or decision.
3. You may add two columns, `assistant_suggestion` and `assistant_rationale`, computed from the evidence alone without reading any matcher output. The columns `human_label`, `human_reviewer` and `reviewed_on` are mine: you must NEVER fill them. Evaluation uses only rows where I filled `human_label`.
4. Stop and tell me the file path and how many rows. Wait until I say the labeling is done. Then verify that every labeled row has a reviewer and a date, and report how many rows I labeled and how many I marked unsure.

STEP 4: evaluation (after labeling)
- Split the labeled set into a dev part and a held-out test part (seeded, recorded, stratified). Choose or confirm thresholds using the dev part only. Report the headline metrics on the held-out part.
- Report precision, recall, F1, confusion matrix and coverage, separately for researcher-identity resolution and work resolution, and by match path (exact ID, deterministic bibliographic, probabilistic; LLM-adjudicated is NOT EVALUATED). Include the unresolved rate.
- Threshold sensitivity analysis on both parts, labelled clearly as analysis and not the headline numbers.
- Error analysis: at least ten false positives and ten false negatives when available; if fewer exist, say so.
- No data leakage: matching code must not read, import or depend on gold labels. Put the gold loader and evaluation in a separate package that no matcher code references, and add a test that checks this. Gold labels are never used to set feature weights.
- Run `sbt check` and the gold-set evaluation. Show the output.
Report the policy version, feature definitions, thresholds, prompt and model version fields (model version is "none, fake adjudicator only"), confusion matrix, unresolved rate and representative errors. These numbers come from small samples; do not extrapolate them.

STEP 5: review and checks
1. Invoke code-reviewer (read-only) on modules/entity-resolution, the modules/core additions, the gold set files and the evaluation code. It must return APPROVE and must explicitly verify that there is no leakage from evaluation labels into matching logic. Route findings to the owning agent and record docs/agent-runs/phase-05/repair-01.md (and repair-02.md if needed).
2. `git status -sb`: no large files, secrets, target/ output or local run output are present.

EVIDENCE (write at my direction)
- docs/agent-runs/phase-05/agent-report.md: each agent's report verbatim, as headed sections, with a short provenance header.
- review-report.md: the reviewer's report verbatim. test-report.md: sbt check summary and the evaluation output.
- human-gate.md: pre-fill everything except the decision and checklist boxes, in the first person as me, and do not commit. Put the line "Drafted with Claude Code; reviewed by me before signing." directly above the Signed line, and leave Signed and the boxes empty for me. Include disclosures: no live LLM adjudication (fake adjudicator only, real adapter not implemented), the LLM path NOT EVALUATED, the real gold-set size and my labeling counts, the small sample size and any thin strata, ownership exceptions, the Stop-hook 9-block cap, and the config values I must approve (with proposals and reasons). Gate checklist (unticked):
  - exact ID conflicts do not silently merge
  - the LLM port can abstain
  - evaluation examples are traceable to source records
  - gold labels are human-reviewed
  - precision and recall are reported separately, not hidden behind one aggregate score
  - the reviewer verified there is no data leakage from evaluation labels into matching logic
  - code review returned APPROVE
- Finish with `git status -sb` and the exact list of files to stage by explicit path (never git add -A).
