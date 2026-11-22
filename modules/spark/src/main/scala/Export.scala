package scholarchain.spark

import java.nio.charset.StandardCharsets.UTF_8
import org.apache.hadoop.fs.Path
import org.apache.spark.sql.{DataFrame, SaveMode, SparkSession}
import org.apache.spark.sql.functions.*

/** What was written for one table. `fingerprint` is the sum of the Murmur3 row hashes of the data
  * read back from the files (order independent), so two runs can be compared without comparing file
  * bytes.
  */
final case class TableInfo(
    name: String,
    path: String,
    rows: Long,
    partitionColumns: List[String],
    partitions: Long,
    files: Long,
    fingerprint: Long,
    columns: List[String]
)

/** Partitioned Parquet export. Tables are never overwritten: `SaveMode.ErrorIfExists`, so a rerun
  * into an existing directory fails instead of destroying data.
  *
  * Layouts:
  *   - window tables: `partitionBy(window)`, one directory per window (`window=2020-2021`);
  *   - canonical tables: `partitionBy(bucket)` with `bucket = crc32(key) mod buckets`, so a loader
  *     can read a bucket at a time and the layout does not depend on the number of input files.
  * Rows are sorted by the key inside each partition so that file content is stable for a stable
  * input and partition count.
  */
object Export:
  val WindowColumn = "window"
  val BucketColumn = "bucket"

  def writeText(spark: SparkSession, path: String, text: String): Unit =
    val p   = new Path(path)
    val fs  = p.getFileSystem(spark.sparkContext.hadoopConfiguration)
    val out = fs.create(p, false)
    try out.write(text.getBytes(UTF_8))
    finally out.close()

  private def finish(
      spark: SparkSession,
      name: String,
      path: String,
      parts: List[String],
      cols: List[String],
      schema: org.apache.spark.sql.types.StructType
  ): TableInfo =
    // explicit schema: an empty table writes no data file, and the schema cannot be inferred then
    val back = spark.read.schema(schema).parquet(path)
    val agg  = back
      .select(
        hash(back.columns.map(c => col(s"`$c`"))*).as("h"),
        input_file_name().as("f"),
        parts.headOption.map(p => col(s"`$p`")).getOrElse(lit(0)).as("p")
      )
      .agg(
        count(lit(1)).as("rows"),
        coalesce(sum(col("h").cast("long")), lit(0L)).as("fp"),
        countDistinct(col("f")).as("files"),
        countDistinct(col("p")).as("parts")
      )
      .head()
    TableInfo(
      name,
      path,
      agg.getLong(0),
      parts,
      agg.getLong(3),
      agg.getLong(2),
      agg.getLong(1),
      cols
    )

  /** Window table: needs a `window` column. */
  def windowTable(
      spark: SparkSession,
      df: DataFrame,
      root: String,
      name: String,
      sortBy: List[String],
      partitions: Int
  ): TableInfo =
    val path = s"$root/$name"
    // range partition on (window, first sort key): a hash on the window alone would put a whole
    // window into one task
    df.repartitionByRange(partitions, col(WindowColumn), col(sortBy.head))
      .sortWithinPartitions(WindowColumn, sortBy*)
      .write
      .mode(SaveMode.ErrorIfExists)
      .partitionBy(WindowColumn)
      .parquet(path)
    finish(spark, name, path, List(WindowColumn), df.columns.toList, df.schema)

  /** Canonical table: adds a `bucket` column from `key`. */
  def bucketTable(
      spark: SparkSession,
      df: DataFrame,
      root: String,
      name: String,
      key: String,
      buckets: Int,
      partitions: Int
  ): TableInfo =
    val path = s"$root/$name"
    val b    = df.withColumn(
      BucketColumn,
      pmod(crc32(col(key).cast("binary")), lit(buckets.toLong)).cast("int")
    )
    b.repartition(partitions, col(BucketColumn))
      .sortWithinPartitions(BucketColumn, key)
      .write
      .mode(SaveMode.ErrorIfExists)
      .partitionBy(BucketColumn)
      .parquet(path)
    finish(spark, name, path, List(BucketColumn), df.columns.toList, b.schema)

/** Load manifests: plain JSON files that tell a storage loader which Parquet table feeds which
  * store and which column is which key. This module never talks to Neptune, DynamoDB, S3 Vectors or
  * S3 (module boundary: `storage` loads files). Format name `scholarchain-spark-load-v1` is defined
  * by this module; there is no core contract for it yet (open item for domain-engineer and
  * storage-engineer).
  */
object LoadManifests:
  import ujson.*

  private def table(t: TableInfo): Obj =
    Obj(
      "table"            -> t.name,
      "path"             -> t.path,
      "format"           -> "parquet",
      "partitionColumns" -> Arr.from(t.partitionColumns.map(Str(_))),
      "rows"             -> ujson.Num(t.rows.toDouble),
      "fingerprint"      -> t.fingerprint.toString,
      "columns"          -> Arr.from(t.columns.map(Str(_)))
    )

  private def head(target: String, runId: String, output: String): Obj =
    Obj(
      "manifestFormat" -> "scholarchain-spark-load-v1",
      "target"         -> target,
      "runId"          -> runId,
      "outputRoot"     -> output
    )

  def build(runId: String, output: String, tables: List[TableInfo]): Map[String, String] =
    val by                                             = tables.map(t => t.name -> t).toMap
    def ref(n: String, extra: (String, Value)*): Value =
      val o = table(by(n))
      extra.foreach((k, v) => o(k) = v)
      o

    val neptune = head("neptune", runId, output)
    neptune("vertices") = Arr(
      ref("nodes_researcher", "label"  -> "Researcher", "idColumn"  -> "researcherId"),
      ref("nodes_work", "label"        -> "Work", "idColumn"        -> "workId"),
      ref("nodes_venue", "label"       -> "Venue", "idColumn"       -> "venueId"),
      ref("nodes_institution", "label" -> "Institution", "idColumn" -> "institutionId"),
      ref("nodes_topic", "label"       -> "Topic", "idColumn"       -> "topicId")
    )
    neptune("edges") = Arr(
      ref(
        "edges_authored",
        "label"      -> "AUTHORED",
        "fromColumn" -> "researcherId",
        "toColumn"   -> "workId",
        "directed"   -> ujson.Bool(true)
      ),
      ref(
        "edges_published_in",
        "label"      -> "PUBLISHED_IN",
        "fromColumn" -> "workId",
        "toColumn"   -> "venueId",
        "directed"   -> ujson.Bool(true)
      ),
      ref(
        "edges_affiliated",
        "label"      -> "AFFILIATED_WITH",
        "fromColumn" -> "researcherId",
        "toColumn"   -> "institutionId",
        "directed"   -> ujson.Bool(true)
      ),
      ref(
        "edges_coauthored",
        "label"        -> "COAUTHORED_WITH",
        "idColumn"     -> "edgeId",
        "fromColumn"   -> "a",
        "toColumn"     -> "b",
        "directed"     -> ujson.Bool(false),
        "windowColumn" -> "window"
      )
    )
    neptune("vertexProperties") = Arr(
      ref(
        "researcher_metrics",
        "label"        -> "Researcher",
        "idColumn"     -> "researcherId",
        "windowColumn" -> "window"
      ),
      ref(
        "communities",
        "label"        -> "Researcher",
        "idColumn"     -> "researcherId",
        "windowColumn" -> "window"
      ),
      ref(
        "components",
        "label"        -> "Researcher",
        "idColumn"     -> "researcherId",
        "windowColumn" -> "window"
      )
    )

    val dynamo = head("dynamodb", runId, output)
    dynamo("items") = Arr(
      ref(
        "researcher_metrics",
        "tableSuffix"  -> "researcher_metrics",
        "partitionKey" -> "researcherId",
        "sortKey"      -> "window"
      ),
      ref("summaries", "tableSuffix" -> "summaries", "partitionKey" -> "summaryId"),
      ref(
        "community_stats",
        "tableSuffix"  -> "community_stats",
        "partitionKey" -> "communityId",
        "sortKey"      -> "window"
      ),
      ref(
        "path_evidence",
        "tableSuffix"  -> "path_evidence",
        "partitionKey" -> "pathId",
        "sortKey"      -> "window"
      ),
      ref("nodes_researcher", "tableSuffix" -> "researchers", "partitionKey" -> "researcherId")
    )
    dynamo("note") =
      "Table names are <dynamoTablePrefix> + tableSuffix; the prefix comes from the deployment configuration, not from this module."

    val vectors = head("s3vectors", runId, output)
    vectors("documents") = Arr(
      ref(
        "summaries",
        "keyColumn"       -> "summaryId",
        "textColumn"      -> "text",
        "metadataColumns" -> Arr("kind", "entityId", "window", "evidenceIds")
      )
    )
    vectors("note") =
      "No embedding is computed here. storage embeds textColumn with the configured embedding model and writes vectors keyed by keyColumn."

    val s3 = head("s3", runId, output)
    s3("objects") = Arr.from(tables.map(table))
    s3("runFiles") = Arr("_RUN.json", "run-details.json", "load-manifests/*.json")

    val dependencyNote =
      "bridge_measures and the community columns of researcher_metrics depend on the community assignment (label propagation). Check the columns communitiesConverged and communityRounds before using them as facts."
    neptune("note") = dependencyNote
    dynamo("dependencyNote") = dependencyNote
    s3("note") = dependencyNote

    Map(
      "neptune.json"   -> write(neptune, indent = 2),
      "dynamodb.json"  -> write(dynamo, indent = 2),
      "s3vectors.json" -> write(vectors, indent = 2),
      "s3.json"        -> write(s3, indent = 2)
    )
