package scholarchain.er.eval

import scala.util.Random
import scholarchain.core.*
import scholarchain.er.policy.ConflictKinds

// Evaluation code (STEP 4). It runs only on rows the human labeled `same` or `different`. Labels
// are never used to set feature weights (weights come only from configuration), and thresholds are
// chosen on the DEV part only. Headline numbers are reported on the held-out TEST part only.
// Numbers on the SYNTHETIC rows in src/test are code tests, not results.

/** A matcher prediction for one pair, as far as evaluation needs it. */
final case class Prediction(
    path: ResolutionPath,
    outcome: ResolutionOutcome,
    score: Option[Double],
    reasons: List[String]
)

/** What the pipeline OUTPUT says about a pair: whether both records are in one resolved cluster.
  * `pipelineDecision` is false when the pipeline made no decision for the pair (then only this
  * cluster-level prediction is a pipeline output).
  */
final case class ClusterPrediction(sameCluster: Boolean, pipelineDecision: Boolean)

/** One labeled pair with its prediction. `unit` identifies the logical unit (copies of one logical
  * pair across sources share it); `cluster` is the group that must not straddle the split.
  * `clusterLevel` is None when a record is in no output cluster.
  */
final case class EvalRow(
    pairId: String,
    kind: String,
    label: String,
    unit: String,
    cluster: String,
    prediction: Prediction,
    assistant: String = "", // assistant_suggestion of the queue row, for the agreement report only
    clusterLevel: Option[ClusterPrediction] = None
)

/** Confusion counts of labels (same, different) against outcomes. */
final case class Confusion(
    sameAccepted: Int,
    sameRejected: Int,
    sameUnresolved: Int,
    sameConflict: Int,
    diffAccepted: Int,
    diffRejected: Int,
    diffUnresolved: Int,
    diffConflict: Int
):
  def labeled: Int =
    sameAccepted + sameRejected + sameUnresolved + sameConflict + diffAccepted + diffRejected + diffUnresolved + diffConflict
  def decided: Int    = sameAccepted + sameRejected + diffAccepted + diffRejected
  def unresolved: Int = sameUnresolved + diffUnresolved
  def conflict: Int   = sameConflict + diffConflict

object Confusion:
  def of(rows: List[EvalRow]): Confusion =
    def n(l: String, o: ResolutionOutcome) =
      rows.count(r => r.label == l && r.prediction.outcome == o)
    Confusion(
      n("same", ResolutionOutcome.Accepted),
      n("same", ResolutionOutcome.Rejected),
      n("same", ResolutionOutcome.Unresolved),
      n("same", ResolutionOutcome.Conflict),
      n("different", ResolutionOutcome.Accepted),
      n("different", ResolutionOutcome.Rejected),
      n("different", ResolutionOutcome.Unresolved),
      n("different", ResolutionOutcome.Conflict)
    )

/** Precision, recall and F1 as optional numbers (None when the denominator is 0) with Wilson 95%
  * intervals. `decided` view: unresolved and conflict rows are left out. `strict` view: they count
  * as "predicted different". `lenient` view: they count as "predicted same".
  */
final case class Prf(
    precision: Option[Double],
    recall: Option[Double],
    f1: Option[Double],
    precisionCi: Option[(Double, Double)],
    recallCi: Option[(Double, Double)]
)

object Metrics:
  def wilson(k: Int, n: Int, z: Double = 1.96): Option[(Double, Double)] =
    if n <= 0 then None
    else
      val p      = k.toDouble / n
      val z2     = z * z
      val denom  = 1 + z2 / n
      val centre = (p + z2 / (2 * n)) / denom
      val half   = z * math.sqrt(p * (1 - p) / n + z2 / (4.0 * n * n)) / denom
      Some((math.max(0.0, centre - half), math.min(1.0, centre + half)))

  def prf(tp: Int, fp: Int, fn: Int): Prf =
    val p = if tp + fp == 0 then None else Some(tp.toDouble / (tp + fp))
    val r = if tp + fn == 0 then None else Some(tp.toDouble / (tp + fn))
    val f = (p, r) match
      case (Some(a), Some(b)) if a + b > 0 => Some(2 * a * b / (a + b))
      case _                               => None
    Prf(p, r, f, wilson(tp, tp + fp), wilson(tp, tp + fn))

  def decided(c: Confusion): Prf = prf(c.sameAccepted, c.diffAccepted, c.sameRejected)

  def strict(c: Confusion): Prf =
    prf(c.sameAccepted, c.diffAccepted, c.sameRejected + c.sameUnresolved + c.sameConflict)

  /** Lenient view: unresolved and conflict rows count as "predicted same", so a same-labeled one is
    * a true positive and a different-labeled one is a false positive.
    */
  def lenient(c: Confusion): Prf =
    prf(
      c.sameAccepted + c.sameUnresolved + c.sameConflict,
      c.diffAccepted + c.diffUnresolved + c.diffConflict,
      c.sameRejected
    )

  private def fmt(o: Option[Double])          = o.map(d => f"$d%.3f").getOrElse("n/a")
  private def ci(o: Option[(Double, Double)]) =
    o.map((a, b) => f"[$a%.3f, $b%.3f]").getOrElse("n/a")

  def line(name: String, p: Prf): String =
    s"  $name: precision ${fmt(p.precision)} ${ci(p.precisionCi)}, recall ${fmt(p.recall)} ${ci(p.recallCi)}, F1 ${fmt(p.f1)}"

  /** Text block for one group of rows. */
  def block(title: String, rows: List[EvalRow]): String =
    val c       = Confusion.of(rows)
    val units   = rows.map(_.unit).distinct.size
    val covered = if c.labeled == 0 then "n/a" else f"${c.decided.toDouble / c.labeled}%.3f"
    val unres   = if c.labeled == 0 then "n/a" else f"${c.unresolved.toDouble / c.labeled}%.3f"
    List(
      s"$title: ${rows.size} rows, $units logical units",
      s"  confusion (label x outcome): same -> accepted ${c.sameAccepted}, rejected ${c.sameRejected}, unresolved ${c.sameUnresolved}, conflict ${c.sameConflict}; different -> accepted ${c.diffAccepted}, rejected ${c.diffRejected}, unresolved ${c.diffUnresolved}, conflict ${c.diffConflict}",
      s"  coverage (decided / labeled): $covered; unresolved rate: $unres; conflict rows: ${c.conflict} (reported separately, not in precision or recall)",
      conflictLine(rows),
      line("decided view (unresolved and conflict left out)", decided(c)),
      line("analysis, strict view (unresolved and conflict as different)", strict(c)),
      line("analysis, lenient view (unresolved and conflict as same)", lenient(c))
    ).mkString("\n")

  /** Conflicts split in two kinds: authoritative-ID conflicts (ORCID, OpenAlex, DOI) and
    * cannot-link conflicts (a pair that is rejected or unresolved on its own but sits inside an
    * accepted component). A "same" pair wrongly turned into a cannot-link conflict leaves the
    * decided recall; it is visible only in the strict view and in the missed list.
    */
  def conflictLine(rows: List[EvalRow]): String =
    val cs   = rows.filter(_.prediction.outcome == ResolutionOutcome.Conflict)
    val auth = cs.filter(r => ConflictKinds.authoritative(r.prediction.reasons))
    val cl   = cs.filterNot(r => ConflictKinds.authoritative(r.prediction.reasons))
    def lab(xs: List[EvalRow]) =
      s"same ${xs.count(_.label == "same")}, different ${xs.count(_.label == "different")}"
    s"  conflicts: authoritative-ID ${auth.size} (${lab(auth)}); cannot-link only (probabilistic) ${cl.size} (${lab(cl)}). A pair labeled same but turned into a conflict drops out of decided recall and shows only in the strict view and the missed list."

  /** Human / assistant agreement, so anchoring is visible. */
  def agreement(rows: List[EvalRow]): String =
    val withA  = rows.filter(r => r.assistant == "same" || r.assistant == "different")
    val unsure = rows.count(_.assistant == "unsure")
    if withA.isEmpty then "assistant agreement: no rows with an assistant_suggestion"
    else
      val agree = withA.count(r => r.assistant == r.label)
      f"assistant agreement: ${agree.toDouble / withA.size}%.3f ($agree of ${withA.size} rows where the assistant said same or different; $unsure rows the assistant called unsure). A high rate can mean the human followed the suggestion."

  val Caveat: String =
    "CAVEAT: the queue is stratified. It oversamples near-threshold pairs, hard negatives, conflicts and a 10-pair near-duplicate work stratum. Work exact-identifier positives are sampled from matcher-accepted pairs only, so work recall cannot be measured on them. These headline numbers are not population estimates."

  /** One representative row per logical unit (the smallest pair id). */
  def unitRows(rows: List[EvalRow]): List[EvalRow] =
    rows.groupBy(_.unit).values.map(_.minBy(_.pairId)).toList.sortBy(_.pairId)

  /** Full report for rows of one kind: overall, by path, and at logical-unit level. The
    * LLM-adjudicated path is always NOT EVALUATED.
    */
  def report(kindName: String, rows: List[EvalRow]): String =
    val paths = List(
      ResolutionPath.ExactId,
      ResolutionPath.DeterministicBibliographic,
      ResolutionPath.Probabilistic
    )
    val byPath =
      paths.map(p => block(s"$kindName / path ${p.wire}", rows.filter(_.prediction.path == p)))
    List(
      block(s"$kindName / all paths (rows)", rows),
      block(s"$kindName / all paths (one row per logical unit)", unitRows(rows))
    ).mkString("\n") + "\n" + byPath.mkString("\n") +
      s"\n$kindName / path llm_adjudicated: NOT EVALUATED (no live adjudicator exists; never estimated)" +
      "\n" + kindName + " / " + agreement(rows) + "\n" + Caveat

/** Cluster-level evaluation: it scores what the pipeline outputs. A pair is predicted "same" when
  * both records are in one resolved cluster. This sees transitive merges and component splits that
  * the decision-level view cannot see. Rows without a cluster-level prediction are left out and
  * counted.
  */
object ClusterLevel:
  final case class Counts(tp: Int, fp: Int, fn: Int, tn: Int)

  def counts(rows: List[EvalRow]): Counts =
    def n(l: String, same: Boolean) =
      rows.count(r => r.label == l && r.clusterLevel.exists(_.sameCluster == same))
    Counts(n("same", true), n("different", true), n("same", false), n("different", false))

  def report(kindName: String, rows: List[EvalRow]): String =
    val scored    = rows.filter(_.clusterLevel.isDefined)
    val c         = counts(scored)
    val u         = counts(Metrics.unitRows(scored))
    val noDraft   = scored.count(_.clusterLevel.exists(!_.pipelineDecision))
    val withDraft = scored.filter(_.clusterLevel.exists(_.pipelineDecision))
    val accNot    = withDraft.count(r =>
      r.prediction.outcome == ResolutionOutcome.Accepted && r.clusterLevel.exists(!_.sameCluster)
    )
    val notAccIn = withDraft.count(r =>
      r.prediction.outcome != ResolutionOutcome.Accepted && r.clusterLevel.exists(_.sameCluster)
    )
    List(
      s"$kindName / CLUSTER LEVEL (same output cluster or not; this is what the pipeline outputs): ${scored.size} rows, ${scored.map(_.unit).distinct.size} logical units",
      s"  true positive ${c.tp}, false positive ${c.fp}, false negative ${c.fn}, true negative ${c.tn}",
      Metrics.line("cluster level (rows)", Metrics.prf(c.tp, c.fp, c.fn)),
      Metrics.line("cluster level (one row per logical unit)", Metrics.prf(u.tp, u.fp, u.fn)),
      s"  labeled pairs with no pipeline decision: $noDraft (scored at cluster level only). The decision-level section scores them with a direct policy call, which is not a pipeline decision.",
      s"  decision and cluster disagree: ${accNot + notAccIn} (accepted but not in one cluster $accNot; not accepted but in one cluster $notAccIn)",
      s"  rows without a cluster-level prediction (a record in no output cluster): ${rows.size - scored.size}",
      "  the clusters are the pipeline output at the CONFIGURED thresholds; DEV re-thresholding does not apply to this section"
    ).mkString("\n")

object Sensitivity:
  /** Re-threshold the probabilistic predictions of `rows`. Rules that do not depend on the
    * thresholds (exact ID, deterministic, name gate) are kept, and CONFLICT rows (including
    * cluster-stage cannot-link conflicts) are never rewritten.
    */
  def rethreshold(rows: List[EvalRow], accept: Double, review: Double): List[EvalRow] =
    rows.map { r =>
      val p = r.prediction
      (p.path, p.score) match
        case (ResolutionPath.Probabilistic, Some(sc))
            if p.outcome != ResolutionOutcome.Conflict && !p.reasons.contains(
              "name_incompatible"
            ) =>
          val o =
            if sc >= accept then ResolutionOutcome.Accepted
            else if sc < review then ResolutionOutcome.Rejected
            else ResolutionOutcome.Unresolved
          r.copy(prediction = p.copy(outcome = o))
        case _ => r
    }

  final case class Cell(
      accept: Double,
      review: Double,
      strict: Prf,
      coverage: Double,
      unresolvedRate: Double
  )

  def grid(rows: List[EvalRow], accepts: List[Double], reviews: List[Double]): List[Cell] =
    for
      a <- accepts
      r <- reviews if r <= a
    yield
      val c = Confusion.of(rethreshold(rows, a, r))
      Cell(
        a,
        r,
        Metrics.strict(c),
        if c.labeled == 0 then 0.0 else c.decided.toDouble / c.labeled,
        if c.labeled == 0 then 0.0 else c.unresolved.toDouble / c.labeled
      )

  def table(title: String, cells: List[Cell]): String =
    ("ANALYSIS (threshold sensitivity, not headline numbers): " + title) + "\n" +
      cells
        .map(c =>
          f"  accept ${c.accept}%.2f review ${c.review}%.2f: strict P ${c.strict.precision.map(d => f"$d%.3f").getOrElse("n/a")} R ${c.strict.recall.map(d => f"$d%.3f").getOrElse("n/a")} F1 ${c.strict.f1.map(d => f"$d%.3f").getOrElse("n/a")} coverage ${c.coverage}%.3f unresolved ${c.unresolvedRate}%.3f"
        )
        .mkString("\n")

  /** Choose thresholds on DEV rows only: maximise the strict F1 over the grid; ties go to the pair
    * closest to the current thresholds, then to the lower accept. The signature takes only the dev
    * rows on purpose.
    */
  def chooseOnDev(
      dev: List[EvalRow],
      current: (Double, Double),
      accepts: List[Double],
      reviews: List[Double]
  ): ((Double, Double), List[Cell]) =
    val cells = grid(dev, accepts, reviews)
    if cells.isEmpty then (current, cells)
    else
      def f1(c: Cell)   = c.strict.f1.getOrElse(-1.0)
      def dist(c: Cell) = math.abs(c.accept - current._1) + math.abs(c.review - current._2)
      val best          = cells.minBy(c => (-f1(c), dist(c), c.accept, c.review))
      ((best.accept, best.review), cells)

/** Dev and test parts. `assignment` maps each cluster to `dev` or `test`. */
final case class Split(
    seed: Long,
    ratio: String,
    dev: List[EvalRow],
    test: List[EvalRow],
    assignment: Map[String, String]
)

object Splitter:
  val Seed: Long = 20261121L

  /** 50/50, clustered (every cluster entirely on one side), best-effort stratified by kind and
    * label: clusters are visited in seeded random order and each goes to the side that has fewer
    * rows of the cluster's strata so far. Deterministic for a seed.
    */
  def split(rows: List[EvalRow], seed: Long = Seed): Split =
    val rnd       = new Random(seed)
    val clusters  = rows.groupBy(_.cluster).toList.sortBy(_._1)
    val order     = rnd.shuffle(clusters)
    var devCount  = Map.empty[String, Int].withDefaultValue(0)
    var testCount = Map.empty[String, Int].withDefaultValue(0)
    val assign    = scala.collection.mutable.LinkedHashMap.empty[String, String]
    order.foreach { (cl, rs) =>
      val keys = rs.map(r => r.kind + "|" + r.label)
      val d    = keys.map(devCount(_)).sum
      val t    = keys.map(testCount(_)).sum
      val side = if d < t then "dev"
      else if t < d then "test"
      else if assign.size % 2 == 0 then "dev"
      else "test"
      assign(cl) = side
      keys.foreach { k =>
        if side == "dev" then devCount += k -> (devCount(k) + 1)
        else testCount += k                 -> (testCount(k) + 1)
      }
    }
    Split(
      seed,
      "50/50 clustered",
      rows.filter(r => assign(r.cluster) == "dev").sortBy(_.pairId),
      rows.filter(r => assign(r.cluster) == "test").sortBy(_.pairId),
      assign.toMap
    )

object ErrorAnalysis:
  /** False positives (accepted but labeled different) and false negatives (rejected but labeled
    * same), at most `limit` of each, plus the count that exists and the same rows missed by
    * unresolved or conflict outcomes. When fewer than `limit` exist the text says how many.
    */
  def text(rows: List[EvalRow], limit: Int = 10): String =
    val fps =
      rows.filter(r => r.label == "different" && r.prediction.outcome == ResolutionOutcome.Accepted)
    val fns =
      rows.filter(r => r.label == "same" && r.prediction.outcome == ResolutionOutcome.Rejected)
    val missed = rows.filter(r =>
      r.label == "same" &&
        (r.prediction.outcome == ResolutionOutcome.Unresolved || r.prediction.outcome == ResolutionOutcome.Conflict)
    )
    def show(r: EvalRow) =
      s"    ${r.pairId} ${r.kind} path ${r.prediction.path.wire} outcome ${r.prediction.outcome.wire} score ${r.prediction.score.map(d => f"$d%.3f").getOrElse("none")} reasons ${r.prediction.reasons.mkString(",")}"
    def part(name: String, xs: List[EvalRow]) =
      val note =
        if xs.size >= limit then s"showing $limit of ${xs.size}"
        else s"only ${xs.size} exist (fewer than $limit)"
      s"  $name ($note):\n" + xs.take(limit).sortBy(_.pairId).map(show).mkString("\n")
    List(
      "ERROR ANALYSIS",
      part("false positives", fps),
      part("false negatives", fns),
      part("missed by unresolved or conflict (label same)", missed)
    ).mkString("\n")

/** Per-stratum analysis. The sampling stratum of a pair is NOT in the blinded gold CSV and is never
  * given to the matcher. It is recomputed in memory by the (deterministic) queue generator, mapped
  * by `pair_id`, and used only here, after the matcher has decided. The mapping is trusted only
  * when the regenerated `pair_id` set equals the gold file's `pair_id` set.
  */
object StrataAnalysis:
  /** A stratum with fewer logical units than this is THIN: shown as counts, never as a rate. */
  val ThinUnits = 10

  /** The stratum that is reported as its own block, apart from the others. */
  val Separate: String = Strata.HomOrcid

  /** pair_id to stratum, for the pairs the generator selected. */
  def mapping(res: QueueResult): Map[String, String] =
    res.selected.map(p => GoldRow.pairId(p.kind, p.left, p.right) -> p.stratum).toMap

  /** The mapping when the regenerated pair_id set equals the gold pair_id set; otherwise a clear
    * "strata not reproduced" message (never a guess).
    */
  def reproduce(
      goldIds: Set[String],
      regenerated: Map[String, String],
      goldRowCount: Option[Int] = None
  ): Either[String, Map[String, String]] =
    val rid = regenerated.keySet
    val dup = goldRowCount.exists(_ != goldIds.size)
    if dup then
      Left(
        s"strata not reproduced: the gold file has ${goldRowCount.get} rows but ${goldIds.size} distinct pair_ids (a duplicate pair_id). The per-stratum section is skipped (strata are never guessed)."
      )
    else if rid == goldIds then Right(regenerated)
    else
      Left(
        s"strata not reproduced: the regenerated queue has ${rid.size} pair_ids, the gold file has ${goldIds.size}; ${(rid -- goldIds).size} only in the regenerated queue, ${(goldIds -- rid).size} only in the gold file. The per-stratum section is skipped (strata are never guessed)."
      )

  private def frac(n: Int, d: Int): String = if d == 0 then "n/a" else s"$n/$d"

  /** Counts instead of rates, for a thin stratum. */
  private def countLines(c: Confusion): List[String] =
    List(
      s"  counts only (thin stratum, not a rate): decided precision ${frac(c.sameAccepted, c.sameAccepted + c.diffAccepted)}, decided recall ${frac(c.sameAccepted, c.sameAccepted + c.sameRejected)}",
      s"  counts only: strict precision ${frac(c.sameAccepted, c.sameAccepted + c.diffAccepted)}, strict recall ${frac(c.sameAccepted, c.sameAccepted + c.sameRejected + c.sameUnresolved + c.sameConflict)}",
      s"  counts only: lenient precision ${frac(c.sameAccepted + c.sameUnresolved + c.sameConflict, c.sameAccepted + c.sameUnresolved + c.sameConflict + c.diffAccepted + c.diffUnresolved + c.diffConflict)}, lenient recall ${frac(c.sameAccepted + c.sameUnresolved + c.sameConflict, c.sameAccepted + c.sameUnresolved + c.sameConflict + c.sameRejected)}"
    )

  private def singleCase(rows: List[EvalRow]): List[String] =
    val r      = Metrics.unitRows(rows).head
    val agree  = rows.map(x => (x.label, x.prediction.outcome)).distinct.size == 1
    val reason = r.prediction.reasons.mkString(",")
    List(
      s"  SINGLE CASE (one logical unit, ${rows.size} row(s)); no rate is given.",
      s"  its result: label ${r.label}, outcome ${r.prediction.outcome.wire}, path ${r.prediction.path.wire}, reasons $reason (representative ${r.pairId}; all rows of the unit agree: ${
          if agree then "yes" else "NO"
        })"
    )

  /** One stratum: all gold rows of it (for the label counts, unsure included) and its evaluable
    * rows.
    */
  def stratumBlock(name: String, goldRows: List[GoldRow], rows: List[EvalRow]): String =
    val units = rows.map(_.unit).distinct.size
    val s     = goldRows.count(_.label == "same")
    val d     = goldRows.count(_.label == "different")
    val u     = goldRows.count(_.label == "unsure")
    val head  =
      s"stratum $name: gold rows (all) ${goldRows.size}; labeled same/different rows ${rows.size} in $units logical units; labels same $s, different $d, unsure $u (unsure is counted here and left out of every metric)"
    val body =
      if units == 0 then List("  no same/different rows; nothing to evaluate")
      else if units == 1 then
        val c = Confusion.of(rows)
        List(
          s"  confusion (label x outcome): same -> accepted ${c.sameAccepted}, rejected ${c.sameRejected}, unresolved ${c.sameUnresolved}, conflict ${c.sameConflict}; different -> accepted ${c.diffAccepted}, rejected ${c.diffRejected}, unresolved ${c.diffUnresolved}, conflict ${c.diffConflict}"
        ) ++ singleCase(rows)
      else
        val c     = Confusion.of(rows)
        val uc    = Confusion.of(Metrics.unitRows(rows))
        val unitL =
          s"  per logical unit (one row per unit) confusion: same -> accepted ${uc.sameAccepted}, rejected ${uc.sameRejected}, unresolved ${uc.sameUnresolved}, conflict ${uc.sameConflict}; different -> accepted ${uc.diffAccepted}, rejected ${uc.diffRejected}, unresolved ${uc.diffUnresolved}, conflict ${uc.diffConflict}"
        if units < ThinUnits then
          // counts only: no rate, no interval anywhere in a thin block
          List(
            s"  THIN: only $units logical units; read the counts, not rates",
            s"  confusion (label x outcome): same -> accepted ${c.sameAccepted}, rejected ${c.sameRejected}, unresolved ${c.sameUnresolved}, conflict ${c.sameConflict}; different -> accepted ${c.diffAccepted}, rejected ${c.diffRejected}, unresolved ${c.diffUnresolved}, conflict ${c.diffConflict}",
            s"  coverage: ${c.decided} decided of ${c.labeled} labeled; unresolved: ${c.unresolved}; conflict rows: ${c.conflict} (reported separately, not in precision or recall)",
            Metrics.conflictLine(rows)
          ) ++ (unitL :: countLines(c))
        else
          val lines = Metrics.block(s"  rows of $name", rows).linesIterator.toList.drop(1)
          lines :+ unitL
    (head :: body).mkString("\n")

  def isThin(rows: List[EvalRow]): Boolean = rows.map(_.unit).distinct.size < ThinUnits

  /** The section. `rows` are all evaluable rows (dev and test together); `gold` all gold rows. */
  def report(gold: List[GoldRow], rows: List[EvalRow], strata: Map[String, String]): String =
    val goldBy          = gold.groupBy(g => strata.getOrElse(g.pairId, "UNMAPPED"))
    val rowsBy          = rows.groupBy(r => strata.getOrElse(r.pairId, "UNMAPPED"))
    def one(st: String) =
      stratumBlock(st, goldBy.getOrElse(st, Nil), rowsBy.getOrElse(st, Nil))
    val order = Strata.Targets.map(_._1).filter(st => goldBy.contains(st))
    val empty = Strata.Targets.map(_._1).filterNot(goldBy.contains)
    val thin  = order.filter(st => isThin(rowsBy.getOrElse(st, Nil)))
    val sep   =
      if goldBy.contains(Separate) then
        List(
          s"=== ${Separate.toUpperCase} (reported separately from the headline) ===",
          one(Separate)
        )
      else List(s"=== ${Separate.toUpperCase}: no rows in the gold file ===")
    (List(
      "BY STRATUM (analysis, not headline)",
      s"  Uses ALL labeled rows (dev and test together, ${rows.size} labeled same/different rows; gold rows (all) ${gold.size}) because strata are small. This is analysis on rows the thresholds were partly chosen on, not a held-out headline and not a population estimate. A stratum under $ThinUnits logical units is THIN and shows counts only; a one-unit stratum is a single case."
    ) ++ sep ++ List("=== OTHER STRATA ===") ++ order.filterNot(_ == Separate).map(one) ++
      List(
        s"strata with no gold rows: ${if empty.isEmpty then "none" else empty.mkString(", ")}",
        s"thin strata (fewer than $ThinUnits logical units): ${
            if thin.isEmpty then "none"
            else
              thin.map(st => s"$st (${rowsBy.getOrElse(st, Nil).map(_.unit).distinct.size})").mkString(", ")
          }"
      )).mkString("\n")
