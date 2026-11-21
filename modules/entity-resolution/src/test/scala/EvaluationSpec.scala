package scholarchain.er.eval

import org.scalatest.funsuite.AnyFunSuite
import scholarchain.core.*

/** ALL ROWS IN THIS FILE ARE SYNTHETIC, made up to test the evaluation code. They are not gold
  * labels, they live only in src/test, and no number computed here is a result.
  */
class EvaluationSpec extends AnyFunSuite:
  private def row(
      id: String,
      label: String,
      outcome: ResolutionOutcome,
      path: ResolutionPath = ResolutionPath.Probabilistic,
      score: Option[Double] = None,
      kind: String = "researcher",
      unit: String = "",
      cluster: String = "",
      reasons: List[String] = Nil
  ) = EvalRow(
    id,
    kind,
    label,
    if unit.isEmpty then s"u-$id" else unit,
    if cluster.isEmpty then s"c-$id" else cluster,
    Prediction(path, outcome, score, reasons)
  )

  import ResolutionOutcome.*

  private val small = List(
    row("1", "same", Accepted),
    row("2", "same", Accepted),
    row("3", "same", Accepted),
    row("4", "different", Accepted),
    row("5", "same", Rejected),
    row("6", "different", Rejected),
    row("7", "different", Rejected),
    row("8", "same", Unresolved),
    row("9", "different", Conflict)
  )

  test("confusion counts and the three views (synthetic rows)") {
    val c = Confusion.of(small)
    assert(c.sameAccepted == 3 && c.diffAccepted == 1 && c.sameRejected == 1 && c.diffRejected == 2)
    assert(c.sameUnresolved == 1 && c.diffConflict == 1 && c.labeled == 9 && c.decided == 7)
    val d = Metrics.decided(c)
    assert(
      d.precision.contains(0.75) && d.recall.contains(0.75) && d.f1.exists(x =>
        math.abs(x - 0.75) < 1e-12
      )
    )
    val s =
      Metrics.strict(c) // unresolved and conflict as "different": the unresolved SAME row is a miss
    assert(s.precision.contains(0.75) && s.recall.contains(3.0 / 5))
    // Lenient, derived by hand from the nine rows above: unresolved and conflict count as "predicted
    // same". True positives: same+accepted 3, plus same+unresolved 1 (row 8) = 4. False positives:
    // different+accepted 1 (row 4) plus different+conflict 1 (row 9) = 2. False negatives: the one
    // same+rejected (row 5). So precision = 4/(4+2) = 2/3 and recall = 4/(4+1) = 0.8.
    val l = Metrics.lenient(c)
    assert(l.precision.exists(x => math.abs(x - 2.0 / 3) < 1e-12) && l.recall.contains(0.8))
  }

  test("precision and recall are separate numbers; undefined is n/a, never 0") {
    assert(Metrics.prf(0, 0, 0).precision.isEmpty && Metrics.prf(0, 0, 0).recall.isEmpty)
    val p = Metrics.prf(2, 0, 2)
    assert(p.precision.contains(1.0) && p.recall.contains(0.5))
  }

  test("Wilson interval") {
    assert(Metrics.wilson(0, 0).isEmpty)
    val (lo, hi) = Metrics.wilson(5, 10).get
    assert(lo < 0.5 && hi > 0.5 && lo > 0.0 && hi < 1.0)
    assert(Metrics.wilson(10, 10).get._2 == 1.0)
    assert(Metrics.wilson(0, 10).get._1 == 0.0)
    val (a, b) = Metrics.wilson(50, 100).get
    assert(b - a < hi - lo) // more data, narrower
  }

  test(
    "report: by path, logical units counted separately, LLM path NOT EVALUATED, conflicts separate"
  ) {
    val rows = small ++ List(
      row("10", "same", Accepted, ResolutionPath.ExactId, unit = "u-shared"),
      row("11", "same", Accepted, ResolutionPath.ExactId, unit = "u-shared")
    )
    val t = Metrics.report("researcher identity", rows)
    assert(
      t.contains("path exact_id") && t.contains("path deterministic_bibliographic") && t.contains(
        "path probabilistic"
      )
    )
    assert(t.contains("path llm_adjudicated: NOT EVALUATED"))
    assert(t.contains("11 rows, 10 logical units"))
    assert(t.contains("conflict rows: 1 (reported separately"))
    assert(t.contains("unresolved rate:") && t.contains("coverage"))
    assert(Metrics.unitRows(rows).size == 10)
  }

  test("rethreshold changes only scored probabilistic rows and keeps gates and other paths") {
    val rows = List(
      row("a", "same", Unresolved, score = Some(0.70)),
      row("b", "same", Accepted, ResolutionPath.ExactId),
      row("c", "different", Rejected, score = Some(0.40), reasons = List("name_incompatible")),
      row("d", "different", Accepted, score = Some(0.90))
    )
    val hi = Sensitivity.rethreshold(rows, 0.95, 0.60).map(_.prediction.outcome)
    assert(hi == List(Unresolved, Accepted, Rejected, Unresolved))
    val lo = Sensitivity.rethreshold(rows, 0.65, 0.30).map(_.prediction.outcome)
    assert(lo == List(Accepted, Accepted, Rejected, Accepted))
  }

  private val devRows = List(
    row("d1", "same", Unresolved, score = Some(0.70)),
    row("d2", "same", Unresolved, score = Some(0.72)),
    row("d3", "different", Unresolved, score = Some(0.40)),
    row("d4", "different", Unresolved, score = Some(0.45)),
    row("d5", "same", Unresolved, score = Some(0.90)),
    row("d6", "different", Unresolved, score = Some(0.20))
  )

  test("thresholds are chosen on the DEV rows only and the choice is repeatable") {
    val accepts       = List(0.5, 0.6, 0.65, 0.8, 0.95)
    val reviews       = List(0.1, 0.3, 0.5)
    val (best, cells) = Sensitivity.chooseOnDev(devRows, (0.85, 0.55), accepts, reviews)
    assert(
      cells.nonEmpty && best == Sensitivity.chooseOnDev(devRows, (0.85, 0.55), accepts, reviews)._1
    )
    // with these dev rows a perfect split exists: accept at most 0.70, reject below 0.5
    val perfect = Sensitivity
      .grid(devRows, accepts, reviews)
      .find(c => c.accept == best._1 && c.review == best._2)
      .get
    assert(perfect.strict.f1.contains(1.0))
    // a different dev set can give a different choice: the function sees nothing but its argument
    val other = devRows.map(r =>
      if r.label == "same" then r.copy(label = "different") else r.copy(label = "same")
    )
    assert(Sensitivity.chooseOnDev(other, (0.85, 0.55), accepts, reviews)._1 != best)
  }

  test("the split is clustered: no cluster straddles, and it is deterministic for the seed") {
    val rows = (1 to 40).map { i =>
      row(
        f"p$i%02d",
        if i % 3 == 0 then "different" else "same",
        Accepted,
        kind = if i % 4 == 0 then "work" else "researcher",
        cluster = s"c${i % 13}",
        unit = s"u$i"
      )
    }.toList
    val a = Splitter.split(rows)
    val b = Splitter.split(rows.reverse)
    assert(a.seed == 20261121L && a.ratio == "50/50 clustered")
    assert(
      a.dev.map(_.pairId) == b.dev.map(_.pairId) && a.test.map(_.pairId) == b.test.map(_.pairId)
    )
    assert(a.dev.size + a.test.size == rows.size)
    assert(a.dev.map(_.cluster).toSet.intersect(a.test.map(_.cluster).toSet).isEmpty)
    assert(a.dev.nonEmpty && a.test.nonEmpty)
    assert(math.abs(a.dev.size - a.test.size) <= 8)
    assert(
      a.dev.map(r => r.kind + r.label).toSet == a.test.map(r => r.kind + r.label).toSet
    ) // stratified best effort
    assert(Splitter.split(rows, 1L).dev.map(_.pairId) != a.dev.map(_.pairId))
    assert(a.assignment.keySet == rows.map(_.cluster).toSet)
  }

  test("error analysis says how many exist when fewer than ten") {
    val fp3 = (1 to 3).map(i => row(s"f$i", "different", Accepted)).toList
    val t   = ErrorAnalysis.text(fp3 ++ List(row("n1", "same", Rejected)))
    assert(t.contains("false positives (only 3 exist (fewer than 10))"))
    assert(t.contains("false negatives (only 1 exist (fewer than 10))"))
    val many = (1 to 12).map(i => row(s"g$i", "different", Accepted)).toList
    val t2   = ErrorAnalysis.text(many)
    assert(t2.contains("false positives (showing 10 of 12)"))
    assert(t2.linesIterator.count(_.contains("path probabilistic")) == 10)
  }

  test("gold verification: label needs reviewer and ISO date; allowed labels are lower case") {
    def g(id: String, label: String, who: String, on: String) =
      val l = "L" + id
      val r = "R" + id
      GoldRow(
        Map(
          "pair_id"         -> GoldRow.pairId("work", l, r),
          "pair_kind"       -> "work",
          "left_record_id"  -> l,
          "right_record_id" -> r,
          "human_label"     -> label,
          "human_reviewer"  -> who,
          "reviewed_on"     -> on
        )
      )
    val ok = List(
      g("1", "same", "me", "2026-11-20"),
      g("2", "different", "me", "2026-11-21"),
      g("3", "unsure", "me", "2026-11-21"),
      g("4", "", "", "")
    )
    val v = GoldVerification.verify(ok)
    assert(
      v.ok && v.labeled == 3 && v.same == 1 && v.different == 1 && v.unsure == 1 && v.rows == 4
    )
    assert(GoldVerification.usable(ok).size == 2)
    for bad <- List(
        g("5", "same", "", "2026-11-20"),
        g("6", "same", "me", ""),
        g("7", "Same", "me", "2026-11-20"),
        g("8", "same", "me", "20/11/2026"),
        g("9", "same", "me", "2026-13-40"),
        g("10", "", "me", ""),
        g("11", "maybe", "me", "2026-11-20")
      )
    do assert(!GoldVerification.verify(List(bad)).ok, bad.cols.toString)
    assert(
      !GoldVerification
        .verify(List(g("12", "same", "me", "2026-11-20"), g("12", "same", "me", "2026-11-20")))
        .ok
    ) // duplicate id
    val wrongId = g("13", "same", "me", "2026-11-20")
    assert(
      !GoldVerification
        .verify(List(GoldRow(wrongId.cols.updated("pair_id", "p-0000000000000000"))))
        .ok
    )
  }

  test("CSV round trip with commas, quotes, line breaks and unicode; header is enforced") {
    val tricky = List("a,b", "say \"hi\"", "line\nbreak", "Ünïcode ✓", "", "plain")
    val csv    = Csv.write(List("h1", "h2", "h3", "h4", "h5", "h6"), List(tricky, tricky.reverse))
    assert(Csv.parse(csv) == List(List("h1", "h2", "h3", "h4", "h5", "h6"), tricky, tricky.reverse))
    assert(GoldFile.parse("a,b\n1,2\n").isLeft)
    assert(GoldFile.parse(GoldColumns.Header + "\nonly,two\n").isLeft)
    assert(GoldFile.parse("").isLeft)
  }
