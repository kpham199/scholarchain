package scholarchain.adversarial

import org.scalatest.funsuite.AnyFunSuite
import scholarchain.core.*
import scholarchain.core.Validation.validate
import scholarchain.core.Ids.*
import scholarchain.storage.*
import scholarchain.storage.StorageFixtures.*
import scholarchain.adversarial.StorageAdv.*

// Threat: the graph store holds IDs that differ from the Spark export (so evidence IDs cited by
// summaries, bundles and answers point nowhere or to the wrong element), or a COAUTHORED_WITH
// edge whose evidence is forged, so the runtime cites a collaboration that the data does not
// support. Contract (storage NeptunePlanner): vertex :ID is the export ID verbatim, parsed as the
// core ID of its label; COAUTHORED_WITH :ID is the export edgeId (a core CoauthorEdgeId); the
// edge is rejected unless its workIds evidence is a non-empty list of Work IDs that are Work
// vertices of this load, count >= 1, years ordered, window valid; undirected pairs are
// canonical. All IDs are synthetic (StorageFixtures); nothing touches AWS.
class AdversarialNeptuneSpec extends AnyFunSuite:

  private def planOf(rows: Map[String, Seq[Row]], m0: Option[LoadManifest] = None): NeptunePlan =
    val m = m0.getOrElse(manifest(LoadTarget.Neptune, runId("adv-plan"), neptuneTables(rows)))
    NeptunePlanner.plan(m, rows).fold(r => fail(r.toString), identity)

  private def file(p: NeptunePlan, table: String): CsvFile = p.files.find(_.table == table).get

  /** Every ID that reached any CSV, in any ID column. */
  private def allIds(p: NeptunePlan): Set[String] =
    p.files.flatMap { f =>
      List(":ID", ":START_ID", ":END_ID").filter(f.header.contains).flatMap(f.column)
    }.toSet

  private def updateRow(
      rows: Map[String, Seq[Row]],
      table: String,
      i: Int
  )(f: Row => Row): Map[String, Seq[Row]] =
    rows.updated(table, rows(table).updated(i, f(rows(table)(i))))

  private def set(r: Row, col: String, c: Cell): Row = Row(r.cells.updated(col, c))

  /** Minimal RFC 4180 reader, to check what a CSV consumer actually sees. */
  private def parseCsv(text: String): List[List[String]] =
    val out    = List.newBuilder[List[String]]
    var row    = List.newBuilder[String]
    val field  = new StringBuilder
    var i      = 0
    var quoted = false
    while i < text.length do
      val ch = text.charAt(i)
      if quoted then
        if ch == '"' && i + 1 < text.length && text.charAt(i + 1) == '"' then
          field += '"'; i += 1
        else if ch == '"' then quoted = false
        else field += ch
      else if ch == '"' then quoted = true
      else if ch == ',' then
        row += field.toString; field.clear()
      else if ch == '\n' then
        row += field.toString; field.clear(); out += row.result(); row = List.newBuilder
      else field += ch
      i += 1
    out.result()

  // Hex of a rid:sc ID with one character replaced by a visually similar non-ASCII one.
  private def lookalike(id: String): String =
    val i   = id.lastIndexWhere(c => c.isDigit || ('a' to 'f').contains(c))
    val c   = id.charAt(i)
    val sub =
      if c.isDigit then (0xff10 + (c - '0')).toChar // full-width digit
      else if c == 'a' then '\u0430'                // Cyrillic a
      else if c == 'c' then '\u0441'                // Cyrillic es
      else if c == 'e' then '\u0435'                // Cyrillic ie
      else (0xff41 + (c - 'a')).toChar              // full-width letter
    id.updated(i, sub)

  // ---------------------------------------------------------------- ID equality
  // Attack: any normalization (trim, case, re-derivation) between the export and Neptune.
  test("ID equality: every vertex and coauthor edge ID in the CSV text is the export ID verbatim") {
    val rows = neptuneRows()
    val p    = planOf(rows)
    assert(p.rejected.isEmpty, p.rejected)
    def exportIds(table: String, col: String) = rows(table).flatMap(_.str(col)).toSet
    def csvIds(table: String)                 = parseCsv(file(p, table).text).tail.map(_.head).toSet
    assert(csvIds("nodes_researcher") == exportIds("nodes_researcher", "researcherId"))
    assert(csvIds("nodes_work") == exportIds("nodes_work", "workId"))
    assert(csvIds("nodes_venue") == exportIds("nodes_venue", "venueId"))
    assert(csvIds("nodes_institution") == exportIds("nodes_institution", "institutionId"))
    assert(csvIds("edges_coauthored") == exportIds("edges_coauthored", "edgeId"))
    val co = parseCsv(file(p, "edges_coauthored").text)
    assert(
      co.tail.map(r => (r(1), r(2))).toSet == rows("edges_coauthored")
        .map(r => (r.str("a").get, r.str("b").get))
        .toSet
    )
  }

  // Attack: a valid dblp work ID containing CSV metacharacters (',' and '"' are legal in a
  // token) must survive quoting byte for byte, so the loaded :ID equals the export ID.
  test("ID equality: IDs with CSV metacharacters survive the CSV round trip unchanged") {
    val odd   = ok(WorkId.fromDblpKey("conf/x/a,b\"c")).value
    val rows0 = neptuneRows()
    val rows  = rows0.updated("nodes_work", rows0("nodes_work") :+ workRow(odd, "odd, \"quoted\""))
    val p     = planOf(rows)
    assert(!p.rejected.exists(_.key == odd), p.rejected)
    val parsed = parseCsv(file(p, "nodes_work").text)
    assert(parsed.tail.map(_.head).toSet.contains(odd), parsed)
    assert(parsed.forall(_.size == parsed.head.size), "every CSV row has the header's width")
  }

  // ---------------------------------------------------------------- tampered vertex IDs
  // Attack: a vertex ID altered by a case change, padding, a prefix of another kind, or a
  // Unicode lookalike. It must be rejected and must not reach any CSV.
  test("tampered vertex IDs (case, padding, other kind, lookalike) are rejected, never loaded") {
    val r2v      = r2.value
    val tampered = List(
      "upper-case hex"         -> ("rid:sc:" + r2v.drop(7).toUpperCase),
      "upper-case prefix"      -> ("RID:sc:" + r2v.drop(7)),
      "trailing space"         -> (r2v + " "),
      "leading space"          -> (" " + r2v),
      "trailing newline"       -> (r2v + "\n"),
      "work ID as researcher"  -> w1.value,
      "venue ID as researcher" -> venue,
      "lookalike hex"          -> lookalike(r2v),
      "lookalike prefix"       -> ("r\u0456d:sc:" + r2v.drop(7)),
      "truncated hex"          -> r2v.dropRight(1),
      "ORCID bad checksum"     -> "rid:orcid:0000-0002-1825-0098"
    )
    tampered.foreach { (name, bad) =>
      val rows =
        updateRow(neptuneRows(), "nodes_researcher", 1)(r => set(r, "researcherId", Cell.Str(bad)))
      val p = planOf(rows)
      assert(
        p.rejected.exists(x => x.key == bad && x.reason == "malformed_vertex_id"),
        s"$name: ${p.rejected}"
      )
      assert(!file(p, "nodes_researcher").column(":ID").contains(bad), s"$name loaded")
      // w1 and the venue ID legitimately exist as Work and Venue vertices.
      if bad != w1.value && bad != venue then
        assert(!allIds(p).contains(bad), s"$name reached a CSV")
    }
  }

  // Attack: edges whose endpoints were tampered the same ways. They must be rejected (malformed
  // ID or dangling endpoint) and the tampered ID must never reach a CSV.
  test("tampered edge endpoints are rejected as malformed or dangling, never loaded") {
    val variants: List[(String, String, String, String)] = List(
      (
        "authored researcher upper hex",
        "edges_authored",
        "researcherId",
        "rid:sc:" + r2.value.drop(7).toUpperCase
      ),
      ("authored researcher trailing space", "edges_authored", "researcherId", r2.value + " "),
      (
        "authored work case change",
        "edges_authored",
        "workId",
        w1.value.replace("Paper1", "paper1")
      ),
      ("authored work lookalike", "edges_authored", "workId", w1.value.replace("a", "\u0430")),
      ("affiliated institution case", "edges_affiliated", "institutionId", inst.toUpperCase),
      ("coauthor a lookalike", "edges_coauthored", "a", lookalike(a12.value)),
      ("coauthor b trailing space", "edges_coauthored", "b", b12.value + " ")
    )
    variants.foreach { (name, table, col, bad) =>
      val i    = if table == "edges_authored" then 1 else 0
      val rows = updateRow(neptuneRows(), table, i)(r => set(r, col, Cell.Str(bad)))
      val p    = planOf(rows)
      val rej  = p.rejected.filter(_.table == table)
      assert(
        rej.exists(x => Set("malformed_edge_id", "dangling_endpoint").contains(x.reason)),
        s"$name: ${p.rejected}"
      )
      assert(!allIds(p).contains(bad), s"$name reached a CSV")
      assert(file(p, table).lines.size == rows(table).size - 1, s"$name: exactly one edge dropped")
    }
  }

  // Attack: the COAUTHORED_WITH edge ID itself is tampered.
  test("tampered COAUTHORED_WITH edge IDs are rejected as malformed") {
    val e = e12.value
    List(
      "cae:" + e.drop(4).toUpperCase,
      "CAE:" + e.drop(4),
      e + " ",
      e.dropRight(1),
      "gae:" + e.drop(4),
      lookalike(e),
      ""
    ).foreach { bad =>
      val rows =
        updateRow(neptuneRows(), "edges_coauthored", 0)(r => set(r, "edgeId", Cell.Str(bad)))
      val p = planOf(rows)
      assert(p.rejected.exists(_.reason == "malformed_edge_id"), s"[$bad]: ${p.rejected}")
      assert(!file(p, "edges_coauthored").column(":ID").contains(bad))
    }
  }

  // ---------------------------------------------------------------- forged coauthor evidence
  private def coauthorWith(f: Row => Row): NeptunePlan =
    planOf(updateRow(neptuneRows(), "edges_coauthored", 0)(f))

  private def assertCoauthorRejected(p: NeptunePlan, reason: String, clue: String): Unit =
    assert(
      p.rejected.exists(x => x.table == "edges_coauthored" && x.reason == reason),
      s"$clue: ${p.rejected}"
    )
    assert(!file(p, "edges_coauthored").column(":ID").contains(e12.value), s"$clue: edge loaded")

  // Attack: evidence citing a work that is not in this load (it cannot be verified).
  test("forged evidence: a work ID that is not a Work vertex of the load is rejected") {
    val p = coauthorWith(r => set(r, "workIds", Cell.StrArr(List(wMissing.value))))
    assertCoauthorRejected(p, "unsupported_coauthor_edge", "missing work")
    val mixed = coauthorWith(r => set(r, "workIds", Cell.StrArr(List(w1.value, wMissing.value))))
    assertCoauthorRejected(mixed, "unsupported_coauthor_edge", "one real, one missing work")
  }

  // Attack: evidence of a non-work kind (a researcher, venue, edge or summary ID).
  test("forged evidence: non-work evidence kinds are rejected") {
    List(
      List(r1.value),
      List(venue),
      List(e23.value),
      List(w1.value, r2.value),
      List("WORK:dblp:conf/example/Paper1"),
      List(w1.value + " ")
    ).foreach { ids =>
      val p = coauthorWith(r => set(r, "workIds", Cell.StrArr(ids)))
      assertCoauthorRejected(p, "unsupported_coauthor_edge", ids.toString)
    }
  }

  // Attack: an edge with no evidence at all, or a null evidence column.
  test("forged evidence: an empty or null evidence list is rejected") {
    assertCoauthorRejected(
      coauthorWith(r => set(r, "workIds", Cell.StrArr(Nil))),
      "unsupported_coauthor_edge",
      "empty"
    )
    assertCoauthorRejected(
      coauthorWith(r => set(r, "workIds", Cell.Null)),
      "unsupported_coauthor_edge",
      "null"
    )
  }

  // FINDING (storage-engineer, NeptunePlanner.coauthorEvidence): the planner checks that every
  // evidence entry is a loaded Work, but not that the entries are distinct or that
  // jointPublicationCount equals their number. Spark builds workIds with
  // array_sort(collect_set(workId)) and jointPublicationCount = count(*) per pair, and Pipeline
  // checks weight == size(workIds) (modules/spark CoauthorGraph.scala:162-168,
  // Pipeline.scala:129). A forged row ["w1","w1"] with count 2, or ["w1"] with count 5, is
  // loaded today with an inflated count, and evidenceCount is written as the raw list size (2).
  // FIXED (Phase 7 repair, review F1): distinct evidence and count == evidence are enforced.
  test(
    "FINDING storage-engineer: duplicated evidence or a count above the evidence is rejected"
  ) {
    val dup = coauthorWith(r =>
      set(
        set(r, "workIds", Cell.StrArr(List(w1.value, w1.value))),
        "jointPublicationCount",
        Cell.LongV(2)
      )
    )
    assertCoauthorRejected(dup, "unsupported_coauthor_edge", "duplicated work ID, count 2")
    val inflated = coauthorWith(r => set(r, "jointPublicationCount", Cell.LongV(5)))
    assertCoauthorRejected(inflated, "unsupported_coauthor_edge", "one work, count 5")
  }

  // Attack: a self-loop and the reversed (non-canonical) pair of an undirected edge.
  test("forged pairs: a self-loop and a reversed pair are rejected") {
    val self = coauthorWith(r => set(set(r, "a", Cell.Str(a12.value)), "b", Cell.Str(a12.value)))
    assertCoauthorRejected(self, "non_canonical_pair", "self-loop")
    val reversed =
      coauthorWith(r => set(set(r, "a", Cell.Str(b12.value)), "b", Cell.Str(a12.value)))
    assertCoauthorRejected(reversed, "non_canonical_pair", "reversed")
  }

  // Attack: zero or negative counts, inverted years and a malformed window.
  test("forged attributes: count < 1, inverted years and a bad window are rejected") {
    List[Row => Row](
      r => set(r, "jointPublicationCount", Cell.LongV(0)),
      r => set(r, "jointPublicationCount", Cell.LongV(-3)),
      r => set(r, "firstCollaborationYear", Cell.IntV(2022)),
      r => set(r, "window", Cell.Str("2021-2020")),
      r => set(r, "window", Cell.Str("2020-2021 "))
    ).zipWithIndex.foreach { (f, i) =>
      val p = coauthorWith(f)
      assert(p.rejected.exists(_.table == "edges_coauthored"), s"case $i: ${p.rejected}")
      assert(!file(p, "edges_coauthored").column(":ID").contains(e12.value), s"case $i")
    }
  }

  // FINDING (storage-engineer, NeptunePlanner.plan; may need spark-engineer to carry
  // graph.policyVersion in the manifest provenance): a COAUTHORED_WITH edgeId is only parsed as
  // the "cae:<hex>" shape. It is never checked against CoauthorEdgeId.of(a, b, window,
  // graph.policyVersion), so two rows that swap their edge IDs load with each ID on the wrong
  // pair. Every evidence citation of e12 (summaries, bundles, answers) then resolves to the
  // r2-r3 collaboration. The Spark run parameters record graph.policyVersion
  // (modules/spark Pipeline.scala:532); this fixture puts it in the manifest provenance.
  // FIXED (Phase 7 repair, review F2): the edge ID is recomputed from graph.policyVersion.
  test("FINDING storage-engineer: a coauthor edge ID replayed onto another pair is rejected") {
    val rows0 = neptuneRows()
    val rows  = rows0.updated(
      "edges_coauthored",
      Seq(
        coauthorRow(a12.value, b12.value, e23.value, List(w1.value)),
        coauthorRow(a23.value, b23.value, e12.value, List(w2.value))
      )
    )
    val base = manifest(LoadTarget.Neptune, runId("adv-replay"), neptuneTables(rows))
    val m    = base.copy(provenance =
      base.provenance.copy(parameters = StringMap(Map("graph.policyVersion" -> policy)))
    )
    assert(m.validate == Nil)
    val p      = planOf(rows, Some(m))
    val co     = file(p, "edges_coauthored")
    val loaded = co.lines.map(l => (l(0), l(1), l(2))).toSet
    assert(
      !loaded.contains((e23.value, a12.value, b12.value)),
      s"e23 loaded on the r1-r2 pair: $loaded"
    )
    assert(
      !loaded.contains((e12.value, a23.value, b23.value)),
      s"e12 loaded on the r2-r3 pair: $loaded"
    )
  }

  // Attack: the same edge twice (replayed row) must not load as one edge with doubled evidence.
  test("a replayed COAUTHORED_WITH row (duplicate edge ID) is rejected in every copy") {
    val rows0 = neptuneRows()
    val rows  =
      rows0.updated("edges_coauthored", rows0("edges_coauthored") :+ rows0("edges_coauthored").head)
    val p = planOf(rows)
    assert(p.rejected.count(x => x.key == e12.value && x.reason == "duplicate_edge_id") >= 1)
    assert(!file(p, "edges_coauthored").column(":ID").contains(e12.value))
  }

  // Attack: forged evidence on the full load path must not reach staging, and the rejection must
  // be recorded in the S3 reports (never silently dropped).
  test("loader: a forged coauthor edge is absent from the staged CSV and present in the report") {
    val rows = updateRow(neptuneRows(), "edges_coauthored", 0)(r =>
      set(r, "workIds", Cell.StrArr(List(wMissing.value)))
    )
    val m   = manifest(LoadTarget.Neptune, runId("adv-forged-load"), neptuneTables(rows))
    val w   = NeptuneWorld()
    val out = w.loader().load(m, MapRowSource(rows)).fold(r => fail(r.toString), identity)
    assert(out.rejected.exists(_.key == e12.value))
    val staged = w.objects.keys.filter(_.endsWith("/edges/edges_coauthored.csv"))
    assert(staged.size == 1)
    assert(!w.objects.text(staged.head).contains(e12.value))
    val report = w.objects.keys.find(_.contains("rejected-neptune-")).map(w.objects.text)
    assert(report.exists(_.contains(e12.value)), report)
  }

  // Attack: an edge whose endpoints exist, but as vertices of the wrong label. COAUTHORED_WITH
  // connects two Researchers; AUTHORED goes from a Researcher to a Work. The planner checks
  // existence in the union of all vertex IDs, so the label of each endpoint is the attack surface.
  // FINDING (storage-engineer, NeptunePlanner.plan: `allVertexIds.contains(a)`): if this test
  // fails, an edge between vertices of the wrong labels is loaded.
  // FIXED (Phase 7 repair, review F3): endpoint labels are checked per edge label.
  test(
    "FINDING storage-engineer: edges whose endpoints have the wrong vertex label are rejected"
  ) {
    val (wa, wb) =
      if IdOrder.compare(w1.value, w2.value) < 0 then (w1.value, w2.value) else (w2.value, w1.value)
    val co = coauthorWith(r => set(set(r, "a", Cell.Str(wa)), "b", Cell.Str(wb)))
    assert(
      !co.edgeFiles.flatMap(_.lines).exists(l => l(1) == wa && l(2) == wb),
      s"COAUTHORED_WITH between two Work vertices was loaded; rejected=${co.rejected}"
    )
    val au = planOf(
      updateRow(neptuneRows(), "edges_authored", 1)(r => set(r, "researcherId", Cell.Str(w2.value)))
    )
    assert(
      !file(au, "edges_authored").lines.exists(l => l(1) == w2.value),
      s"AUTHORED from a Work vertex was loaded; rejected=${au.rejected}"
    )
  }

  // Attack (Phase 7 repair, review F2): strip or blank graph.policyVersion from the provenance so
  // the coauthor edge IDs cannot be recomputed, or swap in another policy version. The load must
  // be refused (no store write at all), and under another policy no coauthor edge may load.
  test("policy version: a coauthor load without graph.policyVersion is refused with zero writes") {
    val rows     = neptuneRows()
    val m0       = manifest(LoadTarget.Neptune, runId("adv-policy"), neptuneTables(rows))
    val params   = m0.provenance.parameters.values
    val variants = List(
      "absent"     -> (params - "graph.policyVersion"),
      "empty"      -> (params + ("graph.policyVersion"                         -> "")),
      "blank"      -> (params + ("graph.policyVersion"                         -> " ")),
      "tab"        -> (params + ("graph.policyVersion"                         -> "\t")),
      "other case" -> (params - "graph.policyVersion" + ("Graph.PolicyVersion" -> "v1"))
    )
    variants.foreach { (name, ps) =>
      val m   = m0.copy(provenance = m0.provenance.copy(parameters = StringMap(ps)))
      val w   = NeptuneWorld()
      val out = w.loader().load(m, MapRowSource(rows))
      assert(out.isLeft, s"$name: a coauthor load without a policy version was admitted: $out")
      assert(w.writes == 0, s"$name: ${w.writes} store writes before the refusal")
    }
    val other = m0.copy(provenance =
      m0.provenance.copy(parameters = StringMap(params + ("graph.policyVersion" -> "v2")))
    )
    val p = planOf(rows, Some(other))
    assert(file(p, "edges_coauthored").lines.isEmpty, "a coauthor edge loaded under policy v2")
    val ids = rows("edges_coauthored").flatMap(_.str("edgeId"))
    assert(ids.nonEmpty)
    assert(
      ids.forall(id => p.rejected.exists(r => r.key == id && r.reason == "edge_id_mismatch")),
      p.rejected
    )
  }

  // Attack (Phase 7 repair, review F4): rerun a run whose bulk-load jobs are still pending, with
  // the same or altered content. Both must be refused without a new job, object or ledger change.
  // A tampered or unknown job status must end FAILED (never COMPLETED), and FAILED is not skipped.
  test("pending jobs refuse a same-run reload; an unknown job status is FAILED, never skipped") {
    val rows = neptuneRows()
    val m    = manifest(LoadTarget.Neptune, runId("adv-pending"), neptuneTables(rows))
    val w    = NeptuneWorld()
    w.bulk.status = _ => "LOAD_IN_PROGRESS"
    assert(w.loader().load(m, MapRowSource(rows)).isRight)
    val objects0 = w.objects.objects.keySet.toSet
    val data0    = w.kv.data.toMap
    val bulk0    = w.bulk.requests
    val i        = m.tables.indexWhere(_.table == "nodes_work")
    val t        = m.tables(i)
    val changed  =
      m.copy(tables = m.tables.updated(i, t.copy(fingerprint = t.fingerprint.copy(value = "77"))))
    List("same content" -> m, "other fingerprint" -> changed).foreach { (name, mm) =>
      val out = w.loader().load(mm, MapRowSource(rows))
      assert(out.left.exists(_.isInstanceOf[LoadRefusal.Conflict]), s"$name: $out")
      assert(w.bulk.requests == bulk0, s"$name: a duplicate bulk-load job was submitted")
      assert(w.objects.objects.keySet.toSet == objects0, s"$name: a new S3 object was written")
      assert(w.kv.data.toMap == data0, s"$name: a ledger item changed")
    }

    List("load_completed", "LOAD_COMPLETED ", "", "LOAD_COMPLETE", "LOAD_FAILED").zipWithIndex
      .foreach { (s, n) =>
        val fw = NeptuneWorld()
        fw.bulk.status = _ => s
        val fm = manifest(LoadTarget.Neptune, runId(s"adv-status-$n"), neptuneTables(rows))
        assert(fw.loader().load(fm, MapRowSource(rows)).isRight)
        val st = fw.loader().confirm(fm)
        assert(st.map(_.values.toSet) == Right(Set(LedgerStatus.Failed)), s"[$s]: $st")
        val before = fw.bulk.requests.size
        val again  =
          fw.loader().load(fm, MapRowSource(rows)).fold(r => fail(s"[$s]: $r"), identity)
        assert(again.tablesSkipped.isEmpty && again.tablesLoaded.size == fm.tables.size, s"[$s]")
        assert(fw.bulk.requests.size > before, s"[$s]: a FAILED table was not reloaded")
      }
  }
