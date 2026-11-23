package scholarchain.adversarial.ragadv

import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, Path, Paths}
import scala.collection.mutable
import scala.jdk.CollectionConverters.*
import scholarchain.core.*
import scholarchain.core.GraphIds.*
import scholarchain.core.Ids.*
import scholarchain.rag.*
import scholarchain.storage.*

/** Shared fixtures and doubles for the Phase 8 rag adversarial suites (test-engineer).
  *
  * Everything is deterministic and in memory: no AWS, no Bedrock, no network, no wall clock. The
  * rag module's own test helpers (RagFixtures, RagTestDoubles) are NOT on this classpath, so the
  * doubles here are written against the storage ports from storage main. Every config value is an
  * obvious dummy (`.invalid` hosts, documentation account 123456789012, `example-` names).
  *
  * The only file read is `datasets/dataset-manifest.yaml` (read only), so that the permission
  * attacks run against the manifest as committed.
  */
object RagAdv:
  def ok[A](e: Either[List[ValidationError], A]): A = e.fold(es => sys.error(es.toString), identity)
  def get[A](e: Either[List[String], A]): A = e.fold(es => sys.error(es.mkString("; ")), identity)

  /** A string of the given Unicode code points. Used instead of escape literals so that every
    * adversarial character is visible in the source as its code point number.
    */
  def u(cps: Int*): String = cps.map(c => new String(Character.toChars(c))).mkString

  // ------------------------------------------------------------------ settings (dummy values)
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

  lazy val settings: StorageSettings =
    ConfigLoader
      .resolve(defaults, None, Map.empty, configValues)
      .flatMap(ConfigLoader.storage)
      .fold(es => sys.error(es.toString), identity)

  lazy val keys: S3Keys = S3Keys(settings.s3)

  /** FAKE embedding version: what [[ConstEmbedder]] reports. No model is called. */
  val fakeVersion          = "FAKE-const-v1"
  val ev: EmbeddingVersion = EmbeddingVersion("example-embedding-model", fakeVersion, 8)

  // ------------------------------------------------------------------ IDs and runs
  val inputProvenance: Provenance = Provenance(
    "example-dataset",
    "2026-11-01",
    "0123abc4567def",
    Map("windows" -> "2020-2021"),
    "s3://example-data-bucket/graph/runs/adv"
  )
  val runId: RunId       = RunId.compute("adv-nonce", "rag-render", inputProvenance)
  val planRunId: RunId   = RunId.compute("adv-nonce", "rag-plan", inputProvenance)
  val otherRunId: RunId  = RunId.compute("adv-nonce-2", "rag-plan", inputProvenance)
  val realSources        = List("crossref", "dblp", "openalex", "orcid")
  val inputRun: InputRun = InputRun(runId, inputProvenance, realSources)

  val window           = TimeWindow(2020, 2021)
  val wl: String       = WindowLabel.of(window)
  val otherWl: String  = "2018-2019"
  val r1: ResearcherId = ok(ResearcherId.fromOrcid("0000-0002-1825-0097"))
  val r2: ResearcherId =
    ResearcherId.fromIdentity(SourceType.Dblp, "Alice Example", "Alice Example")
  val r3: ResearcherId = ResearcherId.fromIdentity(SourceType.Dblp, "Bob Example", "Bob Example")
  val w1: WorkId       = ok(WorkId.fromDblpKey("conf/example/Paper1"))
  val w2: WorkId       = ok(WorkId.fromDblpKey("conf/example/Paper2"))
  val (a12, b12)       = ok(Ids.canonicalPair(r1, r2))
  val (a23, b23)       = ok(Ids.canonicalPair(r2, r3))
  val e12: String      = ok(CoauthorEdgeId.of(a12, b12, window, "v1")).value
  val e23: String      = ok(CoauthorEdgeId.of(a23, b23, window, "v1")).value
  val venue            = "venue:dblp:conf-example"
  val smallest: String = List(r1.value, r2.value, r3.value).min(using IdOrder)
  val com: String      = "com:" + smallest
  val cc: String       = "cc:" + smallest
  val path123: String  = ok(PathId.of(Seq(r1, r2, r3))).value

  def sid(kind: SummaryKind, w: TimeWindow, entity: String): String =
    ok(SummaryId.of(kind, w, entity)).value

  // ------------------------------------------------------------------ manifest (read only)
  /** Test-only line reader of the `license_*` fields of the committed dataset manifest. Written for
    * the tests tree (rag's own reader is in rag's test scope, which this module cannot see). Not a
    * YAML parser: it relies on the manifest's fixed layout.
    */
  object ManifestReader:
    val RelativePath       = "datasets/dataset-manifest.yaml"
    private val SourceLine = "^  - id: (\\S+)\\s*$".r
    private val FieldLine  = "^    (license_[a-z_]+): (.*)$".r
    private val DateLine   = "^manifest_date: (\\S+)\\s*$".r

    def locate(): Path =
      Iterator
        .iterate(Paths.get("").toAbsolutePath)(_.getParent)
        .takeWhile(_ != null)
        .map(_.resolve(RelativePath))
        .find(Files.isRegularFile(_))
        .getOrElse(sys.error(s"$RelativePath not found above ${Paths.get("").toAbsolutePath}"))

    private def unquote(v: String): String =
      val t = v.trim
      if t.length >= 2 && t.startsWith("\"") && t.endsWith("\"") then
        t.substring(1, t.length - 1).replace("\\\"", "\"").replace("\\\\", "\\")
      else t

    def load(): LicenseManifest =
      val lines   = Files.readAllLines(locate(), UTF_8).asScala.toList
      val date    = lines.collectFirst { case DateLine(d) => d }.getOrElse(sys.error("no date"))
      var current = Option.empty[String]
      val fields  = mutable.LinkedHashMap.empty[String, Map[String, String]]
      lines.foreach {
        case SourceLine(id) =>
          current = Some(id)
          fields(id) = Map.empty
        case FieldLine(k, v) if current.nonEmpty =>
          fields(current.get) = fields(current.get) + (k -> unquote(v))
        case l if !l.startsWith("    ") && !l.startsWith("  - ") && l.nonEmpty => current = None
        case _                                                                 => ()
      }
      LicenseManifest(
        RelativePath,
        date,
        fields.toList.map((id, fs) =>
          ManifestLicense(id, fs.filter((k, _) => TextPolicy.LicenseFields.contains(k)))
        )
      )

  lazy val manifest: LicenseManifest = ManifestReader.load()

  /** The manifest with one source's fields replaced (or the source removed when `f` gives None). */
  def editSource(
      m: LicenseManifest,
      src: String
  )(f: Map[String, String] => Option[Map[String, String]]): LicenseManifest =
    m.copy(sources =
      m.sources.flatMap(s =>
        if s.sourceId == src then f(s.fields).map(fs => s.copy(fields = fs)).toList else List(s)
      )
    )

  def basis(sources: List[String] = realSources): PermissionBasis =
    TextPolicy.decide(manifest, sources, TextType.BibliographicMetadata) match
      case TextPermission.Permitted(b) => b
      case other                       => sys.error(s"fixture basis not permitted: $other")

  // ------------------------------------------------------------------ documents (public path only)
  // Since the N1 sealing (repair 3) EmbeddableDoc and RenderedDoc have no public constructor, copy
  // or Mirror. Every document here is built the only public way: Templates.* over Spark-export rows
  // under an InputRun, then EmbeddableDoc.of(rendered, manifest). Evidence and cited IDs are
  // therefore controlled through the rows, not set directly.

  val tplNames: Map[String, String] =
    Map(r1.value -> "Ada Example", r2.value -> "Alice Example", r3.value -> "Bob Example")
  val tplParams: TemplateParams = TemplateParams(topCoauthors = 5, topMembers = 5, maxAuthors = 10)

  /** The coauthor a profile's single edge goes to: r1 for r2, r2 for anyone else. */
  def defaultPeer(r: ResearcherId): ResearcherId = if r == r2 then r1 else r2

  /** An `edges_coauthored` row between `x` and `y` in window `w`, its ID computed by core. */
  def coauthorEdge(
      x: ResearcherId,
      y: ResearcherId,
      w: TimeWindow,
      works: List[String]
  ): CoauthorEdgeRow =
    val (a, b) = ok(Ids.canonicalPair(x, y))
    CoauthorEdgeRow(
      ok(CoauthorEdgeId.of(a, b, w, "v1")).value,
      a.value,
      b.value,
      WindowLabel.of(w),
      Some(works.distinct.size.toLong),
      None,
      None,
      works
    )

  def edgeIdOf(x: ResearcherId, y: ResearcherId, w: TimeWindow = window): String =
    coauthorEdge(x, y, w, Nil).edgeId

  /** A `researcher_metrics` row. `cited` become `m_work_ids` with `m_r` set, so the profile text
    * lists every one of them; with `cited` empty, `m_r` is missing.
    */
  def profileMetrics(r: ResearcherId, w: TimeWindow, cited: List[String]): ResearcherMetricsRow =
    ResearcherMetricsRow(
      researcherId = r.value,
      window = WindowLabel.of(w),
      publications = Some(1L),
      distinctCoauthors = Some(1L),
      teamSizeSum = None,
      meanTeamSize = None,
      maxTeamSize = Option.when(cited.nonEmpty)(cited.distinct.size.toLong),
      maxTeamSizeWorkIds = cited,
      weightedDegree = None,
      componentId = None,
      componentSize = None,
      coreness = None,
      communityId = None,
      communitySize = None,
      crossCommunityDegree = None,
      neighbourCommunities = None,
      participationCoefficient = None,
      isBridge = None,
      communitiesConverged = None,
      communityRounds = None
    )

  /** A researcher profile of `r` in `w` with one coauthor edge to `peer`.
    *
    * Evidence (the template's union): `r`, `peer`, the edge ID, `cited` and `uncited`. The text
    * cites `r`, `peer`, the edge ID and every `cited` work; `uncited` works are the edge's work
    * IDs, which are evidence but never appear in the text. `edit` changes the metrics row before
    * rendering.
    */
  def profileRendered(
      r: ResearcherId = r2,
      w: TimeWindow = window,
      peer: Option[ResearcherId] = None,
      cited: List[String] = Nil,
      uncited: List[String] = List(w1.value),
      run: InputRun = inputRun,
      edit: ResearcherMetricsRow => ResearcherMetricsRow = identity
  ): Templates.Result =
    val p = peer.getOrElse(defaultPeer(r))
    Templates.researcherProfile(
      edit(profileMetrics(r, w, cited)),
      tplNames,
      List(coauthorEdge(r, p, w, uncited)),
      tplParams
    )(using run)

  /** The IDs a default profile of `r` (peer [[defaultPeer]]) always carries as evidence and cites.
    */
  def profileFrame(r: ResearcherId = r2, w: TimeWindow = window): Set[String] =
    Set(r.value, defaultPeer(r).value, edgeIdOf(r, defaultPeer(r), w))

  def profileDoc(
      r: ResearcherId = r2,
      w: TimeWindow = window,
      cited: List[String] = Nil,
      uncited: List[String] = List(w1.value)
  ): EmbeddableDoc =
    get(
      profileRendered(r, w, cited = cited, uncited = uncited)
        .flatMap(EmbeddableDoc.of(_, manifest))
    )

  /** A work summary of `w` by `authors`. Its text sources are the run's sources (N2). */
  def workRendered(
      w: WorkId = w1,
      venueId: Option[String] = Some(venue),
      sources: List[String] = List("dblp"),
      authors: List[ResearcherId] = List(r1),
      run: InputRun = inputRun
  ): Templates.Result =
    Templates.workSummary(
      WorkNode(
        w.value,
        Some("A Paper About Examples"),
        Some(2020L),
        Some(2020L),
        Some(2020L),
        None,
        venueId,
        sources,
        Some(false)
      ),
      authors.zipWithIndex.map((a, i) =>
        AuthoredEdge(w.value, a.value, Some(i.toLong), Some("author"))
      ),
      tplNames,
      venueId.map(v => Map(v -> "Example Conference")).getOrElse(Map.empty),
      tplParams
    )(using run)

  def workDoc(w: WorkId = w1, venueId: Option[String] = Some(venue)): EmbeddableDoc =
    get(workRendered(w, venueId).flatMap(EmbeddableDoc.of(_, manifest)))

  /** The whole public path of a document: render, permission gate, plan. */
  def publicPlan(
      r: Templates.Result,
      cap: Int = EvidenceCap.Default
  ): Either[List[String], PlannedVector] =
    r.flatMap(EmbeddableDoc.of(_, manifest))
      .flatMap(VectorDocPlanner.plan(_, settings, ev, planRunId, cap))

  def plan(d: EmbeddableDoc, cap: Int = EvidenceCap.Default): PlannedVector =
    get(VectorDocPlanner.plan(d, settings, ev, planRunId, cap))

  // ------------------------------------------------------------------ forging store states
  /** A hit plus the S3 objects that a (possibly adversarial) store holds for it. */
  final case class Forged(hit: VectorHit, objects: Map[String, Array[Byte]]):
    def fetch: String => Either[String, Option[Array[Byte]]] = k => Right(objects.get(k))

  /** Builds a store state for `key` that is CONSISTENT in every respect the forger controls: the
    * text and record live at the locations derived from `key`, hash correctly, and the record
    * repeats the metadata. `md` and `rec` then apply the attack. Only what the attack changes can
    * make retrieval reject the hit.
    */
  def forge(
      base: PlannedVector,
      key: String = null,
      md: Map[String, MetaValue] => Map[String, MetaValue] = identity,
      rec: DocRecord.Parsed => DocRecord.Parsed = identity,
      text: String = null,
      distance: Option[Double] = Some(0.25)
  ): Forged =
    val k     = Option(key).getOrElse(base.key)
    val t     = Option(text).getOrElse(base.text)
    val tsha  = Hashing.sha256Hex(t)
    val tkey  = keys.semanticText(base.index, k, tsha)
    val p0    = DocRecord.parse(base.record.json).fold(e => sys.error(e), identity)
    val p     = rec(p0.copy(vectorKey = k, textSha256 = tsha))
    val json  = DocRecord.render(p)
    val rsha  = Hashing.sha256Hex(json)
    val rkey  = keys.semanticText(base.index, RagKeys.recordRef(k), rsha)
    val meta0 = base.metadata ++ Map(
      VectorMetadata.TextKey      -> MetaValue.MStr(tkey),
      VectorMetadata.TextSha256   -> MetaValue.MStr(tsha),
      RagVectorMetadata.DocRecord -> MetaValue.MStr(rkey)
    )
    Forged(
      VectorHit(k, distance, md(meta0).map((a, b) => a -> b.json)),
      Map(tkey -> t.getBytes(UTF_8), rkey -> json.getBytes(UTF_8))
    )

  /** The honest store state of a planned vector. */
  def honest(p: PlannedVector, distance: Option[Double] = Some(0.25)): Forged =
    Forged(
      VectorHit(p.key, distance, p.metadata.map((a, b) => a -> b.json)),
      Map(p.textKey -> p.text.getBytes(UTF_8), p.record.key -> p.record.json.getBytes(UTF_8))
    )

  def query(
      kinds: List[DocKind] = List(DocKind.ResearcherProfile),
      window: Option[String] = Some(wl),
      entityIds: List[String] = Nil,
      topK: Int = 10
  ): SemanticQuery = SemanticQuery("who collaborates with Alice", kinds, window, entityIds, topK)

  def accept(
      index: String,
      f: Forged,
      q: SemanticQuery = query()
  ): Either[HitRejection, SemanticDescription] =
    Retrieval.accept(index, f.hit, q.kinds, q, ev, settings.vectors.indexes, keys, f.fetch)

  def reason(index: String, f: Forged, q: SemanticQuery = query()): String =
    accept(index, f, q).fold(_.reason, _ => "ACCEPTED")

  val researcherIndex = "researcher-profile-v1"
  val paperIndex      = "paper-abstract-v1"

// ------------------------------------------------------------------ doubles (storage ports)

/** S3 Vectors double that IGNORES the filter and returns exactly the scripted hits, in the scripted
  * order (an adversarial or buggy store). Writes are refused: retrieval must never write.
  */
final class ScriptedVectorStore(hits: Map[String, List[VectorHit]]) extends VectorStore:
  val queries: mutable.ListBuffer[(String, Int, Option[ujson.Value])] = mutable.ListBuffer.empty
  def putVectors(b: String, i: String, v: Seq[VectorRecord]): Either[StoreFailure, Unit] =
    Left(StoreFailure.Fatal("read-only test double"))
  def query(
      bucket: String,
      index: String,
      vector: Vector[Float],
      topK: Int,
      filter: Option[ujson.Value]
  ): Either[StoreFailure, List[VectorHit]] =
    queries += ((index, topK, filter))
    Right(hits.getOrElse(index, Nil))

/** Ordinary-S3 double over a fixed map of the data bucket. Writes are refused. */
final class MapObjectStore(bucket: String, objects: Map[String, Array[Byte]]) extends ObjectStore:
  def putIfAbsent(b: String, k: String, x: Array[Byte], m: ObjectMeta) =
    Left(StoreFailure.Fatal("read-only test double"))
  def head(b: String, k: String): Either[StoreFailure, Option[ObjectMeta]] = Right(None)
  def get(b: String, k: String): Either[StoreFailure, Option[Array[Byte]]] =
    Right(if b == bucket then objects.get(k).map(_.clone) else None)

/** FAKE EMBEDDER, NOT A MODEL: every text maps to the same unit vector. Enough for plumbing. */
final class ConstEmbedder(
    val modelId: String = "example-embedding-model",
    val dimensions: Int = 8,
    val modelVersion: String = RagAdv.fakeVersion
) extends Embedder:
  def embed(texts: Seq[String]): Either[StoreFailure, Seq[Vector[Float]]] =
    Right(texts.map(_ => Vector.tabulate(dimensions)(i => if i == 0 then 1f else 0f)))
