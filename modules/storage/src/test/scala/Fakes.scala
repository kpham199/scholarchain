package scholarchain.storage

import scala.collection.mutable
import scholarchain.core.*

/** In-memory port implementations. Every one is a [[LocalFake]]. */
final class InMemoryObjectStore extends ObjectStore with LocalFake:
  val objects = mutable.LinkedHashMap.empty[(String, String), (Array[Byte], ObjectMeta)]
  var puts    = 0
  var lists   = 0

  def putIfAbsent(bucket: String, key: String, bytes: Array[Byte], meta: ObjectMeta) =
    puts += 1
    if objects.contains((bucket, key)) then Right(PutResult.AlreadyExists)
    else
      objects((bucket, key)) = (bytes.clone(), meta)
      Right(PutResult.Created)

  def head(bucket: String, key: String) = Right(objects.get((bucket, key)).map(_._2))
  def get(bucket: String, key: String)  = Right(objects.get((bucket, key)).map(_._1.clone()))

  override def list(bucket: String, prefix: String, maxKeys: Int) =
    lists += 1
    val all = objects.toList.collect {
      case ((b, k), (bytes, _)) if b == bucket && k.startsWith(prefix) =>
        ListedObject(k, bytes.length.toLong)
    }
    Right(all.sortBy(_.key).take(if maxKeys == Int.MaxValue then maxKeys else maxKeys + 1))

  def text(key: String): String =
    new String(objects.collectFirst { case ((_, k), v) if k == key => v._1 }.get, "UTF-8")
  def keys: List[String] = objects.keys.map(_._2).toList

/** Evaluates [[Condition.holds]], the reference semantics of the DynamoDB adapter's expressions. */
final class InMemoryKeyValueStore(tables: DynamoTables, extra: Map[String, TableSchema] = Map.empty)
    extends KeyValueStore
    with LocalFake:
  private val schemas: Map[String, TableSchema] = Map(
    tables.runLedger        -> DynamoSchemas.RunLedger,
    tables.entityLinkCache  -> DynamoSchemas.EntityLinkCache,
    tables.querySession     -> DynamoSchemas.QuerySession,
    tables.evidenceBundle   -> DynamoSchemas.EvidenceBundle,
    tables.artifactRegistry -> DynamoSchemas.ArtifactRegistry
  ) ++ extra
  val data       = mutable.Map.empty[(String, List[Attr]), Item]
  var conditions = List.empty[(String, Condition)]

  private def keyOf(table: String, item: Item): List[Attr] =
    val s = schemas(table)
    (s.partitionKey :: s.sortKey.toList).map(k => item.getOrElse(k, sys.error(s"missing key $k")))

  def put(table: String, item: Item, condition: Condition) =
    conditions :+= (table -> condition)
    val k = (table, keyOf(table, item))
    if condition.holds(data.get(k)) then
      data(k) = item
      Right(())
    else Left(StoreFailure.ConditionFailed(s"condition failed: $condition"))

  def get(table: String, key: Item) = Right(data.get((table, keyOf(table, key))))

  def items(table: String): List[Item] = data.collect { case ((t, _), i) if t == table => i }.toList

/** `status(loadId)` is the job status reported by `loadStatus`; `startFailure` makes `startLoad`
  * fail (every call is still recorded).
  */
final class FakeBulkLoader extends GraphBulkLoader with LocalFake:
  var requests                           = List.empty[BulkLoadRequest]
  var statusCalls                        = List.empty[String]
  var status: String => String           = _ => "LOAD_COMPLETED"
  var startFailure: Option[StoreFailure] = None
  def startLoad(r: BulkLoadRequest)      =
    requests :+= r
    startFailure.toLeft(s"load-${requests.size}")
  def loadStatus(id: String) =
    statusCalls :+= id
    Right(s"""{"overallStatus":{"status":"${status(id)}"}}""")

final class FakeGraphQueryPort(results: ujson.Value) extends GraphQueryPort with LocalFake:
  var calls                                          = List.empty[(String, String)]
  def execute(query: String, parametersJson: String) =
    calls :+= (query -> parametersJson)
    Right(results)

/** `fail(index, keys, attempt)` may return a failure for one put call. */
final class InMemoryVectorStore(
    fail: (String, Seq[String], Int) => Option[StoreFailure] = (_, _, _) => None
) extends VectorStore
    with LocalFake:
  val vectors  = mutable.Map.empty[(String, String), VectorRecord]
  var putCalls = List.empty[(String, Seq[String])]

  def putVectors(bucket: String, index: String, vs: Seq[VectorRecord]) =
    putCalls :+= (index -> vs.map(_.key))
    fail(index, vs.map(_.key), putCalls.size) match
      case Some(f) => Left(f)
      case None    =>
        vs.foreach(v => vectors((index, v.key)) = v)
        Right(())

  def query(
      bucket: String,
      index: String,
      vector: Vector[Float],
      topK: Int,
      filter: Option[ujson.Value]
  ) =
    Right(
      vectors
        .collect { case ((i, k), v) if i == index => VectorHit(k, None, Map.empty) }
        .toList
        .take(topK)
    )

/** Deterministic local embedder: SHA-256 of the text, expanded to `dimensions` floats in [-1, 1].
  */
final class DeterministicEmbedder(val modelId: String, val dimensions: Int)
    extends Embedder
    with LocalFake:
  val modelVersion              = "local-fake-sha256-v1"
  var calls                     = List.empty[Int]
  def embed(texts: Seq[String]) =
    calls :+= texts.size
    Right(texts.map { t =>
      val h = Hashing.sha256Hex(t)
      Vector.tabulate(dimensions)(i =>
        (Integer.parseInt(h.substring((i * 2) % 64, (i * 2) % 64 + 2), 16) - 128) / 128f
      )
    })

final class MapRowSource(rows: Map[String, Seq[Row]]) extends TableRowSource with LocalFake:
  def rows(m: LoadManifest, t: LoadTable) = rows.get(t.table).toRight(s"no rows for ${t.table}")

final class RecordingSleeper extends Sleeper:
  var sleeps                = List.empty[Long]
  def sleep(ms: Long): Unit = sleeps :+= ms

final class FixedClock(var now: Long) extends Clock:
  def nowMillis(): Long = now

object FakeWorld:
  def optIn: LoadMode = LoadMode.LocalFakeTest(LocalFakeOptIn())
