package scholarchain.services

import scala.collection.mutable
import scholarchain.rag.RagAnswer

/** A response kept for an idempotent replay: status, compact JSON body and the headers that matter
  * to the client (`Location`).
  */
final case class StoredResponse(status: Int, body: String, headers: List[(String, String)]):
  def toResponse: Response =
    Response(status, Body.Json(ujson.read(body)), headers :+ ("Idempotent-Replayed" -> "true"))

enum IdempotencyBegin:
  /** First use of the key: the caller now owns it and must `complete` or `abandon` it. */
  case Started

  /** The same key with the same request already completed: replay the stored response. */
  case Replay(response: StoredResponse)

  /** The same key with a DIFFERENT request. */
  case Conflict

  /** The same key with the same request is still running. */
  case InProgress

  /** The store is full of requests that are still running: nothing may be evicted. */
  case Full

/** Port: idempotency records for POST operations, keyed by (scope, key). The production store would
  * be the DynamoDB QuerySession table (storage-engineer); this phase uses the in-memory store.
  */
trait IdempotencyStore:
  def begin(scope: String, key: String, fingerprint: String, nowMs: Long): IdempotencyBegin
  def complete(
      scope: String,
      key: String,
      fingerprint: String,
      r: StoredResponse,
      nowMs: Long
  ): Unit
  def abandon(scope: String, key: String, fingerprint: String): Unit

/** Bounded in-memory [[IdempotencyStore]]: at most `maxKeys` records, each kept for `ttlMs` after
  * it was created. Thread-safe.
  *
  *   - records are kept in creation order, so expiry walks from the oldest and stops at the first
  *     record that has not expired (no full scan under the lock);
  *   - when full, the oldest COMPLETED record is evicted; an in-progress record is never evicted
  *     (that would let a concurrent retry run the request twice): if every record is in progress,
  *     [[IdempotencyBegin.Full]] is returned and the caller sheds the request (503).
  */
final class InMemoryIdempotencyStore(maxKeys: Int, ttlMs: Long) extends IdempotencyStore:
  private final case class Rec(
      fingerprint: String,
      createdMs: Long,
      response: Option[StoredResponse]
  )
  private val recs = mutable.LinkedHashMap.empty[(String, String), Rec]

  private def expire(now: Long): Unit =
    while recs.nonEmpty && now - recs.head._2.createdMs >= ttlMs do recs.remove(recs.head._1)

  def begin(scope: String, key: String, fingerprint: String, nowMs: Long): IdempotencyBegin =
    synchronized {
      expire(nowMs)
      recs.get((scope, key)) match
        case Some(r) if r.fingerprint != fingerprint => IdempotencyBegin.Conflict
        case Some(Rec(_, _, Some(resp)))             => IdempotencyBegin.Replay(resp)
        case Some(_)                                 => IdempotencyBegin.InProgress
        case None                                    =>
          val room =
            recs.size < maxKeys || (recs.find(_._2.response.isDefined) match
              case Some((k, _)) =>
                recs.remove(k)
                true
              case None => false)
          if !room then IdempotencyBegin.Full
          else
            recs((scope, key)) = Rec(fingerprint, nowMs, None)
            IdempotencyBegin.Started
    }

  def inProgressCount: Int = synchronized(recs.values.count(_.response.isEmpty))

  def complete(
      scope: String,
      key: String,
      fingerprint: String,
      r: StoredResponse,
      nowMs: Long
  ): Unit = synchronized {
    recs.get((scope, key)).filter(_.fingerprint == fingerprint).foreach { old =>
      recs((scope, key)) = old.copy(response = Some(r))
    }
  }

  def abandon(scope: String, key: String, fingerprint: String): Unit = synchronized {
    if recs.get((scope, key)).exists(r => r.fingerprint == fingerprint && r.response.isEmpty) then
      recs.remove((scope, key))
  }

enum JobState(val wire: String):
  case Queued    extends JobState("queued")
  case Running   extends JobState("running")
  case Succeeded extends JobState("succeeded")
  case Failed    extends JobState("failed")

  def terminal: Boolean = this == Succeeded || this == Failed

/** One query job (sync or async). `stage` is coarse: the Phase 9 workflow runs as one unit and
  * reports its executed stages only when it ends (see the explain view).
  */
final case class Job(
    jobId: String,
    queryId: String,
    mode: String,
    state: JobState,
    stage: String,
    createdAtMs: Long,
    startedAtMs: Option[Long],
    finishedAtMs: Option[Long],
    error: Option[(ErrorCode, String)]
)

/** Port: job records. */
trait JobStore:
  /** Stores a new job; false when the store is full of jobs that are not finished (a queued or
    * running job is never evicted).
    */
  def put(job: Job): Boolean
  def get(jobId: String): Option[Job]
  def byQuery(queryId: String): Option[Job]

  /** Applies `f` atomically and returns the new job (None if unknown). */
  def update(jobId: String)(f: Job => Job): Option[Job]
  def countByState: Map[JobState, Int]

final class InMemoryJobStore(maxJobs: Int) extends JobStore:
  private val jobs           = mutable.LinkedHashMap.empty[String, Job]
  private val byQ            = mutable.HashMap.empty[String, String]
  def put(job: Job): Boolean = synchronized {
    // evict the oldest FINISHED job; a queued or running job is never evicted
    val room = jobs.size < maxJobs || (jobs.find(_._2.state.terminal) match
      case Some((id, old)) =>
        jobs.remove(id)
        byQ.remove(old.queryId)
        true
      case None => false)
    if room then
      jobs(job.jobId) = job
      byQ(job.queryId) = job.jobId
    room
  }
  def get(jobId: String): Option[Job]       = synchronized(jobs.get(jobId))
  def byQuery(queryId: String): Option[Job] = synchronized(byQ.get(queryId).flatMap(jobs.get))
  def update(jobId: String)(f: Job => Job): Option[Job] = synchronized {
    jobs.get(jobId).map { j =>
      val n = f(j)
      jobs(jobId) = n
      n
    }
  }
  def countByState: Map[JobState, Int] = synchronized {
    JobState.values.map(s => s -> jobs.values.count(_.state == s)).toMap
  }

/** A finished query: the Phase 9 answer as the runtime returned it, kept for the job result,
  * evidence and explain views. It is never returned as is: every view goes through [[QueryViews]].
  */
final case class QueryRecord(
    queryId: String,
    requestId: String,
    traceId: String,
    createdAtMs: Long,
    answer: RagAnswer,
    question: String
)

/** Port: finished query records. */
trait QueryRecordStore:
  def put(r: QueryRecord): Unit
  def get(queryId: String): Option[QueryRecord]
  def remove(queryId: String): Unit

final class InMemoryQueryRecordStore(maxRecords: Int) extends QueryRecordStore:
  private val recs              = mutable.LinkedHashMap.empty[String, QueryRecord]
  def put(r: QueryRecord): Unit = synchronized {
    while recs.size >= maxRecords do recs.remove(recs.head._1)
    recs(r.queryId) = r
  }
  def get(queryId: String): Option[QueryRecord] = synchronized(recs.get(queryId))
  def remove(queryId: String): Unit             = synchronized(recs.remove(queryId))
