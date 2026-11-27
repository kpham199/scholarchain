package scholarchain.services

import com.sun.net.httpserver.{HttpExchange, HttpServer}

import java.net.{InetSocketAddress, Socket, URI}
import java.nio.charset.StandardCharsets.{ISO_8859_1, UTF_8}
import java.util.concurrent.ConcurrentLinkedQueue
import scala.collection.mutable
import scala.jdk.CollectionConverters.*
import scholarchain.core.*
import scholarchain.core.Ids.RunId
import scholarchain.rag.{LlmRequest, LlmResponse, Prompts}
import scholarchain.storage.*

/** FAKES for the Phase 13b service tests. NOTHING HERE IS REAL: no AWS, no model provider, no
  * network beyond 127.0.0.1.
  *
  *   - [[FakeProvider]]: a loopback HTTP server standing in for the Anthropic Messages API (and the
  *     Voyage embeddings API); it answers from a script and records every request;
  *   - [[MemKv]], [[MemObjects]], [[NoVectors]]: in-memory stand-ins for DynamoDB, S3 and S3
  *     Vectors behind the storage ports;
  *   - [[P13b]]: DUMMY config values (example names, `.invalid` hosts), the dummy API keys (not
  *     secrets) and a raw-socket GET that sends a path byte for byte.
  */
object P13b:
  /** DUMMY key values: not secrets, used only against the loopback fake provider. */
  val DummyGenKey   = "dummy-generation-key-not-a-secret-7f3a"
  val DummyEmbedKey = "dummy-embedding-key-not-a-secret-91c2"
  val GenModel      = "example-haiku-model-not-real"

  def caps(calls: Int = 300, in: Long = 1500000L, out: Long = 300000L): SpendCaps =
    SpendCaps(calls, in, out, 20000000L)

  def modelSettings(
      endpoint: URI,
      provider: GenerationProvider = GenerationProvider.Anthropic,
      maxRetries: Int = 2,
      caps: SpendCaps = caps(),
      model: String = GenModel,
      timeoutMs: Int = 5000
  ): ModelClientSettings =
    ModelClientSettings(
      EmbeddingProvider.Voyage,
      provider,
      "example-embedding-model",
      8,
      model,
      Some(URI.create(endpoint.toString.replace("/v1/messages", "/v1/embeddings"))),
      Option.when(provider == GenerationProvider.Anthropic)(endpoint),
      "EXAMPLE_EMBED_KEY",
      "EXAMPLE_GEN_KEY",
      timeoutMs,
      maxRetries,
      caps
    )

  val env: String => Option[String] = Map(
    "EXAMPLE_GEN_KEY"   -> DummyGenKey,
    "EXAMPLE_EMBED_KEY" -> DummyEmbedKey
  ).get

  def request(
      data: String = """{"question":"q"}""",
      model: String = GenModel,
      maxOut: Int = 100,
      instructions: String = "fixed instructions"
  ): LlmRequest =
    LlmRequest(model, "planner", "v1", "0" * 64, "s1", instructions, data, maxOut, 1)

  def ok(text: String, in: Long = 11, out: Long = 7): (Int, String) =
    200 -> ujson.write(
      ujson.Obj(
        "content"     -> ujson.Arr(ujson.Obj("type" -> "text", "text" -> text)),
        "stop_reason" -> "end_turn",
        "usage"       -> ujson.Obj(
          "input_tokens"  -> ujson.Num(in.toDouble),
          "output_tokens" -> ujson.Num(out.toDouble)
        )
      )
    )

  /** The DUMMY core config of a deployment, every host `.invalid` or loopback. */
  def configValues(endpoint: URI): Map[String, String] = Map(
    "aws.region"                     -> "us-east-1",
    "storage.dataBucket"             -> "example-data-bucket",
    "storage.vectorBucket"           -> "example-vector-bucket",
    "storage.vectorIndex"            -> "example-index",
    "storage.neptuneEndpoint"        -> "writer.neptune.example.invalid",
    "storage.dynamoTablePrefix"      -> "example_",
    "models.embeddingModelId"        -> "example-embedding-model",
    "models.embeddingDimensions"     -> "8",
    "models.generationModelId"       -> GenModel,
    "models.generationEndpoint"      -> endpoint.toString,
    "models.embeddingEndpoint"       -> endpoint.toString.replace("/v1/messages", "/v1/embeddings"),
    "models.generationApiKeyEnvVar"  -> "EXAMPLE_GEN_KEY",
    "models.embeddingApiKeyEnvVar"   -> "EXAMPLE_EMBED_KEY",
    "storage.prefix.raw"             -> "raw/",
    "storage.prefix.curated"         -> "curated/",
    "storage.prefix.graph"           -> "graph/",
    "storage.prefix.semanticContext" -> "semantic-context/",
    "storage.prefix.reports"         -> "reports/",
    "storage.prefix.logs"            -> "logs/",
    "storage.prefix.bulkLoadStaging" -> "staging/neptune-bulk-load/",
    "storage.neptuneReaderEndpoint"  -> "reader.neptune.example.invalid",
    "storage.neptunePort"            -> "8182",
    "storage.neptuneLoaderRoleArn"   -> "arn:aws:iam::000000000000:role/example-not-used",
    "storage.neptuneQueryTimeoutMs"  -> "1000",
    "storage.neptuneResultRowLimit"  -> "50",
    "storage.table.runLedger"        -> "example-run-ledger",
    "storage.table.entityLinkCache"  -> "example-entity-link-cache",
    "storage.table.querySession"     -> "example-query-session",
    "storage.table.evidenceBundle"   -> "example-evidence-bundle",
    "storage.table.artifactRegistry" -> "example-artifact-registry",
    "storage.table.audit"            -> "example-audit",
    "storage.ttl.querySessionSeconds"               -> "900",
    "storage.vectorIndexes.researcherProfile"       -> "researcher-profile-v1",
    "storage.vectorIndexes.collaborationCommunity"  -> "collaboration-community-v1",
    "storage.vectorIndexes.paperAbstract"           -> "paper-abstract-v1",
    "storage.vectorIndexes.collaborationPath"       -> "collaboration-path-v1",
    "storage.vectorIndexes.topicInstitutionSummary" -> "topic-institution-summary-v1",
    "storage.vectorWriteBatchSize"                  -> "2",
    "storage.retry.maxAttempts"                     -> "2",
    "storage.retry.baseBackoffMs"                   -> "1"
  )

  lazy val defaults: String =
    val in = getClass.getResourceAsStream("/scholarchain-defaults.json")
    try new String(in.readAllBytes(), UTF_8)
    finally in.close()

  def config(
      endpoint: URI,
      extra: Map[String, String] = Map.empty
  ): Either[List[ValidationError], ResolvedConfig] =
    ConfigLoader.resolve(defaults, None, Map.empty, configValues(endpoint) ++ extra)

  /** The `neptune` load manifest of the fixture run [[Fx.runId]] (one `researcher_metrics` table;
    * no data file is read by the service).
    */
  def manifest(run: RunId = Fx.runId): LoadManifest =
    val prov = Provenance(
      "example-dataset",
      "2026-11-01",
      "0123abc4567def",
      Map(
        "graph.policyVersion"  -> "v1",
        "bridge.policyVersion" -> "v1",
        "graph.windows"        -> "2018-2019,2020-2021"
      ),
      "s3://example-data-bucket/graph/runs/x"
    )
    val table = LoadTable(
      "researcher_metrics",
      ExportSchemaVersion.Current,
      "researcher_metrics",
      TableFormat.Parquet,
      List("window"),
      3L,
      Fingerprint(FingerprintAlgorithm.SparkMurmur3RowHashSum, "23757"),
      List(
        ColumnSpec("researcherId", ColumnType.StringType, false),
        ColumnSpec("window", ColumnType.StringType, false),
        ColumnSpec("schemaVersion", ColumnType.IntType, false)
      ),
      TableCardinality.PerWindow,
      Some("window"),
      Some(
        NeptuneKeys(
          NeptuneElement.VertexProperties,
          "Researcher",
          Some("researcherId"),
          None,
          None,
          None
        )
      ),
      None,
      None
    )
    LoadManifest
      .create(
        LoadTarget.Neptune,
        run,
        "s3://example-data-bucket/graph/runs/x",
        LoadManifest.RunRecordFile,
        prov,
        List(table),
        List("services test manifest (fake)")
      )
      .fold(es => sys.error(es.toString), identity)

  /** One raw HTTP/1.1 GET with the path sent exactly as given; (status, body). */
  def rawGet(port: Int, path: String, headers: (String, String)*): (Int, String) =
    val s = Socket("127.0.0.1", port)
    try
      s.setSoTimeout(5000)
      val hs  = headers.map((k, v) => s"$k: $v\r\n").mkString
      val req = s"GET $path HTTP/1.1\r\nHost: 127.0.0.1\r\n${hs}Connection: close\r\n\r\n"
      s.getOutputStream.write(req.getBytes(ISO_8859_1))
      s.getOutputStream.flush()
      val all    = new String(s.getInputStream.readAllBytes(), UTF_8)
      val status = all.split(" ", 3)(1).toInt
      val body   = all.indexOf("\r\n\r\n") match
        case -1 => ""
        case i  => all.substring(i + 4)
      (status, body)
    finally s.close()

/** A recorded provider request. */
final case class Seen(path: String, headers: Map[String, List[String]], body: String)

/** FAKE model provider on 127.0.0.1 (stands in for the Anthropic Messages API at `/v1/messages` and
  * the Voyage embeddings API at `/v1/embeddings`). `/v1/messages` answers from `script` while it
  * has entries, then from `fallback`; extra headers are sent with each scripted response.
  */
final class FakeProvider(
    fallback: Seen => (Int, String, List[(String, String)]) = _ => (500, "{}", Nil)
):
  val seen   = ConcurrentLinkedQueue[Seen]()
  val script = ConcurrentLinkedQueue[(Int, String, List[(String, String)])]()

  def push(status: Int, body: String, headers: (String, String)*): Unit =
    script.add((status, body, headers.toList))

  private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 16)
  server.createContext(
    "/",
    (ex: HttpExchange) =>
      try
        val body = new String(ex.getRequestBody.readAllBytes(), UTF_8)
        val hs   = ex.getRequestHeaders.asScala.toMap.map((k, v) =>
          k.toLowerCase(java.util.Locale.ROOT) -> v.asScala.toList
        )
        val s = Seen(ex.getRequestURI.getPath, hs, body)
        seen.add(s)
        val (code, out, extra) =
          if s.path.endsWith("/v1/embeddings") then (200, FakeProvider.embeddings(body), Nil)
          else Option(script.poll()).getOrElse(fallback(s))
        extra.foreach((k, v) => ex.getResponseHeaders.add(k, v))
        val bytes = out.getBytes(UTF_8)
        ex.getResponseHeaders.set("Content-Type", "application/json")
        ex.sendResponseHeaders(code, if bytes.isEmpty then -1 else bytes.length.toLong)
        if bytes.nonEmpty then ex.getResponseBody.write(bytes)
      finally ex.close()
  )
  server.start()

  def port: Int            = server.getAddress.getPort
  def endpoint: URI        = URI.create(s"http://127.0.0.1:$port/v1/messages")
  def messages: List[Seen] = seen.asScala.toList.filter(_.path.endsWith("/v1/messages"))
  def stop(): Unit         = server.stop(0)

object FakeProvider:
  /** 8-dimensional unit vectors, one per input text. */
  def embeddings(body: String): String =
    val n = ujson.read(body)("input").arr.size
    ujson.write(
      ujson.Obj(
        "data" -> ujson.Arr.from(
          (0 until n).map(i =>
            ujson.Obj("index" -> i, "embedding" -> ujson.Arr.from(Seq.fill(8)(ujson.Num(0.125))))
          )
        ),
        "usage" -> ujson.Obj("total_tokens" -> n)
      )
    )

  /** Answers like [[FakeModel]] would, deciding the prompt by the system text. */
  def scripted(model: FakeModel): Seen => (Int, String, List[(String, String)]) = s =>
    val j      = ujson.read(s.body)
    val system = j("system").str
    val prompt = if system == Prompts.Planner.text then Prompts.Planner.id else "synthesis"
    val req    = LlmRequest(
      j("model").str,
      prompt,
      "v",
      "0" * 64,
      "s",
      system,
      j("messages")(0)("content").str,
      j("max_tokens").num.toInt,
      1
    )
    model.complete(req) match
      case Right(LlmResponse(text, _, _)) =>
        val (c, b) = P13b.ok(text, 20, 10)
        (c, b, Nil)
      case Left(_) => (500, "{}", Nil)

  def using[A](f: FakeProvider => A): A =
    val p = FakeProvider()
    try f(p)
    finally p.stop()

/** FAKE DynamoDB (KeyValueStore port): conditional puts on an in-memory map. `failPuts` makes every
  * put on that table fail.
  */
final class MemKv(schemas: Map[String, TableSchema], failPuts: Set[String] = Set.empty)
    extends KeyValueStore:
  val data = mutable.Map.empty[(String, List[Attr]), Item]

  private def keyOf(table: String, item: Item): List[Attr] =
    val s = schemas(table)
    (s.partitionKey :: s.sortKey.toList).map(k => item.getOrElse(k, sys.error(s"missing key $k")))

  def put(table: String, item: Item, condition: Condition): Either[StoreFailure, Unit] =
    synchronized {
      if failPuts.contains(table) then Left(StoreFailure.Fatal("FAKE put failure"))
      else
        val k = (table, keyOf(table, item))
        if condition.holds(data.get(k)) then
          data(k) = item
          Right(())
        else Left(StoreFailure.ConditionFailed("FAKE condition failed"))
    }

  def get(table: String, key: Item): Either[StoreFailure, Option[Item]] =
    synchronized(Right(data.get((table, keyOf(table, key)))))

  def items(table: String): List[Item] =
    synchronized(data.collect { case ((t, _), i) if t == table => i }.toList)

object MemKv:
  def of(failPuts: Set[String] = Set.empty): MemKv = MemKv(
    Map(
      "example-evidence-bundle" -> DynamoSchemas.EvidenceBundle,
      "example-audit"           -> DynamoSchemas.Audit
    ),
    failPuts
  )

/** FAKE S3 (ObjectStore port). */
final class MemObjects extends ObjectStore:
  val objects = mutable.Map.empty[(String, String), Array[Byte]]
  def putIfAbsent(
      bucket: String,
      key: String,
      bytes: Array[Byte],
      meta: ObjectMeta
  ): Either[StoreFailure, PutResult] =
    Left(StoreFailure.Fatal("FAKE: the service never writes objects"))
  def head(bucket: String, key: String): Either[StoreFailure, Option[ObjectMeta]] = Right(None)
  def get(bucket: String, key: String): Either[StoreFailure, Option[Array[Byte]]] =
    Right(objects.get((bucket, key)))

/** FAKE S3 Vectors: no hits. */
object NoVectors extends VectorStore:
  def putVectors(b: String, i: String, v: Seq[VectorRecord]): Either[StoreFailure, Unit] =
    Left(StoreFailure.Fatal("FAKE: the service never writes vectors"))
  def query(
      b: String,
      i: String,
      v: Vector[Float],
      k: Int,
      f: Option[ujson.Value]
  ): Either[StoreFailure, List[VectorHit]] = Right(Nil)
