# Phase 4: repair 01

The first repair round came from the independent adversarial suite (test-engineer, Step 4), before the code review. test-engineer found 8 defects in `modules/hadoop`; each was kept out of `sbt check` as a `pendingUntilFixed` test. The defects went to their owner, hadoop-engineer, which fixed all 8 in `modules/hadoop/**` only and added regression tests in `modules/hadoop/src/test/scala/RepairSpec.scala`. test-engineer then converted the pending tests to normal tests (see the end of this file). This file is a summary of the agents' reports, not a verbatim copy; the full reports are in `agent-report.md`.

Note added after repair 02 (`repair-02.md`), which supersedes some lines below: the "splittable XML" known limit, and the statements that two findings were left open as pending tests, are out of date. Repair 02 made all XML input formats non-splittable and test-engineer converted that pending test; only the attribute-CDATA finding is still a pending test. The attribute-CDATA finding is disclosed in `human-gate.md` (disclosure 25), which an earlier version of this file said before it was true. The test counts below (`hadoop` 53, `tests` 77 with 2 pending) are the state after repair 01; the final state is hadoop 65 and `tests` 89 with 1 pending.

## Findings and outcomes

| # | Defect found by test-engineer | Fix (hadoop-engineer) | Regression test |
|---|---|---|---|
| 1 | A CDATA section holding a record boundary (`</article>`) could inject a fabricated record (`evil/injected` was accepted as a work) | `XmlRecordReader` now treats comments, CDATA sections and processing instructions as opaque while scanning, inside and between records (`skipMarkup`) | "1: a CDATA section holding a record boundary does not inject a record" |
| 2 | Element-looking text inside CDATA or a comment (for example `<b>`) was read as a new unsupported record start | Same fix as 1; a CDATA or comment left open at end of file is a loud `malformed_input` reject | "2: element-looking text in CDATA, comments and processing instructions starts no record" |
| 3 | The named-entity rewrite was not CDATA-aware (`&eacute;` inside CDATA became `&#233;`) | `DblpEntities.resolve` rewrites only outside CDATA | "3: named entities inside CDATA stay literal, outside they are resolved" |
| 4 | Invalid UTF-8 bytes were silently replaced by U+FFFD | New strict decoder (`Strict`, REPORT on malformed input); a bad record is a `malformed_input` reject with a clear detail; used by the XML reader and both JSON readers | "4: invalid UTF-8 bytes in a DBLP record are a malformed_input reject, not U+FFFD" and related |
| 5 | A UTF-8 BOM at the start of a JSON file made the whole file a reject | `Strict.stripBom` on the envelope file and on the first NDJSON line | "5: a UTF-8 BOM at the start of a JSON file (envelope and NDJSON) is skipped" |
| 6 | The Crossref date used the default locale (Thai digits under th-TH-u-nu-thai) | `String.format(Locale.ROOT, ...)`; every other locale-sensitive call in `modules/hadoop/src/main` checked | "6: dates and every normalized value are independent of the default locale" |
| 7 | DBLP `ee` links of the form `http://dx.doi.org/...` were not recognised as DOIs, so the exact-id link was lost | DBLP normalizer now uses core's `Ids.normalizeDoi` (the private `isDoiUrl` was removed, so no DOI rule is duplicated) | "7: every DOI URL form in a DBLP ee link yields the DOI" |
| 8 | A conflicting key could survive as a mixture of two source copies (work from one file, mention from another) | Job 1 now sends every record of a work under one key tagged with its source copy; the whole copy with the smallest signature wins (ties: smallest JSON, independent of input order); loser records become `duplicate` or `duplicate_conflict` rejects. Job graph unchanged (five jobs) | `RepairConflictSpec` (3 unit tests plus a real-job test in both file orders) |

## Design question answered

An author listed twice on one paper yields two `CoauthorPairRecord`s for one unordered researcher pair (positions (0,2) and (1,2)). hadoop-engineer kept this as "candidates before consolidation", documented it in the `TeamBuilder` scaladoc, and noted that the Spark consolidation (a later phase) must deduplicate by (a, b, workId).

## Verification after the hadoop repair

- `sbt fmt` and `sbt hadoop/test`: 53 tests passed, 0 failed (39 earlier plus 14 new), run by hadoop-engineer.
- `sbt tests/test` (read-only for hadoop-engineer): all 8 `FINDING hadoop-engineer` tests flipped to "unexpectedly passed", the expected signal that each fix works. Two ordinary `AdversarialXmlSpec` tests that asserted the old comment behaviour failed too, and were given to test-engineer.
- Pipeline repeat-run check after the fixes (`modules/hadoop/target/local-run4`, two runs, same root, fresh nonces): all 15 kinds equal after sorting. No counts changed against the previous run (duplicate 2028, conflict 0, emitted_pair 5355, emitted_candidate 22072, merged_candidate 14293; works with a DOI 456). The samples contain no conflicting keys, CDATA or BOM, so the fixes do not change the sample output. The sorted-output hashes are different from the first run (for example `work` was `4537e4a8206b30b1` and is now `c70be4dee35b1e6f`). The line counts are unchanged and the hashes within each pair of repeat runs are equal. I first guessed the `codeVersion` `-dirty` suffix; that guess was wrong. The code reviewer pointed at the output root, and hadoop-engineer then confirmed it in repair 02 (see `repair-02.md`): record provenance `outputLocation` embeds the absolute `--output-root`, and the two runs used different roots (`local-run3` and `local-run4`). With `outputLocation` removed, the records are equal.

## Known limit left open

On a splittable uncompressed XML file, a split that starts in the middle of a file cannot know whether it begins inside a CDATA section or comment of the previous split's record; whole-file reads (gzip, or one split) are exact. This is documented, not fixed. The real DBLP dump is one gzip stream, so it is not affected.

## test-engineer part (after the hadoop repair)

test-engineer converted the 8 `pendingUntilFixed` findings into normal passing tests with strong assertions (for example: the CDATA record keeps the literal text as its title and `evil/injected` is not a work; a conflicting key survives as one source copy in both input file orders, with 6 `duplicate_conflict` rejects and exact `conflict` and `duplicate` counters; `http://dx.doi.org/` and other DOI URL forms give the DOI and its exact-id key; dates are `2020-03-07` under th-TH-u-nu-thai, tr-TR and ROOT; invalid UTF-8 is a `malformed_input` reject and U+FFFD appears only in reject excerpts; a UTF-8 BOM is skipped for JSON envelope and NDJSON). It also rewrote the two stale `AdversarialXmlSpec` tests (a closing tag inside a comment is now ignored and the record is accepted; the accepted-key set and counters were recomputed independently) and added a test for a comment or CDATA left open at end of file (loud `malformed_input`, "unterminated record at end of file").

It added small probing cases beyond the repair's own tests: `]]>` followed by markup, a processing instruction containing `</article>`, a comment containing `<![CDATA[`, a BOM followed by an empty file, invalid UTF-8 inside one NDJSON line (only that line rejected), and an ISO-8859-1 file with every byte 0x80 to 0xFF. All pass.

One mangled character literal in `AdversarialUnicodeSpec.scala:226` (an editing slip that broke compilation) was found by the orchestrator's check and fixed by test-engineer.

## New findings from the probing cases (open, not fixed)

Both are kept as deliberate `pendingUntilFixed` tests, owner hadoop-engineer, low severity, and are disclosed in `human-gate.md`:

1. A `<![CDATA[` inside an XML attribute value (`note="<![CDATA["`) makes the reader treat the rest of the file as one unterminated record: one loud reject and 0 works, so the valid record after it is lost. The XML is not well-formed, so the bad record should be rejected, but not its valid successor. Repro in `AdversarialXmlSpec`.
2. The documented split limit is real: on an uncompressed file read in small splits, a split that starts inside a CDATA section can accept a fabricated record (`evil/split`). Whole-file reads are exact. DBLP data has no CDATA and the real dump is one gzip stream, which is not split. A fix would make such files non-splittable or require a clean boundary before a split's first record.

## Final state of the repair

Bare `sbt check`, exit 0: core 280, hadoop 53, `tests` 77 run with 75 passed and 2 pending (the two findings above). Details in `test-report.md`.
