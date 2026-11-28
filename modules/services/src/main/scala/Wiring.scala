package scholarchain.services

import java.net.http.HttpClient
import java.nio.charset.StandardCharsets.UTF_8
import scholarchain.core.*
import scholarchain.core.Ids.RunId
import scholarchain.rag.*
import scholarchain.storage.*
import scholarchain.storage.aws.{
  AwsClients,
  AwsStorage,
  AwsWiring,
  DynamoKeyValueStore,
  S3ObjectStore,
  S3VectorsAdapter
}

/** The store ports the query-api needs. `graphReader` builds a read-only Neptune reader with the
  * given retry (one reader per consumer, so retries never multiply: see [[ServiceWiring]]).
  */
final case class ServicePorts(
    objects: ObjectStore,
    kv: KeyValueStore,
    vectors: VectorStore,
    graphReader: Retry => Either[String, GraphReader]
)

/** A [[GraphQueryPort]] over an existing read-only [[GraphReader]], so that the rag
  * [[GraphResearcherDirectory]] (whose only factory takes a port) can run on the reader that
  * storage exposes ([[AwsStorage.graphReader]]; the raw Neptune port is private to storage, F12).
  *
  * It accepts ONLY the exact text of a closed storage [[QueryTemplate]] and its parameters; any
  * other query text is refused Fatal, so it adds no query capability. The `limit` parameter that
  * the wrapping reader adds is dropped (the inner reader applies its own configured limit), and
  * non-object rows the inner reader dropped are passed on as `null` rows so that the wrapping
  * reader still counts them as invalid. Follow-up (rag-engineer): a reader-based factory of
  * [[GraphResearcherDirectory]] would make this shim unnecessary.
  */
final class ReaderQueryPort(inner: GraphReader) extends GraphQueryPort:
  private val byText = QueryTemplate.values.map(t => t.text -> t).toMap

  def execute(query: String, parametersJson: String): Either[StoreFailure, ujson.Value] =
    byText.get(query) match
      case None    => Left(StoreFailure.Fatal("query is not a closed storage template"))
      case Some(t) =>
        val params: Either[StoreFailure, Map[String, ParamValue]] =
          try
            ujson.read(parametersJson) match
              case o: ujson.Obj =>
                o.value.toList
                  .filterNot(_._1 == QueryTemplate.LimitParam)
                  .foldLeft[Either[StoreFailure, Map[String, ParamValue]]](Right(Map.empty)) {
                    case (Left(e), _)                  => Left(e)
                    case (Right(m), (k, ujson.Str(v))) => Right(m + (k -> ParamValue.Text(v)))
                    case (Right(m), (k, ujson.Num(v))) if v.isWhole =>
                      Right(m + (k -> ParamValue.Integer(v.toLong)))
                    case (Right(_), (k, _)) =>
                      Left(StoreFailure.Fatal(s"parameter $k is not a string or integer"))
                  }
              case _ => Left(StoreFailure.Fatal("parameters are not a JSON object"))
          catch
            case scala.util.control.NonFatal(_) =>
              Left(StoreFailure.Fatal("parameters are not JSON"))
        params.flatMap(p =>
          inner
            .readCounted(t, p)
            .map(g => ujson.Arr.from(g.rows ++ List.fill(g.nonObject)(ujson.Null)))
        )

/** The Graph-RAG runtime as the service's [[QueryEngine]], with live readiness and evidence bundle
  * persistence.
  *
  * Readiness: every `preflight` must pass on each `/readyz` (generation key present and budget
  * left, embedding key present and budget left); no provider request is made.
  *
  * Evidence bundles (traceability of an audit entry, which carries `bundleId`, to graph node and
  * edge IDs): after the runtime has answered (and audited), the answer's bundle, when it has one,
  * is converted to the core [[EvidenceBundle]] (`RagBundle.toCore`, provenance as in
  * `RagAnswer.toCore`) and put into the EvidenceBundle table ([[EvidenceBundles]]; immutable, an
  * identical re-put is an idempotent skip). Fail closed for an ANSWERED result: a bundle that
  * cannot be converted or stored withholds the answer (the engine throws, the service answers 502
  * `downstream_failure`), so no answered claim is released whose evidence cannot be traced. For an
  * abstained or refused result the failure is logged (class and step only) and the result is still
  * returned, since it presents nothing as fact. An ANSWERED result with NO bundle (or with no
  * bundle store) is withheld the same way (502 `downstream_failure`): an answer without a traceable
  * evidence bundle is never released (F3). Residual: the runtime writes its audit entry BEFORE this
  * step, so a withheld answer still has an audit entry (status `answered`) whose bundle may be
  * missing; the log line names the request ID.
  */
final class RuntimeEngine private[services] (
    run: (String, String) => RagAnswer,
    preflights: List[(String, () => Either[String, Unit])],
    bundles: Option[EvidenceBundles],
    input: Provenance,
    codeVersion: String,
    log: String => Unit
) extends QueryEngine:
  def this(
      rt: CollaborationRuntime,
      preflights: List[(String, () => Either[String, Unit])],
      bundles: Option[EvidenceBundles],
      input: Provenance,
      codeVersion: String,
      log: String => Unit
  ) =
    this((q: String, id: String) => rt.answer(q, id), preflights, bundles, input, codeVersion, log)

  def answer(question: String, queryId: String): RagAnswer =
    val a = run(question, queryId)
    if a != null then persistBundle(a)
    a

  private def persistBundle(a: RagAnswer): Unit =
    (bundles, a.bundle) match
      case (_, None) | (None, _) =>
        if a.status == AnswerStatus.Answered then
          log(s"requestId=${a.requestId} answered result has no persistable evidence bundle")
          throw RuntimeEngine.BundleNotPersisted()
      case (Some(store), Some(b)) =>
        val p = Provenance(
          input.datasetId,
          input.datasetVersion,
          codeVersion,
          a.provenance,
          s"audit:${a.requestId}"
        )
        val outcome = b.toCore(p) match
          case Left(es) => Left(s"bundle not convertible (${es.size} validation errors)")
          case Right(c) => store.put(c).left.map(f => s"bundle not stored (${kind(f)})")
        outcome.left.foreach { why =>
          log(s"requestId=${a.requestId} evidence bundle ${b.bundleId}: $why")
          if a.status == AnswerStatus.Answered then throw RuntimeEngine.BundleNotPersisted()
        }

  private def kind(f: StoreFailure): String = f match
    case _: StoreFailure.Retryable       => "retryable"
    case _: StoreFailure.Fatal           => "fatal"
    case _: StoreFailure.ConditionFailed => "conflict"

  def readiness: Either[String, Unit] =
    val failing = preflights.flatMap { (n, c) =>
      (try c()
      catch case scala.util.control.NonFatal(_) => Left("check failed")).left.toOption
        .map(_ => n)
    }
    Either.cond(failing.isEmpty, (), s"not ready: ${failing.mkString(", ")}")

object RuntimeEngine:
  /** Thrown to withhold an answered result whose evidence bundle was not persisted. */
  final class BundleNotPersisted
      extends RuntimeException("evidence bundle not persisted", null, false, false)

/** What [[ServiceWiring.build]] produced: the engine (real or unconfigured), the graph store (when
  * a reader and a graph run exist), and the reasons anything is missing (names and config paths
  * only, never a value or a key).
  */
final case class Wired(engine: QueryEngine, graph: Option[GraphStore], problems: List[String])

/** Production wiring of `query-api` from the core config contract, the services settings and the
  * process environment. Everything external is a parameter (`ports`, `http`, `env`, the clock), so
  * tests build it in process with fakes and no network; building it makes no network call (AWS
  * clients connect lazily, the model adapters only on a call).
  *
  * Assembly (any missing piece leaves the engine UNCONFIGURED, so `/readyz` is 503 and queries are
  * refused 503, and is listed in [[Wired.problems]]):
  *   - config: `ConfigLoader.storage`, `ConfigLoader.modelClients` (with the spend caps), and
  *     `ConfigLoader.auditTable` through rag's `DynamoAuditSink.fromConfig`;
  *   - graph run: `ServiceSettings.graphRunId`; its `neptune` load manifest is read from the data
  *     bucket (`S3Keys.graphLoadManifest`), must be for that run, and gives the `GraphRunContext`
  *     (windows, policy versions, input provenance);
  *   - code version: `SCHOLARCHAIN_CODE_VERSION` (a git commit, checked by `RuntimeConfig`);
  *   - generation: `Llms.fromSettings` (anthropic: [[AnthropicLlm]] with one per-process
  *     [[GenerationBudget]]; bedrock: [[FailClosedLlm]], never ready);
  *   - embedding: storage `Embedders.fromSettings` for `input_type=query`, wrapped in
  *     `CappedEmbedder` with one per-process `EmbedBudget` of `limits.maxEmbedTokens`;
  *   - graph: two read-only readers from `ports.graphReader`: the runtime's with `storage.retry.*`
  *     (rag does not retry graph reads itself), and the graph API's with ONE attempt (GraphService
  *     retries with `graphRetry` around it), so retries never multiply;
  *   - researcher directory: rag `GraphResearcherDirectory(port, neptune, retry, runId)` over
  *     [[ReaderQueryPort]] on the runtime reader, with one attempt (the inner reader retries);
  *   - semantic retrieval: rag `SemanticRetriever` over the vector and object stores;
  *   - evidence bundles: storage `EvidenceBundles` on `storage.table.evidenceBundle`.
  */
object ServiceWiring:
  val CodeVersionEnvVar: String = "SCHOLARCHAIN_CODE_VERSION"

  /** The AWS adapters (default credential chain). No Neptune writer or bulk loader is built. */
  def awsPorts(w: AwsWiring = AwsWiring()): StorageSettings => Either[String, ServicePorts] = s =>
    try
      Right(
        ServicePorts(
          S3ObjectStore(AwsClients.s3(s, w), s.awsAccountId),
          DynamoKeyValueStore(AwsClients.dynamo(s, w)),
          S3VectorsAdapter(AwsClients.s3vectors(s, w)),
          retry =>
            try AwsStorage.graphReader(s, retry, w)
            catch
              case scala.util.control.NonFatal(e) =>
                Left(s"graph reader could not be built (${e.getClass.getSimpleName})")
        )
      )
    catch
      case scala.util.control.NonFatal(e) =>
        Left(s"AWS clients could not be built (${e.getClass.getSimpleName})")

  private def paths(es: List[ValidationError]): String =
    es.map(_.path).distinct.sorted.mkString(", ")

  /** The `neptune` load manifest of `run`, checked to be for that run. */
  def graphRun(
      s: StorageSettings,
      objects: ObjectStore,
      retry: Retry,
      run: RunId
  ): Either[String, GraphRunContext] =
    val key = S3Keys(s.s3).graphLoadManifest(run, LoadTarget.Neptune)
    for
      bytes <- retry
        .run(objects.get(s.s3.dataBucket, key))
        .left
        .map(_ => s"graph run manifest $key unreadable")
        .flatMap(_.toRight(s"graph run manifest $key not found"))
      m <- LoadManifest
        .read(new String(bytes, UTF_8))
        .left
        .map(es => s"graph run manifest $key invalid (${es.size} errors)")
      _ <- Either.cond(
        m.runId.value == run.value,
        (),
        s"graph run manifest $key is for another run"
      )
      ctx <- GraphRunContext
        .fromManifest(m)
        .left
        .map(es => s"graph run manifest $key unusable: ${es.take(3).mkString("; ")}")
    yield ctx

  def build(
      settings: ServiceSettings,
      cfg: Either[List[ValidationError], ResolvedConfig],
      env: String => Option[String],
      ports: StorageSettings => Either[String, ServicePorts],
      clock: Clock = Clock.system,
      sleeper: Sleeper = Sleeper.thread,
      jitter: Jitter = Jitter.random(),
      http: Option[HttpClient] = None,
      log: String => Unit = _ => ()
  ): Wired =
    def unconfigured(problems: List[String], graph: Option[GraphStore] = None) =
      Wired(
        QueryEngine.unconfigured(s"not configured: ${problems.mkString("; ")}"),
        graph,
        problems
      )

    cfg match
      case Left(es)  => unconfigured(List(s"config invalid at ${paths(es)}"))
      case Right(rc) =>
        (ConfigLoader.storage(rc), ConfigLoader.modelClients(rc)) match
          case (Left(es), _) => unconfigured(List(s"storage config invalid at ${paths(es)}"))
          case (_, Left(es)) => unconfigured(List(s"model client config invalid at ${paths(es)}"))
          case (Right(s), Right(mc)) =>
            ports(s) match
              case Left(why) => unconfigured(List(why))
              case Right(p)  =>
                assemble(settings, rc, s, mc, p, env, clock, sleeper, jitter, http, log)

  private def assemble(
      settings: ServiceSettings,
      rc: ResolvedConfig,
      s: StorageSettings,
      mc: ModelClientSettings,
      p: ServicePorts,
      env: String => Option[String],
      clock: Clock,
      sleeper: Sleeper,
      jitter: Jitter,
      http: Option[HttpClient],
      log: String => Unit
  ): Wired =
    val retry    = Retry(s.retry, sleeper, jitter)
    val once     = Retry(RetrySettings(1, s.retry.baseBackoffMs), sleeper, jitter)
    val problems = List.newBuilder[String]
    def need[A](e: Either[String, A]): Option[A] =
      e.left.foreach(problems += _)
      e.toOption

    val run       = need(settings.graphRun.toRight("graph run not configured (graphRunId)"))
    val apiReader = need(p.graphReader(once))
    val graph     = for r <- apiReader; id <- run yield GraphStore.of(r, s.neptune, id)

    val rtReader = need(p.graphReader(retry))
    val ctx      = run.flatMap(id => need(graphRun(s, p.objects, retry, id)))
    val code     = need(
      env(CodeVersionEnvVar).map(_.trim).filter(_.nonEmpty).toRight(s"$CodeVersionEnvVar not set")
    )
    val audit = need(
      DynamoAuditSink
        .fromConfig(rc, p.kv, retry, clock)
        .left
        .map(es => s"audit config invalid at ${paths(es)}")
    )
    val llm = need(
      try
        Right(
          Llms.fromSettings(
            mc,
            env,
            GenerationBudget(mc.caps),
            s.retry.baseBackoffMs,
            sleeper,
            jitter,
            log,
            http
          )
        )
      catch case e: IllegalArgumentException => Left(s"generation adapter refused: ${e.getMessage}")
    )
    val embedder = CappedEmbedder(
      Embedders.fromSettings(
        mc,
        EmbedInputType.Query,
        env,
        s.retry.baseBackoffMs,
        sleeper,
        jitter,
        log,
        http
      ),
      EmbedBudget(mc.caps.maxEmbedTokens)
    )
    val bundles = EvidenceBundles(p.kv, s.dynamo.evidenceBundle, retry, clock)

    val engine: Either[String, QueryEngine] =
      (rtReader, run, ctx, code, audit, llm) match
        case (Some(reader), Some(id), Some(c), Some(cv), Some(sink), Some(model)) =>
          val rcfg = RuntimeConfig.fromSettings(
            RuntimeModels(mc.generationModelId),
            RagLimits.default,
            c,
            s.neptune,
            cv
          )
          if rcfg.errors.nonEmpty then
            Left(s"runtime config invalid: ${rcfg.errors.mkString("; ")}")
          else
            val directory = GraphResearcherDirectory(ReaderQueryPort(reader), s.neptune, once, id)
            val semantic  = SemanticSource.of(
              SemanticRetriever(
                s,
                p.vectors,
                p.objects,
                embedder,
                RetrievalRetryPolicy.default,
                sleeper,
                jitter,
                clock
              )
            )
            val rt =
              CollaborationRuntime(
                RuntimeDeps(model, reader, directory, semantic, sink, clock),
                rcfg
              )
            Right(
              RuntimeEngine(
                rt,
                List(
                  "generation" -> (() => model.preflight()),
                  "embedding"  -> (() => embedder.preflight().left.map(_.message))
                ),
                Some(bundles),
                c.input,
                cv,
                log
              )
            )
        case _ => Left("runtime incomplete")

    val ps = problems.result()
    engine match
      case Right(e)  => Wired(e, graph, ps)
      case Left(why) =>
        val all = if why == "runtime incomplete" then ps else ps :+ why
        Wired(QueryEngine.unconfigured(s"not configured: ${all.mkString("; ")}"), graph, all)
