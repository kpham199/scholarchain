package scholarchain.adversarial.p11adv

import java.io.File
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import org.scalatest.funsuite.AnyFunSuite
import scholarchain.adversarial.{Adv, In}
import scholarchain.core.*
import scholarchain.hadoop.*

/** Phase 11 (test-engineer), categories 1 and 3.
  *
  * Threats:
  *   - XXE and entity expansion reaching the record parsers DIRECTLY. The existing
  *     AdversarialXmlSpec goes through the record reader, which strips the file-level DOCTYPE, so
  *     it would still pass if `SUPPORT_DTD=false` / `IS_SUPPORTING_EXTERNAL_ENTITIES=false` were
  *     removed from `DblpParser` or `OrcidNormalizer`. These tests hand an in-record DOCTYPE to
  *     `DblpParser.parse` and `OrcidNormalizer.normalize` themselves.
  *   - A `/>` inside a quoted attribute value of a DBLP record start tag.
  *   - DOI URL forms that differ only by percent-encoding must join with the plain form.
  *
  * Local files only (a canary file under tests/target/adversarial); no network.
  */
class AdversarialP11XmlDoiSpec extends AnyFunSuite:
  private val Canary = "P11-XXE-CANARY-7f3a9c"
  private val Inner  = "P11-INTERNAL-ENTITY-EXPANDED"

  private lazy val canaryFile: File =
    val f = new File(Adv.freshDir("p11xxe"), "canary.txt")
    Files.write(f.toPath, Canary.getBytes(UTF_8))
    f

  private def canaryUri: String = canaryFile.toURI.toString

  private def dblpXxe: String =
    s"""<!DOCTYPE article [<!ENTITY x SYSTEM "$canaryUri">]><article key="k/xxe" mdate="2020-01-01"><author>A B</author><title>&x;</title><year>2020</year></article>"""

  private def dblpInternal: String =
    s"""<!DOCTYPE article [<!ENTITY y "$Inner">]><article key="k/int" mdate="2020-01-01"><author>A B</author><title>&y;</title><year>2020</year></article>"""

  private val laughs: String =
    """<!DOCTYPE article [<!ENTITY l0 "lol"><!ENTITY l1 "&l0;&l0;&l0;&l0;&l0;&l0;&l0;&l0;&l0;&l0;">""" +
      """<!ENTITY l2 "&l1;&l1;&l1;&l1;&l1;&l1;&l1;&l1;&l1;&l1;"><!ENTITY l3 "&l2;&l2;&l2;&l2;&l2;&l2;&l2;&l2;&l2;&l2;">""" +
      """<!ENTITY l4 "&l3;&l3;&l3;&l3;&l3;&l3;&l3;&l3;&l3;&l3;"><!ENTITY l5 "&l4;&l4;&l4;&l4;&l4;&l4;&l4;&l4;&l4;&l4;">""" +
      """<!ENTITY l6 "&l5;&l5;&l5;&l5;&l5;&l5;&l5;&l5;&l5;&l5;"><!ENTITY l7 "&l6;&l6;&l6;&l6;&l6;&l6;&l6;&l6;&l6;&l6;">""" +
      """<!ENTITY l8 "&l7;&l7;&l7;&l7;&l7;&l7;&l7;&l7;&l7;&l7;"><!ENTITY l9 "&l8;&l8;&l8;&l8;&l8;&l8;&l8;&l8;&l8;&l8;">]>""" +
      """<article key="k/laughs" mdate="2020-01-01"><author>A B</author><title>&l9;</title><year>2020</year></article>"""

  private def titleOf(r: Either[String, DblpRecord]): Option[String] =
    r.toOption.flatMap(_.first("title"))

  test(
    "DblpParser.parse directly: an in-record external entity is refused and the canary never appears"
  ) {
    assert(canaryFile.exists())
    val r = DblpParser.parse(dblpXxe)
    assert(r.isLeft, s"an in-record DOCTYPE with an external entity was accepted: $r")
    assert(!r.toString.contains(Canary), r.toString)
  }

  test("DblpParser.parse directly: an internal entity declared in a DOCTYPE is never expanded") {
    // With DTD support on, &y; would expand to the marker; with it off the record is refused.
    val r = DblpParser.parse(dblpInternal)
    assert(r.isLeft, s"accepted: $r")
    assert(!r.toString.contains(Inner))
  }

  test("DblpParser.parse directly: billion laughs is refused quickly and nothing is expanded") {
    val t0 = System.nanoTime()
    val r  = DblpParser.parse(laughs)
    // duration check only bounds runaway expansion; it is never the oracle for correctness
    assert((System.nanoTime() - t0) / 1000000L < 20000L)
    assert(r.isLeft, s"accepted: ${titleOf(r).map(_.take(40))}")
    assert(!r.toString.contains("lollollol"))
  }

  private val orcidCtx = NormCtx(Adv.params(), "orcid", "in-orcid.xml")

  private def orcidRec(doctype: String, credit: String): String =
    s"""$doctype<record><orcid-identifier><path>0000-0002-1825-0097</path></orcid-identifier><person><name><credit-name>$credit</credit-name></name></person></record>"""

  test("positive control: a plain ORCID record normalizes and carries its credit name") {
    val r = OrcidNormalizer.normalize(orcidRec("", "Plain Name"), orcidCtx)
    assert(r.isRight, r.toString)
    assert(r.toOption.get.emits.exists(_.json.contains("Plain Name")))
  }

  test("OrcidNormalizer directly: an external entity is refused and the canary never appears") {
    val r = OrcidNormalizer.normalize(
      orcidRec(s"""<!DOCTYPE record [<!ENTITY x SYSTEM "$canaryUri">]>""", "&x;"),
      orcidCtx
    )
    assert(!r.toString.contains(Canary), r.toString)
    assert(r.isLeft, s"an ORCID record with an external entity was accepted: $r")
  }

  test("OrcidNormalizer directly: internal entities and billion laughs are never expanded") {
    val inner = OrcidNormalizer.normalize(
      orcidRec(s"""<!DOCTYPE record [<!ENTITY y "$Inner">]>""", "&y;"),
      orcidCtx
    )
    assert(inner.isLeft, s"accepted: $inner")
    assert(!inner.toString.contains(Inner))
    val decl = laughs.substring(0, laughs.indexOf("]>") + 2).replace("article", "record")
    val bomb = OrcidNormalizer.normalize(orcidRec(decl, "&l9;"), orcidCtx)
    assert(bomb.isLeft)
    assert(!bomb.toString.contains("lollollol"))
  }

  // ---------------------------------------------------------------- '/>' inside an attribute value
  // KNOWN DEFECT A-F9 (was D4), owner hadoop-engineer (modules/hadoop InputFormats.scala record
  // boundary). Observed: x/a is lost and its fragments become 4 rejects. The core expectation is
  // wrapped in pendingUntilFixed: it reports PENDING while the defect exists and FAILS ("test was
  // fixed") once it is fixed, so the wrapper must then be removed. The x/b check stays strict.
  test(
    "A-F9 (hadoop-engineer, known defect): a '/>' inside a quoted attribute does not end the record early; the next record is still read"
  ) {
    val xml =
      "<dblp>\n" +
        """<article key="x/a" note="a/>b" mdate="2020-01-01"><author>Ann Slash</author><title>t</title><year>2020</year></article>""" + "\n" +
        """<article key="x/b" mdate="2020-01-01"><author>Bob After</author><title>u</title><year>2021</year></article>""" + "\n" +
        "</dblp>\n"
    val ing   = Adv.ingest("p11slash", Map("dblp" -> List(In("slash.xml", xml))))
    val works = ing.works.map(_.workId.value).sorted
    val rej   = ing.rejects
    // the following record must never be lost or merged into the broken one
    assert(works.contains("work:dblp:x/b"), s"works=$works rejects=${rej.map(_.detail)}")
    pendingUntilFixed {
      // either x/a is read correctly, or it is exactly one reject; nothing else may appear
      val aOk  = works == List("work:dblp:x/a", "work:dblp:x/b")
      val aRej = works == List("work:dblp:x/b") && rej.size == 1
      assert(aOk || aRej, s"works=$works rejects=${rej.map(r => (r.reason, r.detail))}")
      if aOk then
        assert(ing.works.find(_.workId.value == "work:dblp:x/a").get.title == "t")
        assert(
          ing.mentions.filter(_.workId.value == "work:dblp:x/a").map(_.rawName) == List("Ann Slash")
        )
      // no phantom record made of the text after the false end
      assert(!ing.mentions.exists(m => m.rawName.contains("b\"")))
    }
  }

  // ---------------------------------------------------------------- DOI percent-encoding (cat 3)
  // KNOWN DEFECT A-F8 (was D5), owner domain-engineer (modules/core Ids.normalizeDoi), deferred by
  // the human in Phase 11 Stage B. PENDING while the defect exists; FAILS ("test was fixed") once
  // normalizeDoi percent-decodes, so the wrapper must then be removed.
  test(
    "A-F8 (domain-engineer, deferred known defect): DOI: a percent-encoded doi.org URL joins with the plain DOI it encodes"
  ) {
    val plain = Ids.normalizeDoi("10.1002/x<1>")
    assert(plain.contains("10.1002/x<1>"))
    pendingUntilFixed {
      assert(
        Ids.normalizeDoi("https://doi.org/10.1002/x%3C1%3E") == plain,
        s"got ${Ids.normalizeDoi("https://doi.org/10.1002/x%3C1%3E")}"
      )
      assert(Ids.normalizeDoi("https://doi.org/10.1002/x%3c1%3e") == plain)
    }
  }
