package scholarchain.hadoop

import java.io.File
import java.nio.charset.StandardCharsets.{ISO_8859_1, UTF_8}
import org.apache.hadoop.conf.Configuration
import org.apache.hadoop.fs.Path
import org.apache.hadoop.mapreduce.Job
import org.scalatest.funsuite.AnyFunSuite
import scala.jdk.CollectionConverters.*
import scholarchain.core.*
import scholarchain.core.Ids.*

/** Runs one of the jobs 2 to 5 alone on hand-written input lines. */
object JobHarness:
  import TestEnv.*

  final case class Out(dir: File, counters: Map[String, Long]):
    def count(n: String): Long            = counters.getOrElse(s"scholarchain/$n", 0L)
    def lines(kind: String): List[String] = IngestHarness.linesIn(dir, kind)

  def runJob(
      name: String,
      files: Map[String, List[String]],
      build: (Configuration, RunParams, Map[String, Path], Path) => Job,
      s: HadoopSettings = settings
  ): Out =
    val root = freshDir(name)
    val ins  = files.map { (d, ls) =>
      val dir = new File(root, "in-" + d)
      dir.mkdirs()
      java.nio.file.Files.write(new File(dir, "part.txt").toPath, ls.mkString("\n").getBytes(UTF_8))
      d -> new Path(dir.toURI.toString)
    }
    val p   = RunParams(s, CodeVersion, "snap", root.toURI.getPath + "logical", Map.empty)
    val out = new File(root, "out")
    val job = build(localConf(new File(root, "_work")), p, ins, new Path(out.toURI.toString))
    assert(job.waitForCompletion(false), "job failed: " + name)
    Out(
      out,
      job.getCounters.getGroupNames.asScala.toList.flatMap { g =>
        job.getCounters.getGroup(g).asScala.toList.map(c => s"$g/${c.getName}" -> c.getValue)
      }.toMap
    )

  def prov(ds: String, file: String = "f.json"): Provenance =
    Provenance(ds, "v-" + ds, CodeVersion, Map("inputFile" -> file), "x/work")

  def work(ds: String, src: SourceType, key: String, year: Int = 2020): WorkRecord =
    WorkRecord(
      WorkRecord.SchemaVersion,
      WorkId.fromDblpKey(key).toOption.get,
      src,
      key,
      "Title " + key,
      year,
      None,
      None,
      prov(ds)
    )

  def mention(ds: String, src: SourceType, key: String, pos: Int, name: String): AuthorMention =
    AuthorMention(
      AuthorMention.SchemaVersion,
      WorkId.fromDblpKey(key).toOption.get,
      pos,
      src,
      name,
      None,
      None,
      prov(ds)
    )

class RepairRejectSpec extends AnyFunSuite:
  import JobHarness.*

  private val badOa  = """{"bad":1,"provenance":{"schemaVersion":1,"datasetId":"openalex","x":1}}"""
  private val badCr  = """{"bad":2,"provenance":{"schemaVersion":1,"datasetId":"crossref","x":1}}"""
  private val noProv = """{"bad":3}"""

  test("m1: a bad input line is counted once (schema_failure 1, rejected 1) in job 3") {
    val w = Wire.write(work("openalex", SourceType.OpenAlex, "a/b/W1"))
    val m = Wire.write(mention("openalex", SourceType.OpenAlex, "a/b/W1", 0, "Ann Aa"))
    val o = runJob(
      "m1",
      Map("w" -> List(w, badOa), "m" -> List(m)),
      (c, p, i, out) => TeamsJob.build(c, p, i("w"), i("m"), out)
    )
    assert(o.count("input") == 3)
    assert(o.count("schema_failure") == 1)
    assert(o.count("rejected") == 1)
    assert(o.lines("team").size == 1)
    val rej = TestEnv.read[RejectRecord](o.lines("rejects"))
    assert(rej.size == 1 && rej.head.reason == RejectReason.SchemaFailure)
  }

  test("m1: an orphan mention is one reject and one orphan_mention, nothing else") {
    val m = Wire.write(mention("crossref", SourceType.Crossref, "a/b/W2", 0, "Ann Aa"))
    val o = runJob(
      "orphan",
      Map("w" -> Nil, "m" -> List(m)),
      (c, p, i, out) => TeamsJob.build(c, p, i("w"), i("m"), out)
    )
    assert(
      o.count("orphan_mention") == 1 && o.count("rejected") == 1 && o.count("schema_failure") == 0
    )
    assert(TestEnv.read[RejectRecord](o.lines("rejects")).head.provenance.datasetId == "crossref")
  }

  test("m2: rejects of jobs 2, 3, 4 and 5 carry the dataset of the bad record, not dblp") {
    val t = runJob(
      "m2a",
      Map("w" -> List(badOa), "m" -> List(badCr)),
      (c, p, i, out) => TeamsJob.build(c, p, i("w"), i("m"), out)
    )
    assert(
      TestEnv.read[RejectRecord](t.lines("rejects")).map(_.provenance.datasetId).toSet ==
        Set("openalex", "crossref")
    )
    val e = runJob(
      "m2b",
      Map("k" -> List(badCr, noProv)),
      (c, p, i, out) => ExactIdsJob.build(c, p, i("k"), out)
    )
    assert(e.count("schema_failure") == 2)
    assert(
      TestEnv.read[RejectRecord](e.lines("rejects")).map(_.provenance.datasetId).toSet ==
        Set("crossref", "unknown")
    )
    val b = runJob(
      "m2c",
      Map("c" -> List(badOa)),
      (c, p, i, out) => BlockingJobs.blocking(c, p, i("c"), out)
    )
    assert(
      TestEnv.read[RejectRecord](b.lines("rejects")).map(_.provenance.datasetId) == List("openalex")
    )
    val k = runJob(
      "m2d",
      Map("c" -> List(badCr)),
      (c, p, i, out) => BlockingJobs.consolidate(c, p, i("c"), out)
    )
    assert(
      TestEnv.read[RejectRecord](k.lines("rejects")).map(_.provenance.datasetId) == List("crossref")
    )
  }

  private def dblpFile(enc: java.nio.charset.Charset, rec: String): Array[Byte] =
    s"""<?xml version="1.0" encoding="${enc.name}"?>
<dblp>
$rec
</dblp>""".getBytes(enc)

  test("m8: rawSha256 is the SHA-256 of the original raw record bytes (ISO-8859-1 and UTF-8 XML)") {
    List(ISO_8859_1, UTF_8).foreach { enc =>
      val rec = "<article key=\"a/b/Café\"><author>José</author><year>2020</year></article>"
      val out =
        IngestHarness.ingest("m8", Map.empty, Map("dblp" -> List("x.xml" -> dblpFile(enc, rec))))
      val rej = TestEnv.read[RejectRecord](IngestHarness.linesIn(out, "rejects"))
      assert(rej.size == 1 && rej.head.reason == RejectReason.MissingRequiredField, enc.name)
      assert(rej.head.rawSha256 == Hashing.sha256Hex(rec.getBytes(enc)), enc.name)
    }
  }

  test("m8: for an NDJSON line the hash covers the file bytes of the line (including CR)") {
    val line  = """{"id":"https://openalex.org/W7","publication_year":2020,"title":null}"""
    val bytes = (line + "\r\n").getBytes(UTF_8)
    val out   = IngestHarness.ingest("m8j", Map.empty, Map("openalex" -> List("x.jsonl" -> bytes)))
    val rej   = TestEnv.read[RejectRecord](IngestHarness.linesIn(out, "rejects"))
    assert(rej.size == 1 && rej.head.rawSha256 == Hashing.sha256Hex((line + "\r").getBytes(UTF_8)))
  }

class RepairBoundedSpec extends AnyFunSuite:
  import JobHarness.*

  test("M1: shared records stream: many variants of one venue merge to the smallest, no conflict") {
    val rec = (0 until 40)
      .map(i =>
        f"""<article key="j/x/A$i"><title>t$i</title><year>2020</year><journal>Journal variant ${i % 25}%02d</journal></article>"""
      )
      .mkString("\n")
    val xml = "<?xml version=\"1.0\"?>\n<dblp>\n" + rec + "\n</dblp>"
    val out = IngestHarness.ingest("venues", Map("dblp" -> List("v.xml" -> xml)))
    val v   = TestEnv.read[Venue](IngestHarness.linesIn(out, "venue"))
    assert(v.size == 1 && v.head.name == "Journal variant 00")
    assert(IngestHarness.counters.getOrElse("scholarchain/conflict", 0L) == 0L)
  }

  test(
    "M1: a researcher with more than 16 distinct variants keeps the 16 smallest, rejects the rest"
  ) {
    val iD          = "0000-0002-1825-0097"
    def rec(i: Int) =
      f"""<record:record xmlns:record="http://www.orcid.org/ns/record" xmlns:common="http://www.orcid.org/ns/common" xmlns:person="http://www.orcid.org/ns/person" xmlns:personal-details="http://www.orcid.org/ns/personal-details"><common:orcid-identifier><common:path>$iD</common:path></common:orcid-identifier><person:person><person:name><personal-details:given-names>Name$i%02d</personal-details:given-names><personal-details:family-name>Fam</personal-details:family-name></person:name></person:person></record:record>"""
    val xml =
      "<?xml version=\"1.0\"?>\n<wrapper>\n" + (0 until 20).map(rec).mkString("\n") + "\n</wrapper>"
    val out = IngestHarness.ingest("res", Map("orcid" -> List("o.xml" -> xml)))
    val r   = TestEnv.read[CanonicalResearcher](IngestHarness.linesIn(out, "researcher"))
    assert(r.size == 1 && r.head.displayName == "Name00 Fam")
    assert(IngestHarness.counters("scholarchain/conflict") == 19)
    val rej = TestEnv.read[RejectRecord](IngestHarness.linesIn(out, "rejects"))
    assert(rej.size == 19 && rej.forall(_.reason == RejectReason.DuplicateConflict))
  }

  test("M1: a team over the limit is streamed: all authors kept, no pairs, no coauthor surnames") {
    val s  = TestEnv.settings.copy(teamMaxSize = 5)
    val n  = 12
    val w  = Wire.write(work("dblp", SourceType.Dblp, "a/b/Big"))
    val ms = (0 until n).map(i =>
      Wire.write(mention("dblp", SourceType.Dblp, "a/b/Big", i, s"Author Number$i"))
    )
    // a duplicate of position 3 and a mention of a work that does not exist
    val extra =
      List(ms(3), Wire.write(mention("dblp", SourceType.Dblp, "a/b/Nowhere", 0, "Lost One")))
    val o = runJob(
      "stream",
      Map("w" -> List(w), "m" -> (ms.toList.reverse ++ extra)),
      (c, p, i, out) => TeamsJob.build(c, p, i("w"), i("m"), out),
      s
    )
    val team = TestEnv.read[PublicationTeam](o.lines("team"))
    assert(team.size == 1 && team.head.researcherIds.size == n)
    assert(
      team.head.researcherIds == team.head.researcherIds.sorted(using
        summon[Ordering[ResearcherId]]
      )
    )
    assert(o.lines("authorPaper").size == n && o.lines("pair").isEmpty)
    assert(
      o.lines("mentionContext")
        .map(l => upickle.default.read[MentionContext](l))
        .forall(_.coauthorSurnames.isEmpty)
    )
    assert(
      o.count("oversize_team") == 1 && o.count("orphan_mention") == 1 && o.count("duplicate") >= 1
    )
    assert(o.lines("reports").size == 1 && o.lines("reports").head.contains("\"teamSize\":12"))
    // same author set as the in-memory build of the same team (tests the two code paths agree)
    val inMem = TeamBuilder.build(
      work("dblp", SourceType.Dblp, "a/b/Big"),
      (0 until n).toList.map(i =>
        mention("dblp", SourceType.Dblp, "a/b/Big", i, s"Author Number$i")
      ),
      Fx.params.copy(settings = s)
    )
    assert(inMem.team.get.researcherIds == team.head.researcherIds && inMem.pairs.isEmpty)
  }

  test(
    "M1: an exact-id group over the member bound is cut deterministically, flagged and reported"
  ) {
    val s     = TestEnv.settings.copy(maxRecordBytes = 640) // member bound = 640 / 128 = 5
    val orcid = "0000-0002-1825-0097"
    val recs  = (0 until 12)
      .map(i =>
        s"""<article key="o/x/A$i"><author orcid="$orcid">Ann Aa</author><title>t$i</title><year>2020</year></article>"""
      )
      .mkString("\n")
    val f = new File(TestEnv.freshDir("grp"), "g.xml")
    java.nio.file.Files
      .write(f.toPath, ("<?xml version=\"1.0\"?>\n<dblp>\n" + recs + "\n</dblp>").getBytes(UTF_8))
    val (res, _) = TestEnv.runPipeline("grp", s, PipelineInputs(Map("dblp" -> List(f.getPath))))
    val g        = TestEnv
      .read[ExactIdGroup](TestEnv.lines(res.run("exact-identifiers"), "exactIdGroup"))
      .find(x => x.scheme == IdScheme.Orcid)
      .get
    assert(g.members.size == 5 && g.conflict)
    assert(g.members == g.members.sorted(using IdOrder))
    assert(res.total("exact-identifiers", "oversize_group") == 1)
    val rep = TestEnv.lines(res.run("exact-identifiers"), "reports")
    assert(
      rep.size == 1 && rep.head.contains("\"membersDropped\":7") && rep.head.contains(
        "oversize_group"
      )
    )
  }

  test("GroupAcc is order independent and flags work conflicts of one source") {
    def key(ref: String, src: SourceType) =
      ExactIdKey(
        ExactIdKey.SchemaVersion,
        IdScheme.Doi,
        "10.1/x",
        EntityKind.Work,
        ref,
        src,
        prov("dblp")
      )
    val ks = List(
      key("work:dblp:a/b/1", SourceType.Dblp),
      key("work:dblp:a/b/2", SourceType.Dblp),
      key("work:doi:10.1/x", SourceType.Crossref),
      key("work:dblp:a/b/1", SourceType.Dblp)
    )
    def run(l: List[ExactIdKey]) =
      val a = new GroupAcc(100)
      l.foreach(k => a.add(k, Wire.write(k)))
      (a.result(Fx.params), a.duplicates, a.conflict)
    assert(run(ks) == run(ks.reverse))
    val (g, d, c) = run(ks)
    assert(c && d == 1 && g.get.members.size == 3 && g.get.memberSources.size == 2)
  }

class RepairReaderSpec extends AnyFunSuite:
  import IngestHarness.*

  test(
    "m6: any top-level element is a record (unsupported ones are rejected), unknown children are fine"
  ) {
    val xml =
      """<?xml version="1.0"?>
<dblp>
<article key="k/a/1"><title>t</title><year>2020</year><newfield>x</newfield></article>
<futuretype key="k/a/2"><title>t</title><year>2020</year></futuretype>
<article key="k/a/3"><title>t3</title><year>2020</year></article>
</dblp>"""
    val out = ingest("m6", Map("dblp" -> List("m.xml" -> xml)))
    assert(
      TestEnv.read[WorkRecord](linesIn(out, "work")).map(_.sourceRecordId) == List("k/a/1", "k/a/3")
    )
    val rej = TestEnv.read[RejectRecord](linesIn(out, "rejects"))
    assert(rej.map(_.reason) == List(RejectReason.UnsupportedRecordType))
  }

  test("m6: a file whose records have no root element is still read") {
    val xml =
      "<article key=\"k/b/1\"><title>t</title><year>2020</year></article>\n<article key=\"k/b/2\"><title>t</title><year>2020</year></article>\n"
    val out = ingest("noroot", Map("dblp" -> List("n.xml" -> xml)))
    assert(TestEnv.read[WorkRecord](linesIn(out, "work")).size == 2)
  }
