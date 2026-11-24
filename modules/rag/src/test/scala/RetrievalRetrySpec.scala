package scholarchain.rag

import scala.collection.mutable
import org.scalatest.funsuite.AnyFunSuite
import scholarchain.rag.RagFixtures.{*, given}
import scholarchain.storage.*

/** Feature tests of the Phase 11 repairs D2 and D3: bounded, jittered retries of the semantic
  * retrieval store calls. The stores are the rag-owned in-memory doubles wrapped by FAKE flaky
  * doubles that fail on scripted calls; the embedder is [[FakeHashEmbedder]] (a FAKE, not a model);
  * time is a [[FakeTime]] clock and sleeper, so no test ever sleeps for real.
  */
class RetrievalRetrySpec extends AnyFunSuite:
  private def get[A](e: Either[List[String], A]): A =
    e.fold(es => fail(es.mkString("; ")), identity)

  private val Throttle = StoreFailure.Retryable("FAKE ThrottlingException (429)")

  /** FAKE time: `sleep` records the delay and advances the clock; nothing blocks. */
  final class FakeTime extends Clock with Sleeper:
    var now                       = 5000000L
    val sleeps                    = mutable.ListBuffer.empty[Long]
    def nowMillis(): Long         = now
    def sleep(millis: Long): Unit =
      sleeps += millis
      now += millis

  /** FAKE jitter: the scripted values in turn, then the last one. */
  final class ScriptedJitter(vs: Double*) extends Jitter:
    private var i      = 0
    def next(): Double =
      val v = vs(math.min(i, vs.size - 1))
      i += 1
      v

  /** FAKE: answers `script(n)` for call n (1-based) while defined, else delegates. */
  final class FlakyVectors(inner: VectorStore, script: PartialFunction[Int, StoreFailure])
      extends VectorStore:
    var calls                                                  = 0
    def putVectors(b: String, i: String, v: Seq[VectorRecord]) = inner.putVectors(b, i, v)
    def query(b: String, i: String, v: Vector[Float], k: Int, f: Option[ujson.Value]) =
      calls += 1
      script.lift(calls).fold(inner.query(b, i, v, k, f))(Left(_))

  final class FlakyEmbedder(inner: Embedder, script: PartialFunction[Int, StoreFailure])
      extends Embedder:
    var calls                 = 0
    def modelId               = inner.modelId
    def modelVersion          = inner.modelVersion
    def dimensions            = inner.dimensions
    def embed(t: Seq[String]) =
      calls += 1
      script.lift(calls).fold(inner.embed(t))(Left(_))

  final class FlakyObjects(inner: ObjectStore, script: PartialFunction[Int, StoreFailure])
      extends ObjectStore:
    var calls                                                                = 0
    def putIfAbsent(b: String, k: String, bytes: Array[Byte], m: ObjectMeta) =
      inner.putIfAbsent(b, k, bytes, m)
    def head(b: String, k: String) = inner.head(b, k)
    def get(b: String, k: String)  =
      calls += 1
      script.lift(calls).fold(inner.get(b, k))(Left(_))

  private val embedder =
    FakeHashEmbedder(settings.vectors.embeddingModelId, settings.vectors.embeddingDimensions)
  private lazy val ev = get(EmbeddingVersion.resolve(settings.vectors, embedder))

  /** One honest researcher profile, written through the rag-owned doubles. */
  private final class World:
    val vectors     = InMemoryRagVectorStore()
    val objects     = InMemoryRagObjectStore()
    private val doc = get(
      Templates.researcherProfile(metrics(r1.value, Some(2.0)), names, List(edge12), params)
    )
    private val planned = get(VectorDocPlanner.plan(embeddable(doc), settings, ev, planRunId))
    RagTestWriter
      .write(planned, settings, objects, vectors, embedder, planRunId)
      .fold(f => fail(f.message), identity)
    val key = planned.key

  private val query =
    SemanticQuery("Alice Example coauthors", List(DocKind.ResearcherProfile), Some(wl), Nil, 5)

  private final case class Run(
      result: Either[List[String], RetrievalResult],
      vectors: FlakyVectors,
      embedder: FlakyEmbedder,
      objects: FlakyObjects,
      time: FakeTime
  )

  private def run(
      v: PartialFunction[Int, StoreFailure] = PartialFunction.empty,
      e: PartialFunction[Int, StoreFailure] = PartialFunction.empty,
      o: PartialFunction[Int, StoreFailure] = PartialFunction.empty,
      policy: RetrievalRetryPolicy = RetrievalRetryPolicy.default,
      jitter: Jitter = ScriptedJitter(0.5),
      deadline: FakeTime => Option[Long] = _ => None
  ): (Run, String) =
    val w    = World()
    val time = FakeTime()
    val fv   = FlakyVectors(w.vectors, v)
    val fe   = FlakyEmbedder(embedder, e)
    val fo   = FlakyObjects(w.objects, o)
    val r    = SemanticRetriever(settings, fv, fo, fe, policy, time, jitter, time)
    (Run(r.retrieve(query, deadline(time)), fv, fe, fo, time), w.key)

  private def always(f: StoreFailure): PartialFunction[Int, StoreFailure] = { case _ => f }

  test("control: no fault, one call each, no sleep, the context is kept") {
    val (r, key) = run()
    assert(get(r.result).descriptions.map(_.key) == List(key))
    assert(r.vectors.calls == 1 && r.embedder.calls == 1 && r.time.sleeps.isEmpty)
    assert(get(r.result).provenance("retrieval.retry.retries") == "0")
  }

  // ------------------------------------------------------------------ throttle once
  test("D2: one S3 Vectors throttle is retried once; the context is kept with exactly 2 calls") {
    val (r, key) = run(v = { case 1 => Throttle })
    assert(get(r.result).descriptions.map(_.key) == List(key), r.result)
    assert(r.vectors.calls == 2)
    assert(r.time.sleeps.size == 1)
    assert(get(r.result).provenance("retrieval.retry.retries") == "1")
  }

  test(
    "D3: one query-embedding throttle is retried once; the context is kept with exactly 2 calls"
  ) {
    val (r, key) = run(e = { case 1 => Throttle })
    assert(get(r.result).descriptions.map(_.key) == List(key), r.result)
    assert(r.embedder.calls == 2 && r.vectors.calls == 1)
    assert(r.time.sleeps.size == 1)
  }

  test("D3: one S3 read throttle is retried; the hit is accepted, not rejected") {
    val (base, _) = run()
    val (r, key)  = run(o = { case 1 => StoreFailure.Retryable("FAKE S3 SlowDown (503)") })
    assert(get(r.result).descriptions.map(_.key) == List(key), r.result)
    assert(get(r.result).rejections.isEmpty)
    assert(r.objects.calls == base.objects.calls + 1)
  }

  // ------------------------------------------------------------------ persistent throttle
  test("persistent throttling: bounded calls, then the existing failure is returned") {
    val (rv, _) = run(v = always(Throttle))
    assert(rv.result == Left(List(s"query of researcher-profile-v1 failed: ${Throttle.message}")))
    assert(rv.vectors.calls == 3) // min(policy 3, storage.retry.maxAttempts 3)
    assert(rv.time.sleeps.size == 2)
    val (re, _) = run(e = always(Throttle))
    assert(re.result == Left(List(s"query embedding failed: ${Throttle.message}")))
    assert(re.embedder.calls == 3 && re.vectors.calls == 0)
  }

  test("the attempts never exceed storage.retry.maxAttempts, even with a larger rag policy") {
    val (r, _) = run(v = always(Throttle), policy = RetrievalRetryPolicy(5, 500, 10000))
    assert(r.vectors.calls == settings.retry.maxAttempts)
  }

  // ------------------------------------------------------------------ fatal errors
  test("a validation or other fatal error is never retried: exactly 1 call, no sleep") {
    val fatal = List(
      StoreFailure.Fatal("FAKE ValidationException (400)"),
      StoreFailure.Fatal("FAKE AccessDeniedException (403)"),
      StoreFailure.ConditionFailed("FAKE condition failed")
    )
    fatal.foreach { f =>
      val (rv, _) = run(v = always(f))
      assert(rv.result.isLeft && rv.vectors.calls == 1 && rv.time.sleeps.isEmpty, f)
      val (re, _) = run(e = always(f))
      assert(re.result.isLeft && re.embedder.calls == 1 && re.time.sleeps.isEmpty, f)
      val (ro, _) = run(o = always(f))
      assert(ro.objects.calls == 1 && ro.time.sleeps.isEmpty, f)
      assert(get(ro.result).descriptions.isEmpty && get(ro.result).rejections.size == 1, f)
    }
  }

  // ------------------------------------------------------------------ backoff
  test("backoff: delays are full-jitter exponential from storage.retry.baseBackoffMs") {
    // storage.retry.baseBackoffMs = 100: ceilings 100, 200; jitter 0.5 then 0.25
    val (r, _) = run(v = always(Throttle), jitter = ScriptedJitter(0.5, 0.25))
    assert(r.time.sleeps.toList == List(50L, 50L))
    val (r2, _) = run(v = always(Throttle), jitter = ScriptedJitter(0.9, 0.9))
    assert(r2.time.sleeps.toList == List(90L, 180L))
    assert(r.time.sleeps != r2.time.sleeps) // jittered: the delays follow the jitter source
  }

  test("backoff: every delay stays within maxBackoffMs, and the total within maxTotalDelayMs") {
    val capped = RetrievalRetryPolicy(3, 150, 1000)
    val (r, _) = run(v = always(Throttle), policy = capped, jitter = ScriptedJitter(1.0))
    assert(r.time.sleeps.toList == List(100L, 150L)) // 200 capped to 150
    assert(r.time.sleeps.forall(_ <= capped.maxBackoffMs))
    val budget = RetrievalRetryPolicy(3, 500, 250)
    val (b, _) = run(v = always(Throttle), policy = budget, jitter = ScriptedJitter(1.0))
    assert(b.time.sleeps.toList == List(100L)) // 100 + 200 would pass the 250 ms budget
    assert(b.vectors.calls == 2 && b.result.isLeft)
    // out-of-range jitter is clamped to [0, 1]
    val (j, _) = run(v = always(Throttle), jitter = ScriptedJitter(7.0, -3.0))
    assert(j.time.sleeps.toList == List(100L, 0L))
  }

  test("backoff: one budget is shared by all store calls of a retrieval") {
    val budget   = RetrievalRetryPolicy(3, 500, 150)
    val (r, key) = run(
      e = { case 1 => Throttle },
      v = { case 1 => Throttle },
      policy = budget,
      jitter = ScriptedJitter(1.0)
    )
    // embedding retry sleeps 100; the vector retry would need 100 more (> 150): not made
    assert(r.time.sleeps.toList == List(100L))
    assert(r.embedder.calls == 2 && r.vectors.calls == 1 && r.result.isLeft, key)
  }

  test("deadline: no retry sleep may end at or after the request deadline") {
    val (r, _) =
      run(v = always(Throttle), jitter = ScriptedJitter(1.0), deadline = t => Some(t.now + 50))
    assert(r.vectors.calls == 1 && r.time.sleeps.isEmpty && r.result.isLeft)
    val (ok, key) =
      run(
        v = { case 1 => Throttle },
        jitter = ScriptedJitter(1.0),
        deadline = t => Some(t.now + 500)
      )
    assert(get(ok.result).descriptions.map(_.key) == List(key))
  }

  test("the retry policy is validated and recorded as provenance") {
    assert(RetrievalRetryPolicy.default.errors.isEmpty)
    assert(RetrievalRetryPolicy(0, 500, 1000).errors.nonEmpty)
    assert(RetrievalRetryPolicy(3, 0, 1000).errors.nonEmpty)
    assert(RetrievalRetryPolicy(3, 500, -1).errors.nonEmpty)
    assert(RetrievalRetryPolicy(99, 500, 1000).errors.nonEmpty)
    val (r, _) = run()
    val p      = get(r.result).provenance
    assert(
      p("retrieval.retry.maxAttempts") == "3" && p("retrieval.retry.maxTotalDelayMs") == "1000"
    )
    assert(
      p("retrieval.retry.attemptsPerCall") == "3" && p("retrieval.retry.baseBackoffMs") == "100"
    )
  }

  test(
    "the semantic agent passes the request deadline to the source; persistent failure is a gap"
  ) {
    val seen = mutable.ListBuffer.empty[Option[Long]]
    val src  = new SemanticSource:
      def retrieve(q: SemanticQuery)                           = Left(List("unused"))
      override def retrieve(q: SemanticQuery, d: Option[Long]) =
        seen += d
        Left(List("FAKE semantic source down"))
    val (ds, gaps, _) = SemanticContextAgent(src, RagLimits.default)
      .collect("q", List(DocKind.ResearcherProfile), None, Nil, Some(1234L))
    assert(ds.isEmpty && gaps.map(_.code) == List("semantic_unavailable"))
    assert(seen.toList == List(Some(1234L)))
  }

  test("SemanticSource.of forwards the deadline to the production retriever") {
    val w    = World()
    val time = FakeTime()
    val fv   = FlakyVectors(w.vectors, always(Throttle))
    val r    = SemanticRetriever(
      settings,
      fv,
      w.objects,
      embedder,
      sleeper = time,
      jitter = ScriptedJitter(1.0),
      clock = time
    )
    val res = SemanticSource.of(r).retrieve(query, Some(time.now + 1))
    assert(res.isLeft && fv.calls == 1 && time.sleeps.isEmpty)
  }
