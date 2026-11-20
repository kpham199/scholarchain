package scholarchain.adversarial

import org.scalatest.funsuite.AnyFunSuite
import scholarchain.core.*
import scholarchain.hadoop.*

/** Shared input tables and the one ingest run of the missing-field, wrong-type and encoding cases.
  */
object FieldsRun:
  import Adv.*
  import RejectReason.*

  def dblpRec(tag: String, attrs: String, inner: String) =
    s"<$tag $attrs>$inner</$tag>\n"
  def dblp(key: String, inner: String, tag: String = "inproceedings") =
    dblpRec(tag, s"""key="$key"""", inner)
  val au = "<author>A One</author>"

  /** (marker found in the raw excerpt, xml, expected: Left(reason, detail) or Right = accepted). */
  val dblpCases: List[(String, String, Either[(RejectReason, String), Unit])] = List(
    ("\"m/control\"", dblp("m/control", s"$au<title>t</title><year>2020</year>"), Right(())),
    (
      "\"m/noTitle\"",
      dblp("m/noTitle", s"$au<year>2020</year>"),
      Left((MissingRequiredField, "title"))
    ),
    (
      "\"m/emptyTitle\"",
      dblp("m/emptyTitle", s"$au<title></title><year>2020</year>"),
      Left((MissingRequiredField, "title"))
    ),
    (
      "\"m/blankTitle\"",
      dblp("m/blankTitle", s"$au<title>   </title><year>2020</year>"),
      Left((MissingRequiredField, "title"))
    ),
    (
      "\"m/noYear\"",
      dblp("m/noYear", s"$au<title>t</title>"),
      Left((MissingRequiredField, "year"))
    ),
    (
      "\"m/emptyYear\"",
      dblp("m/emptyYear", s"$au<title>t</title><year></year>"),
      Left((MissingRequiredField, "year"))
    ),
    (
      "\"m/yearText\"",
      dblp("m/yearText", s"$au<title>t</title><year>abc</year>"),
      Left((InvalidValue, "year: abc"))
    ),
    (
      "\"m/yearLow\"",
      dblp("m/yearLow", s"$au<title>t</title><year>999</year>"),
      Left((InvalidValue, "year: 999"))
    ),
    (
      "\"m/yearHigh\"",
      dblp("m/yearHigh", s"$au<title>t</title><year>10000</year>"),
      Left((InvalidValue, "year: 10000"))
    ),
    (
      "\"m/yearNeg\"",
      dblp("m/yearNeg", s"$au<title>t</title><year>-2020</year>"),
      Left((InvalidValue, "year: -2020"))
    ),
    (
      "\"m/yearFrac\"",
      dblp("m/yearFrac", s"$au<title>t</title><year>2020.5</year>"),
      Left((InvalidValue, "year: 2020.5"))
    ),
    (
      "NOKEY-MARK",
      dblpRec(
        "inproceedings",
        "mdate=\"2020-01-01\"",
        s"$au<title>NOKEY-MARK</title><year>2020</year>"
      ),
      Left((MissingKey, "record has no key attribute"))
    ),
    (
      "BLANKKEY-MARK",
      dblpRec("inproceedings", "key=\"  \"", s"$au<title>BLANKKEY-MARK</title><year>2020</year>"),
      Left((MissingKey, "record has no key attribute"))
    ),
    (
      "\"m/has space\"",
      dblp("m/has space", s"$au<title>t</title><year>2020</year>"),
      Left((InvalidValue, "key:"))
    ),
    (
      "\"m/emptyAuthor\"",
      dblp("m/emptyAuthor", "<author></author><title>t</title><year>2020</year>"),
      Left((InvalidValue, "blank author name"))
    ),
    (
      "\"m/blankAuthor\"",
      dblp("m/blankAuthor", "<author> \n </author><title>t</title><year>2020</year>"),
      Left((InvalidValue, "blank author name"))
    ),
    ("\"m/noAuthors\"", dblp("m/noAuthors", "<title>t</title><year>2020</year>"), Right(())),
    (
      "\"m/noDoi\"",
      dblp("m/noDoi", s"$au<title>t</title><year>2020</year><ee>https://example.org/paper</ee>"),
      Right(())
    ),
    (
      "\"m/editors\"",
      dblp(
        "m/editors",
        "<editor>E One</editor><editor>E Two</editor><title>t</title><year>2020</year>",
        "proceedings"
      ),
      Right(())
    )
  )

  def oaBase(i: Int) =
    s""""id":"https://openalex.org/W${1000 + i}","title":"t$i","publication_year":2020"""

  /** OpenAlex envelope elements in order; the index is the ordinal in the reject locator. */
  val oaCases: List[(String, Option[RejectReason])] = List(
    s"{${oaBase(0)}}"                                                              -> None,
    """{"id":"https://openalex.org/W1001","title":null,"publication_year":2020}""" ->
      Some(MissingRequiredField),
    """{"title":"x","publication_year":2020}"""        -> Some(MissingKey),
    """{"id":5,"title":"x","publication_year":2020}""" -> Some(MissingKey),
    """{"id":"https://openalex.org/Wxyz","title":"x","publication_year":2020}""" ->
      Some(InvalidValue),
    """{"id":"https://openalex.org/W1005","title":"x","publication_year":"2020"}""" ->
      Some(MissingRequiredField),
    """{"id":"https://openalex.org/W1006","title":"x","publication_year":2020.5}""" ->
      Some(MissingRequiredField),
    """{"id":"https://openalex.org/W1007","title":"x","publication_year":99999}""" ->
      Some(InvalidValue),
    """{"id":"https://openalex.org/W1008","title":"x","publication_year":null}""" ->
      Some(MissingRequiredField),
    s"""{${oaBase(9)},"authorships":null}"""               -> None,
    s"""{${oaBase(10)},"authorships":"oops"}"""            -> None,
    s"""{${oaBase(11)},"authorships":[{"author":null}]}""" -> Some(InvalidValue),
    s"""{${oaBase(12)},"authorships":[{"raw_author_name":"","author":{"display_name":""}}]}""" ->
      Some(InvalidValue),
    s"""{${oaBase(13)},"doi":null}"""      -> None,
    s"""{${oaBase(14)},"doi":"garbage"}""" -> None,
    "null"                                 -> Some(MalformedInput),
    "42"                                   -> Some(MalformedInput),
    "[]"                                   -> Some(MalformedInput),
    "\"str\""                              -> Some(MalformedInput),
    """{"id":"https://openalex.org/W1019","title":["x"],"publication_year":2020}""" ->
      Some(MissingRequiredField),
    """{"id":"https://openalex.org/W1020","title":"","publication_year":2020}""" ->
      Some(MissingRequiredField),
    "{}" -> Some(MissingKey)
  )

  def crBase(i: Int) =
    s""""DOI":"10.9999/e$i","title":["t"],"issued":{"date-parts":[[2020]]}"""

  /** Crossref NDJSON lines in order (blank-free); index = ordinal. */
  val crCases: List[(String, Option[RejectReason])] = List(
    s"{${crBase(0)}}"                                                        -> None,
    """{"title":["t"],"issued":{"date-parts":[[2020]]}}"""                   -> Some(MissingKey),
    """{"DOI":5,"title":["t"],"issued":{"date-parts":[[2020]]}}"""           -> Some(MissingKey),
    """{"DOI":"not-a-doi","title":["t"],"issued":{"date-parts":[[2020]]}}""" -> Some(InvalidValue),
    """{"DOI":"10.9999/e4","title":[],"issued":{"date-parts":[[2020]]}}"""   ->
      Some(MissingRequiredField),
    """{"DOI":"10.9999/e5","title":"str","issued":{"date-parts":[[2020]]}}""" ->
      Some(MissingRequiredField),
    """{"DOI":"10.9999/e6","title":[""],"issued":{"date-parts":[[2020]]}}""" ->
      Some(MissingRequiredField),
    """{"DOI":"10.9999/e7","title":["t"]}""" ->
      Some(MissingRequiredField),
    """{"DOI":"10.9999/e8","title":["t"],"issued":null}""" ->
      Some(MissingRequiredField),
    """{"DOI":"10.9999/e9","title":["t"],"issued":{"date-parts":[[]]}}""" ->
      Some(MissingRequiredField),
    """{"DOI":"10.9999/e10","title":["t"],"issued":{"date-parts":[[null]]}}""" ->
      Some(MissingRequiredField),
    """{"DOI":"10.9999/e11","title":["t"],"issued":{"date-parts":[["2020"]]}}""" ->
      Some(MissingRequiredField),
    """{"DOI":"10.9999/e12","title":["t"],"issued":{"date-parts":[[2020.5]]}}""" ->
      Some(MissingRequiredField),
    """{"DOI":"10.9999/e13","title":["t"],"issued":{"date-parts":[[99999]]}}""" ->
      Some(InvalidValue),
    s"""{${crBase(14)},"author":[{"affiliation":[]}]}""" -> Some(InvalidValue),
    s"""{${crBase(15)},"author":[{"family":"Only"}]}"""  -> None,
    s"""{${crBase(16)},"author":[null]}"""               -> Some(InvalidValue),
    "{broken"                                            -> Some(MalformedInput),
    s"""{${crBase(18)},"author":"oops"}"""               -> None,
    """{"DOI":"10.9999/e19","title":["t"],"issued":{"date-parts":[[2020,13,45]]}}""" -> None,
    """{"DOI":"10.9999/e 20","title":["t"],"issued":{"date-parts":[[2020]]}}"""      -> Some(
      InvalidValue
    ),
    "[1,2]" -> Some(MalformedInput)
  )

  private val latin1: Array[Byte] = (
    "<?xml version=\"1.0\" encoding=\"ISO-8859-1\"?>\n<dblp>\n" +
      "<article key=\"e/latin\"><author>José Müller</author><title>Café</title><year>2020</year></article>\n</dblp>\n"
  ).getBytes(java.nio.charset.StandardCharsets.ISO_8859_1)

  private val badUtf8: Array[Byte] =
    "<dblp>\n<article key=\"e/bad\"><author>Bad".getBytes("UTF-8") ++
      Array(0xff.toByte, 0xfe.toByte) ++
      "Name</author><title>invalid bytes</title><year>2020</year></article>\n</dblp>\n"
        .getBytes("UTF-8")

  private val bomJson: Array[Byte] =
    Array(0xef.toByte, 0xbb.toByte, 0xbf.toByte) ++
      """{"results":[{"id":"https://openalex.org/W900","title":"bom","publication_year":2020}]}"""
        .getBytes("UTF-8")

  private val bom3: Array[Byte] = Array(0xef.toByte, 0xbb.toByte, 0xbf.toByte)

  private val bomNdjson: Array[Byte] =
    bom3 ++ ("""{"id":"https://openalex.org/W901","title":"bom nd","publication_year":2020}""" + "\n")
      .getBytes("UTF-8")

  private val badLine: Array[Byte] =
    ("""{"id":"https://openalex.org/W11","title":"ok","publication_year":2020}""" + "\n")
      .getBytes("UTF-8") ++
      """{"id":"https://openalex.org/W12","title":"x""".getBytes("UTF-8") ++ Array(0xff.toByte) ++
      ("\",\"publication_year\":2020}\n" +
        """{"id":"https://openalex.org/W13","title":"ok","publication_year":2020}""" + "\n")
        .getBytes("UTF-8")

  /** Every byte 0x80-0xFF in an author name of a file that declares ISO-8859-1. */
  private val latinAll: Array[Byte] =
    "<?xml version=\"1.0\" encoding=\"ISO-8859-1\"?>\n<dblp>\n<article key=\"e/all\"><author>x"
      .getBytes("ISO-8859-1") ++ (0x80 to 0xff).map(_.toByte).toArray ++
      "</author><title>all bytes</title><year>2020</year></article>\n</dblp>\n".getBytes(
        "ISO-8859-1"
      )

  /** OpenAlex inputs: 22 envelope elements, 1 + 2 + 1 (truncated, scalar), BOM files, 3 lines. */
  def openalexInputs: Long = oaCases.size + 1 + 2 + 1 + 1 + 1 + 3

  lazy val ing: Ingested =
    val env = oaCases.map(_._1).mkString("{\"results\":[\n", ",\n", "\n]}\n")
    val cr  = crCases.map(_._1).mkString("", "\n", "\n")
    ingest(
      "fields",
      Map(
        "dblp" -> List(
          In("m.xml", "<dblp>\n" + dblpCases.map(_._2).mkString + "</dblp>\n"),
          In("latin.xml", latin1),
          In("bad.xml", badUtf8),
          In("latin_all.xml", latinAll),
          In("bomempty.xml", bom3)
        ),
        "openalex" -> List(
          In("env.json", env),
          In(
            "trunc.json",
            """{"results":[{"id":"https://openalex.org/W1","title":"a","publication_year":2020},{"id":"https://openalex.org/W2","ti"""
          ),
          In(
            "trunc.jsonl",
            """{"id":"https://openalex.org/W3","title":"ok","publication_year":2020}""" + "\n" +
              """{"id":"https://openalex.org/W4","title":"cut","publi"""
          ),
          In("scalar.json", "42"),
          In("empty.json", ""),
          In("bom.json", bomJson),
          In("bom.jsonl", bomNdjson),
          In("bomempty.json", bom3),
          In("badline.jsonl", badLine)
        ),
        "crossref" -> List(In("cr.jsonl", cr))
      )
    )

/** Threat: records with absent, null, empty, out-of-range or wrongly typed fields, and truncated
  * JSON. Each input is rejected with a specific reason (or accepted with a specific outcome) and is
  * counted; nothing is dropped silently and nothing crashes a task. The reject is located by its
  * source locator (`<file>@<ordinal>`) for JSON and by its raw excerpt for DBLP XML.
  */
class AdversarialMissingFieldsSpec extends AnyFunSuite:
  import Adv.*
  import RejectReason.*
  import FieldsRun.*

  private def rejectsAt(file: String): Map[Int, RejectRecord] =
    ing.rejects
      .filter(_.sourceLocator.startsWith(s"in-$file@"))
      .groupBy(_.sourceLocator.split('@').last.toInt)
      .view
      .mapValues { rs =>
        assert(rs.size == 1, s"two rejects for one input: ${rs.map(_.detail)}")
        rs.head
      }
      .toMap

  // ------------------------------------------------------------------ DBLP

  test("DBLP: every missing, empty or out-of-range field gives its own reject reason and detail") {
    val rejects = ing.rejects.filter(_.provenance.datasetId == "dblp")
    dblpCases.foreach { (marker, _, expected) =>
      val hits = rejects.filter(_.rawExcerpt.contains(marker))
      expected match
        case Left((reason, detail)) =>
          assert(hits.size == 1, s"$marker: expected one reject, got ${hits.size}")
          assert(hits.head.reason == reason, marker)
          assert(hits.head.detail.startsWith(detail), s"$marker: ${hits.head.detail}")
        case Right(_) => assert(hits.isEmpty, s"$marker was rejected: ${hits.map(_.detail)}")
    }
  }

  test(
    "DBLP: accepted edge records keep exactly what they have (no authors, no DOI, editors only)"
  ) {
    val works =
      ing.works.filter(w => w.source == SourceType.Dblp && w.sourceRecordId.startsWith("m/"))
    assert(
      works.map(_.sourceRecordId).sorted ==
        List("m/control", "m/editors", "m/noAuthors", "m/noDoi")
    )
    assert(works.forall(_.doi.isEmpty), "no DOI may be invented for a record without one")
    val ids = works.map(_.workId).toSet
    val ms  = ing.mentions.filter(m => ids(m.workId))
    assert(
      ms.map(_.workId.value).sorted == List("work:dblp:m/control", "work:dblp:m/noDoi"),
      "only the two records that have an author element have a mention"
    )
    assert(ing.count("editor_ignored") == 2)
    val keys = ing.recs[ExactIdKey]("exactIdKey").filter(_.entityRef.startsWith("work:dblp:m/"))
    assert(keys.forall(_.scheme == IdScheme.DblpKey), "only the dblp key identifies these works")
  }

  test("DBLP: a record without a key is counted as missing_key (two such records)") {
    assert(ing.count("missing_key") >= 2)
    assert(
      ing.rejects.count(r => r.reason == MissingKey && r.provenance.datasetId == "dblp") == 2
    )
  }

  // ------------------------------------------------------------------ OpenAlex

  test("OpenAlex: each bad element is rejected with its reason at its own ordinal") {
    val at = rejectsAt("openalex-env.json")
    oaCases.zipWithIndex.foreach { case ((json, expected), i) =>
      expected match
        case Some(reason) =>
          assert(at.get(i).map(_.reason).contains(reason), s"element $i ($json): ${at.get(i)}")
        case None => assert(!at.contains(i), s"element $i should be accepted: ${at.get(i)}")
    }
    assert(at.size == oaCases.count(_._2.isDefined))
  }

  test(
    "OpenAlex: accepted elements keep absent optionals absent (null/garbage doi, bad authorships)"
  ) {
    val accepted = oaCases.zipWithIndex.collect { case ((_, None), i) => s"W${1000 + i}" }
    val ws       =
      ing.works.filter(w => w.source == SourceType.OpenAlex && accepted.contains(w.sourceRecordId))
    assert(ws.map(_.sourceRecordId).sorted == accepted.sorted)
    assert(ws.forall(_.doi.isEmpty))
    // authorships that are null or a string yield no mention (ignored, not rejected)
    val ids = ws.map(_.workId).toSet
    assert(ing.mentions.count(m => ids(m.workId)) == 0)
  }

  test("OpenAlex: truncated, scalar and empty files: loud malformed rejects, empty file is empty") {
    val trunc = rejectsAt("openalex-trunc.json")
    assert(trunc.keySet == Set(0) && trunc(0).reason == MalformedInput)
    // the complete record before the cut is lost with the envelope: one reject covers the file
    assert(!ing.works.exists(_.sourceRecordId == "W1"))
    val jl = rejectsAt("openalex-trunc.jsonl")
    assert(jl.keySet == Set(1) && jl(1).reason == MalformedInput)
    assert(
      ing.works.exists(_.sourceRecordId == "W3") && !ing.works.exists(_.sourceRecordId == "W4")
    )
    val sc = rejectsAt("openalex-scalar.json")
    assert(sc.keySet == Set(0) && sc(0).reason == MalformedInput)
    assert(sc(0).detail == "json value is neither object nor array")
    assert(rejectsAt("openalex-empty.json").isEmpty)
  }

  // ------------------------------------------------------------------ Crossref

  test("Crossref: each bad line is rejected with its reason at its own ordinal") {
    val at = rejectsAt("crossref-cr.jsonl")
    crCases.zipWithIndex.foreach { case ((json, expected), i) =>
      expected match
        case Some(reason) =>
          assert(at.get(i).map(_.reason).contains(reason), s"line $i ($json): ${at.get(i)}")
        case None => assert(!at.contains(i), s"line $i should be accepted: ${at.get(i)}")
    }
    assert(at.size == crCases.count(_._2.isDefined))
  }

  test(
    "Crossref: accepted lines keep their specifics (name from family only, no authors for bad type)"
  ) {
    val ws = ing.works.filter(_.source == SourceType.Crossref).map(w => w.sourceRecordId -> w).toMap
    val expectedIds = crCases.zipWithIndex.collect { case ((_, None), i) => s"10.9999/e$i" }
    assert(ws.keySet == expectedIds.toSet)
    val mentions = ing.mentions.filter(_.source == SourceType.Crossref)
    assert(mentions.map(m => m.workId.value -> m.rawName) == List("work:doi:10.9999/e15" -> "Only"))
    val detail = ing.recs[WorkDetail]("workDetail").find(_.workId.value == "work:doi:10.9999/e19")
    assert(
      detail.flatMap(_.publicationDate).contains("2020-13-45"),
      "dates are kept as source text"
    )
  }

  test("counters: input = accepted + rejected per dataset, and every input has an outcome") {
    List("dblp", "openalex", "crossref").foreach { d =>
      val g            = s"dataset.$d"
      def c(n: String) = ing.counters.getOrElse(s"$g/$n", 0L)
      assert(c("input") == c("accepted") + c("rejected"), d)
    }
    assert(ing.count("input") == ing.count("accepted") + ing.count("rejected"))
    assert(ing.count("rejected") == ing.rejects.size)
    ing.rejects.foreach { r =>
      assert(r.provenance.codeVersion == CodeVersion && r.rawSha256.matches("[0-9a-f]{64}"))
    }
  }
