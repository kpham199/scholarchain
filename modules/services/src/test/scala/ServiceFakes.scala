package scholarchain.services

import java.net.URI
import java.net.http.{HttpClient, HttpRequest, HttpResponse}
import java.time.Duration
import java.util.concurrent.atomic.AtomicInteger
import scala.collection.mutable
import scala.jdk.CollectionConverters.*
import scholarchain.core.*
import scholarchain.core.Ids.*
import scholarchain.rag.*
import scholarchain.storage.*

/** FAKES for the services tests. NOTHING here is real: no model, no Neptune, no S3 Vectors, no
  * DynamoDB, no audit store, no AWS call. The rag module's own test doubles (FakeLlm,
  * CollabFixture) are not on the services test classpath (the build has no `rag % "test->test"`
  * edge), so this file holds a small services-local fixture with the same shape.
  *
  *   - [[FakeModel]] stands in for the LLM port: a fixed plan, and synthesis claims built from the
  *     evidence it is given, plus optional claims that must NOT verify;
  *   - [[FakeGraph]] stands in for the storage `GraphReader` (Neptune): a handful of fixture rows;
  *   - [[FakeDirectory]], [[EmptySemantic]], [[MemoryAudit]], [[StepClock]], [[FailingClock]].
  */
object Fx:
  def ok[A](e: Either[List[ValidationError], A]): A = e.fold(es => sys.error(es.toString), identity)

  val provenance: Provenance = Provenance(
    "example-dataset",
    "2026-11-01",
    "0123abc4567def",
    Map("windows" -> "2020-2021"),
    "s3://example-data-bucket/graph/runs/x"
  )
  val runId: RunId         = RunId.compute("services-fixture-nonce", "spark-graph", provenance)
  val run: GraphRunContext =
    GraphRunContext(runId, "v1", "v1", 1, List("2018-2019", "2020-2021"), provenance)

  val alice: String = ok(ResearcherId.fromOrcid("0000-0002-1825-0097")).value
  val bruno: String = ResearcherId.fromIdentity(SourceType.Dblp, "Bruno Baker", "Bruno Baker").value
  val chen: String  = ResearcherId.fromIdentity(SourceType.Dblp, "Chen Cao", "Chen Cao").value
  val work1: String = ok(WorkId.fromDblpKey("conf/fixture/W1")).value
  val work2: String = ok(WorkId.fromDblpKey("conf/fixture/W2")).value
  val Window        = "2020-2021"
  val Breadth       = "How broad was Alice Archer's collaboration in 2020-2021?"
  val BreadthPlanJson =
    """{"operations":["coauthor_breadth"],"researcherNames":["Alice Archer"],"window":"2020-2021"}"""

  def edge(a: String, b: String): String =
    val (x, y) = ok(Ids.canonicalPair(ok(ResearcherId.parse(a)), ok(ResearcherId.parse(b))))
    ok(CoauthorEdgeId.of(x, y, ok(WindowLabel.parse(Window)), "v1")).value

  val neptune: NeptuneSettings = NeptuneSettings(
    "writer.example.invalid",
    "reader.example.invalid",
    8182,
    "arn:aws:iam::000000000000:role/fake-not-used",
    1000,
    50
  )

  /** A per-window vertex property written by the storage planner (`<column>__w<start>_<end>`). */
  private val WindowProperty = """.*__w\d{4}_\d{4}""".r

  /** A vertex property map as storage writes it for the CURRENT run: the vertex `loadRunId`, and a
    * `P__loadRunId` stamp (`GraphRunStamps.propertyStamp`) next to every non-null per-window
    * property `P`.
    */
  def vertex(id: String, name: String, extra: (String, ujson.Value)*): ujson.Obj =
    val stamps = extra.toList.collect {
      case (k, v) if WindowProperty.matches(k) && v != ujson.Null =>
        GraphRunStamps.propertyStamp(k) -> (ujson.Str(runId.value): ujson.Value)
    }
    ujson.Obj.from(
      List[(String, ujson.Value)]("displayName" -> name, "loadRunId" -> runId.value) ++ extra ++
        stamps
    )

  val aliceProps: ujson.Obj = vertex(
    alice,
    "Alice Archer",
    "c_r__w2020_2021" -> 3,
    "p_r__w2020_2021" -> 2,
    "w_r__w2020_2021" -> 4,
    "a_r__w2020_2021" -> 3.5
  )

  def coauthorRow(from: String, to: String, works: List[String]): ujson.Obj = ujson.Obj(
    "coauthorId"             -> to,
    "edgeId"                 -> edge(from, to),
    "window"                 -> Window,
    "jointPublicationCount"  -> works.size,
    "firstCollaborationYear" -> 2020,
    "lastCollaborationYear"  -> 2021,
    "evidenceWorkIds"        -> ujson.Arr.from(works.map(ujson.Str(_)))
  )

  /** Graph: Alice coauthored W1 with Bruno and W2 with Chen; Bruno and Chen coauthored W1. */
  def graph(): FakeGraph = FakeGraph(
    researchers = Map(
      alice -> aliceProps,
      bruno -> vertex(bruno, "Bruno Baker"),
      chen  -> vertex(chen, "Chen Cao")
    ),
    works = Map(
      work1 -> ujson.Obj("title" -> "Fixture Work One", "year" -> 2020, "loadRunId" -> runId.value)
    ),
    coauthors = Map(
      alice -> List(coauthorRow(alice, bruno, List(work1)), coauthorRow(alice, chen, List(work2))),
      bruno -> List(coauthorRow(bruno, alice, List(work1)), coauthorRow(bruno, chen, List(work1))),
      chen  -> List(coauthorRow(chen, alice, List(work2)), coauthorRow(chen, bruno, List(work1)))
    ),
    worksOf = Map(
      alice -> List(
        ujson.Obj(
          "workId" -> work1,
          "title"  -> "Fixture Work One",
          "year"   -> 2020,
          "edgeId" -> "gre:fake-authored-1"
        )
      )
    )
  )

  def directory(): FakeDirectory = FakeDirectory(
    Map(
      Names.normalize("Alice Archer") -> List(
        DirectoryEntry(alice, "Alice Archer", Nil, List(alice), Some(0.95), Some(0L), Some(0L))
      )
    )
  )

  /** The REAL Phase 9 runtime over fakes. */
  def runtime(
      llm: LlmPort = FakeModel(),
      graph: GraphReader = Fx.graph(),
      directory: ResearcherDirectory = Fx.directory(),
      audit: MemoryAudit = MemoryAudit(),
      clock: Clock = StepClock()
  ): CollaborationRuntime =
    val cfg = RuntimeConfig.fromSettings(
      RuntimeModels("fake-model-not-a-model"),
      RagLimits.default,
      run,
      neptune,
      "0123abc"
    )
    new CollaborationRuntime(RuntimeDeps(llm, graph, directory, EmptySemantic, audit, clock), cfg)

/** FAKE model. Planner: a fixed plan. Synthesis: one claim per primary non-identity graph fact,
  * restating its stored value with marker wording (`zebrawording`) the client must never see, plus
  * `extra` claims (built from the bundle) that must not verify.
  */
final class FakeModel(
    plan: String = Fx.BreadthPlanJson,
    extra: ujson.Obj => List[ujson.Obj] = _ => Nil
) extends LlmPort:
  val calls                                                    = AtomicInteger()
  def complete(r: LlmRequest): Either[LlmFailure, LlmResponse] =
    calls.incrementAndGet()
    if r.promptId == Prompts.Planner.id then Right(LlmResponse(plan, Some(10), Some(5)))
    else
      val bundle = ujson.read(r.untrustedData)("bundle").obj
      val facts  = bundle("graphEvidence").arr.toList.collect {
        case g: ujson.Obj
            if g("type").str != "identity" && g("value") != ujson.Null && g(
              "role"
            ).str == "primary" =>
          g
      }
      val claims = facts.zipWithIndex.map { (g, i) =>
        ujson.Obj(
          "claimId"     -> s"zebraclaim$i",
          "type"        -> g("type"),
          "text"        -> s"zebrawording ${g("value").str}",
          "subjectIds"  -> g("subjectIds"),
          "attribute"   -> g("attribute"),
          "value"       -> g("value"),
          "window"      -> g("window"),
          "evidenceIds" -> ujson.Arr(g("id"))
        )
      }
      Right(
        LlmResponse(
          ujson.write(ujson.Obj("claims" -> ujson.Arr.from(claims ++ extra(ujson.Obj(bundle))))),
          Some(100),
          Some(50)
        )
      )

object FakeModel:
  /** Claims that must NOT verify: an UNSUPPORTED one (cites evidence not in the bundle) and a
    * PARTIALLY_SUPPORTED one (right value and citation, but its text states a number that is not in
    * the evidence).
    */
  def withRejectedClaims(): FakeModel = FakeModel(extra = bundle => {
    val breadth = bundle("graphEvidence").arr.find(_("attribute").str == "distinct_coauthors").get
    List(
      ujson.Obj(
        "claimId"     -> "zebrabad",
        "type"        -> "metric",
        "text"        -> "unverifiedmarker claim",
        "subjectIds"  -> ujson.Arr(Fx.alice),
        "attribute"   -> "distinct_coauthors",
        "value"       -> "99",
        "window"      -> Fx.Window,
        "evidenceIds" -> ujson.Arr("G99")
      ),
      ujson.Obj(
        "claimId"     -> "zebrapartial",
        "type"        -> "metric",
        "text"        -> s"partialmarker ${breadth("value").str} and 77",
        "subjectIds"  -> breadth("subjectIds"),
        "attribute"   -> "distinct_coauthors",
        "value"       -> breadth("value"),
        "window"      -> breadth("window"),
        "evidenceIds" -> ujson.Arr(breadth("id"))
      )
    )
  })

/** FAKE graph store (stands in for Neptune behind the storage GraphReader port). Since Phase 11b
  * every returned row carries the storage run-stamp columns of its template
  * (`QueryTemplate.runStamps`), stamped with the fixture run `Fx.runId` as the loader writes them
  * for the current run. A stamp column a fixture row already sets is kept as given.
  */
final class FakeGraph(
    researchers: Map[String, ujson.Obj] = Map.empty,
    works: Map[String, ujson.Obj] = Map.empty,
    coauthors: Map[String, List[ujson.Obj]] = Map.empty,
    worksOf: Map[String, List[ujson.Obj]] = Map.empty,
    delayMs: Long = 0,
    failures: mutable.Queue[StoreFailure] = mutable.Queue.empty,
    affiliations: Map[String, List[ujson.Obj]] = Map.empty,
    // true: the delay is a plain Thread.sleep, so a cancel interrupts it and the read THROWS
    // InterruptedException; false: the delay ignores interrupts (a call that cannot be cancelled)
    interruptible: Boolean = false
) extends GraphReader:
  val calls = AtomicInteger()

  def read(
      template: QueryTemplate,
      params: Map[String, ParamValue]
  ): Either[StoreFailure, List[ujson.Obj]] =
    calls.incrementAndGet()
    if interruptible then Thread.sleep(delayMs)
    else
      val end = System.currentTimeMillis() + delayMs
      while System.currentTimeMillis() < end do
        try Thread.sleep(math.max(1L, end - System.currentTimeMillis()))
        catch case _: InterruptedException => ()
    val p = params.collect { case (k, ParamValue.Text(v)) => k -> v }
    def stamped(row: ujson.Obj): ujson.Obj =
      val missing = template.runStamps.filterNot(row.value.contains)
      ujson.Obj.from(row.value.toList ++ missing.map(c => c -> ujson.Str(Fx.runId.value)))
    failures.synchronized(if failures.nonEmpty then Some(failures.dequeue()) else None) match
      case Some(f) => Left(f)
      case None    =>
        Right((template match
          case QueryTemplate.ResearcherById =>
            researchers
              .get(p("researcherId"))
              .map(props =>
                ujson.Obj(
                  "researcher" -> ujson.Obj("~id" -> p("researcherId"), "~properties" -> props)
                )
              )
              .toList
          case QueryTemplate.WorkById =>
            works
              .get(p("workId"))
              .map(props =>
                ujson.Obj("work" -> ujson.Obj("~id" -> p("workId"), "~properties" -> props))
              )
              .toList
          case QueryTemplate.CoauthorsOf       => coauthors.getOrElse(p("researcherId"), Nil)
          case QueryTemplate.CoauthorsInWindow =>
            coauthors.getOrElse(p("researcherId"), Nil).filter(_("window").str == p("window"))
          case QueryTemplate.WorksOf        => worksOf.getOrElse(p("researcherId"), Nil)
          case QueryTemplate.AffiliationsOf => affiliations.getOrElse(p("researcherId"), Nil)
          case _                            => Nil
        ).map(stamped))

/** FAKE researcher directory (entity-resolution name lookup). */
final class FakeDirectory(entries: Map[String, List[DirectoryEntry]]) extends ResearcherDirectory:
  def byName(normalizedName: String, limit: Int): Either[StoreFailure, List[DirectoryEntry]] =
    Right(entries.getOrElse(normalizedName, Nil).take(limit))

/** FAKE semantic retrieval: no descriptions. */
object EmptySemantic extends SemanticSource:
  def retrieve(q: SemanticQuery): Either[List[String], RetrievalResult] =
    Right(RetrievalResult(Nil, Nil, Map.empty))

/** FAKE append-only audit store. */
final class MemoryAudit(fail: Boolean = false) extends AuditSink:
  val records = mutable.ListBuffer.empty[AuditRecord]
  def persist(record: AuditRecord): Either[StoreFailure, Unit] = synchronized {
    if fail then Left(StoreFailure.Fatal("FAKE audit store unavailable"))
    else
      records += record
      Right(())
  }

/** FAKE clock: every reading advances by `step` ms. */
final class StepClock(step: Long = 1) extends Clock:
  private var t               = 1700000000000L
  def nowMillis(): Long       = synchronized { t += step; t }
  def advance(ms: Long): Unit = synchronized { t += ms }

/** FAKE clock that always fails. */
object FailingClock extends Clock:
  def nowMillis(): Long = throw new IllegalStateException("FAKE clock failure")

/** STUB engine for route tests: returns whatever `f` builds, counting calls. */
final class StubEngine(f: (String, String) => RagAnswer) extends QueryEngine:
  val calls                                                = AtomicInteger()
  def answer(question: String, queryId: String): RagAnswer =
    calls.incrementAndGet()
    f(question, queryId)
  def readiness: Either[String, Unit] = Right(())

/** Hand-built runtime answers for stub engines. */
object Answers:
  val RuntimeTextMarker = "RUNTIME-COMPOSED-TEXT-MARKER"
  val ModelTextMarker   = "MODEL-WORDING-MARKER"
  val ReasonMarker      = "VERIFIER-REASON-MARKER"
  val DetailMarker      = "RUNTIME-DETAIL-MARKER"

  /** A claim whose text is model wording; whether it verifies is up to the caller. */
  def claim(v: Verdict, id: String = "modelclaim1"): VerifiedClaim =
    VerifiedClaim(
      DraftClaim(
        id,
        ClaimType.Metric,
        s"$ModelTextMarker text",
        List(Fx.alice),
        "distinct_coauthors",
        Some("3"),
        Some(Fx.Window),
        List("G1")
      ),
      v,
      List(s"$ReasonMarker why"),
      if v == Verdict.Verified then List("G1") else Nil
    )

  def make(
      status: AnswerStatus,
      abstentions: List[Abstention] = Nil,
      claims: List[VerifiedClaim] = Nil,
      latencyMs: Long = 7,
      queryId: String = "q-unset",
      bundle: Option[RagBundle] = None
  ): RagAnswer =
    RagAnswer(
      queryId,
      status,
      RuntimeTextMarker,
      claims,
      abstentions,
      Nil,
      Nil,
      None,
      bundle,
      Nil,
      Nil,
      latencyMs,
      "0" * 64,
      Map("verifier.version" -> "claim-verifier-v2"),
      AuditRecord(queryId, "0" * 64, status, ujson.Obj())
    )

  def abstained(code: String): RagAnswer =
    make(AnswerStatus.Abstained, List(Abstention(code, s"$DetailMarker $code")))

/** A response from the in-process server. */
final case class Resp(status: Int, headers: Map[String, List[String]], body: String):
  def json: ujson.Value                 = ujson.read(body)
  def header(n: String): Option[String] =
    headers.get(n.toLowerCase(java.util.Locale.ROOT)).flatMap(_.headOption)
  def errorCode: String = json("error")("code").str

/** In-process server on 127.0.0.1, port 0, with a loopback HTTP client. */
final class Harness(val app: Application):
  private val client =
    HttpClient
      .newBuilder()
      .version(HttpClient.Version.HTTP_1_1)
      .connectTimeout(Duration.ofSeconds(5))
      .build()

  def uri(path: String): URI = URI.create(s"http://127.0.0.1:${app.port}$path")

  def send(b: HttpRequest.Builder): Resp =
    val r =
      client.send(b.timeout(Duration.ofSeconds(30)).build(), HttpResponse.BodyHandlers.ofString())
    Resp(
      r.statusCode(),
      r.headers()
        .map()
        .asScala
        .toMap
        .map((k, v) => k.toLowerCase(java.util.Locale.ROOT) -> v.asScala.toList),
      r.body()
    )

  def get(path: String, headers: (String, String)*): Resp =
    val b = HttpRequest.newBuilder(uri(path)).GET()
    headers.foreach((k, v) => b.header(k, v))
    send(b)

  def post(path: String, body: String, headers: (String, String)*): Resp =
    val b = HttpRequest.newBuilder(uri(path)).POST(HttpRequest.BodyPublishers.ofString(body))
    headers.foreach((k, v) => b.header(k, v))
    send(b)

  def query(body: String, headers: (String, String)*): Resp =
    post("/v1/query", body, (Seq(Harness.Auth, Harness.Json) ++ headers)*)

  def ask(question: String, mode: String = "sync", headers: Seq[(String, String)] = Nil): Resp =
    query(ujson.write(ujson.Obj("question" -> question, "mode" -> mode)), headers*)

  /** Polls a job until it is terminal (bounded). */
  def awaitJob(jobId: String, maxMs: Long = 10000): ujson.Value =
    val end = System.currentTimeMillis() + maxMs
    var j   = get(s"/v1/jobs/$jobId", Harness.Auth).json
    while !Set("succeeded", "failed").contains(j("state").str) && System.currentTimeMillis() < end
    do
      Thread.sleep(20)
      j = get(s"/v1/jobs/$jobId", Harness.Auth).json
    j

object Harness:
  /** A DUMMY test token: not a secret, used only against the loopback test server. */
  val Token = "test-only-dummy-token-0123456789"
  val Auth  = "Authorization" -> s"Bearer $Token"
  val Json  = "Content-Type"  -> "application/json"

  val settings: ServiceSettings = ServiceSettings(
    bindHost = "127.0.0.1",
    port = 0,
    requestThreads = 8,
    probeReserveThreads = 2,
    maxSyncWaits = 4,
    requestQueueCapacity = 16,
    jobThreads = 2,
    jobQueueCapacity = 8,
    graphThreads = 2,
    graphQueueCapacity = 8,
    maxBodyBytes = 1024,
    syncQueryTimeoutMs = 5000,
    asyncJobTimeoutMs = 10000,
    graphTimeoutMs = 2000,
    breakerFailureThreshold = 3,
    breakerOpenMs = 60000,
    // the graph API is OFF by default (GraphSwitchSpec covers that); these suites exercise it
    graphApiEnabled = true
  )

  def withApp[A](
      engine: QueryEngine,
      graph: Option[GraphReader] = Some(Fx.graph()),
      settings: ServiceSettings = settings,
      token: Option[String] = Some(Token),
      clock: Clock = Clock.system,
      sleeper: Sleeper = _ => (),
      neptune: NeptuneSettings = Fx.neptune
  )(f: Harness => A): A =
    val app = Application(
      settings,
      engine,
      graph.map(GraphStore.of(_, neptune, Fx.runId)),
      Authenticator(settings.auth, () => token),
      clock,
      sleeper,
      () => 0.0
    )
    app.start()
    try f(Harness(app))
    finally app.stop(0)
