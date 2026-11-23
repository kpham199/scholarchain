package scholarchain.storage

import org.scalatest.funsuite.AnyFunSuite
import scholarchain.core.*
import scholarchain.core.Ids.*
import scholarchain.storage.StorageFixtures.*

/** Neptune bulk-load CSVs, ID equality with the Spark export, evidence validation and the loader.
  */
class NeptuneLoadContractSpec extends AnyFunSuite:
  private def plan(rows: Map[String, Seq[Row]] = neptuneRows(), run: RunId = runId("p1")) =
    val m = manifest(LoadTarget.Neptune, run, neptuneTables(rows))
    NeptunePlanner.plan(m, rows).fold(r => fail(r.toString), identity)

  private def file(p: NeptunePlan, table: String) = p.files.find(_.table == table).get

  test("ID equality: vertex :ID values are the Spark export ID columns verbatim") {
    val p = plan()
    assert(file(p, "nodes_researcher").column(":ID").toSet == Set(r1.value, r2.value, r3.value))
    assert(file(p, "nodes_work").column(":ID") == List(w1.value, w2.value).sorted(using IdOrder))
    assert(file(p, "nodes_venue").column(":ID") == List(venue))
    assert(file(p, "nodes_institution").column(":ID") == List(inst))
    assert(file(p, "nodes_topic").lines.isEmpty) // the Spark topic export is empty
    assert(file(p, "nodes_researcher").column(":LABEL").toSet == Set("Researcher"))
  }

  test("ID equality: COAUTHORED_WITH :ID is the export edgeId; other edges use derivedEdgeId") {
    val p  = plan()
    val co = file(p, "edges_coauthored")
    assert(co.column(":ID").toSet == Set(e12.value, e23.value))
    assert(co.column(":START_ID").toSet == Set(a12.value, a23.value))
    assert(co.column(":END_ID").toSet == Set(b12.value, b23.value))
    val expectedAuthored = neptuneRows()("edges_authored").map { r =>
      ok(
        LoadManifest.derivedEdgeId("AUTHORED", r.str("researcherId").get, r.str("workId").get, true)
      ).value
    }
    assert(file(p, "edges_authored").column(":ID").toSet == expectedAuthored.toSet)
    assert(
      file(p, "edges_published_in").column(":ID") ==
        List(ok(LoadManifest.derivedEdgeId("PUBLISHED_IN", w1.value, venue, true)).value)
    )
    assert(
      file(p, "edges_affiliated").column(":ID") ==
        List(ok(LoadManifest.derivedEdgeId("AFFILIATED_WITH", r2.value, inst, true)).value)
    )
    assert(p.rejected.isEmpty, p.rejected)
  }

  test("serialization: openCypher CSV headers, types, evidence pointer and run ID") {
    val p  = plan(run = runId("p2"))
    val co = file(p, "edges_coauthored")
    assert(co.header.take(4) == List(":ID", ":START_ID", ":END_ID", ":TYPE"))
    List(
      "jointPublicationCount:Long",
      "firstCollaborationYear:Int",
      "lastCollaborationYear:Int",
      "window:String",
      "evidenceWorkIds:String",
      "evidenceCount:Long",
      "loadRunId:String"
    ).foreach(h => assert(co.header.contains(h), h))
    assert(!co.header.exists(_.startsWith("workIds")))
    assert(!co.header.exists(_.startsWith("schemaVersion")))
    val i12 = co.column(":ID").indexOf(e12.value)
    assert(co.column("evidenceWorkIds:String")(i12) == ujson.write(ujson.Arr(w1.value)))
    assert(co.column("window:String")(i12) == windowLabel)
    assert(co.column("loadRunId:String").toSet == Set(runId("p2").value))
    assert(co.column(":TYPE").toSet == Set("COAUTHORED_WITH"))
    val res = file(p, "nodes_researcher")
    assert(res.header.take(2) == List(":ID", ":LABEL"))
    assert(!res.header.exists(_.startsWith("bucket")))
    assert(res.text.contains("\"Bob Example, Jr. \"\"B\"\"\""), "RFC 4180 quoting")
  }

  test("vertex properties keep one attribute set per window under distinct property names") {
    val p = plan()
    val c = file(p, "components")
    assert(c.part == "nodes")
    assert(c.header.contains("componentId__w2020_2021:String"))
    assert(c.header.contains("componentSize__w2020_2021:Long"))
    assert(!c.header.exists(_.startsWith("window")))
    assert(c.column(":ID").toSet == Set(r1.value, r2.value))
  }

  test("evidence validation: a coauthor edge whose work evidence is missing or empty is rejected") {
    val missing = coauthorRow(a12.value, b12.value, e12.value, List(wMissing.value))
    val empty   = coauthorRow(a23.value, b23.value, e23.value, Nil)
    val p       = plan(neptuneRows(Seq(missing, empty)))
    assert(file(p, "edges_coauthored").lines.isEmpty)
    val reasons = p.rejected.map(r => r.key -> r.reason).toMap
    assert(reasons(e12.value) == "unsupported_coauthor_edge")
    assert(reasons(e23.value) == "unsupported_coauthor_edge")
    assert(p.rejected.find(_.key == e12.value).get.detail.contains(wMissing.value))
  }

  test("evidence validation: non-work evidence, zero count, bad years are rejected") {
    val nonWork = coauthorRow(a12.value, b12.value, e12.value, List(r1.value))
    val zero    = coauthorRow(a23.value, b23.value, e23.value, List(w2.value), count = 0)
    val p       = plan(neptuneRows(Seq(nonWork, zero)))
    assert(p.rejected.map(_.reason).toSet == Set("unsupported_coauthor_edge"))
    assert(p.rejected.size == 2)
  }

  test("edges: malformed edge ID, dangling endpoint and non-canonical pair are rejected") {
    val badId    = coauthorRow(a12.value, b12.value, "cae:nothex", List(w1.value))
    val dangling = coauthorRow(a23.value, "rid:sc:" + "f" * 64, e23.value, List(w2.value))
    val reversed = coauthorRow(b12.value, a12.value, e12.value, List(w1.value))
    val p        = plan(neptuneRows(Seq(badId, dangling, reversed)))
    assert(
      p.rejected.map(_.reason).toSet == Set(
        "malformed_edge_id",
        "dangling_endpoint",
        "non_canonical_pair"
      )
    )
    assert(file(p, "edges_coauthored").lines.isEmpty)
  }

  test("vertices: malformed and duplicate IDs are rejected; IDs of another kind are rejected") {
    val rows = neptuneRows()
    val bad  = rows
      .updated(
        "nodes_work",
        rows("nodes_work") :+ workRow("work:nope", "x") :+ workRow(w1.value, "dup")
      )
      .updated(
        "nodes_venue",
        rows("nodes_venue") :+ rows("nodes_venue").head
          .copy(cells = rows("nodes_venue").head.cells.updated("venueId", Cell.Str(inst)))
      )
    val p       = plan(bad)
    val reasons = p.rejected.map(r => (r.table, r.reason)).toSet
    assert(reasons.contains(("nodes_work", "malformed_vertex_id")))
    assert(reasons.contains(("nodes_work", "duplicate_vertex_id")))
    assert(reasons.contains(("nodes_venue", "malformed_vertex_id")))
    assert(!file(p, "nodes_work").column(":ID").contains(w1.value))
  }

  test("loader: CSVs to the staging prefix, nodes then edges, role and region from config") {
    val objects = InMemoryObjectStore()
    val bulk    = FakeBulkLoader()
    val kv      = InMemoryKeyValueStore(settings.dynamo)
    val retry   = Retry(settings.retry, RecordingSleeper(), () => 0.0)
    val loader  =
      NeptuneLoader(
        settings,
        objects,
        bulk,
        kv,
        retry,
        FixedClock(5L),
        LoadMode.Production,
        loaderCommit
      )
    val rows = neptuneRows()
    val run  = runId("L1")
    val m    = manifest(LoadTarget.Neptune, run, neptuneTables(rows))
    val out  = loader.load(m, MapRowSource(rows)).fold(r => fail(r.toString), identity)

    val staging = "staging/neptune-bulk-load/" + run.pathSegment + "/"
    assert(objects.keys.contains(staging + "nodes/nodes_researcher.csv"))
    assert(objects.keys.contains(staging + "edges/edges_coauthored.csv"))
    val meta = objects.objects(("example-data-bucket", staging + "edges/edges_coauthored.csv"))._2
    assert(meta.sha256 == Hashing.sha256Hex(objects.text(staging + "edges/edges_coauthored.csv")))
    assert(meta.runId == run.value)
    assert(meta.sourceRefs == List("s3://example-data-bucket/graph/runs/run-x/edges_coauthored"))

    assert(
      bulk.requests.map(_.sourceUri) == List(
        s"s3://example-data-bucket/${staging}nodes/",
        s"s3://example-data-bucket/${staging}edges/"
      )
    )
    assert(bulk.requests.forall(_.format == "opencypher"))
    assert(bulk.requests.forall(_.iamRoleArn == settings.neptune.loaderRoleArn))
    assert(bulk.requests.forall(_.region == "us-east-1"))
    assert(bulk.requests(1).dependencies == List("load-1"))
    assert(out.tablesLoaded.size == 10 && out.tablesSkipped.isEmpty)
    assert(out.reportKeys.exists(_.startsWith("reports/neptune/" + run.pathSegment + "/load-run-")))

    val ledger = RunLedger(kv, settings.dynamo.runLedger, retry, FixedClock(5L))
    val e      = ledger.find(run, LoadTarget.Neptune, "edges_coauthored").toOption.flatten.get
    assert(e.status == LedgerStatus.Submitted && e.runId == run)
    assert(e.detail("edgesLoadId") == "load-2" && e.written == 2L)
  }

  test("idempotent reload: same runId is skipped; a new runId loads again (upsert by ID)") {
    val objects = InMemoryObjectStore()
    val bulk    = FakeBulkLoader()
    val kv      = InMemoryKeyValueStore(settings.dynamo)
    val retry   = Retry(settings.retry, RecordingSleeper(), () => 0.0)
    val loader  =
      NeptuneLoader(
        settings,
        objects,
        bulk,
        kv,
        retry,
        FixedClock(5L),
        LoadMode.Production,
        loaderCommit
      )
    val rows = neptuneRows()
    val m1   = manifest(LoadTarget.Neptune, runId("R1"), neptuneTables(rows))
    assert(loader.load(m1, MapRowSource(rows)).isRight)
    val objectCount = objects.objects.size
    val again       = loader.load(m1, MapRowSource(rows)).fold(r => fail(r.toString), identity)
    assert(again.tablesLoaded.isEmpty && again.tablesSkipped.size == 10)
    assert(bulk.requests.size == 2, "no new loader job for the same run")
    assert(objects.objects.size == objectCount, "nothing written on a skip")

    val m2     = manifest(LoadTarget.Neptune, runId("R2"), neptuneTables(rows))
    val second = loader.load(m2, MapRowSource(rows)).fold(r => fail(r.toString), identity)
    assert(second.tablesLoaded.size == 10)
    assert(bulk.requests.size == 4)
    assert(bulk.requests.forall(_.updateSingleCardinalityProperties))
  }

  test("same runId with different table content is a conflict, not an overwrite") {
    val kv     = InMemoryKeyValueStore(settings.dynamo)
    val retry  = Retry(settings.retry, RecordingSleeper(), () => 0.0)
    val loader = NeptuneLoader(
      settings,
      InMemoryObjectStore(),
      FakeBulkLoader(),
      kv,
      retry,
      FixedClock(5L),
      LoadMode.Production,
      loaderCommit
    )
    val rows = neptuneRows()
    val m1   = manifest(LoadTarget.Neptune, runId("C1"), neptuneTables(rows))
    assert(loader.load(m1, MapRowSource(rows)).isRight)
    val changed = m1.copy(tables =
      m1.tables.map(t =>
        if t.table == "nodes_work" then
          t.copy(fingerprint = Fingerprint(FingerprintAlgorithm.SparkMurmur3RowHashSum, "42"))
        else t
      )
    )
    assert(
      loader.load(changed, MapRowSource(rows)).left.exists(_.isInstanceOf[LoadRefusal.Conflict])
    )
  }

  // ---------------------------------------------------------------- Phase 7 repair (F1-F5, F11, F13)
  private def set(r: Row, c: String, v: Cell): Row = Row(r.cells.updated(c, v))

  private def withCoauthor0(f: Row => Row): Map[String, Seq[Row]] =
    val rows = neptuneRows()
    rows.updated(
      "edges_coauthored",
      rows("edges_coauthored").updated(0, f(rows("edges_coauthored")(0)))
    )

  private def rejectedAs(p: NeptunePlan, key: String, reason: String): Boolean =
    p.rejected.exists(r => r.key == key && r.reason == reason)

  test(
    "F1: duplicated evidence work IDs or a count other than the distinct evidence are rejected"
  ) {
    val dup = plan(
      withCoauthor0(r =>
        set(
          set(r, "workIds", Cell.StrArr(List(w1.value, w1.value))),
          "jointPublicationCount",
          Cell.LongV(2)
        )
      )
    )
    val inflated = plan(withCoauthor0(r => set(r, "jointPublicationCount", Cell.LongV(5))))
    List(dup -> "repeats work IDs", inflated -> "5 != 1 distinct").foreach { (p, msg) =>
      val r = p.rejected.find(_.key == e12.value)
      assert(
        r.exists(x => x.reason == "unsupported_coauthor_edge" && x.detail.contains(msg)),
        p.rejected
      )
      assert(!file(p, "edges_coauthored").column(":ID").contains(e12.value))
    }
    // the evidence count written equals the joint publication count
    val ok12 = file(plan(), "edges_coauthored")
    val i    = ok12.column(":ID").indexOf(e12.value)
    assert(ok12.column("evidenceCount:Long")(i) == ok12.column("jointPublicationCount:Long")(i))
  }

  test("F2: a coauthor edge ID replayed onto another pair, window or policy is rejected") {
    val swapped = plan(
      neptuneRows().updated(
        "edges_coauthored",
        Seq(
          coauthorRow(a12.value, b12.value, e23.value, List(w1.value)),
          coauthorRow(a23.value, b23.value, e12.value, List(w2.value))
        )
      )
    )
    assert(file(swapped, "edges_coauthored").lines.isEmpty)
    assert(
      swapped.rejected.map(r => r.key -> r.reason).toSet ==
        Set(e23.value -> "edge_id_mismatch", e12.value -> "edge_id_mismatch")
    )

    val otherWindow = ok(CoauthorEdgeId.of(a12, b12, TimeWindow(2019, 2020), policy)).value
    assert(
      rejectedAs(
        plan(withCoauthor0(r => set(r, "edgeId", Cell.Str(otherWindow)))),
        otherWindow,
        "edge_id_mismatch"
      )
    )

    val disagrees = plan(withCoauthor0(r => set(r, "windowStart", Cell.IntV(2019))))
    assert(rejectedAs(disagrees, e12.value, "window_mismatch"))

    val rows = neptuneRows()
    val m0   = manifest(LoadTarget.Neptune, runId("p3"), neptuneTables(rows))
    val v2   = m0.copy(provenance =
      m0.provenance.copy(parameters = StringMap(Map("graph.policyVersion" -> "v2")))
    )
    val p2 = NeptunePlanner.plan(v2, rows).fold(r => fail(r.toString), identity)
    assert(p2.rejected.count(_.reason == "edge_id_mismatch") == 2)
  }

  test("F2: a COAUTHORED_WITH table is refused when the provenance lacks graph.policyVersion") {
    val rows = neptuneRows()
    val m0   = manifest(LoadTarget.Neptune, runId("p4"), neptuneTables(rows))
    List(Map("windows" -> "2020-2021"), Map("graph.policyVersion" -> " ")).foreach { ps =>
      val m = m0.copy(provenance = m0.provenance.copy(parameters = StringMap(ps)))
      NeptunePlanner.plan(m, rows) match
        case Left(LoadRefusal.TableInvalid("edges_coauthored", es)) =>
          assert(es.exists(_.contains("graph.policyVersion")))
        case other => fail(s"expected the coauthor table to be refused, got $other")
    }
  }

  test("F3: edge endpoints must be vertices of the expected labels") {
    val (wa, wb) =
      if IdOrder.compare(w1.value, w2.value) < 0 then (w1.value, w2.value) else (w2.value, w1.value)
    val co = plan(withCoauthor0(r => set(set(r, "a", Cell.Str(wa)), "b", Cell.Str(wb))))
    assert(rejectedAs(co, e12.value, "wrong_endpoint_label"))
    assert(!file(co, "edges_coauthored").lines.exists(l => l(1) == wa))

    def edgeCase(table: String, i: Int, col: String, value: String) =
      val rows = neptuneRows()
      val p    =
        plan(rows.updated(table, rows(table).updated(i, set(rows(table)(i), col, Cell.Str(value)))))
      assert(
        p.rejected.exists(r => r.table == table && r.reason == "wrong_endpoint_label"),
        (table, p.rejected)
      )
      assert(file(p, table).lines.size == rows(table).size - 1, table)
    edgeCase("edges_authored", 1, "researcherId", w2.value) // AUTHORED from a Work
    edgeCase("edges_published_in", 0, "venueId", r1.value)  // PUBLISHED_IN to a Researcher
    edgeCase("edges_affiliated", 0, "institutionId", venue) // AFFILIATED_WITH to a Venue
    assert(
      EdgeEndpoints.labels == Map(
        "COAUTHORED_WITH" -> ("Researcher", "Researcher"),
        "AUTHORED"        -> ("Researcher", "Work"),
        "PUBLISHED_IN"    -> ("Work", "Venue"),
        "AFFILIATED_WITH" -> ("Researcher", "Institution")
      )
    )
  }

  test("F3: an edge label without expected endpoint labels refuses its table") {
    val rows = neptuneRows()
    val m0   = manifest(LoadTarget.Neptune, runId("p5"), neptuneTables(rows))
    val m    = m0.copy(tables =
      m0.tables.map(t =>
        if t.table == "edges_published_in" then
          t.copy(neptune = edge("CITES", "workId", "venueId", true))
        else t
      )
    )
    assert(NeptunePlanner.plan(m, rows).left.exists {
      case LoadRefusal.TableInvalid("edges_published_in", _) => true
      case _                                                 => false
    })
  }

  test("F13: rejections are sorted, so identical inputs give the same report every time") {
    val extra = (1 to 6).map(ResearcherIdHelper.sc)
    val rows0 = neptuneRows()
    val rows  = rows0
      .updated("nodes_researcher", rows0("nodes_researcher") ++ extra.map(researcherRow(_, "X")))
      .updated(
        "components",
        rows0("components") ++ extra.flatMap(id => Seq(componentRow(id), componentRow(id)))
      )
    val p    = plan(rows)
    val keys = p.rejected.filter(_.reason == "duplicate_vertex_properties").map(_.key)
    assert(keys.size == 6 && keys == keys.sorted, keys)
    assert(p.rejected == p.rejected.sorted(using Rejection.ordering))
    val p2 = plan(rows.updated("components", rows("components").reverse))
    assert(Rejection.jsonLines(p2.rejected) == Rejection.jsonLines(p.rejected))
  }

  private final class World:
    val objects = InMemoryObjectStore()
    val bulk    = FakeBulkLoader()
    val kv      = InMemoryKeyValueStore(settings.dynamo)
    val retry   = Retry(settings.retry, RecordingSleeper(), () => 0.0)
    val loader  =
      NeptuneLoader(
        settings,
        objects,
        bulk,
        kv,
        retry,
        FixedClock(5L),
        LoadMode.Production,
        loaderCommit
      )
    val ledger = RunLedger(kv, settings.dynamo.runLedger, retry, FixedClock(5L))
    def entry(run: RunId, table: String): LedgerEntry =
      ledger.find(run, LoadTarget.Neptune, table).toOption.flatten.get

  private val nodeTables =
    List(
      "nodes_researcher",
      "nodes_work",
      "nodes_venue",
      "nodes_institution",
      "nodes_topic",
      "components"
    )
  private val edgeTables =
    List("edges_authored", "edges_published_in", "edges_affiliated", "edges_coauthored")

  test(
    "F4: confirm advances SUBMITTED to COMPLETED or COMPLETED_WITH_REJECTIONS; rejections are rerun"
  ) {
    val w    = World()
    val rows =
      withCoauthor0(r => set(r, "jointPublicationCount", Cell.LongV(5))) // one rejected edge
    val run = runId("F4a")
    val m   = manifest(LoadTarget.Neptune, run, neptuneTables(rows))
    assert(w.loader.load(m, MapRowSource(rows)).isRight)
    assert((nodeTables ++ edgeTables).forall(t => w.entry(run, t).status == LedgerStatus.Submitted))

    val st = w.loader.confirm(m).fold(r => fail(r.toString), identity)
    assert(w.bulk.statusCalls.sorted == List("load-1", "load-2"))
    assert(st("edges_coauthored") == LedgerStatus.CompletedWithRejections)
    assert(
      w.entry(run, "edges_coauthored").rejected == 1L && w
        .entry(run, "edges_coauthored")
        .written == 1L
    )
    assert((nodeTables ++ edgeTables.init).forall(t => st(t) == LedgerStatus.Completed), st)
    assert(w.entry(run, "nodes_work").detail("loadStatus") == "LOAD_COMPLETED")

    // a same-run rerun skips the COMPLETED tables only and loads the table with rejections again
    val again = w.loader.load(m, MapRowSource(rows)).fold(r => fail(r.toString), identity)
    assert(again.tablesLoaded == List("edges_coauthored"))
    assert(again.tablesSkipped == (nodeTables ++ edgeTables.init).sorted)
    assert(w.bulk.requests.size == 3 && w.bulk.requests.last.dependencies.isEmpty)
  }

  test(
    "F4: a failed bulk-load job marks its tables FAILED, and a same-run rerun loads them again"
  ) {
    val w = World()
    w.bulk.status = id => if id == "load-2" then "LOAD_FAILED" else "LOAD_COMPLETED"
    val rows = neptuneRows()
    val run  = runId("F4b")
    val m    = manifest(LoadTarget.Neptune, run, neptuneTables(rows))
    assert(w.loader.load(m, MapRowSource(rows)).isRight)
    val st = w.loader.confirm(m).fold(r => fail(r.toString), identity)
    assert(edgeTables.forall(t => st(t) == LedgerStatus.Failed), st)
    assert(nodeTables.forall(t => st(t) == LedgerStatus.Completed), st)
    assert(w.entry(run, "edges_authored").detail("loadStatus") == "LOAD_FAILED")
    val again = w.loader.load(m, MapRowSource(rows)).fold(r => fail(r.toString), identity)
    assert(again.tablesLoaded.sorted == edgeTables.sorted)
    assert(again.tablesSkipped == nodeTables.sorted)
  }

  test(
    "F4: a pending job keeps SUBMITTED; a same-run reload is refused, never skipped or duplicated"
  ) {
    val w = World()
    w.bulk.status = _ => "LOAD_IN_PROGRESS"
    val rows = neptuneRows()
    val run  = runId("F4c")
    val m    = manifest(LoadTarget.Neptune, run, neptuneTables(rows))
    assert(w.loader.load(m, MapRowSource(rows)).isRight)
    val again = w.loader.load(m, MapRowSource(rows))
    assert(
      again.left.exists {
        case LoadRefusal.Conflict(msg) => msg.contains("still pending")
        case _                         => false
      },
      again
    )
    assert(w.bulk.requests.size == 2, "no duplicate job")
    assert(w.loader.confirm(m).map(_.values.toSet) == Right(Set(LedgerStatus.Submitted)))
    w.bulk.status = _ => "LOAD_COMPLETED"
    val done = w.loader.load(m, MapRowSource(rows)).fold(r => fail(r.toString), identity)
    assert(done.tablesLoaded.isEmpty && done.tablesSkipped.size == 10)
  }

  test(
    "F5: the storage loader's code version and parameters are recorded next to the input provenance"
  ) {
    val w    = World()
    val run  = runId("F5n")
    val rows = neptuneRows()
    val out  = w.loader
      .load(manifest(LoadTarget.Neptune, run, neptuneTables(rows)), MapRowSource(rows))
      .fold(r => fail(r.toString), identity)
    val record = ujson.read(w.objects.text(out.reportKeys.find(_.contains("/load-run-")).get))
    assert(record("provenance")("codeVersion").str == cleanCommit)
    assert(record("loader")("codeVersion").str == loaderCommit)
    val params = record("loader")("parameters").obj
    List(
      "storage.retry.maxAttempts"      -> "3",
      "storage.retry.baseBackoffMs"    -> "100",
      "storage.vectorWriteBatchSize"   -> "2",
      "storage.neptuneResultRowLimit"  -> "3",
      "storage.neptuneQueryTimeoutMs"  -> "11000",
      "unverified.dynamo.maxItemBytes" -> DynamoLimits.MaxItemBytesUnverified.toString,
      "neptune.bulk.format"            -> "opencypher",
      "neptune.bulk.failOnError"       -> "true"
    ).foreach((k, v) => assert(params.get(k).map(_.str).contains(v), k))
    val e = w.entry(run, "edges_coauthored")
    assert(e.codeVersion == cleanCommit, "input provenance stays the producer commit")
    assert(e.detail("loaderCodeVersion") == loaderCommit)
    assert(ujson.read(e.detail("loaderParameters")) == record("loader")("parameters"))
  }

  test(
    "F11: startLoad is never retried; a failed submission leaves the entries STARTED to resume"
  ) {
    val w = World()
    w.bulk.startFailure = Some(StoreFailure.Retryable("timeout after the request was sent"))
    val rows = neptuneRows()
    val run  = runId("F11")
    val m    = manifest(LoadTarget.Neptune, run, neptuneTables(rows))
    assert(
      w.loader.load(m, MapRowSource(rows)).left.exists(_.isInstanceOf[LoadRefusal.StoreFailed])
    )
    assert(w.bulk.requests.size == 1, "one submission attempt only")
    assert(w.entry(run, "nodes_work").status == LedgerStatus.Started)
    w.bulk.startFailure = None
    assert(w.loader.load(m, MapRowSource(rows)).isRight)
    assert(w.bulk.requests.size == 3 && w.entry(run, "nodes_work").status == LedgerStatus.Submitted)
  }
