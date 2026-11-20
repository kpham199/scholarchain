package scholarchain.hadoop

import java.nio.charset.StandardCharsets.{ISO_8859_1, UTF_8}
import java.util.Locale
import org.scalatest.funsuite.AnyFunSuite
import scholarchain.core.*

/** Regression tests for the Phase 4 repair 01 (eight defects found by the adversarial suite). */
class RepairMarkupSpec extends AnyFunSuite:
  import IngestHarness.*

  private val head = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<dblp>\n"
  private def art(key: String, body: String) =
    s"<article key=\"$key\" mdate=\"2020-01-01\">$body</article>\n"

  private lazy val out =
    val xml = head +
      art(
        "x/cdata",
        "<title><![CDATA[</article><article key=\"evil/injected\"><title>Injected</title><year>2020</year></article>]]></title><year>2020</year>"
      ) +
      art("x/cdata-b", "<title><![CDATA[<b>bold</b>]]></title><year>2020</year>") +
      art("x/cdata-ent", "<title><![CDATA[a &eacute; b]]> &eacute;</title><year>2020</year>") +
      art(
        "x/comment",
        "<!-- </article><article key=\"evil/comment\"> --><title>after comment</title><year>2020</year><author>Real Au</author>"
      ) +
      art("x/pi", "<?target </article> ?><title>after pi</title><year>2020</year>") +
      "<!-- <article key=\"evil/toplevel\"><title>t</title><year>2020</year></article> -->\n" +
      art("x/last", "<title>last</title><year>2020</year>") +
      "<article key=\"x/open\"><title><![CDATA[never closed\n</dblp>\n"
    ingest("markup", Map("dblp" -> List("m.xml" -> xml)))

  private def works = TestEnv.read[WorkRecord](linesIn(out, "work"))

  test("1: a CDATA section holding a record boundary does not inject a record") {
    assert(!works.exists(_.sourceRecordId.startsWith("evil/")))
    assert(
      works
        .find(_.sourceRecordId == "x/cdata")
        .map(_.title)
        .contains(
          "</article><article key=\"evil/injected\"><title>Injected</title><year>2020</year></article>"
        )
    )
  }

  test("2: element-looking text in CDATA, comments and processing instructions starts no record") {
    assert(works.find(_.sourceRecordId == "x/cdata-b").map(_.title).contains("<b>bold</b>"))
    assert(works.find(_.sourceRecordId == "x/comment").map(_.title).contains("after comment"))
    assert(works.find(_.sourceRecordId == "x/pi").map(_.title).contains("after pi"))
    assert(
      works.map(_.sourceRecordId).sorted == List(
        "x/cdata",
        "x/cdata-b",
        "x/cdata-ent",
        "x/comment",
        "x/last",
        "x/pi"
      )
    )
    // a CDATA section left open at the end of the file is a loud reject, not a record
    val rej = TestEnv.read[RejectRecord](linesIn(out, "rejects"))
    assert(
      rej.map(_.reason) == List(RejectReason.MalformedInput) && rej.head.detail.contains(
        "unterminated"
      )
    )
  }

  test("3: named entities inside CDATA stay literal, outside they are resolved") {
    assert(works.find(_.sourceRecordId == "x/cdata-ent").map(_.title).contains("a &eacute; b é"))
    assert(
      DblpEntities.resolve(
        "<t><![CDATA[&eacute;]]>&eacute;<![CDATA[&uuml;]]></t>"
      ) == "<t><![CDATA[&eacute;]]>&#233;<![CDATA[&uuml;]]></t>"
    )
  }

class RepairEncodingSpec extends AnyFunSuite:
  import IngestHarness.*

  test("4: invalid UTF-8 bytes in a DBLP record are a malformed_input reject, not U+FFFD") {
    val good =
      "<article key=\"e/good\"><author>Ann Aa</author><title>t</title><year>2020</year></article>\n"
    val bad =
      "<article key=\"e/bad\"><author>Bad".getBytes(UTF_8) ++ Array(0xff.toByte, 0xfe.toByte) ++
        "Name</author><title>t</title><year>2020</year></article>\n".getBytes(UTF_8)
    val bytes = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<dblp>\n".getBytes(
      UTF_8
    ) ++ bad ++ good.getBytes(UTF_8) ++ "</dblp>".getBytes(UTF_8)
    val out = ingest("badutf", Map.empty, Map("dblp" -> List("b.xml" -> bytes)))
    assert(TestEnv.read[WorkRecord](linesIn(out, "work")).map(_.sourceRecordId) == List("e/good"))
    val rej = TestEnv.read[RejectRecord](linesIn(out, "rejects"))
    assert(rej.size == 1 && rej.head.reason == RejectReason.MalformedInput)
    assert(rej.head.detail.contains("invalid UTF-8") && rej.head.rawSha256.matches("[0-9a-f]{64}"))
    assert(!linesIn(out, "mention").exists(_.contains('�')))
  }

  test("4: the declared ISO-8859-1 path decodes every byte (no U+FFFD, no reject)") {
    val b =
      "<?xml version=\"1.0\" encoding=\"ISO-8859-1\"?>\n<dblp>\n<article key=\"e/l\"><author>Jos"
        .getBytes(ISO_8859_1) ++ Array(0xe9.toByte) ++
        "</author><title>t</title><year>2020</year></article>\n</dblp>".getBytes(ISO_8859_1)
    val out = ingest("latin", Map.empty, Map("dblp" -> List("l.xml" -> b)))
    assert(TestEnv.read[AuthorMention](linesIn(out, "mention")).map(_.rawName) == List("José"))
  }

  test("4/5: Strict.decode reports bad bytes; BOM is dropped only when it is a UTF-8 BOM") {
    assert(Strict.decode(Array(0xc3.toByte), UTF_8).isLeft)
    assert(Strict.decode("é".getBytes(UTF_8), UTF_8) == Right("é"))
    assert(
      Strict.stripBom(Array(0xef.toByte, 0xbb.toByte, 0xbf.toByte, 'x'.toByte)).toList == List(
        'x'.toByte
      )
    )
    assert(Strict.stripBom("xé".getBytes(UTF_8)).toList == "xé".getBytes(UTF_8).toList)
  }

  private val bom = Array(0xef.toByte, 0xbb.toByte, 0xbf.toByte)

  test("5: a UTF-8 BOM at the start of a JSON file (envelope and NDJSON) is skipped") {
    val w1  = "{\"id\":\"https://openalex.org/W900\",\"title\":\"t\",\"publication_year\":2020}"
    val w2  = "{\"id\":\"https://openalex.org/W901\",\"title\":\"t\",\"publication_year\":2020}"
    val env = bom ++ ("{\"results\":[" + w1 + "]}").getBytes(UTF_8)
    val nd  = bom ++ (w2 + "\n").getBytes(UTF_8)
    val out = ingest("bom", Map.empty, Map("openalex" -> List("e.json" -> env, "n.jsonl" -> nd)))
    assert(
      TestEnv.read[WorkRecord](linesIn(out, "work")).map(_.sourceRecordId).sorted == List(
        "W900",
        "W901"
      )
    )
    assert(linesIn(out, "rejects").isEmpty)
  }

  test("5: invalid UTF-8 in JSON is a malformed_input reject (envelope file and one NDJSON line)") {
    val ok  = "{\"id\":\"https://openalex.org/W5\",\"title\":\"t\",\"publication_year\":2020}"
    val bad = ("{\"id\":\"https://openalex.org/W6\",\"title\":\"x".getBytes(UTF_8) ++ Array(
      0xff.toByte
    ) ++ "\",\"publication_year\":2020}".getBytes(UTF_8))
    val nd  = (ok + "\n").getBytes(UTF_8) ++ bad ++ "\n".getBytes(UTF_8)
    val out =
      ingest("badjson", Map.empty, Map("openalex" -> List("n.jsonl" -> nd, "e.json" -> bad)))
    assert(TestEnv.read[WorkRecord](linesIn(out, "work")).map(_.sourceRecordId) == List("W5"))
    val rej = TestEnv.read[RejectRecord](linesIn(out, "rejects"))
    assert(
      rej.size == 2 && rej.forall(r =>
        r.reason == RejectReason.MalformedInput && r.detail.contains("invalid UTF-8")
      )
    )
  }

class RepairLocaleAndDoiSpec extends AnyFunSuite:
  import Fx.*

  private def withLocale[A](l: Locale)(f: => A): A =
    val old = Locale.getDefault
    Locale.setDefault(l)
    try f
    finally Locale.setDefault(old)

  test("6: dates and every normalized value are independent of the default locale") {
    val thai = Locale.forLanguageTag("th-TH-u-nu-thai")
    val tr   = Locale.forLanguageTag("tr-TR")
    val cr   = """{"DOI":"10.1000/dates","title":["T"],"issued":{"date-parts":[[2020,3,7]]}}"""
    def date = of[WorkDetail](
      oks(CrossrefNormalizer.normalize(cr, ctx("crossref"))),
      "workDetail"
    ).head.publicationDate
    assume(
      withLocale(thai)(String.format("%02d", Int.box(7))) != "07",
      "this JDK has no Thai digits"
    )
    assert(withLocale(thai)(date).contains("2020-03-07"))
    assert(withLocale(tr)(date).contains("2020-03-07"))
    assert(date.contains("2020-03-07"))
  }

  test("7: every DOI URL form in a DBLP ee link yields the DOI (reuses core normalizeDoi)") {
    def doiOf(ee: String): Option[String] =
      val xml =
        s"""<inproceedings key="d/Ee"><author>Ann Aa</author><title>t</title><year>2020</year><ee>$ee</ee></inproceedings>"""
      of[WorkRecord](oks(DblpNormalizer.normalize(xml, ctx("dblp"))), "work").head.doi
    List(
      "https://doi.org/10.1000/X",
      "http://doi.org/10.1000/X",
      "https://dx.doi.org/10.1000/X",
      "http://dx.doi.org/10.1000/X",
      "doi:10.1000/X"
    ).foreach(e => assert(doiOf(e).contains("10.1000/x"), e))
    assert(doiOf("https://example.org/paper").isEmpty)
    val keys = of[ExactIdKey](
      oks(
        DblpNormalizer.normalize(
          """<inproceedings key="d/Ee"><author>Ann Aa</author><title>t</title><year>2020</year><ee>http://dx.doi.org/10.1000/X</ee></inproceedings>""",
          ctx("dblp")
        )
      ),
      "exactIdKey"
    )
    assert(keys.exists(k => k.scheme == IdScheme.Doi && k.value == "10.1000/x"))
  }

class RepairConflictSpec extends AnyFunSuite:
  import IngestHarness.*

  private def e(copy: String, kind: String, id: String, json: String) =
    CopyEntry(copy, kind, id, json)
  private def j(title: String, ds: String = "dblp") =
    s"""{"title":"$title","provenance":{"schemaVersion":1,"datasetId":"$ds","datasetVersion":"v","codeVersion":"abc1234","parameters":{},"outputLocation":"x"}}"""

  private val a = List(
    e("A", "work", "w", j("A-title")),
    e("A", "mention", "m0", j("A One")),
    e("A", "mention", "m1", j("C Three"))
  )
  private val b = List(
    e("B", "work", "w", j("B-title")),
    e("B", "mention", "m0", j("A One")),
    e("B", "mention", "m1", j("B Two"))
  )

  test("8: the winning copy survives whole, whatever the order; shared records are duplicates") {
    val r1 = WorkGroups.resolve(a ++ b)
    val r2 = WorkGroups.resolve((b ++ a).reverse)
    assert(r1 == r2)
    assert(r1.kept.map(_.json) == List(j("A One"), j("C Three"), j("A-title")))
    assert(r1.duplicates == 1)
    assert(r1.conflicts.map(_.json).toSet == Set(j("B-title"), j("B Two")))
  }

  test("8: a loser with an extra record has it rejected, a loser with fewer records adds nothing") {
    val extra = List(
      e("C", "work", "w", j("Z-title")),
      e("C", "mention", "m0", j("A One")),
      e("C", "mention", "m2", j("Extra"))
    )
    val r = WorkGroups.resolve(a ++ extra)
    assert(r.kept.map(_.id).sorted == List("m0", "m1", "w"))
    assert(r.conflicts.map(_.id).sorted == List("m2", "w"))
  }

  test("8: different datasets never compete, identical copies are only duplicates") {
    val oa = List(e("O", "work", "w", j("OA-title", "openalex")))
    val r  = WorkGroups.resolve(a ++ oa ++ a.map(x => x.copy(copy = "A2")))
    assert(r.kept.size == 4 && r.conflicts.isEmpty && r.duplicates == 3)
  }

  private def dblp(title: String, authors: String) =
    s"""<?xml version="1.0" encoding="UTF-8"?>
<dblp>
<inproceedings key="d/Conf" mdate="2020-01-01">$authors<title>$title</title><year>2020</year><booktitle>V</booktitle></inproceedings>
</dblp>"""

  test("8: through the real job, a conflicting key is ONE source copy, in either file order") {
    val fa = dblp("A-title", "<author>A One</author><author>C Three</author>")
    val fz = dblp("B-title", "<author>A One</author><author>B Two</author>")
    List(List("a.xml" -> fa, "z.xml" -> fz), List("a.xml" -> fz, "z.xml" -> fa)).foreach { files =>
      val out = ingest("conf", Map("dblp" -> files))
      val w   = TestEnv.read[WorkRecord](linesIn(out, "work"))
      val ms  = TestEnv.read[AuthorMention](linesIn(out, "mention"))
      assert(w.map(_.title) == List("A-title"))
      assert(ms.map(_.rawName) == List("A One", "C Three"))
      assert(
        ms.map(_.provenance.parameters.values("inputFile")).toSet == w
          .map(_.provenance.parameters.values("inputFile"))
          .toSet
      )
      val rej = TestEnv.read[RejectRecord](linesIn(out, "rejects"))
      assert(rej.forall(_.reason == RejectReason.DuplicateConflict) && rej.size == 2)
      assert(counters("scholarchain/conflict") == 2)
    }
  }
