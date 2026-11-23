package scholarchain.rag

import java.nio.charset.StandardCharsets.UTF_8
import org.scalatest.funsuite.AnyFunSuite
import scholarchain.core.{Hashing, SummaryKind}
import scholarchain.core.GraphIds.*
import scholarchain.rag.RagFixtures.{*, given}
import scholarchain.storage.*

/** Retrieval smoke test (Phase 8 deliverable 5): render → permission → plan → write through the
  * rag-owned doubles → query → the retriever re-checks every hit → semantic context.
  *
  * The embedder is [[FakeHashEmbedder]], a clearly labelled FAKE (hashed bag of words, not a
  * model), and the stores are the rag-owned in-memory doubles of the storage ports
  * ([[InMemoryRagVectorStore]], [[InMemoryRagObjectStore]]). These tests verify PLUMBING AND
  * FILTERING ONLY, NOT semantic quality. A smoke test with a real embedding model is still needed
  * before any claim about retrieval quality.
  */
class RetrievalSmokeSpec extends AnyFunSuite:
  private def get[A](e: Either[List[String], A]): A =
    e.fold(es => fail(es.mkString("; ")), identity)

  private val embedder =
    FakeHashEmbedder(settings.vectors.embeddingModelId, settings.vectors.embeddingDimensions)
  private lazy val ev = get(EmbeddingVersion.resolve(settings.vectors, embedder))
  private val m1      = metrics(r1.value, Some(2.0))
  private val m3      = metrics(r3.value, Some(1.0))
  private val dataBkt = settings.s3.dataBucket
  private val vecBkt  = settings.vectors.bucket
  private val rIndex  = "researcher-profile-v1"

  private lazy val docs: List[RenderedDoc] = List(
    Templates.researcherProfile(m1, names, List(edge12, edge23), params),
    Templates.researcherProfile(m2, names, List(edge12, edge23), params),
    Templates.researcherProfile(m3, names, List(edge12, edge23), params),
    Templates.communityProfile(stats, members, List(m1, m2, m3), names, params),
    Templates.collaborationPath(pathRow, names, params),
    Templates.workSummary(work1, authored1, names, venues, params)
  ).map(get)

  private final class World(applyFilter: Boolean = true):
    val vectors                      = InMemoryRagVectorStore(applyFilter)
    val objects                      = InMemoryRagObjectStore()
    val planned: List[PlannedVector] =
      docs.map(d => get(VectorDocPlanner.plan(embeddable(d), settings, ev, planRunId)))
    planned.foreach(p =>
      RagTestWriter
        .write(p, settings, objects, vectors, embedder, planRunId)
        .fold(f => fail(f.message), identity)
    )
    val retriever = SemanticRetriever(settings, vectors, objects, embedder)
    def retrieve(q: SemanticQuery): RetrievalResult              = get(retriever.retrieve(q))
    def plannedFor(kind: DocKind, entity: String): PlannedVector =
      planned
        .find(p =>
          p.key.startsWith(s"${RagKeys.Namespace}:${kind.wire}:") &&
            p.metadata(RagVectorMetadata.EntityId) == MetaValue.MStr(entity)
        )
        .get

  private def researchers(entities: List[String] = Nil, window: Option[String] = Some(wl)) =
    SemanticQuery(
      "Alice Example coauthors joint works",
      List(DocKind.ResearcherProfile),
      window,
      entities,
      10
    )

  test("end to end: plan, write, query, re-check every hit, build the semantic context") {
    val w   = World()
    val res = w.retrieve(researchers())
    assert(res.rejections.isEmpty, res.rejections)
    assert(res.descriptions.map(_.entityId).toSet == Set(r1.value, r2.value, r3.value))
    res.descriptions.foreach { d =>
      val p = w.planned.find(_.key == d.key).get
      assert(d.key.startsWith(RagKeys.Namespace + ":researcher:"))
      assert(d.text == p.text && d.textSha256 == p.textSha256)
      assert(d.evidenceRef == p.record.key && d.evidenceTotal == p.evidenceTotal)
      assert(d.retrievalStep.startsWith(s"vector:$rIndex:rank-"))
      // provenance travels render -> plan -> retrieve (F3)
      val pv = d.provenance
      assert(pv("input.runId") == runId.value)
      assert(pv("input.datasetId") == "example-dataset")
      assert(pv("input.datasetVersion") == "2026-11-01")
      assert(pv("template.id") == TemplateIds.ResearcherProfile)
      assert(pv("template.version") == TemplateVersions.ResearcherProfile)
      assert(pv("template.topCoauthors") == params.topCoauthors.toString)
      assert(pv("permission.textType") == "bibliographic-metadata")
      assert(pv("permission.sources") == "crossref,dblp,openalex,orcid")
      assert(pv("permission.manifestPath") == TextPolicy.ManifestPath)
      assert(pv("embedding.modelVersion") == FakeHashEmbedder.Version)
      assert(pv("plan.runId") == planRunId.value)
      assert(pv("evidence.recordUri") == s"s3://$dataBkt/${p.record.key}")
    }
    assert(res.provenance("retrieval.embeddingModelVersion") == FakeHashEmbedder.Version)
    // the store was asked to filter
    assert(w.vectors.queries.map(_._1).toList == List(rIndex))
    assert(w.vectors.queries.head._2.exists(_.obj.contains("$and")))
    // semantic context: graph facts and untrusted descriptions, apart
    val r2Doc = docs(1)
    val ctx   = get(
      SemanticContext.build(
        GraphFact.fromDoc(r2Doc, "graph:researcher_metrics"),
        res.descriptions,
        res.provenance
      )
    )
    val json = ujson.read(ctx.toJson)
    assert(json("graphFacts").arr.nonEmpty)
    val ds = json("semanticDescriptions").arr
    assert(ds.size == 3 && ds.forall(_("untrusted").bool))
    assert(ds.forall(_("provenance")("input.runId").str == runId.value))
  }

  test("filters narrow by entity, window and kind; the store applies them and rag re-checks") {
    val w   = World()
    val one = w.retrieve(researchers(List(r2.value)))
    assert(one.descriptions.map(_.entityId) == List(r2.value) && one.rejections.isEmpty)
    val none = w.retrieve(researchers(window = Some("2018-2019")))
    assert(none.descriptions.isEmpty && none.rejections.isEmpty)
    val works = w.retrieve(
      SemanticQuery("A Paper About Examples", List(DocKind.WorkSummary), None, Nil, 5)
    )
    assert(works.descriptions.map(_.entityId) == List(w1.value))
    assert(works.descriptions.head.window.isEmpty)
    assert(works.descriptions.head.retrievalStep.startsWith("vector:paper-abstract-v1:"))
    // a store that ignores the filter cannot widen the result: rag rejects and records
    val loose = World(applyFilter = false).retrieve(researchers(List(r2.value)))
    assert(loose.descriptions.map(_.entityId) == List(r2.value))
    assert(loose.rejections.map(_.reason).forall(_.startsWith("entity ")))
    assert(loose.rejections.size == 2)
  }

  test("Phase 7 summary vectors in the same index neither overwrite nor are overwritten (F2)") {
    val w      = World(applyFilter = false)
    val sid    = ok(SummaryId.of(SummaryKind.Researcher, window, r2.value)).value
    val txt    = "Spark summary text of the Phase 7 loader"
    val sha    = Hashing.sha256Hex(txt)
    val phase7 = Map(
      "kind"        -> MetaValue.MStr("researcher"),
      "entityId"    -> MetaValue.MStr(r2.value),
      "window"      -> MetaValue.MStr(wl),
      "evidenceIds" -> MetaValue.MStrList(List(r2.value)),
      "textKey"     -> MetaValue.MStr(S3Keys(settings.s3).semanticText(rIndex, sid, sha)),
      "textSha256"  -> MetaValue.MStr(sha),
      "runId"       -> MetaValue.MStr(runId.value)
    )
    val before = w.vectors.records(vecBkt, rIndex)
    w.vectors.putVectors(
      vecBkt,
      rIndex,
      List(VectorRecord(sid, embedder.embed(List(txt)).toOption.get.head, phase7))
    )
    val after = w.vectors.records(vecBkt, rIndex)
    assert(after.size == before.size + 1)
    assert(before.forall((k, v) => after(k) == v)) // no rag vector was touched
    assert(!before.contains(sid))
    val res = w.retrieve(researchers())
    assert(res.descriptions.size == 3 && !res.descriptions.exists(_.key == sid))
    assert(res.rejections.exists(r => r.key == sid && r.reason.contains("rag namespace")))
  }

  test("a hit whose key disagrees with its metadata is rejected and recorded (F7)") {
    val w  = World()
    val p3 = w.plannedFor(DocKind.ResearcherProfile, r3.value)
    w.vectors.tamper(vecBkt, rIndex, p3.key)(
      _ + (RagVectorMetadata.EntityId -> MetaValue.MStr(r1.value))
    )
    val res = w.retrieve(researchers(List(r1.value)))
    assert(
      res.descriptions.map(_.key) == List(w.plannedFor(DocKind.ResearcherProfile, r1.value).key)
    )
    assert(
      res.rejections.exists(r =>
        r.key == p3.key && r.reason.contains("vector key does not match its metadata")
      )
    )
  }

  test("a tampered text or doc record in S3 is rejected and recorded") {
    val w  = World()
    val p2 = w.plannedFor(DocKind.ResearcherProfile, r2.value)
    w.objects.tamper(dataBkt, p2.record.key, "{\"format\":\"forged\"}".getBytes(UTF_8))
    val p1 = w.plannedFor(DocKind.ResearcherProfile, r1.value)
    w.objects.tamper(
      dataBkt,
      p1.textKey,
      (p1.text + "Publications in window (p_r): 999").getBytes(UTF_8)
    )
    val res = w.retrieve(researchers())
    assert(res.descriptions.map(_.entityId) == List(r3.value))
    assert(
      res.rejections.exists(r => r.key == p2.key && r.reason.contains("record does not match"))
    )
    assert(res.rejections.exists(r => r.key == p1.key && r.reason.contains("textSha256")))
  }

  test("abstract chunks: synthetic permitted text is retrievable with its permission basis") {
    val chunks = Chunker
      .chunk(
        SourceText(
          w1.value,
          fixtureSource,
          "2026-11-01",
          TextType.Abstract,
          "Synthetic abstract about graph retrieval and collaboration paths.",
          fixtureAbstractPermission,
          chunkInput
        ),
        ChunkPolicy("chunk-policy-v1", 200, 0)
      )
      .fold(r => fail(r.toString), identity)
    val w = World()
    chunks.foreach { c =>
      val p = get(VectorDocPlanner.plan(EmbeddableDoc.of(c), settings, ev, planRunId))
      RagTestWriter
        .write(p, settings, w.objects, w.vectors, embedder, planRunId)
        .fold(f => fail(f.message), identity)
    }
    val res = w.retrieve(
      SemanticQuery("graph retrieval", List(DocKind.AbstractChunk), None, List(w1.value), 5)
    )
    assert(res.rejections.isEmpty, res.rejections)
    assert(
      res.descriptions.map(_.key) == chunks.map(c =>
        RagKeys.vectorKey(DocKind.AbstractChunk, c.chunkId)
      )
    )
    val pv = res.descriptions.head.provenance
    assert(pv("permission.textType") == "abstract")
    assert(pv("permission.sources") == fixtureSource)
    assert(pv("chunk.policyVersion") == "chunk-policy-v1" && pv("chunk.maxChars") == "200")
    assert(pv("chunk.sourceId") == fixtureSource && pv("input.runId") == runId.value)
    // under the real manifest no source permits abstracts
    assert(
      List("crossref", "dblp", "openalex", "orcid").forall(s =>
        !TextPolicy
          .decide(manifest, List(s), TextType.Abstract)
          .isInstanceOf[TextPermission.Permitted]
      )
    )
  }

  /** A store that returns each result list with extra copies of hits (an adversarial store). */
  private final class DuplicatingStore(inner: VectorStore, f: List[VectorHit] => List[VectorHit])
      extends VectorStore:
    def putVectors(b: String, i: String, vs: Seq[VectorRecord]) = inner.putVectors(b, i, vs)
    def query(b: String, i: String, v: Vector[Float], k: Int, flt: Option[ujson.Value]) =
      inner.query(b, i, v, k, flt).map(f)

  test("a duplicate hit (same key twice) yields one description and a recorded rejection (TE-4)") {
    val w     = World()
    val twice = SemanticRetriever(
      settings,
      DuplicatingStore(w.vectors, hs => hs ++ hs.take(1)),
      w.objects,
      embedder
    )
    val res = get(twice.retrieve(researchers()))
    val ks  = res.descriptions.map(_.key)
    assert(ks.distinct == ks, ks)
    assert(ks.toSet == w.retrieve(researchers()).descriptions.map(_.key).toSet)
    val dup = res.rejections.filter(_.reason.contains("duplicate hit"))
    assert(dup.size == 1 && ks.contains(dup.head.key), res.rejections)
    // steps are numbered once per distinct document
    assert(
      res.descriptions.map(_.retrievalStep) ==
        ks.indices.map(i => Retrieval.step(rIndex, i + 1)).toList
    )
    // copies that disagree in metadata: every copy is rejected, none is used
    val conflicting = SemanticRetriever(
      settings,
      DuplicatingStore(
        w.vectors,
        hs =>
          hs ++ hs.take(1).map(h => h.copy(metadata = h.metadata + ("window" -> ujson.Str("x"))))
      ),
      w.objects,
      embedder
    )
    val c = get(conflicting.retrieve(researchers()))
    assert(!c.descriptions.exists(_.key == dup.head.key))
    assert(c.rejections.count(_.key == dup.head.key) == 2, c.rejections)
  }
