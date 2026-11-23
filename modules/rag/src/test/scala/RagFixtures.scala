package scholarchain.rag

import scholarchain.core.*
import scholarchain.core.GraphIds.*
import scholarchain.core.Ids.*
import scholarchain.storage.*

/** Fixture graph for rag tests. Every config value is an obvious dummy (`.invalid` hosts, the
  * documentation account 123456789012, `example-` names); settings are read only through the core
  * config loader. Rows mirror the Phase 6 Spark export columns (researcher_metrics,
  * edges_coauthored, community_stats, communities, path_evidence, nodes_work, edges_authored). No
  * test calls a live model or AWS endpoint.
  */
object RagFixtures:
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

  def settingsWith(overrides: Map[String, String]): StorageSettings =
    ConfigLoader
      .resolve(defaults, None, Map.empty, configValues ++ overrides)
      .flatMap(ConfigLoader.storage)
      .fold(es => sys.error(es.toString), identity)

  lazy val settings: StorageSettings = settingsWith(Map.empty)

  /** Embedding version as a deterministic stub would report it (no model is called). */
  val stubEmbedding: EmbeddingVersion =
    EmbeddingVersion("example-embedding-model", "stub-sha256-v1", 8)

  val inputProvenance: Provenance = Provenance(
    "example-dataset",
    "2026-11-01",
    "0123abc4567def",
    Map("windows" -> "2020-2021"),
    "s3://example-data-bucket/graph/runs/x"
  )

  /** The input (Spark export) run of the fixture rows, which read the four manifest sources. */
  val runId: RunId       = RunId.compute("rag-fixture-nonce", "rag-render", inputProvenance)
  val inputRun: InputRun =
    InputRun(runId, inputProvenance, List("crossref", "dblp", "openalex", "orcid"))
  given InputRun = inputRun

  /** The planning run (writes vectors), distinct from the input run. */
  val planRunId: RunId = RunId.compute("rag-fixture-nonce", "rag-plan", inputProvenance)

  // ------------------------------------------------------------------ text permission
  /** The license fields of the REAL dataset manifest, read verbatim from
    * `datasets/dataset-manifest.yaml` (owner dataset-engineer; read only). A missing file fails the
    * tests: the permission tests must run against the manifest as committed.
    */
  lazy val manifest: LicenseManifest = ManifestLicenseReader.load()

  /** A SYNTHETIC source that exists only in tests, so that the chunker and planner can be tested on
    * Permitted abstract text. No real source grants abstracts (paper-abstract-v1 is LIMITED).
    */
  val fixtureSource        = "fixture-synthetic"
  private val fixtureQuote =
    "SYNTHETIC TEST FIXTURE: reuse of this synthetic text is permitted for tests only"
  val fixtureManifest: LicenseManifest = LicenseManifest(
    "test-fixture/synthetic-manifest",
    "2026-11-22",
    List(ManifestLicense(fixtureSource, Map("license_redistribution" -> fixtureQuote)))
  )
  val fixtureAbstractPermission: TextPermission = TextPolicy.decideWith(
    List(
      GrantRule(
        fixtureSource,
        TextType.Abstract,
        List(LicenseClause("license_redistribution", fixtureQuote)),
        Nil
      )
    ),
    Nil,
    fixtureManifest,
    List(fixtureSource),
    TextType.Abstract
  )
  val chunkInput: InputRun = inputRun.copy(sourceIds = inputRun.sourceIds :+ fixtureSource)

  def embeddable(d: RenderedDoc): EmbeddableDoc =
    EmbeddableDoc.of(d, manifest).fold(es => sys.error(es.mkString("; ")), identity)

  // ------------------------------------------------------------------ IDs
  val r1: ResearcherId = ok(ResearcherId.fromOrcid("0000-0002-1825-0097"))
  val r2: ResearcherId =
    ResearcherId.fromIdentity(SourceType.Dblp, "Alice Example", "Alice Example")
  val r3: ResearcherId = ResearcherId.fromIdentity(SourceType.Dblp, "Bob Example", "Bob Example")
  val (a12, b12)       = ok(Ids.canonicalPair(r1, r2))
  val (a23, b23)       = ok(Ids.canonicalPair(r2, r3))
  val w1: WorkId       = ok(WorkId.fromDblpKey("conf/example/Paper1"))
  val w2: WorkId       = ok(WorkId.fromDblpKey("conf/example/Paper2"))
  val venue            = "venue:dblp:conf-example"
  val window           = TimeWindow(2020, 2021)
  val wl               = WindowLabel.of(window)
  val e12: String      = ok(CoauthorEdgeId.of(a12, b12, window, "v1")).value
  val e23: String      = ok(CoauthorEdgeId.of(a23, b23, window, "v1")).value
  val smallest: String = List(r1.value, r2.value, r3.value).min(using IdOrder)
  val cc: String       = "cc:" + smallest
  val com: String      = "com:" + smallest
  val path123: String  = ok(PathId.of(Seq(r1, r2, r3))).value

  val names: Map[String, String] =
    Map(r1.value -> "Ada Example", r2.value -> "Alice Example", r3.value -> "Bob Example")

  val params = TemplateParams(topCoauthors = 5, topMembers = 5, maxAuthors = 10)

  // ------------------------------------------------------------------ rows
  val edge12 = CoauthorEdgeRow(
    e12,
    a12.value,
    b12.value,
    wl,
    Some(2L),
    Some(2020L),
    Some(2021L),
    List(w1.value, w2.value)
  )
  val edge23 =
    CoauthorEdgeRow(
      e23,
      a23.value,
      b23.value,
      wl,
      Some(1L),
      Some(2021L),
      Some(2021L),
      List(w2.value)
    )

  def metrics(rid: String, wr: Option[Double]): ResearcherMetricsRow = ResearcherMetricsRow(
    researcherId = rid,
    window = wl,
    publications = Some(2L),
    distinctCoauthors = Some(2L),
    teamSizeSum = Some(5L),
    meanTeamSize = Some(2.5),
    maxTeamSize = Some(3L),
    maxTeamSizeWorkIds = List(w2.value),
    weightedDegree = wr,
    componentId = Some(cc),
    componentSize = Some(3L),
    coreness = Some(1L),
    communityId = Some(com),
    communitySize = Some(3L),
    crossCommunityDegree = Some(0L),
    neighbourCommunities = Some(1L),
    participationCoefficient = Some(0.0),
    isBridge = Some(false),
    communitiesConverged = Some(true),
    communityRounds = Some(4L)
  )

  val m2: ResearcherMetricsRow = metrics(r2.value, Some(3.0))

  val stats = CommunityStatsRow(
    com,
    wl,
    Some(3L),
    Some(2L),
    Some(3.0),
    Some(0L),
    Some(0.0),
    Some(true),
    Some(4L)
  )
  val members: List[CommunityMemberRow] =
    List(r1, r2, r3).map(r => CommunityMemberRow(r.value, com, wl))

  val pathRow = PathEvidenceRow(
    path123,
    wl,
    Some(2L),
    List(r1.value, r2.value, r3.value),
    List(Some(e12), Some(e23)),
    List(Some(2.0), Some(1.0)),
    List(Some(w1.value), Some(w2.value)),
    Some(1.0),
    Some("found"),
    Some(false)
  )

  val work1 = WorkNode(
    w1.value,
    Some("A Paper About Examples"),
    Some(2020L),
    Some(2020L),
    Some(2020L),
    None,
    Some(venue),
    List("dblp", "crossref"),
    Some(false)
  )
  val authored1: List[AuthoredEdge] = List(
    AuthoredEdge(w1.value, r2.value, Some(1L), Some("author")),
    AuthoredEdge(w1.value, r1.value, Some(0L), Some("author"))
  )
  val venues: Map[String, String] = Map(venue -> "Example Conference")

  /** IDs with a known evidence prefix that appear in a text. */
  val IdPattern = "(?:rid|work|cae|cc|com|pth|venue|inst|chk|topic):[^\\s,\\]]+".r
  def idsIn(text: String): Set[String] = IdPattern.findAllIn(text).toSet
