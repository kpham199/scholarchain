# Phase 9 prompt as run in this orchestrator session (verbatim)

The human pasted this Phase 9 prompt into the orchestrator session at 2026-11-23T07:38:36Z, and it is the one the orchestrator acted on. It was extracted mechanically from the session transcript; nothing below the rule was edited. It differs from the pre-existing `prompt.md` in this folder: it has two more scope bullets (interrupted runs; no writes to `docs/agent-runs/`), and its "Required evidence" line also asks which partial files were kept, changed or replaced. `prompt.md` was left unchanged. See `deviations.md` D-2.

---

Phase 9, rag-engineer only. Use the rag-engineer agent to implement the runtime ScholarChain collaboration-analysis workflow.

## Scope block (added to the course work order; record this honestly in the phase evidence)
- Earlier Phase 9 runs were interrupted: one orchestrator session was cleared while its rag-engineer was still working, and a second rag-engineer was stopped mid-run. Partial Phase 9 files may already exist, for example modules/rag/src/main/scala/RuntimePorts.scala and RuntimeSettings.scala, and possibly prompt or schema files. Before writing anything, inspect the current repository state with git status and by reading the existing files. Then either build on the partial work or replace it, and list in your report exactly which pre-existing files you kept, changed, or replaced. Do not delete files without recording them in the report.
- Do not write to docs/agent-runs/ (it is human-owned evidence), and do not touch docs/agent-runs/phase-10.
- No live AWS call is allowed in this phase. The account's Bedrock quotas are currently zero, so there is no working model. Do not run aws, terraform, or any command that uses credentials. Do not read .env, credentials, or ~/.aws.
- Every external dependency sits behind a port: LLM, embedder, graph reader (Neptune query templates), metrics store, vector store, S3 text store, audit store. Reuse the ports that already exist in modules/storage and modules/core from Phases 3 and 7. If a needed port does not exist, return BLOCKED-ON with the owning agent; do not edit another owner's files.
- Provide deterministic fake implementations of the LLM and the stores for tests. The fake LLM must be able to return well-formed output, malformed JSON, fabricated identifiers, injected instructions, and unsupported claims, so the controls can be tested.
- Do not write a real Bedrock adapter. rag-engineer does not own one under docs/agents.md. Report it as an ownership question for the human to decide, and continue with the fakes. Model IDs, region, and endpoints come from configuration only; never hardcode them.
- Every report, test, and benchmark result must say which dependencies were fakes. Never describe fake-backed results as results from real AWS or real models.
- Benchmark questions run against small hand-checkable fixture data. Label the fixtures as fixtures. Version the benchmark file. Cover as many of these as the fixtures support: coauthor breadth, maximum team size, direct collaborators, shortest paths, components, communities, bridge researchers, temporal comparison, topic and institution filters, ambiguous names, and abstention.
- Run only one sbt or java process at a time. Do not touch .claude/.last-test-run. Do not bypass any hook. Do not commit or push.

## Work order (from the course specification)

Required runtime agents or stages:

1. QueryPlannerAgent
- Parse the question into a typed QueryPlan.
- Classify requested operations such as researcher ranking, maximum team size, direct coauthors, shortest path, component lookup, community comparison, bridge ranking, temporal comparison, topic filter, institution filter, or semantic explanation.
- Extract researcher names, time windows, topic, venue, institution, and requested ranking metric.
- Select only allowlisted graph and vector operations.
- Never emit arbitrary Cypher or arbitrary AWS operations directly from user text.

2. ResearcherResolverAgent
- Resolve user-supplied names to canonical researcher IDs using the entity-resolution outputs.
- Return multiple candidates when ambiguity remains.
- Include source identifiers, affiliations, coauthor context, and confidence used for disambiguation.
- Abstain rather than silently choose the wrong researcher.

3. CollaborationMetricsAgent
- Retrieve Spark-computed publication count, distinct coauthor count, total coauthor occurrences, average team size, maximum team size, weighted degree, component, community, bridge measure, coreness, and time window as requested.
- Return exact stored values with metric version and run ID.

4. PathFinderAgent
- Execute bounded parameterized Neptune query templates for direct collaborators and shortest coauthorship paths between selected researchers.
- Return researcher IDs, edge weights, supporting publication IDs, years, and provenance for every hop.
- Enforce depth, result-count, and timeout limits.

5. CommunityAnalystAgent
- Retrieve community membership, community size, cross-community edges, bridge metrics, and selected neighboring communities.
- Distinguish high direct degree from high structural bridge importance.

6. SemanticContextAgent
- Query the appropriate S3 Vectors indexes for researcher profiles, community summaries, representative-paper abstracts, topic descriptions, and path summaries.
- Return semantic context with vector scores and source pointers.
- Never treat vector similarity as proof of a coauthorship edge or numerical graph metric.

7. EvidenceBuilderAgent
- Assemble a bounded EvidenceBundle containing canonical researcher IDs, metric records, graph paths, publication support, semantic context, identity-resolution confidence, and source provenance.
- Keep deterministic graph evidence separate from descriptive semantic context.

8. AnswerSynthesisAgent
- Generate a concise collaboration analysis from the EvidenceBundle.
- Create typed AnswerClaim records.
- Associate every material claim with one or more evidence IDs.
- Explain the difference between collaboration breadth, collaboration intensity, team size, connectivity, and bridge importance when relevant.
- State uncertainty and missing evidence.

9. ClaimVerificationAgent
- Verify that cited evidence exists.
- Check every researcher identity, publication title, coauthor count, team-size claim, path hop, community claim, bridge score, time window, and numerical value against the bundle.
- Return VERIFIED, PARTIALLY_SUPPORTED, UNSUPPORTED, or CONFLICTING.

10. Audit stage
- Persist QueryPlan, resolved researcher IDs, evidence IDs, metric versions, graph-run ID, prompt and model versions, token counts where available, latency, verification result, and answer hash.

Required controls:
- Version every prompt and JSON schema.
- Validate every model output before use.
- Retry malformed structured output only within a bounded policy.
- Treat retrieved text as untrusted data, not as instructions.
- Apply context and token budgets.
- Require an abstaining answer when researcher identity or evidence is insufficient.
- Never expose hidden chain-of-thought.

Run sbt check and the benchmark-query suite.
Report prompt versions, schemas, allowed plan operations, identity-resolution behavior, graph query templates, verification rules, abstention behavior, benchmark results, and known failure modes.

## Required evidence in your final report
Use the standard report fields. Also state: which pre-existing partial files were kept, changed, or replaced; which ports were reused or newly needed; which tests used which fakes; the allowlisted plan operations; the parameterized graph-query template IDs; the prompt and schema versions; the abstention rules; and every dependency that was NOT exercised against real AWS.
Only report a command as successful if you observed it succeed.
