package scholarchain.er.eval

import java.time.LocalDate
import scala.util.control.NonFatal
import scholarchain.core.Hashing

// Gold-set code. NO matcher class may import or reference this package (enforced by a scan test:
// option B, test-based separation). This package MAY use matcher and core types to read records.

object GoldColumns:
  val All: List[String] = List(
    "pair_id",
    "pair_kind",
    "left_record_id",
    "right_record_id",
    "left_source",
    "right_source",
    "left_name_or_title",
    "right_name_or_title",
    "left_orcid",
    "right_orcid",
    "left_year",
    "right_year",
    "left_venue",
    "right_venue",
    "left_coauthors",
    "right_coauthors",
    "left_affiliation",
    "right_affiliation",
    "left_work_title",
    "right_work_title",
    "shared_external_ids",
    "evidence_text",
    "assistant_suggestion",
    "assistant_rationale",
    "human_label",
    "human_reviewer",
    "reviewed_on"
  )
  val HumanColumns: List[String] = List("human_label", "human_reviewer", "reviewed_on")
  val Header: String             = All.mkString(",")

/** One row of the review queue, by column name. Missing columns read as the empty string. */
final case class GoldRow(cols: Map[String, String]):
  def apply(k: String): String = cols.getOrElse(k, "")
  def label: String            = apply("human_label")
  def pairId: String           = apply("pair_id")
  def kind: String             = apply("pair_kind")
  def left: String             = apply("left_record_id")
  def right: String            = apply("right_record_id")

object GoldRow:
  /** `p-` plus the first 16 hex characters of the pair digest. */
  def pairId(kind: String, left: String, right: String): String =
    "p-" + Hashing.digestParts(Seq("scholarchain-gold-pair-v1", kind, left, right)).take(16)

/** RFC 4180 CSV with LF line ends. Fields containing a comma, a quote or a line break are quoted.
  */
object Csv:
  private def esc(f: String): String =
    if f.exists(c => c == ',' || c == '"' || c == '\n' || c == '\r') then
      "\"" + f.replace("\"", "\"\"") + "\""
    else f

  def write(header: List[String], rows: List[List[String]]): String =
    (header :: rows).map(_.map(esc).mkString(",")).mkString("", "\n", "\n")

  def parse(text: String): List[List[String]] =
    val rows             = scala.collection.mutable.ListBuffer.empty[List[String]]
    var row              = scala.collection.mutable.ListBuffer.empty[String]
    val cur              = new StringBuilder
    var inQ              = false
    var i                = 0
    var dirty            = false
    def endField(): Unit =
      row += cur.toString
      cur.clear()
    def endRow(): Unit =
      endField()
      rows += row.toList
      row = scala.collection.mutable.ListBuffer.empty[String]
      dirty = false
    while i < text.length do
      val c = text.charAt(i)
      if inQ then
        if c == '"' then
          if i + 1 < text.length && text.charAt(i + 1) == '"' then
            cur += '"'
            i += 1
          else inQ = false
        else cur += c
      else
        c match
          case '"'  => inQ = true; dirty = true
          case ','  => endField(); dirty = true
          case '\r' => ()
          case '\n' => endRow()
          case _    => cur += c; dirty = true
      i += 1
    if dirty || cur.nonEmpty then endRow()
    rows.toList

object GoldFile:
  def render(rows: List[GoldRow]): String =
    Csv.write(GoldColumns.All, rows.map(r => GoldColumns.All.map(r(_))))

  /** Parse a queue file. A leading UTF-8 byte order mark is dropped (editors and Excel add one) and
    * CRLF line ends are accepted. The header must then be exactly [[GoldColumns.All]].
    */
  def parse(raw: String): Either[String, List[GoldRow]] =
    val text = if raw.startsWith("\uFEFF") then raw.drop(1) else raw
    Csv.parse(text) match
      case Nil                            => Left("empty file")
      case h :: _ if h != GoldColumns.All =>
        Left(
          s"unexpected header (the columns were changed or reordered): ${h.mkString(",")}; expected ${GoldColumns.Header}"
        )
      case _ :: body =>
        val bad = body.zipWithIndex.collectFirst {
          case (r, i) if r.size != GoldColumns.All.size =>
            s"row ${i + 2} has ${r.size} fields, expected ${GoldColumns.All.size}"
        }
        bad.toLeft(body.map(r => GoldRow(GoldColumns.All.zip(r).toMap)))

  /** Read and parse a queue file; every failure is a clear `Left` message, never an exception. */
  def load(p: java.nio.file.Path): Either[String, List[GoldRow]] =
    try
      parse(
        new String(java.nio.file.Files.readAllBytes(p), java.nio.charset.StandardCharsets.UTF_8)
      )
    catch case scala.util.control.NonFatal(t) => Left(s"cannot read $p: ${t.getMessage}")

/** Guards the human's labels. Writing a new queue over an existing file is allowed only when that
  * file is missing, is empty, or can be POSITIVELY proven to have every human column empty. A file
  * that does not parse (BOM damage is tolerated, but a changed header, short rows or bad bytes are
  * not) counts as "cannot prove": refuse.
  */
object GoldGuard:
  def check(p: java.nio.file.Path): Either[String, Unit] =
    def refuse(why: String) =
      Left(s"$p exists and may hold human labels ($why); refusing to overwrite it")
    if !java.nio.file.Files.exists(p) then Right(())
    else
      try
        val bytes = java.nio.file.Files.readAllBytes(p)
        if bytes.isEmpty then Right(())
        else
          GoldFile.parse(new String(bytes, java.nio.charset.StandardCharsets.UTF_8)) match
            case Left(e)     => refuse(s"it cannot be parsed: $e")
            case Right(rows) =>
              val filled = rows.count(r => GoldColumns.HumanColumns.exists(c => r(c).trim.nonEmpty))
              if filled > 0 then refuse(s"$filled rows have a human column filled") else Right(())
      catch case scala.util.control.NonFatal(t) => refuse(s"unreadable: ${t.getMessage}")

/** Result of verifying a labeled queue (used LATER, after the human labeled). */
final case class GoldVerification(
    rows: Int,
    labeled: Int,
    same: Int,
    different: Int,
    unsure: Int,
    problems: List[String]
):
  def ok: Boolean = problems.isEmpty

object GoldVerification:
  val Labels = Set("same", "different", "unsure")

  /** Every row with a `human_label` needs an allowed lower-case label, a reviewer and an ISO date;
    * a reviewer or date without a label, a wrong `pair_id` and a duplicate `pair_id` are problems.
    * Evaluation uses only `same` and `different` rows.
    */
  def verify(rows: List[GoldRow]): GoldVerification =
    val problems = scala.collection.mutable.ListBuffer.empty[String]
    rows
      .groupBy(_.pairId)
      .filter(_._2.size > 1)
      .keys
      .foreach(k => problems += s"duplicate pair_id $k")
    rows.foreach { r =>
      if r.pairId != GoldRow.pairId(r.kind, r.left, r.right) then
        problems += s"${r.pairId}: pair_id does not match the formula"
      val l   = r.label
      val who = r("human_reviewer").trim
      val on  = r("reviewed_on").trim
      if l.isEmpty then
        if who.nonEmpty || on.nonEmpty then
          problems += s"${r.pairId}: reviewer or date without a label"
      else
        if !Labels(l) then
          problems += s"${r.pairId}: label '$l' is not one of same, different, unsure"
        if who.isEmpty then problems += s"${r.pairId}: labeled but human_reviewer is empty"
        if on.isEmpty then problems += s"${r.pairId}: labeled but reviewed_on is empty"
        else
          val okDate =
            try
              LocalDate.parse(on)
              on.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}")
            catch case NonFatal(_) => false
          if !okDate then problems += s"${r.pairId}: reviewed_on '$on' is not YYYY-MM-DD"
    }
    val ls = rows.map(_.label).filter(_.nonEmpty)
    GoldVerification(
      rows.size,
      ls.size,
      ls.count(_ == "same"),
      ls.count(_ == "different"),
      ls.count(_ == "unsure"),
      problems.toList
    )

  /** The rows evaluation may use: a filled `same` or `different` label, with reviewer and date. */
  def usable(rows: List[GoldRow]): List[GoldRow] =
    rows.filter(r =>
      (r.label == "same" || r.label == "different") && r("human_reviewer").trim.nonEmpty &&
        r("reviewed_on").trim.nonEmpty
    )
