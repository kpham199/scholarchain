package scholarchain.adversarial

import java.nio.charset.StandardCharsets.UTF_8
import org.scalatest.funsuite.AnyFunSuite
import scholarchain.core.*
import scholarchain.hadoop.*

/** Threat: hostile or broken DBLP XML (and ORCID XML) must never crash a job, expand entities,
  * reach the network or the file system, or lose a record silently. All cases run through ONE real
  * ingest job (LocalJobRunner) with `hadoop.input.maxRecordBytes` lowered to 20000, and assert
  * exact reject reasons, counters and record contents.
  */
class AdversarialXmlSpec extends AnyFunSuite:
  import Adv.*

  private val Limit = 20000

  /** Loopback listener: any connection made while a job runs would be counted. */
  private final class Tripwire extends AutoCloseable:
    private val ss  = new java.net.ServerSocket(0, 10, java.net.InetAddress.getLoopbackAddress)
    val connections = new java.util.concurrent.atomic.AtomicInteger(0)
    private val t   = new Thread(() =>
      try
        while true do
          ss.accept().close()
          connections.incrementAndGet()
      catch case _: java.io.IOException => ()
    )
    t.setDaemon(true)
    t.start()
    def port: Int     = ss.getLocalPort
    def close(): Unit = ss.close()

  private val CanaryText = "TOP-SECRET-CANARY-7731"
  private val canaryFile =
    val f = new java.io.File(freshDir("canary"), "secret.txt")
    java.nio.file.Files.write(f.toPath, CanaryText.getBytes(UTF_8))
    f

  private def art(key: String, inner: String): String =
    s"""<article key="$key" mdate="2020-01-01">$inner</article>\n"""
  private def ok(key: String, title: String = "T", authors: String = "<author>A One</author>") =
    art(key, s"$authors<title>$title</title><year>2020</year>")

  private def recordOfBytes(key: String, n: Int): String =
    val pre  = s"""<article key="$key"><title>"""
    val post = "</title><year>2020</year></article>"
    val pad  = n - pre.length - post.length
    require(pad >= 1)
    pre + "x" * pad + post

  private val atLimit  = recordOfBytes("b/at", Limit)
  private val overOne  = recordOfBytes("b/over", Limit + 1)
  private val bigRec   = recordOfBytes("b/big", 30000)
  private val multiRec =
    s"""<article key="b/multi"><title>${"é" * 15000}</title><year>2020</year></article>"""

  private val oaLongLine =
    s"""{"id":"https://openalex.org/W6","title":"${"y" * (Limit + 100)}","publication_year":2020}"""

  private def orcidRec(path: String, body: String) =
    s"""<record:record xmlns:record="http://www.orcid.org/ns/record" xmlns:common="http://www.orcid.org/ns/common" xmlns:person="http://www.orcid.org/ns/person" xmlns:personal-details="http://www.orcid.org/ns/personal-details"><common:orcid-identifier><common:path>$path</common:path></common:orcid-identifier><person:person><person:name>$body</person:name></person:person></record:record>
       |""".stripMargin

  /** The one ingest run (DBLP hostile file, ORCID entity file, JSON long line); computed once. */
  private lazy val hostile: (Ingested, Int) =
    val tw = new Tripwire
    try
      val laughs = (1 to 3)
        .map { i =>
          val prev = if i == 1 then "lol" else s"lol${i - 1}"
          s"""<!ENTITY lol$i "${s"&$prev;" * 10}">"""
        }
        .mkString("\n")
      val header =
        s"""<?xml version="1.0" encoding="UTF-8"?>
           |<!DOCTYPE dblp [
           |<!ENTITY lol "lol">
           |$laughs
           |<!ENTITY xxe SYSTEM "http://127.0.0.1:${tw.port}/xxe">
           |<!ENTITY fileent SYSTEM "${canaryFile.toURI}">
           |]>
           |<dblp>
           |""".stripMargin
      val deep   = "<i>" * 900 + "core" + "</i>" * 900
      val deeper = "<i>" * 2000 + "core" + "</i>" * 2000
      val xml    = header +
        art("x/laughs", "<title>&lol3;</title><year>2020</year>") +
        art("x/xxe", "<title>&xxe;</title><year>2020</year>") +
        art("x/fileent", "<title>&fileent;</title><year>2020</year>") +
        art(
          "x/inlinedoctype",
          s"""<!DOCTYPE t [<!ENTITY e SYSTEM "http://127.0.0.1:${tw.port}/inline">]><title>&e;</title><year>2020</year>"""
        ) +
        ok("x/control", "Control", "<author>Ann Aa</author>") +
        "<article key=\"x/unterminated\"><title>never closed</title>\n" +
        ok("x/after-unterminated", "After") +
        "<article key=\"x/outer\"><title>outer</title>\n" +
        "<article key=\"x/inner\"><title>inner</title><year>2020</year></article>\n</article>\n" +
        art(
          "x/dups",
          "<title>First</title><title>Second</title><year>2020</year><year>2021</year>" +
            "<author>Dup Au</author><author>Dup Au</author>"
        ) +
        art("x/inline", "<title>Deep <i>ital <sub>x</sub></i> end</title><year>2020</year>") +
        art("x/deep", s"<title>$deep</title><year>2020</year>") +
        art("x/deeper", s"<title>$deeper</title><year>2020</year>") +
        art(
          "x/misc",
          "<!-- a comment with <author>Fake Author</author> --><?pi target?>" +
            "<author>Real <![CDATA[<i>&amp;</i>]]></author>" +
            "<title>CD<![CDATA[ATA ]]>x</title><year>2020</year>"
        ) +
        art("x/bnd-comment", "<!-- </article> --><title>after comment</title><year>2020</year>") +
        "<article key=\"x/empty\"/>\n" +
        // size limit: exactly at the limit, one byte over, far over, and over in bytes but not chars
        atLimit + "\n" + overOne + "\n" + bigRec + "\n" + multiRec + "\n" +
        ok("b/after", "After the big ones") +
        // CDATA that looks like record structure (findings, see the pending tests)
        art(
          "x/cdata",
          "<title><![CDATA[</article><article key=\"evil/injected\"><title>Injected</title><year>2020</year></article>]]></title><year>2020</year>"
        ) +
        art("x/cdata-b", "<title><![CDATA[<b>bold</b>]]></title><year>2020</year>") +
        art("x/cdata-ent", "<title><![CDATA[a &eacute; b]]></title><year>2020</year>") +
        art("x/cdata-close", "<title><![CDATA[x]]><i>y</i></title><year>2020</year>") +
        art("x/pi", "<?pi </article> ?><title>pi</title><year>2020</year>") +
        art("x/cc", "<!-- <![CDATA[ --><title>cc</title><year>2020</year>") +
        ok("x/last-good", "Last") +
        "<article key=\"x/eof\"><title>file ends here</title>\n</dblp>\n"
      val orcidId = "000000015240520" + Orcid.checkChar("000000015240520")
      val iD      = orcidId.grouped(4).mkString("-")
      val orcid   =
        s"""<?xml version="1.0"?>
           |<!DOCTYPE wrapper [<!ENTITY xxe SYSTEM "http://127.0.0.1:${tw.port}/orcid"><!ENTITY fileent SYSTEM "${canaryFile.toURI}">]>
           |<wrapper>
           |""".stripMargin +
          orcidRec(iD, "<personal-details:given-names>&xxe;</personal-details:given-names>") +
          orcidRec(iD, "<personal-details:given-names>&fileent;</personal-details:given-names>") +
          "</wrapper>\n"
      val oa =
        """{"id":"https://openalex.org/W5","title":"t","publication_year":2020}""" + "\n" +
          oaLongLine + "\n" +
          """{"id":"https://openalex.org/W7","title":"t","publication_year":2020}""" + "\n"
      val out = ingest(
        "hostile",
        Map(
          "dblp" -> List(
            In("hostile.xml", xml),
            In(
              "open1.xml",
              "<dblp>\n<article key=\"x/open-comment\"><title>t</title><!-- never closed </article>\n</dblp>\n"
            ),
            In(
              "open2.xml",
              "<dblp>\n<article key=\"x/open-cdata\"><title><![CDATA[ never closed </article>\n</dblp>\n"
            )
          ),
          "orcid"    -> List(In("o.xml", orcid)),
          "openalex" -> List(In("b.jsonl", oa))
        ),
        settingsWith("hadoop.input.maxRecordBytes" -> Limit)
      )
      Thread.sleep(100) // lets a queued connection (if any) reach the accept loop; not asserted on
      (out, tw.connections.get())
    finally tw.close()

  private def rejectFor(ing: Ingested, key: String): RejectRecord =
    val hits = ing.rejects.filter(_.rawExcerpt.contains(s"\"$key\""))
    assert(hits.size == 1, s"expected exactly one reject for $key, got ${hits.map(_.reason)}")
    hits.head

  private def workOf(ing: Ingested, key: String): WorkRecord =
    ing.works.find(_.sourceRecordId == key).getOrElse(fail(s"no work for $key"))

  test("billion-laughs style entities are never expanded: record rejected as malformed_input") {
    val r = rejectFor(hostile._1, "x/laughs")
    assert(r.reason == RejectReason.MalformedInput)
    assert(r.detail.startsWith("xml:"))
    assert(r.rawExcerpt.contains("&lol3;") && !r.rawExcerpt.contains("lollollol"))
    assert(!hostile._1.works.exists(_.sourceRecordId == "x/laughs"))
  }

  test(
    "external entities (SYSTEM url, file url, in-record DOCTYPE) are rejected, nothing fetched"
  ) {
    val ing = hostile._1
    List("x/xxe", "x/fileent", "x/inlinedoctype").foreach { k =>
      val r = rejectFor(ing, k)
      assert(r.reason == RejectReason.MalformedInput, k)
      assert(r.detail.startsWith("xml:"), k)
    }
    assert(hostile._2 == 0, "a connection reached the loopback listener")
    assert(!ing.allLines.exists(_.contains(CanaryText)), "file content leaked into an output")
    assert(!DblpEntities.table.contains("xxe") && !DblpEntities.table.contains("fileent"))
  }

  test("ORCID XML with external entities declared in a DOCTYPE: nothing fetched, nothing leaked") {
    val ing = hostile._1
    val orc = ing.rejects.filter(_.provenance.datasetId == "orcid")
    assert(ing.counters.getOrElse("dataset.orcid/input", 0L) == 2)
    assert(
      ing.counters.getOrElse("dataset.orcid/input", 0L) ==
        ing.counters.getOrElse("dataset.orcid/accepted", 0L) + orc.size
    )
    orc.foreach(r => assert(r.reason == RejectReason.MalformedInput, r.toString))
    assert(
      ing.recs[CanonicalResearcher]("researcher").forall(r => !r.displayName.contains(CanaryText))
    )
    assert(hostile._2 == 0)
  }

  test("an unterminated record is rejected and the next record is still read") {
    val r = rejectFor(hostile._1, "x/unterminated")
    assert(r.reason == RejectReason.MalformedInput)
    assert(r.detail == "unterminated record, next record starts first")
    assert(workOf(hostile._1, "x/after-unterminated").title == "After")
  }

  test("a record that is still open at end of file is rejected, not dropped") {
    val r = rejectFor(hostile._1, "x/eof")
    assert(r.reason == RejectReason.MalformedInput)
    assert(r.detail == "unterminated record at end of file")
    assert(workOf(hostile._1, "x/last-good").title == "Last")
  }

  test("a record nested in a record: outer rejected as unterminated, inner kept") {
    val ing = hostile._1
    assert(rejectFor(ing, "x/outer").reason == RejectReason.MalformedInput)
    assert(workOf(ing, "x/inner").title == "inner")
  }

  test(
    "duplicated tags: first non-empty title and year win; repeated authors keep every position"
  ) {
    val w = workOf(hostile._1, "x/dups")
    assert(w.title == "First" && w.year == 2020)
    val ms = hostile._1.mentions.filter(_.workId == w.workId).sortBy(_.position)
    assert(ms.map(m => (m.position, m.rawName)) == List((0, "Dup Au"), (1, "Dup Au")))
  }

  test("inline markup inside a title is flattened to its text") {
    assert(workOf(hostile._1, "x/inline").title == "Deep ital x end")
  }

  test("deep nesting: 900 levels parse; 2000 levels hit the parser depth limit and are rejected") {
    assert(workOf(hostile._1, "x/deep").title == "core")
    val r = rejectFor(hostile._1, "x/deeper")
    assert(r.reason == RejectReason.MalformedInput)
    assert(r.detail.contains("Maximum Element Depth limit"))
    assert(!hostile._1.works.exists(_.sourceRecordId == "x/deeper"))
  }

  test("comments and processing instructions are ignored, CDATA is text, no fake author appears") {
    val w = workOf(hostile._1, "x/misc")
    assert(w.title == "CDATA x")
    val ms = hostile._1.mentions.filter(_.workId == w.workId)
    assert(ms.map(_.rawName) == List("Real <i>&amp;</i>"))
  }

  test("a closing tag inside a comment is ignored: record accepted, comment text dropped") {
    val ing = hostile._1
    val w   = workOf(ing, "x/bnd-comment")
    assert(w.title == "after comment" && w.year == 2020)
    assert(!ing.rejects.exists(_.rawExcerpt.contains("x/bnd-comment")))
    assert(
      !ing.lines("work").exists(l => l.contains("x/bnd-comment") && l.contains("</article>")),
      "comment text must not reach the work record"
    )
  }

  test("a self-closing record has no title: missing_required_field") {
    val r = rejectFor(hostile._1, "x/empty")
    assert(r.reason == RejectReason.MissingRequiredField && r.detail == "title")
  }

  test("record size limit: exactly maxRecordBytes is kept, one byte more is record_too_large") {
    val ing = hostile._1
    assert(atLimit.getBytes(UTF_8).length == Limit && overOne.getBytes(UTF_8).length == Limit + 1)
    assert(multiRec.length < Limit && multiRec.getBytes(UTF_8).length > Limit)
    assert(workOf(ing, "b/at").title.length > 19000)
    assert(workOf(ing, "b/after").title == "After the big ones")
    val big = ing.rejects.filter(_.reason == RejectReason.RecordTooLarge)
    assert(big.size == 4, big.map(_.sourceLocator).toString)
    def one(k: String) = big.find(_.rawExcerpt.contains(k)).getOrElse(fail(k))
    assert(one("b/over").detail == s"record is ${Limit + 1} bytes, limit $Limit")
    assert(one("b/big").detail == s"record is 30000 bytes, limit $Limit")
    assert(one("b/big").rawSha256 == Hashing.sha256Hex(bigRec.getBytes(UTF_8)))
    assert(one("b/over").rawSha256 == Hashing.sha256Hex(overOne.getBytes(UTF_8)))
    assert(
      one("b/multi").detail == s"record is ${multiRec.getBytes(UTF_8).length} bytes, limit $Limit"
    )
    assert(big.forall(_.rawExcerpt.length <= settings.rejectMaxExcerptChars))
    // the same limit applies to one JSON line
    val line = big.find(_.provenance.datasetId == "openalex").getOrElse(fail("no json reject"))
    assert(line.detail == s"line is ${oaLongLine.getBytes(UTF_8).length} bytes, limit $Limit")
    assert(
      ing.works.map(_.sourceRecordId).contains("W5") && ing.works
        .map(_.sourceRecordId)
        .contains("W7")
    )
    assert(!ing.works.exists(_.sourceRecordId == "W6"))
  }

  test("counters add up and every reject has a valid hash, excerpt and provenance") {
    val ing = hostile._1
    assert(ing.count("input") == ing.count("accepted") + ing.count("rejected"))
    assert(ing.count("rejected") == ing.rejects.size)
    ing.rejects.foreach { r =>
      assert(r.rawSha256.matches("[0-9a-f]{64}"))
      assert(r.rawExcerpt.length <= settings.rejectMaxExcerptChars)
      assert(r.provenance.codeVersion == CodeVersion)
    }
    // exact accepted set: nothing hostile became a work
    val keys     = ing.works.filter(_.source == SourceType.Dblp).map(_.sourceRecordId)
    val expected = List(
      "b/after",
      "b/at",
      "x/after-unterminated",
      "x/bnd-comment",
      "x/cc",
      "x/cdata",
      "x/cdata-b",
      "x/cdata-close",
      "x/cdata-ent",
      "x/control",
      "x/deep",
      "x/dups",
      "x/inline",
      "x/inner",
      "x/last-good",
      "x/misc",
      "x/pi"
    )
    assert(keys.sorted == expected)
    // independently counted from the construction of the files: 29 records in hostile.xml (12 of
    // them rejected: laughs, xxe, fileent, inlinedoctype, unterminated, outer, deeper, empty, over,
    // big, multi, eof) plus the 2 open files (both rejected); 3 JSON lines (W6 too large); 2 ORCID.
    def c(n: String) = ing.counters.getOrElse(n, 0L)
    assert(c("dataset.dblp/input") == 31 && c("dataset.dblp/accepted") == 17)
    assert(c("dataset.dblp/rejected") == 14)
    assert(c("dataset.openalex/input") == 3 && c("dataset.openalex/rejected") == 1)
    assert(c("dataset.orcid/input") == 2)
    assert(ing.count("input") == 36)
    assert(ing.count("rejected") == 14 + 1 + c("dataset.orcid/rejected"))
  }

  // ------------------------------------------------------------------ repaired findings

  test(
    "a CDATA section holding a record boundary injects no record; the title is the literal text"
  ) {
    val ing = hostile._1
    assert(!ing.works.exists(_.sourceRecordId == "evil/injected"))
    assert(
      workOf(ing, "x/cdata").title ==
        """</article><article key="evil/injected"><title>Injected</title><year>2020</year></article>"""
    )
  }

  test("markup-looking text inside CDATA does not start a new record") {
    assert(workOf(hostile._1, "x/cdata-b").title == "<b>bold</b>")
    assert(!hostile._1.rejects.exists(_.rawExcerpt.contains("x/cdata-b")))
  }

  test("entity-looking text inside CDATA stays literal") {
    assert(workOf(hostile._1, "x/cdata-ent").title == "a &eacute; b")
  }

  test("a CDATA end marker immediately followed by markup: text and markup both kept") {
    assert(workOf(hostile._1, "x/cdata-close").title == "xy")
  }

  test("a processing instruction containing a closing tag does not end the record") {
    assert(workOf(hostile._1, "x/pi").title == "pi")
  }

  test("a comment containing a CDATA opener does not start a CDATA section") {
    assert(workOf(hostile._1, "x/cc").title == "cc")
    assert(workOf(hostile._1, "x/last-good").title == "Last")
  }

  test("a comment or CDATA section left open at end of file is a loud unterminated reject") {
    val ing = hostile._1
    List("x/open-comment", "x/open-cdata").foreach { k =>
      val r = rejectFor(ing, k)
      assert(r.reason == RejectReason.MalformedInput, k)
      assert(r.detail == "unterminated record at end of file", k)
      assert(!ing.works.exists(_.sourceRecordId == k), k)
    }
  }

  test("the comment-bounded record parses the same way every time (pure, no state)") {
    val xml =
      art("x/bnd-comment", "<!-- </article> --><title>after comment</title><year>2020</year>")
    val a = DblpNormalizer.normalize(xml, NormCtx(params(), "dblp", "f"))
    val b = DblpNormalizer.normalize(xml, NormCtx(params(), "dblp", "f"))
    assert(a.isRight && a == b)
  }

  // A `<![CDATA[` inside an attribute value is not well-formed XML, but the reader must still lose at
  // most that one record.
  test("an invalid `<![CDATA[` inside an attribute value rejects only its own record") {
    val xml =
      "<dblp>\n<article key=\"x/attr\" note=\"<![CDATA[\"><title>t</title><year>2020</year></article>\n" +
        ok("x/attr-after", "After attr") + "</dblp>\n"
    val ing = ingest("attr", Map("dblp" -> List(In("a.xml", xml))))
    // still true after the depth-based reader: loud, never silent, one unterminated reject
    assert(ing.rejects.map(_.detail) == List("unterminated record at end of file"))
    // FINDING hadoop-engineer: the following valid record is lost with it (one reject, input = 1).
    // Expected: only x/attr is rejected and x/attr-after is read.
    pendingUntilFixed {
      assert(ing.works.map(_.sourceRecordId) == List("x/attr-after"))
      assert(ing.count("input") == 2)
    }
  }

  // Known limit documented by hadoop-engineer: a split that starts in the middle of an uncompressed
  // file cannot know whether it begins inside a CDATA section or comment of the previous split's
  // record. Whole-file reads are exact; small splits are not.
  private lazy val splitFile: String =
    "<dblp>\n" +
      art(
        "x/split",
        "<title><![CDATA[" + "p" * 300 +
          """<article key="evil/split"><title>Fabricated</title><year>2020</year></article>""" +
          "]]></title><year>2020</year>"
      ) + ok("x/split-after", "After") + "</dblp>\n"

  test("whole-file read of a CDATA that contains a record is exact") {
    val ing = ingest("nosplit", Map("dblp" -> List(In("s.xml", splitFile))))
    assert(ing.works.map(_.sourceRecordId).sorted == List("x/split", "x/split-after"))
  }

  test("XML files are not split: tiny split sizes read the same records as no limit") {
    val base = ingest("nosplit2", Map("dblp" -> List(In("s.xml", splitFile))))
    val want = List("x/split", "x/split-after")
    assert(base.works.map(_.sourceRecordId).sorted == want)
    List(1L, 50L, 128L, 301L).foreach { size =>
      val ing = ingest(
        s"split$size",
        Map("dblp" -> List(In("s.xml", splitFile))),
        confTweak = _.setLong("mapreduce.input.fileinputformat.split.maxsize", size)
      )
      assert(ing.works.map(_.sourceRecordId).sorted == want, s"split size $size")
      assert(!ing.works.exists(_.sourceRecordId == "evil/split"), s"split size $size")
      assert(ing.count("input") == 2 && ing.count("accepted") == 2, s"split size $size")
      assert(ing.count("rejected") == 0 && ing.count("duplicate") == 0, s"split size $size")
      assert(ing.rejects.isEmpty, s"split size $size")
      // identical sorted logical output, kind by kind (provenance holds only the file name)
      assert(ing.kinds.sorted == base.kinds.sorted, s"split size $size")
      def norm(ls: List[String]) = ls.map(_.replaceAll("\"outputLocation\":\"[^\"]*\"", "")).sorted
      ing.kinds.foreach(k => assert(norm(ing.lines(k)) == norm(base.lines(k)), s"$k at $size"))
    }
  }
