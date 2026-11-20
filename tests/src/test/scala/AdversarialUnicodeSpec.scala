package scholarchain.adversarial

import java.text.Normalizer
import java.util.Locale
import org.scalatest.funsuite.AnyFunSuite
import scholarchain.core.*
import scholarchain.core.Ids.*
import scholarchain.hadoop.*

/** Threat: Unicode in names and titles (combining marks, right-to-left, emoji, CJK, zero-width
  * characters, Turkish dotted and dotless i, NFKC variants, BOM, invalid UTF-8) must never change
  * an identifier through the platform default locale or charset, and must never be altered
  * silently.
  */
class AdversarialUnicodeSpec extends AnyFunSuite:
  import Adv.*
  import Names4Tests.*

  private def jobs           = Corpus.first.res
  private def ingestRun      = jobs.run("ingest-normalize")
  private def wid(k: String) = s"work:dblp:conf/u/$k"

  private lazy val mentions: Map[String, String] = Adv
    .recs[AuthorMention](ingestRun, "mention")
    .map(m => m.workId.value -> m.rawName)
    .toMap

  private def rid(k: String): String =
    Adv
      .recs[AuthorPaperRecord](jobs.run("teams-and-pairs"), "authorPaper")
      .find(_.workId.value == wid(k))
      .getOrElse(fail(s"no author-paper for $k"))
      .researcherId
      .value

  test("raw names and titles are stored exactly as written: no NFC, no case or width folding") {
    val expected = Map(
      "nfc"   -> nfc,
      "nfd"   -> nfd,
      "full"  -> fullWidth,
      "rtl"   -> rtl,
      "cjk"   -> cjk,
      "emoji" -> emoji,
      "zw"    -> zeroWidth,
      "plain" -> plainLi,
      "tr1"   -> turkDotted,
      "tr2"   -> turkUpper,
      "tr3"   -> turkLower,
      "tr4"   -> turkGhost
    )
    expected.foreach((k, name) => assert(mentions(wid(k)) == name, k))
    assert(mentions(wid("nfd")) != Normalizer.normalize(nfd, Normalizer.Form.NFC))
    assert(mentions(wid("zw")).contains('​'))
    val works = Adv.recs[WorkRecord](ingestRun, "work").map(w => w.workId.value -> w.title).toMap
    assert(works(wid("nfc")) == "Naïve 研究 😀")
  }

  test("precomposed, combining and full-width spellings of one name get one researcher id") {
    val a = rid("nfc")
    assert(a == rid("nfd") && a == rid("full"))
    assert(a == dblpRid(nfc).value && a.startsWith("rid:sc:"))
  }

  test("Turkish: upper and lower case of the same name get one id, independent of locale") {
    assert(rid("tr2") == rid("tr3"))
    assert(rid("tr2") == dblpRid("ismail isik").value)
    assert(Set(rid("tr1"), rid("tr2"), rid("tr4")).size == 3, "different letters stay different")
  }

  test("a zero-width space is kept in the identity (NFKC does not remove it): ids differ") {
    assert(rid("zw") != rid("plain"))
  }

  test("exact block keys for each tricky name (diacritics folded, separators dropped)") {
    val ctxs = Adv
      .lines(jobs.run("teams-and-pairs"), "mentionContext")
      .map(upickle.default.read[MentionContext](_))
      .filter(_.workId.startsWith("work:dblp:conf/u/"))
      .map(c => c.workId.stripPrefix("work:dblp:conf/u/") -> Blocking.keys(c, 32)._1)
      .toMap
    val expected = Map(
      "nfc"   -> List("n1:garcia|j"),
      "nfd"   -> List("n1:garcia|j"),
      "full"  -> List("n1:garcia|j"),
      "rtl"   -> List("n1:علي|م"),
      "cjk"   -> List("n1:张伟|_"),
      "emoji" -> List("n1:zz|z"),
      "zw"    -> List("n1:wang|l"),
      "plain" -> List("n1:wang|l"),
      "tr1"   -> List("n1:isık|i"),
      "tr2"   -> List("n1:isik|i"),
      "tr3"   -> List("n1:isik|i"),
      "tr4"   -> List("n1:celik|i")
    )
    assert(ctxs == expected)
    ctxs.values.flatten.foreach { k =>
      assert(k.forall(c => Character.isLetterOrDigit(c) || c == ':' || c == '|' || c == '_'), k)
    }
  }

  test("candidates: NFC, NFD and full-width spellings pair up with equal-name features") {
    val cs = Adv.recs[MatchCandidate](jobs.run("candidate-consolidation"), "matchCandidate")
    def between(ks: List[String]) =
      cs.filter(c =>
        ks.exists(k => c.mentionA.value == s"mref:${wid(k)}#0") &&
          ks.exists(k => c.mentionB.value == s"mref:${wid(k)}#0")
      )
    val garcia = between(List("nfc", "nfd", "full"))
    assert(garcia.size == 3 && garcia.forall(_.blockKeys == List("n1:garcia|j")))
    assert(garcia.forall(c => c.features.normalizedNameEqual && c.features.nameSimilarity == 1.0))
    val zwPair = between(List("zw", "plain"))
    assert(zwPair.size == 1)
    assert(zwPair.head.features.normalizedNameEqual && zwPair.head.features.nameSimilarity == 1.0)
  }

  test("a reject excerpt is never cut inside a surrogate pair (emoji at the boundary)") {
    val raw   = "<a>" + "😀" * 10
    val limit = 3 + 5 // index 7 is the high surrogate of the 3rd emoji
    val s     = settingsWith("hadoop.reject.maxExcerptChars" -> limit)
    val prov  = Provenance("dblp", "v", CodeVersion, Map.empty, "x")
    val r = Make.reject(params(s), prov, "j", RejectReason.MalformedInput, "d", "l", raw, "0" * 64)
    assert(r.rawExcerpt == "<a>" + "😀" * 2 && r.rawExcerpt.length == limit - 1)
    assert(!Character.isHighSurrogate(r.rawExcerpt.last))
    assert(RejectRecord.errorsWith(r, limit).isEmpty)
    val roundTrip = Wire.read[RejectRecord](Wire.write(r))
    assert(roundTrip == Right(r))
  }

  // ------------------------------------------------------------------ default locale

  private def withLocale[A](l: Locale)(f: => A): A =
    val old = Locale.getDefault
    Locale.setDefault(l)
    try f
    finally Locale.setDefault(old)

  private val tr   = Locale.forLanguageTag("tr-TR")
  private val thai = Locale.forLanguageTag("th-TH-u-nu-thai")

  /** Every locale-sensitive function of core and hadoop on Turkish-hostile input. */
  private def fingerprint(): List[String] =
    val words = List(turkDotted, turkUpper, turkLower, turkGhost, "TITLE IDIOT Iıiİ", "ISSN")
    val ctx   = NormCtx(params(), "dblp", "f")
    val rec   =
      s"""<inproceedings key="conf/I/TITLE1" mdate="2020-01-01"><author>$turkUpper</author><title>TITLE I</title><year>2020</year><booktitle>ICDE</booktitle><ee>https://DOI.ORG/10.1000/ISBN-I</ee></inproceedings>"""
    val cr =
      """{"DOI":"10.1000/ISSN-I","title":["TITLE"],"issued":{"date-parts":[[2020]]},"ISSN":["0378-5955"],"author":[{"given":"ISMAIL","family":"ISIK"}]}"""
    val oa =
      """{"id":"https://OPENALEX.ORG/w123","title":"TITLE","publication_year":2020,"doi":"https://doi.org/10.1000/ISBN-I","authorships":[{"author":{"id":"https://openalex.org/a9","display_name":"ISMAIL ISIK"}}]}"""
    words.flatMap { w =>
      List(
        Names.normalize(w),
        ResearcherId.fromIdentity(SourceType.Dblp, w, w).value,
        NameKeys.fold(w),
        NameKeys.parse(w).toString,
        NameKeys.tokens(w).toString
      )
    } ++ List(
      WorkId.fromDoi("DOI:10.1000/ISBN-I").map(_.value).toString,
      WorkId.fromOpenAlex("https://OPENALEX.ORG/w123").map(_.value).toString,
      Ids.normalizeDoi("HTTPS://DX.DOI.ORG/10.1000/ISSN-I").toString,
      ExternalIds.normalize(IdScheme.Orcid, "https://ORCID.ORG/0000-0002-1825-009x").toString,
      ExternalIds.normalize(IdScheme.Arxiv, "ARXIV:2001.00001V2").toString,
      ExternalIds.normalize(IdScheme.Issn, "ISSN 0378-5955").toString,
      ExternalIds.normalize(IdScheme.OpenAlexAuthor, "https://openalex.org/a12").toString,
      ExternalIds.normalize(IdScheme.Ror, "https://ROR.ORG/05GQ73B09").toString,
      ExternalIds.normalize(IdScheme.SemanticScholar, "CORPUSID:12345").toString,
      ExternalIds.normalize(IdScheme.Mag, "MAG:12345").toString,
      VenueIds.fromContainerTitle("TITLE I").toString
    ) ++ List(
      DblpNormalizer.normalize(rec, ctx),
      CrossrefNormalizer.normalize(cr, NormCtx(params(), "crossref", "f")),
      OpenAlexNormalizer.normalize(oa, NormCtx(params(), "openalex", "f"))
    ).map(
      _.fold(_.toString, n => n.emits.map(e => e.kind + " " + e.id + " " + e.json).mkString("\n"))
    )

  test("under a tr-TR default locale every id, key and normalized record is byte-identical") {
    val base = withLocale(Locale.ROOT)(fingerprint())
    assert(withLocale(tr)("TITLE".toLowerCase == "tıtle"), "the Turkish locale is not in effect")
    assert(withLocale(tr)(fingerprint()) == base)
    assert(base.nonEmpty && base.exists(_.contains("rid:sc:")))
  }

  test("dates do not use locale digits (th-TH-u-nu-thai default locale), nor under tr-TR") {
    val seven = withLocale(thai)(f"${7}%02d")
    assume(seven != "07", "this JDK does not format Thai digits; nothing to test")
    val cr =
      """{"DOI":"10.1000/dates","title":["T"],"issued":{"date-parts":[[2020,3,7]]}}"""
    def date(l: Locale) =
      withLocale(l)(
        CrossrefNormalizer.normalize(cr, NormCtx(params(), "crossref", "f"))
      ).toOption.get.emits
        .filter(_.kind == "workDetail")
        .map(e => parse[WorkDetail](e.json).publicationDate)
    assert(date(thai) == List(Some("2020-03-07")))
    assert(date(tr) == List(Some("2020-03-07")))
    assert(date(Locale.ROOT) == List(Some("2020-03-07")))
    assert(Locale.getDefault.toString != thai.toString, "default locale was restored")
  }

  // ------------------------------------------------------------------ encodings

  private def enc: Ingested = FieldsRun.ing

  test("a file that declares ISO-8859-1 is decoded as ISO-8859-1") {
    val w = enc.works.find(_.sourceRecordId == "e/latin").getOrElse(fail("record lost"))
    assert(w.title == "Café")
    assert(enc.mentions.find(_.workId == w.workId).map(_.rawName).contains("José Müller"))
  }

  test("a UTF-8 byte order mark before the first DBLP record is skipped and never reaches output") {
    val works = Adv.recs[WorkRecord](ingestRun, "work")
    assert(works.exists(_.sourceRecordId == "conf/x/Forms"))
    val all = ingestRun.kinds.flatMap(k => Adv.lines(ingestRun, k))
    assert(!all.exists(_.contains('﻿')))
  }

  test("invalid UTF-8 bytes are a malformed_input reject; U+FFFD is in no output") {
    val rs = enc.rejects.filter(_.rawExcerpt.contains("e/bad"))
    assert(rs.size == 1 && rs.head.reason == RejectReason.MalformedInput)
    assert(rs.head.detail.contains("invalid UTF-8"), rs.head.detail)
    assert(rs.head.rawSha256.matches("[0-9a-f]{64}"))
    assert(!enc.works.exists(_.sourceRecordId == "e/bad"))
    val data = enc.kinds.filterNot(_ == "rejects").flatMap(enc.lines)
    assert(!data.exists(_.contains("�")), "only reject excerpts may show replacement chars")
    assert(!enc.lines("mention").exists(_.contains('�')))
    assert(!enc.lines("work").exists(_.contains('�')))
  }

  test("a UTF-8 BOM at the start of a JSON file is skipped (envelope and NDJSON)") {
    assert(enc.works.exists(_.sourceRecordId == "W900"), "envelope with BOM")
    assert(enc.works.exists(_.sourceRecordId == "W901"), "NDJSON with BOM")
    assert(!enc.rejects.exists(_.sourceLocator.contains("bom")))
  }

  test("a BOM followed by nothing: an empty file, no record and no reject (XML and JSON)") {
    assert(!enc.rejects.exists(r => r.sourceLocator.contains("bomempty")))
    assert(enc.counters.getOrElse("dataset.openalex/input", 0L) == FieldsRun.openalexInputs)
  }

  test("invalid UTF-8 inside one NDJSON line: only that line is rejected, neighbours are kept") {
    val ws = enc.works.map(_.sourceRecordId).toSet
    assert(ws.contains("W11") && ws.contains("W13") && !ws.contains("W12"))
    val rs = enc.rejects.filter(_.sourceLocator.startsWith("in-openalex-badline.jsonl@"))
    assert(rs.size == 1 && rs.head.sourceLocator.endsWith("@1"))
    assert(
      rs.head.reason == RejectReason.MalformedInput && rs.head.detail.contains("invalid UTF-8")
    )
  }

  test("a file declaring ISO-8859-1 accepts every byte 0x80-0xFF as the same code point") {
    val m = enc.mentions.find(_.workId.value == "work:dblp:e/all").getOrElse(fail("record lost"))
    assert(m.rawName == "x" + (0x80 to 0xff).map(_.toChar).mkString)
    assert(!enc.rejects.exists(_.rawExcerpt.contains("e/all")))
  }
