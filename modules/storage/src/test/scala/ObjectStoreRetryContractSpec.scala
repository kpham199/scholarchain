package scholarchain.storage

import org.scalatest.funsuite.AnyFunSuite
import scholarchain.core.*
import scholarchain.storage.StorageFixtures.*

/** S3 key layout, content hashes and source refs, and the retry policy. */
class ObjectStoreRetryContractSpec extends AnyFunSuite:
  private val keys = S3Keys(settings.s3)
  private val run  = runId("S1")
  private val seg  = run.pathSegment

  test("S3 key layout: every area under its configured prefix, versioned by run or content") {
    assert(
      keys.raw(
        "example-dataset",
        "2026-11-01",
        "dblp/part-0.xml"
      ) == "raw/example-dataset/2026-11-01/dblp/part-0.xml"
    )
    assert(
      keys.curated(
        run,
        "nodes_work",
        "bucket=0/part-0.parquet"
      ) == s"curated/runs/$seg/nodes_work/bucket=0/part-0.parquet"
    )
    assert(keys.graphRunManifest(run) == s"graph/runs/$seg/run-manifest.json")
    assert(
      keys.graphLoadManifest(
        run,
        LoadTarget.Neptune
      ) == s"graph/runs/$seg/load-manifests/neptune.json"
    )
    assert(
      keys.report(
        LoadTarget.S3Vectors,
        run,
        "load-run.json"
      ) == s"reports/s3vectors/$seg/load-run.json"
    )
    assert(keys.log("vector-loader", run, "run.log") == s"logs/vector-loader/$seg/run.log")
    assert(
      keys.bulkLoadStaging(
        run,
        "edges",
        "edges_coauthored"
      ) == s"staging/neptune-bulk-load/$seg/edges/edges_coauthored.csv"
    )
    val sha = Hashing.sha256Hex("t")
    assert(
      keys.semanticText("researcher-profile-v1", "sum:x", sha) ==
        s"semantic-context/researcher-profile-v1/${Hashing.sha256Hex("sum:x")}/$sha.txt"
    )
    assert(keys.s3Uri("a/b") == "s3://example-data-bucket/a/b")
    intercept[IllegalArgumentException](keys.raw("..", "v", "x"))
    intercept[IllegalArgumentException](keys.curated(run, "t", "a//b"))
    intercept[IllegalArgumentException](keys.bulkLoadStaging(run, "other", "t"))
  }

  test(
    "objects carry SHA-256 and source refs; same content is idempotent; other content conflicts"
  ) {
    val store  = InMemoryObjectStore()
    val writer = ObjectWriter(
      store,
      "example-data-bucket",
      Retry(settings.retry, RecordingSleeper(), () => 0.0)
    )
    val w = writer.writeText(
      "reports/a.json",
      "{}",
      "application/json",
      List("s3://example-data-bucket/x"),
      run
    )
    assert(w == Right(WrittenObject("reports/a.json", Hashing.sha256Hex("{}"), created = true)))
    val meta = store.objects(("example-data-bucket", "reports/a.json"))._2
    assert(
      meta == ObjectMeta(
        Hashing.sha256Hex("{}"),
        List("s3://example-data-bucket/x"),
        run.value,
        "application/json"
      )
    )
    assert(
      writer
        .writeText("reports/a.json", "{}", "application/json", Nil, run)
        .map(_.created) == Right(false)
    )
    assert(
      writer
        .writeText("reports/a.json", "{\"x\":1}", "application/json", Nil, run)
        .left
        .exists(_.isInstanceOf[StoreFailure.ConditionFailed])
    )
    assert(store.text("reports/a.json") == "{}", "never overwritten")
  }

  test("S3 user metadata round-trips; source refs are percent-encoded ASCII") {
    val m = ObjectMeta(
      "ab" * 32,
      List("s3://b/k 1", "sum:researcher:2020-2021:rid:x"),
      run.value,
      "text/plain"
    )
    val md = ObjectMeta.toUserMetadata(m)
    assert(md.values.forall(_.forall(_ < 128)))
    assert(ObjectMeta.fromUserMetadata(md, "text/plain") == Some(m))
    assert(ObjectMeta.fromUserMetadata(Map.empty, "text/plain").isEmpty)
  }

  test("retry: bounded attempts, exponential backoff with jitter, only retryable failures") {
    val sleeper = RecordingSleeper()
    val r       = Retry(RetrySettings(4, 100), sleeper, () => 1.0)
    var calls   = 0
    assert(r.run {
      calls += 1; Left(StoreFailure.Retryable("x"))
    } == Left(StoreFailure.Retryable("x")))
    assert(calls == 4)
    assert(sleeper.sleeps == List(100L, 200L, 400L))
    calls = 0
    assert(r.run { calls += 1; Left(StoreFailure.Fatal("no")) }.isLeft && calls == 1)
    calls = 0
    assert(r.run {
      calls += 1; if calls < 3 then Left(StoreFailure.Retryable("x")) else Right(7)
    } == Right(7))
    val zero = Retry(RetrySettings(3, 100), RecordingSleeper(), () => 0.0)
    assert(zero.delayMillis(3) == 0L)
    assert(
      Retry(RetrySettings(100, 1_000_000), RecordingSleeper(), () => 1.0).ceilingMillis(80) > 0L
    )
  }
