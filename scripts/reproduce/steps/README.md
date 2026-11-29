# Steps files for `scripts/reproduce/run-bounded-pipeline.sh`

Contract: `scripts/reproduce/run-bounded-pipeline.sh:34-43` (same as the state machine's
ValidateInput, `infra/terraform/modules/pipeline/main.tf:47-53`).

## `bounded-emr-steps.json` (DRAFT, NOT RUNNABLE)

It has the right shape: it passes the script's step-shape check. It still holds 14
`{{UNVERIFIED_...}}` placeholders, and `run-bounded-pipeline.sh` refuses those
("unknown placeholders left in steps") before any cluster is created; after read-only
terraform/sts/ecs describe calls (`terraform output`, `aws sts get-caller-identity` and
`aws ecs describe-task-definition` run before the placeholder check). That refusal is deliberate. Replace a placeholder only after its owner has closed the blocker below.

### Blockers (verified in the code at HEAD 98aa697)

| # | Blocker | Evidence | Owner |
|---|---|---|---|
| B1 | The Spark job jar has no `Main-Class`. The state machine runs `spark-submit --deploy-mode cluster <jar>` with no `--class` (`modules/pipeline/main.tf:262`), so the spark step fails. | `build.sbt:74-79` sets no `mainClass` for `sparkAnalytics`, and the module has two mains (`Main.scala:80`, `Describe.scala:25`), so sbt picks neither. The built `modules/spark/target/scala-3.3.9/scholarchain-spark-job.jar` (2026-11-27) has a manifest with no `Main-Class` line. The hadoop jar has `Main-Class: scholarchain.hadoop.LocalPipeline`. | build-engineer |
| B2 | There is no cluster-mode Hadoop driver. The only `main` is `LocalPipeline`, which forces `mapreduce.framework.name=local` and `fs.defaultFS=file:///` (`modules/hadoop/src/main/scala/LocalFs.scala:56-63`). It also reads `--manifest` and `--config` with `scala.io.Source.fromFile`, so they must be local files on the primary node (`Pipeline.scala:234-240`). Those files do not exist there. | `Pipeline.scala:205-260` | hadoop-engineer |
| B3 | There is no entity-resolution job jar or cluster driver. `entityResolution` has no assembly (`build.sbt:69-71`), and `LocalEr.main` reads its inputs through `java.nio.file.Paths`, which only works on a local file system (`modules/entity-resolution/src/main/scala/Run.scala:199-215`). `scholarchain-er-job` is a placeholder name. | | entity-resolution-engineer, build-engineer |
| B4 | Hadoop output paths are unknown before the run. Each of the five Hadoop jobs writes `<output-root>/run-<64 hex>/<snapshot-slug>/<kind>/` with its own run ID (`Pipeline.scala:36-44`). A static steps file therefore cannot name the `--teams`, `--ingest` or ER input directories. | | hadoop-engineer (a stable output layout or a driver that chains the jobs) |
| B5 | Raw inputs in S3 are UNVERIFIED. The layout is `raw/<datasetId>/<datasetVersion>/<path>` (`ObjectStore.scala:155-157`). Nothing in this repository is known to upload the dblp, openalex or crossref samples there. The recorded dataset versions are free text that the key-segment rule `[A-Za-z0-9._=-]` refuses. | | dataset-engineer |
| B6 | The EMR EC2 role has no `s3:DeleteObject` (`infra/terraform/modules/identity/pipeline_roles.tf:101-150`). Whether the Hadoop `FileOutputCommitter` and the Spark committer on EMRFS need it (`_temporary` cleanup) is UNVERIFIED. If a run fails on it, the fix is an IAM change and needs human approval. | | infra-engineer (Terraform), human |

### Arguments

The jar names `scholarchain-hadoop-job` and `scholarchain-spark-job` are the `assemblyJarName`
stems (`build.sbt:66, 78`). Publish them with
`scripts/deploy/deploy.sh dev publish-jobs --jar scholarchain-hadoop-job=<path> --jar scholarchain-spark-job=<path>`.

| Step | Argument | Status |
|---|---|---|
| hadoop | `--manifest`, `--config`, `--output-root`, `--work-dir`, `--code-version`, `--nonce`, `--dblp`, `--openalex`, `--crossref` | Names VERIFIED (`Pipeline.scala:206-210, 234-262`). The values of `--manifest`, `--config`, `--nonce` and the inputs are UNVERIFIED (B2, B5). The `--work-dir /mnt/tmp/...` value is INFERRED: a local scratch directory on the primary node. |
| entity-resolution | `--candidates --works --mentions --exact-groups --author-paper --values --samples --out --code-version` | Names VERIFIED (`Run.scala:199-215`). All directory values are UNVERIFIED (B3, B4). `kind: spark` is UNVERIFIED, because LocalEr is a plain JVM main. |
| spark-graph | `--teams --ingest --er --out --checkpoint-dir --code-version` | Names VERIFIED (`modules/spark/src/main/scala/Main.scala:7-23, 80-136`), with cluster mode when `--local` is absent. `--out s3://<data>/graph/runs` makes Spark write `graph/runs/run-<hex>/`, which is the layout LoaderMain `--graph-run` reads (`ObjectStore.scala:166-170`). `--config-file` is omitted on purpose: the driver runs on a core node and reads the file locally (`Main.scala:55-78`), so the shipped defaults plus `SCHOLARCHAIN_*` env apply. Unlike the local fixture, this run does not use `spark-values.PROVISIONAL.json`. The `hdfs:///` checkpoint value is INFERRED. |

The prefixes `raw/`, `curated/` and `graph/` are the `data_prefixes` defaults
(`infra/terraform/variables.tf:178-186`). `environments/dev.tfvars` does not override them.
