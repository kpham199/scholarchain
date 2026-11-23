package scholarchain.storage

import org.scalatest.funsuite.AnyFunSuite
import scholarchain.core.*
import scholarchain.storage.StorageFixtures.*

/** Load preconditions shared by every loader: core manifest validation, target, dirty-run refusal,
  * the local-fake test mode, and row checks.
  */
class LoadGuardContractSpec extends AnyFunSuite:
  private val retry = Retry(settings.retry, RecordingSleeper(), () => 0.5)

  private def neptuneLoader(mode: LoadMode, objects: ObjectStore = InMemoryObjectStore()) =
    val kv = InMemoryKeyValueStore(settings.dynamo)
    (
      NeptuneLoader(
        settings,
        objects,
        FakeBulkLoader(),
        kv,
        retry,
        FixedClock(0L),
        mode,
        loaderCommit
      ),
      kv
    )

  private def vectorLoader(mode: LoadMode) =
    VectorLoader(
      settings,
      InMemoryObjectStore(),
      InMemoryVectorStore(),
      DeterministicEmbedder(
        settings.vectors.embeddingModelId,
        settings.vectors.embeddingDimensions
      ),
      InMemoryKeyValueStore(settings.dynamo),
      retry,
      FixedClock(0L),
      mode,
      loaderCommit
    )

  test("clean code versions are exactly 7 to 40 lower-case hex digits") {
    assert(LoadGuard.isClean("0123abc"))
    assert(!LoadGuard.isClean("0123abc-dirty"))
    assert(!LoadGuard.isClean("unknown"))
    assert(!LoadGuard.isClean("uncommitted"))
    assert(!LoadGuard.isClean("0123ABC"))
    assert(!LoadGuard.isClean(""))
    assert(!LoadGuard.isClean(null))
  }

  test("dirty-run refusal: every loader refuses a -dirty code version in production mode") {
    val dirty    = cleanCommit + "-dirty"
    val rows     = neptuneRows()
    val m        = manifest(LoadTarget.Neptune, runId("n1", dirty), neptuneTables(rows), dirty)
    val (nl, kv) = neptuneLoader(LoadMode.Production)
    assert(nl.load(m, MapRowSource(rows)) == Left(LoadRefusal.DirtyCodeVersion(dirty)))
    assert(kv.data.isEmpty, "nothing may be written before the guard passes")

    val vm = vectorManifest(runId("v1", dirty), summaryRows, dirty)
    assert(
      vectorLoader(LoadMode.Production).load(vm, MapRowSource(Map("summaries" -> summaryRows))) ==
        Left(LoadRefusal.DirtyCodeVersion(dirty))
    )
  }

  test("local-fake test mode accepts a dirty version only when every port is a local fake") {
    val dirty   = cleanCommit + "-dirty"
    val rows    = neptuneRows()
    val m       = manifest(LoadTarget.Neptune, runId("n2", dirty), neptuneTables(rows), dirty)
    val (ok, _) = neptuneLoader(FakeWorld.optIn)
    assert(ok.load(m, MapRowSource(rows)).isRight)

    // A port that is not a LocalFake (stands in for a real SDK adapter).
    val real = new ObjectStore:
      private val inner                                                     = InMemoryObjectStore()
      def putIfAbsent(b: String, k: String, x: Array[Byte], md: ObjectMeta) =
        inner.putIfAbsent(b, k, x, md)
      def head(b: String, k: String) = inner.head(b, k)
      def get(b: String, k: String)  = inner.get(b, k)
    val (notOk, _) = neptuneLoader(FakeWorld.optIn, real)
    assert(
      notOk.load(m, MapRowSource(rows)).left.exists(_.isInstanceOf[LoadRefusal.UnsafeTestMode])
    )
  }

  test(
    "F5: every loader refuses a dirty or malformed storage loader code version before any write"
  ) {
    val rows = neptuneRows()
    val m    = manifest(LoadTarget.Neptune, runId("n6"), neptuneTables(rows))
    val vm   = vectorManifest(runId("v6"), summaryRows)
    List(loaderCommit + "-dirty", "unknown", "", null).foreach { cv =>
      val objects = InMemoryObjectStore()
      val kv      = InMemoryKeyValueStore(settings.dynamo)
      val bulk    = FakeBulkLoader()
      val nl      =
        NeptuneLoader(settings, objects, bulk, kv, retry, FixedClock(0L), LoadMode.Production, cv)
      assert(nl.load(m, MapRowSource(rows)) == Left(LoadRefusal.DirtyLoaderCodeVersion(cv)))
      assert(nl.confirm(m) == Left(LoadRefusal.DirtyLoaderCodeVersion(cv)))
      val vl = VectorLoader(
        settings,
        objects,
        InMemoryVectorStore(),
        DeterministicEmbedder(
          settings.vectors.embeddingModelId,
          settings.vectors.embeddingDimensions
        ),
        kv,
        retry,
        FixedClock(0L),
        LoadMode.Production,
        cv
      )
      assert(
        vl.load(vm, MapRowSource(Map("summaries" -> summaryRows))) ==
          Left(LoadRefusal.DirtyLoaderCodeVersion(cv))
      )
      assert(
        objects.puts == 0 && kv.conditions.isEmpty && bulk.requests.isEmpty,
        String.valueOf(cv)
      )
    }
    // the input (manifest) guard runs first
    val dirty = cleanCommit + "-dirty"
    val dm    = manifest(LoadTarget.Neptune, runId("n7", dirty), neptuneTables(rows), dirty)
    val both  = NeptuneLoader(
      settings,
      InMemoryObjectStore(),
      FakeBulkLoader(),
      InMemoryKeyValueStore(settings.dynamo),
      retry,
      FixedClock(0L),
      LoadMode.Production,
      "dirty"
    )
    assert(both.load(dm, MapRowSource(rows)) == Left(LoadRefusal.DirtyCodeVersion(dirty)))
    // local-fake test mode accepts a dirty loader version only with local fakes
    val fake = NeptuneLoader(
      settings,
      InMemoryObjectStore(),
      FakeBulkLoader(),
      InMemoryKeyValueStore(settings.dynamo),
      retry,
      FixedClock(0L),
      FakeWorld.optIn,
      loaderCommit + "-dirty"
    )
    assert(fake.load(m, MapRowSource(rows)).isRight)
  }

  test("manifest validation failure refusal: the core validator's errors are returned") {
    val rows     = neptuneRows()
    val good     = manifest(LoadTarget.Neptune, runId("n3"), neptuneTables(rows))
    val bad      = good.copy(formatVersion = 99, tables = good.tables :+ good.tables.head)
    val (nl, kv) = neptuneLoader(LoadMode.Production)
    nl.load(bad, MapRowSource(rows)) match
      case Left(LoadRefusal.ManifestInvalid(es)) =>
        assert(es.exists(_.code == ValidationCode.UnsupportedSchemaVersion))
        assert(es.exists(_.message.contains("duplicate")))
      case other => fail(s"expected ManifestInvalid, got $other")
    assert(kv.data.isEmpty)
  }

  test("manifest JSON that the core reader rejects is refused (null runId, wrong format name)") {
    val json =
      LoadManifest.write(manifest(LoadTarget.Neptune, runId("n4"), neptuneTables(neptuneRows())))
    val nullRun = ujson.read(json)
    nullRun("runId") = ujson.Null
    assert(
      LoadGuard.admitJson(ujson.write(nullRun), LoadTarget.Neptune, LoadMode.Production, Nil).isLeft
    )
    val badName = ujson.read(json)
    badName("manifestFormat") = "something-else"
    assert(
      LoadGuard
        .admitJson(ujson.write(badName), LoadTarget.Neptune, LoadMode.Production, Nil)
        .left
        .exists(_.isInstanceOf[LoadRefusal.ManifestInvalid])
    )
    assert(LoadGuard.admitJson(json, LoadTarget.Neptune, LoadMode.Production, Nil).isRight)
  }

  test("a manifest for another store is refused") {
    val vm      = vectorManifest(runId("v2"), summaryRows)
    val (nl, _) = neptuneLoader(LoadMode.Production)
    assert(
      nl.load(vm, MapRowSource(Map.empty)) ==
        Left(LoadRefusal.WrongTarget(LoadTarget.Neptune, LoadTarget.S3Vectors))
    )
  }

  test("tables whose rows break the column contract or the row count are refused") {
    val rows    = neptuneRows()
    val m       = manifest(LoadTarget.Neptune, runId("n5"), neptuneTables(rows))
    val (nl, _) = neptuneLoader(LoadMode.Production)
    val fewer   = rows.updated("nodes_work", rows("nodes_work").take(1))
    assert(nl.load(m, MapRowSource(fewer)).left.exists {
      case LoadRefusal.TableInvalid("nodes_work", es) => es.exists(_.contains("manifest rows=2"))
      case _                                          => false
    })
    val badType = rows.updated(
      "nodes_work",
      rows("nodes_work").map(r => Row(r.cells.updated("year", Cell.Str("2020"))))
    )
    assert(nl.load(m, MapRowSource(badType)).left.exists(_.isInstanceOf[LoadRefusal.TableInvalid]))
    val nullKey = rows.updated(
      "nodes_venue",
      rows("nodes_venue").map(r => Row(r.cells.updated("venueId", Cell.Null)))
    )
    assert(nl.load(m, MapRowSource(nullKey)).left.exists(_.isInstanceOf[LoadRefusal.TableInvalid]))
  }
