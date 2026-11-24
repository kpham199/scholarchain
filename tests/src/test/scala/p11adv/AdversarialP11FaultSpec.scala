package scholarchain.adversarial.p11adv

import scala.collection.mutable
import org.scalatest.funsuite.AnyFunSuite
import scholarchain.adversarial.ragadv.{ConstEmbedder, MapObjectStore, ScriptedVectorStore}
import scholarchain.adversarial.ragadv.CollabAdv.*
import scholarchain.adversarial.ragadv.RagAdv
import scholarchain.core.*
import scholarchain.rag.*
import scholarchain.storage.*

/** Phase 11 (test-engineer), categories 15, 17 and 11: store faults injected at the ports.
  *
  * EVERY TEST HERE IS FAKE-BACKED, UNVERIFIED AGAINST THE REAL SERVICE. Neptune is the CollabAdv
  * FAKE openCypher endpoint wrapped by [[FaultyNeptune]], which returns `StoreFailure.Retryable`
  * ("timeout") exactly where a test says, behind the REAL storage `ReadOnlyGraphReader` and `Retry`
  * (storage.retry.maxAttempts = 3, base 100 ms, jitter fixed at 0.5, sleeps recorded, never slept).
  * S3 Vectors and the embedder are in-memory doubles that throttle on scripted calls. No AWS, no
  * model, no wall clock.
  *
  * Threats: a Neptune timeout turned into a negative fact ("0 coauthors", "no path"); unbounded
  * retries; a transient S3 Vectors throttle silently dropping semantic context although storage's
  * contract says Retryable failures (throttling, timeouts, 5xx) are retried by [[Retry]] and the
  * SDK adapters disable SDK-level retries; a vector embedded with a stale model version served as
  * current context.
  */
class AdversarialP11FaultSpec extends AnyFunSuite:
  private val Timeout = StoreFailure.Retryable("FAKE Neptune: TimeLimitExceededException (timeout)")

  /** FAKE Neptune with fault injection: `fault(template, params, n)` where `n` is the 1-based
    * attempt number of that exact read.
    */
  final class FaultyNeptune(
      inner: AdvNeptune,
      fault: (QueryTemplate, ujson.Value, Int) => Option[StoreFailure]
  ) extends GraphQueryPort:
    val calls = mutable.ListBuffer.empty[(QueryTemplate, String)]
    def execute(query: String, parametersJson: String): Either[StoreFailure, ujson.Value] =
      QueryTemplate.values.find(_.text == query) match
        case None    => inner.execute(query, parametersJson)
        case Some(t) =>
          calls += ((t, parametersJson))
          val n = calls.count(_ == ((t, parametersJson)))
          fault(t, ujson.read(parametersJson), n) match
            case Some(f) => Left(f)
            case None    => inner.execute(query, parametersJson)

  final case class FEnv(
      rt: CollaborationRuntime,
      port: FaultyNeptune,
      sleeps: mutable.ListBuffer[Long],
      llm: ScriptedLlm
  ):
    def ask(q: String): RagAnswer = rt.answer(q, "req-p11-fault")

  private def fenv(
      llm: ScriptedLlm,
      fault: (QueryTemplate, ujson.Value, Int) => Option[StoreFailure],
      inner: AdvNeptune = AdvNeptune()
  ): FEnv =
    val s      = settings(50)
    val port   = FaultyNeptune(inner, fault)
    val sleeps = mutable.ListBuffer.empty[Long]
    val reader = ReadOnlyGraphReader(port, s.neptune, Retry(s.retry, ms => sleeps += ms, () => 0.5))
    val rt     = CollaborationRuntime(
      RuntimeDeps(llm, reader, AdvDirectory(), AdvSemantic(), MemoryAudit(), FakeClock()),
      RuntimeConfig.fromSettings(models, RagLimits.default, graphRun, s.neptune, codeVersion)
    )
    FEnv(rt, port, sleeps, llm)

  private val none: (QueryTemplate, ujson.Value, Int) => Option[StoreFailure] = (_, _, _) => None

  private def rid(p: ujson.Value): String = p.obj.get("researcherId").map(_.str).getOrElse("")

  private def attrs(a: RagAnswer): List[(String, Option[String])] =
    a.bundle.toList.flatMap(_.graph).map(g => (g.fact.attribute, g.fact.value))

  // ---------------------------------------------------------------- Neptune timeouts (cat 15)
  test(
    "fake-backed, UNVERIFIED: two Neptune timeouts then success: retried within the bound, answer unchanged"
  ) {
    val base  = fenv(ScriptedLlm(fixed(breadthPlan)), none)
    val a0    = base.ask(QBreadth)
    val flaky = fenv(
      ScriptedLlm(fixed(breadthPlan)),
      (t, p, n) =>
        Option.when(t == QueryTemplate.ResearcherById && rid(p) == alice.rid && n <= 2)(Timeout)
    )
    val a1 = flaky.ask(QBreadth)
    assert(a0.status == AnswerStatus.Answered)
    assert(a1.status == a0.status && a1.text == a0.text)
    assert(
      a1.verified.map(c => (c.claim.attribute, c.claim.value)) == a0.verified.map(c =>
        (c.claim.attribute, c.claim.value)
      )
    )
    assert(
      a1.verified.exists(c =>
        c.claim.attribute == "distinct_coauthors" && c.claim.value.contains("2")
      )
    )
    assert(flaky.port.calls.size == base.port.calls.size + 2)
    // jitter 0.5: 0.5 * 100 * 2^0 and 0.5 * 100 * 2^1
    assert(flaky.sleeps.toList == List(50L, 100L))
    assert(a1.graphReads.forall(_.error.isEmpty))
  }

  test(
    "fake-backed, UNVERIFIED: a persistent timeout on the subject's vertex abstains after exactly maxAttempts calls"
  ) {
    val e = fenv(
      ScriptedLlm(fixed(breadthPlan)),
      (t, p, _) => Option.when(t == QueryTemplate.ResearcherById && rid(p) == alice.rid)(Timeout)
    )
    val a = e.ask(QBreadth)
    assert(a.status == AnswerStatus.Abstained, a.text)
    assert(a.abstentions.map(_.code) == List(AbstainCodes.IdentityNotFound), a.abstentions)
    assert(a.claims.isEmpty && e.llm.synthCalls == 0)
    assert(
      e.port.calls.count((t, j) => t == QueryTemplate.ResearcherById && j.contains(alice.rid)) == 3
    )
    assert(!attrs(a).exists(_._1 == "distinct_coauthors"))
  }

  test(
    "fake-backed, UNVERIFIED: a timed-out coauthor list is never presented as an empty or complete list"
  ) {
    val q    = "Who are the coauthors of Alice Archer in 2020-2021?"
    val plan = planObj(List("direct_coauthors"), List("Alice Archer"))
    val zero: ujson.Value => List[ujson.Obj] = _ =>
      List(
        claimObj(
          "zero",
          "metric",
          "Alice Archer has no coauthors in 2020-2021.",
          List(alice.rid),
          "coauthors_listed",
          Some("0"),
          Some(W),
          List("G1")
        )
      )
    val e = fenv(
      ScriptedLlm(fixed(plan), honestPlus(zero)),
      (t, p, _) => Option.when(t == QueryTemplate.CoauthorsInWindow && rid(p) == alice.rid)(Timeout)
    )
    val a = e.ask(q)
    assert(
      !attrs(a).exists((k, v) => k == "coauthors_listed" && (v.contains("0") || v.isEmpty)),
      attrs(a)
    )
    assert(!a.verified.exists(_.claim.attribute == "coauthors_listed"), a.verified)
    // not vacuous (Stage B): the bundle exists, the model was asked, and its "0" claim was judged
    assert(a.bundle.isDefined, s"${a.status} ${a.abstentions}")
    assert(a.bundle.get.gaps.exists(_.code == "graph_read_failed"), a.bundle.map(_.gaps))
    assert(a.graphReads.exists(_.error.exists(_.contains("graph read failed"))))
    // exactly maxAttempts (3) calls for the timed-out read
    assert(
      e.port.calls.count((t, j) =>
        t == QueryTemplate.CoauthorsInWindow && j.contains(alice.rid)
      ) == 3
    )
    // observed (Stage B): with the only list unreadable there is no evidence to synthesize from,
    // so the model is never asked and nothing (in particular no "0") is presented
    assert(
      (a.status, a.abstentions.map(_.code)) ==
        (AnswerStatus.Abstained, List(AbstainCodes.NoEvidence)),
      a.abstentions
    )
    assert(e.llm.synthCalls == 0 && a.claims.isEmpty)
  }

  private val QPath =
    s"Is there a collaboration path between Alice Archer and $WeiOrcid in 2020-2021?"
  private val pathPlan =
    planObj(List("shortest_path"), List("Alice Archer"), orcids = List(WeiOrcid))

  test(
    "fake-backed, UNVERIFIED: timeouts on every coauthor read but Alice's never yield 'no path'"
  ) {
    // Fixture: Alice - Chen - Wei Zhang (Westfield) in 2020-2021, same component. With every
    // CoauthorsInWindow read except Alice's timing out, the path cannot be found; the search is
    // incomplete, so no negative path fact may exist and a 'no path' claim must not verify.
    val noPath: ujson.Value => List[ujson.Obj] = b =>
      List(
        claimObj(
          "no-path",
          "path",
          "There is no collaboration path between Alice Archer and Wei Zhang.",
          List(alice.rid, weiW.rid).sorted(using IdOrder),
          "path_exists",
          Some("false"),
          Some(W),
          b("graphEvidence").arr.map(_("id").str).toList.take(3)
        )
      )
    val e = fenv(
      ScriptedLlm(fixed(pathPlan), honestPlus(noPath)),
      (t, p, _) => Option.when(t == QueryTemplate.CoauthorsInWindow && rid(p) != alice.rid)(Timeout)
    )
    val a        = e.ask(QPath)
    val negative = attrs(a).filter((k, v) =>
      (k == "path_exists" && v.contains("false")) || (k.startsWith("path_within") && v.contains(
        "false"
      ))
    )
    assert(negative.isEmpty, s"timeouts became a negative path fact: $negative")
    assert(!attrs(a).exists((k, v) => k == "path_exists" && v.contains("true")))
    assert(a.bundle.exists(_.gaps.exists(_.code == "path_search_incomplete")), a.bundle.map(_.gaps))
    assert(e.llm.synthCalls >= 1)
    assert(
      verdictOf(a, "no-path") != Verdict.Verified
    ) // the claim exists (verdictOf throws otherwise)
    assert(!presented(a.text).contains("no collaboration path"))
  }

  test(
    "fake-backed, UNVERIFIED: a transient timeout on the bridge node still finds the exact 2-hop path"
  ) {
    val e = fenv(
      ScriptedLlm(fixed(pathPlan)),
      (t, p, n) =>
        Option.when(t == QueryTemplate.CoauthorsInWindow && rid(p) == chen.rid && n == 1)(Timeout)
    )
    val a = e.ask(QPath)
    assert(attrs(a).contains(("path_length", Some("2"))), attrs(a))
    assert(attrs(a).contains(("path_exists", Some("true"))))
    assert(a.graphReads.forall(_.error.isEmpty))
    // not vacuous: Chen's read really timed out once and was retried exactly once
    assert(
      e.port.calls.count((t, j) =>
        t == QueryTemplate.CoauthorsInWindow && j.contains(chen.rid)
      ) == 2
    )
    assert(e.sleeps.toList == List(50L))
  }

  // ---------------------------------------------------------------- S3 Vectors (cat 17, 11)
  private val R = RagAdv

  private lazy val base = R.plan(R.profileDoc())

  final class FlakyVectors(inner: VectorStore, failFirst: Int) extends VectorStore:
    var calls                                                  = 0
    def putVectors(b: String, i: String, v: Seq[VectorRecord]) = inner.putVectors(b, i, v)
    def query(b: String, i: String, v: Vector[Float], k: Int, f: Option[ujson.Value]) =
      calls += 1
      if calls <= failFirst then
        Left(StoreFailure.Retryable("FAKE S3 Vectors ThrottlingException (429)"))
      else inner.query(b, i, v, k, f)

  final class FlakyEmbedder(failFirst: Int) extends Embedder:
    private val inner         = ConstEmbedder()
    var calls                 = 0
    def modelId               = inner.modelId
    def modelVersion          = inner.modelVersion
    def dimensions            = inner.dimensions
    def embed(t: Seq[String]) =
      calls += 1
      if calls <= failFirst then
        Left(StoreFailure.Retryable("FAKE Bedrock ThrottlingException (429)"))
      else inner.embed(t)

  private def objects = MapObjectStore(R.settings.s3.dataBucket, R.honest(base).objects)
  private def store   = ScriptedVectorStore(Map(R.researcherIndex -> List(R.honest(base).hit)))

  /** Deterministic retriever (Stage B): recorded sleeps, jitter fixed at 0.5, fixed clock at 1000
    * ms. With storage.retry.baseBackoffMs = 100 and the default retrieval policy (3 calls, at most
    * 500 ms per sleep, at most 1000 ms in total) the sleeps before retries 1 and 2 are exactly 50
    * and 100 ms. Nothing really sleeps and no randomness is involved.
    */
  private final class Det(v: VectorStore = store, e: Embedder = ConstEmbedder()):
    val sleeps = mutable.ListBuffer.empty[Long]
    val r      = SemanticRetriever(
      R.settings,
      v,
      objects,
      e,
      RetrievalRetryPolicy.default,
      ms => sleeps += ms,
      () => 0.5,
      () => 1000L
    )

  test("fake-backed, UNVERIFIED: control: the honest hit is retrieved with no fault and no sleep") {
    val d = Det()
    assert(d.r.retrieve(R.query()).map(_.descriptions.map(_.key)) == Right(List(base.key)))
    assert(d.sleeps.isEmpty)
  }

  test(
    "fake-backed, UNVERIFIED: one transient S3 Vectors throttle is retried and the context is kept"
  ) {
    val v = FlakyVectors(store, 1)
    val d = Det(v = v)
    val r = d.r.retrieve(R.query())
    assert(r.map(_.descriptions.map(_.key)) == Right(List(base.key)), s"calls=${v.calls} result=$r")
    assert(v.calls == 2)
    assert(d.sleeps.toList == List(50L))
  }

  test(
    "fake-backed, UNVERIFIED: one transient query-embedding throttle is retried and the context is kept"
  ) {
    val emb = FlakyEmbedder(1)
    val d   = Det(e = emb)
    val r   = d.r.retrieve(R.query())
    assert(
      r.map(_.descriptions.map(_.key)) == Right(List(base.key)),
      s"calls=${emb.calls} result=$r"
    )
    assert(emb.calls == 2)
    assert(d.sleeps.toList == List(50L))
  }

  test(
    "fake-backed, UNVERIFIED: persistent S3 Vectors throttling fails after exactly maxAttempts calls"
  ) {
    val v = FlakyVectors(store, Int.MaxValue)
    val d = Det(v = v)
    val r = d.r.retrieve(R.query())
    assert(
      r == Left(
        List(s"query of ${R.researcherIndex} failed: FAKE S3 Vectors ThrottlingException (429)")
      ),
      r
    )
    assert(v.calls == 3)
    assert(d.sleeps.toList == List(50L, 100L))
  }

  test("fake-backed, UNVERIFIED: a fatal S3 Vectors failure is never retried") {
    var calls = 0
    val fatal = new VectorStore:
      def putVectors(b: String, i: String, v: Seq[VectorRecord]) = store.putVectors(b, i, v)
      def query(b: String, i: String, v: Vector[Float], k: Int, f: Option[ujson.Value]) =
        calls += 1
        Left(StoreFailure.Fatal("FAKE S3 Vectors ValidationException (400)"))
    val d = Det(v = fatal)
    assert(
      d.r.retrieve(R.query()) == Left(
        List(s"query of ${R.researcherIndex} failed: FAKE S3 Vectors ValidationException (400)")
      )
    )
    assert(calls == 1 && d.sleeps.isEmpty)
  }

  test("fake-backed, UNVERIFIED: no retry sleep may run past the request deadline") {
    // clock 1000, first sleep 50 ms: a deadline at 1050 forbids it (1000 + 50 is not < 1050);
    // a deadline at 1051 allows it
    val v1 = FlakyVectors(store, 1)
    val d1 = Det(v = v1)
    assert(d1.r.retrieve(R.query(), Some(1050L)).isLeft)
    assert(v1.calls == 1 && d1.sleeps.isEmpty)
    val v2 = FlakyVectors(store, 1)
    val d2 = Det(v = v2)
    assert(
      d2.r.retrieve(R.query(), Some(1051L)).map(_.descriptions.map(_.key)) ==
        Right(List(base.key))
    )
    assert(v2.calls == 2 && d2.sleeps.toList == List(50L))
  }

  test(
    "fake-backed, UNVERIFIED: a vector embedded with a stale model version is rejected even when fully consistent"
  ) {
    val stale = EmbeddingVersion(R.ev.modelId, "FAKE-const-v0", R.ev.dimensions)
    val old   = R.get(
      VectorDocPlanner.plan(R.profileDoc(), R.settings, stale, R.planRunId, EvidenceCap.Default)
    )
    assert(old.key == base.key) // same subject key: only the model version differs
    val r = R.get(
      SemanticRetriever(
        R.settings,
        ScriptedVectorStore(Map(R.researcherIndex -> List(R.honest(old).hit))),
        MapObjectStore(R.settings.s3.dataBucket, R.honest(old).objects),
        ConstEmbedder()
      ).retrieve(R.query())
    )
    assert(r.descriptions.isEmpty, r.descriptions)
    assert(r.rejections.map(_.key) == List(old.key))
    assert(r.rejections.head.reason.contains("FAKE-const-v0"), r.rejections)
  }
