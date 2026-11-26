package scholarchain.rag

import scala.collection.mutable
import scholarchain.core.*
import scholarchain.core.Ids.ResearcherId
import scholarchain.storage.{
  Clock,
  GraphReader,
  GraphRunStamps,
  ParamValue,
  QueryTemplate,
  StoreFailure
}

/** Gap codes of data refused for its run stamp (Phase 11b C-F1, C-F2). */
object StaleCodes:
  /** A graph row with a stamp column (edge or vertex `loadRunId`) that is not the request's run. */
  val Row = "stale_graph_data"

  /** A per-window metric property whose own `P__loadRunId` stamp is not the request's run. */
  val Metric = "stale_metric"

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

/** Rows of one read and whether they may have been cut by the configured row limit. `stale` counts
  * rows refused by [[BoundedGraph.readCurrent]] because a run stamp is not the request's run.
  */
final case class ReadResult(
    rows: List[ujson.Obj],
    truncated: Boolean,
    step: String,
    stale: Int = 0
)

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
  private val memo  = mutable.LinkedHashMap.empty[(QueryTemplate, Map[String, String]), ReadResult]
  private val logs  = mutable.ListBuffer.empty[GraphReadLog]
  private val stale = mutable.LinkedHashMap.empty[String, Gap]

  def log: List[GraphReadLog] = logs.toList

  /** One [[StaleCodes.Row]] gap per read that refused rows (see [[readCurrent]]). */
  def staleGaps: List[Gap] = stale.values.toList

  /** [[read]], keeping only the rows of graph run `runId`: a row is kept only when EVERY stamp
    * column of the template (`QueryTemplate.runStamps`: the `loadRunId` of each edge and vertex the
    * template binds) is exactly `runId` (`GraphRunStamps.foreignStamps`). A missing, null, blank or
    * other stamp is foreign: the loader only upserts, so an earlier run's elements stay in the
    * graph. Refused rows are counted in `stale` and recorded once per read as a gap; no fact, count
    * or path may rest on them. The gap names the template, the parameters and the stamp columns,
    * never a stored value.
    */
  def readCurrent(
      t: QueryTemplate,
      params: Map[String, String],
      runId: String
  ): Either[String, ReadResult] =
    read(t, params).map { r =>
      val checked      = r.rows.map(row => row -> GraphRunStamps.foreignStamps(t, row, runId))
      val (cur, other) = checked.partition(_._2.isEmpty)
      if other.nonEmpty then
        val cols = other.flatMap(_._2).distinct.mkString(", ")
        stale.getOrElseUpdate(
          r.step,
          Gap(
            StaleCodes.Row,
            s"${GraphTemplateIds.of(t)} ${params.toList.sorted.map((k, v) => s"$k=$v").mkString(" ")}: " +
              s"${other.size} rows refused, not from graph run $runId (stale columns: $cols)"
          )
        )
      r.copy(rows = cur.map(_._1), stale = other.size)
    }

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

/** Why a stored metric is not used: from another graph run, or of the wrong shape. */
enum MetricRefusal:
  case Stale(reason: String)
  case Malformed(reason: String)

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

  /** The stored value of a metric of graph run `runId`, canonical as a string. Right(None): not
    * stored. Freshness is the property's OWN stamp `P__loadRunId`
    * (`GraphRunStamps.currentProperty`), never the vertex `loadRunId`: a vertex re-stamped by a
    * later run can still carry an earlier run's value of `P` (C-F2). A value with a missing, blank
    * or foreign stamp, or a current stamp without a value, is [[MetricRefusal.Stale]].
    */
  def metric(
      n: NodeView,
      m: MetricDef,
      window: String,
      runId: String
  ): Either[MetricRefusal, Option[String]] =
    metricProperty(m, window).left.map(MetricRefusal.Malformed(_)).flatMap { p =>
      GraphRunStamps.currentProperty(n.props, p, runId) match
        case Left(why)      => Left(MetricRefusal.Stale(Redact.short(why, 200)))
        case Right(None)    => Right(None)
        case Right(Some(v)) => typed(p, m, v).map(Some(_)).left.map(MetricRefusal.Malformed(_))
    }

  /** A current, non-null stored value in the metric's canonical string form. */
  private def typed(p: String, m: MetricDef, v: ujson.Value): Either[String, String] =
    (m.tpe, v) match
      case (MetricType.IntegerV, x) =>
        long(x).map(_.toString).toRight(s"$p is not an integer: $x")
      case (MetricType.DecimalV, ujson.Num(d)) if !d.isNaN && !d.isInfinite =>
        Right(BigDecimal(d).bigDecimal.stripTrailingZeros.toPlainString)
      case (MetricType.BooleanV, ujson.Bool(b)) => Right(b.toString)
      case (MetricType.IdV, ujson.Str(id)) if GraphIds.EvidenceId.parse(id).isRight => Right(id)
      case (MetricType.IdListV, x)                                                  =>
        strList(x) match
          case Some(ids) if ids.forall(GraphIds.EvidenceId.parse(_).isRight) =>
            Right(ids.distinct.sorted(using IdOrder).mkString(","))
          case _ => Left(s"$p is not a list of IDs")
      case (_, x) => Left(s"$p has an unexpected value $x")
