package scholarchain.rag

import java.nio.charset.StandardCharsets.UTF_8
import org.scalatest.funsuite.AnyFunSuite
import scholarchain.core.{Hashing, SummaryKind}
import scholarchain.core.GraphIds.*
import scholarchain.rag.RagFixtures.{*, given}
import scholarchain.storage.*

/** Pure retrieval checks: the store filter and the re-check of every hit.
  *
  * These tests verify plumbing and filtering only, NOT semantic quality: no embedding is computed
  * here at all. The end-to-end smoke test is [[RetrievalSmokeSpec]] (rag-owned doubles and a
  * clearly labelled FAKE embedder). A smoke test with a real embedding model is still needed before
  * any claim about retrieval quality.
  */
class RetrievalSpec extends AnyFunSuite:
  private def get[A](e: Either[List[String], A]): A =
    e.fold(es => fail(es.mkString("; ")), identity)

  private lazy val planned = get(
    VectorDocPlanner.plan(
      embeddable(get(Templates.researcherProfile(m2, names, List(edge12), params))),
      settings,
      stubEmbedding,
      planRunId
    )
  )
  private val index = "researcher-profile-v1"
  private val keys  = S3Keys(settings.s3)
  private val q     =
    SemanticQuery("who collaborates with Ada", List(DocKind.ResearcherProfile), Some(wl), Nil, 5)

  private def hit(
      md: Map[String, MetaValue] = planned.metadata,
      key: String = planned.key,
      d: Option[Double] = Some(0.1)
  ) =
    VectorHit(key, d, md.map((k, v) => k -> v.json))
  private lazy val stored: Map[String, Array[Byte]] = Map(
    planned.textKey    -> planned.text.getBytes(UTF_8),
    planned.record.key -> planned.record.json.getBytes(UTF_8)
  )
  private def fetchFrom(m: Map[String, Array[Byte]]) = (k: String) => Right(m.get(k))
  private def accept(
      h: VectorHit,
      query: SemanticQuery = q,
      fetch: String => Either[String, Option[Array[Byte]]] = fetchFrom(stored)
  ) =
    Retrieval.accept(
      index,
      h,
      query.kinds,
      query,
      stubEmbedding,
      settings.vectors.indexes,
      keys,
      fetch
    )
  private def reason(h: VectorHit, query: SemanticQuery = q) =
    accept(h, query).left.map(_.reason).left.getOrElse("accepted")

  test("filter: kind, embedding model, window and entities, all from the query and config") {
    val f = Retrieval.filter(
      List(DocKind.ResearcherProfile),
      q.copy(entityIds = List(r2.value, r1.value)),
      stubEmbedding
    )
    val conds = f("$and").arr.toList
    assert(conds.contains(ujson.Obj("kind" -> ujson.Obj("$eq" -> "researcher"))))
    assert(conds.contains(ujson.Obj("embeddingModel" -> ujson.Obj("$eq" -> stubEmbedding.label))))
    assert(conds.contains(ujson.Obj("window" -> ujson.Obj("$eq" -> wl))))
    val ids = List(r1.value, r2.value).sorted(using scholarchain.core.IdOrder)
    assert(conds.contains(ujson.Obj("entityId" -> ujson.Obj("$in" -> ujson.Arr.from(ids)))))
    val two = Retrieval.filter(
      List(DocKind.AbstractChunk, DocKind.WorkSummary),
      q.copy(window = None),
      stubEmbedding
    )
    assert(
      two("$and").arr.head == ujson.Obj(
        "kind" -> ujson.Obj("$in" -> ujson.Arr("abstract-chunk", "work"))
      )
    )
    assert(two("$and").arr.size == 2)
  }

  test("a valid hit is accepted with its text, evidence IDs, distance and provenance") {
    val d = accept(hit()).fold(r => fail(r.toString), identity)
    assert(d.text == planned.text)
    assert(d.entityId == r2.value && d.window.contains(wl) && d.kind == DocKind.ResearcherProfile)
    assert(d.evidenceIds.contains(e12) && d.distance.contains(0.1))
    assert(d.template == TemplateVersions.ResearcherProfile && d.runId == planRunId.value)
    assert(d.evidenceRef == planned.record.key && d.evidenceTotal == planned.evidenceTotal)
    assert(d.provenance == planned.provenance)
  }

  test("hits are re-checked: a store that ignores the filter cannot widen the result") {
    def rejected(h: VectorHit, query: SemanticQuery = q) = accept(h, query).left.map(_.reason)
    val md                                               = planned.metadata
    assert(
      rejected(hit(md + (RagVectorMetadata.EmbeddingModel -> MetaValue.MStr("other@v1")))).isLeft
    )
    assert(rejected(hit(md - RagVectorMetadata.EmbeddingModel)).isLeft)
    assert(rejected(hit(md + (RagVectorMetadata.Window -> MetaValue.MStr("2018-2019")))).isLeft)
    assert(rejected(hit(md + (RagVectorMetadata.Kind -> MetaValue.MStr("community")))).isLeft)
    assert(rejected(hit(), q.copy(entityIds = List(r1.value))).isLeft)
    assert(
      rejected(hit(md + (RagVectorMetadata.EvidenceIds -> MetaValue.MStrList(List("bad"))))).isLeft
    )
    assert(rejected(hit(md + (RagVectorMetadata.EvidenceIds -> MetaValue.MStrList(Nil)))).isLeft)
  }

  test("a key outside the rag namespace is rejected, even with valid metadata (F2)") {
    val sid = ok(SummaryId.of(SummaryKind.Researcher, window, r2.value)).value
    assert(reason(hit(key = sid)).contains("not in the rag namespace"))
    assert(reason(hit(key = "rag:v2:researcher:" + sid)).contains("not in the rag namespace"))
  }

  test("the vector key must match its metadata: entity, window and kind (F7)") {
    val md = planned.metadata
    // a hit keyed for r2 that claims entity r1 passes a query for r1 unless the key is checked
    val forR1 = q.copy(entityIds = List(r1.value))
    assert(
      reason(hit(md + (RagVectorMetadata.EntityId -> MetaValue.MStr(r1.value))), forR1)
        .contains("vector key does not match its metadata")
    )
    // a window in the metadata that the key does not carry
    val w19 = q.copy(window = Some("2018-2019"))
    assert(
      reason(hit(md + (RagVectorMetadata.Window -> MetaValue.MStr("2018-2019"))), w19)
        .contains("vector key does not match its metadata")
    )
    // a key of another kind in the right index
    val workKey = RagKeys.vectorKey(DocKind.WorkSummary, w1.value)
    assert(reason(hit(key = workKey)).contains("vector key does not match its metadata"))
  }

  test("text must be at the derived S3 key and hash to textSha256") {
    val md = planned.metadata
    assert(
      accept(
        hit(md + (VectorMetadata.TextKey -> MetaValue.MStr("semantic-context/elsewhere.txt")))
      ).isLeft
    )
    assert(
      accept(hit(), fetch = fetchFrom(Map.empty)).left.exists(_.reason == "text object missing")
    )
    val tampered =
      stored + (planned.textKey -> (planned.text + "Publications in window (p_r): 999").getBytes(
        UTF_8
      ))
    assert(accept(hit(), fetch = fetchFrom(tampered)).left.exists(_.reason.contains("textSha256")))
    assert(accept(hit(), fetch = _ => Left("throttled")).isLeft)
  }

  test("the doc record must be at its derived key, hash correctly and repeat the metadata") {
    val md = planned.metadata
    assert(
      accept(hit(), fetch = fetchFrom(stored - planned.record.key)).left
        .exists(_.reason == "record object missing")
    )
    assert(reason(hit(md - RagVectorMetadata.DocRecord)).contains("docRecord"))
    val forged =
      stored + (planned.record.key -> "{\"format\":\"x\"}".getBytes(UTF_8))
    assert(
      accept(hit(), fetch = fetchFrom(forged)).left
        .exists(_.reason.contains("record does not match"))
    )
    // a well-formed record at a valid key that disagrees with the metadata
    val rec    = DocRecord.parse(planned.record.json).fold(e => fail(e), identity)
    val json   = DocRecord.render(rec.copy(runId = runId.value))
    val sha    = Hashing.sha256Hex(json)
    val recKey = keys.semanticText(index, RagKeys.recordRef(planned.key), sha)
    val other  = stored + (recKey -> json.getBytes(UTF_8))
    assert(
      accept(
        hit(md + (RagVectorMetadata.DocRecord -> MetaValue.MStr(recKey))),
        fetch = fetchFrom(other)
      ).left
        .exists(_.reason.contains("record disagrees with metadata: runId"))
    )
  }

  test(
    "ranking does not trust store order: distance, missing distance last, then key; padded steps"
  ) {
    val hs = List(
      hit(d = None, key = "a"),
      hit(d = Some(0.5), key = "c"),
      hit(d = Some(0.5), key = "b"),
      hit(d = Some(0.1), key = "z")
    )
    assert(Retrieval.rank(hs).map(_.key) == List("z", "b", "c", "a"))
    assert(Retrieval.step(index, 2) == "vector:researcher-profile-v1:rank-000002")
    assert(Retrieval.step(index, 10) > Retrieval.step(index, 9))
  }

  test("query validation") {
    assert(q.errors.isEmpty)
    assert(q.copy(text = " ").errors.nonEmpty)
    assert(q.copy(kinds = Nil).errors.nonEmpty)
    assert(q.copy(topK = 0).errors.nonEmpty)
    assert(q.copy(window = Some("2021")).errors.nonEmpty)
  }

  // ------------------------------------------------------------------ fix batch (TE-2, -5, -6, -7)
  /** A store state for `base` that is CONSISTENT in everything the forger controls (text and record
    * at the locations derived from the key, correct hashes, record repeating the metadata); only
    * the attack in `md` and `rec` can make retrieval reject it.
    */
  private def forged(
      base: PlannedVector,
      key: String = null,
      text: String = null,
      md: Map[String, MetaValue] => Map[String, MetaValue] = identity,
      rec: DocRecord.Parsed => DocRecord.Parsed = identity
  ): (VectorHit, Map[String, Array[Byte]]) =
    val k       = Option(key).getOrElse(base.key)
    val t       = Option(text).getOrElse(base.text)
    val textSha = Hashing.sha256Hex(t)
    val textLoc = keys.semanticText(base.index, k, textSha)
    val p0      = DocRecord.parse(base.record.json).fold(e => fail(e), identity)
    val json    = DocRecord.render(rec(p0.copy(vectorKey = k, textSha256 = textSha)))
    val recLoc  = keys.semanticText(base.index, RagKeys.recordRef(k), Hashing.sha256Hex(json))
    val meta    = md(
      base.metadata ++ Map(
        VectorMetadata.TextKey      -> MetaValue.MStr(textLoc),
        VectorMetadata.TextSha256   -> MetaValue.MStr(textSha),
        RagVectorMetadata.DocRecord -> MetaValue.MStr(recLoc)
      )
    )
    (
      VectorHit(k, Some(0.1), meta.map((a, b) => a -> b.json)),
      Map(textLoc -> t.getBytes(UTF_8), recLoc -> json.getBytes(UTF_8))
    )

  private def acceptIn(
      idx: String,
      f: (VectorHit, Map[String, Array[Byte]]),
      query: SemanticQuery
  ) =
    Retrieval.accept(
      idx,
      f._1,
      query.kinds,
      query,
      stubEmbedding,
      settings.vectors.indexes,
      keys,
      fetchFrom(f._2)
    )

  private lazy val chunkPlanned = get(
    VectorDocPlanner.plan(
      EmbeddableDoc.of(
        Chunker
          .chunk(
            SourceText(
              w1.value,
              fixtureSource,
              "2026-11-01",
              TextType.Abstract,
              "Synthetic permitted text for a retrieval check.",
              fixtureAbstractPermission,
              chunkInput
            ),
            ChunkPolicy("chunk-policy-v1", 100, 0)
          )
          .fold(r => fail(r.toString), identity)
          .head
      ),
      settings,
      stubEmbedding,
      planRunId
    )
  )
  private val chunkQ = SemanticQuery("synthetic text", List(DocKind.AbstractChunk), None, Nil, 5)

  test("an abstract-chunk key must be the ChunkId of its text and recorded provenance (TE-2)") {
    val honest = acceptIn(chunkPlanned.index, forged(chunkPlanned), chunkQ)
    assert(honest.isRight, honest) // control
    val because = "vector key does not match its chunk"
    // the chunk of w1, consistently relabelled as a chunk of w2 (metadata and record)
    val relabelled = forged(
      chunkPlanned,
      md = _ + (RagVectorMetadata.EntityId -> MetaValue.MStr(w2.value)),
      rec = _.copy(entityId = w2.value)
    )
    val res = acceptIn(chunkPlanned.index, relabelled, chunkQ.copy(entityIds = List(w2.value)))
    assert(res.left.exists(_.reason.contains(because)), res)
    // relabelled, with the record's chunk provenance rewritten to w2 as well
    val rewritten = forged(
      chunkPlanned,
      md = _ + (RagVectorMetadata.EntityId -> MetaValue.MStr(w2.value)),
      rec =
        p => p.copy(entityId = w2.value, provenance = p.provenance + ("chunk.workId" -> w2.value))
    )
    assert(acceptIn(chunkPlanned.index, rewritten, chunkQ).left.exists(_.reason.contains(because)))
    // a chk: key that is the ChunkId of nothing
    val bogus = RagKeys.vectorKey(DocKind.AbstractChunk, "chk:" + "a" * 64)
    assert(
      acceptIn(chunkPlanned.index, forged(chunkPlanned, key = bogus), chunkQ).left
        .exists(_.reason.contains(because))
    )
    // other text under the chunk's key
    assert(
      acceptIn(chunkPlanned.index, forged(chunkPlanned, text = "Other text."), chunkQ).left
        .exists(_.reason.contains(because))
    )
  }

  test("a NaN, infinite or negative distance is rejected and recorded (TE-5)") {
    List(Double.NaN, Double.PositiveInfinity, Double.NegativeInfinity, -1.0, -1e-9).foreach { d =>
      val r = accept(hit(d = Some(d)))
      assert(r.left.exists(_.reason.contains("is not a finite number >= 0")), s"$d: $r")
      assert(r.left.exists(_.key == planned.key))
    }
    List(Some(0.0), Some(1e300), None).foreach(d => assert(accept(hit(d = d)).isRight, d))
  }

  test("metadata outside the rag schema is rejected and recorded (TE-6)") {
    assert(
      reason(hit(planned.metadata + ("injected" -> MetaValue.MStr("payload"))))
        .contains("metadata keys outside the rag schema: injected")
    )
    assert(
      reason(hit(planned.metadata + ("text" -> MetaValue.MStr(planned.text))))
        .contains("outside the rag schema: text")
    )
  }

  test("a record with duplicate evidence IDs (inflated evidenceTotal) is rejected (TE-7)") {
    val f = forged(
      planned,
      rec = p =>
        p.copy(evidenceIds = p.evidenceIds ++ p.evidenceIds, evidenceTotal = p.evidenceTotal * 2)
    )
    val r = acceptIn(index, f, q)
    assert(r.left.exists(_.reason.contains("evidenceIds (duplicates)")), r)
    assert(acceptIn(index, forged(planned), q).isRight) // control
  }
