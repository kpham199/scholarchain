package scholarchain.adversarial

import org.scalatest.funsuite.AnyFunSuite
import scholarchain.core.*
import scholarchain.core.Validation.validate
import scholarchain.storage.*
import scholarchain.storage.StorageFixtures.*
import scholarchain.adversarial.StorageAdv.*

// Threat: data produced by uncommitted or unidentifiable code reaches a real store, or a
// tampered load manifest causes any store write before it is refused. Contract (storage
// LoadGuard): every loader first runs the core manifest validator, checks the target, and
// accepts a code version only when it is exactly 7 to 40 lower-case hex digits. LocalFakeTest
// mode accepts a "-dirty" version only when EVERY port is a LocalFake. All inputs are synthetic
// (StorageFixtures); no AWS, network or wall clock.
class AdversarialLoadGuardSpec extends AnyFunSuite:

  private val clean = cleanCommit

  // Each value attacks the clean-commit check with a different near miss.
  private val dirtyVariants: List[(String, String)] = List(
    "-dirty suffix"       -> s"$clean-dirty",
    "-DIRTY suffix"       -> s"$clean-DIRTY",
    "double -dirty"       -> s"$clean-dirty-dirty",
    "upper-case hex"      -> clean.toUpperCase,
    "mixed-case hex"      -> ("A" + clean.drop(1)),
    "41 hex characters"   -> ("a" * 41),
    "6 hex characters"    -> "abc123",
    "leading space"       -> s" $clean",
    "trailing space"      -> s"$clean ",
    "trailing newline"    -> s"$clean\n",
    "leading newline"     -> s"\n$clean",
    "trailing tab"        -> s"$clean\t",
    "trailing CR LF"      -> s"$clean\r\n",
    "-dirty then newline" -> s"$clean-dirty\n",
    "NBSP padding"        -> s"$clean\u00a0",
    "zero-width space"    -> s"$clean\u200b",
    "Arabic-Indic digits" -> "\u0660\u0661\u0662\u0663\u0664\u0665\u0666",
    "full-width digits"   -> "\uff10\uff11\uff12\uff13\uff14\uff15\uff16",
    "math bold digits" -> "\ud835\udfce\ud835\udfcf\ud835\udfd0\ud835\udfd1\ud835\udfd2\ud835\udfd3\ud835\udfd4",
    "full-width hex letters" -> ("0123" + "\uff41\uff42\uff43"),
    "empty string"           -> "",
    "unknown"                -> "unknown",
    "uncommitted"            -> "uncommitted",
    "null"                   -> null
  )

  private def neptuneManifest(nonce: String, cv: String): (LoadManifest, Map[String, Seq[Row]]) =
    val rows = neptuneRows()
    (withCodeVersion(manifest(LoadTarget.Neptune, runId(nonce), neptuneTables(rows)), cv), rows)

  // Attack: every near-miss spelling of a dirty or unknown code version, in production mode.
  test("dirty-run refusal: no near-miss code version is clean, and production refuses each") {
    dirtyVariants.foreach { (name, cv) =>
      assert(!LoadGuard.isClean(cv), s"$name was treated as clean")
      val (m, rows) = neptuneManifest(s"dirty-$name", cv)
      val w         = NeptuneWorld()
      val out       = w.loader().load(m, MapRowSource(rows))
      assert(out.isLeft, s"$name: production Neptune load was admitted")
      assert(w.writes == 0, s"$name: ${w.writes} store writes before the refusal")

      val vw = VectorWorld()
      val vm = withCodeVersion(vectorManifest(runId(s"vdirty-$name"), summaryRows), cv)
      assert(vw.loader().load(vm, MapRowSource(Map("summaries" -> summaryRows))).isLeft, name)
      assert(vw.writes == 0, s"$name: ${vw.writes} vector-side writes before the refusal")
    }
  }

  // Attack: the refusal reason must be the dirty-code or manifest check, never a later failure
  // that happens to stop the load (which a future change could remove).
  test("dirty-run refusal: the reason is DirtyCodeVersion or a codeVersion validation error") {
    dirtyVariants.foreach { (name, cv) =>
      val (m, _) = neptuneManifest(s"reason-$name", cv)
      LoadGuard.admit(m, LoadTarget.Neptune, LoadMode.Production, Nil) match
        case Left(LoadRefusal.DirtyCodeVersion(v)) => assert(v == cv, name)
        case Left(LoadRefusal.ManifestInvalid(es)) =>
          assert(es.exists(_.path.contains("codeVersion")), s"$name: $es")
        case other => fail(s"$name: expected a dirty-code refusal, got $other")
    }
  }

  // Attack: test mode is the one door that admits "-dirty". Only the exact core shape
  // "<7-40 hex>-dirty" may pass, and only with all-fake ports; every other variant stays refused.
  test("local-fake test mode admits only '<hex>-dirty' and nothing else, even with all fakes") {
    dirtyVariants.foreach { (name, cv) =>
      val (m, rows) = neptuneManifest(s"tm-$name", cv)
      val w         = NeptuneWorld()
      val out       = w.loader(FakeWorld.optIn).load(m, MapRowSource(rows))
      val exact     = cv == s"$clean-dirty"
      assert(out.isRight == exact, s"$name: test-mode result $out")
      if !exact then assert(w.writes == 0, s"$name: writes before refusal")
    }
  }

  // Attack: test mode with a single real (non-LocalFake) port in any position of either loader.
  test("local-fake test mode with any non-fake port is refused before the port is touched") {
    val dirty     = s"$clean-dirty"
    val (m, rows) = neptuneManifest("tm-port", dirty)

    def neptune(pick: String): (Either[LoadRefusal, LoadOutcome], () => Int) =
      val w      = NeptuneWorld()
      val o      = NonFakeObjects()
      val b      = NonFakeBulk()
      val k      = NonFakeKv()
      val src    = NonFakeSource(MapRowSource(rows))
      val loader = pick match
        case "objects" => w.loader(FakeWorld.optIn, o = o)
        case "bulk"    => w.loader(FakeWorld.optIn, b = b)
        case "kv"      => w.loader(FakeWorld.optIn, k = k)
        case _         => w.loader(FakeWorld.optIn)
      val source = if pick == "source" then src else MapRowSource(rows)
      (loader.load(m, source), () => o.calls + b.calls + k.calls + src.calls + w.writes)

    List("objects", "bulk", "kv", "source").foreach { pick =>
      val (out, touched) = neptune(pick)
      assert(out.left.exists(_.isInstanceOf[LoadRefusal.UnsafeTestMode]), s"neptune $pick: $out")
      assert(touched() == 0, s"neptune $pick: a port was touched")
    }

    val vm   = withCodeVersion(vectorManifest(runId("tm-vport"), summaryRows), dirty)
    val vrow = MapRowSource(Map("summaries" -> summaryRows))
    List("objects", "vectors", "embedder", "kv", "source").foreach { pick =>
      val w      = VectorWorld()
      val o      = NonFakeObjects()
      val v      = NonFakeVectors()
      val e      = NonFakeEmbedder(w.embedder)
      val k      = NonFakeKv()
      val src    = NonFakeSource(vrow)
      val loader = pick match
        case "objects"  => w.loader(FakeWorld.optIn, o = o)
        case "vectors"  => w.loader(FakeWorld.optIn, v = v)
        case "embedder" => w.loader(FakeWorld.optIn, e = e)
        case "kv"       => w.loader(FakeWorld.optIn, k = k)
        case _          => w.loader(FakeWorld.optIn)
      val out = loader.load(vm, if pick == "source" then src else vrow)
      assert(out.left.exists(_.isInstanceOf[LoadRefusal.UnsafeTestMode]), s"vectors $pick: $out")
      assert(o.calls + v.calls + e.calls + k.calls + src.calls + w.writes == 0, s"vectors $pick")
    }
  }

  // Attack: a production adapter that carries the LocalFake marker would unlock test mode. The
  // SDK adapters must never be LocalFake.
  test("no SDK adapter class carries the LocalFake marker") {
    val adapters = List(
      "scholarchain.storage.aws.S3ObjectStore",
      "scholarchain.storage.aws.DynamoKeyValueStore",
      "scholarchain.storage.aws.NeptuneBulkLoaderAdapter",
      "scholarchain.storage.aws.NeptuneQueryAdapter",
      "scholarchain.storage.aws.S3VectorsAdapter"
    )
    adapters.foreach { n =>
      val c = Class.forName(n)
      assert(!classOf[LocalFake].isAssignableFrom(c), s"$n is a LocalFake")
    }
  }

  // ---------------------------------------------------------------- manifest tampering
  // Attack: a manifest altered after Spark wrote it (in memory or as JSON) reaches a loader.
  // Contract: the core validator runs inside LoadGuard.admit, first, so the fakes record zero
  // writes, zero ledger conditions, zero bulk-load requests and zero embedding calls.
  private def tamperings(m: LoadManifest): List[(String, LoadManifest)] =
    val t0 = m.tables.head
    List(
      "outputRoot with user-info"     -> m.copy(outputRoot = "s3://u:p@example-data-bucket/x"),
      "outputRoot with a '.' segment" -> m.copy(outputRoot = "s3://example-data-bucket/a/%2e/b"),
      "outputRoot foreign scheme"     -> m.copy(outputRoot = "https://example.invalid/x"),
      "table path aliasing _RUN.json" -> m.copy(tables =
        m.tables.updated(0, t0.copy(path = "_RUN.json"))
      ),
      "table path traversal" -> m.copy(tables = m.tables.updated(0, t0.copy(path = "../x"))),
      "duplicate table"      -> m.copy(tables = m.tables :+ t0),
      "negative row count"   -> m.copy(tables = m.tables.updated(0, t0.copy(rows = -1L))),
      "bogus fingerprint"    ->
        m.copy(tables =
          m.tables.updated(0, t0.copy(fingerprint = t0.fingerprint.copy(value = "1e3")))
        ),
      "formatVersion 99" -> m.copy(formatVersion = 99),
      "null runId"       -> m.copy(runId = null.asInstanceOf[Ids.RunId]),
      "blank datasetId"  -> m.copy(provenance = m.provenance.copy(datasetId = " ")),
      "empty tables"     -> m.copy(tables = Nil),
      "no columns"       -> m.copy(tables = m.tables.updated(0, t0.copy(columns = Nil)))
    )

  test("manifest tampering: a Neptune manifest failing core validation causes zero writes") {
    val rows = neptuneRows()
    val good = manifest(LoadTarget.Neptune, runId("tamper-n"), neptuneTables(rows))
    tamperings(good).foreach { (name, bad) =>
      assert(bad.validate.nonEmpty, s"fixture: $name must be invalid for core")
      val w   = NeptuneWorld()
      val out = w.loader().load(bad, MapRowSource(rows))
      assert(out.left.exists(_.isInstanceOf[LoadRefusal.ManifestInvalid]), s"$name: $out")
      assert(w.objects.puts == 0 && w.kv.conditions.isEmpty && w.bulk.requests.isEmpty, name)
      assert(w.kv.data.isEmpty && w.objects.objects.isEmpty, name)
    }
  }

  test("manifest tampering: a vector manifest failing core validation causes zero writes") {
    val good = vectorManifest(runId("tamper-v"), summaryRows)
    tamperings(good).foreach { (name, bad) =>
      assert(bad.validate.nonEmpty, s"fixture: $name must be invalid for core")
      val w   = VectorWorld()
      val out = w.loader().load(bad, MapRowSource(Map("summaries" -> summaryRows)))
      assert(out.left.exists(_.isInstanceOf[LoadRefusal.ManifestInvalid]), s"$name: $out")
      assert(w.writes == 0, s"$name: ${w.writes} writes")
    }
  }

  // Attack: JSON tampering on the admitJson path (F1 nulls, a renamed format, a credential root).
  test("manifest tampering: JSON the core reader rejects is refused by admitJson") {
    val json = LoadManifest.write(
      manifest(LoadTarget.Neptune, runId("tamper-j"), neptuneTables(neptuneRows()))
    )
    type Obj = upickle.core.LinkedHashMap[String, ujson.Value]
    val edits: List[(String, Obj => Unit)] = List(
      ("rows null", o => o("tables")(0)("rows") = ujson.Null),
      ("nullable null", o => o("tables")(0)("columns")(0)("nullable") = ujson.Null),
      ("schemaVersion null", o => o("tables")(0)("schemaVersion") = ujson.Null),
      ("formatVersion null", o => o("formatVersion") = ujson.Null),
      ("target swapped", o => o("target") = "s3vectors"),
      ("codeVersion dirty", o => o("provenance")("codeVersion") = s"$cleanCommit-dirty"),
      ("codeVersion upper", o => o("provenance")("codeVersion") = cleanCommit.toUpperCase),
      ("user-info root", o => o("outputRoot") = "s3://AKIAX:y@example-data-bucket/r")
    )
    edits.foreach { (name, f) =>
      val obj = ujson.read(json).obj
      f(obj)
      val r = LoadGuard.admitJson(ujson.write(obj), LoadTarget.Neptune, LoadMode.Production, Nil)
      assert(r.isLeft, s"$name was admitted")
    }
    assert(LoadGuard.admitJson(json, LoadTarget.Neptune, LoadMode.Production, Nil).isRight)
  }

  // Attack: the manifest's row count is altered so a truncated or padded export looks complete.
  // The table check happens before the ledger start, so nothing is written.
  test("manifest tampering: a row count that disagrees with the source is refused before writes") {
    val rows = neptuneRows()
    val good = manifest(LoadTarget.Neptune, runId("tamper-rows"), neptuneTables(rows))
    val i    = good.tables.indexWhere(_.table == "nodes_work")
    List(1L, 3L).foreach { n =>
      val bad = good.copy(tables = good.tables.updated(i, good.tables(i).copy(rows = n)))
      assert(bad.validate == Nil, "fixture: the tampered count is still a valid manifest")
      val w   = NeptuneWorld()
      val out = w.loader().load(bad, MapRowSource(rows))
      assert(out.left.exists(_.isInstanceOf[LoadRefusal.TableInvalid]), s"rows=$n: $out")
      assert(w.writes == 0, s"rows=$n: ${w.writes} writes")
    }
  }

  // Attack: a manifest for one store handed to another store's loader.
  test("a manifest for another target is refused by each loader before writes") {
    val rows = neptuneRows()
    val nm   = manifest(LoadTarget.Neptune, runId("cross-n"), neptuneTables(rows))
    val vw   = VectorWorld()
    assert(
      vw.loader().load(nm, MapRowSource(rows)) ==
        Left(LoadRefusal.WrongTarget(LoadTarget.S3Vectors, LoadTarget.Neptune))
    )
    assert(vw.writes == 0)
    val nw = NeptuneWorld()
    val s3 = nm.copy(target = LoadTarget.S3, tables = nm.tables.map(_.copy(neptune = None)))
    assert(nw.loader().load(s3, MapRowSource(rows)).isLeft)
    assert(nw.writes == 0)
  }

  // Attack (Phase 7 repair, review F5): the input is clean, but the STORAGE loader itself runs
  // from uncommitted or unidentifiable code. Every near miss must be refused in production with
  // DirtyLoaderCodeVersion, by both loaders and by Neptune confirm, before any store call.
  test("dirty loader code version: production refuses every near miss before any write") {
    dirtyVariants.foreach { (name, cv) =>
      val (m, rows) = neptuneManifest(s"ldirty-$name", clean)
      val w         = NeptuneWorld()
      val out       = w.loader(loaderCv = cv).load(m, MapRowSource(rows))
      assert(out == Left(LoadRefusal.DirtyLoaderCodeVersion(cv)), s"$name: $out")
      assert(w.loader(loaderCv = cv).confirm(m) == Left(LoadRefusal.DirtyLoaderCodeVersion(cv)))
      assert(w.writes == 0 && w.bulk.statusCalls.isEmpty, s"$name: store touched")

      val vw = VectorWorld()
      val vm = vectorManifest(runId(s"vldirty-$name"), summaryRows)
      val vo = vw.loader(loaderCv = cv).load(vm, MapRowSource(Map("summaries" -> summaryRows)))
      assert(vo == Left(LoadRefusal.DirtyLoaderCodeVersion(cv)), s"$name: $vo")
      assert(vw.writes == 0, s"$name: ${vw.writes} vector-side writes before the refusal")
    }
  }
