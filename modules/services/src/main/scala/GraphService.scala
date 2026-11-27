package scholarchain.services

import java.nio.charset.StandardCharsets.UTF_8
import java.util.Base64
import java.util.concurrent.{RejectedExecutionException, TimeUnit, TimeoutException}
import java.util.concurrent.atomic.{AtomicBoolean, AtomicReference}
import scholarchain.core.{Hashing, IdOrder, WindowLabel}
import scholarchain.core.Ids.{ResearcherId, WorkId}
import scholarchain.rag.{GraphDecode, NodeView}
import scholarchain.storage.{
  GraphReader,
  GraphRunStamps,
  ParamValue,
  QueryTemplate,
  Retry,
  StoreFailure
}

/** Edge types the exploration API can follow. Each maps to one closed storage [[QueryTemplate]] per
  * node kind; no query text is built here.
  */
enum EdgeType(val wire: String):
  case CoauthoredWith extends EdgeType("COAUTHORED_WITH")
  case Authored       extends EdgeType("AUTHORED")
  case AffiliatedWith extends EdgeType("AFFILIATED_WITH")
  case PublishedIn    extends EdgeType("PUBLISHED_IN")

object EdgeType:
  def fromWire(s: String): Option[EdgeType] = values.find(_.wire == s)

enum NodeKind(val label: String, val template: QueryTemplate, val alias: String, val param: String):
  case Researcher
      extends NodeKind("Researcher", QueryTemplate.ResearcherById, "researcher", "researcherId")
  case Work extends NodeKind("Work", QueryTemplate.WorkById, "work", "workId")

  def edgeTypes: List[EdgeType] = this match
    case Researcher => List(EdgeType.CoauthoredWith, EdgeType.Authored, EdgeType.AffiliatedWith)
    case Work       => List(EdgeType.Authored, EdgeType.PublishedIn)

object NodeKind:
  def of(id: String): Option[NodeKind] =
    if ResearcherId.parse(id).isRight then Some(Researcher)
    else if WorkId.parse(id).isRight then Some(Work)
    else None

/** One neighbour edge as returned to the client. */
final case class NeighbourEdge(
    edgeId: String,
    edgeType: EdgeType,
    source: String,
    target: String,
    targetKind: Option[NodeKind],
    depth: Int,
    properties: ujson.Obj
):
  def json: ujson.Obj = ujson.Obj(
    "edgeId"     -> edgeId,
    "edgeType"   -> edgeType.wire,
    "source"     -> source,
    "target"     -> target,
    "depth"      -> depth,
    "properties" -> properties
  )

/** Validated parameters of a neighbourhood request. */
final case class NeighbourQuery(
    nodeId: String,
    kind: NodeKind,
    edgeTypes: List[EdgeType],
    window: Option[String],
    depth: Int,
    limit: Int,
    offset: Int,
    timeoutMs: Long
):
  /** Binds a cursor to the query it came from: a cursor from another query is refused. */
  def fingerprint: String =
    Hashing
      .sha256Hex(s"$nodeId|${edgeTypes.map(_.wire).mkString(",")}|${window.getOrElse("")}|$depth")
      .take(16)

object Cursor:
  def encode(offset: Int, fp: String): String =
    Base64.getUrlEncoder.withoutPadding.encodeToString(s"v1|$offset|$fp".getBytes(UTF_8))

  def decode(c: String, fp: String): Option[Int] =
    try
      new String(Base64.getUrlDecoder.decode(c), UTF_8).split("\\|", -1).toList match
        case List("v1", o, f) if f == fp => o.toIntOption.filter(_ >= 0)
        case _                           => None
    catch case _: IllegalArgumentException => None

/** Graph exploration over the read-only storage [[GraphReader]] (the closed template set; the
  * production reader is `ReadOnlyGraphReader`). Bounds:
  *
  *   - depth 1..`maxGraphDepth` (default 2); a depth-2 expansion follows the requested edge types
  *     from every depth-1 neighbour that is a researcher or work, skipping nodes already reached;
  *   - at most `maxNodeExpansions` node expansions per request; beyond that the result is marked
  *     `truncated`;
  *   - a read that returns `rowLimit` rows is marked `possiblyTruncated`. `rowLimit` is
  *     `storage.neptuneResultRowLimit`, the limit the storage `ReadOnlyGraphReader` applies, taken
  *     from the same [[scholarchain.core.NeptuneSettings]] ([[GraphStore]]), never set separately;
  *   - page size 1..`maxNeighbourLimit`, stateless cursor bound to the query. COST: the cursor
  *     holds only an offset, so EVERY page re-reads and re-sorts the whole bounded neighbourhood
  *     (up to `maxNodeExpansions` expansions, each up to `rowLimit` rows per edge type) and then
  *     slices it. Pages are consistent only while the graph run does not change. A server-side
  *     cursor store would remove the recompute; it is not needed at the current bounds;
  *   - the whole request runs on the bounded graph pool and is abandoned (504) after `timeoutMs`
  *     (default `graphTimeoutMs`, at most that value);
  *   - each read is retried by the storage [[Retry]] (bounded, `graphRetry`) on a retryable failure
  *     only; reads go through the graph circuit breaker.
  *
  * Graph run (Phase 11b N1): the loader only upserts, so elements and property values of earlier
  * graph runs stay in Neptune. Every row is checked against the run this service serves (`runId`,
  * the deployment's graph run, [[GraphStore]]) with the storage rules in [[GraphRunStamps]]:
  *   - a row any of whose stamp columns (`QueryTemplate.runStamps`: the `loadRunId` of every edge
  *     and vertex the template binds) is not exactly `runId` is REFUSED: it is never returned and
  *     never expanded, and the node endpoints answer 404 for a node that exists only in another
  *     run. The neighbourhood reports the refused rows as `staleRowsRefused`;
  *   - a node property that carries its own stamp `P__loadRunId`, or is a per-window property
  *     (`<column>__w<start>_<end>`), is returned only when `GraphRunStamps.currentProperty` says it
  *     is stored in `runId`. A stale (or stamped-but-empty) value is withheld and only its NAME is
  *     listed in `staleProperties`. Other properties come from the vertex row itself and are
  *     covered by the vertex stamp (the planner writes no stamp of their own);
  *   - with no graph run configured (`runId` blank) every row is refused.
  */
final class GraphService(
    reader: GraphReader,
    rowLimit: Int,
    runId: String,
    settings: ServiceSettings,
    val breaker: CircuitBreaker,
    retry: Retry,
    pools: Pools,
    metrics: Metrics
):
  private val Params = Set("edgeTypes", "window", "depth", "limit", "cursor", "timeoutMs")

  private def bad(msg: String, field: String) =
    ApiError(ErrorCode.InvalidParameter, msg, ujson.Obj("field" -> field))

  private def kindOf(nodeId: String): Either[ApiError, NodeKind] =
    NodeKind
      .of(nodeId)
      .toRight(
        ApiError(
          ErrorCode.InvalidId,
          "nodeId must be a researcher ID (rid:...) or a work ID (work:...)",
          ujson.Obj("field" -> "nodeId")
        )
      )

  /** One graph request on the pool. `started` is set when a worker picks it up; `inFlight` is the
    * read currently waiting on the store. After a timeout the request is `abandoned`: no further
    * read starts, and the outcome of the read in flight is settled once, as a failure, by the
    * waiter, so its late result cannot reach the breaker.
    */
  private final class Ctx:
    val started   = new AtomicBoolean(false)
    val abandoned = new AtomicBoolean(false)
    val inFlight  = new AtomicReference[ReadSlot](null)

  private final class ReadSlot(val permit: BreakerPermit):
    private val settled          = new AtomicBoolean(false)
    def settle(f: => Unit): Unit = if settled.compareAndSet(false, true) then f

  private def timeoutError(timeoutMs: Long) =
    ApiError(
      ErrorCode.UpstreamTimeout,
      s"the graph request did not finish within $timeoutMs ms",
      ujson.Obj("timeoutMs" -> timeoutMs.toDouble)
    )

  /** One read through the breaker and the bounded retry. The permit is ALWAYS settled exactly once:
    * by the outcome, by a throwable of any kind (settled as a failure, then rethrown, so an
    * interrupt at the timeout cannot strand a half-open trial), by the waiter at the timeout, or
    * released when the request was abandoned before the read could start.
    */
  private def read(
      t: QueryTemplate,
      params: Map[String, String]
  )(using c: Ctx): Either[ApiError, List[ujson.Obj]] =
    if c.abandoned.get() then Left(timeoutError(0))
    else
      breaker.acquire() match
        case None =>
          metrics.inc("scholarchain_breaker_rejections_total", "dependency" -> breaker.name)
          Left(breaker.refusal)
        case Some(permit) =>
          val slot = ReadSlot(permit)
          c.inFlight.set(slot)
          // the waiter sets `abandoned` BEFORE it reads `inFlight`: either it sees this slot (and
          // fails it), or this check sees `abandoned` (and releases it); never neither
          if c.abandoned.get() then
            slot.settle(breaker.release(permit))
            c.inFlight.compareAndSet(slot, null)
            Left(timeoutError(0))
          else
            val out =
              try retry.run(reader.read(t, params.map((k, v) => k -> ParamValue.Text(v))))
              catch
                case scala.util.control.NonFatal(_) => Left(StoreFailure.Fatal("reader threw"))
                case e: Throwable                   =>
                  slot.settle(breaker.onFailure(permit))
                  throw e
              finally c.inFlight.compareAndSet(slot, null)
            out match
              case Right(rows) if rows != null =>
                slot.settle(breaker.onSuccess(permit))
                Right(rows.filter(_ != null))
              case Left(StoreFailure.Retryable(_)) =>
                slot.settle(breaker.onFailure(permit))
                metrics.inc("scholarchain_graph_read_failures_total", "kind" -> "retryable")
                Left(
                  ApiError.withRetryAfter(
                    ErrorCode.DownstreamUnavailable,
                    "the graph store is unavailable after bounded retries",
                    1
                  )
                )
              case _ =>
                slot.settle(breaker.onFailure(permit))
                metrics.inc("scholarchain_graph_read_failures_total", "kind" -> "fatal")
                Left(ApiError(ErrorCode.DownstreamFailure, "the graph store returned an error"))

  /** Runs `f` on the bounded graph pool with a deadline. On timeout only a read that is actually
    * waiting on the store counts as a dependency failure; time spent queued for a worker does not.
    * The in-flight read is taken BEFORE the task is cancelled, so the interrupt cannot clear it
    * first.
    */
  private def bounded[A](timeoutMs: Long)(f: Ctx ?=> Either[ApiError, A]): Either[ApiError, A] =
    val ctx = Ctx()
    val fut =
      try
        Right(
          pools.graph.submit(new java.util.concurrent.Callable[Either[ApiError, A]]:
            def call(): Either[ApiError, A] =
              ctx.started.set(true)
              if ctx.abandoned.get() then Left(timeoutError(timeoutMs)) else f(using ctx))
        )
      catch
        case _: RejectedExecutionException =>
          Left(
            ApiError.withRetryAfter(ErrorCode.Overloaded, "the graph workers are at capacity", 1)
          )
    fut.flatMap { ft =>
      try ft.get(timeoutMs, TimeUnit.MILLISECONDS)
      catch
        case _: TimeoutException =>
          ctx.abandoned.set(true)
          val slot = ctx.inFlight.get()
          if slot != null then slot.settle(breaker.onFailure(slot.permit))
          ft.cancel(true)
          metrics.inc("scholarchain_graph_timeouts_total")
          Left(timeoutError(timeoutMs))
        case _: InterruptedException =>
          Thread.currentThread().interrupt()
          Left(ApiError(ErrorCode.Internal, "the graph request did not complete"))
        case _: java.util.concurrent.ExecutionException =>
          Left(ApiError(ErrorCode.DownstreamFailure, "the graph request did not complete"))
    }

  /** The rows of `t` whose every stamp column is the served run; (current rows, refused count). */
  private def current(t: QueryTemplate, rows: List[ujson.Obj]): (List[ujson.Obj], Int) =
    val (cur, stale) = rows.partition(GraphRunStamps.foreignStamps(t, _, runId).isEmpty)
    (cur, stale.size)

  def node(nodeId: String): Either[ApiError, Response] =
    for
      kind <- kindOf(nodeId)
      raw  <- bounded(settings.graphTimeoutMs)(read(kind.template, Map(kind.param -> nodeId)))
      rows = current(kind.template, raw)._1
      n <- rows.headOption
        .toRight(ApiError(ErrorCode.NodeNotFound, "no such node"))
        .flatMap(r =>
          GraphDecode
            .node(r, kind.alias)
            .left
            .map(_ =>
              ApiError(ErrorCode.DownstreamFailure, "the graph store returned a malformed node")
            )
        )
      _ <- Either.cond(n.id == nodeId, (), ApiError(ErrorCode.NodeNotFound, "no such node"))
      (props, staleProps) = GraphService.currentProperties(n.props, runId)
    yield Response.json(
      200,
      ujson.Obj(
        "nodeId"          -> n.id,
        "label"           -> kind.label,
        "properties"      -> ujson.Obj.from(props.toList.sortBy(_._1).take(200)),
        "staleProperties" -> ujson.Arr.from(staleProps.take(200).map(ujson.Str(_))),
        "edgeTypes"       -> ujson.Arr.from(kind.edgeTypes.map(e => ujson.Str(e.wire))),
        "links"           -> ujson.Obj(
          "neighbors" -> s"/v1/graph/nodes/${java.net.URLEncoder.encode(n.id, UTF_8)}/neighbors"
        )
      )
    )

  def parseNeighbours(
      nodeId: String,
      q: Map[String, List[String]]
  ): Either[ApiError, NeighbourQuery] =
    def one(k: String): Either[ApiError, Option[String]] = q.get(k) match
      case None          => Right(None)
      case Some(List(v)) => Right(Some(v))
      case Some(_)       => Left(bad(s"parameter $k is repeated", k))
    def int(k: String, lo: Long, hi: Long, d: Long): Either[ApiError, Long] =
      one(k).flatMap {
        case None    => Right(d)
        case Some(v) =>
          v.toLongOption
            .filter(x => x >= lo && x <= hi)
            .toRight(bad(s"$k must be an integer $lo..$hi", k))
      }
    val unknown = q.keySet.toList.filterNot(Params.contains).sorted
    for
      _ <- Either.cond(
        unknown.isEmpty,
        (),
        bad(s"unknown parameter ${ApiError.echo(unknown.headOption.getOrElse(""), 40)}", "query")
      )
      kind <- kindOf(nodeId)
      ets  <- one("edgeTypes").flatMap {
        case None    => Right(kind.edgeTypes)
        case Some(s) =>
          val ws  = s.split(",").map(_.trim).filter(_.nonEmpty).toList.distinct
          val bad = ws.filter(w => EdgeType.fromWire(w).isEmpty)
          if ws.isEmpty then Left(this.bad("edgeTypes is empty", "edgeTypes"))
          else if bad.nonEmpty then
            Left(
              ApiError(
                ErrorCode.UnsupportedEdgeType,
                s"edge type ${ApiError.echo(bad.head, 40)} is not supported",
                ujson.Obj(
                  "supported" -> ujson.Arr.from(EdgeType.values.map(e => ujson.Str(e.wire)))
                )
              )
            )
          else
            val ets = ws.flatMap(EdgeType.fromWire)
            ets.find(e => !kind.edgeTypes.contains(e)) match
              case Some(e) =>
                Left(
                  ApiError(
                    ErrorCode.UnsupportedEdgeType,
                    s"a ${kind.label} node has no ${e.wire} edges",
                    ujson.Obj(
                      "supported" -> ujson.Arr.from(kind.edgeTypes.map(x => ujson.Str(x.wire)))
                    )
                  )
                )
              case None => Right(ets.sortBy(_.ordinal))
      }
      win <- one("window").flatMap {
        case None    => Right(None)
        case Some(w) =>
          Either.cond(
            WindowLabel.parse(w).isRight && w.length <= 9,
            Some(w),
            bad("window must look like 2020-2021", "window")
          )
      }
      depth <- int("depth", 1, settings.maxGraphDepth.toLong, 1)
      limit <- int(
        "limit",
        1,
        settings.maxNeighbourLimit.toLong,
        settings.defaultNeighbourLimit.toLong
      )
      tmo <- int("timeoutMs", 50, settings.graphTimeoutMs, settings.graphTimeoutMs)
      base = NeighbourQuery(nodeId, kind, ets, win, depth.toInt, limit.toInt, 0, tmo)
      off <- one("cursor").flatMap {
        case None    => Right(0)
        case Some(c) =>
          Cursor
            .decode(c, base.fingerprint)
            .toRight(
              ApiError(
                ErrorCode.InvalidCursor,
                "the cursor is malformed or belongs to another query"
              )
            )
      }
    yield base.copy(offset = off)

  def neighbours(nodeId: String, q: Map[String, List[String]]): Either[ApiError, Response] =
    for
      nq  <- parseNeighbours(nodeId, q)
      res <- bounded(nq.timeoutMs)(expand(nq))
      (all, truncated, possiblyTruncated, staleRows) = res
      page                                           = all.slice(nq.offset, nq.offset + nq.limit)
      next                                           = Option.when(nq.offset + nq.limit < all.size)(
        Cursor.encode(nq.offset + nq.limit, nq.fingerprint)
      )
    yield Response.json(
      200,
      ujson.Obj(
        "nodeId"            -> nq.nodeId,
        "depth"             -> nq.depth,
        "edgeTypes"         -> ujson.Arr.from(nq.edgeTypes.map(e => ujson.Str(e.wire))),
        "window"            -> nq.window.fold(ujson.Null)(ujson.Str(_)),
        "items"             -> ujson.Arr.from(page.map(_.json)),
        "count"             -> page.size,
        "nextCursor"        -> next.fold(ujson.Null)(ujson.Str(_)),
        "truncated"         -> truncated,
        "possiblyTruncated" -> possiblyTruncated,
        "staleRowsRefused"  -> staleRows
      )
    )

  /** All edges up to the depth, in a stable order; (edges, expansion cap hit, row limit hit, rows
    * refused as another graph run's).
    */
  private def expand(
      nq: NeighbourQuery
  )(using Ctx): Either[ApiError, (List[NeighbourEdge], Boolean, Boolean, Int)] =
    // the node must exist IN THE SERVED RUN before its neighbourhood is reported as empty
    read(nq.kind.template, Map(nq.kind.param -> nq.nodeId)).flatMap { raw =>
      if current(nq.kind.template, raw)._1.isEmpty then
        Left(ApiError(ErrorCode.NodeNotFound, "no such node"))
      else
        var expansions = 0
        var capHit     = false
        var rowHit     = false
        var staleRows  = 0
        var seen       = Set(nq.nodeId)
        val out        = List.newBuilder[NeighbourEdge]
        @annotation.tailrec
        def level(frontier: List[(String, NodeKind)], d: Int): Either[ApiError, Unit] =
          if d > nq.depth || frontier.isEmpty then Right(())
          else
            val next = List.newBuilder[(String, NodeKind)]
            val err  = frontier.iterator
              .map { (id, kind) =>
                if expansions >= settings.maxNodeExpansions then
                  capHit = true
                  Right(())
                else
                  expansions += 1
                  edgesOf(id, kind, nq, d).map { (es, hit, stale) =>
                    rowHit = rowHit || hit
                    staleRows += stale
                    val fresh = es.filterNot(e => seen.contains(e.target))
                    out ++= fresh
                    fresh.foreach(e => e.targetKind.foreach(k => next += (e.target -> k)))
                    seen ++= fresh.map(_.target)
                  }
              }
              .collectFirst { case Left(e) => e }
            err match
              case Some(e) => Left(e)
              case None    => level(next.result().distinctBy(_._1), d + 1)
        level(List(nq.nodeId -> nq.kind), 1).map { _ =>
          val sorted = out
            .result()
            .sortBy(e => (e.depth, e.edgeType.ordinal, e.edgeId, e.target))(using
              Ordering.Tuple4(Ordering.Int, Ordering.Int, IdOrder, IdOrder)
            )
          (sorted, capHit, rowHit, staleRows)
        }
    }

  private def edgesOf(
      id: String,
      kind: NodeKind,
      nq: NeighbourQuery,
      depth: Int
  )(using Ctx): Either[ApiError, (List[NeighbourEdge], Boolean, Int)] =
    val types = nq.edgeTypes.filter(kind.edgeTypes.contains)
    types.foldLeft[Either[ApiError, (List[NeighbourEdge], Boolean, Int)]](Right((Nil, false, 0))) {
      case (Left(e), _)                  => Left(e)
      case (Right((acc, hit, stale)), t) =>
        val (tpl, params) = (kind, t) match
          case (NodeKind.Researcher, EdgeType.CoauthoredWith) =>
            nq.window match
              case Some(w) =>
                (QueryTemplate.CoauthorsInWindow, Map("researcherId" -> id, "window" -> w))
              case None => (QueryTemplate.CoauthorsOf, Map("researcherId" -> id))
          case (NodeKind.Researcher, EdgeType.Authored) =>
            (QueryTemplate.WorksOf, Map("researcherId" -> id))
          case (NodeKind.Researcher, _) => (QueryTemplate.AffiliationsOf, Map("researcherId" -> id))
          case (NodeKind.Work, EdgeType.Authored) =>
            (QueryTemplate.AuthorsOfWork, Map("workId" -> id))
          case (NodeKind.Work, _) => (QueryTemplate.VenueOfWork, Map("workId" -> id))
        read(tpl, params).map { raw =>
          val (rows, refused) = current(tpl, raw)
          (
            acc ++ rows.flatMap(decode(id, kind, t, depth, _)),
            // the row limit applies to what the store returned, refused rows included
            hit || raw.size >= rowLimit,
            stale + refused
          )
        }
    }

  private def str(o: ujson.Obj, k: String): Option[String] =
    o.value.get(k).collect { case ujson.Str(s) if s.trim.nonEmpty => s }

  /** One row to an edge; a row without the expected fields is skipped, never guessed. */
  private def decode(
      id: String,
      kind: NodeKind,
      t: EdgeType,
      depth: Int,
      row: ujson.Obj
  ): Option[NeighbourEdge] =
    (kind, t) match
      case (NodeKind.Researcher, EdgeType.CoauthoredWith) =>
        GraphDecode.coauthor(row).toOption.map { c =>
          NeighbourEdge(
            c.edgeId,
            t,
            id,
            c.coauthorId,
            Some(NodeKind.Researcher),
            depth,
            ujson.Obj(
              "window"                 -> c.window,
              "jointPublicationCount"  -> c.joint.toDouble,
              "firstCollaborationYear" -> c.first.fold(ujson.Null)(x => ujson.Num(x.toDouble)),
              "lastCollaborationYear"  -> c.last.fold(ujson.Null)(x => ujson.Num(x.toDouble)),
              "evidenceWorkIds"        -> ujson.Arr.from(c.works.take(10).map(ujson.Str(_)))
            )
          )
        }
      case (NodeKind.Researcher, EdgeType.Authored) =>
        for
          w <- str(row, "workId").filter(WorkId.parse(_).isRight)
          e <- str(row, "edgeId")
        yield NeighbourEdge(
          e,
          t,
          id,
          w,
          Some(NodeKind.Work),
          depth,
          ujson.Obj(
            "title" -> str(row, "title").fold(ujson.Null)(x => ujson.Str(x.take(300))),
            "year"  -> row.value
              .get("year")
              .flatMap(GraphDecode.long)
              .fold(ujson.Null)(x => ujson.Num(x.toDouble))
          )
        )
      case (NodeKind.Researcher, _) =>
        GraphDecode.affiliation(row).toOption.map { a =>
          NeighbourEdge(
            a.edgeId,
            t,
            id,
            a.institutionId,
            None,
            depth,
            ujson.Obj("name" -> a.name.fold(ujson.Null)(x => ujson.Str(x.take(300))))
          )
        }
      case (NodeKind.Work, EdgeType.Authored) =>
        for
          r <- str(row, "researcherId").filter(ResearcherId.parse(_).isRight)
          e <- str(row, "edgeId")
        yield NeighbourEdge(
          e,
          t,
          id,
          r,
          Some(NodeKind.Researcher),
          depth,
          ujson.Obj(
            "direction" -> "incoming",
            "position"  -> row.value
              .get("position")
              .flatMap(GraphDecode.long)
              .fold(ujson.Null)(x => ujson.Num(x.toDouble))
          )
        )
      case (NodeKind.Work, _) =>
        for
          v <- str(row, "venueId")
          e <- str(row, "edgeId")
        yield NeighbourEdge(
          e,
          t,
          id,
          v,
          None,
          depth,
          ujson.Obj("name" -> str(row, "name").fold(ujson.Null)(x => ujson.Str(x.take(300))))
        )

  def readiness: Either[String, Unit] =
    Either.cond(breaker.effectiveState != "open", (), s"${breaker.name} circuit is open")

object GraphService:
  /** A per-window vertex property as the storage Neptune planner names it. */
  private val WindowedProperty = """.*__w\d{4}_\d{4}""".r

  /** The node properties that may be served for graph run `runId`, and the sorted NAMES of the
    * properties withheld as stale (see the class comment). A stamp property `P__loadRunId` is kept
    * only next to a current value `P`.
    */
  def currentProperties(
      props: Map[String, ujson.Value],
      runId: String
  ): (Map[String, ujson.Value], List[String]) =
    val suffix    = GraphRunStamps.PropertySuffix
    val stampKeys = props.keySet.filter(k => k.endsWith(suffix) && k.length > suffix.length)
    val bases     = (props.keySet -- stampKeys) ++ stampKeys.map(_.dropRight(suffix.length))
    val kept      = Map.newBuilder[String, ujson.Value]
    val stale     = List.newBuilder[String]
    bases.foreach { p =>
      val stampKey = GraphRunStamps.propertyStamp(p)
      if !props.contains(stampKey) && !WindowedProperty.matches(p) then
        props.get(p).foreach(v => kept += p -> v)
      else
        GraphRunStamps.currentProperty(props, p, runId) match
          case Right(Some(v)) =>
            kept += p -> v
            props.get(stampKey).foreach(s => kept += stampKey -> s)
          case Right(None) => ()
          case Left(_)     => stale += p
    }
    (kept.result(), stale.result().distinct.sorted)
