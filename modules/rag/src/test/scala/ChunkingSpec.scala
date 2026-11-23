package scholarchain.rag

import org.scalatest.funsuite.AnyFunSuite
import scholarchain.core.Ids.ChunkId
import scholarchain.rag.RagFixtures.{*, given}

/** Chunking of permitted long text. The texts are synthetic test strings, not source abstracts: no
  * source record in this repository carries an abstract, and no real manifest source permits
  * abstracts, so Permitted abstract text exists only for the SYNTHETIC fixture source.
  */
class ChunkingSpec extends AnyFunSuite:
  private val policy = ChunkPolicy("chunk-policy-v1", maxChars = 40, overlapChars = 0)
  private val text   =
    "Graph retrieval combines   structured facts\nwith text. Each chunk is bounded, stable and " +
      "traceable to its work, its source version and its policy."
  private def src(p: TextPermission, t: String = text) =
    SourceText(w1.value, fixtureSource, "2026-11-01", TextType.Abstract, t, p, chunkInput)
  private val permitted = fixtureAbstractPermission

  private def chunks(s: SourceText, p: ChunkPolicy = policy): List[Chunk] =
    Chunker.chunk(s, p).fold(r => fail(r.toString), identity)

  test("text whose permission is unknown is never chunked (default: do not embed)") {
    assert(
      Chunker.chunk(src(TextPermission.Unknown("no rule")), policy) ==
        Left(ChunkRefusal.PermissionUnknown(w1.value, "no rule"))
    )
  }

  test("denied text, and a basis for another source or text type, are refused") {
    assert(
      Chunker.chunk(src(TextPermission.Denied("publisher copyright")), policy) ==
        Left(ChunkRefusal.PermissionDenied(w1.value, "publisher copyright"))
    )
    // a real bibliographic-metadata grant (dblp) does not permit an abstract of another source
    val biblio = TextPolicy.decide(manifest, List("dblp"), TextType.BibliographicMetadata)
    assert(biblio.isInstanceOf[TextPermission.Permitted])
    assert(Chunker.chunk(src(biblio), policy).left.exists {
      case ChunkRefusal.Invalid(es) => es.exists(_.contains("does not cover"))
      case _                        => false
    })
  }

  test(
    "under the real manifest no source permits abstract text; crossref is denied by its own words"
  ) {
    val crossref = TextPolicy.decide(manifest, List("crossref"), TextType.Abstract)
    crossref match
      case TextPermission.Denied(r) =>
        assert(r.contains("Some abstracts contained in the metadata may be subject to copyright"))
      case other => fail(s"crossref abstracts: $other")
    List("dblp", "openalex", "orcid").foreach { s =>
      assert(
        TextPolicy.decide(manifest, List(s), TextType.Abstract).isInstanceOf[TextPermission.Unknown]
      )
    }
    val real = src(TextPolicy.decide(manifest, List("crossref"), TextType.Abstract))
      .copy(sourceId = "crossref")
    assert(Chunker.chunk(real, policy).left.exists(_.isInstanceOf[ChunkRefusal.PermissionDenied]))
  }

  test("a Chunk cannot be constructed or copied around the permission gate (F4)") {
    assert(compiletime.testing.typeChecks("Chunker.chunk(src(permitted), policy)")) // control
    assert(!compiletime.testing.typeChecks("""Chunk("chk:x", "forged", null)"""))
    assert(!compiletime.testing.typeChecks("""new Chunk("chk:x", "forged", null)"""))
    assert(!compiletime.testing.typeChecks("""chunks(src(permitted)).head.copy(text = "forged")"""))
    // a hand-built EmbeddableDoc is re-checked by the planner
    val c      = EmbeddableDoc.of(chunks(src(permitted)).head)
    val biblio = TextPolicy.decide(manifest, List("dblp"), TextType.BibliographicMetadata) match
      case TextPermission.Permitted(b) => b
      case other                       => fail(other.toString)
    val plan = (d: EmbeddableDoc) => VectorDocPlanner.plan(d, settings, stubEmbedding, planRunId)
    assert(plan(c).isRight)
    assert(plan(c.copy(permission = biblio)).left.exists(_.exists(_.contains("does not cover"))))
    assert(
      plan(c.copy(text = "Different unpermitted text.")).left
        .exists(_.exists(_.contains("not the ChunkId of its text")))
    )
  }

  test("chunks are bounded by maxChars code points and cover the normalized text") {
    val cs = chunks(src(permitted))
    assert(cs.size > 1)
    assert(cs.forall(c => c.text.codePointCount(0, c.text.length) <= policy.maxChars))
    assert(cs.map(_.text).mkString(" ") == Chunker.normalize(text)) // overlap 0
    val norm = Chunker.normalize(text).codePoints().toArray
    cs.foreach { c =>
      val p = c.provenance
      assert(new String(norm, p.startCodePoint, p.endCodePoint - p.startCodePoint) == c.text)
    }
    assert(cs.map(_.provenance.ordinal) == cs.indices.toList)
  }

  test(
    "chunk IDs are stable: the core ChunkId formula over work, source version, policy, ordinal, text"
  ) {
    val a = chunks(src(permitted))
    val b = chunks(src(permitted))
    assert(a == b)
    a.foreach { c =>
      val expected = ChunkId
        .of(w1.value, "2026-11-01", "abstract@chunk-policy-v1", Some(c.provenance.ordinal), c.text)
        .value
      assert(c.chunkId == expected)
      assert(c.evidenceIds.toSet == Set(c.chunkId, w1.value))
    }
    // a change at the end of the text keeps the IDs of the earlier chunks
    val edited = chunks(src(permitted, text + " One more sentence."))
    assert(edited.head.chunkId == a.head.chunkId)
    // a new policy version changes every ID
    val v2 = chunks(src(permitted), policy.copy(version = "chunk-policy-v2"))
    assert(v2.map(_.chunkId).intersect(a.map(_.chunkId)).isEmpty)
  }

  test("'@' in the policy version is refused, so the docType join cannot collide (F8)") {
    // old collision: (docType "a@b", version "c") and ("a", "b@c") hashed the same part "a@b@c"
    assert(Chunker.chunk(src(permitted), policy.copy(version = "b@c")).left.exists {
      case ChunkRefusal.Invalid(es) => es.exists(_.contains("must not contain '@'"))
      case _                        => false
    })
    assert(ChunkPolicy("b@c", 10, 0).errors.nonEmpty)
    assertThrows[IllegalArgumentException](
      Chunker.docTypePart(TextType.Abstract, ChunkPolicy("b@c", 10, 0))
    )
    assert(Chunker.docTypePart(TextType.Abstract, policy) == "abstract@chunk-policy-v1")
    assert(TextType.values.forall(!_.wire.contains(Chunker.Join)))
  }

  test("chunk provenance records the source, hash, permission basis, policy and input run") {
    val c = chunks(src(permitted)).head
    assert(c.provenance.sourceTextSha256 == scholarchain.core.Hashing.sha256Hex(text))
    assert(c.provenance.permission.sourceIds == List(fixtureSource))
    assert(c.provenance.permission.textType == TextType.Abstract)
    assert(c.provenance.policy == policy)
    val m = c.provenance.asMap
    assert(m("chunk.policyVersion") == "chunk-policy-v1" && m("chunk.maxChars") == "40")
    assert(m("chunk.sourceId") == fixtureSource && m("input.runId") == runId.value)
  }

  test("a surrogate pair is never split, even by a hard cut") {
    val emoji = "😀" * 25 // 25 code points, 50 UTF-16 units, no spaces
    val cs    = chunks(src(permitted, emoji), ChunkPolicy("p", 7, 0))
    assert(cs.map(_.text).mkString == emoji)
    cs.foreach(c => assert(!Character.isHighSurrogate(c.text.last)))
    assert(cs.map(c => c.text.codePointCount(0, c.text.length)) == List(7, 7, 7, 4))
  }

  test("overlap repeats the end of one chunk at the start of the next, at a word start") {
    val cs = chunks(src(permitted), policy.copy(overlapChars = 12))
    cs.sliding(2).foreach {
      case List(x, y) =>
        assert(y.provenance.startCodePoint < x.provenance.endCodePoint)
        assert(y.provenance.startCodePoint > x.provenance.startCodePoint)
      case _ => ()
    }
    val norm = Chunker.normalize(text)
    cs.tail.foreach(c =>
      assert(norm.codePointAt(norm.offsetByCodePoints(0, c.provenance.startCodePoint) - 1) == ' ')
    )
  }

  test("invalid policies and inputs are refused") {
    assert(Chunker.chunk(src(permitted), policy.copy(maxChars = 0)).isLeft)
    assert(Chunker.chunk(src(permitted), policy.copy(overlapChars = 40)).isLeft)
    assert(Chunker.chunk(src(permitted), policy.copy(version = "has space")).isLeft)
    assert(Chunker.chunk(src(permitted, " \n\t "), policy).isLeft)
    assert(Chunker.chunk(src(permitted).copy(workId = r1.value), policy).isLeft)
    assert(
      Chunker.chunk(src(permitted).copy(input = inputRun), policy).isLeft
    ) // source not an input
  }

  test("text of only no-break spaces or format characters is refused as blank (TE-9)") {
    def s(cps: Int*) = new String(cps.toArray, 0, cps.size)
    List(
      s(0xa0),
      s(0xa0, 0x2007, 0x202f),
      s(0x200b, 0x200b),
      s(0xfeff),
      s(0xad),
      s(0x200b, 0x20, 0xa0, 0x20, 0x2060)
    ).foreach { t =>
      val r = Chunker.chunk(src(permitted, t), policy)
      assert(
        r.left.exists {
          case ChunkRefusal.Invalid(es) => es.contains("text is blank")
          case _                        => false
        },
        t.map(c => f"U+${c.toInt}%04X").mkString(" ")
      )
    }
    // visible text with such characters inside is still chunked, unchanged by normalization
    val mixed = s(0xa0) + "Visible" + s(0x200b) + " words."
    assert(chunks(src(permitted, mixed)).map(_.text) == List(Chunker.normalize(mixed)))
  }
