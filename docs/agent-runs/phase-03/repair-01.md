# Phase 3: repair 01

The first code-reviewer report returned REQUEST-CHANGES (no blocking defects; one MAJOR, the rest MINOR or NIT). The findings were routed to their owners one at a time: dataset-engineer first, then domain-engineer. A second review followed (see `review-report.md`). This file is a summary of the repair reports, not a verbatim copy.

## Findings and outcomes

| # | Severity | Finding | Owner | Outcome |
|---|---|---|---|---|
| 1 | MAJOR | `datasets/schemas/orcid.md` lines 3 and 14 said the ORCID sample was VERIFIED and committed; the manifest says UNVERIFIED and nothing is committed | dataset-engineer | FIXED. Both lines reworded: status UNVERIFIED, no ORCID sample committed, one fictitious-account record held locally and not committed. Other schema notes and READMEs checked for the same contradiction; none found. |
| 2 | MINOR | DBLP sample is 400907 bytes but the recorded `byte_cap` is 400000 (the cap applies to the pre-normalization stream) | dataset-engineer | FIXED by documentation and a guard, not by regenerating the sample. Manifest, `.meta` and `samples/README.md` now state the cap is pre-normalization, the final size is 400907 bytes and the budget is 500000. `sample-dblp.sh` now fails a future fetch if the final file exceeds 500000. Committed sample unchanged (sha256 213b07513de376162a566b767abd551a507f605b082c1ce63e3f3f57da3ebdd0). |
| 3 | MINOR | `sample-dblp.sh` download had no hard stream cap | dataset-engineer | FIXED. Download is piped through `head -c` (range bytes + 1) and fails if over the limit or empty; `--max-time` kept; curl exit 23 is tolerated (head closing the pipe) and then caught by the size check. NOT exercised by a real fetch: only `bash -n` and dry runs were run. |
| 4 | MINOR | `Wire` scaladoc described Options as `[]`/`[value]`; frozen format is `null`/bare value | domain-engineer | FIXED (doc only, checked against `mention.json` and `work.json`). |
| 5 | MINOR | `ConfigContractSpec` called `ConfigLoader.fromSystem()` and read the real environment | domain-engineer | FIXED. Now drives `ConfigLoader.resolve` with injected inputs. |
| 6 | MINOR | No test that IDs are independent of the JVM default locale | domain-engineer | FIXED. New test sets a hostile `tr-TR` default locale (in try/finally, restored) and re-asserts the frozen IDs. Charset is covered by comment only: `file.encoding` cannot change at runtime. Safe only because suites run sequentially in the forked JVM (`Test / fork := true`, no forked parallelism); it would need a lock if parallelism is enabled later. |
| 7 | MINOR | `MissingProvenance` detection depends on uPickle's error message text | domain-engineer | NOT CHANGED, accepted. The 20 per-record "rejects missing provenance" tests would catch an upgrade that breaks it. Disclosed in `human-gate.md`. |
| 8 | NIT | Real-person name and an ORCID iD appear in about 14 frozen fixtures | domain-engineer | NOT CHANGED. Changing frozen fixtures is a breaking-contract change. The data is CC0 and already in the committed DBLP sample. Left for the human; disclosed in `human-gate.md`. |
| 9 | NIT | `Fixtures.scala` claimed all values are real | domain-engineer | FIXED (identifiers real, pairings and titles synthetic). |
| 10 | NIT | Coverage gaps and trimming inconsistencies | domain-engineer | PARTLY FIXED. Added wire tests for a self-pair `CoauthorPairCandidate` and a non-canonical undirected `GraphEdge`; override values are now trimmed like env values; a blank int/double key gives one error. NOT done: file-layer values are still not trimmed; `Venue.issns` and `Institution.rorId` are still not format-validated. |

## Verification after the repairs

- `bash datasets/scripts/validate-manifest.sh`: PASS (0 errors), run by dataset-engineer.
- All four `sample-*.sh` scripts in dry-run mode: exit 0.
- Frozen contract: sha256 of all 21 files under `modules/core/src/test/resources/frozen/` identical before and after (domain-engineer).
- `sbt fmt` then `sbt check` run again from the repository root after the repairs: exit 0, 185 tests passed, 0 failed (3 more than before: the locale test and two wire tests).

## Behaviour change to note

Override values passed to `ConfigLoader.resolve` are now stored trimmed. No existing test or contract covered the old behaviour; other modules that pass overrides will see trimmed values.
