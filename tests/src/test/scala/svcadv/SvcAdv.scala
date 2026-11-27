package scholarchain.adversarial.svcadv

import java.io.{ByteArrayOutputStream, InputStream}
import java.net.{InetSocketAddress, Socket, SocketTimeoutException}
import java.nio.charset.StandardCharsets.{ISO_8859_1, UTF_8}
import java.util.concurrent.{CountDownLatch, TimeUnit}
import java.util.concurrent.atomic.AtomicInteger
import java.util.logging.{Handler, Level, LogRecord, Logger}
import scala.collection.mutable
import scholarchain.core.NeptuneSettings
import scholarchain.core.Ids.{ResearcherId, RunId}
import scholarchain.rag.*
import scholarchain.services.*
import scholarchain.storage.{Clock, GraphReader, ParamValue, QueryTemplate, StoreFailure}

/** Shared harness and FAKES for the Phase 10 service-layer adversarial suites (test-engineer).
  *
  * NOTHING HERE IS REAL. The services module's own test fakes (`ServiceFakes.scala`) are in its
  * test scope, which the `tests` project cannot see (no `test->test` edge), so this file has its
  * own, built only over the public services ports:
  *
  *   - [[StubEngine]]: FAKE `QueryEngine` (stands in for the Phase 9 runtime) that returns
  *     hand-built [[RagAnswer]]s and records every question it receives; it can block on a latch;
  *   - [[Answers]]: hand-built runtime answers, with marker strings that must never reach a client;
  *   - [[NodeGraph]]: FAKE storage `GraphReader` (stands in for Neptune) with one researcher node;
  *   - [[Raw]]: a raw-socket HTTP/1.1 client on 127.0.0.1, so the tests control every byte (lying
  *     Content-Length, chunked bodies, CR in headers, unknown methods, raw paths);
  *   - [[LogCapture]]: a java.util.logging handler on `scholarchain.services`.
  *
  * The server is the REAL services `Application` on 127.0.0.1, port 0. No AWS, no network beyond
  * loopback, no model. Query and job IDs come from counters, so they are deterministic.
  */
object SvcAdv:
  /** A DUMMY token, not a secret: it exists only for the loopback test server. */
  val Token = "adv-dummy-token-not-a-secret-0042"

  val settings: ServiceSettings = ServiceSettings(
    bindHost = "127.0.0.1",
    port = 0,
    requestThreads = 6,
    probeReserveThreads = 2,
    maxSyncWaits = 3,
    requestQueueCapacity = 64,
    jobThreads = 3,
    jobQueueCapacity = 64,
    graphThreads = 2,
    graphQueueCapacity = 8,
    maxBodyBytes = 1024,
    syncQueryTimeoutMs = 3000,
    asyncJobTimeoutMs = 3000,
    graphTimeoutMs = 1000,
    breakerFailureThreshold = 1000,
    breakerOpenMs = 60000
  )

  /** The same settings with the graph exploration API switched ON (it is OFF by default, Phase 13b
    * step 5). Every test that exercises a `/v1/graph` route uses these.
    */
  val graphOn: ServiceSettings = settings.copy(graphApiEnabled = true)

  /** The graph run the test service serves, and an EARLIER run whose leftovers an upsert-only
    * loader keeps in Neptune (Phase 11b N1).
    */
  val servedRun: RunId    = RunId.parse("run:" + "5e" * 32).toOption.get
  val foreignRun: String  = "run:" + "0" * 64
  val servedStamp: String = servedRun.value

  val neptune: NeptuneSettings = NeptuneSettings(
    "writer.example.invalid",
    "reader.example.invalid",
    8182,
    "arn:aws:iam::000000000000:role/fake-not-used",
    1000,
    50
  )

  val alice: String = ResearcherId.fromOrcid("0000-0002-1825-0097").toOption.get.value

  /** Deterministic ID sources in the services' own formats. */
  final class Ids:
    private val q       = AtomicInteger()
    private val j       = AtomicInteger()
    def query(): String = f"q-${q.incrementAndGet()}%032x"
    def job(): String   = f"job-${j.incrementAndGet()}%032x"

  def app(
      engine: QueryEngine,
      s: ServiceSettings = settings,
      graph: Option[GraphReader] = Some(NodeGraph()),
      token: Option[String] = Some(Token),
      clock: Clock = Clock.system,
      storeOf: GraphReader => GraphStore = GraphStore.of(_, neptune, servedRun)
  ): Application =
    val ids = Ids()
    Application(
      s,
      engine,
      graph.map(storeOf),
      Authenticator(s.auth, () => token),
      clock,
      _ => (),
      () => 0.0,
      () => ids.query(),
      () => ids.job()
    )

  /** Runs `f` against a started app and always stops it. */
  def withApp[A](
      engine: QueryEngine,
      s: ServiceSettings = settings,
      graph: Option[GraphReader] = Some(NodeGraph()),
      token: Option[String] = Some(Token),
      storeOf: GraphReader => GraphStore = GraphStore.of(_, neptune, servedRun)
  )(f: Application => A): A =
    val a = app(engine, s, graph, token, storeOf = storeOf)
    a.start()
    try f(a)
    finally a.stop(0)

  val AuthH: (String, String) = "Authorization" -> s"Bearer $Token"
  val JsonH: (String, String) = "Content-Type"  -> "application/json"

  def q(question: String, mode: String = "sync"): String =
    ujson.write(ujson.Obj("question" -> question, "mode" -> mode))

  /** Things a response must never contain: internals, stack traces, the token. */
  val Leaks: List[String] = List(
    "scholarchain.services",
    "scholarchain.rag",
    "Exception",
    "\tat ",
    ".scala",
    "java.",
    "C:\\",
    "/home/",
    "/Users/",
    Token
  )

  def leaked(s: String): List[String] = Leaks.filter(s.contains)

  /** Polls `cond` until it holds or `maxMs` pass; the final value of `cond`. */
  def waitUntil(maxMs: Long)(cond: => Boolean): Boolean =
    val end = System.nanoTime() + maxMs * 1000000L
    while !cond && System.nanoTime() < end do Thread.sleep(5)
    cond

  /** The character with this code point (keeps non-ASCII test input visible in the source). */
  def u(codePoint: Int): String = new String(Character.toChars(codePoint))

/** FAKE query engine: answers with `f(question, queryId)`, recording every question. When `gate` is
  * set, each call first waits for it (ignoring interrupts, like a call that cannot be cancelled),
  * at most `maxWaitMs`.
  */
final class StubEngine(
    f: (String, String) => RagAnswer = (_, id) => Answers.abstained(AbstainCodes.NoEvidence, id),
    gate: Option[CountDownLatch] = None,
    maxWaitMs: Long = 5000
) extends QueryEngine:
  val calls                                                = AtomicInteger()
  val started                                              = AtomicInteger()
  val questions                                            = mutable.ListBuffer.empty[String]
  def answer(question: String, queryId: String): RagAnswer =
    started.incrementAndGet()
    gate.foreach { g =>
      val end  = System.nanoTime() + maxWaitMs * 1000000L
      var done = false
      while !done && System.nanoTime() < end do
        try
          done = g.await(math.max(1L, (end - System.nanoTime()) / 1000000L), TimeUnit.MILLISECONDS)
        catch case _: InterruptedException => ()
    }
    calls.incrementAndGet()
    questions.synchronized(questions += question)
    f(question, queryId)
  def readiness: Either[String, Unit] = Right(())
  def seen: List[String]              = questions.synchronized(questions.toList)

/** Hand-built runtime answers. The markers stand for text that must NEVER reach a client. */
object Answers:
  val RuntimeTextMarker     = "ADV-RUNTIME-TEXT-MARKER"
  val ModelTextMarker       = "ADV-MODEL-WORDING-MARKER"
  val ReasonMarker          = "ADV-VERIFIER-REASON-MARKER"
  val DetailMarker          = "ADV-DETAIL-MARKER"
  val Markers: List[String] = List(RuntimeTextMarker, ModelTextMarker, ReasonMarker, DetailMarker)

  def claim(v: Verdict, id: String = "advclaim1"): VerifiedClaim =
    VerifiedClaim(
      DraftClaim(
        id,
        ClaimType.Metric,
        s"$ModelTextMarker text",
        List(SvcAdv.alice),
        "distinct_coauthors",
        Some("3"),
        Some("2020-2021"),
        List("G1")
      ),
      v,
      List(s"$ReasonMarker why"),
      if v == Verdict.Verified then List("G1") else Nil
    )

  def make(
      status: AnswerStatus,
      queryId: String,
      abstentions: List[Abstention] = Nil,
      claims: List[VerifiedClaim] = Nil,
      latencyMs: Long = 7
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
      None,
      Nil,
      Nil,
      latencyMs,
      "0" * 64,
      Map("verifier.version" -> "claim-verifier-v2"),
      AuditRecord(queryId, "0" * 64, status, ujson.Obj())
    )

  def abstained(code: String, queryId: String): RagAnswer =
    make(AnswerStatus.Abstained, queryId, List(Abstention(code, s"$DetailMarker $code")))

  def answered(queryId: String, latencyMs: Long = 7): RagAnswer =
    make(
      AnswerStatus.Answered,
      queryId,
      claims = List(claim(Verdict.Verified, "c1"), claim(Verdict.Unsupported, "c2")),
      latencyMs = latencyMs
    )

/** FAKE graph store (stands in for Neptune behind the storage `GraphReader` port): one researcher
  * node, no edges, stamped with the served graph run ([[SvcAdv.servedRun]]) as the storage planner
  * stamps it (vertex `loadRunId` and the row column `researcherLoadRunId`). Records every parameter
  * value it is asked for.
  */
final class NodeGraph extends GraphReader:
  val asked = mutable.ListBuffer.empty[String]
  def read(
      template: QueryTemplate,
      params: Map[String, ParamValue]
  ): Either[StoreFailure, List[ujson.Obj]] =
    val p = params.collect { case (k, ParamValue.Text(v)) => k -> v }
    asked.synchronized(asked ++= p.values)
    template match
      case QueryTemplate.ResearcherById if p.get("researcherId").contains(SvcAdv.alice) =>
        Right(
          List(
            ujson.Obj(
              "researcher" -> ujson.Obj(
                "~id"         -> SvcAdv.alice,
                "~properties" -> ujson.Obj(
                  "displayName" -> "Alice Archer",
                  "loadRunId"   -> SvcAdv.servedStamp
                )
              ),
              "researcherLoadRunId" -> SvcAdv.servedStamp
            )
          )
        )
      case _ => Right(Nil)

/** FAKE Neptune after two loads (an upsert-only loader keeps the earlier run's elements). Served
  * run R2 = [[SvcAdv.servedRun]], earlier run R1 = [[SvcAdv.foreignRun]].
  *
  *   - `alice` (stamped `aliceStamp`, R2 by default) carries a current per-window property
  *     `p_r__w2020_2021` = 3 (stamped R2), a STALE one `c_r__w2020_2021` = 424242 (stamped R1) and
  *     a per-window `componentId__w2020_2021` = "STALE-COMPONENT-MARKER" with no stamp at all (so
  *     not of R2);
  *   - `carol` is a current coauthor (edge and vertex R2);
  *   - `bob` exists ONLY in R1 ("Bob Stale-Run"), and his edge to alice is R1;
  *   - `dave` is R1 while his edge to alice is stamped R2 (a half-stale row).
  */
final class TwoRunGraph(aliceStamp: String = SvcAdv.servedStamp) extends GraphReader:
  import scholarchain.core.{Ids as CoreIds, SourceType, TimeWindow}
  import scholarchain.core.Ids.{CoauthorEdgeId, WorkId}
  val asked = mutable.ListBuffer.empty[(QueryTemplate, Map[String, String])]

  private def rid(n: String) = ResearcherId.fromIdentity(SourceType.Dblp, n, n).value
  val carol: String          = rid("Carol Current")
  val bob: String            = rid("Bob Stale-Run")
  val dave: String           = rid("Dave Half-Stale")
  val work: String           = WorkId.fromDblpKey("conf/svcadv/W1").toOption.get.value

  def edgeId(other: String): String =
    val a      = ResearcherId.parse(SvcAdv.alice).toOption.get
    val b      = ResearcherId.parse(other).toOption.get
    val (x, y) = CoreIds.canonicalPair(a, b).toOption.get
    CoauthorEdgeId.of(x, y, TimeWindow(2020, 2021), "v1").toOption.get.value

  private val names = Map(
    SvcAdv.alice -> ("Alice Archer", aliceStamp),
    carol        -> ("Carol Current", SvcAdv.servedStamp),
    bob          -> ("Bob Stale-Run", SvcAdv.foreignRun),
    dave         -> ("Dave Half-Stale", SvcAdv.foreignRun)
  )

  private def vertex(id: String): ujson.Obj =
    val (name, stamp)                      = names(id)
    val extra: List[(String, ujson.Value)] =
      if id == SvcAdv.alice then
        List(
          "p_r__w2020_2021"            -> ujson.Num(3),
          "p_r__w2020_2021__loadRunId" -> ujson.Str(SvcAdv.servedStamp),
          "c_r__w2020_2021"            -> ujson.Num(424242),
          "c_r__w2020_2021__loadRunId" -> ujson.Str(SvcAdv.foreignRun),
          "componentId__w2020_2021"    -> ujson.Str("STALE-COMPONENT-MARKER")
        )
      else Nil
    ujson.Obj(
      "researcher" -> ujson.Obj(
        "~id"         -> id,
        "~properties" -> ujson.Obj.from(
          List("displayName" -> ujson.Str(name), "loadRunId" -> ujson.Str(stamp)) ++ extra
        )
      ),
      "researcherLoadRunId" -> stamp
    )

  private def co(other: String, edgeStamp: String): ujson.Obj = ujson.Obj(
    "coauthorId"             -> other,
    "edgeId"                 -> edgeId(other),
    "window"                 -> "2020-2021",
    "jointPublicationCount"  -> 1,
    "firstCollaborationYear" -> 2020,
    "lastCollaborationYear"  -> 2020,
    "evidenceWorkIds"        -> ujson.write(ujson.Arr(work)),
    "edgeLoadRunId"          -> edgeStamp,
    "researcherLoadRunId"    -> aliceStamp,
    "coauthorLoadRunId"      -> names(other)._2
  )

  def read(
      template: QueryTemplate,
      params: Map[String, ParamValue]
  ): Either[StoreFailure, List[ujson.Obj]] =
    val p = params.collect { case (k, ParamValue.Text(v)) => k -> v }
    asked.synchronized(asked += (template -> p))
    template match
      case QueryTemplate.ResearcherById =>
        Right(p.get("researcherId").filter(names.contains).map(vertex).toList)
      case QueryTemplate.CoauthorsOf | QueryTemplate.CoauthorsInWindow
          if p.get("researcherId").contains(SvcAdv.alice) =>
        Right(
          List(
            co(carol, SvcAdv.servedStamp),
            co(bob, SvcAdv.foreignRun),
            co(dave, SvcAdv.servedStamp)
          )
        )
      case _ => Right(Nil)

/** One raw HTTP response. Header names are lower-cased. */
final case class RawResp(status: Int, headers: List[(String, String)], body: String):
  def header(n: String): List[String] =
    headers.filter(_._1 == n.toLowerCase(java.util.Locale.ROOT)).map(_._2)
  def json: ujson.Value = ujson.read(body)
  def code: String      = json("error")("code").str

/** What a raw exchange produced: the responses parsed in order, whether the server closed the
  * connection, and whether the read timed out first.
  */
final case class RawResult(responses: List[RawResp], closed: Boolean, timedOut: Boolean):
  def only: RawResp =
    assert(responses.size == 1, s"expected one response, got ${responses.size}: $this")
    responses.head
  def first: Option[RawResp] = responses.headOption

/** Raw HTTP/1.1 over a loopback socket. */
object Raw:
  def request(
      method: String,
      path: String,
      headers: Seq[(String, String)] = Nil,
      body: Array[Byte] = Array.emptyByteArray,
      contentLength: Option[String] = None,
      close: Boolean = true
  ): Array[Byte] =
    val cl =
      contentLength
        .orElse(Option.when(body.nonEmpty)(body.length.toString))
        .toList
        .map("Content-Length" -> _)
    val all =
      (("Host" -> "127.0.0.1") +: headers) ++ cl ++ (if close then Seq("Connection" -> "close")
                                                     else Nil)
    val head = s"$method $path HTTP/1.1\r\n" + all.map((k, v) => s"$k: $v\r\n").mkString + "\r\n"
    head.getBytes(ISO_8859_1) ++ body

  def json(
      method: String,
      path: String,
      body: String,
      headers: Seq[(String, String)] = Seq(SvcAdv.AuthH, SvcAdv.JsonH)
  ): Array[Byte] = request(method, path, headers, body.getBytes(UTF_8))

  /** Sends `bytes`, half-closes nothing, reads until EOF or `readTimeoutMs` of silence. */
  def exchange(port: Int, bytes: Array[Byte], readTimeoutMs: Int = 4000): RawResult =
    val s = new Socket()
    try
      s.connect(new InetSocketAddress("127.0.0.1", port), 2000)
      s.setSoTimeout(readTimeoutMs)
      val os = s.getOutputStream
      try
        os.write(bytes)
        os.flush()
      catch case _: java.io.IOException => () // the server may close early (413); read what came
      val (data, closed, timedOut) = readAll(s.getInputStream)
      RawResult(parse(data), closed, timedOut)
    finally s.close()

  def send(port: Int, bytes: Array[Byte], readTimeoutMs: Int = 4000): RawResp =
    exchange(port, bytes, readTimeoutMs).only

  def get(port: Int, path: String, headers: (String, String)*): RawResp =
    send(port, request("GET", path, headers))

  def post(port: Int, body: String, headers: (String, String)*): RawResp =
    send(port, request("POST", "/v1/query", headers, body.getBytes(UTF_8)))

  def query(port: Int, body: String, extra: (String, String)*): RawResp =
    send(
      port,
      request("POST", "/v1/query", Seq(SvcAdv.AuthH, SvcAdv.JsonH) ++ extra, body.getBytes(UTF_8))
    )

  private def readAll(in: InputStream): (Array[Byte], Boolean, Boolean) =
    val out              = new ByteArrayOutputStream()
    val buf              = new Array[Byte](8192)
    var closed, timedOut = false
    try
      var n = in.read(buf)
      while n >= 0 do
        out.write(buf, 0, n)
        n = in.read(buf)
      closed = true
    catch
      case _: SocketTimeoutException => timedOut = true
      case _: java.io.IOException    => closed = true // reset by peer counts as closed
    (out.toByteArray, closed, timedOut)

  /** Parses consecutive HTTP/1.1 responses (Content-Length or chunked bodies). */
  def parse(data: Array[Byte]): List[RawResp] =
    val out                                       = mutable.ListBuffer.empty[RawResp]
    var pos                                       = 0
    def indexOf(seq: Array[Byte], from: Int): Int =
      var i = from
      while i <= data.length - seq.length && !java.util.Arrays.equals(
          data,
          i,
          i + seq.length,
          seq,
          0,
          seq.length
        )
      do i += 1
      if i <= data.length - seq.length then i else -1
    val crlf2 = "\r\n\r\n".getBytes(ISO_8859_1)
    val crlf  = "\r\n".getBytes(ISO_8859_1)
    var go    = true
    while go && pos < data.length do
      val end = indexOf(crlf2, pos)
      if end < 0 then go = false
      else
        val head    = new String(data, pos, end - pos, ISO_8859_1).split("\r\n").toList
        val status  = head.head.split(" ")(1).toInt
        val headers = head.tail.flatMap { l =>
          val i = l.indexOf(':')
          Option.when(i > 0)(
            l.substring(0, i).trim.toLowerCase(java.util.Locale.ROOT) -> l.substring(i + 1).trim
          )
        }
        var p       = end + 4
        val chunked =
          headers.exists((k, v) => k == "transfer-encoding" && v.toLowerCase.contains("chunked"))
        val bodyOut = new ByteArrayOutputStream()
        if chunked then
          var more = true
          while more do
            val e = indexOf(crlf, p)
            if e < 0 then more = false
            else
              val size =
                Integer.parseInt(new String(data, p, e - p, ISO_8859_1).trim.split(";")(0), 16)
              p = e + 2
              if size == 0 then
                p = math.min(data.length, p + 2)
                more = false
              else
                bodyOut.write(data, p, math.min(size, data.length - p))
                p = math.min(data.length, p + size + 2)
        else
          val len = headers.find(_._1 == "content-length").map(_._2.toInt).getOrElse(0)
          val n   = math.min(len, data.length - p)
          bodyOut.write(data, p, n)
          p += n
        out += RawResp(status, headers, new String(bodyOut.toByteArray, UTF_8))
        pos = p
    out.toList

/** Captures `java.util.logging` records under `scholarchain.services` (the JDK `System.Logger`
  * backend when no other provider is installed). Formatted messages only.
  */
object LogCapture:
  private val root = Logger.getLogger("scholarchain.services") // strong reference

  def capture[A](f: => A): (A, List[String]) =
    val lines = mutable.ListBuffer.empty[String]
    val h     = new Handler:
      def publish(r: LogRecord): Unit =
        val m = Option(r.getMessage).getOrElse("")
        val p = Option(r.getParameters).fold("")(_.mkString(" "))
        val t = Option(r.getThrown).fold("")(e => s" ${e.getClass.getName}: ${e.getMessage}")
        lines.synchronized(lines += s"${r.getLoggerName} $m $p$t")
      def flush(): Unit = ()
      def close(): Unit = ()
    h.setLevel(Level.ALL)
    val old = root.getLevel
    root.setLevel(Level.ALL)
    root.addHandler(h)
    try
      val a = f
      (a, lines.synchronized(lines.toList))
    finally
      root.removeHandler(h)
      root.setLevel(old)
