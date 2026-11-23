package scholarchain.rag

import scholarchain.core.*
import scholarchain.core.GraphIds.*
import scholarchain.core.Ids.*
import scholarchain.storage.*

/** The embedding space of a vector: model ID and dimensions from config (`models.embeddingModelId`,
  * `models.embeddingDimensions`), model version from the embedder. Two vectors are comparable only
  * when their labels are equal.
  */
final case class EmbeddingVersion(modelId: String, modelVersion: String, dimensions: Int):
  def label: String = s"$modelId@$modelVersion"

object EmbeddingVersion:
  /** The embedder must be the configured model with the configured dimensions; nothing else is
    * accepted, so a model change needs a config change (and, by the index naming convention, a new
    * index version).
    */
  def resolve(vs: VectorSettings, embedder: Embedder): Either[List[String], EmbeddingVersion] =
    resolve(vs, embedder.modelId, embedder.modelVersion, embedder.dimensions)

  /** What an embedder reports, checked against config. */
  def resolve(
      vs: VectorSettings,
      modelId: String,
      modelVersion: String,
      dimensions: Int
  ): Either[List[String], EmbeddingVersion] =
    val errs = List(
      Option.when(modelId != vs.embeddingModelId)(
        s"embedder model $modelId != configured ${vs.embeddingModelId}"
      ),
      Option.when(dimensions != vs.embeddingDimensions)(
        s"embedder dimensions $dimensions != configured ${vs.embeddingDimensions}"
      ),
      Option.when(
        vs.embeddingDimensions < S3VectorsLimits.MinDimensionUnverified ||
          vs.embeddingDimensions > S3VectorsLimits.MaxDimensionUnverified
      )(s"dimensions ${vs.embeddingDimensions} outside the UNVERIFIED index range"),
      Option.when(modelVersion == null || modelVersion.isBlank)("embedder model version is blank"),
      Option.when(Option(modelVersion).exists(_.contains("@")))(
        "embedder model version must not contain '@'"
      )
    ).flatten
    if errs.nonEmpty then Left(errs)
    else Right(EmbeddingVersion(vs.embeddingModelId, modelVersion, vs.embeddingDimensions))

  extension (ev: EmbeddingVersion)
    def asMap: Map[String, String] = Map(
      "embedding.modelId"      -> ev.modelId,
      "embedding.modelVersion" -> ev.modelVersion,
      "embedding.dimensions"   -> ev.dimensions.toString,
      "embedding.label"        -> ev.label
    )

/** Vector keys of rag documents (human decision on F2, 2026-11-22: rag documents get their own key
  * namespace).
  *
  * Format: `rag:v1:<DocKind wire>:<subject key>`, where the subject key is the core SummaryId
  * (researcher, community, path), the WorkId (work summary) or the ChunkId (abstract chunk), for
  * example `rag:v1:researcher:sum:researcher:2020-2021:rid:orcid:0000-0002-1825-0097`.
  *
  * Phase 7 summary vectors are keyed by the bare SummaryId (`sum:...`) in the same indexes, so no
  * rag key can equal one, and neither writer can overwrite the other's vectors. The key is stable:
  * re-rendering the same subject upserts the same rag vector. Retrieval refuses any hit whose key
  * is outside this namespace or disagrees with its metadata.
  */
object RagKeys:
  val Namespace       = "rag:v1"
  private val Prefix  = Namespace + ":"
  private val Sha256R = ".*/([0-9a-f]{64})\\.txt".r

  def vectorKey(kind: DocKind, subjectKey: String): String = s"$Prefix${kind.wire}:$subjectKey"

  def parse(key: String): Either[String, (DocKind, String)] =
    if key == null || !key.startsWith(Prefix) then
      Left(s"key $key is not in the rag namespace $Namespace")
    else
      val rest = key.drop(Prefix.length)
      val wire = rest.takeWhile(_ != ':')
      DocKind.fromWire(wire) match
        case None                                      => Left(s"key $key has no rag document kind")
        case Some(_) if rest.length <= wire.length + 1 => Left(s"key $key has no subject")
        case Some(k)                                   => Right((k, rest.drop(wire.length + 1)))

  /** The vector-key argument under which the full-evidence record of `vectorKey` is stored. */
  def recordRef(vectorKey: String): String = vectorKey + "#doc-record"

  /** The SHA-256 in the file name of a semantic-context key, if it has that shape. */
  def shaOf(s3Key: String): Option[String] = s3Key match
    case Sha256R(h) => Some(h)
    case _          => None

  /** Errors when a vector key does not agree with the kind, entity and window stated for it: the
    * namespace, the kind, and the subject's IDs. Used by the planner and by retrieval (F7).
    */
  def errors(key: String, kind: DocKind, entityId: String, window: Option[String]): List[String] =
    def parsed[A](e: Either[List[ValidationError], A]) = e.left.getOrElse(Nil).map(_.message)
    parse(key) match
      case Left(e)             => List(e)
      case Right((k, subject)) =>
        Option.when(k != kind)(s"key kind ${k.wire} != ${kind.wire}").toList ++ (kind match
          case DocKind.ResearcherProfile | DocKind.CommunityProfile | DocKind.CollaborationPath =>
            SummaryId.parse(subject) match
              case Left(es) => es.map(_.message)
              case Right(s) =>
                List(
                  Option.when(Some(s.kind) != kind.summaryKind)(
                    s"key summary kind ${s.kind.wire} != ${kind.wire}"
                  ),
                  Option.when(s.entityId != entityId)("key entity differs from entityId"),
                  Option.when(!window.contains(WindowLabel.of(s.window)))(
                    "key window differs from window"
                  )
                ).flatten
          case DocKind.WorkSummary =>
            parsed(WorkId.parse(subject)) ++
              Option.when(subject != entityId)("work key differs from entityId").toList ++
              Option.when(window.nonEmpty)("a work summary has no window").toList
          case DocKind.AbstractChunk =>
            parsed(ChunkId.parse(subject)) ++ parsed(WorkId.parse(entityId)) ++
              Option.when(window.nonEmpty)("an abstract chunk has no window").toList)

  /** An abstract chunk's subject key must be the core ChunkId of its own text and recorded chunk
    * provenance (`chunk.workId`, `chunk.sourceVersion`, `chunk.textType`, `chunk.policyVersion`,
    * `chunk.ordinal`), with `chunk.workId` equal to `entityId` and the policy version equal to
    * `template`. Shared by the planner and by retrieval, which passes the record's provenance and
    * the loaded text (F7 for chunks, TE-2).
    */
  def chunkKeyErrors(
      subjectKey: String,
      entityId: String,
      template: String,
      text: String,
      provenance: Map[String, String]
  ): List[String] =
    val p  = provenance
    val id = for
      wid <- p.get("chunk.workId")
      sv  <- p.get("chunk.sourceVersion")
      tt  <- p.get("chunk.textType")
      pv  <- p.get("chunk.policyVersion")
      ord <- p.get("chunk.ordinal").flatMap(_.toIntOption)
      if wid == entityId && pv == template && tt == TextType.Abstract.wire &&
        !pv.contains(Chunker.Join) && text != null
    yield ChunkId.of(wid, sv, s"$tt${Chunker.Join}$pv", Some(ord), text).value
    if id.contains(subjectKey) then Nil
    else List("chunk key is not the ChunkId of its text and provenance")

/** Bounded evidence in vector metadata (F1). The full evidence list of a document can be unbounded
  * (a hub researcher has one coauthor edge per coauthor), so metadata carries at most `cap` IDs and
  * the full list goes to the document record in ordinary S3.
  *
  * Selection (deterministic): the evidence IDs that the text cites (appear as a token of the text),
  * in IdOrder, then the others in IdOrder, truncated to `cap`.
  */
object EvidenceCap:
  val Default = 64
  val Max     = 256
  val Rule    = "cited-in-text-first-then-IdOrder-v1"

  def select(evidence: List[String], text: String, cap: Int): List[String] =
    val tokens         = text.split("[\\s,\\[\\]]+").toSet
    val all            = evidence.distinct.sorted(using IdOrder)
    val (cited, other) = all.partition(tokens.contains)
    (cited ++ other).take(cap)

/** Vector metadata schema of every rag vector (all five indexes).
  *
  * Shared names with the Phase 7 summary vectors (storage `VectorMetadata`): `kind`, `entityId`,
  * `window`, `evidenceIds`, `textKey`, `textSha256`, `runId`. Added by rag: `embeddingModel` (the
  * [[EmbeddingVersion.label]]), `template` (template or chunk policy version) and `docRecord` (the
  * S3 key of the full-evidence and provenance record). `evidenceIds` holds at most
  * [[EvidenceCap.Max]] IDs. Filterable: kind, entityId, window, embeddingModel, template.
  * Non-filterable: evidenceIds, textKey, textSha256, runId, docRecord. At most 10 keys (the
  * UNVERIFIED maximum); the text itself is never metadata.
  */
object RagVectorMetadata:
  val Kind           = "kind"
  val EntityId       = "entityId"
  val Window         = "window"
  val EvidenceIds    = "evidenceIds"
  val EmbeddingModel = "embeddingModel"
  val Template       = "template"
  val DocRecord      = "docRecord"

  val Filterable: List[String]   = List(Kind, EntityId, Window, EmbeddingModel, Template)
  val NonFilterable: Set[String] = VectorMetadata.NonFilterable + DocRecord
  val AllKeys: List[String]      = Filterable ++ NonFilterable.toList.sorted

/** Anything the runtime embeds: a rendered document or a chunk. The vector key is [[key]].
  * `permission` must cover `textSources` for the text type of `kind`; the planner re-checks it.
  * `provenance` is the input run, template or chunk-policy parameters (the permission basis is
  * carried as a typed value).
  *
  * Only [[EmbeddableDoc.of]] creates one, from a [[RenderedDoc]] (which only [[Templates]] creates)
  * or from a [[Chunk]] (which only the permission gate creates). The constructor is `private[rag]`
  * and it is a plain class, so there is no public `apply`, `copy` or Mirror (N1): code outside rag
  * cannot attach other text to a permitted basis. `gateDigest` binds the text, the text sources and
  * the basis as the gate saw them; the planner refuses a document whose current values no longer
  * match it.
  */
final class EmbeddableDoc private[rag] (
    val kind: DocKind,
    val subjectKey: String,
    val entityId: String,
    val window: Option[String],
    val template: String,
    val text: String,
    val evidenceIds: List[String],
    val textSources: List[String],
    val permission: PermissionBasis,
    val provenance: Map[String, String],
    private[rag] val gateDigest: String
):
  def key: String = RagKeys.vectorKey(kind, subjectKey)

  def requiredTextType: TextType =
    if kind == DocKind.AbstractChunk then TextType.Abstract else TextType.BibliographicMetadata

  private def parts = (
    kind,
    subjectKey,
    entityId,
    window,
    template,
    text,
    evidenceIds,
    textSources,
    permission,
    provenance,
    gateDigest
  )
  override def equals(o: Any): Boolean = o match
    case d: EmbeddableDoc => parts == d.parts
    case _                => false
  override def hashCode: Int    = parts.hashCode
  override def toString: String = s"EmbeddableDoc$parts"

  /** rag-internal only (tests in package rag use it to build inconsistent documents). The gate
    * digest is kept, so a changed text, text source list or basis is refused by the planner.
    */
  private[rag] def copy(
      kind: DocKind = kind,
      subjectKey: String = subjectKey,
      entityId: String = entityId,
      window: Option[String] = window,
      template: String = template,
      text: String = text,
      evidenceIds: List[String] = evidenceIds,
      textSources: List[String] = textSources,
      permission: PermissionBasis = permission,
      provenance: Map[String, String] = provenance
  ): EmbeddableDoc = new EmbeddableDoc(
    kind,
    subjectKey,
    entityId,
    window,
    template,
    text,
    evidenceIds,
    textSources,
    permission,
    provenance,
    gateDigest
  )

object EmbeddableDoc:
  /** SHA-256 of the text, the sorted text sources and the basis, as the permission gate saw them.
    */
  private[rag] def digest(text: String, sources: List[String], b: PermissionBasis): String =
    Hashing.sha256Hex(
      ujson.write(
        ujson.Arr(
          Option(text).fold(ujson.Null)(ujson.Str(_)),
          ujson.Arr.from(sources.distinct.sorted.map(ujson.Str(_))),
          ujson.Obj.from(b.asMap.toSeq.sortBy(_._1).map((k, v) => k -> ujson.Str(v)))
        )
      )
    )

  private def make(
      kind: DocKind,
      subjectKey: String,
      entityId: String,
      window: Option[String],
      template: String,
      text: String,
      evidenceIds: List[String],
      textSources: List[String],
      permission: PermissionBasis,
      provenance: Map[String, String]
  ): EmbeddableDoc = new EmbeddableDoc(
    kind,
    subjectKey,
    entityId,
    window,
    template,
    text,
    evidenceIds,
    textSources,
    permission,
    provenance,
    digest(text, textSources, permission)
  )

  /** A rendered document, if the manifest permits its bibliographic text for every source it draws
    * on. Unknown and Denied are refused.
    */
  def of(d: RenderedDoc, manifest: LicenseManifest): Either[List[String], EmbeddableDoc] =
    TextPolicy.decide(manifest, d.textSources, TextType.BibliographicMetadata) match
      case TextPermission.Permitted(b) =>
        Right(
          make(
            d.kind,
            d.subjectKey,
            d.entityId,
            d.window,
            d.templateVersion,
            d.text,
            d.evidenceIds,
            d.textSources,
            b,
            d.provenance
          )
        )
      case TextPermission.Denied(r)  => Left(List(s"text permission denied: $r"))
      case TextPermission.Unknown(r) => Left(List(s"text permission unknown, refused: $r"))

  /** A chunk: it has passed the permission gate in [[Chunk.fromSource]]. */
  def of(c: Chunk): EmbeddableDoc =
    make(
      DocKind.AbstractChunk,
      c.chunkId,
      c.provenance.workId,
      None,
      c.provenance.policy.version,
      c.text,
      c.evidenceIds,
      List(c.provenance.sourceId),
      c.provenance.permission,
      c.provenance.asMap
    )

/** Content ID of a rendered document (core ChunkId formula). It changes with the text, the template
  * version or the input run, and with nothing else.
  */
object DocIds:
  def of(d: RenderedDoc, sourceVersion: String): String =
    ChunkId
      .of(d.subjectKey, sourceVersion, s"${d.kind.wire}@${d.templateVersion}", None, d.text)
      .value

/** The full-evidence and provenance record of one vector, stored as an ordinary S3 object at
  * `S3Keys.semanticText(index, RagKeys.recordRef(vectorKey), sha256(json))` (content type
  * `application/json`). Vector metadata `docRecord` holds that key; the SHA-256 in its file name
  * lets a reader verify the bytes.
  */
final case class DocRecord(key: String, json: String, sha256: String)

object DocRecord:
  val Format      = "scholarchain-rag-doc-record-v1"
  val ContentType = "application/json"

  final case class Parsed(
      vectorKey: String,
      index: String,
      kind: String,
      entityId: String,
      window: Option[String],
      template: String,
      textSha256: String,
      embeddingModel: String,
      runId: String,
      evidenceTotal: Int,
      evidenceIds: List[String],
      provenance: Map[String, String]
  )

  def render(p: Parsed): String =
    ujson.write(
      ujson.Obj(
        "format"         -> Format,
        "vectorKey"      -> p.vectorKey,
        "index"          -> p.index,
        "kind"           -> p.kind,
        "entityId"       -> p.entityId,
        "window"         -> p.window.fold(ujson.Null)(ujson.Str(_)),
        "template"       -> p.template,
        "textSha256"     -> p.textSha256,
        "embeddingModel" -> p.embeddingModel,
        "runId"          -> p.runId,
        "evidenceTotal"  -> p.evidenceTotal,
        "evidenceIds"    -> ujson.Arr.from(p.evidenceIds.map(ujson.Str(_))),
        "provenance"     -> ujson.Obj.from(
          p.provenance.toSeq.sortBy(_._1).map((k, v) => k -> ujson.Str(v))
        )
      )
    )

  def parse(s: String): Either[String, Parsed] =
    scala.util
      .Try {
        val j = ujson.read(s)
        require(j("format").str == Format, s"record format ${j("format")}")
        Parsed(
          j("vectorKey").str,
          j("index").str,
          j("kind").str,
          j("entityId").str,
          j("window").strOpt,
          j("template").str,
          j("textSha256").str,
          j("embeddingModel").str,
          j("runId").str,
          j("evidenceTotal").num.toInt,
          j("evidenceIds").arr.map(_.str).toList,
          j("provenance").obj.map((k, v) => k -> v.str).toMap
        )
      }
      .toEither
      .left
      .map(e => s"record unreadable: ${e.getMessage}")

/** A vector ready for the storage write path: index name from config, key, S3 text location and
  * hash, metadata that has passed storage's `VectorMetadata.errors` bounds, the full-evidence
  * record to store in ordinary S3, and the provenance of the whole chain (F3).
  */
final case class PlannedVector(
    index: String,
    key: String,
    text: String,
    textKey: String,
    textSha256: String,
    metadata: Map[String, MetaValue],
    record: DocRecord,
    evidenceTotal: Int,
    provenance: Map[String, String]
)

object VectorDocPlanner:
  /** The text column name given to storage's `VectorMetadata.errors` check. */
  val TextColumn = "text"

  private def permissionErrors(d: EmbeddableDoc): List[String] =
    val t = d.requiredTextType
    List(
      Option.when(d.textSources.isEmpty)("no text sources"),
      Option.when(d.permission.policyVersion != TextPolicy.Version)(
        s"permission policy ${d.permission.policyVersion} is not ${TextPolicy.Version}"
      ),
      Option.when(!d.permission.covers(d.textSources, t))(
        s"permission basis (${d.permission.textType.wire} for " +
          s"${d.permission.sourceIds.mkString(",")}) does not cover ${t.wire} of " +
          d.textSources.mkString(",")
      ),
      Option.when(
        d.gateDigest != EmbeddableDoc.digest(d.text, d.textSources, d.permission)
      )("text, text sources or permission changed after the permission gate")
    ).flatten

  /** A chunk's key must be the core ChunkId of its own text and recorded provenance. */
  private def chunkErrors(d: EmbeddableDoc): List[String] =
    if d.kind != DocKind.AbstractChunk then Nil
    else RagKeys.chunkKeyErrors(d.subjectKey, d.entityId, d.template, d.text, d.provenance)

  def plan(
      d: EmbeddableDoc,
      settings: StorageSettings,
      ev: EmbeddingVersion,
      runId: RunId,
      evidenceCap: Int = EvidenceCap.Default
  ): Either[List[String], PlannedVector] =
    val key = d.key
    val pre = RagKeys.errors(key, d.kind, d.entityId, d.window) ++
      Option.when(key.length > S3VectorsLimits.MaxKeyLengthUnverified)("key too long").toList ++
      Option.when(Chunker.isBlank(d.text))("text is blank").toList ++
      Option.when(d.evidenceIds.isEmpty)("no evidence IDs").toList ++
      d.evidenceIds.flatMap(EvidenceId.errors("evidenceIds", _)).map(_.message) ++
      d.window.toList.flatMap(w => WindowLabel.parse(w).left.getOrElse(Nil)).map(_.message) ++
      Validation.token("template", d.template).map(_.message) ++
      Option
        .when(evidenceCap < 1 || evidenceCap > EvidenceCap.Max)(
          s"evidenceCap must be 1..${EvidenceCap.Max}"
        )
        .toList ++
      permissionErrors(d) ++ chunkErrors(d)
    if pre.nonEmpty then Left(pre)
    else
      val keys     = S3Keys(settings.s3)
      val index    = d.kind.index.indexName(settings.vectors.indexes)
      val sha      = Hashing.sha256Hex(d.text)
      val textKey  = keys.semanticText(index, key, sha)
      val all      = d.evidenceIds.distinct.sorted(using IdOrder)
      val selected = EvidenceCap.select(all, d.text, evidenceCap)
      val prov     = d.provenance ++ d.permission.asMap ++ ev.asMap ++ Map(
        "plan.runId"           -> runId.value,
        "rag.keyNamespace"     -> RagKeys.Namespace,
        "evidence.total"       -> all.size.toString,
        "evidence.inMetadata"  -> selected.size.toString,
        "evidence.metadataCap" -> evidenceCap.toString,
        "evidence.selection"   -> EvidenceCap.Rule
      )
      val json = DocRecord.render(
        DocRecord.Parsed(
          key,
          index,
          d.kind.wire,
          d.entityId,
          d.window,
          d.template,
          sha,
          ev.label,
          runId.value,
          all.size,
          all,
          prov
        )
      )
      val recordSha = Hashing.sha256Hex(json)
      val recordKey = keys.semanticText(index, RagKeys.recordRef(key), recordSha)
      val md        = Map(
        RagVectorMetadata.Kind           -> MetaValue.MStr(d.kind.wire),
        RagVectorMetadata.EntityId       -> MetaValue.MStr(d.entityId),
        RagVectorMetadata.EmbeddingModel -> MetaValue.MStr(ev.label),
        RagVectorMetadata.Template       -> MetaValue.MStr(d.template),
        RagVectorMetadata.EvidenceIds    -> MetaValue.MStrList(selected),
        RagVectorMetadata.DocRecord      -> MetaValue.MStr(recordKey),
        VectorMetadata.TextKey           -> MetaValue.MStr(textKey),
        VectorMetadata.TextSha256        -> MetaValue.MStr(sha),
        VectorMetadata.RunId             -> MetaValue.MStr(runId.value)
      ) ++ d.window.map(w => RagVectorMetadata.Window -> MetaValue.MStr(w))
      VectorMetadata.errors(md, d.text, TextColumn) match
        case Nil =>
          Right(
            PlannedVector(
              index,
              key,
              d.text,
              textKey,
              sha,
              md,
              DocRecord(recordKey, json, recordSha),
              all.size,
              prov ++ Map(
                "evidence.recordKey" -> recordKey,
                "evidence.recordUri" -> keys.s3Uri(recordKey)
              )
            )
          )
        case es => Left(es)
