package scholarchain.rag

import java.nio.charset.StandardCharsets.UTF_8
import java.security.MessageDigest
import java.util.Locale
import scala.collection.mutable
import scholarchain.core.Ids.RunId
import scholarchain.storage.*
import scholarchain.core.StorageSettings

/** rag-owned in-memory doubles of the storage ports (`VectorStore`, `ObjectStore`, `Embedder` from
  * modules/storage main), written under the human decision on D-2 (2026-11-22). They replace
  * nothing in storage and change no storage test fake.
  *
  * They verify PLUMBING AND FILTERING ONLY, not semantic quality. A smoke test against a real
  * embedding model is still needed before any claim about retrieval quality.
  */

/** S3 Vectors double that keeps metadata and applies the filter subset rag sends (`$and`, `$eq`,
  * `$in`). An unsupported operator throws, so a filter the double does not understand fails the
  * test instead of matching everything. Distance: squared L2; order: distance, then key.
  * `applyFilter = false` models a store that ignores the filter (rag must still re-check).
  */
final class InMemoryRagVectorStore(applyFilter: Boolean = true) extends VectorStore:
  private val data = mutable.Map.empty[(String, String), mutable.Map[String, VectorRecord]]
  val queries: mutable.ListBuffer[(String, Option[ujson.Value])] = mutable.ListBuffer.empty

  def putVectors(
      bucket: String,
      index: String,
      vectors: Seq[VectorRecord]
  ): Either[StoreFailure, Unit] =
    val m = data.getOrElseUpdate((bucket, index), mutable.Map.empty)
    vectors.foreach(v => m(v.key) = v) // upsert by key, like the port
    Right(())

  def query(
      bucket: String,
      index: String,
      vector: Vector[Float],
      topK: Int,
      filter: Option[ujson.Value]
  ): Either[StoreFailure, List[VectorHit]] =
    queries += ((index, filter))
    val hits = data
      .getOrElse((bucket, index), mutable.Map.empty)
      .values
      .toList
      .filter(_.data.size == vector.size)
      .map(r => (r, r.metadata.map((k, v) => k -> v.json)))
      .filter((_, md) => !applyFilter || filter.forall(FilterEval.matches(_, md)))
      .map((r, md) => VectorHit(r.key, Some(InMemoryRagVectorStore.l2(r.data, vector)), md))
      .sortBy(h => (h.distance.get, h.key))
      .take(topK)
    Right(hits)

  def records(bucket: String, index: String): Map[String, VectorRecord] =
    data.get((bucket, index)).fold(Map.empty)(_.toMap)

  /** Test hook: overwrite one vector's metadata in place (an adversarial store state). */
  def tamper(bucket: String, index: String, key: String)(
      f: Map[String, MetaValue] => Map[String, MetaValue]
  ): Unit =
    val m = data((bucket, index))
    m(key) = m(key).copy(metadata = f(m(key).metadata))

object InMemoryRagVectorStore:
  def l2(a: Vector[Float], b: Vector[Float]): Double =
    a.indices.map(i => math.pow((a(i) - b(i)).toDouble, 2)).sum

object FilterEval:
  def matches(f: ujson.Value, md: Map[String, ujson.Value]): Boolean = f match
    case ujson.Obj(o) if o.size == 1 && o.contains("$and") => o("$and").arr.forall(matches(_, md))
    case ujson.Obj(o) if o.size == 1                       =>
      val (field, cond) = o.head
      cond.obj.toList match
        case List(("$eq", v))  => md.get(field).contains(v)
        case List(("$in", vs)) => md.get(field).exists(vs.arr.contains)
        case other => throw IllegalArgumentException(s"unsupported filter condition $other")
    case other => throw IllegalArgumentException(s"unsupported filter $other")

/** Ordinary-S3 double: create-only puts, like the port. */
final class InMemoryRagObjectStore extends ObjectStore:
  private val data = mutable.Map.empty[(String, String), (Array[Byte], ObjectMeta)]

  def putIfAbsent(
      bucket: String,
      key: String,
      bytes: Array[Byte],
      meta: ObjectMeta
  ): Either[StoreFailure, PutResult] =
    if data.contains((bucket, key)) then Right(PutResult.AlreadyExists)
    else
      data((bucket, key)) = (bytes.clone, meta)
      Right(PutResult.Created)

  def head(bucket: String, key: String): Either[StoreFailure, Option[ObjectMeta]] =
    Right(data.get((bucket, key)).map(_._2))

  def get(bucket: String, key: String): Either[StoreFailure, Option[Array[Byte]]] =
    Right(data.get((bucket, key)).map(_._1.clone))

  /** Test hook: replace stored bytes (an adversarial store state). */
  def tamper(bucket: String, key: String, bytes: Array[Byte]): Unit =
    data((bucket, key)) = (bytes.clone, data((bucket, key))._2)

/** FAKE EMBEDDER. NOT A MODEL. Deterministic hashed bag of words: each lower-cased letter-or-digit
  * token adds +1 or -1 (from its SHA-256) to one of `dimensions` slots; the vector is L2
  * normalized. Texts that share words land closer together, which is enough to exercise ranking
  * plumbing and nothing more. It says nothing about semantic quality.
  */
final class FakeHashEmbedder(val modelId: String, val dimensions: Int) extends Embedder:
  val modelVersion = FakeHashEmbedder.Version

  def embed(texts: Seq[String]): Either[StoreFailure, Seq[Vector[Float]]] =
    Right(texts.map(vec))

  private def vec(t: String): Vector[Float] =
    val a = Array.fill(dimensions)(0.0)
    "[\\p{L}\\p{N}]+".r.findAllIn(t.toLowerCase(Locale.ROOT)).foreach { w =>
      val h = MessageDigest.getInstance("SHA-256").digest(w.getBytes(UTF_8))
      a((h(0) & 0xff) % dimensions) += (if (h(1) & 1) == 0 then 1.0 else -1.0)
    }
    val n = math.sqrt(a.map(x => x * x).sum)
    if n == 0 then Vector.tabulate(dimensions)(i => if i == 0 then 1f else 0f)
    else a.toVector.map(x => (x / n).toFloat)

object FakeHashEmbedder:
  val Version = "FAKE-hashed-bag-of-words-v1"

/** Test write path for planned vectors (the production write path is storage-engineer's): the text
  * and the doc record go to ordinary S3 (create-only), then the vector is embedded and upserted.
  */
object RagTestWriter:
  def write(
      p: PlannedVector,
      settings: StorageSettings,
      objects: ObjectStore,
      vectors: VectorStore,
      embedder: Embedder,
      runId: RunId
  ): Either[StoreFailure, Unit] =
    val bucket = settings.s3.dataBucket
    for
      _ <- objects.putIfAbsent(
        bucket,
        p.textKey,
        p.text.getBytes(UTF_8),
        ObjectMeta(p.textSha256, List(p.key), runId.value, "text/plain; charset=utf-8")
      )
      _ <- objects.putIfAbsent(
        bucket,
        p.record.key,
        p.record.json.getBytes(UTF_8),
        ObjectMeta(p.record.sha256, List(p.key), runId.value, DocRecord.ContentType)
      )
      vs <- embedder.embed(List(p.text))
      _  <- vectors.putVectors(
        settings.vectors.bucket,
        p.index,
        List(VectorRecord(p.key, vs.head, p.metadata))
      )
    yield ()
