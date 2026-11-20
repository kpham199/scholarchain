package scholarchain.hadoop

import java.io.File
import java.nio.charset.StandardCharsets.UTF_8
import org.apache.hadoop.fs.Path
import org.apache.hadoop.io.Text
import org.apache.hadoop.mapreduce.{Job, TaskAttemptID}
import org.apache.hadoop.mapreduce.lib.input.FileInputFormat
import org.apache.hadoop.mapreduce.task.TaskAttemptContextImpl
import org.scalatest.funsuite.AnyFunSuite
import scala.jdk.CollectionConverters.*
import scholarchain.core.*
import scholarchain.core.Ids.*

object Fx:
  val params: RunParams =
    RunParams(
      TestEnv.settings,
      "abc1234",
      "snap",
      "out/logical",
      Map("dblp" -> "dblp-v", "openalex" -> "oa-v", "crossref" -> "cr-v", "orcid" -> "or-v")
    )
  def ctx(ds: String): NormCtx = NormCtx(params, ds, "in.file")
  val prov: Provenance         = Provenance("dblp", "v", "abc1234", Map.empty, "x")
  val dblpSample: String       = scala.io.Source
    .fromFile(
      TestEnv.repo("datasets/samples/dblp/dblp-inproceedings-sigir-mobisys-2020-sample.xml"),
      "UTF-8"
    )
    .mkString
  def firstRecords(n: Int): List[String] =
    "(?s)<inproceedings .*?</inproceedings>".r.findAllIn(dblpSample).take(n).toList
  def oks(r: Either[Rej, Normalized]): Normalized =
    r.fold(e => throw new AssertionError(e.toString), identity)
  def kinds(n: Normalized): Map[String, Int] = n.emits.groupBy(_.kind).view.mapValues(_.size).toMap
  def of[A: upickle.default.Reader](n: Normalized, kind: String): List[A] =
    n.emits
      .filter(_.kind == kind)
      .map(e => Wire.read[A](e.json).fold(es => throw new AssertionError(es.toString), identity))
  def reason(r: Either[Rej, Normalized]): Either[RejectReason, Unit] =
    r.left.map(_.reason).map(_ => ())

class DblpParserSpec extends AnyFunSuite:
  import Fx.*

  test("the entity resource equals the entity declarations of the committed DTD (65 entities)") {
    val dtd = scala.io.Source.fromFile(TestEnv.repo("datasets/schemas/dblp.dtd"), "UTF-8").mkString
    val re  = """<!ENTITY\s+([A-Za-z0-9]+)\s+"&#([0-9]+);"\s*>""".r
    val fromDtd = re.findAllMatchIn(dtd).map(m => m.group(1) -> m.group(2).toInt).toMap
    assert(fromDtd.size == 65)
    assert(DblpEntities.table == fromDtd)
  }

  test("named DTD entities are resolved offline, predefined ones are left alone") {
    val xml =
      """<article key="journals/x/A1" mdate="2020-01-01"><author>Jos&eacute; M&uuml;ller</author><title>Tom &amp; Jerry &szlig; <i>x</i>.</title><year>2019</year><journal>J&Ouml;</journal></article>"""
    val n = oks(DblpNormalizer.normalize(xml, ctx("dblp")))
    assert(of[AuthorMention](n, "mention").head.rawName == "José Müller")
    assert(of[WorkRecord](n, "work").head.title == "Tom & Jerry ß x.")
    assert(of[Venue](n, "venue").head.name == "JÖ")
  }

  test("unknown named entity, broken XML and trailing DOCTYPE content are malformed") {
    val bad = List(
      """<article key="a/b/C1"><title>x &nope; y</title><year>2019</year></article>""",
      """<article key="a/b/C1"><title>x</title><year>2019</article>""",
      """<article key="a/b/C1"><title>&xxe;</title><year>2019</year></article><!DOCTYPE x [<!ENTITY xxe SYSTEM "file:///etc/passwd">]>"""
    )
    bad.foreach { x =>
      assert(
        reason(DblpNormalizer.normalize(x, ctx("dblp"))) == Left(RejectReason.MalformedInput),
        x
      )
    }
  }

  test("all dblp record types are accepted; www is counted but not a work; editors are counted") {
    DblpParser.RecordTypes.filter(_ != "www").foreach { t =>
      val xml =
        s"""<$t key="x/y/Z1" mdate="2020-01-02"><author>A B</author><title>T.</title><year>2020</year></$t>"""
      val n = oks(DblpNormalizer.normalize(xml, ctx("dblp")))
      assert(kinds(n)("work") == 1 && kinds(n)("mention") == 1, t)
      assert(of[WorkDetail](n, "workDetail").head.recordType == t)
    }
    val www = oks(
      DblpNormalizer.normalize(
        """<www key="homepages/x/y"><author>A B</author><title>Home Page</title></www>""",
        ctx("dblp")
      )
    )
    assert(www.nonWork && www.emits.isEmpty)
    val proc = oks(
      DblpNormalizer.normalize(
        """<proceedings key="conf/x/2020"><editor>E One</editor><editor>E Two</editor><title>P.</title><year>2020</year><booktitle>X</booktitle></proceedings>""",
        ctx("dblp")
      )
    )
    assert(proc.notes == List(Counters.EditorIgnored, Counters.EditorIgnored))
    assert(!kinds(proc).contains("mention"))
  }

  test("rejects: unsupported element, missing key, title, year; invalid year; blank author") {
    def r(x: String) = reason(DblpNormalizer.normalize(x, ctx("dblp")))
    assert(
      r("""<foo key="a/b/C"><title>t</title><year>2020</year></foo>""") == Left(
        RejectReason.UnsupportedRecordType
      )
    )
    assert(
      r("""<article><title>t</title><year>2020</year></article>""") == Left(RejectReason.MissingKey)
    )
    assert(
      r("""<article key="a/b/C"><year>2020</year></article>""") == Left(
        RejectReason.MissingRequiredField
      )
    )
    assert(
      r("""<article key="a/b/C"><title>t</title></article>""") == Left(
        RejectReason.MissingRequiredField
      )
    )
    assert(
      r("""<article key="a/b/C"><title>t</title><year>20x0</year></article>""") == Left(
        RejectReason.InvalidValue
      )
    )
    assert(
      r(
        """<article key="a/b/C"><title>t</title><year>2020</year><author>  </author></article>"""
      ) == Left(
        RejectReason.InvalidValue
      )
    )
  }

  test("committed sample: authors keep order and orcid, DOI and exact keys are extracted") {
    val n = oks(DblpNormalizer.normalize(firstRecords(2)(1), ctx("dblp")))
    val m = of[AuthorMention](n, "mention")
    assert(m.map(_.position) == List(0, 1, 2, 3, 4, 5))
    assert(m(3).rawName == "Raffaele Perego 0001")
    assert(m(3).sourceOrcid.contains("0000-0001-7189-4724"))
    val w = of[WorkRecord](n, "work").head
    assert(
      w.doi.contains("10.1145/3397271.3401268") && w.venueId.contains(
        "venue:dblp:conf-sigir"
      ) && w.year == 2020
    )
    val keys = of[ExactIdKey](n, "exactIdKey")
    assert(keys.count(_.scheme == IdScheme.Orcid) == 3)
    assert(keys.exists(k => k.scheme == IdScheme.Doi && k.entityKind == EntityKind.Work))
    assert(keys.forall(_.provenance.datasetId == "dblp"))
  }

  test("arXiv and Semantic Scholar identifiers in ee links (fixture; the samples have none)") {
    val xml =
      """<article key="journals/corr/A1"><author>A B</author><title>T.</title><year>2021</year><journal>CoRR</journal><ee>https://arxiv.org/abs/2101.00001v2</ee><ee>https://www.semanticscholar.org/paper/0123456789abcdef0123456789abcdef01234567</ee><ee>https://doi.org/10.1000/ABC</ee></article>"""
    val keys = of[ExactIdKey](oks(DblpNormalizer.normalize(xml, ctx("dblp"))), "exactIdKey")
      .map(k => k.scheme -> k.value)
      .toSet
    assert(
      keys == Set(
        IdScheme.DblpKey         -> "journals/corr/A1",
        IdScheme.Doi             -> "10.1000/abc",
        IdScheme.Arxiv           -> "2101.00001",
        IdScheme.SemanticScholar -> "0123456789abcdef0123456789abcdef01234567"
      )
    )
  }

class ExternalNormalizerSpec extends AnyFunSuite:
  import Fx.*

  private def elements(path: String): List[String] =
    JsonRecordReader
      .elements(java.nio.file.Files.readAllBytes(TestEnv.repo(path).toPath), (_, _, _) => "BAD")
      .toList

  test("OpenAlex sample element: work, mentions with ORCID, institutions, venue, identifiers") {
    val els = elements("datasets/samples/openalex/openalex-works-by-dblp-doi-part6.json")
    assert(els.size == 2)
    val n = oks(OpenAlexNormalizer.normalize(els.head, ctx("openalex")))
    val w = of[WorkRecord](n, "work").head
    assert(
      w.workId.value == "work:openalex:W3045231300" && w.doi.contains(
        "10.1145/3397271.3402427"
      ) && w.year == 2020
    )
    assert(w.venueId.contains("venue:openalex:S4363608773"))
    val m = of[AuthorMention](n, "mention").head
    assert(
      m.sourceOrcid.contains("0000-0002-5658-2308") && m.affiliationRaw.exists(
        _.contains("Gaithersburg")
      )
    )
    val schemes = of[ExactIdKey](n, "exactIdKey").map(_.scheme).toSet
    assert(
      Set(
        IdScheme.OpenAlexWork,
        IdScheme.Doi,
        IdScheme.Mag,
        IdScheme.OpenAlexAuthor,
        IdScheme.Orcid,
        IdScheme.OpenAlexInstitution,
        IdScheme.Ror
      ).subsetOf(schemes)
    )
    assert(of[EnrichmentLink](n, "link").forall(_.linkType == LinkType.MentionInstitution))
    assert(of[Institution](n, "institution").head.institutionId == "inst:ror:05xpvk416")
  }

  test("OpenAlex: author without id; null title; no key; broken JSON; topics (fixture)") {
    val base =
      """{"id":"https://openalex.org/W1","doi":null,"title":"T","publication_year":2020,"authorships":[{"author":{"id":null,"display_name":"No Id","orcid":null},"institutions":[],"raw_affiliation_strings":[]}],"topics":[{"id":"https://openalex.org/T10","display_name":"Graph theory","score":0.9}]}"""
    val n = oks(OpenAlexNormalizer.normalize(base, ctx("openalex")))
    assert(of[AuthorMention](n, "mention").head.rawName == "No Id")
    assert(of[Topic](n, "topic").head.topicId == "topic:openalex:T10")
    assert(of[EnrichmentLink](n, "link").head.score.contains(0.9))
    assert(
      reason(
        OpenAlexNormalizer
          .normalize(base.replace("\"title\":\"T\"", "\"title\":null"), ctx("openalex"))
      ) == Left(
        RejectReason.MissingRequiredField
      )
    )
    assert(
      reason(OpenAlexNormalizer.normalize("{not json", ctx("openalex"))) == Left(
        RejectReason.MalformedInput
      )
    )
    assert(
      reason(
        OpenAlexNormalizer.normalize("""{"title":"T","publication_year":2020}""", ctx("openalex"))
      ) == Left(
        RejectReason.MissingKey
      )
    )
  }

  test("Crossref sample element: DOI work id, ordered authors with affiliation, venue by title") {
    val els = elements("datasets/samples/crossref/crossref-works-by-dblp-doi-part1.json")
    assert(els.size == 38)
    val n = oks(CrossrefNormalizer.normalize(els.head, ctx("crossref")))
    val w = of[WorkRecord](n, "work").head
    assert(
      w.workId.value == "work:doi:10.1145/3386901.3388949" && w.year == 2020 && w.title == "Gateway over the air"
    )
    val ms = of[AuthorMention](n, "mention")
    assert(ms.map(_.rawName) == List("Jinhwan Jung", "Jihoon Ryoo", "Yung Yi", "Song Min Kim"))
    assert(ms.head.affiliationRaw.contains("KAIST"))
    assert(w.venueId.exists(_.startsWith("venue:sc:")))
    assert(of[WorkDetail](n, "workDetail").head.publicationDate.contains("2020-06-15"))
  }

  test("Crossref: ORCID, ISSN venue, subjects (fixture) and rejects") {
    val j =
      """{"DOI":"10.1000/XYZ","title":["T"],"issued":{"date-parts":[[2019,3]]},"ISSN":["0001-0782"],"container-title":["CACM"],"subject":["Graph theory"],"author":[{"given":"A","family":"B","ORCID":"http://orcid.org/0000-0002-1825-0097","affiliation":[]},{"name":"Some Consortium"}]}"""
    val n = oks(CrossrefNormalizer.normalize(j, ctx("crossref")))
    assert(of[WorkRecord](n, "work").head.venueId.contains("venue:issn:0001-0782"))
    assert(of[AuthorMention](n, "mention").map(_.rawName) == List("A B", "Some Consortium"))
    assert(of[AuthorMention](n, "mention").head.sourceOrcid.contains("0000-0002-1825-0097"))
    assert(of[Topic](n, "topic").head.label == "Graph theory")
    assert(
      reason(CrossrefNormalizer.normalize("""{"title":["T"]}""", ctx("crossref"))) == Left(
        RejectReason.MissingKey
      )
    )
    assert(
      reason(
        CrossrefNormalizer.normalize(
          """{"DOI":"10.1/x","title":["T"],"issued":{"date-parts":[[null]]}}""",
          ctx("crossref")
        )
      ) == Left(RejectReason.MissingRequiredField)
    )
  }

  test("ORCID synthetic sample record and a fixture with a work DOI") {
    val text = scala.io.Source
      .fromFile(
        TestEnv.repo("datasets/samples/orcid/orcid-SYNTHETIC-from-dblp-sample.xml"),
        "UTF-8"
      )
      .mkString
    val rec = "(?s)<record:record .*?</record:record>".r.findFirstIn(text).get
    val n   = oks(OrcidNormalizer.normalize(rec, ctx("orcid")))
    val r   = of[CanonicalResearcher](n, "researcher").head
    assert(r.orcid.contains("0000-0001-5240-5200") && r.displayName == "Feng Lin")
    val withWork =
      rec.replace(
        "</record:record>",
        "<ext:external-id-value>10.1145/ABC</ext:external-id-value></record:record>"
      )
    assert(
      of[ExactIdKey](oks(OrcidNormalizer.normalize(withWork, ctx("orcid"))), "exactIdKey")
        .map(_.value) == List("10.1145/abc")
    )
    assert(
      reason(
        OrcidNormalizer.normalize(
          "<record:record><common:path>0000-0000-0000-0000</common:path></record:record>",
          ctx("orcid")
        )
      ) == Left(RejectReason.InvalidValue)
    )
  }

class PairGenerationSpec extends AnyFunSuite:
  private def ids(n: Int): Vector[ResearcherId] =
    (0 until n).map(i => ResearcherId.fromIdentity(SourceType.Dblp, s"k$i", s"Author $i")).toVector

  test("pair counts for 1, 2, 3, 4 and 10 authors are 0, 1, 3, 6 and 45") {
    val counts =
      List(1, 2, 3, 4, 10).map(n => TeamBuilder.pairs(ids(n), (0 until n).toVector)._1.size)
    assert(counts == List(0, 1, 3, 6, 45))
  }

  test("two authors: exactly one canonical pair with both positions") {
    val i          = ids(2)
    val (ps, self) = TeamBuilder.pairs(i, Vector(0, 1))
    val (a, b)     = Ids.canonicalPair(i(0), i(1)).toOption.get
    assert(self == 0)
    assert(ps.map((x, y, _, _) => (x.value, y.value)) == List((a.value, b.value)))
    val (_, _, pa, pb) = ps.head
    assert(Set(pa, pb) == Set(0, 1))
    assert(if a.value == i(0).value then pa == 0 else pa == 1)
  }

  test(
    "three authors: exactly the pairs 0-1, 0-2 and 1-2, each canonical, with their own positions"
  ) {
    val i       = ids(3)
    val (ps, _) = TeamBuilder.pairs(i, Vector(0, 1, 2))
    val got     = ps.map { (a, b, pa, pb) =>
      assert(IdOrder.compare(a.value, b.value) < 0)
      assert(i(pa).value == a.value && i(pb).value == b.value)
      Set(pa, pb)
    }
    assert(got.toSet == Set(Set(0, 1), Set(0, 2), Set(1, 2)) && got.size == 3)
  }

  test("one author twice on a work: the self pair is skipped and counted") {
    val i          = Vector(ids(1)(0), ids(2)(1), ids(1)(0))
    val (ps, self) = TeamBuilder.pairs(i, Vector(0, 1, 2))
    assert(ps.size == 2 && self == 1)
  }

  private val prov   = Fx.prov
  private def work() =
    WorkRecord(
      1,
      WorkId.fromDblpKey("conf/x/W").toOption.get,
      SourceType.Dblp,
      "conf/x/W",
      "A title",
      2020,
      None,
      None,
      prov
    )
  private def mentions(n: Int) =
    (0 until n).toList.map(i =>
      AuthorMention(1, work().workId, i, SourceType.Dblp, s"Author $i", None, None, prov)
    )

  test(
    "TeamBuilder: team is the sorted distinct set, author-paper keeps position, pairs carry positions"
  ) {
    val r = TeamBuilder.build(work(), mentions(4), Fx.params)
    assert(r.team.get.researcherIds.size == 4)
    assert(
      r.team.get.researcherIds == r.team.get.researcherIds.sorted(using
        summon[Ordering[ResearcherId]]
      )
    )
    assert(r.authorPapers.map(_.position) == List(0, 1, 2, 3))
    assert(r.pairs.size == 6 && !r.oversize)
    assert(
      r.pairs.forall(_.provenance.parameters.values("idScope") == "provisional-source-identity")
    )
    assert(r.pairs.forall(p => p.mentionRefA == MentionRef.of(p.workId, p.positionA).toOption.get))
    import Validation.*
    assert(r.pairs.forall(_.validated.isRight) && r.team.get.validated.isRight)
  }

  test("TeamBuilder: 1 author gives a team and no pairs; oversize team gives no pairs") {
    assert(TeamBuilder.build(work(), mentions(1), Fx.params).pairs.isEmpty)
    val small = Fx.params.copy(settings = Fx.params.settings.copy(teamMaxSize = 5))
    val big   = TeamBuilder.build(work(), mentions(6), small)
    assert(
      big.oversize && big.pairs.isEmpty && big.team.exists(
        _.researcherIds.size == 6
      ) && big.size == 6
    )
    assert(!TeamBuilder.build(work(), mentions(5), small).oversize)
  }

  test("largest pair expansion at the default limit: 100 authors give 4950 pairs") {
    assert(TeamBuilder.build(work(), mentions(100), Fx.params).pairs.size == 4950)
  }

class KeysAndPartitionSpec extends AnyFunSuite:
  test("partitioner is Hashing.partition of the partition key, stable and in range") {
    val part = new StableIdPartitioner
    List("work\twork:dblp:conf/x/A1", "mention\tmref:work:dblp:conf/x/A1#3\u0001x", "block-key")
      .foreach { k =>
        assert(
          part.getPartition(new Text(k), new Text(""), 4) == Hashing.partition(
            PartitionKeys.of(k),
            4
          )
        )
      }
    assert(PartitionKeys.of("mention\tmref:work:dblp:conf/x/A1#3") == "work:dblp:conf/x/A1")
    val p1 = part.getPartition(new Text("work\twork:dblp:conf/x/A1"), new Text(""), 4)
    val p2 = part.getPartition(new Text("mention\tmref:work:dblp:conf/x/A1#7"), new Text(""), 4)
    val p3 = part.getPartition(
      new Text("link\twork:dblp:conf/x/A1\u0001work_topic\u0001t"),
      new Text(""),
      4
    )
    assert(p1 == p2 && p2 == p3)
    assert((1 to 200).map(i => Hashing.partition(s"k$i", 4)).toSet == Set(0, 1, 2, 3))
  }

  test("snapshot slug is path safe, readable and unique per version string") {
    val s = Slug.of("dblp.xml.gz Last-Modified Thu, 19 Nov 2026 22:14:08 GMT")
    assert(s.matches("[a-z0-9-]+") && s.startsWith("dblp-xml-gz-last-modified-thu-19-nov-"))
    assert(Slug.of("a") != Slug.of("A "))
    assert(Slug.of("???").startsWith("snapshot-"))
  }

  test("sentinel round trip") {
    val b = Sentinel.Bad("toolarge", "too big", 12L, "ab" * 32, "ex\u0001cerpt")
    assert(Sentinel.decode(Sentinel.encode(b)).contains(b))
    assert(Sentinel.decode("<article/>").isEmpty)
  }

  private def mc(name: String, orcid: Option[String], co: List[String], aff: List[String] = Nil) =
    val (sur, giv) = NameKeys.parse(name)
    MentionContext(
      s"mref:work:dblp:a/b/${name.take(1)}#0",
      "w",
      0,
      "dblp",
      name,
      orcid,
      sur,
      giv,
      co,
      List("deep", "learning"),
      2020,
      Some("venue:dblp:a-b"),
      aff,
      Fx.prov,
      Nil
    )

  test("name parsing, homonym suffix, diacritics and block keys (common names, many coauthors)") {
    assert(NameKeys.parse("Raffaele Perego 0001") == ("perego", List("raffaele")))
    assert(NameKeys.parse("Müller, José A.") == ("muller", List("jose", "a")))
    assert(NameKeys.parse("Cher") == ("cher", Nil))
    val (ks, trunc) = Blocking.keys(mc("Wei Wang", None, List("a", "b", "c"), List("peking")), 32)
    assert(
      ks.contains("n1:wang|w") && ks.contains("a1:wang|peking") && ks.contains(
        "n2:wang|a"
      ) && !trunc
    )
    val (capped, t2) =
      Blocking.keys(mc("Wei Wang", None, (1 to 100).map(i => f"s$i%03d").toList), 5)
    assert(capped.size == 5 && t2 && capped.contains("n1:wang|w"))
    assert(Blocking.keys(mc("Wei Wang", None, Nil).copy(surname = ""), 32) == (Nil, false))
  }

  test("features are deterministic, in range and valid") {
    val f = Features.compute(
      mc("Wei Wang", None, List("li", "zhang")),
      mc("Wei Wang", None, List("li", "chen"))
    )
    assert(
      f.surnameEqual && f.normalizedNameEqual && f.givenNameInitialsCompatible && f.nameSimilarity == 1.0
    )
    assert(f.sharedCoauthorSurnames == 1 && math.abs(f.coauthorJaccard - 1.0 / 3.0) < 1e-12)
    assert(
      f.orcidRelation == OrcidRelation.BothMissing && f.sameVenue && f.affiliationTokenJaccard.isEmpty && f.sameSource
    )
    assert(MatchFeatures.validator.errors(f).isEmpty)
    val g = Features.compute(
      mc("Wei Wang", Some("0000-0002-1825-0097"), Nil),
      mc("W. Wang", Some("0000-0001-5458-2286"), Nil)
    )
    assert(
      g.orcidRelation == OrcidRelation.BothDiffer && g.givenNameInitialsCompatible && !g.normalizedNameEqual
    )
    assert(g.nameSimilarity > 0.8 && g.nameSimilarity < 1.0)
    assert(Features.jaroWinkler("martha", "marhta") > 0.96)
  }

class XmlRecordReaderSpec extends AnyFunSuite:
  private def readSplits(file: File, splitBytes: Long, max: Int = 1 << 20): List[(Long, String)] =
    val dir  = TestEnv.freshDir("split")
    val conf = TestEnv.localConf(dir)
    conf.setLong("mapreduce.input.fileinputformat.split.maxsize", splitBytes)
    conf.setInt("scholarchain.maxRecordBytes", max)
    val job = Job.getInstance(conf)
    FileInputFormat.addInputPath(job, new Path(file.toURI.toString))
    val fmt    = new DblpXmlInputFormat
    val splits = fmt.getSplits(job).asScala.toList
    splits.flatMap { s =>
      val c  = new TaskAttemptContextImpl(job.getConfiguration, new TaskAttemptID())
      val rr = fmt.createRecordReader(s, c)
      rr.initialize(s, c)
      val out = scala.collection.mutable.ListBuffer.empty[(Long, String)]
      while rr.nextKeyValue() do
        val raw = rr.getCurrentValue.toString
        val txt = Sentinel.decode(raw).filter(_.kind == "rec").map(_.excerpt).getOrElse(raw)
        out += ((rr.getCurrentKey.get, txt))
      rr.close()
      out.toList
    }

  private val sampleFile =
    TestEnv.repo("datasets/samples/dblp/dblp-inproceedings-sigir-mobisys-2020-sample.xml")

  test("sample: one split gives 152 records, each parses") {
    val whole = readSplits(sampleFile, Long.MaxValue / 4)
    assert(whole.size == 152)
    assert(whole.forall((_, v) => DblpParser.parse(v).isRight))
  }

  test("XML input is not splittable: a file larger than the split size is ONE split") {
    val whole = readSplits(sampleFile, Long.MaxValue / 4)
    List(1000L, 777L, 13L).foreach { sz =>
      val dir  = TestEnv.freshDir("nosplit")
      val conf = TestEnv.localConf(dir)
      conf.setLong("mapreduce.input.fileinputformat.split.maxsize", sz)
      val job = Job.getInstance(conf)
      FileInputFormat.addInputPath(job, new Path(sampleFile.toURI.toString))
      assert(new DblpXmlInputFormat().getSplits(job).size == 1, s"split size $sz")
      assert(new OrcidXmlInputFormat().getSplits(job).size == 1)
      assert(readSplits(sampleFile, sz) == whole)
    }
    assert(whole.map(_._1).distinct.size == 152)
  }

  private def temp(text: String): File =
    val f = new File(TestEnv.freshDir("xml"), "t.xml")
    java.nio.file.Files.write(f.toPath, text.getBytes(UTF_8))
    f

  test(
    "unterminated record is reported, the next record is still read; oversize record is reported"
  ) {
    val xml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<dblp>\n" +
      "<article key=\"a/b/A1\"><title>one</title><year>2020</year>\n" +
      "<article key=\"a/b/A2\"><title>two</title><year>2020</year></article>\n" +
      "<www key=\"h/x\" />\n" +
      "<article key=\"a/b/A3\"><title>" + ("x" * 3000) + "</title><year>2020</year></article>\n" +
      "<article key=\"a/b/A4\"><title>four</title><year>2020</year></article>\n</dblp>"
    val recs = readSplits(temp(xml), Long.MaxValue / 4, max = 2000).map(_._2)
    assert(recs.size == 5)
    assert(Sentinel.decode(recs(0)).exists(_.kind == "malformed"))
    assert(DblpParser.parse(recs(1)).isRight && recs(1).contains("A2"))
    assert(recs(2).startsWith("<www") && DblpParser.parse(recs(2)).isRight)
    assert(Sentinel.decode(recs(3)).exists(b => b.kind == "toolarge" && b.sha.length == 64))
    assert(recs(4).contains("A4"))
  }

  test("ISO-8859-1 declared files are decoded with their encoding") {
    val f = new File(TestEnv.freshDir("latin"), "t.xml")
    java.nio.file.Files.write(
      f.toPath,
      ("<?xml version=\"1.0\" encoding=\"ISO-8859-1\"?>\n<dblp>\n<article key=\"a/b/A1\"><title>café</title><year>2020</year></article>\n</dblp>")
        .getBytes("ISO-8859-1")
    )
    val recs = readSplits(f, Long.MaxValue / 4).map(_._2)
    assert(recs.size == 1 && recs.head.contains("café"))
  }

  test("JSON reader: envelope elements, arrays, NDJSON fallback, over-long line") {
    def els(t: String) = JsonRecordReader.elements(t.getBytes(UTF_8), (_, _, _) => "BAD").toList
    assert(els("""{"meta":{},"results":[{"a":1},{"a":2}]}""") == List("""{"a":1}""", """{"a":2}"""))
    assert(els("""{"message":{"items":[{"a":1}]}}""") == List("""{"a":1}"""))
    assert(els("""[{"a":1},{"a":2},{"a":3}]""").size == 3)
    assert(els("{\"a\":1}\n{\"a\":2}\n\n{broken").size == 3)
    val big = JsonRecordReader
      .lines(
        new java.io.ByteArrayInputStream(
          ("{\"a\":1}\n" + "x" * 50 + "\n{\"a\":2}\n").getBytes(UTF_8)
        ),
        20,
        (_, _, _) => "BAD"
      )
      .toList
    assert(big.size == 3 && Sentinel.decode(big(1)).exists(_.kind == "toolarge"))
  }

class SlugDatasetsSpec extends AnyFunSuite:
  test("multi-dataset snapshot label lists the datasets and changes with any version") {
    val a = SlugDatasets.of(Map("dblp" -> "v1", "openalex" -> "v2"))
    assert(a.startsWith("dblp-openalex-") && a.matches("[a-z0-9-]+"))
    assert(a != SlugDatasets.of(Map("dblp" -> "v1", "openalex" -> "v3")))
    assert(SlugDatasets.of(Map("dblp" -> "V 1")) == Slug.of("V 1"))
  }
