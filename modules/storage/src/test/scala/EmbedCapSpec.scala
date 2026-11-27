package scholarchain.storage

import java.util.concurrent.{Executors, TimeUnit}
import java.util.concurrent.atomic.AtomicInteger
import org.scalatest.funsuite.AnyFunSuite

/** CappedEmbedder and EmbedBudget: refusal before any request, usage accounting, thread safety. */
class EmbedCapSpec extends AnyFunSuite:
  private final class Counting(usage: Option[Long]) extends Embedder with UsageReporting:
    val calls                              = AtomicInteger(0)
    val modelId                            = "m"
    val modelVersion                       = "m"
    val dimensions                         = 2
    def embed(texts: Seq[String])          = embedWithUsage(texts).map(_.vectors)
    def embedWithUsage(texts: Seq[String]) =
      calls.incrementAndGet()
      Right(EmbedResult(texts.map(_ => Vector(0f, 0f)), usage))

  test("estimate: UTF-8 bytes / 3 rounded up, per text") {
    assert(CappedEmbedder.estimate(Seq("abcdef")) == 2)
    assert(CappedEmbedder.estimate(Seq("abcd")) == 2)
    assert(CappedEmbedder.estimate(Seq("a", "b")) == 2)
    assert(CappedEmbedder.estimate(Seq("é")) == 1) // 2 bytes
    assert(CappedEmbedder.estimate(Seq.empty) == 0)
  }

  test("usage.total_tokens replaces the estimate; a call that would exceed the cap is refused") {
    val u = Counting(Some(5L))
    val b = EmbedBudget(10)
    val c = CappedEmbedder(u, b)
    assert(c.embed(Seq("abcdef")).isRight) // estimate 2, reported 5
    assert(b.used == 5 && b.remaining == 5)
    assert(
      c.embed(Seq("abcdefghijklmnopqr")) == Left(StoreFailure.Fatal("embedding token cap reached"))
    )
    assert(u.calls.get == 1, "the refused call never reached the underlying embedder")
    assert(b.used == 5, "a refused call charges nothing")
  }

  test("without usage the estimate stays charged; failures keep the estimate") {
    val u = Counting(None)
    val b = EmbedBudget(4)
    val c = CappedEmbedder(u, b)
    assert(c.embed(Seq("abcdef")).isRight && b.used == 2)
    assert(c.embed(Seq("abcdef")).isRight && b.used == 4 && b.remaining == 0)
    assert(c.embed(Seq("a")).isLeft && u.calls.get == 2)
    assert(c.preflight() == Left(StoreFailure.Fatal(CappedEmbedder.CapReached)))
    val failing = new Embedder:
      val modelId                   = "m"
      val modelVersion              = "m"
      val dimensions                = 2
      def embed(texts: Seq[String]) = Left(StoreFailure.Retryable("boom"))
    val b2 = EmbedBudget(100)
    assert(CappedEmbedder(failing, b2).embed(Seq("abcdef")).isLeft && b2.used == 2)
  }

  test("a refused call over the Voyage fake makes no HTTP request") {
    val fake = VoyageFake((_, req, _) => (200, VoyageFake.okFor(req, 4, Some(3L)), 0L))
    try
      val v = VoyageEmbedder(
        VoyageTestSettings(fake.uri),
        EmbedInputType.Document,
        VoyageTestSettings.env,
        10,
        RecordingSleeper(),
        () => 0.0
      )
      val b = EmbedBudget(5)
      val c = CappedEmbedder(v, b)
      assert(c.embed(Seq("abc")).isRight && b.used == 3 && fake.count == 1)
      assert(c.embed(Seq("x" * 9)) == Left(StoreFailure.Fatal("embedding token cap reached")))
      assert(fake.count == 1)
    finally fake.close()
  }

  test("reported usage above the estimate: soft by one batch, then every call is refused") {
    val u = Counting(Some(12L))
    val b = EmbedBudget(10)
    val c = CappedEmbedder(u, b)
    // non-Latin text: 9 UTF-8 bytes, estimate 3, but the provider reports 12 tokens
    val cjk = "学学学"
    assert(CappedEmbedder.estimate(Seq(cjk)) == 3)
    assert(c.embed(Seq(cjk)).isRight)
    assert(b.used == 12 && b.remaining == 0)
    assert(c.embed(Seq("a")) == Left(StoreFailure.Fatal(CappedEmbedder.CapReached)))
    assert(c.embed(Seq("")) == Left(StoreFailure.Fatal(CappedEmbedder.CapReached)))
    assert(u.calls.get == 1, "no call after the cap was passed")

    // exactly at the cap: even a zero-estimate call is refused before the embedder
    val u2 = Counting(Some(10L))
    val b2 = EmbedBudget(10)
    val c2 = CappedEmbedder(u2, b2)
    assert(c2.embed(Seq("abc")).isRight && b2.used == 10)
    assert(c2.embed(Seq("")) == Left(StoreFailure.Fatal(CappedEmbedder.CapReached)))
    assert(u2.calls.get == 1)
  }

  test("thread-safe: concurrent callers never exceed the shared cap") {
    val u    = Counting(None)
    val b    = EmbedBudget(50)
    val c    = CappedEmbedder(u, b)
    val pool = Executors.newFixedThreadPool(8)
    val ok   = AtomicInteger(0)
    (1 to 400).foreach(_ =>
      pool.submit((() => if c.embed(Seq("a")).isRight then ok.incrementAndGet()): Runnable)
    )
    pool.shutdown()
    assert(pool.awaitTermination(30, TimeUnit.SECONDS))
    assert(ok.get == 50 && u.calls.get == 50 && b.used == 50 && b.remaining == 0)
  }
