# F-B clean rerun of the Spark pipeline (compact run record)

Filed by the orchestrator (Claude Code) on 2026-11-22 (local time; 2026-11-23 UTC). Every file in this folder except this README is a byte-identical copy of its source, checked with `cmp`. The full Parquet output is not filed; it stays in the git-ignored `modules/spark/target/real-run-fb/`.

## Files

| File | Source |
|---|---|
| `_RUN.json` | `modules/spark/target/real-run-fb/run-9e270fd8…b53d/_RUN.json` |
| `run-details.json` | same run directory |
| `load-manifests/{neptune,dynamodb,s3vectors,s3}.json` | same run directory, `load-manifests/` |
| `logs/real-run-fb-3.log` | `modules/spark/target/real-run-fb-3.log` (the successful attempt) |
| `logs/real-run-fb-3-task-output.txt` | the background shell output of the same attempt. It holds the `START` line, which was not teed into the log. |
| `logs/real-run-fb-1-failed.log` | `modules/spark/target/real-run-fb.log` (attempt 1, failed) |
| `logs/real-run-fb-2-failed.log` | `modules/spark/target/real-run-fb-2.log` (attempt 2, failed) |

## Run

- Run ID: `run:9e270fd8e60121e2b155b5dd97f8aa200ca0ed9d018aa35e0e298d132d49b53d`.
- Run by spark-engineer, one sbt process, from HEAD `a7fd0dabec3c23bbf22ce313550fc67c5341f383`, with tracked files clean before and after (`git status --porcelain --untracked-files=no` empty). The only untracked files were `modules/rag/src/**` and `docs/agent-runs/phase-08/**`, which are not in the Spark build.
- START 2026-11-23T01:35:43Z (`logs/real-run-fb-3-task-output.txt:1`), END 2026-11-23T01:43:17Z, `SBT_EXIT 0`, sbt `Total time: 427 s` (`logs/real-run-fb-3.log:218-220`).
- Command (Git Bash, from the repo root; `R=C:/Users/kalvi/scholarchain`, `H=$R/modules/hadoop/target/local-run-both`):

```
MSYS_NO_PATHCONV=1 MSYS2_ARG_CONV_EXCL='*' sbt 'set sparkAnalytics / Test / run / fork := true' 'set sparkAnalytics / Test / run / javaOptions ++= Seq("--add-opens=java.base/java.lang=ALL-UNNAMED","--add-opens=java.base/java.nio=ALL-UNNAMED","--add-opens=java.base/java.util=ALL-UNNAMED","--add-opens=java.base/sun.nio.ch=ALL-UNNAMED")' "sparkAnalytics/Test/runMain scholarchain.spark.Main --local --teams $H/run-3a69bd338d2d7d759c992a9a1843be9ae0b6cee9a901936405f1ae74e65bdb73/crossref-dblp-openalex-orcid-e66777f4 --ingest $H/run-38a63da66be02c579cee3cf5df9ff562555f7deb7d543bf4e5a737c4dc9f05d8/crossref-dblp-openalex-orcid-e66777f4 --er $R/modules/entity-resolution/target/er-run-combined-a --out $R/modules/spark/target/real-run-fb --config-file $R/modules/spark/config/spark-values.PROVISIONAL.json --code-version a7fd0dabec3c23bbf22ce313550fc67c5341f383 --checkpoint-dir $R/modules/spark/target/real-run-fb-ckpt"
```

The forked command line actually executed is at `logs/real-run-fb-3.log:14`.

## Code versions recorded in `_RUN.json`

| Field | Value | Clean? |
|---|---|---|
| `codeVersion` (this Spark run) | `a7fd0dabec3c23bbf22ce313550fc67c5341f383` | clean |
| `er.codeVersion` | `8f0704e76453d3777f874d194ddbd9cba1a3412e` | clean |
| `hadoop.codeVersion`, `hadoop.ingest.codeVersion`, `hadoop.teams.codeVersion` | `203525176368-dirty` | **dirty** |

The Hadoop values come from the existing Hadoop output, which was produced from a dirty tree in an earlier phase. This rerun cannot change them. A fully clean lineage needs a Hadoop rerun from a clean commit (owner: hadoop-engineer, after human approval). Whether the Phase 7 load guard refuses a run whose upstream version is dirty was not checked here.

## Comparison with run 3

Source: spark-engineer's report (comparison done read-only with a node script). The orchestrator re-checked the code versions, the manifest format names, the run ID, the exit status and the timestamps above. The numbers below were not re-derived by the orchestrator; they can be checked against `_RUN.json` and `run-details.json` here and the run 3 record at `modules/spark/target/real-run-3/run-26de72d1…/` (git-ignored, not filed).

- **Equal:**
  - Row counts for all 23 tables, along with their partition and file counts.
  - All 176 `_RUN.json` counters, including every window counter.
  - Every violation, invariant-failure and reject counter, which is 0 in both runs.
  - The convergence block in `run-details.json`.
  - All job, graph, bridge and execution parameters.
  - `datasetId` and `datasetVersion`.
- **Different, with the reason:**
  - **Run ID and output root:** a new run with a new `--out`.
  - **`codeVersion`:** now the clean HEAD; run 3 was `be035fa-dirty`.
  - **Load-manifest format:** run 3 used `scholarchain-spark-load-v1`. This run uses `scholarchain-load-manifest` with `formatVersion` 1, a uniform `tables[]`, a `provenance` block, `runRecordPath`, a `file:/` URI `outputRoot`, and fingerprint objects with the algorithm `spark-murmur3-row-hash-sum-v1`. The cause is the pre-Phase-7 core load-manifest contract.
  - **Fingerprints:** 21 of 23 differ. The two empty tables, `nodes_topic` and `rejects`, are equal at 0. Row counts and counters are identical, so the content changed, not the volume. That is consistent with the core graph-ID change and the F-C to F-I and N1 to N5 fixes. The change was not attributed fix by fix, because no column-level Parquet diff was run.
  - **New provenance parameters:** `config.file`, `config.file.sha256` (`c5313f1e…48da`), `hadoop.ingest.codeVersion` and `hadoop.teams.codeVersion`.
- **NOT COMPARED:**
  - Row-by-row Parquet content.
  - Whether the two fingerprint algorithms are equivalent, because run 3 records no algorithm name.

## Earlier failed attempts (no output produced)

1. 2026-11-23T01:16:42Z: the sbt launcher JVM could not reserve memory because the Windows page file was exhausted (`logs/real-run-fb-1-failed.log`). Git Bash path conversion had also rewritten the arguments.
2. 2026-11-23T01:26:03Z: the path conversion was fixed, but the run failed with `NoSuchFileException` on the relative `--config-file` (`logs/real-run-fb-2-failed.log:16`). The orchestrator's brief had given a relative path.
