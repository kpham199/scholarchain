package scholarchain.rag

import scala.collection.mutable
import scholarchain.core.*
import scholarchain.core.Ids.ResearcherId
import scholarchain.storage.{Clock, GraphReader, ParamValue, QueryTemplate, StoreFailure}

/** IDs of the parameterized graph-query templates the runtime may run. They name the closed storage
  * [[QueryTemplate]] set (read-only openCypher, values only as parameters, `$limit` from config);
  * rag adds no query text of its own.
  */
object GraphTemplateIds:
  def of(t: QueryTemplate): String = s"neptune-ro/${t.toString}/v1"

/** One graph read, as recorded for provenance and audit. */
final case class GraphReadLog(
    step: String,
    templateId: String,
    params: Map[String, String],
    rows: Int,
    truncated: Boolean,
    error: Option[String]
)

/** Rows of one read and whether they may have been cut by the configured row limit. */
final case class ReadResult(rows: List[ujson.Obj], truncated: Boolean, step: String)

/** Graph access of one request. Every read must use a template the validated plan allows, must
  * start before the request deadline, and is memoized (the same template and parameters are read
  * once). A read that returns `rowLimit` rows is flagged as possibly truncated: an answer must
  * never treat such a list as complete.
  *
  * `rowLimit` is `storage.neptuneResultRowLimit`, the limit the storage reader applies.
  */
final class BoundedGraph(
    reader: GraphReader,
    allowed: Set[QueryTemplate],
    rowLimit: Int,
    clock: Clock,
    deadlineAtMs: Long
):
  private val memo = mutable.LinkedHashMap.empty[(QueryTemplate, Map[String, String]), ReadResult]
  private val logs = mutable.ListBuffer.empty[GraphReadLog]

  def log: List[GraphReadLog] = logs.toList

  def deadlinePassed: Boolean = clock.nowMillis() > deadlineAtMs

  def read(t: QueryTemplate, params: Map[String, String]): Either[String, ReadResult] =
    memo.get((t, params)) match
      case Some(r) => Right(r)
      case None    =>
        val step            = f"graph:${GraphTemplateIds.of(t)}:${logs.size + 1}%04d"
        def fail(e: String) =
          logs += GraphReadLog(step, GraphTemplateIds.of(t), params, 0, false, Some(e))
          Left(e)
        if !allowed.contains(t) then fail(s"template ${GraphTemplateIds.of(t)} is not in the plan")
        else if deadlinePassed then fail("graph deadline exceeded")
        else
          // the reader is a port: a throw or a null result is a failed read, never an escape
          val out =
            try reader.read(t, params.map((k, v) => k -> ParamValue.Text(v)))
            catch
              case scala.util.control.NonFatal(e) =>
                Left(StoreFailure.Fatal(s"reader threw ${e.getClass.getSimpleName}"))
          out match
            case null | Left(null) | Right(null) =>
              fail("graph read failed: the reader returned null")
            case Left(f)    => fail(s"graph read failed: ${Redact.short(f.message)}")
            case Right(all) =>
              val rows = all.filter(_ != null)
              val res  = ReadResult(rows, all.size >= rowLimit || rows.size != all.size, step)
              logs += GraphReadLog(
                step,
                GraphTemplateIds.of(t),
                params,
                rows.size,
                res.truncated,
                None
              )
              memo((t, params)) = res
              Right(res)

/** A graph vertex as returned by a `RETURN <node>` template. */
final case class NodeView(id: String, props: Map[String, ujson.Value]):
  def str(k: String): Option[String] = props.get(k).collect {
    case ujson.Str(s) if s.trim.nonEmpty => s
  }

/** One `CoauthorsInWindow` / `CoauthorsOf` row. */
final case class CoauthorRow(
    coauthorId: String,
    edgeId: String,
    window: String,
    joint: Long,
    first: Option[Long],
    last: Option[Long],
    works: List[String]
)

/** One `AffiliationsOf` row. */
final case class AffiliationRow(institutionId: String, name: Option[String], edgeId: String)

/** Decoding of graph rows. Nothing is coerced: a row whose fields do not have the expected shape is
  * refused (and reported), never guessed.
  *
  * Node shape: `{"~id": .., "~properties": {..}}` under the template's return alias. This is the
  * Neptune openCypher HTTP JSON form as understood in Phase 9; it is UNVERIFIED against a live
  * Neptune endpoint (no AWS call was made). Array-valued properties are stored by the storage
  * loader as ONE string holding a JSON array (NeptuneCsv); both that form and a JSON array are
  * accepted.
  */
object GraphDecode:
  def node(row: ujson.Obj, alias: String): Either[String, NodeView] =
    row.value.get(alias) match
      case Some(o: ujson.Obj) =>
        (o.value.get("~id"), o.value.get("~properties")) match
          case (Some(ujson.Str(id)), Some(p: ujson.Obj)) if id.trim.nonEmpty =>
            Right(NodeView(id, p.value.toMap))
          case (Some(ujson.Str(id)), None) if id.trim.nonEmpty => Right(NodeView(id, Map.empty))
          case _ => Left(s"$alias: node without ~id or ~properties")
      case other =>
        Left(s"$alias: expected a node object, got ${other.map(_.getClass.getSimpleName)}")

  def strList(v: ujson.Value): Option[List[String]] = v match
    case ujson.Arr(xs) if xs.forall(_.isInstanceOf[ujson.Str]) => Some(xs.map(_.str).toList)
    case ujson.Str(s)                                          =>
      try strList(ujson.read(s)).filter(_ => s.trim.startsWith("["))
      catch case scala.util.control.NonFatal(_) => None
    case _ => None

  def long(v: ujson.Value): Option[Long] = v match
    case ujson.Num(d) if !d.isNaN && !d.isInfinite && d == math.rint(d) && math.abs(d) < 9e15 =>
      Some(d.toLong)
    case _ => None

  private def s(o: ujson.Obj, k: String): Option[String] =
    o.value.get(k).collect { case ujson.Str(x) if x.trim.nonEmpty => x }

  def coauthor(o: ujson.Obj): Either[String, CoauthorRow] =
    val works = o.value.get("evidenceWorkIds").flatMap(strList)
    (
      s(o, "coauthorId"),
      s(o, "edgeId"),
      s(o, "window"),
      o.value.get("jointPublicationCount").flatMap(long),
      works
    ) match
      case (Some(c), Some(e), Some(w), Some(j), Some(ws)) =>
        val badId = List(c, e).flatMap(GraphIds.EvidenceId.errors("row", _)) ++
          ws.flatMap(GraphIds.EvidenceId.errors("row.works", _))
        if badId.nonEmpty then
          Left(s"coauthor row with malformed IDs: ${badId.map(_.message).mkString("; ")}")
        else if ResearcherId.parse(c).isLeft then
          Left("coauthor row whose coauthorId is not a researcher ID")
        else if WindowLabel.parse(w).isLeft then Left(s"coauthor row with bad window $w")
        else if j < 1 || j != ws.distinct.size.toLong then
          Left(s"coauthor row $e: jointPublicationCount $j != ${ws.distinct.size} evidence works")
        else
          Right(
            CoauthorRow(
              c,
              e,
              w,
              j,
              o.value.get("firstCollaborationYear").flatMap(long),
              o.value.get("lastCollaborationYear").flatMap(long),
              ws.distinct
            )
          )
      case _ => Left("coauthor row with missing or mistyped fields")

  def affiliation(o: ujson.Obj): Either[String, AffiliationRow] =
    (s(o, "institutionId"), s(o, "edgeId")) match
      case (Some(i), Some(e)) if GraphIds.EvidenceId.parse(i).isRight =>
        Right(AffiliationRow(i, s(o, "name"), e))
      case _ => Left("affiliation row with missing or malformed fields")

  /** Property name of a windowed metric, as written by the storage Neptune planner. */
  def metricProperty(m: MetricDef, window: String): Either[String, String] =
    WindowLabel
      .parse(window)
      .left
      .map(_.map(_.message).mkString("; "))
      .map(w => s"${m.column}__w${w.startYear}_${w.endYear}")

  /** The stored value of a metric, canonical as a string. Right(None): not stored. */
  def metric(n: NodeView, m: MetricDef, window: String): Either[String, Option[String]] =
    metricProperty(m, window).flatMap { p =>
      n.props.get(p) match
        case None | Some(ujson.Null) => Right(None)
        case Some(v)                 =>
          (m.tpe, v) match
            case (MetricType.IntegerV, x) =>
              long(x).map(l => Some(l.toString)).toRight(s"$p is not an integer: $x")
            case (MetricType.DecimalV, ujson.Num(d)) if !d.isNaN && !d.isInfinite =>
              Right(Some(BigDecimal(d).bigDecimal.stripTrailingZeros.toPlainString))
            case (MetricType.BooleanV, ujson.Bool(b)) => Right(Some(b.toString))
            case (MetricType.IdV, ujson.Str(id)) if GraphIds.EvidenceId.parse(id).isRight =>
              Right(Some(id))
            case (MetricType.IdListV, x) =>
              strList(x) match
                case Some(ids) if ids.forall(GraphIds.EvidenceId.parse(_).isRight) =>
                  Right(Some(ids.distinct.sorted(using IdOrder).mkString(",")))
                case _ => Left(s"$p is not a list of IDs")
            case (_, x) => Left(s"$p has an unexpected value $x")
    }
