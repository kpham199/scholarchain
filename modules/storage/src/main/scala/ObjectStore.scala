package scholarchain.storage

import java.net.URLEncoder
import java.nio.charset.StandardCharsets.UTF_8
import scholarchain.core.*
import scholarchain.core.Ids.*

/** Content hash and source references stored with every object. `sha256` is lower-case hex of the
  * object bytes; `sourceRefs` name what the object was derived from (manifest table location,
  * stable entity or vector key); `runId` is the run that wrote it.
  */
final case class ObjectMeta(
    sha256: String,
    sourceRefs: List[String],
    runId: String,
    contentType: String
)

object ObjectMeta:
  val ShaKey     = "sc-sha256"
  val RunIdKey   = "sc-run-id"
  val SourcesKey = "sc-source-refs"

  /** UNVERIFIED (AWS docs not retrieved this session): S3 user-defined metadata is limited to about
    * 2 KB per object. Used as a conservative pre-check only.
    */
  val MaxUserMetadataBytesUnverified: Int = 2048

  /** S3 user metadata (ASCII only): source refs are percent-encoded and space-separated. */
  def toUserMetadata(m: ObjectMeta): Map[String, String] = Map(
    ShaKey     -> m.sha256,
    RunIdKey   -> m.runId,
    SourcesKey -> m.sourceRefs.map(URLEncoder.encode(_, UTF_8)).mkString(" ")
  )

  def userMetadataBytes(m: ObjectMeta): Int =
    toUserMetadata(m).map((k, v) => k.length + v.getBytes(UTF_8).length).sum

  def fromUserMetadata(md: Map[String, String], contentType: String): Option[ObjectMeta] =
    for
      sha <- md.get(ShaKey)
      run <- md.get(RunIdKey)
    yield ObjectMeta(
      sha,
      md.getOrElse(SourcesKey, "")
        .split(" ")
        .toList
        .filter(_.nonEmpty)
        .map(java.net.URLDecoder.decode(_, UTF_8)),
      run,
      contentType
    )

enum PutResult:
  case Created
  case AlreadyExists

/** One key of a listing and its size in bytes. */
final case class ListedObject(key: String, size: Long)

/** Port: ordinary S3 objects. There is no delete and no unconditional overwrite. */
trait ObjectStore:

  /** Read only: the keys under `prefix` with their sizes, in key order, at most `maxKeys + 1` of
    * them (so a caller can tell a listing over its bound from a complete one). A store that cannot
    * list refuses, so a reader that needs a listing fails closed.
    */
  def list(bucket: String, prefix: String, maxKeys: Int): Either[StoreFailure, List[ListedObject]] =
    Left(StoreFailure.Fatal(s"${getClass.getName} cannot list objects"))

  /** Create the object only when the key does not exist (`If-None-Match: *`). */
  def putIfAbsent(
      bucket: String,
      key: String,
      bytes: Array[Byte],
      meta: ObjectMeta
  ): Either[StoreFailure, PutResult]

  def head(bucket: String, key: String): Either[StoreFailure, Option[ObjectMeta]]

  def get(bucket: String, key: String): Either[StoreFailure, Option[Array[Byte]]]

final case class WrittenObject(key: String, sha256: String, created: Boolean)

/** Writes immutable, hash-stamped objects. A key that already holds the same bytes (same SHA-256)
  * is an idempotent no-op; a key that holds different bytes is a conflict and is never overwritten
  * (overwriting stored data is a human escalation).
  */
final class ObjectWriter(store: ObjectStore, bucket: String, retry: Retry):
  def write(
      key: String,
      bytes: Array[Byte],
      contentType: String,
      sourceRefs: List[String],
      runId: RunId
  ): Either[StoreFailure, WrittenObject] =
    val sha  = Hashing.sha256Hex(bytes)
    val meta = ObjectMeta(sha, sourceRefs, runId.value, contentType)
    if ObjectMeta.userMetadataBytes(meta) > ObjectMeta.MaxUserMetadataBytesUnverified then
      Left(StoreFailure.Fatal(s"object metadata for $key exceeds the user metadata bound"))
    else
      retry.run(store.putIfAbsent(bucket, key, bytes, meta)).flatMap {
        case PutResult.Created       => Right(WrittenObject(key, sha, created = true))
        case PutResult.AlreadyExists =>
          retry.run(store.head(bucket, key)).flatMap {
            case Some(existing) if existing.sha256 == sha =>
              Right(WrittenObject(key, sha, created = false))
            case Some(existing) =>
              Left(
                StoreFailure.ConditionFailed(
                  s"$key already holds different content (sha256 ${existing.sha256}); not overwritten"
                )
              )
            case None =>
              Left(StoreFailure.ConditionFailed(s"$key exists but carries no sc-sha256 metadata"))
          }
      }

  def writeText(
      key: String,
      text: String,
      contentType: String,
      sourceRefs: List[String],
      runId: RunId
  ): Either[StoreFailure, WrittenObject] =
    write(key, text.getBytes(UTF_8), contentType, sourceRefs, runId)

/** Key layout inside `storage.dataBucket`. Every prefix comes from config ([[S3Layout]]); this
  * object only appends versioned segments. A run is identified by its file-system safe
  * `run-<64 hex>` segment ([[RunId.pathSegment]]), so keys of different runs never collide and no
  * key is ever reused for different content.
  *
  * {{{
  * <raw>             <datasetId>/<datasetVersion>/<relative path>
  * <curated>         runs/<run-seg>/<table>/<relative path>
  * <graph>           runs/<run-seg>/run-manifest.json
  * <graph>           runs/<run-seg>/load-manifests/<target>.json
  * <semanticContext> <index>/<sha256(vector key)>/<sha256(text)>.txt
  * <reports>         <target>/<run-seg>/<name>          (load-run.json, rejected-*.jsonl, ...)
  * <logs>            <component>/<run-seg>/<name>
  * <bulkLoadStaging> <run-seg>/<nodes|edges>/<table>.csv
  * }}}
  */
final class S3Keys(val layout: S3Layout):
  private val Segment = "[A-Za-z0-9][A-Za-z0-9._=-]{0,254}"

  private def seg(what: String, s: String): String =
    require(s != null && s.matches(Segment) && !s.contains(".."), s"bad $what key segment: $s")
    s

  private def rel(p: String): String =
    require(
      p != null && p.nonEmpty && !p.startsWith("/") && p.split("/", -1).forall(_.matches(Segment)),
      s"bad relative key path: $p"
    )
    p

  def raw(datasetId: String, datasetVersion: String, relativePath: String): String =
    layout.rawPrefix + seg("datasetId", datasetId) + "/" +
      seg("datasetVersion", datasetVersion) + "/" + rel(relativePath)

  def curated(runId: RunId, table: String, relativePath: String): String =
    layout.curatedPrefix + "runs/" + runId.pathSegment + "/" + seg("table", table) + "/" +
      rel(relativePath)

  def graphRunManifest(runId: RunId): String =
    layout.graphPrefix + "runs/" + runId.pathSegment + "/run-manifest.json"

  def graphLoadManifest(runId: RunId, target: LoadTarget): String =
    layout.graphPrefix + "runs/" + runId.pathSegment + "/load-manifests/" + target.wire + ".json"

  def semanticText(indexName: String, vectorKey: String, textSha256: String): String =
    require(textSha256.matches("[0-9a-f]{64}"), "text hash must be 64 lower-case hex")
    layout.semanticContextPrefix + seg("index", indexName) + "/" +
      Hashing.sha256Hex(vectorKey) + "/" + textSha256 + ".txt"

  def report(target: LoadTarget, runId: RunId, name: String): String =
    layout.reportsPrefix + target.wire + "/" + runId.pathSegment + "/" + seg("report", name)

  def log(component: String, runId: RunId, name: String): String =
    layout.logsPrefix + seg("component", component) + "/" + runId.pathSegment + "/" +
      seg("log", name)

  def bulkLoadStagingRoot(runId: RunId): String =
    layout.bulkLoadStagingPrefix + runId.pathSegment + "/"

  def bulkLoadStaging(runId: RunId, part: String, table: String): String =
    require(part == "nodes" || part == "edges", s"part must be nodes or edges: $part")
    bulkLoadStagingRoot(runId) + part + "/" + seg("table", table) + ".csv"

  def s3Uri(key: String): String = s"s3://${layout.dataBucket}/$key"
