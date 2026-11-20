package scholarchain.adversarial

import org.scalatest.funsuite.AnyFunSuite
import scholarchain.core.*
import scholarchain.hadoop.*

/** Threat: a very common name (many mentions of `Wang, L.`) makes one blocking group quadratic.
  * With `hadoop.blocking.maxBlockSize` lowered to 5 through the values-file loader, a block at the
  * limit is expanded, a block one over is counted, reported and NOT expanded, and a much larger
  * block is counted in full yet produces no candidate.
  */
class CommonNameBlockSpec extends AnyFunSuite:
  import Adv.*

  private def run  = ScaleRun.run
  private val Wang = "n1:wang|l"

  private def reports: List[ujson.Value] =
    Adv.lines(run.res.run("blocking-candidates"), "reports").map(ujson.read(_))

  private def candidates: List[MatchCandidate] =
    Adv.recs[MatchCandidate](run.res.run("candidate-consolidation"), "matchCandidate")

  test("the lowered limit comes through the values file and is what the job was given") {
    assert(ScaleRun.settings.blockMaxSize == ScaleRun.BlockLimit)
    assert(ScaleRun.settings.teamMaxSize == ScaleRun.TeamLimit)
    assert(run.res.run("blocking-candidates").counters.nonEmpty)
  }

  test("a block of exactly the limit (5 x Wang, L.) is expanded: C(5,2) = 10 candidates") {
    val cs = candidates.filter(_.blockKeys == List(Wang))
    assert(cs.size == 10)
    assert(
      cs.map(c => Set(c.mentionA.value, c.mentionB.value)).toSet.size == 10,
      "all pairs distinct"
    )
    val works = cs.flatMap(c => List(c.mentionA, c.mentionB)).map(_.workId.value).toSet
    assert(works == (1 to 5).map(i => s"work:dblp:c/n/Wang$i").toSet)
    cs.foreach { c =>
      assert(c.mentionA.workId != c.mentionB.workId, "no candidate inside one work")
      assert(c.features.surnameEqual && c.features.normalizedNameEqual && c.features.sameSource)
      assert(c.features.nameSimilarity == 1.0 && c.features.yearDelta == 0)
      assert(c.provenance.codeVersion == CodeVersion)
    }
  }

  test("a block of limit + 1 (6 x Zhang, L.) is counted and reported but not expanded") {
    val r = reports.find(_("blockKey").str == "n1:zhang|l").getOrElse(fail("no report"))
    assert(r("report").str == "oversize_block")
    assert(r("blockSize").num == 6 && r("limit").num == 5 && r("pairsNotEmitted").num == 15)
    assert(!candidates.exists(_.blockKeys.contains("n1:zhang|l")))
    assert(!candidates.exists(_.mentionA.workId.value.startsWith("work:dblp:c/n/Zhang")))
  }

  test("a block of 40 (Chen, L.) is counted in full, produces no candidate and one report") {
    val r = reports.find(_("blockKey").str == "n1:chen|l").getOrElse(fail("no report"))
    assert(r("blockSize").num == 40 && r("limit").num == 5)
    assert(r("pairsNotEmitted").num == 40 * 39 / 2)
    assert(
      !candidates.exists(c =>
        c.mentionA.workId.value.contains("/Chen") || c.mentionB.workId.value.contains("/Chen")
      )
    )
  }

  test("counters: two oversize blocks, ten candidates, largest block 40, nothing merged") {
    val j = run.res
    assert(j.total("blocking-candidates", Counters.OversizeBlock) == 2)
    assert(j.total("blocking-candidates", Counters.EmittedCandidate) == 10)
    assert(j.gaugeMax("blocking-candidates", Counters.MaxBlockSize) == 40)
    assert(j.total("candidate-consolidation", Counters.MergedCandidate) == 0)
    assert(reports.size == 2, "only the two oversize blocks are reported")
    assert(candidates.size == 10)
  }

  test("the mentions of an oversize block are not lost: they still reach author-paper records") {
    val aps = Adv.recs[AuthorPaperRecord](run.res.run("teams-and-pairs"), "authorPaper")
    assert(aps.count(_.workId.value.startsWith("work:dblp:c/n/Chen")) == 40)
    assert(aps.count(_.workId.value.startsWith("work:dblp:c/n/Zhang")) == 6)
    assert(aps.count(_.workId.value.startsWith("work:dblp:c/n/Wang")) == 5)
  }
