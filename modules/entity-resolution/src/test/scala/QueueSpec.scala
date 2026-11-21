package scholarchain.er.eval

import java.nio.file.{Files, Paths}
import org.scalatest.funsuite.AnyFunSuite
import scala.util.Random
import scholarchain.core.*
import scholarchain.er.cluster.Resolver
import scholarchain.er.policy.ErData
import scholarchain.er.testkit.TestKit.*

class QueueSpec extends AnyFunSuite:
  private val s = settings

  private def gen(d: ErData, seed: Long = QueueGenerator.Seed) =
    val out = Resolver.run(d, Nil, s, None)
    QueueGenerator.generate(
      d,
      out,
      s,
      seed,
      "2026-01-01",
      "abc1234",
      "samplesha",
      List("a.txt" -> "h"),
      List("run/x")
    )

  private val fixtureData = data(
    orcids = Map((A, 0) -> OrcidX, (D, 0) -> OrcidX),
    extraGroups = Nil
  )

  test("queue rows have the exact header, canonical pair ids and EMPTY human columns") {
    val r = gen(fixtureData)
    assert(r.rows.nonEmpty)
    val csv = GoldFile.render(r.rows)
    assert(csv.linesIterator.next() == GoldColumns.Header)
    assert(
      GoldColumns.Header == "pair_id,pair_kind,left_record_id,right_record_id,left_source,right_source,left_name_or_title,right_name_or_title,left_orcid,right_orcid,left_year,right_year,left_venue,right_venue,left_coauthors,right_coauthors,left_affiliation,right_affiliation,left_work_title,right_work_title,shared_external_ids,evidence_text,assistant_suggestion,assistant_rationale,human_label,human_reviewer,reviewed_on"
    )
    val parsed = GoldFile.parse(csv).fold(e => fail(e), identity)
    assert(parsed == r.rows.map(x => GoldRow(GoldColumns.All.map(c => c -> x(c)).toMap)))
    for row <- parsed do
      assert(row.pairId == GoldRow.pairId(row.kind, row.left, row.right))
      assert(row.pairId.matches("p-[0-9a-f]{16}"))
      for c <- GoldColumns.HumanColumns do assert(row(c) == "", s"${row.pairId} $c is filled")
      assert(Set("same", "different", "unsure")(row("assistant_suggestion")))
      assert(row("assistant_rationale").nonEmpty && row("evidence_text").nonEmpty)
    assert(parsed.map(_.pairId).distinct.size == parsed.size)
    assert(GoldVerification.verify(parsed).ok)
    assert(GoldVerification.verify(parsed).labeled == 0)
  }

  test("pair_id formula is digestParts of the fixed label, kind and both record ids") {
    assert(
      GoldRow.pairId("researcher", "L", "R") == "p-" + Hashing
        .digestParts(Seq("scholarchain-gold-pair-v1", "researcher", "L", "R"))
        .take(16)
    )
  }

  test("deterministic for a seed and independent of input order") {
    val a = GoldFile.render(gen(fixtureData).rows)
    val b = GoldFile.render(gen(fixtureData).rows)
    assert(a == b)
    val rnd      = new Random(3)
    val shuffled = ErData.build(
      rnd.shuffle(works),
      rnd.shuffle(mentions(Map((A, 0) -> OrcidX, (D, 0) -> OrcidX))),
      rnd.shuffle(groups)
    )
    assert(GoldFile.render(gen(shuffled).rows) == a)
  }

  test(
    "the sampler is seeded: a pool larger than the target gives a seed-dependent, repeatable pick"
  ) {
    val pool = (1 to 100)
      .map(i => QueuePair("s", "researcher", f"l$i%03d", f"r$i%03d", s"u$i", i % 3 == 0))
      .toList
    val p1 = QueueGenerator.pick(pool, 10, 1L, "x")
    assert(p1 == QueueGenerator.pick(pool, 10, 1L, "x"))
    assert(p1.size == 10 && p1.distinct.size == 10)
    assert(p1 != QueueGenerator.pick(pool, 10, 2L, "x"))
    assert(p1.map(_.unit).distinct.size == 10) // one per logical unit first
    // a small pool returns what exists, never invents pairs
    assert(QueueGenerator.pick(pool.take(3), 10, 1L, "x").size == 3)
    // near-threshold pairs are preferred
    assert(p1.count(_.nearThreshold) == 10)
  }

  test("no matcher score, path, decision or stratum appears in the CSV or the Markdown view") {
    val r      = gen(fixtureData)
    val csv    = GoldFile.render(r.rows)
    val md     = QueueGenerator.markdown(r.rows)
    val banned = List(
      "score",
      "stratum",
      "matcher",
      "exact_id",
      "deterministic_bibliographic",
      "probabilistic",
      "llm_adjudicated",
      "accepted",
      "unresolved",
      "rejected",
      "conflict",
      "match path",
      "decision"
    )
    for b <- banned do
      assert(!csv.toLowerCase.contains(b), s"csv contains $b")
      assert(!md.toLowerCase.contains(b), s"md contains $b")
    assert(md.contains("GENERATED") && md.contains("NOT evaluated") && md.contains("CSV"))
    assert(r.rows.forall(x => md.contains(x.pairId)))
  }

  test(
    "meta has seed, input hashes, code version, date and per-stratum counts but no per-pair data"
  ) {
    val r = gen(fixtureData)
    val m = r.meta
    assert(
      m("seed").num.toLong == 20261120L && m("codeVersion").str == "abc1234" && m(
        "generatedOn"
      ).str == "2026-01-01"
    )
    assert(m("inputSampleSha256").str == "samplesha" && m("strata").obj.size == Strata.Targets.size)
    assert(m("rows").num.toInt == r.rows.size)
    val text = ujson.write(m)
    assert(r.rows.forall(x => !text.contains(x.pairId)))
  }

  test("assistant suggestion rules (evidence only)") {
    def side(
        n: String,
        o: Option[String] = None,
        w: String = "w1",
        p: Int = 0,
        co: Set[String] = Set.empty
    ) =
      SideEvidence(n, o, 2020, p, w, None, "t", co)
    assert(
      Suggestion
        .researcher(side("Jane Smith", Some(OrcidX)), side("J. Smith", Some(OrcidX)))
        ._1 == "same"
    )
    assert(
      Suggestion
        .researcher(
          side("Jane Smith", Some(OrcidX), p = 1),
          side("Jane Smith", Some(OrcidY), p = 2)
        )
        ._1 == "different"
    )
    // M2: different ORCID iDs on the same paper at the same position abstain ("unsure");
    // different ORCID iDs on different papers or at different positions stay "different".
    val sameSpot =
      Suggestion.researcher(
        side("Jie Wen", Some(OrcidX)),
        side("Jie Wen", Some(OrcidY))
      )
    assert(sameSpot._1 == "unsure")
    assert(sameSpot._2.contains("independent evidence"))
    assert(
      Suggestion
        .researcher(side("Jie Wen", Some(OrcidX), p = 1), side("Jie Wen", Some(OrcidY), p = 2))
        ._1 == "different"
    )
    assert(
      Suggestion
        .researcher(
          side("Jie Wen", Some(OrcidX), w = "a"),
          side("Jie Wen", Some(OrcidY), w = "b")
        )
        ._1 == "different"
    )
    assert(
      Suggestion
        .researcher(side("Jie Wen", Some(OrcidX)), side("Jie Wen", Some(OrcidX)))
        ._1 == "same"
    )
    assert(Suggestion.researcher(side("Jane Smith"), side("John Smith"))._1 == "different")
    assert(Suggestion.researcher(side("Jane Smith"), side("Jane Smith", p = 1))._1 == "different")
    assert(Suggestion.researcher(side("Jane Smith"), side("Jane Smith"))._1 == "same")
    assert(
      Suggestion
        .researcher(
          side("Jane Smith", w = "a", co = Set("x", "y")),
          side("Jane Smith", w = "b", co = Set("x", "y"))
        )
        ._1 == "same"
    )
    assert(
      Suggestion.researcher(side("Jane Smith", w = "a"), side("Jane Smith", w = "b"))._1 == "unsure"
    )
    def ws(doi: Option[String], t: String, y: Int = 2020) =
      SideEvidence(t, None, y, 0, "k", doi, t, Set.empty)
    assert(Suggestion.work(ws(Some("10.1/a"), "X y z"), ws(Some("10.1/a"), "Q"))._1 == "same")
    assert(
      Suggestion
        .work(ws(Some("10.1/a"), "Same title"), ws(Some("10.1/b"), "Same title"))
        ._1 == "unsure"
    )
    assert(
      Suggestion
        .work(ws(Some("10.1/a"), "One thing"), ws(Some("10.1/b"), "Other stuff"))
        ._1 == "different"
    )
    assert(Suggestion.work(ws(None, "Same title"), ws(None, "same  TITLE"))._1 == "same")
  }

  test("the committed review queue has the exact header, valid pair ids and at least 200 rows") {
    val f = Paths.get(s"gold/${QueueGenerator.QueueName}.csv")
    assume(Files.isRegularFile(f), "no committed queue yet; skipped")
    val rows =
      GoldFile.parse(new String(Files.readAllBytes(f), "UTF-8")).fold(e => fail(e), identity)
    assert(rows.size >= QueueGenerator.MinRows, s"only ${rows.size} rows")
    assert(rows.forall(r => r.pairId == GoldRow.pairId(r.kind, r.left, r.right)))
    assert(rows.map(_.pairId).distinct.size == rows.size)
    assert(Files.size(f) < 800 * 1024)
    assert(GoldVerification.verify(rows).ok)
    // The queue is read-only for the code. Only while no human cell is filled is the file still the
    // generated one, and then its hash must equal the one recorded in the meta file.
    val meta = Paths.get(s"gold/${QueueGenerator.QueueName}.meta.json")
    assume(Files.isRegularFile(meta), "no meta file; skipped")
    val m = ujson.read(new String(Files.readAllBytes(meta), "UTF-8"))
    assert(m("rows").num.toInt == rows.size || rows.exists(_.label.nonEmpty))
    if GoldGuard.check(f).isRight then
      assert(m("csvSha256").str == Hashing.sha256Hex(Files.readAllBytes(f)))
      assert(m("queue").str == QueueGenerator.QueueName)
  }

  test("the previous queue v1 is gone or still guarded: it is never left silently half-removed") {
    val dir = Paths.get("gold")
    val old = QueueGenerator.PreviousQueueName
    val has = List(".csv", ".md", ".meta.json").map(e => Files.exists(dir.resolve(old + e)))
    assert(has.forall(identity) || has.forall(!_), s"partial v1 files: $has")
  }

  // ------------------------------------------------------------------ hard-case strata (v2)

  private val OrcidZ = "0000-0003-1470-6998"
  private val OrcidW = "0000-0001-9554-2379"

  private def w(
      id: String,
      title: String,
      year: Int,
      doi: Option[String],
      src: SourceType = SourceType.Dblp
  ) = work(id, title, year, doi, src)

  private def m(
      wk: String,
      name: String,
      orcid: Option[String] = None,
      aff: Option[String] = None,
      src: SourceType = SourceType.Dblp
  ) = mention(wk, 0, name, orcid, aff, src)

  /** A small made-up corpus with one example of every hard-case stratum. */
  private def hardWorks(): List[WorkRecord] =
    List(
      w("work:dblp:conf/h/A1", "Graph Learning One", 2020, Some("10.9/a1")),
      w("work:dblp:conf/h/A2", "Graph Learning Two", 2021, Some("10.9/a2")),
      w("work:dblp:conf/h/B1", "Wireless Alpha Study", 2020, Some("10.9/b1")),
      w("work:dblp:conf/h/B2", "Wireless Beta Survey", 2020, Some("10.9/b2")),
      w("work:dblp:conf/h/C1", "Mobile Gamma Systems", 2020, Some("10.9/c1")),
      w("work:dblp:conf/h/C2", "Mobile Delta Network", 2020, Some("10.9/c2")),
      w("work:openalex:W101", "Text Epsilon Mining", 2021, Some("10.9/d1"), SourceType.OpenAlex),
      w("work:openalex:W102", "Text Zeta Retrieval", 2021, Some("10.9/d2"), SourceType.OpenAlex),
      w("work:dblp:conf/h/E1", "Workshop Eta Paper On Safety", 2021, None),
      w("work:openalex:W103", "Workshop Eta Paper On Safety", 2021, None, SourceType.OpenAlex),
      w("work:dblp:conf/h/E3", "Workshop Eta Paper On Safety", 2021, Some("10.9/e3")),
      w("work:dblp:conf/h/F1", "Ola Study One", 2020, Some("10.9/f1")),
      w("work:dblp:conf/h/F2", "Ola Study Two", 2021, Some("10.9/f2")),
      w(
        "work:doi:10.9/g1",
        "Tensor Methods for Mobile Sensing",
        2021,
        Some("10.9/g1"),
        SourceType.Crossref
      ),
      w(
        "work:doi:10.9/g2",
        "Tensor Methods for Mobile Sensing",
        2021,
        Some("10.9/g2"),
        SourceType.Crossref
      )
    )

  private def hardMentions: List[AuthorMention] =
    val oa = SourceType.OpenAlex
    List(
      m("work:dblp:conf/h/A1", "Ann Lee", Some(OrcidX)),
      m("work:dblp:conf/h/A2", "Ann Lee", Some(OrcidX)),
      m("work:dblp:conf/h/B1", "Wei Wang", Some(OrcidZ)),
      m("work:dblp:conf/h/B2", "Wei Wang", Some(OrcidW)),
      m("work:dblp:conf/h/C1", "Tao Yang 0001"),
      m("work:dblp:conf/h/C2", "Tao Yang 0002"),
      m("work:openalex:W101", "Min Zhang", None, Some("Tsinghua University Beijing China"), oa),
      m("work:openalex:W102", "Min Zhang", None, Some("University of Oslo Norway"), oa),
      m("work:dblp:conf/h/E1", "Kim Park"),
      m("work:openalex:W103", "Kim Park", None, None, oa),
      m("work:dblp:conf/h/E3", "Kim Park"),
      m("work:dblp:conf/h/F1", "Ola Nordmann"),
      m("work:dblp:conf/h/F2", "Ola Nordmann"),
      m("work:doi:10.9/g1", "Sol Ro", None, None, SourceType.Crossref),
      m("work:doi:10.9/g2", "Sol Ro", None, None, SourceType.Crossref)
    )

  private def hardData(
      ws: List[WorkRecord] = hardWorks(),
      ms: List[AuthorMention] = hardMentions
  ) = ErData.build(ws, ms, Nil)

  /** Every mention pair as a candidate, so the matcher sees all of them. */
  private def genAll(d: ErData, seed: Long = QueueGenerator.Seed) =
    val refs = d.views.keys.toList.sorted
    val cand = for
      (a, i) <- refs.zipWithIndex
      b      <- refs.drop(i + 1)
    yield (a, b)
    val out = Resolver.run(d, cand, s, None)
    QueueGenerator.generate(d, out, s, seed, "2026-01-01", "abc1234", "samplesha", Nil, Nil)

  private def strataOf(r: QueueResult) = r.selected.groupBy(_.stratum)

  test("every hard-case stratum is filled from real pairs of the small corpus") {
    val r = strataOf(genAll(hardData()))
    for st <- List(
        Strata.Anchored,
        Strata.HomOrcid,
        Strata.HomSuffix,
        Strata.HomAff,
        Strata.RNoDoi,
        Strata.RCrossYear,
        Strata.WNoDoi,
        Strata.WPreprint
      )
    do assert(r.get(st).exists(_.nonEmpty), s"stratum $st is empty")
    assert(Strata.HardGroup.forall(Strata.Targets.map(_._1).contains))
  }

  test("ORCID-anchored positives are held out of the standard strata") {
    val res       = genAll(hardData())
    val d         = hardData()
    val bothEqual = (p: QueuePair) =>
      p.kind == "researcher" && d.views(p.left).orcid.isDefined &&
        d.views(p.left).orcid == d.views(p.right).orcid
    val anchored = res.selected.filter(_.stratum == Strata.Anchored)
    assert(anchored.nonEmpty && anchored.forall(bothEqual))
    // no other stratum holds a pair whose two sides carry the same ORCID iD and compatible names
    for p <- res.selected.filter(_.stratum != Strata.Anchored).filter(bothEqual) do
      assert(p.stratum == Strata.OrcidIncons, s"${p.stratum} holds an anchored pair")
    val hard = res.selected.filter(p => Strata.HardGroup.contains(p.stratum))
    assert(hard.nonEmpty && !hard.exists(p => Strata.AnchoredGroup.contains(p.stratum)))
    val g = res.meta("strataGroups")
    assert(g("anchoredPositivesHeldOut").arr.map(_.str).toList == Strata.AnchoredGroup)
    assert(g("hardCases").arr.map(_.str).toList == Strata.HardGroup)
    assert(
      res.meta("groupRows")("anchoredPositivesHeldOut").num.toInt ==
        res.selected.count(p => Strata.AnchoredGroup.contains(p.stratum))
    )
  }

  test("strata that mix homonyms, no-DOI works and cross-year authors have the intended pairs") {
    val res               = genAll(hardData())
    val d                 = hardData()
    def names(st: String) =
      res.selected.filter(_.stratum == st).map(p => d.views(p.left).name.full).distinct
    assert(names(Strata.HomOrcid) == List("wei wang"))
    assert(names(Strata.HomSuffix) == List("tao yang"))
    assert(names(Strata.HomAff) == List("min zhang"))
    assert(names(Strata.RNoDoi) == List("kim park"))
    assert(names(Strata.RCrossYear) == List("ola nordmann"))
    // work pairs: a no-DOI side, and two different DOIs with the same title
    val wn = res.selected.filter(_.stratum == Strata.WNoDoi)
    assert(wn.forall(p => List(p.left, p.right).exists(i => d.works(i).doi.isEmpty)))
    val wp = res.selected.filter(_.stratum == Strata.WPreprint)
    assert(wp.nonEmpty && wp.forall(p => d.works(p.left).doi != d.works(p.right).doi))
  }

  test("human columns are empty in every row and the rows are blinded") {
    val res = genAll(hardData())
    assert(res.rows.nonEmpty)
    for row <- res.rows; c <- GoldColumns.HumanColumns do assert(row(c) == "", c)
    val text = GoldFile.render(res.rows) + QueueGenerator.markdown(res.rows)
    for st <- Strata.Targets.map(_._1) do assert(!text.contains(st), st)
  }

  test("generation is deterministic across two runs and records hashes of its own files") {
    val a = genAll(hardData())
    val b = genAll(hardData())
    assert(GoldFile.render(a.rows) == GoldFile.render(b.rows))
    assert(ujson.write(a.meta) == ujson.write(b.meta))
    assert(
      a.meta("csvSha256").str == Hashing.sha256Hex(GoldFile.render(a.rows).getBytes("UTF-8"))
    )
    assert(
      a.meta("mdSha256").str == Hashing.sha256Hex(QueueGenerator.markdown(a.rows).getBytes("UTF-8"))
    )
    assert(a.meta("seed").num.toLong == 20261120L && a.meta("splitSeed").num.toLong == 20261121L)
    assert(
      a.meta("entityTypeCounts")("researcher").num.toInt == a.selected.count(_.kind == "researcher")
    )
  }

  test("a sample file name in the provenance, such as a candidate file, never changes a row") {
    val plain  = genAll(hardData())
    val marked = hardWorks().map(x =>
      x.copy(provenance =
        x.provenance.copy(parameters =
          StringMap(
            Map("inputFile" -> "openalex-works-second-part07.json", "category" -> "author-overlap")
          )
        )
      )
    )
    val other = genAll(hardData(marked))
    assert(GoldFile.render(plain.rows) == GoldFile.render(other.rows))
    // and the code that builds the queue and the suggestions never reads provenance or a category
    for f <- List("Queue.scala", "Suggestion.scala", "Gold.scala") do
      val t = new String(Files.readAllBytes(Paths.get("src/main/scala", f)), "UTF-8").toLowerCase
      for bad <- List("provenance", "inputfile", "author-overlap", "author_overlap") do
        assert(!t.contains(bad), s"$f mentions $bad")
  }

  test("a queue under 200 rows is refused; one of 200 is accepted") {
    def res(n: Int) =
      QueueResult(
        (1 to n).toList.map(i => GoldRow(Map("pair_id" -> s"p$i"))),
        ujson.Obj(),
        Nil,
        Map.empty
      )
    assert(QueueGenerator.MinRows == 200)
    assert(QueueGenerator.checkMinRows(res(199)).isLeft)
    assert(QueueGenerator.checkMinRows(res(200)).isRight)
    assert(QueueGenerator.checkMinRows(genAll(hardData())).isLeft) // the small corpus is too small
  }

  test("round-robin pick spreads over people and never invents pairs") {
    val pool = (1 to 30).toList.map(i =>
      QueuePair(
        "s",
        "researcher",
        f"l$i%02d",
        f"r$i%02d",
        s"u$i",
        false,
        if i <= 20 then "a" else s"p$i"
      )
    )
    val p = QueueGenerator.pick(pool, 6, 1L, "x")
    assert(p.size == 6 && p.map(_.group).distinct.size == 6)
    assert(QueueGenerator.pick(pool, 6, 1L, "x") == p)
    assert(QueueGenerator.pick(pool.take(2), 6, 1L, "x").size == 2)
  }

  test("retire removes the old queue only when the guard proves no human cell is filled") {
    val txt     = GoldFile.render(List(GoldRow(Map("pair_id" -> "p-1", "pair_kind" -> "work"))))
    val labeled = GoldFile.render(
      List(GoldRow(Map("pair_id" -> "p-1", "pair_kind" -> "work", "human_label" -> "same")))
    )
    def setup(content: String) =
      val dir = Files.createTempDirectory("er-retire")
      for e <- List(".csv", ".md", ".meta.json") do
        Files.write(dir.resolve(QueueGenerator.PreviousQueueName + e), content.getBytes("UTF-8"))
      dir
    val ok          = setup(txt)
    val (v1, gone1) = QueueRunner.retire(ok, QueueGenerator.PreviousQueueName)
    assert(v1.isRight && gone1.size == 3 && Files.list(ok).count() == 0)
    val kept        = setup(labeled)
    val (v2, gone2) = QueueRunner.retire(kept, QueueGenerator.PreviousQueueName)
    assert(v2.isLeft && gone2.isEmpty && Files.list(kept).count() == 3)
    val none = Files.createTempDirectory("er-retire-none")
    assert(QueueRunner.retire(none, QueueGenerator.PreviousQueueName)._2.isEmpty)
  }
