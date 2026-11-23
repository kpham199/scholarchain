package scholarchain.rag

import java.nio.charset.StandardCharsets.UTF_8
import org.scalatest.funsuite.AnyFunSuite
import scholarchain.core.{Hashing, Ids, SourceType, StorageSettings, SummaryKind}
import scholarchain.core.GraphIds.*
import scholarchain.core.Ids.*
import scholarchain.rag.RagFixtures.{*, given}
import scholarchain.storage.*

/** Embedding versioning, the rag key namespace, the vector metadata schema and the full-evidence
  * record, against the Phase 7 storage contracts (`VectorIndexKind`, `VectorMetadata`,
  * `S3VectorsLimits`, `S3Keys`).
  */
class VectorDocsSpec extends AnyFunSuite:
  private def get[A](e: Either[List[String], A]): A =
    e.fold(es => fail(es.mkString("; ")), identity)

  private lazy val profileDoc =
    get(Templates.researcherProfile(m2, names, List(edge12, edge23), params))
  private lazy val profile = embeddable(profileDoc)
  private lazy val chunk   = EmbeddableDoc.of(
    Chunker
      .chunk(
        SourceText(
          w1.value,
          fixtureSource,
          "2026-11-01",
          TextType.Abstract,
          "Synthetic permitted text.",
          fixtureAbstractPermission,
          chunkInput
        ),
        ChunkPolicy("chunk-policy-v1", 100, 0)
      )
      .fold(r => fail(r.toString), identity)
      .head
  )
  private def plan(
      d: EmbeddableDoc,
      s: StorageSettings = settings,
      cap: Int = EvidenceCap.Default
  ) =
    VectorDocPlanner.plan(d, s, stubEmbedding, planRunId, cap)

  test("index names come from config, never from code") {
    val renamed = settingsWith(
      Map(
        "storage.vectorIndexes.researcherProfile" -> "researcher-profile-v9",
        "storage.vectorIndexes.paperAbstract"     -> "paper-abstract-v9"
      )
    )
    assert(get(plan(profile)).index == "researcher-profile-v1")
    assert(get(plan(profile, renamed)).index == "researcher-profile-v9")
    assert(get(plan(chunk, renamed)).index == "paper-abstract-v9")
  }

  test("each document kind maps to one of the five indexes; topic-institution has no source") {
    val names = DocKind.values.map(_.index.indexName(settings.vectors.indexes)).toSet
    assert(
      names == Set(
        "researcher-profile-v1",
        "collaboration-community-v1",
        "collaboration-path-v1",
        "paper-abstract-v1"
      )
    )
    assert(!DocKind.values.exists(_.index == VectorIndexKind.TopicInstitutionSummary))
    DocKind.values.flatMap(k => k.summaryKind.map(k -> _)).foreach { (k, s) =>
      assert(VectorIndexKind.forSummary(s) == k.index) // the Phase 7 routing of summary kinds
      assert(k.wire == s.wire)
    }
  }

  test("embedding version: model ID and dimensions must equal config; version is required") {
    val vs = settings.vectors
    assert(
      EmbeddingVersion.resolve(vs, "example-embedding-model", "stub-v1", 8) ==
        Right(EmbeddingVersion("example-embedding-model", "stub-v1", 8))
    )
    assert(EmbeddingVersion.resolve(vs, "another-model", "stub-v1", 8).isLeft)
    assert(EmbeddingVersion.resolve(vs, "example-embedding-model", "stub-v1", 16).isLeft)
    assert(EmbeddingVersion.resolve(vs, "example-embedding-model", " ", 8).isLeft)
    assert(EmbeddingVersion.resolve(vs, "example-embedding-model", "a@b", 8).isLeft)
    val other = settingsWith(Map("models.embeddingModelId" -> "configured-elsewhere"))
    assert(EmbeddingVersion.resolve(other.vectors, "example-embedding-model", "stub-v1", 8).isLeft)
  }

  test("rag vector keys have their own namespace and never equal a Phase 7 SummaryId key (F2)") {
    val p   = get(plan(profile))
    val sid = ok(SummaryId.of(SummaryKind.Researcher, window, r2.value)).value
    assert(p.key == s"rag:v1:researcher:$sid")
    assert(p.key != sid && SummaryId.parse(p.key).isLeft)
    assert(RagKeys.parse(p.key) == Right((DocKind.ResearcherProfile, sid)))
    val c = get(plan(chunk))
    assert(c.key.startsWith("rag:v1:abstract-chunk:chk:"))
    val w =
      get(plan(embeddable(get(Templates.workSummary(work1, authored1, names, venues, params)))))
    assert(w.key == s"rag:v1:work:${w1.value}")
    // the namespace is checked: a bare SummaryId is not a rag key
    assert(
      RagKeys
        .errors(sid, DocKind.ResearcherProfile, r2.value, Some(wl))
        .exists(_.contains("rag namespace"))
    )
    assert(RagKeys.parse("rag:v1:nope:x").isLeft && RagKeys.parse("rag:v1:researcher:").isLeft)
  }

  test("metadata schema: shared keys plus embeddingModel, template and docRecord, within bounds") {
    val p = get(plan(profile))
    assert(p.metadata.keySet == RagVectorMetadata.AllKeys.toSet)
    assert(p.metadata.size <= S3VectorsLimits.MaxMetadataKeysUnverified)
    assert(VectorMetadata.errors(p.metadata, p.text, VectorDocPlanner.TextColumn).isEmpty)
    assert(p.metadata(RagVectorMetadata.Kind) == MetaValue.MStr("researcher"))
    assert(p.metadata(RagVectorMetadata.EntityId) == MetaValue.MStr(r2.value))
    assert(p.metadata(RagVectorMetadata.Window) == MetaValue.MStr(wl))
    assert(
      p.metadata(RagVectorMetadata.EmbeddingModel) == MetaValue.MStr(
        "example-embedding-model@stub-sha256-v1"
      )
    )
    assert(
      p.metadata(RagVectorMetadata.Template) == MetaValue.MStr(TemplateVersions.ResearcherProfile)
    )
    assert(p.metadata(VectorMetadata.RunId) == MetaValue.MStr(planRunId.value))
    p.metadata(RagVectorMetadata.EvidenceIds) match
      case MetaValue.MStrList(xs) => assert(xs.toSet == profile.evidenceIds.toSet)
      case other                  => fail(other.toString)
    assert(p.metadata(RagVectorMetadata.DocRecord) == MetaValue.MStr(p.record.key))
    // the text is never metadata: it lives in S3 at the storage semantic-context key
    assert(!p.metadata.values.exists(_ == MetaValue.MStr(p.text)))
    assert(p.textSha256 == Hashing.sha256Hex(p.text))
    assert(p.textKey == S3Keys(settings.s3).semanticText(p.index, p.key, p.textSha256))
    val c = get(plan(chunk))
    assert(!c.metadata.contains(RagVectorMetadata.Window))
    assert(c.metadata(RagVectorMetadata.Kind) == MetaValue.MStr("abstract-chunk"))
    assert(c.metadata(RagVectorMetadata.Template) == MetaValue.MStr("chunk-policy-v1"))
  }

  test("a hub researcher stays under the metadata limit; full evidence is in the S3 record (F1)") {
    val n    = 1500 // the old schema broke at about 577 coauthor edges
    val hubs = (1 to n).toList.map { i =>
      val other = ResearcherId.fromIdentity(SourceType.Dblp, s"Hub Coauthor $i", s"Hub Coauthor $i")
      val (a, b) = ok(Ids.canonicalPair(r2, other))
      val e      = ok(CoauthorEdgeId.of(a, b, window, "v1")).value
      CoauthorEdgeRow(
        e,
        a.value,
        b.value,
        wl,
        Some((i % 7).toLong),
        Some(2020L),
        Some(2021L),
        List(w1.value)
      )
    }
    val doc = get(Templates.researcherProfile(m2, names, hubs, params))
    val p   = get(plan(embeddable(doc)))
    assert(VectorMetadata.byteSize(p.metadata) < S3VectorsLimits.MaxMetadataBytesUnverified)
    val inMd = p.metadata(RagVectorMetadata.EvidenceIds) match
      case MetaValue.MStrList(xs) => xs
      case other                  => fail(other.toString)
    assert(inMd.size == EvidenceCap.Default)
    // the IDs the text cites come first: every listed coauthor and its edge is in metadata
    val cited = idsIn(doc.text).filter(doc.evidenceIds.contains)
    assert(cited.size >= 2 * params.topCoauthors && cited.forall(inMd.contains))
    // the reference points at the full evidence
    assert(p.evidenceTotal == doc.evidenceIds.size && p.evidenceTotal > n)
    assert(
      p.record.key == S3Keys(settings.s3)
        .semanticText(p.index, RagKeys.recordRef(p.key), p.record.sha256)
    )
    assert(p.record.sha256 == Hashing.sha256Hex(p.record.json.getBytes(UTF_8)))
    val rec = DocRecord.parse(p.record.json).fold(e => fail(e), identity)
    assert(rec.evidenceIds.toSet == doc.evidenceIds.toSet && rec.evidenceTotal == p.evidenceTotal)
    assert(hubs.map(_.edgeId).forall(rec.evidenceIds.toSet.contains))
    assert(rec.vectorKey == p.key && rec.textSha256 == p.textSha256)
    assert(p.provenance("evidence.total") == p.evidenceTotal.toString)
    assert(p.provenance("evidence.inMetadata") == EvidenceCap.Default.toString)
  }

  test("provenance is carried from render through plan into the record (F3)") {
    val p = get(plan(profile))
    val m = p.provenance
    assert(m("input.runId") == runId.value && m("input.datasetId") == "example-dataset")
    assert(m("input.datasetVersion") == "2026-11-01" && m("input.codeVersion") == "0123abc4567def")
    assert(m("template.id") == TemplateIds.ResearcherProfile)
    assert(m("template.version") == TemplateVersions.ResearcherProfile)
    params.asMap.foreach((k, v) => assert(m(k) == v))
    assert(m("permission.textType") == "bibliographic-metadata")
    assert(m("permission.sources") == "crossref,dblp,openalex,orcid")
    assert(
      m(
        "permission.dblp.grounds.license_url"
      ) == "https://creativecommons.org/publicdomain/zero/1.0/"
    )
    assert(m("embedding.modelVersion") == stubEmbedding.modelVersion)
    assert(m("plan.runId") == planRunId.value && m("rag.keyNamespace") == RagKeys.Namespace)
    val rec = DocRecord.parse(p.record.json).fold(e => fail(e), identity)
    assert(rec.provenance == m -- List("evidence.recordKey", "evidence.recordUri"))
    val c = get(plan(chunk)).provenance
    assert(c("chunk.policyVersion") == "chunk-policy-v1" && c("chunk.maxChars") == "100")
    assert(c("chunk.overlapChars") == "0" && c("chunk.normalization") == Chunker.Normalization)
    assert(c("permission.textType") == "abstract" && c("permission.sources") == fixtureSource)
    assert(c("input.runId") == runId.value)
  }

  test("text permission comes from the manifest: unknown sources and wrong bases are refused") {
    // a work drawn from a source the manifest does not list is refused (Unknown)
    val extra = inputRun.copy(sourceIds = inputRun.sourceIds :+ "acm")
    val wd    = get(
      Templates.workSummary(
        work1.copy(sources = List("dblp", "acm")),
        authored1,
        names,
        venues,
        params
      )(using
        extra
      )
    )
    assert(EmbeddableDoc.of(wd, manifest).left.exists(_.exists(_.contains("unknown, refused"))))
    // a hand-built doc with an abstract basis is not a bibliographic document
    val abstractBasis = chunk.permission
    assert(
      plan(profile.copy(permission = abstractBasis)).left
        .exists(_.exists(_.contains("does not cover")))
    )
    assert(plan(profile.copy(textSources = Nil)).isLeft)
  }

  test("keys must agree with kind, entity and window; malformed evidence is refused") {
    assert(plan(profile.copy(kind = DocKind.CommunityProfile)).isLeft)
    assert(plan(profile.copy(window = Some("2019-2020"))).isLeft)
    assert(plan(profile.copy(entityId = r1.value)).isLeft)
    assert(plan(chunk.copy(subjectKey = w1.value)).isLeft)
    assert(plan(profile.copy(evidenceIds = Nil)).isLeft)
    assert(plan(profile.copy(evidenceIds = List("nope:1"))).isLeft)
  }

  test("storage's own metadata check still applies; the cap is bounded") {
    val long = (1 to 300).map(i => s"work:dblp:conf/example/${"P" * 150}$i").toList
    val res  = plan(profile.copy(evidenceIds = long), cap = EvidenceCap.Max)
    assert(res.left.exists(_.contains("metadata too large")))
    assert(plan(profile, cap = 0).isLeft && plan(profile, cap = EvidenceCap.Max + 1).isLeft)
  }

  test("document content IDs change with text, template version and input run only") {
    val d  = profileDoc
    val id = DocIds.of(d, runId.value)
    assert(id == DocIds.of(d, runId.value))
    assert(id.startsWith("chk:"))
    assert(id != DocIds.of(d.copy(templateVersion = "researcher-profile-tpl-v2"), runId.value))
    assert(id != DocIds.of(d.copy(text = d.text + "x"), runId.value))
    assert(id != DocIds.of(d, "another-run"))
  }

  test("a work summary is permitted over every input source, not only the work's own (N2)") {
    // the run read dblp and orcid; the work itself is dblp-only, but author names come from the run
    val run = inputRun.copy(sourceIds = List("dblp", "orcid"))
    val wd  = get(
      Templates.workSummary(work1.copy(sources = List("dblp")), authored1, names, venues, params)(
        using run
      )
    )
    assert(wd.textSources == List("dblp", "orcid"))
    assert(EmbeddableDoc.of(wd, manifest).isRight) // control: both sources permitted
    // the names-only source becomes Unknown: the work summary is refused
    val noOrcid = manifest.copy(sources = manifest.sources.filterNot(_.sourceId == "orcid"))
    assert(
      EmbeddableDoc.of(wd, noOrcid).left.exists(_.exists(_.contains("unknown, refused"))),
      "a work summary embedding names from an Unknown source was permitted"
    )
  }
