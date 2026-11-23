**1. STATUS:** COMPLETE

**2. REQUEST:** Read-only adversarial review of the uncommitted Phase 9 diff against HEAD 97c5115. Scope: the 11 production files in `modules/rag/src/main/scala/`, the rag tests and the benchmark JSON, and the 7 test-engineer files in `tests/src/test/scala/ragadv/`. `docs/agent-runs/**` was excluded.

**3. VERDICT:** CHANGES-REQUIRED. This is a recommendation only; the human decides.

**4. FINDINGS**

I checked every finding below against the file contents. Six of them (D1–D6) were already found by test-engineer and are written as `pendingUntilFixed` tests. Those tests pass while the defect is still there, so a green `sbt check` does not mean they are fixed.

**BLOCKING**

- **B1 — Directory entries can point a name at someone else (RAG-P9-D4). Owner: rag-engineer.**
  - Where: `C:\Users\kalvi\scholarchain\modules\rag\src\main\scala\Resolver.scala:102-103`, `:122-128`.
  - Evidence: `nameMatches` compares the asked name only with the directory entry's own `displayName`/`nameVariants`. `vertex()` (lines 59-70) checks the ID, that the vertex exists and its `loadRunId`. It never compares the vertex's `displayName` with the asked name.
  - Failure: the directory returns `DirectoryEntry(jon.rid, "Alice Archer", List("Alice Archer"), …)`. That resolves as `unique_name_match`, and the whole answer about "Alice Archer" is really Jon Jung's metrics. Reproduced in `AdversarialCollabIdentitySpec.scala:193-202`, still pending.
  - Why it matters: it breaks "never silently picks" and lets the answer describe the wrong person.

- **B2 — The model's wording of a VERIFIED claim is shown as fact without being checked (RAG-P9-D2, plus a semantic variant). Owner: rag-engineer.**
  - Where: `C:\Users\kalvi\scholarchain\modules\rag\src\main\scala\Verification.scala:118-131` and `:170-200`; `C:\Users\kalvi\scholarchain\modules\rag\src\main\scala\Runtime.scala:637`.
  - Evidence: rule 5 checks only ID-shaped tokens and ASCII numbers in `text`. `compose` then prints `v.claim.text` verbatim under "Verified findings".
  - Failure (graph claim): the claim `{subjectIds:[alice], attribute: distinct_coauthors, value: 2}` with text "Alice Archer and her closest collaborator Mallory Mole: … is 2." is VERIFIED. So is the same claim worded as "Alice Archer has a weighted degree of 2". That second case mixes up breadth and intensity, which the phase requires to be kept apart.
  - Failure (semantic claim, not covered by any test): a retrieved description says "Alice Archer coauthored with Jon Jung on Harbor work". The claim `{type: semantic, subjectIds:[alice], attribute: description, value: "Alice Archer coauthored with Jon Jung", text: "Alice Archer coauthored with Jon Jung.", evidenceIds:[S1]}` passes every check in `semantic()`: verbatim, at least 8 characters, no digits, no IDs. It is printed as a verified finding.
  - Why it matters: untrusted semantic text is shown to the user as fact about a coauthorship edge, which breaks "semantic context never proof of an edge". The fixture injection test only covers payloads with digits (999), so it does not catch this.

- **B3 — The resolver picks silently when another candidate was refused because a read failed. Owner: rag-engineer.**
  - Where: `C:\Users\kalvi\scholarchain\modules\rag\src\main\scala\Resolver.scala:128-159`.
  - Evidence: `refused` is only looked at when `confirmed` is empty. `case List(c) => Resolved(name, c, "unique_name_match")` fires even when other directory candidates were refused.
  - Failure: "Wei Zhang" returns weiW and weiH. The `ResearcherById` read for weiH fails (storage `Retry` gives up, or the graph deadline passes between the two reads, which `BoundedGraph.read` reports as "graph deadline exceeded"). The runtime resolves to weiW and answers about one homonym without saying so. The same happens when weiH's vertex comes from a stale run.
  - Why it matters: it directly breaks "abstain on ambiguity, never silently pick". The existing bound test (`AdversarialCollabIdentitySpec.scala:119-140`) only passes because the bound check fires first.
  - Fix: if any candidate was refused and exactly one was confirmed, abstain.

**MAJOR**

- **M1 — A NaN resolution confidence counts as confident (RAG-P9-D3). Owner: rag-engineer.**
  - Where: `Resolver.scala:153`.
  - Evidence: `resolutionConfidence.exists(_ < min)` is false for NaN, so corrupt resolver output resolves silently.
  - Reproduced in `AdversarialCollabIdentitySpec.scala:102-109`, still pending.

- **M2 — The context budget is not enforced on what is actually sent (RAG-P9-D6). Owner: rag-engineer.**
  - Where: `C:\Users\kalvi\scholarchain\modules\rag\src\main\scala\Evidence.scala:363-365` and `:383-392`.
  - Evidence: `fit` measures against the input `gaps`. The final bundle then adds one `context_budget` gap per dropped item, plus the cap and derived-input gaps.
  - Failure: 300 padded facts with a budget of 1000 tokens give a prompt bundle many times over the budget (`AdversarialCollabBudgetSpec.scala:120-126`, pending).
  - Also: `AnswerSynthesizer.data` (`C:\Users\kalvi\scholarchain\modules\rag\src\main\scala\Synthesis.scala:89-96`) adds the question (up to `maxQuestionChars`) outside the budget.

- **M3 — No exception boundary, so some failures leave no audit record (includes RAG-P9-D5). Owner: rag-engineer.**
  - Where: `Runtime.scala:200-228` (no try around the pipeline).
  - Unguarded calls:
    - `GraphAccess.scala:59`: `reader.read`. The storage `Retry.run` (`Retry.scala:46-49`) does not catch exceptions, so a `GraphQueryPort` that throws escapes.
    - `Resolver.scala:118`: `directory.byName`. Not wrapped, and a `Right(null)` causes an NPE.
    - `C:\Users\kalvi\scholarchain\modules\rag\src\main\scala\Prompts.scala:197-205`: a `null` from `llm.complete` causes a MatchError. This is D5, pending in `AdversarialCollabModelOutputSpec.scala:312`.
    - `C:\Users\kalvi\scholarchain\modules\rag\src\main\scala\Agents.scala:238`: `ResearcherId.parse(n).toOption.get` on coauthor IDs. `GraphDecode.coauthor` only checked those as generic evidence IDs, so a `work:`/`inst:` ID throws.
  - Failure: any of these throws out of `answer()` before `finish()`, so no audit record is written.
  - Why it matters: the requirement is that every request is audited.

- **M4 — After an audit failure the "Refused" answer still carries verified claims. Owner: rag-engineer.**
  - Where: `Runtime.scala:754-781` together with `:71-107`.
  - Evidence: on audit failure only `text`, `status` and `sha` are replaced. `claims = p.claims` and `bundle` stay as they were, and `toCore` never checks `status`.
  - Failure: services call `toCore` on a Refused answer and get `AnswerClaim`s with status `Supported` and confidence 1.0. The unaudited answer is released despite the "no unaudited answer is released" text.
  - Test gap: the test at `C:\Users\kalvi\scholarchain\modules\rag\src\test\scala\CollabRuntimeSpec.scala:539-543` checks only `text`.

- **M5 — Non-ASCII digits get past the number checks (RAG-P9-D1). Owner: rag-engineer.**
  - Where: `Verification.scala:55`.
  - Evidence: Java `\d` matches ASCII only. Arabic-Indic or fullwidth digits skip rule 5 and the semantic no-numbers rule.
  - Pending in `AdversarialCollabVerificationSpec.scala:245-280`.

**MINOR**

- **m1 — A claim citing conflicting values is VERIFIED if one value matches. Owner: rag-engineer.**
  - Where: `Verification.scala:157-200`.
  - Evidence: when several cited facts for the same subjects, attribute and window hold different values (the bundle keeps both and records `conflicting_graph_values`), the claim is VERIFIED if any one of them matches. The documented rule says that case is CONFLICTING.
  - How it can happen: a resolved identity whose vertex has no `displayName` gets the directory name, while the `display_name` fact from the coauthor listing is `null`.

- **m2 — The truncation limit can drift from the storage row limit. Owner: rag-engineer.**
  - Where: `Runtime.scala:117`, `C:\Users\kalvi\scholarchain\modules\rag\src\main\scala\GraphAccess.scala:62`.
  - Evidence: `graphRowLimit` is a free constructor value, not taken from the `NeptuneSettings` the reader uses.
  - Failure: if it is set above `storage.neptuneResultRowLimit`, cut lists are never flagged as truncated. The runtime then emits negative facts it cannot back up: `path_exists=false` (exhausted search) and "the stored list was read completely".
  - Fix: derive it from `NeptuneSettings`.

- **m3 — Planned constraints are dropped without telling the user. Owner: rag-engineer.**
  - Where: `C:\Users\kalvi\scholarchain\modules\rag\src\main\scala\Planner.scala:226-227`; `Runtime.scala` `perOp`.
  - Evidence: `plan.venue` is never used, and neither is `plan.topic` unless `topic_filter` is planned. Neither produces a gap or an abstention.
  - Failure: "coauthors of Alice Archer in 2020-2021 at SIGMOD" returns all coauthors as if the filter had been applied.

- **m4 — `cross_community_degree` has the wrong claim type. Owner: rag-engineer.**
  - Where: `Agents.scala:90-95`.
  - Evidence: it is typed Community, while the synthesis prompt (`Prompts.scala:70-72`) and the glossary call it bridge importance. A model that follows the prompt and types it `bridge` is downgraded to PARTIALLY_SUPPORTED.

- **m5 — `atInstitution` throws away the gaps from `direct()`. Owner: rag-engineer.**
  - Where: `Agents.scala:612-613`.
  - Evidence: `direct(...).copy(gaps = Nil)` drops `metrics_unavailable` and `coauthor_unavailable`.

**NIT**

- **n1 — Hop provenance lookup ignores the window. Owner: rag-engineer.**
  - Where: `Agents.scala:225-231`.
  - Evidence: the per-hop step is found by `researcherId` only. It is correct today because every `CoauthorsInWindow` read in a request uses the same window, but it is fragile.

**Checked with no finding:**
- Module boundaries: rag imports only `scholarchain.core`, `scholarchain.storage` and `ujson`. No HTTP, AWS SDK or Bedrock code.
- Templates: only fixed storage `QueryTemplate`s run, values go only as parameters, and a per-plan allowlist is enforced in `BoundedGraph`.
- Strict plan and claims schemas: unknown fields are refused, so leaked `reasoning`, `cypher` or `verified` fields fail.
- Instruction and data are kept in separate roles. Prompt versions are pinned to their SHA-256.
- Retries are bounded with a hard cap. The model ID comes from config only.
- Every Fact carries `metricVersion` and `graphRunId`. Path search is bounded by depth, expansions, deadline and number of paths. An incomplete search produces a gap, not a negative fact.
- The audit record has the plan, resolved IDs, evidence IDs, metric version, graph run, prompt/model versions, tokens, latency, verdicts and the answer hash, and stores the question only as a hash.
- Fakes are clearly labelled, both in the rag tests and in `ragadv`.

**5. UNVERIFIED**
- Whether `sbt check` passes on the current content. Command: `sbt check` at the repository root.
- Whether each `pendingUntilFixed` test still reproduces its defect, so the wrapper is not hiding a fixed or broken test. Command: `sbt "tests/testOnly scholarchain.adversarial.ragadv.AdversarialCollab*"`. Check that D1–D6 are reported as pending, not failed.
- Whether B2 (semantic variant), B3 and M4 reproduce when run. Each needs a new test. I described the inputs above, but I can't run them.
- Whether the hand-computed benchmark expectations in `C:\Users\kalvi\scholarchain\modules\rag\src\test\resources\benchmark\collab-benchmark-v1.json` are correct. I did not recompute them. Command: `sbt "rag/testOnly scholarchain.rag.CollabBenchmarkSpec"`.
- The Neptune openCypher node JSON shape. It is marked UNVERIFIED in the code, and no live endpoint was used.

**6. OWNERSHIP AUDIT**

| Path | Writer (per orchestrator) | Owner (`docs/agents.md`) | OK? |
|---|---|---|---|
| `modules/rag/src/main/scala/{Planner,Prompts,RuntimePorts,RuntimeSettings,GraphAccess,Evidence,Resolver,Agents,Synthesis,Verification,Runtime}.scala` | rag-engineer | rag-engineer | Yes |
| `modules/rag/src/test/scala/{CollabFixture,FakeLlm,CollabRuntimeSpec,CollabBenchmarkSpec}.scala` | rag-engineer | rag-engineer (module tests belong to the module owner, section 3) | Yes |
| `modules/rag/src/test/resources/benchmark/collab-benchmark-v1.json` | rag-engineer | rag-engineer | Yes |
| `tests/src/test/scala/ragadv/{CollabAdv,AdversarialCollab*}.scala` | test-engineer | test-engineer | Yes |
| `docs/agent-runs/phase-09/`, `docs/agent-runs/phase-10/` | not reviewed (excluded) | — | — |

- No tracked file is modified; git status shows only untracked additions, all inside the owners' paths.
- Not verifiable: which agent wrote the earlier partial versions of `Planner.scala`, `Prompts.scala`, `RuntimePorts.scala` and `RuntimeSettings.scala` from the interrupted runs. The orchestrator should confirm from the run records.

**7. ROUTED OUT / BLOCKED-ON**
- Every fix (B1–B3, M1–M5, m1–m5, n1) goes to rag-engineer.
- Once rag-engineer fixes D1–D6, test-engineer must remove the matching `pendingUntilFixed` wrappers. `pendingUntilFixed` fails when its body passes, so that removal has to be routed alongside each fix.
- New regression tests for B2 (semantic variant without digits), B3 and M4: test-engineer for `tests/**`, or rag-engineer for module tests.
- No IAM, network, Terraform or secret changes are in the diff, so nothing needs escalating to the human for security.

Final verdict: REQUEST_CHANGES
