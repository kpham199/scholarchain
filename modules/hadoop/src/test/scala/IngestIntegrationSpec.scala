package scholarchain.hadoop

import org.scalatest.funsuite.AnyFunSuite
import scholarchain.core.*

/** Adversarial and edge inputs through the real jobs (LocalJobRunner). */
class IngestIntegrationSpec extends AnyFunSuite:
  import IngestHarness.*

  private val head = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<dblp>\n"
  private def art(
      key: String,
      title: String,
      authors: String = "<author>A One</author><author>B Two</author>"
  ) =
    s"""<article key="$key" mdate="2020-01-01">$authors<title>$title</title><year>2020</year><journal>J</journal></article>
"""

  test("ingest rejects with reasons, counts duplicates and conflicts, loses nothing silently") {
    val small = TestEnv.settings.copy(maxRecordBytes = 1500)
    val xml   = head +
      art("a/b/Dup", "same") + art("a/b/Dup", "same") +
      art("a/b/Conf", "first") + art("a/b/Conf", "second") +
      art("a/b/Uni", "Unicode ü 中文 &eacute; 😀", "<author>Zoë 张伟</author>") +
      "<article key=\"a/b/Broken\"><title>never closed</title>\n" +
      art("a/b/AfterBroken", "after") +
      "<article key=\"a/b/Ent\"><title>bad &bogus; entity</title><year>2020</year></article>\n" +
      "<article><title>no key</title><year>2020</year></article>\n" +
      "<article key=\"a/b/NoTitle\"><year>2020</year></article>\n" +
      "<foo key=\"a/b/Foo\"><title>t</title><year>2020</year></foo>\n" +
      "<www key=\"homepages/x\"><author>Home Page</author><title>Home</title></www>\n" +
      art("a/b/Big", "x" * 2000) +
      "</dblp>"
    val out     = ingest("adv", Map("dblp" -> List("adv.xml" -> xml)), s = small)
    val rejects = TestEnv.read[RejectRecord](linesIn(out, "rejects"))
    info(rejects.map(r => s"${r.reason.wire}: ${r.detail.take(60)}").mkString(" | "))
    val reasons = rejects.groupBy(_.reason).view.mapValues(_.size).toMap
    assert(reasons(RejectReason.MalformedInput) == 2)
    assert(reasons(RejectReason.MissingKey) == 1)
    assert(reasons(RejectReason.MissingRequiredField) == 1)
    assert(reasons(RejectReason.UnsupportedRecordType) == 1)
    assert(reasons(RejectReason.RecordTooLarge) == 1)
    assert(reasons(RejectReason.DuplicateConflict) == 1)
    assert(
      rejects.forall(r =>
        r.rawSha256.length == 64 && r.rawExcerpt.length <= small.rejectMaxExcerptChars &&
          r.provenance.codeVersion == TestEnv.CodeVersion
      )
    )
    val works = TestEnv.read[WorkRecord](linesIn(out, "work"))
    assert(
      works.map(_.sourceRecordId).sorted == List(
        "a/b/AfterBroken",
        "a/b/Conf",
        "a/b/Dup",
        "a/b/Uni"
      )
    )
    assert(counters("scholarchain/duplicate") >= 1 && counters("scholarchain/conflict") == 1)
    assert(counters("scholarchain/non_work_record") == 1)
    assert(counters("scholarchain/missing_key") == 1)
    assert(works.find(_.sourceRecordId == "a/b/Uni").get.title == "Unicode ü 中文 é 😀")
    assert(TestEnv.read[AuthorMention](linesIn(out, "mention")).exists(_.rawName == "Zoë 张伟"))
    assert(
      counters("scholarchain/input") == counters("scholarchain/accepted") + counters(
        "scholarchain/rejected"
      )
    )
  }

  test("OpenAlex and Crossref: malformed JSON and bad records are rejected with reasons") {
    val oa =
      """{"results":[{"id":"https://openalex.org/W9","title":"ok","publication_year":2020,"authorships":[]},{"id":"https://openalex.org/W10","title":null,"publication_year":2020},{"title":"nokey","publication_year":2020}]}"""
    val cr =
      "{\"DOI\":\"10.1/ok\",\"title\":[\"t\"],\"issued\":{\"date-parts\":[[2020]]},\"author\":[{\"family\":\"Only\"}]}\n{broken\n{\"DOI\":\"not-a-doi\",\"title\":[\"t\"],\"issued\":{\"date-parts\":[[2020]]}}\n"
    val out =
      ingest("json", Map("openalex" -> List("o.json" -> oa), "crossref" -> List("c.jsonl" -> cr)))
    val reasons = TestEnv
      .read[RejectRecord](linesIn(out, "rejects"))
      .map(_.reason)
      .groupBy(identity)
      .view
      .mapValues(_.size)
      .toMap
    assert(
      reasons == Map(
        RejectReason.MissingRequiredField -> 1,
        RejectReason.MissingKey           -> 1,
        RejectReason.MalformedInput       -> 1,
        RejectReason.InvalidValue         -> 1
      )
    )
    assert(
      TestEnv.read[WorkRecord](linesIn(out, "work")).map(_.workId.value).sorted == List(
        "work:doi:10.1/ok",
        "work:openalex:W9"
      )
    )
  }

  test("common-name block and giant team are bounded by the configured limits (full pipeline)") {
    val s     = TestEnv.settings.copy(blockMaxSize = 3, teamMaxSize = 4)
    val names = (1 to 6)
      .map(i =>
        art(s"c/n/W$i", s"paper $i", s"<author>Wei Wang</author><author>Coauthor $i</author>")
      )
      .mkString
    val giant = art("c/n/Giant", "giant", (1 to 9).map(i => s"<author>Giant $i</author>").mkString)
    val file  = new java.io.File(TestEnv.freshDir("giant"), "g.xml")
    java.nio.file.Files.write(file.toPath, (head + names + giant + "</dblp>").getBytes("UTF-8"))
    val (res, _) =
      TestEnv.runPipeline("giant", s, PipelineInputs(Map("dblp" -> List(file.getPath))))
    assert(res.total("teams-and-pairs", Counters.OversizeTeam) == 1)
    assert(res.gaugeMax("teams-and-pairs", Counters.MaxTeamSize) == 9)
    assert(res.total("teams-and-pairs", Counters.EmittedPair) == 6)
    assert(res.total("blocking-candidates", Counters.OversizeBlock) >= 1)
    assert(res.gaugeMax("blocking-candidates", Counters.MaxBlockSize) >= 6)
    val reports = TestEnv.lines(res.run("teams-and-pairs"), "reports")
    assert(
      reports.size == 1 && reports.head.contains("oversize_team") && reports.head.contains(
        "\"teamSize\":9"
      )
    )
    assert(TestEnv.lines(res.run("blocking-candidates"), "reports").exists(_.contains("n1:wang|w")))
  }
