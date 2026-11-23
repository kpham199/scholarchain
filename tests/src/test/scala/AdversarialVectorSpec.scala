package scholarchain.adversarial

import org.scalatest.funsuite.AnyFunSuite
import scholarchain.core.*
import scholarchain.core.Validation.validate
import scholarchain.core.Ids.*
import scholarchain.core.GraphIds.*
import scholarchain.storage.*
import scholarchain.storage.StorageFixtures.*
import scholarchain.adversarial.StorageAdv.*

// Threat: S3 Vectors metadata that carries long text (cost, size limits, and text that is not
// hash-checked against S3), one vector key silently overwriting another, a vector whose key
// disagrees with its metadata (so filters return the wrong entity), or forged evidence IDs that
// the runtime later cites. Contract (storage VectorLoader): the key is a core SummaryId that must
// agree with kind, window and entityId; evidenceIds parse with the core parser; long text lives
// only in S3 under the semantic-context prefix; metadata is bounded (UNVERIFIED 40 KB total, 2 KB
// filterable, 10 keys); duplicate keys are rejected in every copy. Synthetic data only; all ports
// are in-memory fakes.
class AdversarialVectorSpec extends AnyFunSuite:
  import ColumnType.*

  private def keyOf(r: Row): String = r.str("summaryId").get

  private def withCell(r: Row, col: String, c: Cell): Row = Row(r.cells.updated(col, c))

  /** A summaries manifest with extra metadata columns declared in the manifest. */
  private def manifestWith(
      run: RunId,
      tables: List[(String, Seq[Row])],
      extraCols: List[ColumnSpec] = Nil,
      extraMeta: List[String] = Nil
  ): LoadManifest =
    val keys = vectorKeys.copy(metadataColumns = vectorKeys.metadataColumns ++ extraMeta)
    manifest(
      LoadTarget.S3Vectors,
      run,
      tables.map((name, rows) =>
        table(name, summaryCols ++ extraCols, rows.size.toLong, s3vectors = Some(keys))
      )
    )

  private def loadAll(m: LoadManifest, tables: List[(String, Seq[Row])], w: VectorWorld) =
    w.loader().load(m, MapRowSource(tables.toMap)).fold(r => fail(r.toString), identity)

  /** No semantic-context object was written for this vector key. */
  private def noTextObject(w: VectorWorld, key: String): Boolean =
    !w.objects.keys.exists(_.contains("/" + Hashing.sha256Hex(key) + "/"))

  private def stored(w: VectorWorld): Map[String, VectorRecord] =
    w.vectors.vectors.map((k, v) => k._2 -> v).toMap

  private val longRow  = summaryRows.head // text: "Researcher one " * 40 (600 characters)
  private val longText = longRow.str("text").get

  // ---------------------------------------------------------------- long text in metadata
  // Attack: the embedded text is put into metadata through another declared column, or the text
  // column itself is declared as metadata. Both are caught today (exact equality, column name).
  test("long text: the verbatim text in another metadata column, or the text column, is rejected") {
    val abs  = ColumnSpec("abstract", StringType, true)
    val rows = summaryRows
      .map(r => withCell(r, "abstract", Cell.Str("short note")))
      .updated(0, withCell(longRow, "abstract", Cell.Str(longText)))
    val m   = manifestWith(runId("lt-1"), List("summaries" -> rows), List(abs), List("abstract"))
    val w   = VectorWorld()
    val out = loadAll(m, List("summaries" -> rows), w)
    assert(out.rejected.exists(_.key == keyOf(longRow)), out.rejected)
    assert(!stored(w).contains(keyOf(longRow)))
    assert(out.written == 3)

    val m2 = manifestWith(runId("lt-2"), List("summaries" -> summaryRows), extraMeta = List("text"))
    val w2 = VectorWorld()
    val out2 = loadAll(m2, List("summaries" -> summaryRows), w2)
    assert(out2.written == 0 && out2.rejected.size == summaryRows.size, out2.rejected)
    assert(w2.vectors.vectors.isEmpty)
  }

  // FINDING (storage-engineer, VectorMetadata.errors): the only text check is exact string
  // equality with the embedded text, plus the text column name. A trivially altered copy of the
  // text (a trailing space, upper case) in any declared string column, or the exact text as an
  // element of a string-array column, passes and is stored as S3 Vectors metadata. The design
  // rule is "long text is never metadata; it lives in S3 under semantic-context".
  // STILL IGNORED (Phase 7 repair): this is review F6, deferred by the human as a known limitation
  // (needs a domain-engineer config key for a length bound plus a storage-engineer design). Owner:
  // storage-engineer (code) and domain-engineer (config key). Re-enabled run, 2026-11-22: FAILED at
  // AdversarialVectorSpec.scala:103, "List(trailing space, upper case, trimmed, array element) was
  // not empty".
  ignore("FINDING storage-engineer: altered copies of the text in any metadata key are rejected") {
    val abs                                        = ColumnSpec("abstract", StringType, true)
    val notes                                      = ColumnSpec("notes", StringArray, true)
    val smuggled: List[(String, Cell, ColumnSpec)] = List(
      ("trailing space", Cell.Str(longText + " "), abs),
      ("upper case", Cell.Str(longText.toUpperCase), abs),
      ("trimmed", Cell.Str(longText.trim), abs),
      ("array element", Cell.StrArr(List(longText)), notes)
    )
    val leaked = smuggled.flatMap { (name, cell, col) =>
      val filler = if col.`type` == StringArray then Cell.StrArr(List("n")) else Cell.Str("n")
      val rows   = summaryRows
        .map(r => withCell(r, col.name, filler))
        .updated(0, withCell(longRow, col.name, cell))
      val m =
        manifestWith(runId(s"lt-f-$name"), List("summaries" -> rows), List(col), List(col.name))
      val w = VectorWorld()
      loadAll(m, List("summaries" -> rows), w)
      Option.when(stored(w).contains(keyOf(longRow)))(name)
    }
    assert(leaked.isEmpty, s"text smuggled into stored metadata via: $leaked")
  }

  // Attack: metadata that is simply too large (a long filterable value, a huge evidence list, or
  // more keys than the index allows). Each must be rejected, never sent to S3 Vectors.
  test(
    "oversized metadata: long filterable value, huge evidence list, too many keys are rejected"
  ) {
    val abs  = ColumnSpec("abstract", StringType, true)
    val big  = "x" * 3000 // above the UNVERIFIED 2 KB filterable bound, not the text
    val rows = summaryRows
      .map(r => withCell(r, "abstract", Cell.Str("n")))
      .updated(1, withCell(summaryRows(1), "abstract", Cell.Str(big)))
    val m   = manifestWith(runId("big-1"), List("summaries" -> rows), List(abs), List("abstract"))
    val w   = VectorWorld()
    val out = loadAll(m, List("summaries" -> rows), w)
    assert(
      out.rejected.exists(r => r.key == keyOf(rows(1)) && r.reason == "metadata_out_of_bounds"),
      out.rejected
    )
    assert(!stored(w).contains(keyOf(rows(1))))

    val manyIds = (0 until 2000).map(i => ok(WorkId.fromDblpKey(s"conf/x/p$i")).value).toList
    val huge = summaryRows.updated(2, withCell(summaryRows(2), "evidenceIds", Cell.StrArr(manyIds)))
    val w2   = VectorWorld()
    val out2 = loadAll(vectorManifest(runId("big-2"), huge), List("summaries" -> huge), w2)
    assert(
      out2.rejected.exists(r => r.key == keyOf(huge(2)) && r.reason == "metadata_out_of_bounds"),
      out2.rejected
    )
    assert(!stored(w2).contains(keyOf(huge(2))))

    val x1   = ColumnSpec("x1", StringType, true)
    val x2   = ColumnSpec("x2", StringType, true)
    val wide =
      summaryRows.map(r => withCell(withCell(r, "x1", Cell.Str("a")), "x2", Cell.Str("b")))
    val m3 = manifestWith(runId("big-3"), List("summaries" -> wide), List(x1, x2), List("x1", "x2"))
    val w3 = VectorWorld()
    val out3 = loadAll(m3, List("summaries" -> wide), w3)
    assert(out3.written == 0 && w3.vectors.vectors.isEmpty, s"11 metadata keys: ${out3.rejected}")
  }

  // FINDING (storage-engineer, VectorLoader.storeTexts): the metadata bounds are checked only
  // after the text has been written to S3 under semantic-context, so a vector rejected for its
  // metadata still leaves a stored text object behind (S3 writes happen for refused data). The
  // row checks in `candidates` run before any write; the bounds check should too.
  // FIXED (Phase 7 repair, review F9): metadata is checked before any text is stored. Re-enabled.
  test("FINDING storage-engineer: a vector rejected for metadata bounds writes no text object") {
    val abs  = ColumnSpec("abstract", StringType, true)
    val rows = summaryRows
      .map(r => withCell(r, "abstract", Cell.Str("n")))
      .updated(1, withCell(summaryRows(1), "abstract", Cell.Str("x" * 3000)))
    val m =
      manifestWith(runId("big-orphan"), List("summaries" -> rows), List(abs), List("abstract"))
    val w   = VectorWorld()
    val out = loadAll(m, List("summaries" -> rows), w)
    assert(out.rejected.exists(_.key == keyOf(rows(1))))
    assert(noTextObject(w, keyOf(rows(1))), s"orphan text object: ${w.objects.keys}")
  }

  // ---------------------------------------------------------------- duplicate keys
  // Attack: the same vector key placed so that the copies fall into different put batches
  // (batch size 2): positions 0 and 4.
  test("duplicate keys across batches: every copy is rejected and none is written") {
    val dup  = withCell(longRow, "text", Cell.Str("a different text for the same key"))
    val rows = summaryRows :+ dup
    val w    = VectorWorld()
    val out  = loadAll(vectorManifest(runId("dup-1"), rows), List("summaries" -> rows), w)
    assert(
      out.rejected.count(r => r.key == keyOf(longRow) && r.reason == "duplicate_vector_key") == 2
    )
    assert(!stored(w).contains(keyOf(longRow)))
    assert(noTextObject(w, keyOf(longRow)))
    assert(out.written == 3)
  }

  // FINDING (storage-engineer, VectorLoader.candidates): duplicate keys are detected per table
  // only. A manifest with two s3vectors tables that carry the same summary key routes both to the
  // same index; the second silently overwrites the first (or both go in one PutVectors call), and
  // nothing is rejected.
  // FIXED (Phase 7 repair, review F8): cross-table duplicates are rejected in every copy.
  test("FINDING storage-engineer: the same vector key in two tables of one load is rejected") {
    val a      = Seq(longRow)
    val b      = Seq(withCell(longRow, "text", Cell.Str("conflicting text for the same key")))
    val tables = List("summaries" -> a, "summaries_b" -> b)
    val m      = manifestWith(runId("dup-2"), tables)
    assert(m.validate == Nil, "fixture: the two-table manifest is valid for core")
    val w   = VectorWorld()
    val out = loadAll(m, tables, w)
    assert(out.rejected.count(_.key == keyOf(longRow)) == 2, out.rejected)
    assert(!stored(w).contains(keyOf(longRow)), "a cross-table duplicate key was written")
  }

  // ---------------------------------------------------------------- key versus metadata
  // Attack: a vector key (summaryId) that disagrees with its kind, window or entityId metadata.
  test("a summaryId that disagrees with kind, window or entityId metadata is rejected") {
    val r     = summaryRows(1) // researcher r2
    val other = ok(SummaryId.of(SummaryKind.Researcher, TimeWindow(2019, 2020), r2.value)).value
    val cases: List[(String, Row)] = List(
      ("kind community", withCell(r, "kind", Cell.Str("community"))),
      ("kind upper case", withCell(r, "kind", Cell.Str("Researcher"))),
      ("kind padded", withCell(r, "kind", Cell.Str("researcher "))),
      ("window other", withCell(r, "window", Cell.Str("2019-2020"))),
      ("window padded", withCell(r, "window", Cell.Str(windowLabel + " "))),
      ("entity other", withCell(r, "entityId", Cell.Str(r1.value))),
      ("entity padded", withCell(r, "entityId", Cell.Str(r2.value + " "))),
      ("entity upper", withCell(r, "entityId", Cell.Str(r2.value.toUpperCase))),
      ("key other window", withCell(r, "summaryId", Cell.Str(other))),
      ("key upper prefix", withCell(r, "summaryId", Cell.Str("SUM:" + keyOf(r).drop(4)))),
      ("key trailing space", withCell(r, "summaryId", Cell.Str(keyOf(r) + " "))),
      ("key of another kind", withCell(r, "summaryId", Cell.Str(r2.value)))
    )
    cases.foreach { (name, bad) =>
      val rows = summaryRows.updated(1, bad)
      val w    = VectorWorld()
      val out  = loadAll(vectorManifest(runId(s"kv-$name"), rows), List("summaries" -> rows), w)
      val k    = keyOf(bad)
      assert(out.rejected.exists(_.key == k), s"$name: ${out.rejected}")
      assert(!stored(w).contains(k), s"$name was stored")
      assert(noTextObject(w, k), s"$name: text written for a rejected vector")
      assert(out.written == 3, name)
    }
  }

  // ---------------------------------------------------------------- forged evidence IDs
  // Attack: evidence IDs with forged, mis-cased, lookalike or empty prefixes, alone or mixed with
  // valid IDs. The runtime cites these IDs, so each must parse with the core parser.
  test("evidenceIds with forged prefixes are rejected before any write") {
    val hex      = r2.value.drop(7)
    val cyrillic = 0x0456.toChar // CYRILLIC SMALL LETTER BYELORUSSIAN-UKRAINIAN I, looks like 'i'
    val forged   = List(
      "RID:sc:" + hex,
      "rid:SC:" + hex,
      "rid:sc:" + hex.toUpperCase,
      s"r${cyrillic}d:sc:" + hex,
      "rid:orcid:0000-0002-1825-0098",
      "work:fake:x",
      "Work:dblp:conf/example/Paper1",
      "evil:x",
      "venue:",
      "cae:" + "0" * 63,
      " " + r1.value,
      r1.value + "\n",
      "",
      "sum:researcher:2020-2021:" + r1.value + ":x"
    )
    forged.zipWithIndex.foreach { (bad, i) =>
      List(List(bad), List(r1.value, bad)).foreach { ids =>
        val rows =
          summaryRows.updated(1, withCell(summaryRows(1), "evidenceIds", Cell.StrArr(ids)))
        val w   = VectorWorld()
        val m   = vectorManifest(runId(s"ev-$i-${ids.size}"), rows)
        val out = loadAll(m, List("summaries" -> rows), w)
        val k   = keyOf(rows(1))
        assert(
          out.rejected.exists(r => r.key == k && r.reason == "malformed_metadata"),
          s"[$bad] $ids"
        )
        assert(!stored(w).contains(k) && noTextObject(w, k), s"[$bad] written")
      }
    }
    val empty = summaryRows.updated(1, withCell(summaryRows(1), "evidenceIds", Cell.StrArr(Nil)))
    val w     = VectorWorld()
    val out   = loadAll(vectorManifest(runId("ev-empty"), empty), List("summaries" -> empty), w)
    assert(out.rejected.exists(_.key == keyOf(empty(1))), "an empty evidence list was accepted")
  }

  // Attack: metadata keys reserved for the loader (textKey, textSha256, runId) supplied by the
  // export to point the runtime at another text object or run. The loader must own these values.
  test("reserved metadata keys from the export never override the loader's values") {
    val reserved = List("textKey", "textSha256", "runId").map(n => ColumnSpec(n, StringType, true))
    val forged   = "semantic-context/forged"
    val rows     = summaryRows.map(r =>
      reserved.foldLeft(r)((acc, c) => withCell(acc, c.name, Cell.Str(forged)))
    )
    val run = runId("reserved")
    val m   = manifestWith(run, List("summaries" -> rows), reserved, reserved.map(_.name))
    val w   = VectorWorld()
    loadAll(m, List("summaries" -> rows), w)
    assert(stored(w).nonEmpty, "fixture: some vectors must load")
    stored(w).values.foreach { v =>
      assert(v.metadata.get("runId") == Some(MetaValue.MStr(run.value)), v.metadata)
      v.metadata.get("textKey") match
        case Some(MetaValue.MStr(k)) => assert(w.objects.keys.contains(k), s"textKey $k not stored")
        case other                   => fail(s"textKey: $other")
      v.metadata.get("textSha256") match
        case Some(MetaValue.MStr(h)) => assert(h.matches("[0-9a-f]{64}"), h)
        case other                   => fail(s"textSha256: $other")
    }
  }
