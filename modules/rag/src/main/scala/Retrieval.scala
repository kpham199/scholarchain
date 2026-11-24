package scholarchain.rag

import java.nio.charset.StandardCharsets.UTF_8
import scholarchain.core.*
import scholarchain.core.GraphIds.*
import scholarchain.storage.*

/** A semantic lookup. `kinds` selects the indexes; `window` and `entityIds` narrow the hits. */
final case class SemanticQuery(
    text: String,
    kinds: List[DocKind],
    window: Option[String],
    entityIds: List[String],
    topK: Int
):
  def errors: List[String] =
    List(
      Option.when(text == null || text.isBlank)("query text is blank"),
      Option.when(kinds.isEmpty)("no document kinds"),
      Option.when(topK < 1 || topK > Retrieval.MaxRank)(s"topK must be 1..${Retrieval.MaxRank}")
    ).flatten ++ window.toList.flatMap(w => WindowLabel.parse(w).left.getOrElse(Nil).map(_.message))

/** Why a store hit was not used. Every hit is re-checked here even though the store was asked to
  * filter: a filter is a request to the store, not a guarantee.
  */
final case class HitRejection(index: String, key: String, reason: String)

final case class RetrievalResult(
    descriptions: List[SemanticDescription],
    rejections: List[HitRejection],
    provenance: Map[String, String]
)

/** Pure parts of semantic retrieval: the store filter and the hit checks. */
object Retrieval:
  val MaxRank = 999999

  /** `vector:<index>:rank-<6 digits>`; padded so that string order is rank order. */
  def step(index: String, rank: Int): String = f"vector:$index:rank-$rank%06d"

  /** S3 Vectors metadata filter. The operator syntax (`$and`, `$eq`, `$in`) is UNVERIFIED against
    * AWS documentation (aws-docs was not available in Phase 7); [[accept]] re-checks every
    * condition, so a store that ignores the filter cannot widen the result.
    */
  def filter(kinds: List[DocKind], q: SemanticQuery, ev: EmbeddingVersion): ujson.Value =
    def eq(k: String, v: String)        = ujson.Obj(k -> ujson.Obj("$eq" -> v))
    def in(k: String, vs: List[String]) = ujson.Obj(k -> ujson.Obj("$in" -> ujson.Arr.from(vs)))
    val ws                              = kinds.map(_.wire).distinct.sorted
    val conds                           = List(
      Some(if ws.size == 1 then eq(RagVectorMetadata.Kind, ws.head)
      else in(RagVectorMetadata.Kind, ws)),
      Some(eq(RagVectorMetadata.EmbeddingModel, ev.label)),
      q.window.map(eq(RagVectorMetadata.Window, _)),
      Option.when(q.entityIds.nonEmpty)(
        in(RagVectorMetadata.EntityId, q.entityIds.distinct.sorted(using IdOrder))
      )
    ).flatten
    ujson.Obj("$and" -> ujson.Arr.from(conds))

  private def str(md: Map[String, ujson.Value], k: String): Option[String] =
    md.get(k).collect { case ujson.Str(s) => s }

  private def strs(md: Map[String, ujson.Value], k: String): Option[List[String]] =
    md.get(k).collect {
      case ujson.Arr(xs) if xs.forall(_.isInstanceOf[ujson.Str]) => xs.map(_.str).toList
    }

  /** Checks one hit and loads its text and its full-evidence record. `fetch(s3Key)` returns the
    * stored bytes, if any.
    *
    *   - the key must be in the rag namespace (F2) and agree with the kind, entity and window in
    *     the metadata (F7);
    *   - kind, embedding model, window and entity must be what the query asked for;
    *   - the text must be at the S3 location derived from the key and hash to `textSha256`;
    *   - the record at `docRecord` must be at the location derived from the key, hash to the
    *     SHA-256 in its file name, and repeat the metadata exactly; its evidence IDs must be
    *     distinct and number `evidenceTotal` (TE-7); its provenance is returned (F3);
    *   - the metadata has only [[RagVectorMetadata.AllKeys]] (TE-6);
    *   - the distance, if present, is a finite number >= 0 (TE-5);
    *   - an abstract chunk's key is the ChunkId of the loaded text and the record's chunk
    *     provenance (TE-2).
    */
  def accept(
      index: String,
      hit: VectorHit,
      kinds: List[DocKind],
      q: SemanticQuery,
      ev: EmbeddingVersion,
      indexes: VectorIndexes,
      keys: S3Keys,
      fetch: String => Either[String, Option[Array[Byte]]]
  ): Either[HitRejection, SemanticDescription] =
    def no(reason: String) = Left(HitRejection(index, hit.key, reason))
    val md                 = hit.metadata
    def load(what: String, k: String, sha: String): Either[HitRejection, Array[Byte]] =
      fetch(k) match
        case Left(f)                                       => no(s"$what fetch failed: $f")
        case Right(None)                                   => no(s"$what object missing")
        case Right(Some(b)) if Hashing.sha256Hex(b) == sha => Right(b)
        case Right(Some(_)) if what == "text"              => no("text does not match textSha256")
        case Right(Some(_)) => no(s"$what does not match its SHA-256")
    for
      subject <- RagKeys.parse(hit.key).left.map(e => HitRejection(index, hit.key, e)).map(_._2)
      _       <- md.keySet.diff(RagVectorMetadata.AllKeys.toSet).toList.sorted match
        case Nil   => Right(())
        case extra => no(s"metadata keys outside the rag schema: ${extra.mkString(", ")}")
      _ <- hit.distance match
        case Some(d) if d.isNaN || d.isInfinite || d < 0 =>
          no(s"distance $d is not a finite number >= 0")
        case _ => Right(())
      kind <- str(md, RagVectorMetadata.Kind).flatMap(DocKind.fromWire) match
        case Some(k) if kinds.contains(k) && k.index.indexName(indexes) == index => Right(k)
        case other => no(s"kind $other not requested")
      _ <- str(md, RagVectorMetadata.EmbeddingModel) match
        case Some(l) if l == ev.label => Right(())
        case other                    => no(s"embedding model $other is not ${ev.label}")
      window = str(md, RagVectorMetadata.Window)
      _ <- q.window match
        case Some(w) if !window.contains(w) => no(s"window $window is not $w")
        case _                              => Right(())
      entity <- str(md, RagVectorMetadata.EntityId).toRight(
        HitRejection(index, hit.key, "no entityId")
      )
      _ <-
        if q.entityIds.nonEmpty && !q.entityIds.contains(entity) then
          no(s"entity $entity not requested")
        else Right(())
      _ <- RagKeys.errors(hit.key, kind, entity, window) match
        case Nil => Right(())
        case es  => no(s"vector key does not match its metadata: ${es.mkString("; ")}")
      template <- str(md, RagVectorMetadata.Template)
        .filter(Validation.token("template", _).isEmpty)
        .toRight(HitRejection(index, hit.key, "no template"))
      runId <- str(md, VectorMetadata.RunId)
        .filter(Ids.RunId.parse(_).isRight)
        .toRight(HitRejection(index, hit.key, "no runId"))
      evidence <- strs(md, RagVectorMetadata.EvidenceIds) match
        case Some(xs)
            if xs.nonEmpty && xs.size <= EvidenceCap.Max &&
              xs.forall(EvidenceId.parse(_).isRight) =>
          Right(xs)
        case other => no(s"evidence IDs missing, malformed or over the cap: $other")
      sha <- str(md, VectorMetadata.TextSha256)
        .filter(_.matches("[0-9a-f]{64}"))
        .toRight(HitRejection(index, hit.key, "no textSha256"))
      textKey <- str(md, VectorMetadata.TextKey) match
        case Some(k) if k == keys.semanticText(index, hit.key, sha) => Right(k)
        case other => no(s"textKey $other is not the semantic-context location of this vector")
      recordKey <- str(md, RagVectorMetadata.DocRecord) match
        case Some(k)
            if RagKeys
              .shaOf(k)
              .exists(h => k == keys.semanticText(index, RagKeys.recordRef(hit.key), h)) =>
          Right(k)
        case other => no(s"docRecord $other is not the record location of this vector")
      bytes    <- load("text", textKey, sha)
      recBytes <- load("record", recordKey, RagKeys.shaOf(recordKey).get)
      rec      <- DocRecord
        .parse(new String(recBytes, UTF_8))
        .left
        .map(e => HitRejection(index, hit.key, e))
      _ <- List(
        Option.when(rec.vectorKey != hit.key)("vectorKey"),
        Option.when(rec.index != index)("index"),
        Option.when(rec.kind != kind.wire)("kind"),
        Option.when(rec.entityId != entity)("entityId"),
        Option.when(rec.window != window)("window"),
        Option.when(rec.template != template)("template"),
        Option.when(rec.textSha256 != sha)("textSha256"),
        Option.when(rec.embeddingModel != ev.label)("embeddingModel"),
        Option.when(rec.runId != runId)("runId"),
        Option.when(rec.evidenceTotal != rec.evidenceIds.size)("evidenceTotal"),
        Option.when(rec.evidenceIds.distinct.size != rec.evidenceIds.size)(
          "evidenceIds (duplicates)"
        ),
        Option.when(!evidence.toSet.subsetOf(rec.evidenceIds.toSet))("evidenceIds")
      ).flatten match
        case Nil => Right(())
        case fs  => no(s"record disagrees with metadata: ${fs.mkString(", ")}")
      text = new String(bytes, UTF_8)
      _ <-
        if kind != DocKind.AbstractChunk then Right(())
        else
          RagKeys.chunkKeyErrors(subject, entity, template, text, rec.provenance) match
            case Nil => Right(())
            case es  => no(s"vector key does not match its chunk: ${es.mkString("; ")}")
    yield SemanticDescription(
      hit.key,
      kind,
      entity,
      window,
      text,
      sha,
      evidence.distinct.sorted(using IdOrder),
      "",
      hit.distance,
      template,
      runId,
      rec.evidenceTotal,
      recordKey,
      rec.provenance ++ Map(
        "evidence.recordKey" -> recordKey,
        "evidence.recordUri" -> keys.s3Uri(recordKey)
      )
    )

  /** Store order is not trusted: hits are ordered by distance (missing last), then key. */
  def rank(hits: List[VectorHit]): List[VectorHit] =
    hits.sortBy(h => (h.distance.getOrElse(Double.PositiveInfinity), h.key))(using
      Ordering.Tuple2(Ordering.Double.TotalOrdering, IdOrder)
    )

  /** One hit per vector key (TE-4), on ranked hits. If every copy of a key carries the same
    * metadata, the first (best-ranked) copy is kept and each extra copy is a recorded rejection; if
    * the copies disagree, all of them are rejected. Runs before acceptance and numbering, so a
    * duplicate can never take a second retrieval step.
    */
  def dedupe(index: String, ranked: List[VectorHit]): (List[VectorHit], List[HitRejection]) =
    val byKey = ranked.groupBy(_.key)
    val kept  = List.newBuilder[VectorHit]
    val out   = List.newBuilder[HitRejection]
    val seen  = scala.collection.mutable.Set.empty[String]
    ranked.foreach { h =>
      val copies = byKey(h.key)
      if copies.size == 1 then kept += h
      else if copies.map(_.metadata).distinct.size > 1 then
        out += HitRejection(index, h.key, "duplicate hits of one key with different metadata")
      else if seen.add(h.key) then kept += h
      else out += HitRejection(index, h.key, "duplicate hit of a key already returned")
    }
    (kept.result(), out.result())

/** Bounded, jittered retries of the semantic-retrieval store calls ([[RetrievalRetryPolicy]]).
  * Reuses the storage failure classification ([[StoreFailure.isRetryable]]), the storage
  * [[Sleeper]], [[Jitter]] and [[Clock]] ports and the full-jitter exponential formula of storage
  * [[Retry]] with `storage.retry.baseBackoffMs`. Storage [[Retry]] itself is not used: it has no
  * backoff cap and no deadline (Phase 11 C-F6, storage-engineer), so this class adds both.
  */
final class RetrievalRetry(
    policy: RetrievalRetryPolicy,
    storage: RetrySettings,
    sleeper: Sleeper,
    jitter: Jitter,
    clock: Clock
):
  require(policy.errors.isEmpty, policy.errors.mkString("; "))
  require(storage.maxAttempts >= 1 && storage.baseBackoffMs >= 1, "retry settings must be >= 1")

  val maxAttempts: Int = math.min(policy.maxAttempts, storage.maxAttempts)

  /** Upper bound of the sleep before retry `n` (1-based): never above `maxBackoffMs`. */
  def ceilingMillis(n: Int): Long =
    val shift = math.min(math.max(n - 1, 0), 30)
    math.min(policy.maxBackoffMs, storage.baseBackoffMs.toLong << shift)

  def delayMillis(n: Int): Long =
    val j = jitter.next()
    val c = if j.isNaN then 0.0 else math.max(0.0, math.min(j, 1.0))
    (c * ceilingMillis(n).toDouble).toLong

  /** The shared sleep budget of one retrieval. */
  final class Budget(deadlineAtMs: Option[Long]):
    private var slept                                  = 0L
    private var retried                                = 0
    def sleptMillis: Long                              = slept
    def retries: Int                                   = retried
    private[RetrievalRetry] def take(d: Long): Boolean =
      val ok = slept + d <= policy.maxTotalDelayMs &&
        deadlineAtMs.forall(dl => clock.nowMillis() + d < dl)
      if ok then
        slept += d
        retried += 1
      ok

  def budget(deadlineAtMs: Option[Long]): Budget = Budget(deadlineAtMs)

  def run[A](b: Budget)(call: => Either[StoreFailure, A]): Either[StoreFailure, A] =
    @annotation.tailrec
    def loop(attempt: Int): Either[StoreFailure, A] =
      call match
        case Left(f) if f != null && f.isRetryable && attempt < maxAttempts =>
          val d = delayMillis(attempt)
          if b.take(d) then
            sleeper.sleep(d)
            loop(attempt + 1)
          else Left(f)
        case other => other
    loop(1)

/** Semantic retrieval over the configured indexes. Index names, the vector bucket, the model ID and
  * the dimensions come only from [[StorageSettings]] (config). Retrieval parameters, the retry
  * policy and the embedding version are returned as provenance with every result.
  *
  * Every store call (query embedding, vector query, S3 text and record reads) runs inside one
  * [[RetrievalRetry]] budget per retrieval (Phase 11 D2, D3): a transient throttle or timeout is
  * retried a bounded number of times with jitter; a fatal failure is never retried.
  */
final class SemanticRetriever(
    settings: StorageSettings,
    vectors: VectorStore,
    objects: ObjectStore,
    embedder: Embedder,
    retryPolicy: RetrievalRetryPolicy = RetrievalRetryPolicy.default,
    sleeper: Sleeper = Sleeper.thread,
    jitter: Jitter = Jitter.random(),
    clock: Clock = Clock.system
):
  private val keys  = S3Keys(settings.s3)
  private val retry = RetrievalRetry(retryPolicy, settings.retry, sleeper, jitter, clock)

  def retrieve(q: SemanticQuery): Either[List[String], RetrievalResult] = retrieve(q, None)

  /** `deadlineAtMs` (on this retriever's clock): no retry sleep may end at or after it. */
  def retrieve(
      q: SemanticQuery,
      deadlineAtMs: Option[Long]
  ): Either[List[String], RetrievalResult] =
    val budget = retry.budget(deadlineAtMs)
    for
      _  <- if q.errors.isEmpty then Right(()) else Left(q.errors)
      ev <- EmbeddingVersion.resolve(settings.vectors, embedder)
      qv <- retry
        .run(budget)(embedder.embed(List(q.text)))
        .left
        .map(f => List(s"query embedding failed: ${f.message}"))
      v <- qv match
        case Seq(v) if v.size == ev.dimensions && v.forall(x => !x.isNaN && !x.isInfinite) =>
          Right(v)
        case other => Left(List(s"query embedding has the wrong shape (${other.map(_.size)})"))
      perIndex = q.kinds.distinct.groupBy(_.index).toList.sortBy(_._1.ordinal)
      results <- perIndex.foldLeft[Either[List[String], List[
        (String, List[VectorHit], List[DocKind], ujson.Value)
      ]]](
        Right(Nil)
      ) { case (acc, (kind, ks)) =>
        acc.flatMap { done =>
          val index = kind.indexName(settings.vectors.indexes)
          val f     = Retrieval.filter(ks, q, ev)
          retry
            .run(budget)(vectors.query(settings.vectors.bucket, index, v, q.topK, Some(f)))
            .left
            .map(e => List(s"query of $index failed: ${e.message}"))
            .map(hits => done :+ ((index, hits, ks, f)))
        }
      }
    yield
      val fetch = (k: String) =>
        retry.run(budget)(objects.get(settings.s3.dataBucket, k)).left.map(_.message)
      val checked = results.map { (index, hits, ks, _) =>
        val (unique, dups) = Retrieval.dedupe(index, Retrieval.rank(hits).take(q.topK))
        val outcomes       = unique
          .map(h => Retrieval.accept(index, h, ks, q, ev, settings.vectors.indexes, keys, fetch))
        val ok = outcomes
          .collect { case Right(d) => d }
          .zipWithIndex
          .map((d, i) => d.copy(retrievalStep = Retrieval.step(index, i + 1)))
        (ok, outcomes.collect { case Left(r) => r } ++ dups)
      }
      RetrievalResult(
        checked.flatMap(_._1),
        checked.flatMap(_._2),
        Map(
          "retrieval.embeddingModelId"      -> ev.modelId,
          "retrieval.embeddingModelVersion" -> ev.modelVersion,
          "retrieval.embeddingDimensions"   -> ev.dimensions.toString,
          "retrieval.topK"                  -> q.topK.toString,
          "retrieval.vectorBucket"          -> settings.vectors.bucket,
          "retrieval.kinds"                 -> q.kinds.map(_.wire).distinct.sorted.mkString(","),
          "retrieval.window"                -> q.window.getOrElse(""),
          "retrieval.entityIds" -> q.entityIds.distinct.sorted(using IdOrder).mkString(","),
          "retrieval.indexes"   -> results.map(_._1).mkString(","),
          "retrieval.filters" -> results.map((i, _, _, f) => s"$i=${ujson.write(f)}").mkString(";"),
          "retrieval.contextFormat"         -> SemanticContext.Format,
          "retrieval.retry.attemptsPerCall" -> retry.maxAttempts.toString,
          "retrieval.retry.baseBackoffMs"   -> settings.retry.baseBackoffMs.toString,
          "retrieval.retry.retries"         -> budget.retries.toString,
          "retrieval.retry.sleptMs"         -> budget.sleptMillis.toString
        ) ++ retryPolicy.asProvenance
      )
