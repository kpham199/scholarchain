package scholarchain.adversarial.e2e13b

import java.nio.charset.StandardCharsets.UTF_8
import scala.collection.mutable
import org.apache.parquet.hadoop.metadata.CompressionCodecName
import scholarchain.core.*
import scholarchain.core.Ids.*
import scholarchain.rag.*
import scholarchain.storage.*
import scholarchain.storage.StorageFixtures.*
import scholarchain.adversarial.ragadv.CollabAdv.{planObj, ScriptedLlm}

/** Shared world of the Phase 13b end-to-end suite (test-engineer).
  *
  * NOTHING HERE TALKS TO AWS OR A MODEL. The chain under test is PRODUCTION code from end to end;
  * only the outermost ports are fakes:
  *
  *   - storage side: storage's in-memory [[InMemoryObjectStore]], [[InMemoryKeyValueStore]],
  *     [[InMemoryVectorStore]] and [[FakeBulkLoader]] (storage test scope, visible through
  *     `storage % "test->test"`), plus [[LoadedNeptune]] below: a FAKE openCypher reader endpoint
  *     that serves ONLY what the production loader staged (it parses the Neptune bulk-load CSVs the
  *     loader wrote to the fake object store for the bulk-load requests it submitted);
  *   - model side: [[ScriptedLlm]] (tests/ragadv, a scripted FAKE model) and [[FakeEmbedder]] below
  *     (a FAKE embedding provider that counts its calls and reports token usage).
  *
  * Production pieces exercised: `LoaderMain.productionPorts` (with the AWS factory replaced by the
  * fakes) and `LoaderMain.run`, `ParquetRowSource` over real snappy Parquet bytes written by
  * parquet-mr, `NeptunePlanner`/`NeptuneLoader`, `ReadOnlyGraphReader`, `GraphResearcherDirectory`,
  * `CollaborationRuntime`, `DynamoAuditSink` over `DynamoAuditStore`, `SemanticRetriever` with a
  * `CappedEmbedder` and `EmbedBudget`.
  *
  * Determinism: fixed clock ([[FixedClock]]), recording sleeper, zero jitter, fixed fixture rows.
  * `productionPorts` builds its own `Retry` with a random jitter for the Parquet source; it only
  * sleeps on a retryable store failure, which no in-memory store here returns.
  */
object E2eWorld:
  val NowMs: Long                = 1_790_000_000_000L
  val AuditTable: String         = "example-audit"
  val AuditTtl: Int              = 600
  val QuestionName               = "Alice Example"
  val Window: String             = windowLabel
  val runtimeCodeVersion         = "0123abc"
  val runtimeRowLimit            = 50
  val e2eSettings                = settingsWith(Map("storage.neptuneResultRowLimit" -> "50"))
  val loadRun: RunId             = runId("p13b-e2e-1")
  val names: Map[String, String] = Map(
    r1.value -> "Josiah Carberry",
    r2.value -> "Alice Example",
    r3.value -> "Bob Example, Jr. \"B\""
  )

  // ------------------------------------------------------------------ CSV-backed FAKE Neptune
  /** RFC 4180 CSV as written by `NeptuneCsv.render` (quoted fields may hold `,`, `"`, CR, LF). */
  def parseCsv(text: String): List[List[String]] =
    val rows        = List.newBuilder[List[String]]
    var row         = List.newBuilder[String]
    val field       = new StringBuilder
    var i           = 0
    var quoted, any = false
    while i < text.length do
      val ch = text.charAt(i)
      if quoted then
        if ch == '"' && i + 1 < text.length && text.charAt(i + 1) == '"' then
          field += '"'; i += 1
        else if ch == '"' then quoted = false
        else field += ch
      else if ch == '"' then { quoted = true; any = true }
      else if ch == ',' then { row += field.result(); field.clear(); any = true }
      else if ch == '\n' then
        row += field.result(); field.clear()
        rows += row.result(); row = List.newBuilder[String]; any = false
      else { field += ch; any = true }
      i += 1
    if any || field.nonEmpty then { row += field.result(); rows += row.result() }
    rows.result()

  final case class Element(
      id: String,
      labels: Set[String],
      props: Map[String, ujson.Value],
      from: Option[String] = None,
      to: Option[String] = None
  )

  /** FAKE Neptune reader endpoint over the staged bulk-load CSVs. Upsert semantics: rows with the
    * same `:ID` merge their properties (a vertex-properties file adds per-window properties to the
    * vertex of the same ID); an EMPTY field sets no property (the property is absent, so a template
    * returns null for it). Only the template texts the runtime uses are modelled; any other query
    * text is an error. Every query and parameter set is recorded.
    */
  final class LoadedNeptune(objects: ObjectStore, bulk: FakeBulkLoader) extends GraphQueryPort:
    val calls = mutable.ListBuffer.empty[(String, ujson.Value)]

    private def typed(t: String, v: String): ujson.Value = t match
      case "Long" | "Int" | "Double" => ujson.Num(v.toDouble)
      case "Bool"                    => ujson.Bool(v.toBoolean)
      case _                         => ujson.Str(v)

    private def s3(uri: String): (String, String) =
      val rest = uri.stripPrefix("s3://")
      (rest.takeWhile(_ != '/'), rest.dropWhile(_ != '/').drop(1))

    /** Vertices and edges of every load the fake bulk loader was asked to run. */
    lazy val graph: (Map[String, Element], Map[String, Element]) =
      val vs = mutable.LinkedHashMap.empty[String, Element]
      val es = mutable.LinkedHashMap.empty[String, Element]
      for
        req <- bulk.requests
        (bucket, pf) = s3(req.sourceUri)
        listed <- objects.list(bucket, pf, Int.MaxValue).toOption.toList
        obj    <- listed if obj.key.endsWith(".csv")
        bytes  <- objects.get(bucket, obj.key).toOption.flatten.toList
      do
        parseCsv(new String(bytes, UTF_8)) match
          case header :: lines =>
            val cols = header.map { h =>
              val k = h.lastIndexOf(':')
              if k <= 0 then (h, "") else (h.take(k), h.drop(k + 1))
            }
            lines.foreach { l =>
              val cells = cols.zip(l).toMap.map { case ((n, t), v) => (n, (t, v)) }
              val props = cells.collect {
                case (n, (t, v)) if !n.startsWith(":") && t.nonEmpty && v.nonEmpty =>
                  n -> typed(t, v)
              }
              val id = cells(":ID")._2
              if cells.contains(":START_ID") then
                es(id) = Element(
                  id,
                  Set(cells(":TYPE")._2),
                  props,
                  Some(cells(":START_ID")._2),
                  Some(cells(":END_ID")._2)
                )
              else
                val label = cells(":LABEL")._2
                val prev  = vs.get(id)
                vs(id) = Element(
                  id,
                  prev.fold(Set(label))(_.labels + label),
                  prev.fold(props)(_.props ++ props)
                )
            }
          case Nil => ()
      (vs.toMap, es.toMap)
    def vertices: Map[String, Element] = graph._1
    def edges: Map[String, Element]    = graph._2

    private def node(v: Element): ujson.Obj = ujson.Obj(
      "~id"         -> v.id,
      "~entityType" -> "node",
      "~labels"     -> ujson.Arr.from(v.labels.toList.sorted.map(ujson.Str(_))),
      "~properties" -> ujson.Obj.from(v.props.toSeq.sortBy(_._1))
    )

    private def p(e: Element, k: String): ujson.Value  = e.props.getOrElse(k, ujson.Null)
    private def vp(id: String, k: String): ujson.Value =
      vertices.get(id).fold[ujson.Value](ujson.Null)(p(_, k))
    private def labelled(id: String, label: String): Boolean =
      vertices.get(id).exists(_.labels.contains(label))

    private def coRows(me: String, window: Option[String]): List[ujson.Obj] =
      edges.values.toList
        .filter(e => e.labels.contains("COAUTHORED_WITH"))
        .filter(e => e.from.contains(me) || e.to.contains(me))
        .filter(e => window.forall(w => p(e, "window") == ujson.Str(w)))
        .map { e =>
          val other = if e.from.contains(me) then e.to.get else e.from.get
          ujson.Obj(
            "coauthorId"             -> other,
            "edgeId"                 -> e.id,
            "window"                 -> p(e, "window"),
            "jointPublicationCount"  -> p(e, "jointPublicationCount"),
            "firstCollaborationYear" -> p(e, "firstCollaborationYear"),
            "lastCollaborationYear"  -> p(e, "lastCollaborationYear"),
            "evidenceWorkIds"        -> p(e, "evidenceWorkIds"),
            "edgeLoadRunId"          -> p(e, "loadRunId"),
            "researcherLoadRunId"    -> vp(me, "loadRunId"),
            "coauthorLoadRunId"      -> vp(other, "loadRunId")
          )
        }
        .filter(r => labelled(r("coauthorId").str, "Researcher") && labelled(me, "Researcher"))
        .sortBy(_("edgeId").str)

    def execute(query: String, parametersJson: String): Either[StoreFailure, ujson.Value] =
      val prm = ujson.read(parametersJson)
      calls += ((query, prm))
      val limit                                       = prm("limit").num.toInt
      def s(k: String)                                = prm(k).str
      val rows: Either[StoreFailure, List[ujson.Obj]] =
        QueryTemplate.values.find(_.text == query) match
          case Some(QueryTemplate.ResearcherById) =>
            Right(
              vertices
                .get(s("researcherId"))
                .filter(_.labels.contains("Researcher"))
                .toList
                .map(v =>
                  ujson.Obj("researcher" -> node(v), "researcherLoadRunId" -> p(v, "loadRunId"))
                )
            )
          case Some(QueryTemplate.WorkById) =>
            Right(
              vertices
                .get(s("workId"))
                .filter(_.labels.contains("Work"))
                .toList
                .map(v => ujson.Obj("work" -> node(v), "workLoadRunId" -> p(v, "loadRunId")))
            )
          case Some(QueryTemplate.CoauthorsOf)       => Right(coRows(s("researcherId"), None))
          case Some(QueryTemplate.CoauthorsInWindow) =>
            Right(coRows(s("researcherId"), Some(s("window"))))
          case Some(QueryTemplate.AffiliationsOf) =>
            val me = s("researcherId")
            Right(
              edges.values.toList
                .filter(e => e.labels.contains("AFFILIATED_WITH") && e.from.contains(me))
                .filter(e => e.to.exists(labelled(_, "Institution")))
                .map(e =>
                  ujson.Obj(
                    "institutionId"        -> e.to.get,
                    "name"                 -> vp(e.to.get, "name"),
                    "edgeId"               -> e.id,
                    "edgeLoadRunId"        -> p(e, "loadRunId"),
                    "researcherLoadRunId"  -> vp(me, "loadRunId"),
                    "institutionLoadRunId" -> vp(e.to.get, "loadRunId")
                  )
                )
                .sortBy(_("institutionId").str)
            )
          case Some(QueryTemplate.ResearcherByNormalizedName) =>
            Right(
              vertices.values.toList
                .filter(v =>
                  v.labels.contains("Researcher") &&
                    p(v, "normalizedName") == ujson.Str(s("normalizedName"))
                )
                .map(v =>
                  ujson.Obj(
                    "researcherId"            -> v.id,
                    "displayName"             -> p(v, "displayName"),
                    "normalizedName"          -> p(v, "normalizedName"),
                    "nameVariants"            -> p(v, "nameVariants"),
                    "researcherLoadRunId"     -> p(v, "loadRunId"),
                    "normalizedNameLoadRunId" -> p(v, "normalizedName__loadRunId")
                  )
                )
                .sortBy(_("researcherId").str)
            )
          case Some(other) => Left(StoreFailure.Fatal(s"FAKE LoadedNeptune: $other not modelled"))
          case None        => Left(StoreFailure.Fatal("FAKE LoadedNeptune: unknown query text"))
      rows.map(rs => ujson.Arr.from(rs.take(limit)))

  // ------------------------------------------------------------------ model-side FAKE embedder
  /** FAKE embedding provider (NOT A MODEL): deterministic vectors of the configured shape, every
    * call counted, `reportTokens` returned as provider usage.
    */
  final class FakeEmbedder(reportTokens: Option[Long] = None) extends Embedder with UsageReporting:
    var calls                           = 0
    var texts                           = List.empty[String]
    val modelId: String                 = e2eSettings.vectors.embeddingModelId
    val modelVersion: String            = "fake-embedder-v1"
    val dimensions: Int                 = e2eSettings.vectors.embeddingDimensions
    def embed(ts: Seq[String])          = embedWithUsage(ts).map(_.vectors)
    def embedWithUsage(ts: Seq[String]) =
      calls += 1
      texts ++= ts
      Right(
        EmbedResult(
          ts.map(t => Vector.tabulate(dimensions)(i => ((t.length + i) % 7 + 1).toFloat / 8f)),
          reportTokens
        )
      )

  // ------------------------------------------------------------------ storage-side FAKE wrappers
  /** Object store that records every `get` key and may report a lying listed size for keys that end
    * in `.parquet` (the real bytes are unchanged).
    */
  final class RecordingObjectStore(inner: ObjectStore, parquetListedSize: Option[Long] = None)
      extends ObjectStore:
    val gets    = mutable.ListBuffer.empty[String]
    val putKeys = mutable.ListBuffer.empty[String]
    def putIfAbsent(b: String, k: String, bytes: Array[Byte], m: ObjectMeta) =
      putKeys += k
      inner.putIfAbsent(b, k, bytes, m)
    def head(b: String, k: String) = inner.head(b, k)
    def get(b: String, k: String)  =
      gets += k
      inner.get(b, k)
    override def list(b: String, prefix: String, maxKeys: Int) =
      inner
        .list(b, prefix, maxKeys)
        .map(
          _.map(o =>
            if o.key.endsWith(".parquet") then parquetListedSize.fold(o)(n => o.copy(size = n))
            else o
          )
        )

  /** KeyValueStore wrapper: puts to `failTable` fail with `failure` (and are counted). */
  final class FlakyKv(inner: KeyValueStore, failTable: String, failure: StoreFailure)
      extends KeyValueStore:
    var failedPuts                                           = 0
    def put(table: String, item: Item, condition: Condition) =
      if table == failTable then
        failedPuts += 1
        Left(failure)
      else inner.put(table, item, condition)
    def get(table: String, key: Item) = inner.get(table, key)

  // ------------------------------------------------------------------ Parquet helpers
  /** Rewrites the footer of a real Parquet file so every column chunk DECLARES `codec`; the page
    * bytes are untouched. This is how a ZSTD-compressed Spark export looks to the footer check
    * without needing zstd-jni (excluded from the build) to write one.
    */
  def withDeclaredCodec(
      bytes: Array[Byte],
      codec: org.apache.parquet.format.CompressionCodec
  ): Array[Byte] =
    import org.apache.parquet.format.Util
    val n   = bytes.length
    val len =
      java.nio.ByteBuffer.wrap(bytes, n - 8, 4).order(java.nio.ByteOrder.LITTLE_ENDIAN).getInt
    val start = n - 8 - len
    val meta  = Util.readFileMetaData(new java.io.ByteArrayInputStream(bytes, start, len))
    meta.getRow_groups.forEach(rg => rg.getColumns.forEach(c => c.getMeta_data.setCodec(codec)))
    val out = new java.io.ByteArrayOutputStream()
    Util.writeFileMetaData(meta, out)
    val footer = out.toByteArray
    val lenLe  =
      java.nio.ByteBuffer.allocate(4).order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(footer.length)
    bytes.take(start) ++ footer ++ lenLe.array() ++ "PAR1".getBytes(UTF_8)

  // ------------------------------------------------------------------ the world
  /** One loader run plus one runtime over what it loaded. `rows` are the Spark export rows written
    * as REAL snappy Parquet files; `mutate` may replace a written Parquet object's bytes (by key)
    * after the export, before the loader reads it.
    */
  final class World(
      rows: Map[String, Seq[Row]] = neptuneRows(),
      parquetListedSize: Option[Long] = None,
      kvFor: InMemoryKeyValueStore => KeyValueStore = identity,
      mutate: (String, Array[Byte]) => Array[Byte] = (_, b) => b
  ):
    val s: StorageSettings = e2eSettings
    private val keys       = S3Keys(s.s3)
    val memObjects         = InMemoryObjectStore()
    val objects            = RecordingObjectStore(memObjects, parquetListedSize)
    val memKv              = InMemoryKeyValueStore(s.dynamo, Map(AuditTable -> DynamoSchemas.Audit))
    val kv: KeyValueStore  = kvFor(memKv)
    val bulk               = FakeBulkLoader()
    val vectors            = InMemoryVectorStore()
    val sleeper            = RecordingSleeper()
    val clock              = FixedClock(NowMs)
    val retry              = Retry(s.retry, sleeper, () => 0.0)
    val out                = mutable.ListBuffer.empty[String]

    val manifest: LoadManifest =
      StorageFixtures.manifest(LoadTarget.Neptune, loadRun, neptuneTables(rows))
    val parquetKeys: List[String] = manifest.tables.flatMap { t =>
      val staging = InMemoryObjectStore()
      ParquetTestFiles.putTable(staging, manifest, t, rows(t.table)).map { k =>
        val b = mutate(k, staging.objects((ParquetTestFiles.Bucket, k))._1)
        ParquetTestFiles.putObject(memObjects, k, b)
        k
      }
    }
    memObjects.putIfAbsent(
      s.s3.dataBucket,
      keys.graphLoadManifest(loadRun, LoadTarget.Neptune),
      LoadManifest.write(manifest).getBytes(UTF_8),
      ObjectMeta("0" * 64, Nil, loadRun.value, "application/json")
    )
    val seededKeys: Set[String] = memObjects.keys.toSet

    /** The PRODUCTION loader ports with the AWS factory replaced by the storage-side fakes. Only
      * the time ports (clock, sleeper, retry jitter) are swapped for deterministic ones.
      */
    def loaderPorts(mc: Option[ModelClientSettings] = None): LoaderPorts =
      val fakeAws = (_: StorageSettings) =>
        scholarchain.storage.aws.AwsStorage.Ports(objects, kv, vectors, bulk)
      LoaderMain
        .productionPorts(_ => None, _ => (), fakeAws)(s, mc)
        .copy(retry = retry, clock = clock, sleeper = sleeper)

    def load(stages: String = "neptune", ports: LoaderPorts = loaderPorts()): Int =
      val args = LoaderArgs
        .parse(List("--graph-run", loadRun.pathSegment, "--stages", stages))
        .fold(e => sys.error(e), identity)
      LoaderMain.run(args, s, loaderCommit, ports, out += _)

    lazy val neptune = LoadedNeptune(objects, bulk)

    val graphRun: GraphRunContext =
      GraphRunContext(loadRun, "v1", "v1", ExportSchemaVersion.Current, List(Window), provenance())

    def auditStore: DynamoAuditStore =
      DynamoAuditStore.fromSettings(kv, AuditTableSettings(AuditTable, AuditTtl), retry, clock)

    def runtime(
        llm: ScriptedLlm,
        embedder: Embedder = FakeEmbedder()
    ): CollaborationRuntime =
      val reader = ReadOnlyGraphReader(neptune, s.neptune, retry)
      val dir    = GraphResearcherDirectory(neptune, s.neptune, retry, loadRun)
      val sem    = SemanticSource.of(
        SemanticRetriever(
          s,
          vectors,
          objects,
          embedder,
          RetrievalRetryPolicy.default,
          sleeper,
          () => 0.0,
          clock
        )
      )
      val audit =
        DynamoAuditSink.fromSettings(kv, AuditTableSettings(AuditTable, AuditTtl), retry, clock)
      CollaborationRuntime(
        RuntimeDeps(llm, reader, dir, sem, audit, clock),
        RuntimeConfig.fromSettings(
          RuntimeModels("example-generation-model"),
          RagLimits.default,
          graphRun,
          s.neptune,
          runtimeCodeVersion
        )
      )

    def auditItems: List[Item] = memKv.items(AuditTable)

    /** Keys written after the export and manifest were seeded. */
    def writtenKeys: Set[String] = memObjects.keys.toSet -- seededKeys

  // ------------------------------------------------------------------ questions and model scripts
  val QCoauthors              = s"Who are the direct coauthors of $QuestionName in $Window?"
  val coauthorPlan: ujson.Obj = planObj(List("direct_coauthors"), List(QuestionName), Some(Window))
  val QExplain                = s"Explain the collaboration profile of $QuestionName in $Window."
  val explainPlan: ujson.Obj  =
    planObj(List("semantic_explanation"), List(QuestionName), Some(Window))

  /** An honest FAKE model: one claim per non-context graph fact, copying attribute, value, window
    * and evidence exactly; the text names no person and no number beyond the cited value and
    * window.
    */
  val honestSynth: LlmRequest => Either[LlmFailure, String] = r =>
    val b  = ujson.read(r.untrustedData)("bundle")
    val cs = b("graphEvidence").arr.toList
      .filter(g => g("role").str != "context")
      .map { g =>
        val v = if g("value").isNull then "not stored" else g("value").str
        val w = if g("window").isNull then "" else s" in ${g("window").str}"
        ujson.Obj(
          "claimId"     -> s"c-${g("id").str}",
          "type"        -> g("type").str,
          "text"        -> s"The ${g("attribute").str.replace('_', ' ')}$w is $v.",
          "subjectIds"  -> g("subjectIds"),
          "attribute"   -> g("attribute"),
          "value"       -> g("value"),
          "window"      -> g("window"),
          "evidenceIds" -> ujson.Arr(g("id"))
        )
      }
    Right(ujson.write(ujson.Obj("claims" -> ujson.Arr.from(cs))))

  def llm(plan: ujson.Obj): ScriptedLlm =
    ScriptedLlm(_ => Right(ujson.write(plan)), honestSynth)

  /** Researcher rows with `r2` (asked as "Alice Example") replaced by `f(row)`. */
  def withAlice(f: Row => Row): Map[String, Seq[Row]] =
    val base = neptuneRows()
    base.updated(
      "nodes_researcher",
      base("nodes_researcher").map(r =>
        if r.str("researcherId").contains(r2.value) then f(r) else r
      )
    )

  def set(r: Row, kv: (String, Cell)*): Row = Row(r.cells ++ kv)

  val zstd: CompressionCodecName = CompressionCodecName.ZSTD
