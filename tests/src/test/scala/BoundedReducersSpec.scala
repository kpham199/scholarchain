package scholarchain.adversarial

import java.io.File
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import org.apache.hadoop.fs.Path
import org.apache.hadoop.mapreduce.Job
import org.scalatest.funsuite.AnyFunSuite
import scala.jdk.CollectionConverters.*
import scholarchain.core.*
import scholarchain.core.Ids.*
import scholarchain.hadoop.*

/** Threat: the streamed and bounded reducers of jobs 1-5. Probes duplicate and conflicting author
  * positions, orphan mentions, oversize teams, exact-id groups over the member cap, more than 16
  * variants of one shared record, unknown child elements of a DBLP record, and the dataset id that
  * a reject of a later job carries. Jobs 2-5 are run directly on hand-written intermediate files.
  */
class BoundedReducersSpec extends AnyFunSuite:
  import Adv.*

  private def prov(ds: String = "dblp") =
    Provenance(ds, s"$ds-v", CodeVersion, Map("inputFile" -> "f"), "loc")

  /** Runs one job directly: `inputs` are directories of plain NDJSON text files. */
  private def runJob(
      name: String,
      s: HadoopSettings,
      inputs: List[(String, List[String])],
      build: (org.apache.hadoop.conf.Configuration, RunParams, List[Path], Path) => Job
  ): Ingested =
    val dir = freshDir(name)
    val ins = inputs.map { (sub, lines) =>
      val d = new File(dir, "in-" + sub)
      d.mkdirs()
      val text = if lines.isEmpty then "" else lines.mkString("\n") + "\n"
      Files.write(new File(d, "part-0.txt").toPath, text.getBytes(UTF_8))
      new Path(d.toURI.toString)
    }
    val p    = RunParams(s, CodeVersion, "snap", dir.toURI.getPath + "logical", Versions)
    val out  = new File(dir, "out")
    val conf = localConf(dir)
    val job  = build(conf, p, ins, new Path(out.toURI.toString))
    if !job.waitForCompletion(false) then throw new AssertionError("job failed: " + name)
    val cs = job.getCounters.getGroupNames.asScala.toList.flatMap { g =>
      job.getCounters.getGroup(g).asScala.toList.map(c => s"$g/${c.getName}" -> c.getValue)
    }.toMap
    Ingested(out, cs)

  // ------------------------------------------------------------------ job 3: teams

  private def work(key: String): WorkRecord =
    WorkRecord(
      1,
      WorkId.fromDblpKey(key).toOption.get,
      SourceType.Dblp,
      key,
      "Title " + key.replace('/', ' '),
      2020,
      None,
      None,
      prov()
    )
  private def mention(key: String, pos: Int, name: String): AuthorMention =
    AuthorMention(
      1,
      WorkId.fromDblpKey(key).toOption.get,
      pos,
      SourceType.Dblp,
      name,
      None,
      None,
      prov()
    )

  private lazy val teams: Ingested =
    val big = List(
      mention("t/o", 0, "Aa Aone"),
      mention("t/o", 1, "Bb Btwo"),
      mention("t/o", 2, "Cc Cthree"),
      mention("t/o", 2, "Cc Cthree"), // identical duplicate of position 2
      mention("t/o", 3, "Dd Dfour"),
      mention("t/o", 3, "Dd Dfour2"), // conflicting copy of position 3
      mention("t/o", 4, "Ee Efive")
    )
    val small = List(mention("t/s", 0, "Ff Fsix"), mention("t/s", 1, "Gg Gseven"))
    val dup   = List(mention("t/s", 1, "Gg Gseven")) // identical duplicate in the small team
    val orph  = List(mention("t/orphan", 0, "Hh Horph"), mention("t/orphan", 1, "Ii Iorph"))
    val ms    = (big ++ small ++ dup ++ orph).map(Wire.write(_))
    val ws    = List(work("t/o"), work("t/s")).map(Wire.write(_))
    runJob(
      "teams",
      settingsWith("hadoop.team.maxSize" -> 3),
      List("work"                        -> ws, "mention" -> ms),
      (conf, p, ins, out) => TeamsJob.build(conf, p, ins(0), ins(1), out)
    )

  test("oversize team with a duplicate and a conflicting position: one record per position") {
    val aps = teams.recs[AuthorPaperRecord]("authorPaper").filter(_.workId.value == "work:dblp:t/o")
    assert(aps.map(_.position).sorted == List(0, 1, 2, 3, 4))
    assert(aps.map(_.researcherId.value).distinct.size == 5)
    val team = teams.recs[PublicationTeam]("team").find(_.workId.value == "work:dblp:t/o").get
    assert(team.researcherIds.size == 5)
    assert(!teams.recs[CoauthorPairRecord]("pair").exists(_.workId.value == "work:dblp:t/o"))
    val rep = teams.lines("reports").map(ujson.read(_))
    assert(rep.size == 1 && rep.head("report").str == "oversize_team")
    assert(rep.head("teamSize").num == 5 && rep.head("limit").num == 3)
    assert(rep.head("pairsNotEmitted").num == 10 && rep.head("workId").str == "work:dblp:t/o")
  }

  test("counters of job 3 are exact: duplicates, conflict, orphans, rejected counted once") {
    def c(n: String) = teams.count(n)
    assert(c("oversize_team") == 1)
    assert(c("duplicate") == 2, "position 2 of t/o and position 1 of t/s")
    assert(c("conflict") == 1, "the two different copies of position 3")
    assert(c("orphan_mention") == 2)
    assert(c("rejected") == 2, "one reject per orphan mention, not counted twice")
    assert(c("emitted_pair") == 1, "only the small team expands: (Ff, Gg)")
    assert(c("no_author_work") == 0)
    val rs = teams.rejects
    assert(rs.size == 2 && rs.forall(_.reason == RejectReason.MissingRequiredField))
    assert(rs.forall(_.provenance.datasetId == "dblp"))
    assert(rs.forall(_.detail == "mention has no work work:dblp:t/orphan"))
  }

  test("oversize-team mention contexts carry no coauthor surnames; small-team contexts do") {
    val ctxs = teams.lines("mentionContext").map(upickle.default.read[MentionContext](_))
    val over = ctxs.filter(_.workId == "work:dblp:t/o")
    val smal = ctxs.filter(_.workId == "work:dblp:t/s")
    assert(over.size == 5 && over.forall(_.coauthorSurnames.isEmpty))
    assert(smal.size == 2 && smal.forall(_.coauthorSurnames.size == 1))
  }

  test("the small team with a repeated position still has exactly one pair") {
    val ps = teams.recs[CoauthorPairRecord]("pair")
    assert(ps.size == 1 && ps.head.workId.value == "work:dblp:t/s")
    assert(Set(ps.head.positionA, ps.head.positionB) == Set(0, 1))
  }

  // ------------------------------------------------------------------ job 2: group over the cap

  private lazy val groupRun: Corpus.Run =
    val xml = "<dblp>\n" + (1 to 6)
      .map(i =>
        s"""<inproceedings key="q/g$i"><author>Au $i Xx</author><title>t$i</title><year>2020</year><ee>https://doi.org/10.7777/shared</ee></inproceedings>
           |""".stripMargin
      )
      .mkString + "</dblp>\n"
    val dir = freshDir("group")
    // maxRecordBytes 512 gives a member cap of 512 / 128 = 4
    Corpus.Run(
      dir,
      pipeline(
        dir,
        stagePipeline(dir, Map("dblp" -> List(In("g.xml", xml)))),
        settingsWith("hadoop.input.maxRecordBytes" -> 512)
      )
    )

  test("an exact-id group over the member cap: kept 4 of 6, marked conflict, counted, reported") {
    val res = groupRun.res
    val run = res.run("exact-identifiers")
    val doi = recs[ExactIdGroup](run, "exactIdGroup").find(_.scheme == IdScheme.Doi).get
    assert(doi.value == "10.7777/shared")
    assert(doi.members == (1 to 4).map(i => s"work:dblp:q/g$i").toList)
    assert(doi.conflict)
    assert(res.total("exact-identifiers", Counters.OversizeGroup) == 1)
    assert(res.total("exact-identifiers", Counters.Conflict) == 1)
    val rep = lines(run, "reports").map(ujson.read(_))
    assert(rep.size == 1 && rep.head("report").str == "oversize_group")
    assert(rep.head("scheme").str == "doi" && rep.head("value").str == "10.7777/shared")
    assert(rep.head("keysSeen").num == 6 && rep.head("membersKept").num == 4)
    assert(rep.head("membersDropped").num == 2 && rep.head("limit").num == 4)
    val others = recs[ExactIdGroup](run, "exactIdGroup").filter(_.scheme == IdScheme.DblpKey)
    assert(others.size == 6 && others.forall(g => g.members.size == 1 && !g.conflict))
  }

  // ------------------------------------------------------------------ jobs 2-5: dataset of a bad line

  private val badOpenAlex =
    """{"schemaVersion":1,"bogus":true,"provenance":{"schemaVersion":1,"datasetId":"openalex","datasetVersion":"oa-v","codeVersion":"abc1234","parameters":{},"outputLocation":"x"}}"""

  private def badLineRejects(job: String, run: Ingested): Unit =
    val rs = run.rejects
    assert(rs.size == 1, s"$job: ${rs.map(_.detail)}")
    assert(rs.head.reason == RejectReason.SchemaFailure, job)
    assert(rs.head.provenance.datasetId == "openalex", job)
    assert(rs.head.rawSha256 == Hashing.sha256Hex(badOpenAlex), job)
    assert(run.count("rejected") == 1, s"$job: rejected must be counted once")

  test("a bad OpenAlex line reaching job 2 is rejected with dataset openalex") {
    val r = runJob(
      "bad2",
      settings,
      List("keys" -> List(badOpenAlex)),
      (conf, p, ins, out) => ExactIdsJob.build(conf, p, ins.head, out)
    )
    badLineRejects("job 2", r)
  }

  test("a bad OpenAlex line reaching job 3 is rejected with dataset openalex") {
    val r = runJob(
      "bad3",
      settings,
      List("work" -> List(badOpenAlex), "mention" -> Nil),
      (conf, p, ins, out) => TeamsJob.build(conf, p, ins(0), ins(1), out)
    )
    badLineRejects("job 3", r)
  }

  test("a bad OpenAlex line reaching job 4 is rejected with dataset openalex") {
    val r = runJob(
      "bad4",
      settings,
      List("ctx" -> List(badOpenAlex)),
      (conf, p, ins, out) => BlockingJobs.blocking(conf, p, ins.head, out)
    )
    badLineRejects("job 4", r)
  }

  test("a bad OpenAlex line reaching job 5 is rejected with dataset openalex") {
    val r = runJob(
      "bad5",
      settings,
      List("cand" -> List(badOpenAlex)),
      (conf, p, ins, out) => BlockingJobs.consolidate(conf, p, ins.head, out)
    )
    badLineRejects("job 5", r)
  }

  // ------------------------------------------------------------------ job 1: variants, unknown children

  private lazy val ing1: Ingested =
    val digits      = "000000015240520"
    val iD          = (digits + Orcid.checkChar(digits)).grouped(4).mkString("-")
    def rec(i: Int) =
      s"""<record:record xmlns:record="http://www.orcid.org/ns/record" xmlns:common="http://www.orcid.org/ns/common" xmlns:person="http://www.orcid.org/ns/person" xmlns:personal-details="http://www.orcid.org/ns/personal-details"><common:orcid-identifier><common:path>$iD</common:path></common:orcid-identifier><person:person><person:name><personal-details:given-names>Name</personal-details:given-names><personal-details:family-name>V%02d</personal-details:family-name></person:name></person:person></record:record>
         |""".stripMargin.format(i)
    // descending, so the smallest variant arrives last
    val orcid = "<wrapper>\n" + (19 to 0 by -1).map(rec).mkString + "</wrapper>\n"
    val dblp  =
      """<dblp>
        |<foo key="u/top"><title>t</title></foo>
        |<article key="u/unk"><author>A One</author><title>t</title><foo>x</foo><bar a="1"/><baz><qux>deep</qux></baz><year>2020</year></article>
        |<article key="u/after"><author>B Two</author><title>after</title><year>2020</year></article>
        |</dblp>
        |""".stripMargin
    ingest(
      "variants",
      Map("orcid" -> List(In("o.xml", orcid)), "dblp" -> List(In("u.xml", dblp)))
    )

  test(
    "20 distinct variants of one researcher: the smallest wins, the 19 others are conflict rejects"
  ) {
    val rs = ing1.recs[CanonicalResearcher]("researcher")
    assert(rs.size == 1 && rs.head.displayName == "Name V00")
    assert(ing1.counters.getOrElse("dataset.orcid/input", 0L) == 20)
    assert(ing1.counters.getOrElse("dataset.orcid/accepted", 0L) == 20)
    // 15 variants kept past the winner within the cap of 16, 4 evicted beyond it: all 19 rejected
    assert(ing1.count("conflict") == 19)
    val lost = ing1.rejects.filter(_.provenance.datasetId == "orcid")
    assert(lost.size == 19 && lost.forall(_.reason == RejectReason.DuplicateConflict))
    val names = lost.map(r =>
      """"displayName":"(Name V\d\d)"""".r.findFirstMatchIn(r.rawExcerpt).get.group(1)
    )
    assert(names.sorted == (1 to 19).map(i => f"Name V$i%02d").toList)
    assert(ing1.count("duplicate") == 0)
  }

  test("an unknown child element inside a DBLP record no longer breaks the record") {
    val w = ing1.works.find(_.sourceRecordId == "u/unk").getOrElse(fail("record lost"))
    assert(w.title == "t" && w.year == 2020)
    assert(ing1.mentions.filter(_.workId == w.workId).map(_.rawName) == List("A One"))
    assert(ing1.works.exists(_.sourceRecordId == "u/after"))
    // a root-level unknown element is still an unsupported record, and only that
    val rs = ing1.rejects.filter(_.provenance.datasetId == "dblp")
    assert(
      rs.map(r => (r.reason, r.detail)) == List((RejectReason.UnsupportedRecordType, "element foo"))
    )
  }
