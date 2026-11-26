package scholarchain.adversarial.p11b

import java.io.{ByteArrayOutputStream, File, PrintStream}
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, Path}
import org.scalatest.funsuite.AnyFunSuite
import scholarchain.core.*
import scholarchain.core.Ids.*
import scholarchain.er.eval.*
import scholarchain.er.io.Ndjson
import scholarchain.adversarial.p11b.P11bEr.*

/** Phase 11b adversarial category 9, ER-3 (test-engineer), end to end: the REAL `EvalRunner.main`
  * over Phase 4 shaped input files (gzip NDJSON written with the ER module's own writer) and a gold
  * CSV with human labels. Only baseline 959f7d6 APIs are used.
  *
  * Threat (ER-3): the evaluation scores pair DECISIONS, and invents a decision with a direct policy
  * call for a labeled pair the pipeline never decided, so the reported precision and recall do not
  * describe the clusters Spark consumes, and a transitive over-merge is invisible. Contract after
  * the repair: the headline also scores the OUTPUT clusters and discloses labeled pairs that had no
  * pipeline decision.
  *
  * Fixture: two independent copies ("a", "b") of the reviewer's ER-1 input, so the clustered 50/50
  * split (seed 20261121) puts one copy in DEV and one in TEST. Labeled pairs per copy, both
  * "different" (they are different people): John Smith ~ Jane Smith, and the dblp "J. Smith" of
  * John's paper ~ Jane Smith. The pipeline never decides the second pair. All data is made up; the
  * labels are fixture labels, not human gold. No network, AWS, model or clock.
  */
class P11bEvalRunnerSpec extends AnyFunSuite:
  private lazy val dir: File =
    val d = new File(repoRoot, s"tests/target/p11b/eval-${ProcessHandle.current().pid()}")
    d.mkdirs()
    d

  private val copies =
    List("a", "b").map(t => chain(t, "J. Smith", List("John Smith", "Jane Smith")))

  private def goldRow(left0: String, right0: String): GoldRow =
    val (l, r) = canon(left0, right0)
    val base   = GoldColumns.All.map(_ -> "").toMap
    GoldRow(
      base ++ Map(
        "pair_id"         -> GoldRow.pairId("researcher", l, r),
        "pair_kind"       -> "researcher",
        "left_record_id"  -> l,
        "right_record_id" -> r,
        "human_label"     -> "different",
        "human_reviewer"  -> "p11b-fixture",
        "reviewed_on"     -> "2026-11-25"
      )
    )

  private def candidate(a: String, b: String): MatchCandidate =
    def mr(s: String) =
      MentionRef.parse(s).fold(es => throw new IllegalArgumentException(es.toString), identity)
    MatchCandidate(
      1,
      mr(a),
      mr(b),
      List("n1:smith|j"),
      MatchFeatures(
        true,
        true,
        true,
        1.0,
        OrcidRelation.BothMissing,
        3,
        1.0,
        0.5,
        0,
        true,
        Some(1.0),
        true
      ),
      "p11b-fv1",
      prov
    )

  /** Writes the inputs and runs EvalRunner.main, returning everything it printed. */
  private lazy val printed: String =
    val fx                   = copies.map(_.fx).reduce(_ ++ _)
    val root                 = dir.toPath
    def sub(n: String): Path = root.resolve(n)
    Ndjson.writeGz(sub("work"), fx.works)
    Ndjson.writeGz(sub("mention"), fx.mentions)
    Ndjson.writeGz(sub("exactIdGroup"), fx.groups)
    Ndjson.writeGz(sub("matchCandidate"), fx.candidates.map(candidate))
    val rows = copies.flatMap { c =>
      val List(jSmith1, _) = c.initials: @unchecked
      val List(john, jane) = c.full: @unchecked
      List(goldRow(john, jane), goldRow(jSmith1, jane))
    }
    // EvalRunner.main exits the JVM on a bad gold file: check it first, so a fixture error is a
    // test failure, not a dead test JVM
    val ver = GoldVerification.verify(rows)
    assert(ver.ok, ver.problems)
    val gold = sub("gold.csv")
    Files.writeString(gold, GoldFile.render(rows), UTF_8)
    val buf = new ByteArrayOutputStream()
    Console.withOut(new PrintStream(buf, true, UTF_8)) {
      EvalRunner.main(
        Array(
          "--gold",
          gold.toString,
          "--values",
          valuesFile.toString,
          "--candidates",
          sub("matchCandidate").toString,
          "--works",
          sub("work").toString,
          "--mentions",
          sub("mention").toString,
          "--exact-groups",
          sub("exactIdGroup").toString
        )
      )
    }
    buf.toString(UTF_8)

  /** Everything from the HEADLINE (held-out TEST part) on; empty when there is none. */
  private def headline: String =
    val i = printed.indexOf("HEADLINE (held-out TEST part only)")
    if i < 0 then "" else printed.substring(i)

  test("[guard] ER-3 fixture: EvalRunner reads the files, sees 4 labeled rows and splits 2 / 2") {
    assert(printed.contains("rows 4, labeled 4 (same 0, different 4, unsure 0)"), printed)
    assert(printed.contains("dev 2 rows, test 2 rows"), printed)
    assert(printed.contains("HEADLINE (held-out TEST part only)"), printed)
  }

  test(
    "[fail-before] ER-3: the EvalRunner headline scores the OUTPUT clusters and discloses the labeled pair the pipeline never decided"
  ) {
    val h = headline
    assert(h.contains("researcher identity / CLUSTER LEVEL"), printed)
    // J. Smith (John's paper) ~ Jane Smith has no pipeline decision: it must be said, not scored
    // silently with an invented policy call
    assert(h.contains("labeled pairs with no pipeline decision: 1"), printed)
  }
