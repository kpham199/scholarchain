package scholarchain.hadoop

import java.io.StringReader
import javax.xml.stream.{XMLInputFactory, XMLStreamConstants as X, XMLStreamReader}
import scala.collection.mutable.ListBuffer

/** The 65 DTD-defined named character entities, from the resource `dblp-entities.tsv` (a copy of
  * the entity declarations in `datasets/schemas/dblp.dtd`, checked against it by a test). Named
  * entities are rewritten to numeric character references before parsing, so no DTD, no DOCTYPE and
  * no network access is involved and external entities cannot be declared.
  */
object DblpEntities:
  lazy val table: Map[String, Int] =
    val in = getClass.getResourceAsStream("/dblp-entities.tsv")
    require(in != null, "dblp-entities.tsv missing from the classpath")
    try
      scala.io.Source
        .fromInputStream(in, "UTF-8")
        .getLines()
        .filter(_.trim.nonEmpty)
        .map { l =>
          val Array(n, c) = l.split('\t')
          n -> c.trim.toInt
        }
        .toMap
    finally in.close()

  private val Named = "&([A-Za-z][A-Za-z0-9]*);".r

  private val Cdata = """(?s)<!\[CDATA\[.*?\]\]>""".r

  /** Replace known non-predefined named entities by numeric references, outside CDATA sections
    * (inside CDATA `&name;` is literal text). Unknown names are left, so the parser reports them as
    * malformed.
    */
  def resolve(xml: String): String =
    if xml.indexOf('&') < 0 then xml
    else
      val sb   = new StringBuilder
      var from = 0
      Cdata.findAllMatchIn(xml).foreach { m =>
        sb.append(rewrite(xml.substring(from, m.start)))
        sb.append(m.matched)
        from = m.end
      }
      sb.append(rewrite(xml.substring(from)))
      sb.toString

  private def rewrite(text: String): String =
    if text.indexOf('&') < 0 then text
    else
      Named.replaceAllIn(
        text,
        m =>
          val name = m.group(1)
          table.get(name) match
            case Some(cp) if !Predefined(name) =>
              scala.util.matching.Regex.quoteReplacement(s"&#$cp;")
            case _ => scala.util.matching.Regex.quoteReplacement(m.matched)
      )

  private val Predefined = Set("amp", "lt", "gt", "quot", "apos")

/** One child element of a dblp record, in document order. */
final case class DblpField(name: String, text: String, orcid: Option[String])

/** A parsed dblp top-level record. */
final case class DblpRecord(
    recordType: String,
    key: Option[String],
    mdate: Option[String],
    publtype: Option[String],
    fields: List[DblpField]
):
  def all(name: String): List[DblpField]  = fields.filter(_.name == name)
  def first(name: String): Option[String] =
    all(name).map(_.text.trim).find(_.nonEmpty)

object DblpParser:
  val RecordTypes: List[String] = List(
    "article",
    "inproceedings",
    "proceedings",
    "book",
    "incollection",
    "phdthesis",
    "mastersthesis",
    "www",
    "data"
  )

  // one factory per thread (factories are not guaranteed thread-safe); no state shared across tasks
  private val factoryTL: ThreadLocal[XMLInputFactory] = ThreadLocal.withInitial(() => newFactory)
  private def factory: XMLInputFactory                = factoryTL.get

  private def newFactory: XMLInputFactory =
    val f = XMLInputFactory.newInstance()
    f.setProperty(XMLInputFactory.SUPPORT_DTD, false)
    f.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false)
    f.setProperty(XMLInputFactory.IS_REPLACING_ENTITY_REFERENCES, true)
    f.setProperty(XMLInputFactory.IS_COALESCING, true)
    f

  /** Parse one record. Left holds a short description of the XML error. */
  def parse(raw: String): Either[String, DblpRecord] =
    try
      val r: XMLStreamReader =
        factory.createXMLStreamReader(new StringReader(DblpEntities.resolve(raw)))
      try
        // find root
        while r.getEventType != X.START_ELEMENT && r.hasNext do r.next()
        if r.getEventType != X.START_ELEMENT then Left("no element")
        else
          val recType         = r.getLocalName
          def attr(n: String) = Option(r.getAttributeValue(null, n))
          val key             = attr("key")
          val mdate           = attr("mdate")
          val publtype        = attr("publtype")
          val fields          = ListBuffer.empty[DblpField]
          var depth           = 1
          var curName         = ""
          var curOrcid        = Option.empty[String]
          val text            = new StringBuilder
          var done            = false
          while !done && r.hasNext do
            r.next() match
              case X.START_ELEMENT =>
                depth += 1
                if depth == 2 then
                  curName = r.getLocalName
                  curOrcid = Option(r.getAttributeValue(null, "orcid"))
                  text.clear()
              case X.CHARACTERS | X.CDATA | X.SPACE =>
                if depth >= 2 then text.append(r.getText)
              case X.END_ELEMENT =>
                if depth == 2 then fields += DblpField(curName, text.toString, curOrcid)
                depth -= 1
                if depth == 0 then done = true
              case _ => ()
          if !done then Left("unterminated record")
          else
            // anything after the root other than whitespace is malformed
            var trailing = false
            while r.hasNext do
              r.next() match
                case X.START_ELEMENT => trailing = true
                case X.CHARACTERS    => if r.getText.exists(!_.isWhitespace) then trailing = true
                case _               => ()
            if trailing then Left("content after the record element")
            else Right(DblpRecord(recType, key, mdate, publtype, fields.toList))
      finally r.close()
    catch
      case scala.util.control.NonFatal(e) =>
        Left(s"xml: ${String.valueOf(e.getMessage).takeWhile(_ != '\n')}")
