# Phase 3 prompt

Saved after the run, not before it. The text below is the exact message the human sent for Phase 3, extracted from the session transcript with only the paste wrapper tags removed.

---

Phase 3: dataset-engineer and domain-engineer create the ScholarChain data contracts, configuration and dataset manifest.

You are the orchestrator in a fresh session. Route all work through the named subagents, one at a time, in this order: dataset-engineer, then domain-engineer, then code-reviewer. Subagents never call each other. Do not commit or push (the human commits). Do not weaken or edit any hook, and never write .claude/.last-test-run.

CONTEXT
- Windows; hooks run in Git Bash. Java 17 and sbt 1.13.1 (pinned in project/build.properties; the installed 2.1.0 runner only launches it). Docker, uv and the AWS CLI are NOT installed. Do not install anything. C: disk space is tight, so no large downloads.
- The Stop hook blocks ending the session while source files are modified until a real `sbt check` has succeeded in Git Bash. Dataset scripts and YAML do not trigger it, so you must run their validation yourself and show the output. Run `sbt fmt` before `sbt check`.
- STATUS values: COMPLETE | BLOCKED-ON | FAILED. BLOCKED-ON names the agent that owns the missing piece and attaches evidence.
- Ownership: dataset-engineer owns datasets/**. domain-engineer owns modules/core/** (including its test and resource roots). Neither may edit build.sbt, project/** (build-engineer) or anything under .claude/. If domain-engineer needs a library or an sbt change, it returns BLOCKED-ON build-engineer listing exactly what; you then run build-engineer for that one change and resume. The tests/ directory belongs to test-engineer; leave it alone.
- Enrichment datasets (human's choice, default): DBLP plus OpenAlex, Crossref and ORCID. If a dataset cannot be sampled within these rules without credentials or a signup, do not create any account or token; record it in the manifest as UNVERIFIED and report it.

NO INVENTION (applies to every file)
Every license, snapshot or version, URL, size estimate, checksum and identifier must come from the official source or from a file you computed, and must cite the source URL and retrieval date. If a value cannot be verified, write UNKNOWN with a note. Never guess. Checksums are only for files we hold (samples) or ones the source publishes.

STEP 1: dataset-engineer
- datasets/dataset-manifest.yaml: DBLP and each selected enrichment dataset, with source, license, snapshot, format, size estimate, S3 prefixes (planned, not created), checksums, subset rule, schema, linkage keys, update method, limitations, privacy notes and validation commands.
- datasets/scripts/: bounded download and sample-generation scripts, plus a manifest validation script. Use only tools already available in Git Bash on this machine (check first; do not install anything). Scripts must be idempotent, default to a dry run that prints the plan, require an explicit flag to touch the network, enforce byte and record caps, and never fetch a full corpus.
- datasets/samples/: small, real, legally redistributable excerpts (each under about 500 KB, about 2 MB total). Synthetic fixtures are allowed only if labelled synthetic and never described as source data.
- datasets/schemas/: schema notes per dataset, including field meanings and linkage keys.
- Run the validation script and every sample-generation script in dry-run mode, plus one real bounded sample fetch if the rules allow it. Show the output.

STEP 2: domain-engineer (read datasets/schemas first)
- Immutable Scala 3 domain records in modules/core: WorkRecord, AuthorMention, CanonicalResearcher, AuthorshipRecord, PublicationTeam, CoauthorPairCandidate, CoauthorEdge, ResearcherMetrics, Venue, Institution, Topic, Provenance, MatchDecision, GraphNode, GraphEdge, EvidenceItem, EvidenceBundle, QueryPlan, AnswerClaim, AnswerResponse.
- Enums: source type, match outcome, evidence type, collaboration metric, query operation, verification status.
- Stable ID functions, deterministic and independent of JVM defaults (fixed charset and separators):
  - work ID: namespace plus authoritative source ID when available
  - researcher ID: canonical external identifier when validated, otherwise a versioned ScholarChain identity ID
  - coauthor edge ID: hash of canonical ordered researcher IDs plus graph-window and policy version
  - chunk or profile ID: hash of entity ID, source version, document type, ordinal when needed, and text hash
  - graph edge ID: hash of edge type, canonical endpoints, policy version, and source evidence
  - run ID: timestamp-independent unique identifier stored with an immutable run manifest
- Configuration loader: environment variables plus versioned HOCON or YAML files, with documented precedence. Nothing hardcoded for bucket names, endpoints, thresholds, model IDs, AWS account IDs, graph windows or bridge-algorithm parameters.
- Use the JSON library and test framework already pinned in project/Dependencies.scala. Place contract tests where the existing contractTest task will run them; read build.sbt to see how, and return BLOCKED-ON build-engineer if that needs a build change.
- Serialization and schema-version tests; frozen JSON wire examples in contract tests.
- Validation rejects: missing provenance, confidence outside [0,1] (and NaN), unsupported schema versions, malformed stable IDs, undirected pairs that are not in canonical order (and self-pairs), and time windows with start year greater than end year.
- Every record carries non-optional provenance (except Provenance itself and enums).
- Run `sbt fmt`, then `sbt check`, in Git Bash. Report sample serialized records, ID formulas, the pair canonicalization rule, configuration precedence, schema versions and unresolved dataset questions.

STEP 3: review and checks
1. Invoke code-reviewer (read-only) on datasets/ and modules/core. It must return APPROVE. If not, route the findings to the owning agent and record docs/agent-runs/phase-03/repair-01.md.
2. You spot-check, read-only, each dataset's license, snapshot and URL claims in the manifest against the cited official source, and report any mismatch.
3. Confirm with `git status -sb` that no large files, secrets or target/ output are present.

EVIDENCE (write as orchestrator at my direction)
- docs/agent-runs/phase-03/agent-report.md: both agents' reports verbatim, as two headed sections with a short provenance header.
- review-report.md: the reviewer's report verbatim.
- test-report.md: sbt check output summary, the manifest validation output and the spot-check result.
- human-gate.md: pre-fill everything except the decision and the checklist boxes; do not commit. Include "Reviewer: Kalvin Pham" and the date prepared; leave "Signed:" and the boxes empty for me. Add disclosures: any ownership exception, UNVERIFIED datasets, dry-run-only scripts, the Stop-hook 9-block cap, and unresolved dataset questions. Gate checklist (unticked):
  - every record has provenance
  - wire-format contract tests pass
  - dataset manifest validation passes
  - sample scripts do not silently fetch large files
  - pair-ordering and time-window tests pass
  - no dataset license, identifier or source is invented
- Finish with `git status -sb` and the exact list of files to stage by explicit path (never git add -A).
