package scholarchain.storage

import org.scalatest.funsuite.AnyFunSuite
import scholarchain.core.*
import scholarchain.core.Ids.*
import scholarchain.core.GraphIds.*
import scholarchain.storage.StorageFixtures.*

/** S3 Vectors loading: keys, metadata, long text in S3, batches, retries, rejections, idempotency.
  */
class VectorLoadContractSpec extends AnyFunSuite:
  private final class World(
      fail: (String, Seq[String], Int) => Option[StoreFailure] = (_, _, _) => None,
      s: StorageSettings = settings
  ):
    val objects  = InMemoryObjectStore()
    val vectors  = InMemoryVectorStore(fail)
    val embedder = DeterministicEmbedder(s.vectors.embeddingModelId, s.vectors.embeddingDimensions)
    val kv       = InMemoryKeyValueStore(s.dynamo)
    val sleeper  = RecordingSleeper()
    val retry    = Retry(s.retry, sleeper, () => 0.5)
    val loader   =
      VectorLoader(
        s,
        objects,
        vectors,
        embedder,
        kv,
        retry,
        FixedClock(7L),
        LoadMode.Production,
        loaderCommit
      )

    def load(run: RunId, rows: Seq[Row]) =
      loader.load(vectorManifest(run, rows), MapRowSource(Map("summaries" -> rows)))

  private val ix = settings.vectors.indexes

  test("serialization: stable keys, index routing and compact metadata per index") {
    val w   = World()
    val run = runId("V1")
    val out = w.load(run, summaryRows).fold(r => fail(r.toString), identity)
    assert(out.written == 4 && out.rejected.isEmpty)
    val byIndex = w.vectors.vectors.keys.groupMap(_._1)(_._2)
    val sid     = ok(SummaryId.of(SummaryKind.Researcher, window, r1.value)).value
    assert(byIndex(ix.researcherProfile).toSet.contains(sid))
    assert(byIndex(ix.collaborationCommunity).size == 1)
    assert(byIndex(ix.collaborationPath).size == 1)
    assert(!byIndex.contains(ix.paperAbstract) && !byIndex.contains(ix.topicInstitutionSummary))

    val rec = w.vectors.vectors((ix.researcherProfile, sid))
    assert(rec.data.size == settings.vectors.embeddingDimensions)
    assert(
      rec.metadata.keySet == Set(
        "kind",
        "entityId",
        "window",
        "evidenceIds",
        "communitiesConverged",
        "communityRounds",
        "textKey",
        "textSha256",
        "runId"
      )
    )
    assert(rec.metadata("kind") == MetaValue.MStr("researcher"))
    assert(rec.metadata("window") == MetaValue.MStr(windowLabel))
    assert(rec.metadata("evidenceIds") == MetaValue.MStrList(List(r1.value, w1.value)))
    assert(rec.metadata("runId") == MetaValue.MStr(run.value))
  }

  test("long text never in vector metadata: it is in S3 under semantic-context with key and hash") {
    val w = World()
    assert(w.load(runId("V2"), summaryRows).isRight)
    val text = "Researcher one " * 40
    w.vectors.vectors.values.foreach { v =>
      v.metadata.values.foreach {
        case MetaValue.MStr(s) => assert(s.length < 200 && !s.contains("Researcher one Researcher"))
        case _                 => ()
      }
      assert(VectorMetadata.byteSize(v.metadata) <= S3VectorsLimits.MaxMetadataBytesUnverified)
    }
    val sid = ok(SummaryId.of(SummaryKind.Researcher, window, r1.value)).value
    val md  = w.vectors.vectors((ix.researcherProfile, sid)).metadata
    val key = md("textKey").asInstanceOf[MetaValue.MStr].v
    assert(key.startsWith("semantic-context/" + ix.researcherProfile + "/"))
    assert(w.objects.text(key) == text)
    assert(md("textSha256") == MetaValue.MStr(Hashing.sha256Hex(text)))
    val meta = w.objects.objects(("example-data-bucket", key))._2
    assert(meta.sha256 == Hashing.sha256Hex(text) && meta.sourceRefs.head == sid)
    assert(VectorMetadata.errors(Map("text" -> MetaValue.MStr("t")), "t", "text").nonEmpty)
    assert(VectorMetadata.errors(Map("summary" -> MetaValue.MStr(text)), text, "text").nonEmpty)
  }

  test("batch writes are sized by storage.vectorWriteBatchSize") {
    val many = (1 to 5).map(i =>
      summaryRow(SummaryKind.Researcher, ResearcherIdHelper.sc(i), s"text $i", List(r1.value))
    )
    val w = World()
    assert(w.load(runId("V3"), many).isRight)
    assert(w.vectors.putCalls.map(_._2.size) == List(2, 2, 1))
    assert(w.embedder.calls == List(2, 2, 1))
  }

  test("duplicate vector keys: every copy is rejected and reported to S3") {
    val dup = summaryRows :+ summaryRows.head
    val w   = World()
    val run = runId("V4")
    val out = w.load(run, dup).fold(r => fail(r.toString), identity)
    assert(out.written == 3)
    assert(out.rejected.count(_.reason == "duplicate_vector_key") == 2)
    val report = out.reportKeys.find(_.contains("/rejected-s3vectors-")).get
    assert(report.startsWith("reports/s3vectors/" + run.pathSegment + "/"))
    val lines = w.objects.text(report).linesIterator.toList
    assert(lines.size == 2)
    assert(upickle.default.read[Rejection](lines.head).reason == "duplicate_vector_key")
  }

  test("missing and malformed metadata are rejected, not written") {
    val base        = summaryRows
    val missing     = Row(base(0).cells.updated("evidenceIds", Cell.Null))
    val wrongKind   = Row(base(1).cells.updated("kind", Cell.Str("community")))
    val badEvidence = Row(base(2).cells.updated("evidenceIds", Cell.StrArr(List("nope:1"))))
    val badWindow   = Row(base(3).cells.updated("window", Cell.Str("2019-2020")))
    val w           = World()
    val out         = w
      .load(runId("V5"), Seq(missing, wrongKind, badEvidence, badWindow))
      .fold(r => fail(r.toString), identity)
    assert(out.written == 0)
    assert(
      out.rejected.map(_.reason).sorted == List(
        "malformed_metadata",
        "malformed_metadata",
        "malformed_metadata",
        "missing_metadata"
      )
    )
    assert(w.vectors.vectors.isEmpty)
  }

  test("idempotent reload: same runId skipped; a new runId upserts by the same stable key") {
    val w  = World()
    val r1 = runId("V6")
    assert(w.load(r1, summaryRows).isRight)
    val calls = w.vectors.putCalls.size
    val again = w.load(r1, summaryRows).fold(r => fail(r.toString), identity)
    assert(again.tablesSkipped == List("summaries") && again.written == 0)
    assert(w.vectors.putCalls.size == calls)
    val r2 = runId("V7")
    assert(w.load(r2, summaryRows).isRight)
    assert(w.vectors.vectors.size == 4, "same keys, no duplicates")
    assert(w.vectors.vectors.values.forall(_.metadata("runId") == MetaValue.MStr(r2.value)))
  }

  test(
    "embedding provenance: model, version, dimensions, dataset version and indexes in the ledger"
  ) {
    val w   = World()
    val run = runId("V8")
    assert(w.load(run, summaryRows).isRight)
    val ledger = RunLedger(w.kv, settings.dynamo.runLedger, w.retry, FixedClock(7L))
    val e      = ledger.find(run, LoadTarget.S3Vectors, "summaries").toOption.flatten.get
    assert(e.status == LedgerStatus.Completed && e.written == 4)
    assert(e.detail("embeddingModelId") == "example-embedding-model")
    assert(e.detail("embeddingModelVersion") == "local-fake-sha256-v1")
    assert(e.detail("embeddingDimensions") == "8")
    assert(e.detail("datasetVersion") == "2026-11-01")
    assert(
      e.detail("indexes").split(",").toSet == Set(
        ix.researcherProfile,
        ix.collaborationCommunity,
        ix.collaborationPath
      )
    )
  }

  test("an embedder that does not match the configured model or dimensions is refused") {
    val w = World(s = settingsWith(Map("models.embeddingDimensions" -> "16")))
    val l = VectorLoader(
      settings,
      w.objects,
      w.vectors,
      w.embedder,
      w.kv,
      w.retry,
      FixedClock(0L),
      LoadMode.Production,
      loaderCommit
    )
    assert(
      l.load(
        vectorManifest(runId("V9"), summaryRows),
        MapRowSource(Map("summaries" -> summaryRows))
      ).left
        .exists(_.isInstanceOf[LoadRefusal.Conflict])
    )
  }

  test(
    "bounded retries with backoff; a batch that keeps failing is split and failures are rejected"
  ) {
    // first two calls throttle, then succeed
    val w1   = World((_, _, n) => Option.when(n <= 2)(StoreFailure.Retryable("throttled")))
    val out1 = w1.load(runId("V10"), summaryRows).fold(r => fail(r.toString), identity)
    assert(out1.written == 4 && out1.rejected.isEmpty)
    assert(w1.sleeper.sleeps == List(50L, 100L)) // jitter 0.5 * 100 * 2^(n-1)

    // one key is permanently invalid: its batch fails, then single puts isolate it
    val badKey = ok(SummaryId.of(SummaryKind.Researcher, window, r2.value)).value
    val w2     = World((_, keys, _) =>
      Option.when(keys.contains(badKey))(StoreFailure.Fatal("ValidationException"))
    )
    val out2 = w2.load(runId("V11"), summaryRows).fold(r => fail(r.toString), identity)
    assert(out2.written == 3)
    assert(out2.rejected.map(r => r.key -> r.reason) == List(badKey -> "put_failed"))
    assert(out2.reportKeys.exists(_.contains("rejected-s3vectors-")))
  }

  // ---------------------------------------------------------------- Phase 7 repair (F4, F5, F8, F9)
  private def vtable(
      name: String,
      rows: Seq[Row],
      extra: List[ColumnSpec] = Nil,
      meta: List[String] = Nil
  ) =
    table(
      name,
      summaryCols ++ extra,
      rows.size.toLong,
      s3vectors = Some(vectorKeys.copy(metadataColumns = vectorKeys.metadataColumns ++ meta))
    )

  private def entry(w: World, run: RunId, table: String): LedgerEntry =
    RunLedger(w.kv, settings.dynamo.runLedger, w.retry, FixedClock(7L))
      .find(run, LoadTarget.S3Vectors, table)
      .toOption
      .flatten
      .get

  test("F4: per-table ledger status and written count; a table with rejections is never skipped") {
    val bad  = Row(summaryRows(0).cells.updated("evidenceIds", Cell.Null))
    val tblA = summaryRows.updated(0, bad) // 3 good, 1 rejected
    val tblB = (1 to 3).map(i =>
      summaryRow(SummaryKind.Researcher, ResearcherIdHelper.sc(i), s"text $i", List(r1.value))
    )
    val run = runId("V-F4")
    val m   = manifest(
      LoadTarget.S3Vectors,
      run,
      List(vtable("summaries", tblA), vtable("summaries_b", tblB))
    )
    val src = MapRowSource(Map("summaries" -> tblA, "summaries_b" -> tblB))
    val w   = World()
    val out = w.loader.load(m, src).fold(r => fail(r.toString), identity)
    assert(out.written == 6)
    val a = entry(w, run, "summaries")
    val b = entry(w, run, "summaries_b")
    assert(
      a.status == LedgerStatus.CompletedWithRejections && a.rejected == 1L && a.written == 3L,
      a
    )
    assert(b.status == LedgerStatus.Completed && b.rejected == 0L && b.written == 3L, b)
    val again = w.loader.load(m, src).fold(r => fail(r.toString), identity)
    assert(again.tablesLoaded == List("summaries") && again.tablesSkipped == List("summaries_b"))
  }

  test(
    "F4: a table whose puts all fail is COMPLETED_WITH_REJECTIONS with its count, not COMPLETED"
  ) {
    val w   = World((_, _, _) => Some(StoreFailure.Fatal("ValidationException")))
    val run = runId("V-F4b")
    val out = w.load(run, summaryRows).fold(r => fail(r.toString), identity)
    assert(out.written == 0 && out.rejected.size == 4)
    val e = entry(w, run, "summaries")
    assert(e.status == LedgerStatus.CompletedWithRejections && e.rejected == 4L && e.written == 0L)
    assert(
      w.load(run, summaryRows).map(_.tablesLoaded) == Right(List("summaries")),
      "rerun loads it"
    )
  }

  test(
    "F5: EmbeddingRun records the storage loader commit and parameters; the input commit apart"
  ) {
    val w      = World()
    val run    = runId("V-F5")
    val out    = w.load(run, summaryRows).fold(r => fail(r.toString), identity)
    val record = ujson.read(w.objects.text(out.reportKeys.find(_.contains("/load-run-")).get))
    assert(record("loader")("codeVersion").str == loaderCommit)
    assert(record("provenance")("codeVersion").str == cleanCommit)
    val er = upickle.default.read[EmbeddingRun](record("detail")("embeddingRun").str)
    assert(er.codeVersion == loaderCommit, "the embedding is attributed to the storage loader")
    assert(er.inputCodeVersion == cleanCommit)
    List(
      "storage.vectorWriteBatchSize"         -> "2",
      "storage.retry.maxAttempts"            -> "3",
      "storage.retry.baseBackoffMs"          -> "100",
      "models.embeddingDimensions"           -> "8",
      "unverified.s3vectors.maxMetadataKeys" -> S3VectorsLimits.MaxMetadataKeysUnverified.toString,
      "unverified.s3vectors.maxMetadataBytes" -> S3VectorsLimits.MaxMetadataBytesUnverified.toString,
      "unverified.s3vectors.maxKeyLength" -> S3VectorsLimits.MaxKeyLengthUnverified.toString
    ).foreach((k, v) => assert(er.parameters.get(k).contains(v), k))
    val e = entry(w, run, "summaries")
    assert(
      e.detail("loaderCodeVersion") == loaderCommit && e.detail("inputCodeVersion") == cleanCommit
    )
    assert(ujson.read(e.detail("loaderParameters")) == record("loader")("parameters"))
  }

  test(
    "F8: the same vector key in two tables of one load is rejected in every copy, never written"
  ) {
    val a   = Seq(summaryRows.head)
    val b   = Seq(Row(summaryRows.head.cells.updated("text", Cell.Str("conflicting text"))))
    val run = runId("V-F8")
    val m   =
      manifest(LoadTarget.S3Vectors, run, List(vtable("summaries", a), vtable("summaries_b", b)))
    val w   = World()
    val out = w.loader
      .load(m, MapRowSource(Map("summaries" -> a, "summaries_b" -> b)))
      .fold(r => fail(r.toString), identity)
    val key = summaryRows.head.str("summaryId").get
    assert(
      out.rejected.map(r => (r.table, r.key, r.reason)) == List(
        ("summaries", key, "duplicate_vector_key"),
        ("summaries_b", key, "duplicate_vector_key")
      )
    )
    assert(w.vectors.vectors.isEmpty && w.vectors.putCalls.isEmpty)
    assert(!w.objects.keys.exists(_.startsWith("semantic-context/")))
  }

  test("F9: a vector rejected for metadata bounds writes no text object; accepted ones do") {
    val abs  = ColumnSpec("abstract", ColumnType.StringType, true)
    val rows = summaryRows.zipWithIndex.map((r, i) =>
      Row(r.cells.updated("abstract", Cell.Str(if i == 1 then "x" * 3000 else "n")))
    )
    val m = manifest(
      LoadTarget.S3Vectors,
      runId("V-F9"),
      List(vtable("summaries", rows, List(abs), List("abstract")))
    )
    val w   = World()
    val out =
      w.loader.load(m, MapRowSource(Map("summaries" -> rows))).fold(r => fail(r.toString), identity)
    val big = rows(1).str("summaryId").get
    assert(out.rejected.map(r => r.key -> r.reason) == List(big -> "metadata_out_of_bounds"))
    val texts = w.objects.keys.filter(_.startsWith("semantic-context/"))
    assert(!texts.exists(_.contains("/" + Hashing.sha256Hex(big) + "/")), texts)
    assert(texts.size == 3 && out.written == 3)
  }

/** Extra researcher IDs for batch tests. */
object ResearcherIdHelper:
  def sc(i: Int): String = "rid:sc:" + Hashing.sha256Hex(s"researcher-$i")
