# Phase 4 prompt

Saved before the run. The text below is the exact message the human sent for Phase 4, with only the paste wrapper tags removed.

---

Phase 4: raw ingestion and Hadoop MapReduce for ScholarChain.

You are the orchestrator in a fresh session. Route all work through the named subagents, one at a time. Subagents never call each other. Do not commit or push (the human commits). Do not weaken or edit any hook, and never write .claude/.last-test-run.

CONTEXT
- Windows; hooks run in Git Bash. Java 17, sbt 1.13.1 (pinned), Scala 3.3.9. Docker, uv and the AWS CLI are NOT installed. Do not install anything or download binaries. C: disk space is tight: no full corpora, and keep every local run small.
- Phase 3 is committed: contracts, ID functions, config loader and frozen wire examples are in modules/core; dataset manifest, schemas, samples and scripts are in datasets/. Existing Phase 3 wire formats and frozen examples must not change; additions must be additive, with their own schema version and frozen examples.
- The Stop hook blocks ending the session while source files are modified until a real `sbt check` has succeeded in Git Bash. Dataset scripts and YAML do not trigger it, so show their validation output yourself. Run `sbt fmt` before `sbt check`.
- STATUS values: COMPLETE | BLOCKED-ON | FAILED. BLOCKED-ON names the owning agent and attaches evidence.
- Ownership: hadoop-engineer owns modules/hadoop/**; dataset-engineer owns datasets/**; domain-engineer owns modules/core/**; build-engineer owns build.sbt, project/**, .gitignore; test-engineer owns tests/**. Nobody edits .claude/. The EMR smoke-run script belongs to the infrastructure workflow later: write no EMR, AWS or deployment code, and hard-code no s3:// paths (use the Hadoop FileSystem abstraction with paths from configuration).
- Pass the NO-INVENTION rule to dataset-engineer: every license, snapshot, URL, size and identifier must cite an official source and retrieval date, or be UNKNOWN/UNVERIFIED.

STEP 1: dataset-engineer (fix the samples so later phases can link records)
1. Replace the unusable DBLP head-only sample with a small, real, linked sample. Choose a bounded DBLP subset that contains journal articles and conference papers and many DOIs. Then fetch the matching OpenAlex and Crossref records for those DOIs (about 100 to 200 works, within the existing size caps, polite-use rules and rate limits stated by each source). Use only methods that stay bounded and legal; verify each source's usage rules from official pages and cite them. Keep scripts idempotent, dry-run by default, with an explicit flag for network use. Run one real bounded fetch for the DBLP path that has so far only been dry-run.
2. ORCID: ORCID's Public Data File is published under CC0 (confirm on ORCID's official public-data-file-use-policy page, cite it, and note ORCID's attribution and privacy community norms). Update the manifest and orcid schema notes to use the Public Data File instead of the API as the ORCID source. If a bounded sample is feasible without downloading a full archive, add one and commit it; otherwise keep ORCID's sample as UNVERIFIED or clearly labelled synthetic and report it. Do not create accounts or tokens.
3. Update the manifest, run the manifest validator and show the output. Report overlap statistics (works that appear in more than one sample).

STEP 2: hadoop-engineer, first part: inventory
Before writing job code, read modules/core, project/Dependencies.scala, build.sbt and the datasets/ schemas. Return ONE BLOCKED-ON listing everything you need from other owners, so I can route it once, instead of discovering needs one at a time. Expect at least:
- domain-engineer: types for MatchCandidate (match features) and a versioned reject record (the spec requires both, and Phase 3 defined neither), plus any config keys (oversize block size, oversize team size, blocking parameters, reject schema version). For each key propose a value and a reason; I approve values in the gate.
- build-engineer: Test-scope Hadoop dependencies needed for local MapReduce tests, at the same Hadoop version as the ledger.
- Windows risk: Hadoop's local job runner on Windows may need native pieces (winutils or hadoop.dll). Do not download binaries. Investigate with the local runner and the raw local filesystem; if it cannot run without native binaries, report the exact error and the options (for example a pure-Java configuration, or skipping specific tests on Windows with a disclosure). Choose compression codecs that work without native Hadoop libraries.
I then route domain-engineer and build-engineer (one run each), have them run sbt fmt and sbt check, and resume hadoop-engineer.

STEP 3: hadoop-engineer, second part: implementation
Implement the ScholarChain Hadoop MapReduce pipeline in modules/hadoop. These jobs and behaviours are required; you may combine them into as few real MapReduce jobs as keeps the key-value contracts clean, but state the job graph and any cut explicitly. At least two real Hadoop Job API jobs must run (LocalJobRunner or a mini cluster), not Scala collection code.
1. DBLP extraction: read whole DBLP records without splitting a record across mappers (custom input format or equivalent). Handle DBLP's DTD-defined character entities against the committed sample without network access. Support the record types present in the sample. Extract key, title, ordered authors, year, venue fields, ee links, URLs and type. Emit valid WorkRecord and AuthorMention.
2. External normalizers: one per selected dataset (OpenAlex, Crossref, ORCID). Map into the shared contracts, keep source IDs, author identifiers, affiliations, topic identifiers, abstracts and work identifiers when present. Write malformed and unsupported records to versioned reject outputs.
3. Exact identifier extraction: normalize DOI, arXiv, ORCID, OpenAlex, Semantic Scholar and other selected identifiers; emit exact-identifier keys and duplicate and conflict counters.
4. Blocking: bounded candidate blocks from normalized names, initials, coauthor context, title, year, venue, affiliation and source. Cap pathological blocks so no reducer is overwhelmed, using the configured limit, and count oversize blocks.
5. Candidate features: join within blocks, compute deterministic match features, emit MatchCandidate records.
6. Publication teams: one PublicationTeam per retained work with ordered author mentions; author-paper records keyed by author mention and work ID; candidate unordered coauthor pairs for every paper with two or more authors (n*(n-1)/2 before consolidation), canonical pair ordering from core, work ID, year, author position and provenance on every pair record. Count and report oversize author teams.
7. Graph export preparation: partitioned work, author-mention, team, pair-candidate, topic, institution and other enrichment outputs for Spark, as newline-delimited JSON in the core wire format, gzip-compressed, unless you justify another format.
Operational requirements: Hadoop counters for input, accepted, rejected, duplicate, conflict, oversize block, oversize author team, emitted pair, missing key and schema failure; an explicit documented partitioner; output paths containing run ID and dataset snapshot (use the core run ID function); no mutable shared state across tasks; compressed intermediates; deterministic outputs for deterministic inputs (no reliance on iteration order). Local pipeline output goes under a git-ignored path such as modules/hadoop/target, never into tracked directories. Unit tests for parsers, pair generation, normalization and key functions (pair generation must pass hand-checkable papers with 1, 2, 3 and larger author lists), and local integration tests for representative jobs. Run `sbt fmt`, then `sbt check`, in Git Bash, and run the local bounded pipeline on the committed samples. Show the output.
Report: job graph, mapper and reducer key-value contracts, partition counts, counters, rejected records, output paths, maximum observed team size, largest pair expansion and largest blocking group. These numbers come from small samples; do not extrapolate them to the full corpus.

STEP 4: test-engineer (adversarial cases, in tests/**)
Add a small, targeted adversarial set for the Hadoop jobs: adversarial XML, Unicode, missing fields, duplicate IDs, common-name blocks and a giant author team, with a few cases each. First check whether the build runs tests/** (read build.sbt and the existing tests directory). If it does not, return BLOCKED-ON build-engineer for the minimal wiring, then resume. Run `sbt check`.

STEP 5: review and checks
1. Invoke code-reviewer (read-only) on modules/hadoop, the modules/core additions, the new datasets/ files and the tests. It must return APPROVE. Route findings to the owning agent and record docs/agent-runs/phase-04/repair-01.md (and repair-02.md if needed).
2. You spot-check, read-only, every new license, URL or usage-rule claim against its cited official source and report mismatches.
3. Repeat-run check: run the local pipeline twice with the same inputs and show the sorted logical outputs are equivalent. Confirm sample output records carry provenance.
4. `git status -sb`: no large files, secrets, target/ output or local run output are present.

EVIDENCE (write at my direction)
- docs/agent-runs/phase-04/agent-report.md: each agent's report verbatim, as headed sections, with a short provenance header.
- review-report.md: the reviewer's report verbatim. test-report.md: sbt check summary, validator output, repeat-run comparison and spot-check results.
- human-gate.md: pre-fill everything except the decision and checklist boxes, in the first person as me, and do not commit. Put the line "Drafted with Claude Code; reviewed by me before signing." directly above the Signed line, and leave Signed and the boxes empty for me to complete. Include disclosures: ownership exceptions, any cuts or merged jobs, UNVERIFIED datasets, Windows limitations, the Stop-hook 9-block cap, and the config values I must approve (with proposals and reasons). Gate checklist (unticked):
  - at least two real MapReduce jobs execute through the Hadoop Job API
  - the DBLP parser handles record boundaries correctly
  - pair generation passes hand-checkable papers with 1, 2, 3 and larger author lists
  - counters and reject outputs are visible
  - repeated runs with the same input produce equivalent logical output
  - sample results contain provenance
  - adversarial XML, Unicode, missing-field, duplicate-ID, common-name and giant-team cases pass
  - code review returned APPROVE
- Finish with `git status -sb` and the exact list of files to stage by explicit path (never git add -A).
