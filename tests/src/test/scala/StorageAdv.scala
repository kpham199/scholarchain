package scholarchain.adversarial

import scholarchain.core.*
import scholarchain.storage.*
import scholarchain.storage.StorageFixtures.*

/** Shared helpers for the Phase 7 storage adversarial specs. Every port is in memory; nothing
  * touches AWS, the network or the wall clock (FixedClock, zero jitter, recording sleeper).
  *
  * The `NonFake*` wrappers deliberately do NOT extend [[LocalFake]]: they stand in for real SDK
  * adapters, so the load guard must treat them as production ports. Each counts every call, so a
  * test can prove that a refused load never touched the port.
  */
object StorageAdv:
  def retry: Retry = Retry(settings.retry, RecordingSleeper(), () => 0.0)

  final class NonFakeObjects(inner: ObjectStore = InMemoryObjectStore()) extends ObjectStore:
    var calls                                                             = 0
    def putIfAbsent(b: String, k: String, x: Array[Byte], md: ObjectMeta) =
      calls += 1; inner.putIfAbsent(b, k, x, md)
    def head(b: String, k: String) =
      calls += 1; inner.head(b, k)
    def get(b: String, k: String) =
      calls += 1; inner.get(b, k)

  final class NonFakeKv(inner: KeyValueStore = InMemoryKeyValueStore(settings.dynamo))
      extends KeyValueStore:
    var calls                                                = 0
    def put(table: String, item: Item, condition: Condition) =
      calls += 1; inner.put(table, item, condition)
    def get(table: String, key: Item) =
      calls += 1; inner.get(table, key)

  final class NonFakeBulk(inner: GraphBulkLoader = FakeBulkLoader()) extends GraphBulkLoader:
    var calls                         = 0
    def startLoad(r: BulkLoadRequest) =
      calls += 1; inner.startLoad(r)
    def loadStatus(id: String) =
      calls += 1; inner.loadStatus(id)

  final class NonFakeVectors(inner: VectorStore = InMemoryVectorStore()) extends VectorStore:
    var calls                                                            = 0
    def putVectors(bucket: String, index: String, vs: Seq[VectorRecord]) =
      calls += 1; inner.putVectors(bucket, index, vs)
    def query(
        bucket: String,
        index: String,
        vector: Vector[Float],
        topK: Int,
        filter: Option[ujson.Value]
    ) =
      calls += 1; inner.query(bucket, index, vector, topK, filter)

  final class NonFakeEmbedder(inner: Embedder) extends Embedder:
    var calls                     = 0
    def modelId                   = inner.modelId
    def modelVersion              = inner.modelVersion
    def dimensions                = inner.dimensions
    def embed(texts: Seq[String]) =
      calls += 1; inner.embed(texts)

  final class NonFakeSource(inner: TableRowSource) extends TableRowSource:
    var calls                               = 0
    def rows(m: LoadManifest, t: LoadTable) =
      calls += 1; inner.rows(m, t)

  /** In-memory Neptune load world. `writes` counts every attempted store mutation. */
  final class NeptuneWorld:
    val objects = InMemoryObjectStore()
    val bulk    = FakeBulkLoader()
    val kv      = InMemoryKeyValueStore(settings.dynamo)

    def loader(
        mode: LoadMode = LoadMode.Production,
        o: ObjectStore = objects,
        b: GraphBulkLoader = bulk,
        k: KeyValueStore = kv,
        loaderCv: String = loaderCommit
    ): NeptuneLoader = NeptuneLoader(settings, o, b, k, retry, FixedClock(0L), mode, loaderCv)

    def writes: Int = objects.puts + kv.conditions.size + bulk.requests.size

  /** In-memory S3 Vectors load world. `writes` counts every attempted store mutation and every
    * embedding call.
    */
  final class VectorWorld(s: StorageSettings = settings):
    val objects  = InMemoryObjectStore()
    val vectors  = InMemoryVectorStore()
    val embedder = DeterministicEmbedder(s.vectors.embeddingModelId, s.vectors.embeddingDimensions)
    val kv       = InMemoryKeyValueStore(s.dynamo)

    def loader(
        mode: LoadMode = LoadMode.Production,
        o: ObjectStore = objects,
        v: VectorStore = vectors,
        e: Embedder = embedder,
        k: KeyValueStore = kv,
        loaderCv: String = loaderCommit
    ): VectorLoader = VectorLoader(s, o, v, e, k, retry, FixedClock(0L), mode, loaderCv)

    def writes: Int =
      objects.puts + kv.conditions.size + vectors.putCalls.size + embedder.calls.size

  /** A manifest whose provenance carries `codeVersion`, without re-validating it (the attacks need
    * manifests that core validation would refuse).
    */
  def withCodeVersion(m: LoadManifest, cv: String): LoadManifest =
    m.copy(provenance = m.provenance.copy(codeVersion = cv))
