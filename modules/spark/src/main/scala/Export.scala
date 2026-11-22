package scholarchain.spark

import java.nio.charset.StandardCharsets.UTF_8
import org.apache.hadoop.fs.Path
import org.apache.spark.sql.{Column, DataFrame, Row, SaveMode, SparkSession}
import org.apache.spark.sql.functions.*
import org.apache.spark.sql.types.*
import scholarchain.core.*
import scholarchain.core.Ids.*

/** What was written for one table. `path` is the absolute location, `relativePath` the location
  * relative to the run directory (the load-manifest `outputRoot`). `fingerprint` follows
  * [[FingerprintAlgorithm.SparkMurmur3RowHashSum]]: the wrap-around sum of the Murmur3 row hashes
  * of the data read back from the files (order independent), so two runs can be compared without
  * comparing file bytes. `columns` are the logical column types of the core load-manifest contract,
  * derived from the Spark schema.
  */
final case class TableInfo(
    name: String,
    path: String,
    relativePath: String,
    rows: Long,
    partitionColumns: List[String],
    partitions: Long,
    files: Long,
    fingerprint: Long,
    columns: List[ColumnSpec]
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
  *
  * Every table gets the non-null int column [[ExportSchemaVersion.ColumnName]] =
  * [[ExportSchemaVersion.Current]]. The key columns ([[LoadManifests.keyColumns]]), the partition
  * column and the schema version column are declared non-null and checked on the written data;
  * every array column is checked to hold no null element (core [[ColumnType]] rule). A violation
  * fails the run.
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

  /** Sum of a long column as a signed 64-bit integer WITH wrap-around (the fingerprint definition).
    * Spark's `sum` on longs throws on overflow in ANSI mode, so the sum is taken exactly as
    * decimal(20,0) values (result decimal(30,0)) and reduced to 64 bits by [[wrappedLong]].
    */
  def wrappingSum(c: Column): Column = sum(c.cast("decimal(20,0)"))

  /** Low 64 bits (two's complement) of the decimal at `i` of `r`; 0 when it is null (no rows). */
  def wrappedLong(r: Row, i: Int): Long =
    if r.isNullAt(i) then 0L else r.getDecimal(i).toBigInteger.longValue()

  private def logical(dt: DataType): Option[ColumnType] = dt match
    case _: StringType   => Some(ColumnType.StringType)
    case _: LongType     => Some(ColumnType.LongType)
    case _: IntegerType  => Some(ColumnType.IntType)
    case _: DoubleType   => Some(ColumnType.DoubleType)
    case _: BooleanType  => Some(ColumnType.BooleanType)
    case ArrayType(e, _) =>
      e match
        case _: StringType  => Some(ColumnType.StringArray)
        case _: LongType    => Some(ColumnType.LongArray)
        case _: IntegerType => Some(ColumnType.IntArray)
        case _: DoubleType  => Some(ColumnType.DoubleArray)
        case _              => None
    case _ => None

  /** Column specs of a table from its Spark schema. A Spark type outside the closed core
    * [[ColumnType]] set fails.
    */
  def columnSpecs(table: String, schema: StructType, notNull: Set[String]): List[ColumnSpec] =
    schema.fields.toList.map { f =>
      val t = logical(f.dataType).getOrElse(
        throw new IllegalStateException(
          s"table $table column ${f.name} has Spark type ${f.dataType.simpleString}, which has no load-manifest column type"
        )
      )
      ColumnSpec(f.name, t, !notNull.contains(f.name))
    }

  private def stamped(name: String, df: DataFrame): DataFrame =
    require(
      !df.columns.contains(ExportSchemaVersion.ColumnName),
      s"table $name already has a column ${ExportSchemaVersion.ColumnName}"
    )
    df.withColumn(ExportSchemaVersion.ColumnName, lit(ExportSchemaVersion.Current))

  private def notNullOf(name: String, partitionColumn: String): Set[String] =
    LoadManifests.keyColumns(name) + partitionColumn + ExportSchemaVersion.ColumnName

  private def finish(
      spark: SparkSession,
      name: String,
      path: String,
      parts: List[String],
      schema: StructType,
      specs: List[ColumnSpec]
  ): TableInfo =
    def q(c: String): Column           = col(s"`$c`")
    def nullElement(c: String): Column = coalesce(exists(q(c), _.isNull), lit(false))

    // explicit schema: an empty table writes no data file, and the schema cannot be inferred then
    val back   = spark.read.schema(schema).parquet(path)
    val checks =
      specs.filter(!_.nullable).map(s => s"null value in ${s.name}" -> q(s.name).isNull) ++
        specs.filter(_.`type`.isArray).map(s => s"null element in ${s.name}" -> nullElement(s.name))
    val flags = checks.zipWithIndex.map((x, i) => when(x._2, 1L).otherwise(0L).as(s"c$i"))
    val base  = List(
      // core contract: hash over the manifest `columns` order (specs), not the read-back order,
      // which can move a partition column to the end
      hash(specs.map(s => q(s.name))*).as("h"),
      input_file_name().as("f"),
      parts.headOption.map(q).getOrElse(lit(0)).as("p")
    )
    val aggs = List(
      count(lit(1)).as("rows"),
      wrappingSum(col("h")).as("fp"),
      countDistinct(col("f")).as("files"),
      countDistinct(col("p")).as("parts")
    ) ++ checks.indices.map(i => coalesce(sum(col(s"c$i")), lit(0L)).as(s"c$i"))
    val agg = back.select((base ++ flags)*).agg(aggs.head, aggs.tail*).head()
    val bad = checks.indices
      .filter(i => agg.getLong(4 + i) != 0L)
      .map(i => s"${checks(i)._1} (${agg.getLong(4 + i)} row(s))")
    if bad.nonEmpty then
      throw new IllegalStateException(
        s"table $name violates the load-manifest contract: ${bad.mkString(", ")}"
      )
    TableInfo(
      name,
      path,
      name,
      agg.getLong(0),
      parts,
      agg.getLong(3),
      agg.getLong(2),
      wrappedLong(agg, 1),
      specs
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
    require(df.columns.contains(WindowColumn), s"window table $name has no $WindowColumn column")
    val path  = s"$root/$name"
    val out   = stamped(name, df)
    val specs = columnSpecs(name, out.schema, notNullOf(name, WindowColumn))
    // range partition on (window, first sort key): a hash on the window alone would put a whole
    // window into one task
    out
      .repartitionByRange(partitions, col(WindowColumn), col(sortBy.head))
      .sortWithinPartitions(WindowColumn, sortBy*)
      .write
      .mode(SaveMode.ErrorIfExists)
      .partitionBy(WindowColumn)
      .parquet(path)
    finish(spark, name, path, List(WindowColumn), out.schema, specs)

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
    val b    = stamped(name, df).withColumn(
      BucketColumn,
      pmod(crc32(col(key).cast("binary")), lit(buckets.toLong)).cast("int")
    )
    val specs = columnSpecs(name, b.schema, notNullOf(name, BucketColumn))
    b.repartition(partitions, col(BucketColumn))
      .sortWithinPartitions(BucketColumn, key)
      .write
      .mode(SaveMode.ErrorIfExists)
      .partitionBy(BucketColumn)
      .parquet(path)
    finish(spark, name, path, List(BucketColumn), b.schema, specs)

/** Load manifests through the core contract ([[LoadManifest]], `scholarchain-load-manifest`): one
  * JSON file per target store tells a storage loader which Parquet table feeds the store and which
  * column plays which key role. This module never talks to Neptune, DynamoDB, S3 Vectors or S3
  * (module boundary: `storage` loads files).
  *
  * Key uniqueness (also in the core contract): coauthor edges are in canonical order `a < b` by
  * [[IdOrder]]; component, community and path IDs are unique only within a window, so every table
  * keyed by them is `perWindow` and keyed by (key, window); summary and coauthor edge IDs include
  * the window and are `global`.
  */
object LoadManifests:

  /** Tables whose key is unique only within a window. */
  val PerWindowTables: Set[String] = Set(
    "researcher_metrics",
    "components",
    "communities",
    "community_stats",
    "bridge_measures",
    "path_evidence",
    "path_status",
    "window_summary",
    "temporal_metrics",
    "window_transitions"
  )

  /** Tables whose key is unique across the whole table (some carry a window column). */
  val GlobalTables: Set[String] = Set(
    "nodes_researcher",
    "nodes_work",
    "nodes_venue",
    "nodes_institution",
    "nodes_topic",
    "edges_authored",
    "edges_affiliated",
    "edges_published_in",
    "mention_resolution",
    "unlinked_mention_pairs",
    "rejects",
    "edges_coauthored",
    "summaries"
  )

  /** Columns that play a key role in some manifest (or must hold text): declared non-null. */
  def keyColumns(table: String): Set[String] = table match
    case "nodes_researcher"   => Set("researcherId")
    case "nodes_work"         => Set("workId")
    case "nodes_venue"        => Set("venueId")
    case "nodes_institution"  => Set("institutionId")
    case "nodes_topic"        => Set("topicId")
    case "edges_authored"     => Set("researcherId", "workId")
    case "edges_published_in" => Set("workId", "venueId")
    case "edges_affiliated"   => Set("researcherId", "institutionId")
    case "edges_coauthored"   => Set("edgeId", "a", "b")
    case "researcher_metrics" => Set("researcherId")
    case "components"         => Set("researcherId")
    case "communities"        => Set("researcherId")
    case "community_stats"    => Set("communityId")
    case "path_evidence"      => Set("pathId")
    case "summaries"          => Set("summaryId", "text")
    case _                    => Set.empty

  def cardinality(table: String): TableCardinality =
    if PerWindowTables.contains(table) then TableCardinality.PerWindow
    else if GlobalTables.contains(table) then TableCardinality.Global
    else throw new IllegalStateException(s"table $table has no load-manifest cardinality")

  /** `location` as an absolute URI: kept when it has a scheme (two or more letters, so that a
    * Windows drive letter is not taken for one), otherwise the absolute local file URI.
    */
  def rootUri(location: String): String =
    if location.matches("[A-Za-z][A-Za-z0-9+.-]+:.*") then location
    else new java.io.File(location).getAbsoluteFile.toURI.toString.stripSuffix("/")

  val DependencyNote: String =
    "bridge_measures, the community columns of researcher_metrics and the researcher and community summaries depend on the community assignment (label propagation). Check the columns communitiesConverged and communityRounds before using them as facts."

  val KeyNote: String =
    "Coauthor edges are in canonical order a < b (IdOrder). Component, community and path IDs are unique only within a window: perWindow tables are keyed by (key, window). Summary and coauthor edge IDs include the window."

  private def entry(
      t: TableInfo,
      neptune: Option[NeptuneKeys] = None,
      dynamodb: Option[DynamoDbKeys] = None,
      s3vectors: Option[S3VectorsKeys] = None
  ): LoadTable =
    val hasWindow = t.columns.exists(_.name == Export.WindowColumn)
    val fp        = Fingerprint(FingerprintAlgorithm.SparkMurmur3RowHashSum, t.fingerprint.toString)
    LoadTable(
      table = t.name,
      schemaVersion = ExportSchemaVersion.Current,
      path = t.relativePath,
      format = TableFormat.Parquet,
      partitionColumns = t.partitionColumns,
      rows = t.rows,
      fingerprint = fp,
      columns = t.columns,
      cardinality = cardinality(t.name),
      windowColumn = if hasWindow then Some(Export.WindowColumn) else None,
      neptune = neptune,
      dynamodb = dynamodb,
      s3vectors = s3vectors
    )

  private def vertex(label: String, id: String): Option[NeptuneKeys] =
    Some(NeptuneKeys(NeptuneElement.Vertex, label, Some(id), None, None, None))

  private def edge(
      label: String,
      from: String,
      to: String,
      directed: Boolean,
      id: Option[String] = None
  ): Option[NeptuneKeys] =
    Some(NeptuneKeys(NeptuneElement.Edge, label, id, Some(from), Some(to), Some(directed)))

  private def properties(label: String, id: String): Option[NeptuneKeys] =
    Some(NeptuneKeys(NeptuneElement.VertexProperties, label, Some(id), None, None, None))

  private def dynamo(suffix: String, pk: String, sk: Option[String]): Option[DynamoDbKeys] =
    Some(DynamoDbKeys(suffix, pk, sk))

  /** The four manifests (`neptune.json`, `dynamodb.json`, `s3vectors.json`, `s3.json`), built and
    * validated by the core codec. An invalid manifest fails the run.
    */
  def build(
      runId: RunId,
      runDir: String,
      provenance: Provenance,
      tables: List[TableInfo]
  ): Map[String, String] =
    val root   = rootUri(runDir)
    val window = Some(Export.WindowColumn)
    val by     = tables.map(t => t.name -> t).toMap

    def t(n: String): TableInfo =
      by.getOrElse(n, throw new IllegalStateException(s"table $n was not written"))

    def manifest(target: LoadTarget, entries: List[LoadTable], notes: List[String]): String =
      LoadManifest.create(
        target,
        runId,
        root,
        LoadManifest.RunRecordFile,
        provenance,
        entries,
        notes
      ) match
        case Right(m) => LoadManifest.write(m)
        case Left(es) =>
          throw new IllegalStateException(s"invalid ${target.wire} load manifest: $es")

    val neptune = List(
      entry(t("nodes_researcher"), neptune = vertex("Researcher", "researcherId")),
      entry(t("nodes_work"), neptune = vertex("Work", "workId")),
      entry(t("nodes_venue"), neptune = vertex("Venue", "venueId")),
      entry(t("nodes_institution"), neptune = vertex("Institution", "institutionId")),
      entry(t("nodes_topic"), neptune = vertex("Topic", "topicId")),
      entry(t("edges_authored"), neptune = edge("AUTHORED", "researcherId", "workId", true)),
      entry(t("edges_published_in"), neptune = edge("PUBLISHED_IN", "workId", "venueId", true)),
      entry(
        t("edges_affiliated"),
        neptune = edge("AFFILIATED_WITH", "researcherId", "institutionId", true)
      ),
      entry(
        t("edges_coauthored"),
        neptune = edge("COAUTHORED_WITH", "a", "b", false, Some("edgeId"))
      ),
      entry(t("researcher_metrics"), neptune = properties("Researcher", "researcherId")),
      entry(t("communities"), neptune = properties("Researcher", "researcherId")),
      entry(t("components"), neptune = properties("Researcher", "researcherId"))
    )
    val dynamodb = List(
      entry(
        t("researcher_metrics"),
        dynamodb = dynamo("researcher_metrics", "researcherId", window)
      ),
      entry(t("summaries"), dynamodb = dynamo("summaries", "summaryId", None)),
      entry(t("community_stats"), dynamodb = dynamo("community_stats", "communityId", window)),
      entry(t("path_evidence"), dynamodb = dynamo("path_evidence", "pathId", window)),
      entry(t("nodes_researcher"), dynamodb = dynamo("researchers", "researcherId", None))
    )
    val vectors = List(
      entry(
        t("summaries"),
        s3vectors = Some(
          S3VectorsKeys(
            "summaryId",
            "text",
            List(
              "kind",
              "entityId",
              "window",
              "evidenceIds",
              "communitiesConverged",
              "communityRounds"
            )
          )
        )
      )
    )
    val s3 = tables.map(x => entry(x))

    Map(
      "neptune.json" -> manifest(
        LoadTarget.Neptune,
        neptune,
        List(
          DependencyNote,
          KeyNote,
          "Edges without idColumn get the ID LoadManifest.derivedEdgeId. perWindow vertex_properties keep one attribute set per window and are never overwritten window by window."
        )
      ),
      "dynamodb.json" -> manifest(
        LoadTarget.DynamoDb,
        dynamodb,
        List(
          DependencyNote,
          KeyNote,
          "Table names are <dynamoTablePrefix> + tableSuffix; the prefix comes from the deployment configuration, not from this module."
        )
      ),
      "s3vectors.json" -> manifest(
        LoadTarget.S3Vectors,
        vectors,
        List(
          DependencyNote,
          "The researcher and community summaries depend on the community assignment: filter or cite the metadata columns communitiesConverged and communityRounds.",
          "No embedding is computed here. storage embeds textColumn with the configured embedding model and writes vectors keyed by keyColumn."
        )
      ),
      "s3.json" -> manifest(
        LoadTarget.S3,
        s3,
        List(
          DependencyNote,
          KeyNote,
          "Run files next to the tables: _RUN.json, run-details.json, load-manifests/*.json."
        )
      )
    )
