package scholarchain.services

import java.nio.ByteBuffer
import java.nio.charset.{CharacterCodingException, CodingErrorAction}
import java.nio.charset.StandardCharsets.UTF_8
import java.util.concurrent.{
  ArrayBlockingQueue,
  ExecutionException,
  Future,
  RejectedExecutionException,
  ScheduledFuture,
  ScheduledThreadPoolExecutor,
  Semaphore,
  ThreadFactory,
  ThreadPoolExecutor,
  TimeUnit,
  TimeoutException
}
import java.util.concurrent.atomic.{AtomicBoolean, AtomicInteger}
import scholarchain.core.Hashing
import scholarchain.rag.*
import scholarchain.storage.Clock

/** Port: the Phase 9 Graph-RAG workflow. The production implementation is [[QueryEngine.runtime]],
  * which calls [[CollaborationRuntime.answer]] unchanged; services adds no planning, retrieval,
  * synthesis or verification of its own.
  */
trait QueryEngine:
  def answer(question: String, queryId: String): RagAnswer

  /** Right when the engine can serve queries; Left names what is missing (no secrets). */
  def readiness: Either[String, Unit]

object QueryEngine:
  def runtime(rt: CollaborationRuntime): QueryEngine = new QueryEngine:
    def answer(question: String, queryId: String): RagAnswer = rt.answer(question, queryId)
    def readiness: Either[String, Unit]                      = Right(())

  /** No runtime could be built: no production LLM, researcher-directory or audit adapter exists
    * (Phase 9 open items). Every query is refused with 503 `not_ready`; `/readyz` reports it.
    */
  def unconfigured(reason: String): QueryEngine = new QueryEngine:
    def answer(question: String, queryId: String): RagAnswer =
      throw new IllegalStateException("query engine not configured")
    def readiness: Either[String, Unit] = Left(reason)

enum QueryMode(val wire: String):
  case Sync  extends QueryMode("sync")
  case Async extends QueryMode("async")

/** A validated `POST /v1/query` body. */
final case class QueryRequest(question: String, mode: QueryMode, timeoutMs: Option[Long]):
  /** SHA-256 of the canonical request; an Idempotency-Key replays only an identical request. */
  def fingerprint: String =
    Hashing.sha256Hex(
      ujson.write(
        ujson.Obj(
          "question"  -> question,
          "mode"      -> mode.wire,
          "timeoutMs" -> timeoutMs.fold(ujson.Null)(t => ujson.Num(t.toDouble))
        )
      )
    )

object QueryRequest:
  val Fields: Set[String] = Set("question", "mode", "constraints")

  /** Constraints the service supports. */
  val Supported: Set[String] = Set("timeoutMs")

  /** Constraints callers commonly send that the Phase 9 workflow cannot apply as structured
    * filters. Each is refused with 422 rather than silently ignored.
    */
  val Unsupported: Map[String, String] = Map(
    "window" -> "write the window (for example 2020-2021) in the question; the planner reads it there",
    "researcherIds" -> "write the researcher names or ORCID iDs in the question",
    "institution"   -> "write the institution in the question",
    "topic"         -> "the graph has no topic relation, so a topic filter cannot be applied",
    "venue"         -> "the graph has no venue relation, so a venue filter cannot be applied",
    "model"         -> "the model is fixed by deployment configuration",
    "maxClaims"     -> "the claim bound is fixed by runtime configuration",
    "language"      -> "answers are produced in English only"
  )

  private def invalid(msg: String, field: String) =
    ApiError(ErrorCode.InvalidRequest, msg, ujson.Obj("field" -> field))

  /** Strict UTF-8 (malformed bytes are invalid JSON, never replaced). */
  def decodeUtf8(body: Array[Byte]): Either[ApiError, String] =
    try
      Right(
        UTF_8
          .newDecoder()
          .onMalformedInput(CodingErrorAction.REPORT)
          .onUnmappableCharacter(CodingErrorAction.REPORT)
          .decode(ByteBuffer.wrap(body))
          .toString
      )
    catch
      case _: CharacterCodingException =>
        Left(ApiError(ErrorCode.InvalidJson, "the request body is not valid UTF-8"))

  def parseJson(body: Array[Byte]): Either[ApiError, ujson.Value] =
    decodeUtf8(body).flatMap { s =>
      if s.isBlank then Left(ApiError(ErrorCode.InvalidJson, "the request body is empty"))
      else
        (try Right(ujson.read(s))
        catch
          case scala.util.control.NonFatal(_) =>
            Left(ApiError(ErrorCode.InvalidJson, "the request body is not valid JSON"))
        ).flatMap { v =>
          JsonStrict.duplicateKey(s) match
            case None    => Right(v)
            case Some(k) =>
              Left(
                ApiError(
                  ErrorCode.InvalidJson,
                  s"the request body repeats the key ${ApiError.echo(k, 40)}"
                )
              )
        }
    }

  def parse(body: Array[Byte], s: ServiceSettings): Either[ApiError, QueryRequest] =
    parseJson(body).flatMap {
      case o: ujson.Obj => fromObj(o, s)
      case _            => Left(invalid("the request body must be a JSON object", "$"))
    }

  def fromObj(o: ujson.Obj, s: ServiceSettings): Either[ApiError, QueryRequest] =
    val unknown = o.value.keySet.toList.filterNot(Fields.contains).sorted
    for
      _ <- Either.cond(
        unknown.isEmpty,
        (),
        invalid(s"unknown field ${ApiError.echo(unknown.headOption.getOrElse(""), 40)}", "$")
      )
      q <- o.value.get("question") match
        case Some(ujson.Str(q)) if q.isBlank => Left(invalid("question is blank", "question"))
        case Some(ujson.Str(q)) if q.length > s.maxQuestionChars =>
          Left(invalid(s"question is over ${s.maxQuestionChars} characters", "question"))
        case Some(ujson.Str(q))
            if q.exists(c => Character.isISOControl(c) && c != '\n' && c != '\t') =>
          Left(invalid("question contains control characters", "question"))
        case Some(ujson.Str(q)) => Right(q)
        case Some(_)            => Left(invalid("question must be a string", "question"))
        case None               => Left(invalid("question is required", "question"))
      mode <- o.value.get("mode") match
        case None                               => Right(QueryMode.Sync)
        case Some(ujson.Str(m)) if m == "sync"  => Right(QueryMode.Sync)
        case Some(ujson.Str(m)) if m == "async" => Right(QueryMode.Async)
        case Some(_) => Left(invalid("mode must be \"sync\" or \"async\"", "mode"))
      cons <- o.value.get("constraints") match
        case None               => Right(ujson.Obj())
        case Some(c: ujson.Obj) => Right(c)
        case Some(_)            => Left(invalid("constraints must be an object", "constraints"))
      _ <- cons.value.keySet.toList.sorted.find(k => !Supported.contains(k)) match
        case None    => Right(())
        case Some(k) =>
          Left(
            ApiError(
              ErrorCode.UnsupportedConstraint,
              s"constraint ${ApiError.echo(k, 40)} is not supported",
              ujson.Obj(
                "constraint" -> ApiError.echo(k, 40),
                "reason"     -> Unsupported.getOrElse(k, "unknown constraint"),
                "supported"  -> ujson.Arr.from(Supported.toList.sorted.map(ujson.Str(_)))
              )
            )
          )
      max = if mode == QueryMode.Sync then s.syncQueryTimeoutMs else s.asyncJobTimeoutMs
      t <- cons.value.get("timeoutMs") match
        case None                                                                     => Right(None)
        case Some(ujson.Num(d)) if d == math.rint(d) && d >= 100 && d <= max.toDouble =>
          Right(Some(d.toLong))
        case Some(_) =>
          Left(
            invalid(s"constraints.timeoutMs must be an integer 100..$max", "constraints.timeoutMs")
          )
    yield QueryRequest(q, mode, t)

/** Duplicate-key detection. ujson keeps the last of two equal keys silently; a request with
  * duplicate keys is ambiguous and is refused instead. Runs only on text ujson already accepted.
  */
object JsonStrict:
  private final class Frame(val keys: Option[scala.collection.mutable.HashSet[String]]):
    var expectKey: Boolean = keys.isDefined

  /** The first key that occurs twice in one object, if any. */
  def duplicateKey(s: String): Option[String] =
    val stack = scala.collection.mutable.Stack.empty[Frame]
    var i     = 0
    var found = Option.empty[String]
    while i < s.length && found.isEmpty do
      s.charAt(i) match
        case '"' =>
          val start = i
          i += 1
          while i < s.length && s.charAt(i) != '"' do i += (if s.charAt(i) == '\\' then 2 else 1)
          val lit = s.substring(start, math.min(i + 1, s.length))
          stack.headOption.foreach { f =>
            f.keys.foreach { keys =>
              if f.expectKey then
                val k = ujson.read(lit).str
                if !keys.add(k) then found = Some(k)
                f.expectKey = false
            }
          }
        case '{'       => stack.push(Frame(Some(scala.collection.mutable.HashSet.empty[String])))
        case '['       => stack.push(Frame(None))
        case '}' | ']' => if stack.nonEmpty then stack.pop()
        case ','       => stack.headOption.foreach(f => if f.keys.isDefined then f.expectKey = true)
        case _         => ()
      i += 1
    found

/** Bounded worker pools of the service: query jobs, graph reads, and one scheduler for job
  * deadlines. A full pool refuses new work (503 `overloaded`); nothing queues without bound.
  */
final class Pools(settings: ServiceSettings):
  private def factory(prefix: String): ThreadFactory =
    val n = new AtomicInteger()
    r =>
      val t = new Thread(r, s"$prefix-${n.incrementAndGet()}")
      t.setDaemon(true)
      t

  private def bounded(prefix: String, threads: Int, queue: Int) =
    new ThreadPoolExecutor(
      threads,
      threads,
      60L,
      TimeUnit.SECONDS,
      new ArrayBlockingQueue[Runnable](queue),
      factory(prefix),
      new ThreadPoolExecutor.AbortPolicy()
    )

  val jobs: ThreadPoolExecutor =
    bounded("scholarchain-query", settings.jobThreads, settings.jobQueueCapacity)
  val graph: ThreadPoolExecutor =
    bounded("scholarchain-graph", settings.graphThreads, settings.graphQueueCapacity)

  /** Deadline timers. A cancelled timer is removed from the queue at once. */
  val scheduler: ScheduledThreadPoolExecutor =
    val s = new ScheduledThreadPoolExecutor(1, factory("scholarchain-deadline"))
    s.setRemoveOnCancelPolicy(true)
    s

  def shutdown(): Unit =
    jobs.shutdownNow()
    graph.shutdownNow()
    scheduler.shutdownNow()

/** One query attempt: its job, its breaker permit, and whether its outcome was already reported.
  * The FIRST of completion, failure or timeout settles the attempt; anything after that (a late
  * answer after a timeout) is ignored by the breaker, the metrics and the job record.
  */
private final class Attempt(
    val job: Job,
    val permit: BreakerPermit,
    val requestId: String,
    val traceId: String
):
  private val settled                                = new AtomicBoolean(false)
  @volatile var deadline: Option[ScheduledFuture[?]] = None

  /** The published answer, held here so a sync waiter never depends on the bounded stores. */
  @volatile var record: Option[QueryRecord] = None

  /** The typed failure that ended the job, if it failed. */
  @volatile var failure: Option[(ErrorCode, String)] = None

  private var done      = false
  private var engineRan = false
  private val callbacks = scala.collection.mutable.ListBuffer.empty[Boolean => Unit]

  def settle(f: => Unit): Boolean =
    if settled.compareAndSet(false, true) then
      f
      true
    else false

  /** The attempt is over: the engine call returned or threw (`ran`), or it will never run. Once. */
  def finish(ran: Boolean): Unit =
    val cbs = synchronized {
      if done then Nil
      else
        done = true
        engineRan = ran
        callbacks.toList
    }
    cbs.foreach(cb =>
      try cb(ran)
      catch case scala.util.control.NonFatal(_) => ()
    )

  /** Runs `cb` when the attempt is over (at once if it already is). */
  def whenFinished(cb: Boolean => Unit): Unit =
    val now = synchronized {
      if done then Some(engineRan)
      else
        callbacks += cb
        None
    }
    now.foreach(cb)

/** Query, job, explain and evidence use cases over the ports. Routes only parse and delegate.
  *
  * Policies:
  *   - timeout: a sync query waits at most `constraints.timeoutMs` or `syncQueryTimeoutMs`, then
  *     answers 504 `upstream_timeout` and cancels the job; an async job is cancelled and marked
  *     failed after `asyncJobTimeoutMs` (or its `timeoutMs`); the deadline timer is cancelled when
  *     the job ends first;
  *   - at most `maxSyncWaits` requests may block waiting for sync queries; more are shed with 503
  *     `overloaded` (use `mode: async`), so sync waits can never take every request thread;
  *   - the job store never evicts a queued or running job: when it is full of them, a new query is
  *     shed with 503 `overloaded`; a sync waiter reads its own answer or failure from its attempt,
  *     so it never answers 500 because a bounded store evicted a record;
  *   - Idempotency-Key (human decision, Phase 10 repair 2): the key stays bound to the FIRST
  *     attempt until that attempt is settled, that is until its engine call has returned or thrown
  *     (even after a sync 504, which cannot stop the engine). A retry while it runs gets 409
  *     `idempotency_key_in_progress`; once it is settled, a retry replays its FINAL outcome: the
  *     answer (200), or its typed failure (for example 504 `upstream_timeout` or 502
  *     `downstream_failure`). An async key replays its 202 job reference. A key whose request never
  *     reached the engine (refused before a job existed, shed, or timed out while still queued) is
  *     released, so a retry runs normally;
  *   - retries: none at this layer for queries. A query is not idempotent downstream (model calls,
  *     audit writes); the Phase 9 runtime already retries model calls within `llmMaxAttempts` and
  *     store reads within `storage.retry.*`;
  *   - circuit breaker: an engine exception or error, a timeout of a job that was RUNNING, or an
  *     answer that abstains with `internal_error` or `audit_failed` is a downstream failure; other
  *     abstentions are answers. A job that timed out while still queued never reached the
  *     dependency and is not counted. Each attempt reports at most once ([[Attempt]]), and stale
  *     outcomes are ignored by the breaker's permit generations.
  */
final class QueryService(
    engine: QueryEngine,
    settings: ServiceSettings,
    jobs: JobStore,
    records: QueryRecordStore,
    idempotency: IdempotencyStore,
    val breaker: CircuitBreaker,
    metrics: Metrics,
    clock: Clock,
    pools: Pools,
    newQueryId: () => String = () => RandomIds.queryId(),
    newJobId: () => String = () => RandomIds.jobId()
):
  private val logger    = System.getLogger("scholarchain.services.query")
  val Scope             = "POST /v1/query"
  private val syncWaits = new Semaphore(settings.maxSyncWaits)

  val DownstreamFailureCodes: Set[String] =
    Set(AbstainCodes.InternalError, AbstainCodes.AuditFailed)

  private val KeyPattern = "[A-Za-z0-9._:-]{1,128}".r

  /** `Idempotency-Key`: absent, or exactly one safe token of 1..128 characters. */
  def idempotencyKey(values: List[String]): Either[ApiError, Option[String]] = values match
    case Nil                              => Right(None)
    case List(k) if KeyPattern.matches(k) => Right(Some(k))
    case _                                =>
      Left(
        ApiError(
          ErrorCode.InvalidRequest,
          "Idempotency-Key must be one token of 1..128 characters [A-Za-z0-9._:-]",
          ujson.Obj("field" -> "Idempotency-Key")
        )
      )

  private def overloaded(msg: String) = ApiError.withRetryAfter(ErrorCode.Overloaded, msg, 1)

  private def stored(r: Response): Option[StoredResponse] = r.body match
    case Body.Json(v) =>
      Some(StoredResponse(r.status, ujson.write(v), r.headers.filter(_._1 == "Location")))
    case _ => None

  /** The final outcome of a settled attempt, as the response a sync request gets. */
  private def finalOutcome(a: Attempt): Response =
    outcome(a).fold(
      e => Response(e.status, Body.Json(e.body(a.requestId, a.traceId)), Nil),
      identity
    )

  private def outcome(a: Attempt): Either[ApiError, Response] =
    a.record match
      case Some(rec) => Right(Response.json(200, QueryViews.query(rec)))
      case None      =>
        val (code, msg) =
          a.failure.getOrElse((ErrorCode.DownstreamFailure, "the query did not complete"))
        Left(ApiError(code, msg, ujson.Obj("queryId" -> a.job.queryId, "jobId" -> a.job.jobId)))

  def submit(
      req: QueryRequest,
      key: Option[String],
      requestId: String,
      traceId: String
  ): Either[ApiError, Response] =
    key match
      case None    => run(req, requestId, traceId)._1
      case Some(k) =>
        val fp                          = req.fingerprint
        def complete(r: Response): Unit =
          stored(r) match
            case Some(s) => idempotency.complete(Scope, k, fp, s, clock.nowMillis())
            case None    => idempotency.abandon(Scope, k, fp)
        idempotency.begin(Scope, k, fp, clock.nowMillis()) match
          case IdempotencyBegin.Replay(r) =>
            metrics.inc("scholarchain_idempotent_replays_total")
            Right(r.toResponse)
          case IdempotencyBegin.Conflict =>
            Left(
              ApiError(
                ErrorCode.IdempotencyConflict,
                "this Idempotency-Key was used with a different request"
              )
            )
          case IdempotencyBegin.InProgress =>
            Left(
              ApiError.withRetryAfter(
                ErrorCode.IdempotencyInProgress,
                "a request with this Idempotency-Key is still running",
                1
              )
            )
          case IdempotencyBegin.Full =>
            Left(overloaded("too many idempotent requests are in progress; retry later"))
          case IdempotencyBegin.Started =>
            var out: Either[ApiError, Response] = Left(ApiError(ErrorCode.Internal, "not run"))
            var attempt: Option[Attempt]        = None
            try
              val r = run(req, requestId, traceId)
              out = r._1
              attempt = r._2
            finally
              (attempt, out) match
                case (None, _) => idempotency.abandon(Scope, k, fp)
                case (Some(_), Right(r)) if req.mode == QueryMode.Async && r.status == 202 =>
                  complete(r)
                case (Some(a), _) =>
                  // held until the attempt is settled; then its final outcome is stored, or the
                  // key is released if the engine never ran
                  a.whenFinished(ran =>
                    if ran then complete(finalOutcome(a)) else idempotency.abandon(Scope, k, fp)
                  )
            out

  private def run(
      req: QueryRequest,
      requestId: String,
      traceId: String
  ): (Either[ApiError, Response], Option[Attempt]) =
    engine.readiness match
      case Left(_) =>
        (
          Left(ApiError.withRetryAfter(ErrorCode.NotReady, "the query engine is not ready", 30)),
          None
        )
      case Right(_) =>
        val waitSlot = req.mode == QueryMode.Sync
        if waitSlot && !syncWaits.tryAcquire() then
          metrics.inc("scholarchain_sync_waits_shed_total")
          (
            Left(overloaded("too many synchronous queries are waiting; retry or use mode async")),
            None
          )
        else
          try
            breaker.acquire() match
              case None =>
                metrics.inc("scholarchain_breaker_rejections_total", "dependency" -> breaker.name)
                (Left(breaker.refusal), None)
              case Some(permit) => start(req, permit, requestId, traceId)
          finally if waitSlot then syncWaits.release()

  private def start(
      req: QueryRequest,
      permit: BreakerPermit,
      requestId: String,
      traceId: String
  ): (Either[ApiError, Response], Option[Attempt]) =
    val qid = newQueryId()
    val job = Job(
      newJobId(),
      qid,
      req.mode.wire,
      JobState.Queued,
      "queued",
      clock.nowMillis(),
      None,
      None,
      None
    )
    if !jobs.put(job) then
      breaker.release(permit)
      metrics.inc("scholarchain_job_store_full_total")
      (Left(overloaded("the job store is full of unfinished jobs; retry later")), None)
    else
      val a                                = Attempt(job, permit, requestId, traceId)
      val fut: Either[ApiError, Future[?]] =
        try Right(pools.jobs.submit((() => execute(a, req)): Runnable))
        catch
          case _: RejectedExecutionException =>
            a.settle(breaker.release(permit))
            fail(a, ErrorCode.Overloaded, "the query workers are at capacity")
            a.finish(ran = false)
            Left(overloaded("the query workers are at capacity; retry later"))
      val out = fut.flatMap { f =>
        metrics.inc("scholarchain_queries_submitted_total", "mode" -> req.mode.wire)
        req.mode match
          case QueryMode.Async => accepted(a, f, req)
          case QueryMode.Sync  => await(a, f, req)
      }
      (out, Some(a))

  private def timeoutOf(req: QueryRequest): Long =
    req.timeoutMs.getOrElse(
      if req.mode == QueryMode.Sync then settings.syncQueryTimeoutMs else settings.asyncJobTimeoutMs
    )

  private def accepted(a: Attempt, f: Future[?], req: QueryRequest): Either[ApiError, Response] =
    val t     = timeoutOf(req)
    val timer = pools.scheduler.schedule(
      (() => if !f.isDone then timedOut(a, f, t)): Runnable,
      t,
      TimeUnit.MILLISECONDS
    )
    a.deadline = Some(timer)
    // the job may have finished before the timer was stored
    if jobs.get(a.job.jobId).forall(_.state.terminal) then timer.cancel(false)
    val current = jobs.get(a.job.jobId).getOrElse(a.job)
    Right(
      Response.json(202, QueryViews.job(current), "Location" -> s"/v1/jobs/${a.job.jobId}")
    )

  private def await(a: Attempt, f: Future[?], req: QueryRequest): Either[ApiError, Response] =
    val t = timeoutOf(req)
    try
      f.get(t, TimeUnit.MILLISECONDS)
      outcome(a)
    catch
      case _: ExecutionException => outcome(a)
      case _: TimeoutException   =>
        timedOut(a, f, t)
        Left(
          ApiError(
            ErrorCode.UpstreamTimeout,
            s"the query did not finish within $t ms",
            ujson.Obj(
              "queryId"   -> a.job.queryId,
              "jobId"     -> a.job.jobId,
              "timeoutMs" -> t.toDouble
            )
          )
        )
      case _: InterruptedException =>
        Thread.currentThread().interrupt()
        Left(ApiError(ErrorCode.DownstreamFailure, "the query did not complete"))

  /** Applies `f` to a job that is not terminal; the previous state when this call changed it. */
  private def transition(jobId: String)(f: Job => Job): Option[JobState] =
    var prev = Option.empty[JobState]
    jobs.update(jobId) { j =>
      if j.state.terminal then j
      else
        val n = f(j)
        if n != j then prev = Some(j.state)
        n
    }
    prev

  private def timedOut(a: Attempt, f: Future[?], t: Long): Unit =
    val msg  = s"the query did not finish within $t ms"
    val prev = transition(a.job.jobId)(
      _.copy(
        state = JobState.Failed,
        stage = "timed_out",
        finishedAtMs = Some(clock.nowMillis()),
        error = Some((ErrorCode.UpstreamTimeout, msg))
      )
    )
    prev.foreach { p =>
      a.failure = Some((ErrorCode.UpstreamTimeout, msg))
      f.cancel(true)
      metrics.inc("scholarchain_query_timeouts_total")
      // decided on the state the timeout replaced, atomically with the Queued -> Running step:
      // only a RUNNING job reached the dependency; a queued one gives its permit back and is over
      if p == JobState.Running then a.settle(breaker.onFailure(a.permit))
      else
        a.settle(breaker.release(a.permit))
        a.finish(ran = false)
    }

  private def fail(a: Attempt, code: ErrorCode, msg: String): Boolean =
    val changed = transition(a.job.jobId)(
      _.copy(
        state = JobState.Failed,
        stage = "failed",
        finishedAtMs = Some(clock.nowMillis()),
        error = Some((code, msg))
      )
    ).isDefined
    if changed then a.failure = Some((code, msg))
    changed

  private def cancelDeadline(a: Attempt): Unit = a.deadline.foreach(_.cancel(false))

  /** Runs on a query worker. Every outcome, including an InterruptedException or a fatal error from
    * the engine, is resolved in `finally`: the job ends, the permit is settled, the attempt is
    * finished (which releases or completes its Idempotency-Key).
    */
  private def execute(a: Attempt, req: QueryRequest): Unit =
    val running = transition(a.job.jobId)(j =>
      if j.state == JobState.Queued then
        j.copy(
          state = JobState.Running,
          stage = "graph_rag_workflow",
          startedAtMs = Some(clock.nowMillis())
        )
      else j
    ).isDefined
    if !running then
      a.settle(breaker.release(a.permit))
      a.finish(ran = false)
    else
      var answer: RagAnswer = null
      var why               = "the query workflow failed"
      try
        answer = engine.answer(req.question, a.job.queryId)
        if answer == null then why = "the query workflow returned no answer"
      catch
        case scala.util.control.NonFatal(e) =>
          logger.log(
            System.Logger.Level.WARNING,
            s"requestId=${a.requestId} queryId=${a.job.queryId} engine failed: ${e.getClass.getName}"
          )
      finally
        try
          if answer != null then
            val rec =
              QueryRecord(
                a.job.queryId,
                a.requestId,
                a.traceId,
                clock.nowMillis(),
                answer,
                req.question
              )
            records.put(rec)
            val done = transition(a.job.jobId)(
              _.copy(
                state = JobState.Succeeded,
                stage = "completed",
                finishedAtMs = Some(clock.nowMillis())
              )
            ).isDefined
            if done then
              a.record = Some(rec)
              cancelDeadline(a)
              a.settle {
                record(answer)
                if answer.abstentions.exists(x => DownstreamFailureCodes.contains(x.code)) then
                  breaker.onFailure(a.permit)
                else breaker.onSuccess(a.permit)
              }
            // a job that timed out meanwhile keeps its timeout; its late answer is not published,
            // not counted in metrics and not reported to the breaker
            else records.remove(a.job.queryId)
          else if fail(a, ErrorCode.DownstreamFailure, why) then
            cancelDeadline(a)
            metrics.inc("scholarchain_query_engine_failures_total")
            a.settle(breaker.onFailure(a.permit))
        finally a.finish(ran = true)

  /** Outcome metrics. The runtime's latency is a duration only when it is >= 0; `-1` (the clock
    * failed) is counted separately and never observed as a duration (gate condition 3).
    */
  private def record(a: RagAnswer): Unit =
    metrics.inc("scholarchain_query_answers_total", "status" -> a.status.wire)
    a.abstentions.foreach(x =>
      metrics.inc("scholarchain_query_abstentions_total", "code" -> x.code)
    )
    if !metrics.observeMillis("scholarchain_query_runtime_latency_ms", a.latencyMs) then
      metrics.inc("scholarchain_query_clock_failures_total")

  def job(jobId: String): Either[ApiError, Response] =
    validJobId(jobId)
      .flatMap(id => jobs.get(id).toRight(ApiError(ErrorCode.JobNotFound, "no such job")))
      .map(j => Response.json(200, QueryViews.job(j)))

  def jobResult(jobId: String): Either[ApiError, Response] =
    for
      id  <- validJobId(jobId)
      j   <- jobs.get(id).toRight(ApiError(ErrorCode.JobNotFound, "no such job"))
      rec <- j.state match
        case JobState.Succeeded =>
          records
            .get(j.queryId)
            .toRight(ApiError(ErrorCode.QueryNotFound, "the result is no longer retained"))
        case JobState.Failed =>
          val (c, m) = j.error.getOrElse((ErrorCode.Internal, "the query did not complete"))
          Left(
            ApiError(
              ErrorCode.JobFailed,
              "the job failed",
              ujson.Obj("jobId" -> j.jobId, "errorCode" -> c.wire, "errorMessage" -> m)
            )
          )
        case s =>
          Left(
            ApiError.withRetryAfter(ErrorCode.JobNotReady, s"the job is ${s.wire}", 1)
          )
    yield Response.json(200, QueryViews.query(rec))

  def explain(queryId: String): Either[ApiError, Response] =
    for
      id  <- validQueryId(queryId)
      rec <- records.get(id) match
        case Some(r) => Right(r)
        case None    =>
          jobs.byQuery(id) match
            case Some(j) if !j.state.terminal =>
              Left(
                ApiError.withRetryAfter(ErrorCode.JobNotReady, s"the query is ${j.state.wire}", 1)
              )
            case _ => Left(ApiError(ErrorCode.QueryNotFound, "no such query"))
    yield Response.json(200, QueryViews.explain(rec))

  def evidence(evidenceId: String): Either[ApiError, Response] =
    QueryViews.parseEvidenceId(evidenceId) match
      case None =>
        Left(
          ApiError(
            ErrorCode.InvalidId,
            "evidenceId must look like q-<32 hex>.G<n> or q-<32 hex>.S<n>",
            ujson.Obj("field" -> "evidenceId")
          )
        )
      case Some((qid, local)) =>
        records
          .get(qid)
          .flatMap(QueryViews.evidence(_, local))
          .map(Response.json(200, _))
          .toRight(ApiError(ErrorCode.EvidenceNotFound, "no such evidence"))

  private def validJobId(id: String): Either[ApiError, String] =
    Either.cond(
      RandomIds.JobIdPattern.matches(id),
      id,
      ApiError(
        ErrorCode.InvalidId,
        "jobId must look like job-<32 hex>",
        ujson.Obj("field" -> "jobId")
      )
    )

  private def validQueryId(id: String): Either[ApiError, String] =
    Either.cond(
      RandomIds.QueryIdPattern.matches(id),
      id,
      ApiError(
        ErrorCode.InvalidId,
        "queryId must look like q-<32 hex>",
        ujson.Obj("field" -> "queryId")
      )
    )

  def readiness: Either[String, Unit] =
    engine.readiness.flatMap(_ =>
      Either.cond(breaker.effectiveState != "open", (), s"${breaker.name} circuit is open")
    )
