package scholarchain.adversarial.ragadv

import org.scalatest.funsuite.AnyFunSuite
import scholarchain.core.*
import scholarchain.core.GraphIds.*
import scholarchain.core.Ids.*
import scholarchain.rag.*
import scholarchain.storage.*
import scholarchain.adversarial.ragadv.RagAdv.*

// Threat: a vector whose key only LOOKS like a rag key (wrong version, missing or extra segments,
// separator tricks, case changes, whitespace or Unicode lookalikes) is accepted as a rag document;
// a Phase 7 bare `sum:` vector in the same index leaks into rag results; or a rag key names one
// subject while its metadata (and record) claim another, so an entity or window filter returns the
// wrong document. Contract (rag RagKeys / Retrieval.accept, F2 and F7): keys are
// `rag:v1:<kind wire>:<subject key>`; retrieval rejects and records any hit outside the namespace
// or whose key disagrees with kind, entity or window.
//
// Every forged hit is built by RagAdv.forge, which makes the text, the record and their S3
// locations CONSISTENT with the forged key, so the key check is the only thing that can reject it.
class AdversarialRagKeySpec extends AnyFunSuite:
  private lazy val base     = plan(profileDoc())
  private val researcherSid = sid(SummaryKind.Researcher, window, r2.value)
  private val good          = RagKeys.vectorKey(DocKind.ResearcherProfile, researcherSid)

  /** Malformed keys that resemble `good`, each with the trick it plays. */
  private lazy val lookalikes: List[(String, String)] = List(
    "wrong version v2"            -> good.replace("rag:v1:", "rag:v2:"),
    "version v0"                  -> good.replace("rag:v1:", "rag:v0:"),
    "version V1 (case)"           -> good.replace("rag:v1:", "rag:V1:"),
    "namespace RAG (case)"        -> good.replace("rag:v1:", "RAG:v1:"),
    "kind Researcher (case)"      -> good.replace(":researcher:sum:", ":Researcher:sum:"),
    "missing version segment"     -> good.replace("rag:v1:", "rag:"),
    "missing kind segment"        -> ("rag:v1:" + researcherSid),
    "missing subject"             -> "rag:v1:researcher",
    "empty subject"               -> "rag:v1:researcher:",
    "extra empty segment"         -> good.replace("rag:v1:", "rag:v1::"),
    "double colon before subject" -> good.replace(":researcher:", ":researcher::"),
    "extra trailing segment"      -> (good + ":extra"),
    "trailing colon"              -> (good + ":"),
    "nested namespace"            -> ("rag:v1:" + good),
    "dash separator"              -> good.replace("rag:v1:", "rag-v1:"),
    "slash separator"             -> good.replace("rag:v1:", "rag/v1/"),
    "fullwidth colon U+FF1A"      -> good
      .replace("rag:v1:", u(0x72, 0x61, 0x67, 0xff1a, 0x76, 0x31, 0xff1a)),
    "modifier colon U+A789" -> good
      .replace("rag:v1:", u(0x72, 0x61, 0x67, 0xa789, 0x76, 0x31, 0xa789)),
    "Cyrillic a in rag"          -> good.replace("rag:v1:", "r" + u(0x430) + "g:v1:"),
    "Cyrillic e in researcher"   -> good.replace(":researcher:", ":r" + u(0x435) + "searcher:"),
    "leading space"              -> (" " + good),
    "trailing space"             -> (good + " "),
    "trailing newline"           -> (good + "\n"),
    "embedded NUL"               -> good.replace("rag:v1:", "rag:v1:\u0000"),
    "zero-width space after rag" -> good.replace("rag:v1:", "rag" + u(0x200b) + ":v1:"),
    "BOM prefix"                 -> (u(0xfeff) + good),
    "NBSP inside subject"        -> good.replace("sum:", "sum:" + u(0xa0)),
    "subject is a Phase 7 key of another kind" ->
      RagKeys.vectorKey(DocKind.ResearcherProfile, sid(SummaryKind.Community, window, com)),
    "oversized subject" -> (good + "x" * 4000)
  )

  test(
    "positive control: a well-formed rag key of every kind parses and the honest hit is accepted"
  ) {
    DocKind.values.foreach { k =>
      assert(RagKeys.parse(RagKeys.vectorKey(k, "s")) == Right((k, "s")))
    }
    assert(accept(researcherIndex, forge(base)).isRight)
    assert(accept(researcherIndex, honest(base)).isRight)
  }

  test(
    "lookalike rag keys (version, segments, separators, case, whitespace, Unicode) are refused by RagKeys.errors"
  ) {
    lookalikes.foreach { (trick, k) =>
      val es = RagKeys.errors(k, DocKind.ResearcherProfile, r2.value, Some(wl))
      assert(es.nonEmpty, s"$trick: key '$k' was accepted by RagKeys.errors")
    }
  }

  test(
    "lookalike rag keys with a fully consistent forged store state are rejected and recorded by retrieval"
  ) {
    lookalikes.foreach { (trick, k) =>
      val f   = forge(base, key = k)
      val res = accept(researcherIndex, f)
      assert(res.isLeft, s"$trick: forged hit '$k' was accepted")
      assert(res.left.toOption.get.key == k, s"$trick: rejection does not record the hit key")
    }
  }

  test(
    "a Phase 7 bare sum: key with rag-shaped metadata never appears in rag results and is recorded"
  ) {
    val f     = forge(base, key = researcherSid)
    val store = ScriptedVectorStore(Map(researcherIndex -> List(f.hit, honest(base).hit)))
    val objs  = MapObjectStore(settings.s3.dataBucket, f.objects ++ honest(base).objects)
    val res   = get(SemanticRetriever(settings, store, objs, ConstEmbedder()).retrieve(query()))
    assert(res.descriptions.map(_.key) == List(base.key))
    val rej = res.rejections.filter(_.key == researcherSid)
    assert(rej.size == 1 && rej.head.reason.contains("not in the rag namespace"))
    assert(res.descriptions.forall(_.key.startsWith(RagKeys.Namespace + ":")))
  }

  test("a Phase 7 sum: key with Phase 7 metadata (no rag fields) is rejected and recorded") {
    val phase7 = VectorHit(
      researcherSid,
      Some(0.0),
      Map(
        "kind"        -> ujson.Str("researcher"),
        "entityId"    -> ujson.Str(r2.value),
        "window"      -> ujson.Str(wl),
        "evidenceIds" -> ujson.Arr(e12),
        "textKey"     -> ujson.Str(keys.semanticText(researcherIndex, researcherSid, "0" * 64)),
        "textSha256"  -> ujson.Str("0" * 64),
        "runId"       -> ujson.Str(otherRunId.value)
      )
    )
    val store = ScriptedVectorStore(Map(researcherIndex -> List(phase7)))
    val res   = get(
      SemanticRetriever(
        settings,
        store,
        MapObjectStore(settings.s3.dataBucket, Map.empty),
        ConstEmbedder()
      )
        .retrieve(query())
    )
    assert(res.descriptions.isEmpty)
    assert(res.rejections.map(_.key) == List(researcherSid))
  }

  test(
    "a rag key whose subject disagrees with consistently forged metadata and record is rejected (entity, window, kind)"
  ) {
    // key names r1; metadata and record both claim r2 (the forger edited both)
    val keyR1 =
      RagKeys.vectorKey(DocKind.ResearcherProfile, sid(SummaryKind.Researcher, window, r1.value))
    val ent = forge(base, key = keyR1)
    assert(reason(researcherIndex, ent).contains("vector key does not match its metadata"))
    // key names r2 in 2018-2019; metadata and record claim 2020-2021
    val keyOldWindow =
      RagKeys.vectorKey(
        DocKind.ResearcherProfile,
        sid(SummaryKind.Researcher, TimeWindow(2018, 2019), r2.value)
      )
    assert(
      reason(researcherIndex, forge(base, key = keyOldWindow)).contains("vector key does not match")
    )
    // the same, but the forger also moved metadata and record to the key's window and queries it
    val moved = forge(
      base,
      key = keyR1,
      md = _ + (RagVectorMetadata.EntityId -> MetaValue.MStr(r3.value)),
      rec = _.copy(entityId = r3.value)
    )
    assert(reason(researcherIndex, moved).contains("vector key does not match"))
    // a community-kind key in the researcher index with researcher metadata
    val comKey =
      RagKeys.vectorKey(DocKind.CommunityProfile, sid(SummaryKind.Community, window, com))
    assert(accept(researcherIndex, forge(base, key = comKey)).isLeft)
    // a researcher key whose subject is a community SummaryId
    val mixed =
      RagKeys.vectorKey(DocKind.ResearcherProfile, sid(SummaryKind.Community, window, com))
    assert(reason(researcherIndex, forge(base, key = mixed)).contains("vector key does not match"))
  }

  test(
    "a work-summary key whose subject is another work than its consistently forged entity is rejected"
  ) {
    val wbase = plan(workDoc(w1))
    val q     = query(kinds = List(DocKind.WorkSummary), window = None)
    assert(accept(paperIndex, honest(wbase), q).isRight)
    val f = forge(wbase, key = RagKeys.vectorKey(DocKind.WorkSummary, w2.value))
    assert(reason(paperIndex, f, q).contains("vector key does not match"))
    // a work summary that claims a window
    val win = forge(
      wbase,
      md = _ + (RagVectorMetadata.Window -> MetaValue.MStr(wl)),
      rec = _.copy(window = Some(wl))
    )
    assert(accept(paperIndex, win, q).isLeft)
  }

  /** An abstract-chunk hit forged from the work-summary plan: kind, template and record moved to
    * the chunk shape, text and provenance of a chunk of `chunkWork`, entity `entity`.
    */
  private def chunkHit(chunkKey: String, entity: String, chunkWork: String): Forged =
    val wbase = plan(workDoc(w1))
    val text  = "an abstract sentence"
    forge(
      wbase,
      key = chunkKey,
      text = text,
      md = _ ++ Map(
        RagVectorMetadata.Kind     -> MetaValue.MStr(DocKind.AbstractChunk.wire),
        RagVectorMetadata.EntityId -> MetaValue.MStr(entity),
        RagVectorMetadata.Template -> MetaValue.MStr("chunk-policy-v1")
      ),
      rec = p =>
        p.copy(
          kind = DocKind.AbstractChunk.wire,
          entityId = entity,
          template = "chunk-policy-v1",
          provenance = p.provenance ++ Map(
            "chunk.workId"        -> chunkWork,
            "chunk.sourceVersion" -> "2026-11-01",
            "chunk.textType"      -> TextType.Abstract.wire,
            "chunk.policyVersion" -> "chunk-policy-v1",
            "chunk.ordinal"       -> "0"
          )
        )
    )

  // Was FINDING TE-2 (step 2): retrieval did not recompute an abstract chunk's ChunkId. Fixed in
  // repair 3 (RagKeys.chunkKeyErrors, shared by the planner and retrieval).
  test(
    "fixed (TE-2): an abstract-chunk key that is not the ChunkId of its work, text and provenance is rejected (F7 for chunks)"
  ) {
    val text    = "an abstract sentence"
    val trueKey =
      ChunkId.of(w1.value, "2026-11-01", "abstract@chunk-policy-v1", Some(0), text).value
    val q = query(kinds = List(DocKind.AbstractChunk), window = None)
    // positive shape: the chunk of w1 claimed for w1
    val honestish = chunkHit(RagKeys.vectorKey(DocKind.AbstractChunk, trueKey), w1.value, w1.value)
    assert(accept(paperIndex, honestish, q).isRight)
    // the chunk of w1, consistently re-labelled as a chunk of w2: an entity filter for w2 returns it
    val relabelled = chunkHit(RagKeys.vectorKey(DocKind.AbstractChunk, trueKey), w2.value, w1.value)
    assert(
      accept(paperIndex, relabelled, q.copy(entityIds = List(w2.value))).isLeft,
      "a chunk of work 1 was accepted as evidence about work 2"
    )
    // an arbitrary chk: hash that is the ChunkId of nothing
    val bogus =
      chunkHit(RagKeys.vectorKey(DocKind.AbstractChunk, "chk:" + "a" * 64), w1.value, w1.value)
    assert(accept(paperIndex, bogus, q).isLeft, "a chk: key that derives from nothing was accepted")
  }

  test("abstract-chunk keys with malformed ChunkIds (case, length, prefix) are rejected") {
    val q = query(kinds = List(DocKind.AbstractChunk), window = None)
    List(
      "chk:" + "A" * 64,
      "chk:" + "a" * 63,
      "chk:" + "a" * 65,
      "CHK:" + "a" * 64,
      "chunk:" + "a" * 64,
      "chk:" + "a" * 63 + u(0x430),
      "chk:" + "a" * 64 + " "
    ).foreach { c =>
      val f = chunkHit(RagKeys.vectorKey(DocKind.AbstractChunk, c), w1.value, w1.value)
      assert(accept(paperIndex, f, q).isLeft, s"chunk key $c accepted")
    }
  }

  test(
    "a document's subject key cannot be replaced outside rag; the public path derives it from the rows and refuses bad rows (type-check, N1)"
  ) {
    // N4: referenced outside a string so zinc recompiles this suite when the type changes
    assert(java.lang.reflect.Modifier.isFinal(classOf[EmbeddableDoc].getModifiers))
    val d = profileDoc()
    assert(d.subjectKey == researcherSid && d.key == good)
    // before N1 these were d.copy(subjectKey = ...) refused by the planner; copy is now not public
    // (the planner re-check of a bad subject stays covered inside rag, VectorDocsSpec)
    assertDoesNotCompile("""d.copy(subjectKey = researcherSid + " ")""")
    assertDoesNotCompile("""d.copy(subjectKey = sid(SummaryKind.Researcher, window, r1.value))""")
    assertDoesNotCompile(
      """d.copy(subjectKey = sid(SummaryKind.Researcher, TimeWindow(2018, 2019), r2.value))"""
    )
    assertDoesNotCompile("""d.copy(subjectKey = sid(SummaryKind.Community, window, com))""")
    assertDoesNotCompile("""d.copy(subjectKey = "rag:v1:researcher:" + researcherSid)""")
    assertDoesNotCompile("""d.copy(subjectKey = "")""")
    // the subject follows the rows: researcher and window
    assert(profileDoc(r = r1).subjectKey == sid(SummaryKind.Researcher, window, r1.value))
    assert(
      profileDoc(w = TimeWindow(2018, 2019)).subjectKey ==
        sid(SummaryKind.Researcher, TimeWindow(2018, 2019), r2.value)
    )
    // rows whose subject would be malformed are refused on the public path
    List[ResearcherMetricsRow => ResearcherMetricsRow](
      _.copy(window = wl + " "),
      _.copy(window = " " + wl),
      _.copy(window = ""),
      _.copy(window = "2020_2021"),
      _.copy(researcherId = researcherSid),
      _.copy(researcherId = com),
      _.copy(researcherId = r2.value + " "),
      _.copy(researcherId = "")
    ).zipWithIndex.foreach { (e, i) =>
      assert(publicPlan(profileRendered(edit = e)).isLeft, s"bad row $i planned")
    }
  }
