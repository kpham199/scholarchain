package scholarchain.adversarial

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets.UTF_8
import scholarchain.core.*
import scholarchain.core.Ids.*
import scholarchain.hadoop.*

/** Inputs written by the tests (nothing is read from datasets/). All names are unique per case so
  * that expectations can be stated exactly.
  */
object Names4Tests:
  // Unicode variants of one name and other nasty strings, as \u escapes so the file encoding of
  // this source is irrelevant.
  val nfc        = "José García"
  val nfd        = "José García"
  val fullWidth  = "José Ｇａｒｃíａ"
  val rtl        = "محمد علي"
  val cjk        = "张伟"
  val emoji      = "Zed 😀 Zz"
  val zeroWidth  = "Li​Wei Wang"
  val plainLi    = "Li Wei Wang"
  val turkDotted = "İsmail Işık"
  val turkUpper  = "ISMAIL ISIK"
  val turkLower  = "ismail isik"
  val turkGhost  = "Iğdır Çelik"

  /** Provisional researcher id exactly as the teams job derives it for a DBLP mention. */
  def dblpRid(raw: String): ResearcherId =
    ResearcherId.resolve(None, SourceType.Dblp, scholarchain.core.Names.normalize(raw), raw)

object Corpus:
  import Names4Tests.*

  private def rec(
      tag: String,
      key: String,
      title: String,
      year: Int,
      authors: List[String],
      extra: String = ""
  ): String =
    val au = authors.map(a => s"<author>$a</author>").mkString
    s"""<$tag key="$key" mdate="2020-01-01">$au<title>$title</title><year>$year</year>$extra</$tag>
       |""".stripMargin

  private val dblpHead =
    "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<!DOCTYPE dblp SYSTEM \"dblp.dtd\">\n<dblp>\n"
  private val dblpFoot = "</dblp>\n"
  private val Bom      = Array(0xef, 0xbb, 0xbf).map(_.toByte)

  private def dblpFile(name: String, bom: Boolean, records: String*): In =
    val out = new ByteArrayOutputStream()
    if bom then out.write(Bom)
    out.write((dblpHead + records.mkString + dblpFoot).getBytes(UTF_8))
    In(name, out.toByteArray)

  val dblp1: In = dblpFile(
    "d1.xml",
    bom = true,
    rec(
      "inproceedings",
      "conf/x/Forms",
      "Forms",
      2020,
      List("Alice Aa", "Bob Bb"),
      "<booktitle>XConf</booktitle><ee>https://doi.org/10.1000/ABC.DEF</ee>"
    ),
    rec("inproceedings", "conf/x/DupA", "Dup", 2020, List("Carl Cc", "Dana Dd")),
    rec("inproceedings", "conf/x/DupA", "Dup", 2020, List("Carl Cc", "Dana Dd")),
    rec("inproceedings", "conf/x/Conf", "B-title", 2020, List("A One", "B Two")),
    rec("inproceedings", "conf/x/Conf", "A-title", 2020, List("A One", "C Three")),
    rec(
      "inproceedings",
      "conf/x/Claim1",
      "Claim one",
      2020,
      List("Gus Gg"),
      "<ee>https://dx.doi.org/10.2000/CLAIMED</ee>"
    ),
    rec(
      "inproceedings",
      "conf/x/Claim2",
      "Claim two",
      2021,
      List("Hal Hh"),
      "<ee>doi:10.2000/claimed</ee>"
    ),
    rec("inproceedings", "conf/x/Twice", "Twice", 2021, List("Eve Ee", "Eve Ee", "Fay Ff")),
    rec(
      "inproceedings",
      "conf/x/Arx",
      "Arx",
      2021,
      List("Ivy Ii"),
      "<ee>https://arxiv.org/abs/2001.00001v2</ee><ee>https://arxiv.org/abs/2001.00002</ee>"
    ),
    rec("inproceedings", "conf/x/NoAuth", "No authors", 2021, Nil),
    "<inproceedings key=\"conf/x/NoTitle\"><year>2020</year></inproceedings>\n"
  )

  val dblp2: In = dblpFile(
    "d2.xml",
    bom = false,
    rec("inproceedings", "conf/u/nfc", "Naïve 研究 😀", 2020, List(nfc)),
    rec("inproceedings", "conf/u/nfd", "Same name, other form", 2020, List(nfd)),
    rec("inproceedings", "conf/u/full", "Full width", 2020, List(fullWidth)),
    rec("inproceedings", "conf/u/rtl", "Right to left", 2020, List(rtl)),
    rec("inproceedings", "conf/u/cjk", "CJK", 2020, List(cjk)),
    rec("inproceedings", "conf/u/emoji", "Emoji", 2020, List(emoji)),
    rec("inproceedings", "conf/u/zw", "Zero width", 2020, List(zeroWidth)),
    rec("inproceedings", "conf/u/plain", "Plain", 2020, List(plainLi)),
    rec("inproceedings", "conf/u/tr1", "Turkish dotted", 2020, List(turkDotted)),
    rec("inproceedings", "conf/u/tr2", "Turkish upper", 2020, List(turkUpper)),
    rec("inproceedings", "conf/u/tr3", "Turkish lower", 2020, List(turkLower)),
    rec("inproceedings", "conf/u/tr4", "Turkish ghost", 2020, List(turkGhost))
  )

  val openalex1: In = In(
    "oa1.json",
    """{"results":[
      |{"id":"https://openalex.org/W111","title":"Forms","publication_year":2020,"doi":"https://doi.org/10.1000/abc.def","authorships":[{"author":{"id":"https://openalex.org/A1","display_name":"Alice Aa"}},{"author":{"id":"https://openalex.org/A2","display_name":"Bob Bb"}}]},
      |{"id":"https://openalex.org/W222","title":"Conf one","publication_year":2020},
      |{"id":"https://openalex.org/W222","title":"Conf two","publication_year":2020}
      |]}
      |""".stripMargin
  )
  val openalex2: In = In(
    "oa2.json",
    """{"results":[
      |{"id":"https://openalex.org/W333","title":null,"publication_year":2020},
      |{"title":"nokey","publication_year":2020}
      |]}
      |""".stripMargin
  )

  val crossref1: In = In(
    "cr1.jsonl",
    """{"DOI":"10.1000/ABC.def","title":["Forms"],"issued":{"date-parts":[[2020,3,7]]},"author":[{"given":"Alice","family":"Aa"},{"given":"Bob","family":"Bb"}]}
      |{"DOI":"10.3000/Dup","title":["Dup"],"issued":{"date-parts":[[2019]]}}
      |{"DOI":"https://doi.org/10.3000/dup","title":["Dup"],"issued":{"date-parts":[[2019]]}}
      |""".stripMargin
  )
  val crossref2: In = In(
    "cr2.jsonl",
    """{"DOI":"not-a-doi","title":["t"],"issued":{"date-parts":[[2020]]}}
      |{broken
      |""".stripMargin
  )

  private val orcidDigits = "000000015240520"
  val orcidId: String     = (orcidDigits + Orcid.checkChar(orcidDigits)).grouped(4).mkString("-")
  val orcidBadId: String  =
    val c = if Orcid.checkChar(orcidDigits) == '0' then '1' else '0'
    (orcidDigits + c).grouped(4).mkString("-")

  private def orcidRec(path: String, given_ : String, family: String) =
    s"""<record:record xmlns:record="http://www.orcid.org/ns/record" xmlns:common="http://www.orcid.org/ns/common" xmlns:person="http://www.orcid.org/ns/person" xmlns:personal-details="http://www.orcid.org/ns/personal-details"><common:orcid-identifier><common:path>$path</common:path></common:orcid-identifier><person:person><person:name><personal-details:given-names>$given_</personal-details:given-names><personal-details:family-name>$family</personal-details:family-name></person:name></person:person></record:record>
       |""".stripMargin

  val orcid: In = In(
    "or.xml",
    "<wrapper>\n" + orcidRec(orcidId, "Feng", "Lin") + orcidRec(orcidBadId, "Bad", "Checksum") +
      "</wrapper>\n"
  )

  val files: Map[String, List[In]] = Map(
    "dblp"     -> List(dblp1, dblp2),
    "openalex" -> List(openalex1, openalex2),
    "crossref" -> List(crossref1, crossref2),
    "orcid"    -> List(orcid)
  )

  /** Same files, every dataset's file list reversed. */
  val reversed: Map[String, List[In]] = files.map((k, v) => k -> v.reverse)

  /** The 5-job pipeline over the corpus; computed once and shared by the specs. */
  final case class Run(dir: java.io.File, res: PipelineResult)

  private def runWith(name: String, order: Map[String, List[In]], s: HadoopSettings, n: Int): Run =
    val dir = Adv.freshDir(name)
    Run(dir, Adv.pipeline(dir, Adv.stagePipeline(dir, order), s, n))

  lazy val first: Run = runWith("corpus1", files, Adv.settings.copy(partitions = 4), 1)

  /** Run 2 into the SAME directory (so logical output locations match): reversed input file order,
    * one partition instead of four, another run nonce. The caller sets the default locale.
    */
  def second(): Run =
    val dir = first.dir
    Run(
      dir,
      Adv.pipeline(dir, Adv.stagePipeline(dir, reversed), Adv.settings.copy(partitions = 1), 2)
    )

/** The bounded-expansion run: common-name blocks and giant teams, with lowered limits. */
object ScaleRun:
  val BlockLimit = 5
  val TeamLimit  = 6

  val settings: HadoopSettings =
    Adv.settingsWith(
      "hadoop.blocking.maxBlockSize" -> BlockLimit,
      "hadoop.team.maxSize"          -> TeamLimit,
      "hadoop.partitions"            -> 4
    )

  private def work(key: String, title: String, authors: List[String]): String =
    val au = authors.map(a => s"<author>$a</author>").mkString
    s"""<inproceedings key="$key" mdate="2020-01-01">$au<title>$title</title><year>2020</year></inproceedings>
       |""".stripMargin

  /** Distinct, non-colliding author names for team `t` (so no accidental shared blocks). */
  def teamName(t: String, i: Int): String = s"Gn${t}x$i Sn${t}x$i"

  val handCheckable: List[String] = List("Ann Aa", "Bob Bb", "Cy Cc")

  /** team label to author names */
  val teams: List[(String, List[String])] = List(
    "T1"   -> List(teamName("T1", 0)),
    "T2"   -> (0 until 2).map(teamName("T2", _)).toList,
    "T3"   -> handCheckable,
    "T4"   -> (0 until 4).map(teamName("T4", _)).toList,
    "T6"   -> (0 until 6).map(teamName("T6", _)).toList,
    "T7"   -> (0 until 7).map(teamName("T7", _)).toList,
    "T500" -> (0 until 500).map(teamName("T500", _)).toList
  )

  val commonNames: List[(String, Int)] = List("Wang" -> 5, "Zhang" -> 6, "Chen" -> 40)

  val dblp: In =
    val xml =
      "<dblp>\n" +
        commonNames.flatMap { (sur, n) =>
          (1 to n).map(i => work(s"c/n/$sur$i", s"$sur paper $i", List(s"$sur, L.")))
        }.mkString +
        teams.map((t, as) => work(s"c/t/$t", s"team $t", as)).mkString + "</dblp>\n"
    In("scale.xml", xml)

  lazy val run: Corpus.Run =
    val dir = Adv.freshDir("scale")
    Corpus.Run(dir, Adv.pipeline(dir, Adv.stagePipeline(dir, Map("dblp" -> List(dblp))), settings))
