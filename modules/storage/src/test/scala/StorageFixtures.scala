package scholarchain.storage

import scholarchain.core.*
import scholarchain.core.GraphIds.*
import scholarchain.core.Ids.*

/** Test fixtures. Every config value is an obvious dummy (`.invalid` hosts, the documentation
  * account 123456789012, `example-` names). Table columns mirror the Phase 6 Spark exports
  * (`modules/spark` Export.scala `LoadManifests.build`, Canonical.scala, CoauthorGraph.scala,
  * Summaries.scala): names, logical types, non-null key columns, the `schemaVersion` stamp and the
  * `bucket` / `window` partition columns.
  */
object StorageFixtures:
  def ok[A](e: Either[List[ValidationError], A]): A = e.fold(es => sys.error(es.toString), identity)

  private val defaults =
    """{"configVersion":1,"values":{"graph.policyVersion":"v1","match.policyVersion":"v1","bridge.policyVersion":"v1","hadoop.policyVersion":"v1"}}"""

  val configValues: Map[String, String] = Map(
    "aws.region"                      -> "us-east-1",
    "aws.accountId"                   -> "123456789012",
    "storage.dataBucket"              -> "example-data-bucket",
    "storage.vectorBucket"            -> "example-vector-bucket",
    "storage.vectorIndex"             -> "example-index",
    "storage.neptuneEndpoint"         -> "writer.neptune.example.invalid",
    "storage.dynamoTablePrefix"       -> "example_",
    "models.embeddingModelId"         -> "example-embedding-model",
    "models.embeddingDimensions"      -> "8",
    "models.generationModelId"        -> "example-generation-model",
    "storage.prefix.raw"              -> "raw/",
    "storage.prefix.curated"          -> "curated/",
    "storage.prefix.graph"            -> "graph/",
    "storage.prefix.semanticContext"  -> "semantic-context/",
    "storage.prefix.reports"          -> "reports/",
    "storage.prefix.logs"             -> "logs/",
    "storage.prefix.bulkLoadStaging"  -> "staging/neptune-bulk-load/",
    "storage.neptuneReaderEndpoint"   -> "reader.neptune.example.invalid",
    "storage.neptunePort"             -> "8182",
    "storage.neptuneLoaderRoleArn"    -> "arn:aws:iam::123456789012:role/example-neptune-loader",
    "storage.neptuneQueryTimeoutMs"   -> "11000",
    "storage.neptuneResultRowLimit"   -> "3",
    "storage.table.runLedger"         -> "example-run-ledger",
    "storage.table.entityLinkCache"   -> "example-entity-link-cache",
    "storage.table.querySession"      -> "example-query-session",
    "storage.table.evidenceBundle"    -> "example-evidence-bundle",
    "storage.table.artifactRegistry"  -> "example-artifact-registry",
    "storage.ttl.querySessionSeconds" -> "900",
    "storage.vectorIndexes.researcherProfile"       -> "researcher-profile-v1",
    "storage.vectorIndexes.collaborationCommunity"  -> "collaboration-community-v1",
    "storage.vectorIndexes.paperAbstract"           -> "paper-abstract-v1",
    "storage.vectorIndexes.collaborationPath"       -> "collaboration-path-v1",
    "storage.vectorIndexes.topicInstitutionSummary" -> "topic-institution-summary-v1",
    "storage.vectorWriteBatchSize"                  -> "2",
    "storage.retry.maxAttempts"                     -> "3",
    "storage.retry.baseBackoffMs"                   -> "100"
  )

  /** Settings only through the core reader `ConfigLoader.storage`. */
  def settingsWith(overrides: Map[String, String]): StorageSettings =
    val cfg = ConfigLoader.resolve(defaults, None, Map.empty, configValues ++ overrides)
    cfg.flatMap(ConfigLoader.storage).fold(es => sys.error(es.toString), identity)

  lazy val settings: StorageSettings = settingsWith(Map.empty)

  // ------------------------------------------------------------------ provenance and run IDs
  val cleanCommit = "0123abc4567def"

  /** The storage loader's own (dummy, clean) commit, passed to the loader constructors. */
  val loaderCommit = "fedcba9876543210"

  /** Input provenance as Spark writes it: the run parameters include `graph.policyVersion`
    * (modules/spark Pipeline.scala), which the Neptune planner needs to recompute coauthor edge
    * IDs.
    */
  def provenance(codeVersion: String = cleanCommit): Provenance =
    Provenance(
      "example-dataset",
      "2026-11-01",
      codeVersion,
      Map("windows" -> "2020-2021", "graph.policyVersion" -> "v1"),
      "s3://example-data-bucket/graph/runs/x"
    )

  def runId(nonce: String, codeVersion: String = cleanCommit): RunId =
    RunId.compute(nonce, "spark-collaboration-analysis", provenance(codeVersion))

  // ------------------------------------------------------------------ IDs (as Spark builds them)
  val r1: ResearcherId = ok(ResearcherId.fromOrcid("0000-0002-1825-0097"))
  val r2: ResearcherId =
    ResearcherId.fromIdentity(SourceType.Dblp, "Alice Example", "Alice Example")
  val r3: ResearcherId    = ResearcherId.fromIdentity(SourceType.Dblp, "Bob Example", "Bob Example")
  val (a12, b12)          = ok(Ids.canonicalPair(r1, r2))
  val (a23, b23)          = ok(Ids.canonicalPair(r2, r3))
  val w1: WorkId          = ok(WorkId.fromDblpKey("conf/example/Paper1"))
  val w2: WorkId          = ok(WorkId.fromDblpKey("conf/example/Paper2"))
  val wMissing: WorkId    = ok(WorkId.fromDblpKey("conf/example/NotLoaded"))
  val venue               = "venue:dblp:conf-example"
  val inst                = "inst:ror:05abcde12"
  val window              = TimeWindow(2020, 2021)
  val windowLabel         = WindowLabel.of(window)
  val policy              = "v1"
  val e12: CoauthorEdgeId = ok(CoauthorEdgeId.of(a12, b12, window, policy))
  val e23: CoauthorEdgeId = ok(CoauthorEdgeId.of(a23, b23, window, policy))

  // ------------------------------------------------------------------ columns
  import ColumnType.*
  private def c(n: String, t: ColumnType, nullable: Boolean = true) = ColumnSpec(n, t, nullable)
  private val stamp      = c(ExportSchemaVersion.ColumnName, IntType, false)
  private val bucket     = c("bucket", IntType, false)
  private val windowCols =
    List(c("window", StringType, false), c("windowStart", IntType), c("windowEnd", IntType), stamp)

  val researcherCols = List(
    c("researcherId", StringType, false),
    c("displayName", StringType),
    c("nameVariants", StringArray),
    c("sources", StringArray),
    c("mentionCount", LongType),
    c("clusterSize", IntType),
    c("viaCluster", BooleanType),
    c("orcid", StringType),
    c("unresolvedPairCount", LongType),
    c("conflictPairCount", LongType),
    stamp,
    bucket
  )
  val workCols = List(
    c("workId", StringType, false),
    c("title", StringType),
    c("year", IntType),
    c("yearMin", IntType),
    c("yearMax", IntType),
    c("doi", StringType),
    c("venueId", StringType),
    c("sources", StringArray),
    c("memberWorkIds", StringArray),
    c("yearsDisagree", BooleanType),
    stamp,
    bucket
  )
  val venueCols = List(
    c("venueId", StringType, false),
    c("name", StringType),
    c("issns", StringArray),
    stamp,
    bucket
  )
  val instCols =
    List(
      c("institutionId", StringType, false),
      c("name", StringType),
      c("rorId", StringType),
      stamp,
      bucket
    )
  val topicCols    = List(c("topicId", StringType, false), c("label", StringType), stamp, bucket)
  val authoredCols = List(
    c("workId", StringType, false),
    c("researcherId", StringType, false),
    c("position", IntType),
    c("role", StringType),
    c("mentionRefs", StringArray),
    c("sourceWorkIds", StringArray),
    stamp,
    bucket
  )
  val publishedCols =
    List(c("workId", StringType, false), c("venueId", StringType, false), stamp, bucket)
  val affiliatedCols = List(
    c("researcherId", StringType, false),
    c("institutionId", StringType, false),
    c("mentionCount", LongType),
    c("mentionRefs", StringArray),
    stamp,
    bucket
  )
  val coauthoredCols = List(
    c("a", StringType, false),
    c("b", StringType, false),
    c("jointPublicationCount", LongType),
    c("firstCollaborationYear", IntType),
    c("lastCollaborationYear", IntType),
    c("workIds", StringArray),
    c("edgeId", StringType, false),
    c("weight", DoubleType)
  ) ++ windowCols
  val componentsCols =
    List(
      c("researcherId", StringType, false),
      c("componentId", StringType),
      c("componentSize", LongType)
    ) ++ windowCols
  val summaryCols = List(
    c("summaryId", StringType, false),
    c("kind", StringType),
    c("entityId", StringType),
    c("text", StringType, false),
    c("evidenceIds", StringArray),
    c("communitiesConverged", BooleanType),
    c("communityRounds", IntType)
  ) ++ windowCols

  // ------------------------------------------------------------------ rows
  import Cell.*
  def row(kv: (String, Cell)*): Row = Row(kv.toMap + (ExportSchemaVersion.ColumnName -> IntV(1)))
  private def canon(kv: (String, Cell)*): Row = row((kv :+ ("bucket" -> IntV(0)))*)
  private def win(kv: (String, Cell)*): Row   =
    row(
      (kv ++ Seq(
        "window"      -> Str(windowLabel),
        "windowStart" -> IntV(2020),
        "windowEnd"   -> IntV(2021)
      ))*
    )

  def researcherRow(id: String, name: String): Row = canon(
    "researcherId"        -> Str(id),
    "displayName"         -> Str(name),
    "nameVariants"        -> StrArr(List(name)),
    "sources"             -> StrArr(List("dblp")),
    "mentionCount"        -> LongV(2),
    "clusterSize"         -> IntV(1),
    "viaCluster"          -> Bool(false),
    "orcid"               -> (if id.startsWith("rid:orcid:") then Str(id.drop(10)) else Null),
    "unresolvedPairCount" -> LongV(0),
    "conflictPairCount"   -> LongV(0)
  )
  def workRow(id: String, title: String): Row = canon(
    "workId"        -> Str(id),
    "title"         -> Str(title),
    "year"          -> IntV(2020),
    "yearMin"       -> IntV(2020),
    "yearMax"       -> IntV(2020),
    "doi"           -> Null,
    "venueId"       -> Str(venue),
    "sources"       -> StrArr(List("dblp")),
    "memberWorkIds" -> StrArr(List(id)),
    "yearsDisagree" -> Bool(false)
  )
  def authoredRow(r: String, w: String, pos: Int): Row = canon(
    "workId"        -> Str(w),
    "researcherId"  -> Str(r),
    "position"      -> IntV(pos),
    "role"          -> Str("author"),
    "mentionRefs"   -> StrArr(List(s"mref:$w#$pos")),
    "sourceWorkIds" -> StrArr(List(w))
  )
  def coauthorRow(a: String, b: String, edgeId: String, works: List[String], count: Long = 1): Row =
    win(
      "a"                      -> Str(a),
      "b"                      -> Str(b),
      "jointPublicationCount"  -> LongV(count),
      "firstCollaborationYear" -> IntV(2020),
      "lastCollaborationYear"  -> IntV(2021),
      "workIds"                -> StrArr(works),
      "edgeId"                 -> Str(edgeId),
      "weight"                 -> Dbl(count.toDouble)
    )
  def componentRow(r: String): Row =
    win(
      "researcherId"  -> Str(r),
      "componentId"   -> Str(ComponentId.of(r1).value),
      "componentSize" -> LongV(3)
    )

  def summaryRow(kind: SummaryKind, entity: String, text: String, evidence: List[String]): Row =
    val sid = ok(SummaryId.of(kind, window, entity)).value
    win(
      "summaryId"            -> Str(sid),
      "kind"                 -> Str(kind.wire),
      "entityId"             -> Str(entity),
      "text"                 -> Str(text),
      "evidenceIds"          -> StrArr(evidence),
      "communitiesConverged" -> Bool(true),
      "communityRounds"      -> IntV(4)
    )

  // ------------------------------------------------------------------ tables and manifests
  def table(
      name: String,
      cols: List[ColumnSpec],
      rows: Long,
      neptune: Option[NeptuneKeys] = None,
      s3vectors: Option[S3VectorsKeys] = None
  ): LoadTable =
    val windowed  = cols.exists(_.name == "window")
    val perWindow = Set("researcher_metrics", "components", "communities").contains(name)
    LoadTable(
      name,
      ExportSchemaVersion.Current,
      name,
      TableFormat.Parquet,
      if windowed then List("window") else List("bucket"),
      rows,
      Fingerprint(FingerprintAlgorithm.SparkMurmur3RowHashSum, (rows * 7919L).toString),
      cols,
      if perWindow then TableCardinality.PerWindow else TableCardinality.Global,
      if windowed then Some("window") else None,
      neptune,
      None,
      s3vectors
    )

  def vertex(label: String, id: String) = Some(
    NeptuneKeys(NeptuneElement.Vertex, label, Some(id), None, None, None)
  )
  def edge(label: String, from: String, to: String, directed: Boolean, id: Option[String] = None) =
    Some(NeptuneKeys(NeptuneElement.Edge, label, id, Some(from), Some(to), Some(directed)))
  def props(label: String, id: String) =
    Some(NeptuneKeys(NeptuneElement.VertexProperties, label, Some(id), None, None, None))

  /** Neptune rows: three researchers, two works, one venue, one institution, no topics, authored
    * edges, one published-in edge, two coauthor edges, and per-window component properties.
    */
  def neptuneRows(coauthor: Seq[Row] = defaultCoauthor): Map[String, Seq[Row]] = Map(
    "nodes_researcher" -> Seq(
      researcherRow(r1.value, "Josiah Carberry"),
      researcherRow(r2.value, "Alice Example"),
      researcherRow(r3.value, "Bob Example, Jr. \"B\"")
    ),
    "nodes_work"  -> Seq(workRow(w1.value, "Paper one"), workRow(w2.value, "Paper two")),
    "nodes_venue" -> Seq(
      canon("venueId" -> Str(venue), "name" -> Str("Example Conf"), "issns" -> StrArr(Nil))
    ),
    "nodes_institution" -> Seq(
      canon("institutionId" -> Str(inst), "name" -> Str("Example U"), "rorId" -> Str("05abcde12"))
    ),
    "nodes_topic"    -> Seq(),
    "edges_authored" -> Seq(
      authoredRow(r1.value, w1.value, 0),
      authoredRow(r2.value, w1.value, 1),
      authoredRow(r2.value, w2.value, 0),
      authoredRow(r3.value, w2.value, 1)
    ),
    "edges_published_in" -> Seq(canon("workId" -> Str(w1.value), "venueId" -> Str(venue))),
    "edges_affiliated"   -> Seq(
      canon(
        "researcherId"  -> Str(r2.value),
        "institutionId" -> Str(inst),
        "mentionCount"  -> LongV(1),
        "mentionRefs"   -> StrArr(List(s"mref:${w1.value}#1"))
      )
    ),
    "edges_coauthored" -> coauthor,
    "components"       -> Seq(componentRow(r1.value), componentRow(r2.value))
  )

  lazy val defaultCoauthor: Seq[Row] = Seq(
    coauthorRow(a12.value, b12.value, e12.value, List(w1.value)),
    coauthorRow(a23.value, b23.value, e23.value, List(w2.value))
  )

  def neptuneTables(rows: Map[String, Seq[Row]]): List[LoadTable] =
    def n(t: String) = rows(t).size.toLong
    List(
      table(
        "nodes_researcher",
        researcherCols,
        n("nodes_researcher"),
        vertex("Researcher", "researcherId")
      ),
      table("nodes_work", workCols, n("nodes_work"), vertex("Work", "workId")),
      table("nodes_venue", venueCols, n("nodes_venue"), vertex("Venue", "venueId")),
      table(
        "nodes_institution",
        instCols,
        n("nodes_institution"),
        vertex("Institution", "institutionId")
      ),
      table("nodes_topic", topicCols, n("nodes_topic"), vertex("Topic", "topicId")),
      table(
        "edges_authored",
        authoredCols,
        n("edges_authored"),
        edge("AUTHORED", "researcherId", "workId", true)
      ),
      table(
        "edges_published_in",
        publishedCols,
        n("edges_published_in"),
        edge("PUBLISHED_IN", "workId", "venueId", true)
      ),
      table(
        "edges_affiliated",
        affiliatedCols,
        n("edges_affiliated"),
        edge("AFFILIATED_WITH", "researcherId", "institutionId", true)
      ),
      table(
        "edges_coauthored",
        coauthoredCols,
        n("edges_coauthored"),
        edge("COAUTHORED_WITH", "a", "b", false, Some("edgeId"))
      ),
      table("components", componentsCols, n("components"), props("Researcher", "researcherId"))
    )

  def manifest(
      target: LoadTarget,
      run: RunId,
      tables: List[LoadTable],
      codeVersion: String = cleanCommit
  ): LoadManifest =
    ok(
      LoadManifest.create(
        target,
        run,
        "s3://example-data-bucket/graph/runs/run-x",
        LoadManifest.RunRecordFile,
        provenance(codeVersion),
        tables,
        List("test manifest")
      )
    )

  val vectorKeys = S3VectorsKeys(
    "summaryId",
    "text",
    List("kind", "entityId", "window", "evidenceIds", "communitiesConverged", "communityRounds")
  )

  def summaryRows: Seq[Row] = Seq(
    summaryRow(SummaryKind.Researcher, r1.value, "Researcher one " * 40, List(r1.value, w1.value)),
    summaryRow(SummaryKind.Researcher, r2.value, "Researcher two text", List(r2.value, e12.value)),
    summaryRow(SummaryKind.Community, CommunityId.of(r1).value, "Community text", List(r1.value)),
    summaryRow(
      SummaryKind.Path,
      ok(PathId.of(Seq(r1, r2, r3))).value,
      "Path text",
      List(e12.value, e23.value)
    )
  )

  def vectorManifest(run: RunId, rows: Seq[Row], codeVersion: String = cleanCommit): LoadManifest =
    manifest(
      LoadTarget.S3Vectors,
      run,
      List(table("summaries", summaryCols, rows.size.toLong, s3vectors = Some(vectorKeys))),
      codeVersion
    )
