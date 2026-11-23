## Phase 9: runtime collaboration-analysis workflow in modules/rag

**STATUS: BLOCKED-ON** (human). The runtime is implemented and every rag test passes, but I could not record a successful `sbt check` for the Stop hook. Two reasons:

- **The check was not seen to finish.** The `sbt check` I started (background task bqsgau0pm) passed formatting, compile and contractTest. Its last step, markTestRun, was still in the Spark `PipelineSpec` at 2:35 AM, so I have no full result. An earlier run was killed by my own `timeout 598` (EXIT 124) while still running.
- **This harness cannot record it from an agent session.** `verify-tests-ran.sh record` needs a Bash call that returns `sbt check` output containing `[success]`. Any call running longer than 180 s is moved to the background, so the hook never sees it finish, and a full `sbt check` takes well over 180 s here.

The fix needs the human: run `bash .claude/hooks/verify-tests-ran.sh run` in a normal terminal, then check the result.

**REQUEST:** Implement the Phase 9 Graph-RAG collaboration-analysis workflow, with fakes, a benchmark and audit, in modules/rag only.

### FILES CHANGED (all in modules/rag; no file deleted, nothing committed)
Pre-existing untracked partial files:
- **Kept, with small changes:**
  - `C:\Users\kalvi\scholarchain\modules\rag\src\main\scala\Planner.scala`
    - `researcher_ranking` may also use CoauthorsInWindow, so it can scope a ranking to a researcher's coauthors.
    - `topic_filter` now uses vector kinds researcher/community and core RetrieveDocuments.
    - Added the `validated` import.
  - `C:\Users\kalvi\scholarchain\modules\rag\src\main\scala\RuntimeSettings.scala`: `defaultWindow` is now the widest window, ties broken by the latest one (before, ties went to the earliest).
- **Kept, unchanged apart from scalafmt:**
  - `C:\Users\kalvi\scholarchain\modules\rag\src\main\scala\Prompts.scala`
  - `C:\Users\kalvi\scholarchain\modules\rag\src\main\scala\RuntimePorts.scala`
- **Replaced:** none.

New main sources in `C:\Users\kalvi\scholarchain\modules\rag\src\main\scala\`:
- `GraphAccess.scala`: BoundedGraph (template allowlist, deadline, memoizing, row-limit truncation flag), template IDs, row decoders.
- `Evidence.scala`: ClaimType, Fact, RagBundle (graph and semantic evidence apart, `toCore`), EvidenceBuilder (caps, token budget, deterministic IDs).
- `Resolver.scala`: ResearcherResolverAgent.
- `Agents.scala`: metrics, path finder, community analyst, ranking, temporal, coauthor/institution and semantic-context agents.
- `Synthesis.scala`: strict claims schema and AnswerSynthesizer.
- `Verification.scala`: ClaimVerifier and verdicts.
- `Runtime.scala`: orchestration, abstention codes, answer composition, metric glossary, AuditRecord, `toCore`.

New tests in `C:\Users\kalvi\scholarchain\modules\rag\src\test\`:
- `scala\CollabFixture.scala`
- `scala\FakeLlm.scala`
- `scala\CollabRuntimeSpec.scala`
- `scala\CollabBenchmarkSpec.scala`
- `resources\benchmark\collab-benchmark-v1.json`

Nothing under docs/agent-runs/ was read or changed.

### COMMANDS RUN (real exit status)
- `git status --short`: 0.
- `sbt -batch "rag/compile"`: first run failed with compile errors, which I fixed; second run succeeded.
- `sbt -batch "rag/testOnly scholarchain.rag.CollabBenchmarkSpec"`:
  - Run 1: 9 failed (wrong fixture person keys, fixed).
  - Run 2: 18/18 questions pass (a `-z Q02` debug run in between).
- `sbt -batch "rag/testOnly scholarchain.rag.CollabRuntimeSpec"`:
  - Run 1: compile error, fixed.
  - Run 2: 3 failed. I pinned the prompt hashes, changed the fake clock step, and made the resolver report why it rejected a candidate.
- `sbt -batch "rag/test"`: `Tests: succeeded 147, failed 0`.
- `sbt -batch "rag/scalafmtAll"`: success, 15 files reformatted.
- `timeout 598 sbt check | tee ...`: killed by my timeout (EXIT 124) during Spark tests. It printed all 18 BENCHMARK lines (all pass) before it was killed.
- `sbt check` (background task bqsgau0pm), observed so far:
  - scalafmtCheckAll, scalafmtSbtCheck and Test/compile each `[success]`.
  - contractTest `[success]` (374 + 64 tests, 0 failed).
  - markTestRun still running at handback; no `[error]` or FAILED line so far.

### TESTS
- `sbt check`: NOT COMPLETE, so neither PASS nor FAIL. Observed tail before handback:
  ```
  [success] Total time: 28 s, completed Nov 23, 2026, 2:19:48 AM
  [info] - paths: pathCountCapped says that the per-node path cap dropped paths
  [info] PipelineSpec:
  ```
- `sbt -batch rag/test`: PASS, 147 succeeded, 0 failed (includes the Phase 8 suites).
- **How the benchmark runs:** CollabBenchmarkSpec is part of the rag tests, so it runs inside `sbt check` (markTestRun) and `rag/test`. It prints one BENCHMARK line per question.

### PROVENANCE
- **Fakes:** every result below uses fake dependencies on fixture data. No real model, no AWS, no credentials.
  - FakeLlm is a rule-based planner plus a synthesizer that copies evidence. It is not a model.
  - FixtureNeptune runs behind the real storage `ReadOnlyGraphReader` and `Retry`.
  - The directory, semantic source, audit store and clock are fakes too.
- **Model ID:** from config only, `models.generationModelId` (in tests, the dummy `example-generation-model` from RagFixtures).
- **Prompts** (each version pinned to its SHA-256 by a test):
  - `query-planner-prompt-v1`: sha256 4b79eb4477bc8635d133abb44e032774f9e891bd6d3203aba71d870e6468c8dc.
  - `answer-synthesis-prompt-v1`: sha256 6628253a51dbfba55d23de7415959736bfdf0d6897bc15be5b72a480b2542aea.
- **Other versions:** schemas `query-plan-schema-v1`, `answer-claims-schema-v1`, `scholarchain-evidence-bundle-v1`, `scholarchain-rag-audit-v1`, `planner-data-v1`, `synthesis-data-v1`; verifier `claim-verifier-v1`; glossary `metric-glossary-v1`.
- **Fixture:** CollabFixture, 11 synthetic researchers, 10 synthetic works, windows 2018-2019 and 2020-2021. Benchmark file: `collab-benchmark-v1`.

**Fake-backed benchmark results** (fixture data; FAKE model, FAKE stores):

| Question | Category | Status | Expected facts verified | Verdicts |
|---|---|---|---|---|
| Q01 | coauthor breadth | answered | 4/4 | 5 VERIFIED |
| Q02 | max team size | answered | 3/3 | 7 VERIFIED |
| Q03 | direct collaborators | answered | 4/4 | 7 VERIFIED |
| Q04 | shortest path | answered | 4/4 | 18 VERIFIED |
| Q05 | no path / components | answered | 2/2 | 8 VERIFIED |
| Q06 | component lookup | answered | 2/2 | 4 VERIFIED |
| Q07 | community comparison | answered | 7/7 | 23 VERIFIED |
| Q08 | bridge researchers | answered | 6/6 | 37 VERIFIED |
| Q09 | temporal comparison | answered | 5/5 | 16 VERIFIED |
| Q10 | institution filter | answered | 3/3, forbidden fact absent | 16 VERIFIED |
| Q11 | topic filter | abstained (topic_filter_unsupported) | n/a | none |
| Q12 | semantic explanation | answered | 1/1 | 2 VERIFIED |
| Q13 | ambiguous name | abstained (identity_ambiguous) | 2 candidates | none |
| Q14 | unknown name | abstained (identity_not_found) | n/a | none |
| Q15 | ranking by intensity | answered | 6/6 | 13 VERIFIED |
| Q16 | global ranking | abstained (global_ranking_unsupported) | n/a | none |
| Q17 | uncomputed window | abstained (window_not_computed) | n/a | none |
| Q18 | default window | answered | 1/1 | 5 VERIFIED |

- I computed the expected values by hand from the fixture works. They match the fixture's reference computation, so the benchmark checks plumbing, bounds, verification and abstention.
- It says nothing about real model quality or real AWS.

### Design summary
- **Plan operations** (allowlist): researcher_ranking, max_team_size, coauthor_breadth, direct_coauthors, shortest_path, component_lookup, community_comparison, bridge_ranking, temporal_comparison, topic_filter, institution_filter, semantic_explanation.
  - The plan is strict JSON with no free query text.
  - Names, institution, topic, venue and ORCIDs must appear in the question.
- **Graph query templates:** only the closed storage QueryTemplate set, `neptune-ro/<Template>/v1`: ResearcherById, WorkById, CoauthorsOf, CoauthorsInWindow, AffiliationsOf.
  - The plan restricts which ones a request may run.
  - `$limit` comes from config.
- **Identity resolution:**
  - Uses directory candidates whose name or a name variant matches, whose vertex exists, and whose `loadRunId` matches the graph run.
  - An ORCID in the question resolves directly.
  - Abstains instead of choosing when: several candidates match, results hit the lookup bound, there are conflicting pairs, or recorded confidence is below 0.8.
  - Unresolved mention pairs are kept but stated as a gap.
  - Ambiguous answers list each candidate with affiliations, coauthors and confidence.
- **Verification**, in order:
  1. A claim must cite evidence, and every cited ID must exist in the bundle.
  2. Every subject must be a canonical ID known to the bundle.
  3. Semantic claims need a verbatim excerpt of a cited description, with no numbers, citing semantic items only.
  4. Graph claims need cited graph facts of the same attribute and subjects. A matching window and value means VERIFIED; another value or window means CONFLICTING; semantic context never supports them.
  5. An unknown ID in the text makes the claim UNSUPPORTED; a number not in the evidence makes it PARTIALLY_SUPPORTED.
  - Answer text shows only VERIFIED wording. PARTIALLY_SUPPORTED claims are restated from the evidence; the rest are listed as "not presented as fact".
- **Abstention codes:** question_invalid (refused), plan_invalid, window_not_computed, temporal_needs_two_windows, identity_not_found, identity_ambiguous, subject_missing, path_needs_two_researchers, global_ranking_unsupported, topic_filter_unsupported, no_evidence, synthesis_output_invalid, no_verified_claims, audit_failed (refused: an unaudited answer is never released).
- **Which tests use which fakes:**
  - CollabRuntimeSpec and CollabBenchmarkSpec use FakeLlm modes plus FixtureNeptune (behind the real reader), FixtureDirectory, FixtureSemantic, MemoryAudit and FakeClock.
  - FakeLlm can return well-formed output, malformed JSON (once or always), throttling, fatal errors, extra fields such as `cypher` or `verified`, leaked reasoning, foreign operations, invented names, fabricated IDs, obedience to injected instructions, unsupported claims, wrong values or windows, extra numbers, and too many claims.
- **Ports:**
  - Reused: storage GraphReader / ReadOnlyGraphReader / QueryTemplate, Clock, and (through the Phase 8 SemanticRetriever) VectorStore, ObjectStore and Embedder.
  - Rag-owned with no production adapter: LlmPort, ResearcherDirectory, AuditSink, SemanticSource.

### ROUTED OUT
- **Bedrock or other LLM adapter:** owner unclear in docs/agents.md, so this is a question for the human. I did not write one.
- **ResearcherDirectory production adapter** (name index over nodes_researcher): storage-engineer.
- **AuditSink production adapter:** storage-engineer (table or prefix), with infra-engineer for the Terraform.
- **A ranking template for global "most/top" questions:** storage-engineer. Until it exists, the runtime abstains.
- **A topic relation template** for graph-side topic filters: storage-engineer, plus the data owners.
- **No CONFLICTING value in core VerificationStatus:** domain-engineer. It is mapped to unsupported for now.
- **No `rag.*` config keys yet:** domain-engineer. Limits are constructor defaults for now.

### BLOCKED-ON
- **Owner:** human.
- **Ask:** run `bash .claude/hooks/verify-tests-ran.sh run` from the repository root in a normal terminal. It records the marker if `sbt check` passes. Also check how task bqsgau0pm ended.
- **Evidence:**
  - Agent Bash calls longer than 180 s are moved to the background, so `verify-tests-ran.sh record` never sees `sbt check` output.
  - A full `sbt check` here takes more than 10 minutes, mostly the Spark and entity-resolution suites.
  - bqsgau0pm passed format, compile and contractTest. markTestRun was still in Spark `PipelineSpec` at 2:35 AM with no failures so far.

### RISKS AND FOLLOW-UPS
- **Unverified Neptune response shape.** I assumed `{"~id","~properties"}` and JSON-string array properties; this has not been checked against a live endpoint.
- **Nothing ran against real services.** Not exercised against real AWS or a real model: Neptune, the S3 Vectors / S3 / embedder path (FixtureSemantic stood in), directory, audit, Bedrock.
- **Semantic retrieval was faked in the runtime tests.** The runtime tests used a fake SemanticSource, not SemanticRetriever over the Phase 8 in-memory stores.
- **Prompt quality is untested against a real model.**
- **Known failure modes:**
  - Rankings are scoped to the named researchers or one researcher's coauthors, never global.
  - A cut path search makes no negative claim; it records the gap `path_search_incomplete`.
  - Context-budget trimming drops semantic context first.
  - The verifier accepts a decimal rounded to 2 or more places.
  - Claim text is checked for numbers and IDs, not for names or other free-text assertions.
- **Changed default window.** `defaultWindow` now prefers the latest of equally wide windows, a behaviour change to a pre-existing partial file.
