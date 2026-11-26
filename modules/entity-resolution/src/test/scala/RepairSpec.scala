package scholarchain.er.eval

import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, Path}
import org.scalatest.funsuite.AnyFunSuite
import scholarchain.core.*
import scholarchain.er.cluster.*
import scholarchain.er.policy.*
import scholarchain.er.testkit.TestKit.*

/** Repair 01 tests. All labeled rows here are SYNTHETIC (made up for the code tests). */
class RepairSpec extends AnyFunSuite:
  import ResolutionOutcome.*

  private def row(
      id: String,
      label: String,
      outcome: ResolutionOutcome,
      path: ResolutionPath = ResolutionPath.Probabilistic,
      score: Option[Double] = None,
      reasons: List[String] = Nil,
      cluster: String = "",
      assistant: String = ""
  ) =
    EvalRow(
      id,
      "researcher",
      label,
      s"u-$id",
      if cluster.isEmpty then s"c-$id" else cluster,
      Prediction(path, outcome, score, reasons),
      assistant
    )

  // ---------------------------------------------------------------- M2

  test(
    "M2: rethreshold never rewrites a Conflict row, cluster-stage cannot-link conflicts included"
  ) {
    val rows = List(
      row(
        "a",
        "same",
        Conflict,
        score = Some(0.70),
        reasons = List("score_below_review", "transitive_cannot_link")
      ),
      row("b", "same", Unresolved, score = Some(0.70))
    )
    val out = Sensitivity.rethreshold(rows, 0.65, 0.30)
    assert(out.head.prediction.outcome == Conflict)
    assert(out(1).prediction.outcome == Accepted)
    val cells = Sensitivity.grid(rows, List(0.65), List(0.30))
    assert(cells.head.coverage == 0.5)
  }

  test("M2: the headline skips re-thresholding when chosen thresholds equal the configured ones") {
    val test = List(row("a", "same", Unresolved, score = Some(0.70)))
    assert(EvalRunner.headlineRows(test, (0.85, 0.55), (0.85, 0.55)) eq test)
    val changed = EvalRunner.headlineRows(test, (0.65, 0.55), (0.85, 0.55))
    assert(changed.head.prediction.outcome == Accepted)
  }

  // ---------------------------------------------------------------- M3

  test("M3: groups that appear in two pairs form one component and cannot straddle the split") {
    val comps = GroupClusters.components(List(("A", "B"), ("B", "C"), ("X", "Y")))
    assert(comps("A") == comps("B") && comps("B") == comps("C"))
    assert(comps("X") == comps("Y") && comps("X") != comps("A"))
    val rows = (1 to 12)
      .map(i => row(f"p$i%02d", "same", Accepted, cluster = if i <= 6 then "ab" else s"o$i"))
      .toList
    val sp = Splitter.split(rows)
    val ab = (sp.dev ++ sp.test).filter(_.cluster == "ab")
    assert(ab.map(r => sp.dev.contains(r)).distinct.size == 1)
  }

  test("M3: rows built from raw pair ids over three groups land on one side of the split") {
    val d   = data() // groups: {A,B,C} (one DOI group), D, E
    val out = Resolver.run(d, Nil, settings, None)
    def g(id: String, l: String, r: String, label: String) =
      GoldRow(
        Map(
          "pair_id"              -> id,
          "pair_kind"            -> "researcher",
          "left_record_id"       -> l,
          "right_record_id"      -> r,
          "human_label"          -> label,
          "assistant_suggestion" -> "same"
        )
      )
    val gold = List(
      g("p1", ref(A, 0), ref(D, 0), "same"),      // groups (A-group, D)
      g("p2", ref(D, 1), ref(E, 1), "different"), // groups (D, E): shares D with p1
      g("p3", ref(B, 2), ref(E, 2), "same")       // groups (A-group, E): connects all three
    )
    val rows = EvalRunner.evalRows(gold, d, out, settings)
    assert(rows.map(_.cluster).distinct.size == 1, rows.map(_.cluster).toString)
    val sp = Splitter.split(rows)
    assert(sp.dev.isEmpty || sp.test.isEmpty) // all on one side
    assert(rows.forall(_.assistant == "same"))
  }

  // ---------------------------------------------------------------- M4

  private def tmp(): Path = Files.createTempDirectory("er-guard")
  private val queue       = QueueGenerator.QueueName + ".csv"

  private def sampleRow: GoldRow =
    GoldRow(
      Map(
        "pair_id"         -> GoldRow.pairId("work", "L", "R"),
        "pair_kind"       -> "work",
        "left_record_id"  -> "L",
        "right_record_id" -> "R"
      )
    )

  private def put(dir: Path, bytes: Array[Byte]): Path =
    val p = dir.resolve(queue)
    Files.write(p, bytes)
    p

  test("M4: a BOM-prefixed file and CRLF line ends parse") {
    val txt = GoldFile.render(List(sampleRow))
    val bom = "﻿" + txt
    assert(GoldFile.parse(bom).map(_.map(_.pairId)) == Right(List(sampleRow.pairId)))
    assert(GoldFile.parse(txt.replace("\n", "\r\n")).map(_.size) == Right(1))
    assert(GoldFile.load(put(tmp(), bom.getBytes(UTF_8))).isRight)
  }

  test(
    "M4: load gives a clear message, not a crash, for missing, wrong-header and short-row files"
  ) {
    val dir = tmp()
    assert(GoldFile.load(dir.resolve("nope.csv")).left.exists(_.contains("cannot read")))
    val wrong = put(dir, "a,b,c\n1,2,3\n".getBytes(UTF_8))
    assert(GoldFile.load(wrong).left.exists(_.contains("unexpected header")))
    val txt   = GoldFile.render(List(sampleRow))
    val short = put(tmp(), (txt + "only,three,fields\n").getBytes(UTF_8))
    assert(GoldFile.load(short).left.exists(_.contains("fields")))
  }

  test("M4: the guard allows a missing, empty or provably unlabeled file") {
    val dir = tmp()
    assert(GoldGuard.check(dir.resolve(queue)).isRight)
    assert(GoldGuard.check(put(dir, Array.emptyByteArray)).isRight)
    val txt = GoldFile.render(List(sampleRow))
    assert(GoldGuard.check(put(tmp(), txt.getBytes(UTF_8))).isRight)
    assert(GoldGuard.check(put(tmp(), ("﻿" + txt).getBytes(UTF_8))).isRight)
  }

  test("M4: the guard refuses labeled, unparseable, short-row and changed-header files") {
    val txt          = GoldFile.render(List(sampleRow))
    val labeled      = GoldFile.render(List(GoldRow(sampleRow.cols.updated("human_label", "same"))))
    val reviewerOnly =
      GoldFile.render(List(GoldRow(sampleRow.cols.updated("human_reviewer", "me"))))
    val cases = List(
      "labeled"          -> labeled.getBytes(UTF_8),
      "labeled+BOM"      -> ("﻿" + labeled).getBytes(UTF_8),
      "reviewer only"    -> reviewerOnly.getBytes(UTF_8),
      "wrong header"     -> "x,y\n1,2\n".getBytes(UTF_8),
      "short rows"       -> (txt + "a,b\n").getBytes(UTF_8),
      "garbage"          -> Array[Byte](0xff.toByte, 0xfe.toByte, 0x00, 0x01),
      "header reordered" -> txt
        .replaceFirst("pair_id,pair_kind", "pair_kind,pair_id")
        .getBytes(UTF_8)
    )
    for (name, bytes) <- cases do
      val r = GoldGuard.check(put(tmp(), bytes))
      assert(r.isLeft && r.left.exists(_.contains("refusing to overwrite")), name)
    val dir = tmp()
    Files.createDirectories(dir.resolve(queue)) // a directory where the file should be
    assert(GoldGuard.check(dir.resolve(queue)).isLeft)
  }

  test("M4: QueueRunner.write refuses to overwrite and leaves the existing bytes untouched") {
    val txt     = GoldFile.render(List(sampleRow))
    val labeled = GoldFile.render(
      List(
        GoldRow(
          sampleRow.cols
            .updated("human_label", "same")
            .updated("human_reviewer", "me")
            .updated("reviewed_on", "2026-11-20")
        )
      )
    )
    val dir    = tmp()
    val p      = put(dir, labeled.getBytes(UTF_8))
    val before = Files.readAllBytes(p).toList
    val res    = QueueResult(List(sampleRow), ujson.Obj(), Nil, Map.empty)
    assertThrows[IllegalArgumentException](QueueRunner.write(dir, res))
    assert(Files.readAllBytes(p).toList == before)
    assert(!Files.exists(dir.resolve(QueueGenerator.QueueName + ".md")))
    val dir2 = tmp()
    put(dir2, txt.getBytes(UTF_8))
    QueueRunner.write(dir2, res) // an unlabeled file may be replaced
    assert(Files.exists(dir2.resolve(QueueGenerator.QueueName + ".meta.json")))
  }

  // ---------------------------------------------------------------- M5

  test("M5: the original outcome of a pair turned into a cannot-link conflict stays visible") {
    val d                                              = data()
    val ms                                             = List(ref(A, 0), ref(B, 0), ref(C, 0))
    def dr(a: String, b: String, o: ResolutionOutcome) =
      val (l, r) = if IdOrder.compare(a, b) <= 0 then (a, b) else (b, a)
      Draft(
        EntityKind.Mention,
        l,
        r,
        o,
        ResolutionPath.Probabilistic,
        Some(0.4),
        List("score_below_review"),
        Nil
      )
    val drafts =
      List(dr(ms(0), ms(1), Accepted), dr(ms(1), ms(2), Accepted), dr(ms(0), ms(2), Rejected))
    val (_, ds) = Clusters.mentionClusters(d, drafts)
    // Phase 11b ER-2: the two cut accepts are now conflicts too, so select the rejected pair by key
    val c = ds.find(x => x.key == dr(ms(0), ms(2), Rejected).key && x.outcome == Conflict).get
    assert(
      c.reasons == List("score_below_review", "transitive_cannot_link", "original_outcome_rejected")
    )
    assert(!ConflictKinds.authoritative(c.reasons))
  }

  test("M5: authoritative-ID conflicts and cannot-link-only conflicts are told apart") {
    assert(
      ConflictKinds.authoritative(List("orcid_differs_strong_evidence", "transitive_cannot_link"))
    )
    assert(ConflictKinds.authoritative(List("exact_id_group_year_gap")))
    assert(ConflictKinds.authoritative(List("different_dois_strong_bibliographic_agreement")))
    assert(ConflictKinds.authoritative(List("transitive_orcid_conflict")))
    assert(!ConflictKinds.authoritative(List("score_below_review", "transitive_cannot_link")))
    val rows = List(
      row("1", "same", Conflict, reasons = List("orcid_differs_strong_evidence")),
      row(
        "2",
        "same",
        Conflict,
        reasons = List("score_below_review", "transitive_cannot_link", "original_outcome_rejected")
      ),
      row(
        "3",
        "different",
        Conflict,
        reasons = List("score_below_review", "transitive_cannot_link")
      )
    )
    val line = Metrics.conflictLine(rows)
    assert(line.contains("authoritative-ID 1 (same 1, different 0)"))
    assert(line.contains("cannot-link only (probabilistic) 2 (same 1, different 1)"))
    assert(line.contains("drops out of decided recall") && line.contains("strict view"))
    assert(
      Metrics.report("researcher identity", rows).contains("cannot-link only (probabilistic) 2")
    )
  }

  test("M5: the local run summary splits the two kinds of conflict") {
    val o =
      Resolver.run(data(orcids = Map((A, 0) -> OrcidX, (B, 0) -> OrcidY)), Nil, settings, None)
    val sm = scholarchain.er.run.LocalEr.summarize(o)
    assert(sm.authoritativeConflicts("researcher") >= 1)
    assert(sm.cannotLinkOnlyConflicts.keySet == Set("researcher", "work"))
  }

  // ---------------------------------------------------------------- m9 / m10

  test("m9/m10: the report carries the stratification caveat and the assistant agreement rate") {
    val rows = List(
      row("1", "same", Accepted, assistant = "same"),
      row("2", "different", Rejected, assistant = "same"),
      row("3", "same", Accepted, assistant = "unsure"),
      row("4", "different", Rejected, assistant = "different")
    )
    val rep = Metrics.report("researcher identity", rows)
    assert(
      rep.contains("CAVEAT: the queue is stratified") && rep.contains("not population estimates")
    )
    assert(rep.contains("work recall cannot be measured"))
    assert(Metrics.agreement(rows).contains("0.667 (2 of 3 rows"))
    assert(Metrics.agreement(rows).contains("1 rows the assistant called unsure"))
    assert(Metrics.agreement(Nil).contains("no rows"))
  }
