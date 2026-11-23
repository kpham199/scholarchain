package scholarchain.storage

import java.nio.charset.StandardCharsets.UTF_8
import scholarchain.core.*
import scholarchain.core.GraphIds.*
import scholarchain.core.Ids.*

/** The five S3 Vectors indexes. Names come only from `storage.vectorIndexes.*`. */
enum VectorIndexKind:
  case ResearcherProfile, CollaborationCommunity, PaperAbstract, CollaborationPath,
    TopicInstitutionSummary

  def indexName(v: VectorIndexes): String = this match
    case ResearcherProfile       => v.researcherProfile
    case CollaborationCommunity  => v.collaborationCommunity
    case PaperAbstract           => v.paperAbstract
    case CollaborationPath       => v.collaborationPath
    case TopicInstitutionSummary => v.topicInstitutionSummary

object VectorIndexKind:
  /** Summary kind of the Spark `summaries` export to its index. PaperAbstract and
    * TopicInstitutionSummary have no exported source yet (recorded gap).
    */
  def forSummary(k: SummaryKind): VectorIndexKind = k match
    case SummaryKind.Researcher => ResearcherProfile
    case SummaryKind.Community  => CollaborationCommunity
    case SummaryKind.Path       => CollaborationPath

/** Vector metadata value. */
enum MetaValue:
  case MStr(v: String)
  case MNum(v: Double)
  case MBool(v: Boolean)
  case MStrList(v: List[String])

  def json: ujson.Value = this match
    case MStr(v)     => ujson.Str(v)
    case MNum(v)     => ujson.Num(v)
    case MBool(v)    => ujson.Bool(v)
    case MStrList(v) => ujson.Arr.from(v.map(ujson.Str(_)))

final case class VectorRecord(key: String, data: Vector[Float], metadata: Map[String, MetaValue])

final case class VectorHit(
    key: String,
    distance: Option[Double],
    metadata: Map[String, ujson.Value]
)

/** Port: one vector bucket and its indexes. Puts are upserts by key (decision 4); there is no
  * delete.
  */
trait VectorStore:
  def putVectors(
      bucket: String,
      index: String,
      vectors: Seq[VectorRecord]
  ): Either[StoreFailure, Unit]
  def query(
      bucket: String,
      index: String,
      vector: Vector[Float],
      topK: Int,
      filter: Option[ujson.Value]
  ): Either[StoreFailure, List[VectorHit]]

/** Port: text embedding. No Bedrock adapter exists (decision 2); tests use a deterministic local
  * fake. `modelId` and `dimensions` must equal `models.embeddingModelId` and
  * `models.embeddingDimensions`.
  */
trait Embedder:
  def modelId: String
  def modelVersion: String
  def dimensions: Int
  def embed(texts: Seq[String]): Either[StoreFailure, Seq[Vector[Float]]]

/** S3 Vectors bounds. Every value is UNVERIFIED: the aws-docs MCP failed to connect this session
  * and no current AWS documentation was retrieved. They are deliberately conservative pre-checks;
  * the batch size itself comes from `storage.vectorWriteBatchSize`.
  */
object S3VectorsLimits:
  /** UNVERIFIED: total metadata per vector. */
  val MaxMetadataBytesUnverified: Int = 40 * 1024

  /** UNVERIFIED: filterable metadata per vector. */
  val MaxFilterableMetadataBytesUnverified: Int = 2 * 1024

  /** UNVERIFIED: metadata keys per vector. */
  val MaxMetadataKeysUnverified: Int = 10

  /** UNVERIFIED: dimension range of an index. */
  val MinDimensionUnverified: Int = 1
  val MaxDimensionUnverified: Int = 4096

  /** UNVERIFIED: vector key length. */
  val MaxKeyLengthUnverified: Int = 1024

/** Metadata schema of the summary-backed indexes (researcher profile, collaboration community,
  * collaboration path). Long text is never metadata: the text lives in ordinary S3 under the
  * semantic-context prefix, and metadata carries its key and SHA-256.
  */
object VectorMetadata:
  val TextKey    = "textKey"
  val TextSha256 = "textSha256"
  val RunId      = "runId"

  /** Keys that should be configured as non-filterable on each index (Terraform, infra-engineer). */
  val NonFilterable: Set[String] = Set(TextKey, TextSha256, RunId, "evidenceIds")

  def byteSize(m: Map[String, MetaValue]): Int =
    ujson
      .write(ujson.Obj.from(m.toSeq.sortBy(_._1).map((k, v) => k -> v.json)))
      .getBytes(UTF_8)
      .length

  /** Errors for metadata that would break the bounds or carry long text. */
  def errors(m: Map[String, MetaValue], text: String, textColumn: String): List[String] =
    val filterable = m.filterNot((k, _) => NonFilterable.contains(k))
    List(
      Option.when(m.contains(textColumn))(s"metadata must not contain the text column $textColumn"),
      Option.when(m.values.exists {
        case MetaValue.MStr(v) => v == text
        case _                 => false
      })("metadata carries the embedded text"),
      Option.when(m.size > S3VectorsLimits.MaxMetadataKeysUnverified)(s"${m.size} metadata keys"),
      Option.when(byteSize(m) > S3VectorsLimits.MaxMetadataBytesUnverified)("metadata too large"),
      Option.when(byteSize(filterable) > S3VectorsLimits.MaxFilterableMetadataBytesUnverified)(
        "filterable metadata too large"
      )
    ).flatten

  def fromCell(c: Cell): Option[MetaValue] = c match
    case Cell.Str(v) if v != null                 => Some(MetaValue.MStr(v))
    case Cell.LongV(v)                            => Some(MetaValue.MNum(v.toDouble))
    case Cell.IntV(v)                             => Some(MetaValue.MNum(v.toDouble))
    case Cell.Dbl(v) if !v.isNaN && !v.isInfinite => Some(MetaValue.MNum(v))
    case Cell.Bool(v)                             => Some(MetaValue.MBool(v))
    case Cell.StrArr(v)                           => Some(MetaValue.MStrList(v))
    case _                                        => None

/** A row accepted for embedding. */
final case class VectorCandidate(
    table: String,
    key: String,
    index: VectorIndexKind,
    text: String,
    metadata: Map[String, MetaValue]
)

/** Embedding-run provenance (role invariant): model ID and version, dimensions, input dataset
  * version, and index names. Written to the reports prefix and to the run ledger detail.
  *
  * `codeVersion` is the storage loader's own commit (the code that embedded and stored the vectors)
  * and `parameters` its effective parameters. `inputCodeVersion` is the commit of the producer of
  * the input tables (the manifest provenance, for example the Spark run).
  */
final case class EmbeddingRun(
    runId: String,
    modelId: String,
    modelVersion: String,
    dimensions: Int,
    datasetId: String,
    datasetVersion: String,
    inputCodeVersion: String,
    codeVersion: String,
    parameters: Map[String, String],
    indexes: List[String],
    written: Long,
    rejected: Long
)
object EmbeddingRun:
  given upickle.default.ReadWriter[EmbeddingRun] = upickle.default.macroRW

/** Loads an `s3vectors` manifest: validates rows and metadata, stores each text in ordinary S3,
  * embeds in batches of `storage.vectorWriteBatchSize`, and puts vectors in batches of the same
  * size with bounded retries. Rejected vectors are written as JSON lines to the reports prefix.
  *
  * Ledger: each table ends COMPLETED when nothing of it was rejected, otherwise
  * COMPLETED_WITH_REJECTIONS with its reject count; `written` counts that table's stored vectors. A
  * same-run rerun skips only COMPLETED tables. `loaderCodeVersion` is the storage build's commit,
  * supplied by the caller, checked by [[LoadGuard.admitLoader]] and recorded in [[EmbeddingRun]],
  * the run record and the ledger detail.
  */
final class VectorLoader(
    settings: StorageSettings,
    objects: ObjectStore,
    vectors: VectorStore,
    embedder: Embedder,
    kv: KeyValueStore,
    retry: Retry,
    clock: Clock,
    mode: LoadMode,
    loaderCodeVersion: String
):
  private val keys     = S3Keys(settings.s3)
  private val writer   = ObjectWriter(objects, settings.s3.dataBucket, retry)
  private val ledger   = RunLedger(kv, settings.dynamo.runLedger, retry, clock)
  private val registry = ArtifactRegistry(kv, settings.dynamo.artifactRegistry, retry, clock)
  private val vs       = settings.vectors
  private val loader   = LoaderProvenance(loaderCodeVersion, LoaderParameters.vectors(settings))

  private def embedderMatches: Either[LoadRefusal, Unit] =
    if embedder.modelId != vs.embeddingModelId then
      Left(
        LoadRefusal.Conflict(
          s"embedder model ${embedder.modelId} != configured ${vs.embeddingModelId}"
        )
      )
    else if embedder.dimensions != vs.embeddingDimensions then
      Left(
        LoadRefusal.Conflict(
          s"embedder dimensions ${embedder.dimensions} != configured ${vs.embeddingDimensions}"
        )
      )
    else if vs.embeddingDimensions < S3VectorsLimits.MinDimensionUnverified ||
      vs.embeddingDimensions > S3VectorsLimits.MaxDimensionUnverified
    then Left(LoadRefusal.Conflict(s"dimensions ${vs.embeddingDimensions} outside the index range"))
    else Right(())

  def load(manifest: LoadManifest, source: TableRowSource): Either[LoadRefusal, LoadOutcome] =
    val ports = Seq(objects, vectors, embedder, kv, source)
    for
      m       <- LoadGuard.admit(manifest, LoadTarget.S3Vectors, mode, ports)
      _       <- LoadGuard.admitLoader(loaderCodeVersion, mode, ports)
      _       <- embedderMatches
      entries <- Loaders.inspect(ledger, m)
      skips = m.tables.filter(t => RunLedger.skips(entries(t.table), m, t)).map(_.table).toSet
      out <-
        if skips.size == m.tables.size then
          Right(LoadOutcome(m.runId.value, m.target.wire, Nil, m.tables.map(_.table), 0L, Nil, Nil))
        else doLoad(m, source, skips)
    yield out

  /** Candidates and rejections for one table (pure; no store access). */
  def candidates(
      m: LoadManifest,
      t: LoadTable,
      rows: Seq[Row]
  ): (List[VectorCandidate], List[Rejection]) =
    val k                                                         = t.s3vectors.get
    val rej                                                       = List.newBuilder[Rejection]
    def reject(key: String, reason: String, detail: String): Unit =
      rej += Rejection(m.runId.value, LoadTarget.S3Vectors.wire, t.table, key, reason, detail)

    val keyed = rows.map(r => r.str(k.keyColumn).getOrElse("") -> r)
    val dups  = keyed.groupBy(_._1).collect { case (key, g) if g.size > 1 => key }.toSet
    val out   = keyed.flatMap { (key, r) =>
      if dups.contains(key) then
        reject(key, "duplicate_vector_key", "the vector key appears more than once in the table")
        None
      else if key.isEmpty || key.length > S3VectorsLimits.MaxKeyLengthUnverified then
        reject(key, "malformed_vector_key", s"key length ${key.length}")
        None
      else
        val text    = r.str(k.textColumn).getOrElse("")
        val meta    = k.metadataColumns.map(c => c -> VectorMetadata.fromCell(r(c)))
        val missing = meta.collect { case (c, None) => c }
        if text.isBlank then
          reject(key, "missing_text", s"text column ${k.textColumn} is blank")
          None
        else if missing.nonEmpty then
          reject(key, "missing_metadata", s"null or unsupported metadata: ${missing.mkString(",")}")
          None
        else
          val md = meta.collect { case (c, Some(v)) => c -> v }.toMap
          summaryChecks(key, md) match
            case Left(e) =>
              reject(key, "malformed_metadata", e)
              None
            case Right(index) =>
              Some(VectorCandidate(t.table, key, index, text, md))
    }
    (out.toList, rej.result())

  /** The `summaries` export: the key is a core SummaryId whose kind, window and entity agree with
    * the `kind`, `window` and `entityId` metadata; evidence IDs parse with the core parser.
    */
  private def summaryChecks(
      key: String,
      md: Map[String, MetaValue]
  ): Either[String, VectorIndexKind] =
    for
      sid  <- SummaryId.parse(key).left.map(_.map(_.message).mkString("; "))
      kind <- md.get("kind") match
        case Some(MetaValue.MStr(k)) if k == sid.kind.wire => Right(sid.kind)
        case other => Left(s"kind $other does not match summary ID kind ${sid.kind.wire}")
      _ <- md.get("window") match
        case Some(MetaValue.MStr(w)) if WindowLabel.parse(w).toOption.contains(sid.window) =>
          Right(())
        case other => Left(s"window $other does not match the summary ID")
      _ <- md.get("entityId") match
        case Some(MetaValue.MStr(e)) if e == sid.entityId => Right(())
        case other => Left(s"entityId $other does not match the summary ID")
      _ <- md.get("evidenceIds") match
        case Some(MetaValue.MStrList(ids)) if ids.nonEmpty =>
          ids.map(GraphIds.EvidenceId.parse).collectFirst { case Left(es) => es } match
            case Some(es) => Left(s"bad evidence ID: ${es.map(_.message).mkString("; ")}")
            case None     => Right(())
        case Some(MetaValue.MStrList(_)) => Left("evidenceIds is empty")
        case _                           => Right(()) // not a declared metadata column
    yield VectorIndexKind.forSummary(kind)

  /** Rejects every copy of a vector key that occurs in more than one table of the load, grouped by
    * (index, key): the copies would otherwise overwrite each other in one index.
    */
  def crossTableDuplicates(
      m: LoadManifest,
      cands: List[VectorCandidate]
  ): (List[VectorCandidate], List[Rejection]) =
    val dups = cands.groupBy(c => (c.index, c.key)).collect {
      case (k, g) if g.size > 1 => k -> g.map(_.table).distinct.sorted
    }
    val (bad, good) = cands.partition(c => dups.contains((c.index, c.key)))
    (
      good,
      bad.map(c =>
        reject(
          m,
          c,
          "duplicate_vector_key",
          s"the vector key appears in tables ${dups((c.index, c.key)).mkString(",")} for index " +
            c.index.indexName(vs.indexes)
        )
      )
    )

  private def doLoad(
      m: LoadManifest,
      source: TableRowSource,
      skips: Set[String]
  ): Either[LoadRefusal, LoadOutcome] =
    val todo = m.tables.filterNot(t => skips.contains(t.table))
    for
      rows    <- LoadGuard.readTables(m, source)
      entries <- Loaders.startAll(ledger, m, todo, loader)
      perTable = todo.map(t => candidates(m, t, rows(t.table)))
      unique   = crossTableDuplicates(m, perTable.flatMap(_._1))
      cands    = unique._1
      rej0     = perTable.flatMap(_._2) ++ unique._2
      stored   = storeTexts(m, cands)
      embedded = embedAll(m, stored._1)
      written  = putAll(m, embedded._1)
      rejected = (rej0 ++ stored._2 ++ embedded._2 ++ written._2).sorted(using Rejection.ordering)
      run      = EmbeddingRun(
        m.runId.value,
        embedder.modelId,
        embedder.modelVersion,
        embedder.dimensions,
        m.provenance.datasetId,
        m.provenance.datasetVersion,
        m.provenance.codeVersion,
        loader.codeVersion,
        loader.parameters,
        cands.map(_.index.indexName(vs.indexes)).distinct.sorted,
        written._1.size.toLong,
        rejected.size.toLong
      )
      reports <- Loaders.writeReports(
        writer,
        registry,
        keys,
        m,
        rejected,
        settings.s3.dataBucket,
        loader,
        Map("embeddingRun" -> upickle.default.write(run))
      )
      detail = loader.ledgerDetail ++ Map(
        "embeddingModelId"      -> run.modelId,
        "embeddingModelVersion" -> run.modelVersion,
        "embeddingDimensions"   -> run.dimensions.toString,
        "datasetVersion"        -> run.datasetVersion,
        "inputCodeVersion"      -> run.inputCodeVersion,
        "indexes"               -> run.indexes.mkString(","),
        "reports"               -> reports.mkString(" ")
      )
      _ <- Loaders.st(entries.traverse { e =>
        val rej = rejected.count(_.table == e.table.table).toLong
        val n   = written._1.count(_.table == e.table.table).toLong
        ledger.advance(e, LedgerStatus.finished(rej), n, rej, detail)
      })
    yield LoadOutcome(
      m.runId.value,
      m.target.wire,
      todo.map(_.table),
      skips.toList.sorted,
      written._1.size.toLong,
      rejected,
      reports
    )

  private def reject(m: LoadManifest, c: VectorCandidate, reason: String, detail: String) =
    Rejection(m.runId.value, LoadTarget.S3Vectors.wire, c.table, c.key, reason, detail)

  /** Metadata bounds first (the planned metadata, with text key and hash, is known before any
    * write); only accepted candidates get their text written to ordinary S3 (content-addressed).
    */
  private def storeTexts(
      m: LoadManifest,
      cs: List[VectorCandidate]
  ): (List[VectorCandidate], List[Rejection]) =
    val results = cs.map { c =>
      val sha   = Hashing.sha256Hex(c.text)
      val index = c.index.indexName(vs.indexes)
      val key   = keys.semanticText(index, c.key, sha)
      val refs  = List(c.key, LoadManifest.resolve(m, m.tables.find(_.table == c.table).get))
      val md    = c.metadata ++ Map(
        VectorMetadata.TextKey    -> MetaValue.MStr(key),
        VectorMetadata.TextSha256 -> MetaValue.MStr(sha),
        VectorMetadata.RunId      -> MetaValue.MStr(m.runId.value)
      )
      VectorMetadata.errors(
        md,
        c.text,
        m.tables.find(_.table == c.table).get.s3vectors.get.textColumn
      ) match
        case Nil =>
          writer.writeText(key, c.text, "text/plain; charset=utf-8", refs, m.runId) match
            case Left(f)  => Right(reject(m, c, "text_write_failed", f.message))
            case Right(_) => Left(c.copy(metadata = md))
        case es => Right(reject(m, c, "metadata_out_of_bounds", es.mkString("; ")))
    }
    (results.collect { case Left(c) => c }, results.collect { case Right(r) => r })

  private def embedAll(
      m: LoadManifest,
      cs: List[VectorCandidate]
  ): (List[(VectorCandidate, Vector[Float])], List[Rejection]) =
    val out = cs
      .grouped(vs.writeBatchSize)
      .toList
      .map { batch =>
        retry.run(embedder.embed(batch.map(_.text))) match
          case Left(f) => batch.map(c => Right(reject(m, c, "embedding_failed", f.message)))
          case Right(vecs) if vecs.size != batch.size =>
            batch.map(c =>
              Right(
                reject(m, c, "embedding_failed", s"${vecs.size} vectors for ${batch.size} texts")
              )
            )
          case Right(vecs) =>
            batch.zip(vecs).map { (c, v) =>
              if v.size != vs.embeddingDimensions then
                Right(reject(m, c, "bad_dimensions", s"${v.size} != ${vs.embeddingDimensions}"))
              else if v.exists(x => x.isNaN || x.isInfinite) then
                Right(reject(m, c, "non_finite_vector", ""))
              else Left((c, v))
            }
      }
      .flatten
    (out.collect { case Left(x) => x }, out.collect { case Right(r) => r })

  /** Batches per index; a batch that still fails after retries is retried one vector at a time, and
    * each vector that fails is a rejection. Returns the stored candidates (for per-table counts).
    */
  private def putAll(
      m: LoadManifest,
      es: List[(VectorCandidate, Vector[Float])]
  ): (List[VectorCandidate], List[Rejection]) =
    val byIndex = es.groupBy(_._1.index).toList.sortBy(_._1.ordinal)
    val results = for
      (kind, items) <- byIndex
      batch         <- items.sortBy(_._1.key)(using IdOrder).grouped(vs.writeBatchSize).toList
    yield
      val index = kind.indexName(vs.indexes)
      val recs  = batch.map((c, v) => VectorRecord(c.key, v, c.metadata))
      retry.run(vectors.putVectors(vs.bucket, index, recs)) match
        case Right(()) => (batch.map(_._1), Nil)
        case Left(_)   =>
          batch.zip(recs).foldLeft((List.empty[VectorCandidate], List.empty[Rejection])) {
            case ((ok, rs), ((c, _), rec)) =>
              retry.run(vectors.putVectors(vs.bucket, index, List(rec))) match
                case Right(()) => (ok :+ c, rs)
                case Left(f)   => (ok, rs :+ reject(m, c, "put_failed", f.message))
          }
    (results.flatMap(_._1), results.flatMap(_._2))
