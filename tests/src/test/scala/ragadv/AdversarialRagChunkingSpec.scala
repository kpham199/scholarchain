package scholarchain.adversarial.ragadv

import org.scalatest.funsuite.AnyFunSuite
import scala.util.Random
import scholarchain.core.*
import scholarchain.core.Ids.*
import scholarchain.rag.*
import scholarchain.adversarial.ragadv.RagAdv.*

// Threat: chunk IDs collide (one chunk overwrites another vector), a separator in a version makes two
// different policies share IDs, invisible or empty text is embedded as a "chunk", huge or
// pathological text makes the chunker loop, cut inside a surrogate pair or lose text, or chunks of
// one policy are indistinguishable from another's. Contract (rag Chunker / Chunk.fromSource, F4,
// F8): '@' is refused in the policy version; blank text (after whitespace and control collapse) is
// refused; chunks are at most maxChars code points, cover the normalized text, and have IDs from the
// core ChunkId formula over (work, source version, textType@policyVersion, ordinal, text).
//
// No real source permits abstracts, and a Permitted Abstract basis cannot be built outside rag, so
// the chunker is exercised on BIBLIOGRAPHIC text of dblp (permitted by the committed manifest).
class AdversarialRagChunkingSpec extends AnyFunSuite:
  import TextType.*

  private lazy val permit = TextPermission.Permitted(basis(List("dblp")))

  private def src(text: String, sv: String = "2026-11-01", work: String = w1.value): SourceText =
    SourceText(work, "dblp", sv, BibliographicMetadata, text, permit, inputRun)

  private def chunks(text: String, p: ChunkPolicy, sv: String = "2026-11-01"): List[Chunk] =
    Chunker.chunk(src(text, sv), p).fold(r => fail(s"refused: $r"), identity)

  private def refusedInvalid(s: SourceText, p: ChunkPolicy): Boolean =
    Chunker.chunk(s, p) match
      case Left(ChunkRefusal.Invalid(_)) => true
      case _                             => false

  private val p1 = ChunkPolicy("chunk-policy-v1", 40, 8)

  /** Invariants every chunking must keep. */
  private def checkInvariants(text: String, p: ChunkPolicy, cs: List[Chunk]): Unit =
    val norm = Chunker.normalize(text)
    val cps  = norm.codePoints().toArray
    assert(cs.nonEmpty)
    assert(cs.map(_.chunkId).distinct.size == cs.size, "duplicate chunk IDs")
    cs.zipWithIndex.foreach { (c, i) =>
      val pr = c.provenance
      assert(pr.ordinal == i)
      assert(c.text.codePointCount(0, c.text.length) <= p.maxChars)
      assert(c.text.nonEmpty && c.text == c.text.trim)
      assert(c.text == new String(cps, pr.startCodePoint, pr.endCodePoint - pr.startCodePoint))
      assert(!hasLoneSurrogate(c.text), s"lone surrogate in chunk $i")
      assert(
        c.chunkId == ChunkId
          .of(
            w1.value,
            pr.sourceVersion,
            s"${BibliographicMetadata.wire}@${p.version}",
            Some(i),
            c.text
          )
          .value
      )
    }
    cs.sliding(2).foreach {
      case List(a, b) =>
        assert(b.provenance.startCodePoint > a.provenance.startCodePoint, "no progress")
      case _ => ()
    }
    // coverage: every non-space code point is inside some chunk span
    val covered = Array.fill(cps.length)(false)
    cs.foreach(c =>
      (c.provenance.startCodePoint until c.provenance.endCodePoint).foreach(covered(_) = true)
    )
    cps.indices.foreach(i => assert(covered(i) || cps(i) == ' ', s"code point $i not covered"))

  private def hasLoneSurrogate(s: String): Boolean =
    s.indices.exists { i =>
      val c = s.charAt(i)
      (Character
        .isHighSurrogate(c) && (i + 1 >= s.length || !Character.isLowSurrogate(s.charAt(i + 1)))) ||
      (Character.isLowSurrogate(c) && (i == 0 || !Character.isHighSurrogate(s.charAt(i - 1))))
    }

  test("'@' in the policy version is refused at the gate, and docTypePart refuses it directly") {
    List("v@1", "@", "chunk-policy-v1@", "@chunk-policy-v1", "a@b@c").foreach { v =>
      assert(refusedInvalid(src("Some title words."), ChunkPolicy(v, 40, 8)), v)
      assertThrows[IllegalArgumentException](Chunker.docTypePart(Abstract, ChunkPolicy(v, 40, 8)))
    }
  }

  test(
    "policy versions with other separators chunk, and give IDs disjoint from every other version"
  ) {
    val versions = List(
      "chunk-policy-v1",
      "chunk:policy:v1",
      "chunk|policy|v1",
      "chunk/policy/v1",
      "chunk#v1",
      "abstract",
      "bibliographic-metadata",
      "v1",
      "v1:",
      ":v1"
    )
    val text =
      "Alpha beta gamma delta epsilon zeta eta theta iota kappa lambda mu nu xi omicron pi rho."
    val ids = versions.map(v => v -> chunks(text, ChunkPolicy(v, 30, 5)).map(_.chunkId).toSet)
    for (va, a) <- ids; (vb, b) <- ids if va < vb do
      assert(a.intersect(b).isEmpty, s"$va and $vb share chunk IDs")
  }

  test("whitespace or control characters in the version, source version or work ID are refused") {
    List("v 1", "v\t1", "v1\n", "", "v\u00001").foreach(v =>
      assert(refusedInvalid(src("Title."), ChunkPolicy(v, 40, 8)), v)
    )
    List("2026 11", "", "a\u0001").foreach(sv =>
      assert(refusedInvalid(src("Title.", sv = sv), p1), sv)
    )
    List("work:dblp:a b", "w1", "", "rid:orcid:0000-0002-1825-0097").foreach(w =>
      assert(refusedInvalid(src("Title.", work = w), p1), w)
    )
  }

  test("source versions that look like a join ('@', ':') do not collide with each other") {
    val text = "One two three."
    val a    = chunks(text, p1, sv = "2026@bibliographic-metadata").map(_.chunkId)
    val b    = chunks(text, p1, sv = "2026").map(_.chunkId)
    val c    =
      chunks(text, ChunkPolicy("bibliographic-metadata@x".replace("@", "-"), 40, 8), sv = "2026")
        .map(_.chunkId)
    assert(a.intersect(b).isEmpty && a.intersect(c).isEmpty && b.intersect(c).isEmpty)
  }

  test("empty, null, whitespace-only and control-only text is refused as blank, never chunked") {
    List(
      "",
      " ",
      "\t\n\r\u000B\u000C",
      "\u0000\u0001\u001F\u007F",
      u(0x85, 0x2028, 0x2029),
      u(0x3000, 0x2003, 0x1680),
      "  " + u(0) + " \t " + u(0x2028) + " "
    ).foreach { t =>
      assert(refusedInvalid(src(t), p1), t.map(c => f"U+${c.toInt}%04X").mkString(" "))
    }
    assert(refusedInvalid(src(null), p1))
  }

  // Was FINDING TE-9 (step 2): text of only no-break spaces or format characters was chunked into
  // invisible chunks. Fixed in repair 3 (Chunker.isBlank, used by the chunk gate and the planner).
  test(
    "fixed (TE-9): unspecified, safe outcome asserted: text of only no-break spaces or zero-width/format characters is refused as blank"
  ) {
    List(
      u(0xa0),
      u(0xa0, 0x2007, 0x202f),
      u(0x200b, 0x200b),
      u(0xfeff),
      u(0xad),
      u(0x200b, 0x20, 0xa0, 0x20, 0x2060)
    ).foreach { t =>
      assert(
        refusedInvalid(src(t), p1),
        t.map(c => f"U+${c.toInt}%04X").mkString(" ") + " was chunked"
      )
    }
  }

  test("huge text (1,000,000 code points of words) terminates and keeps every invariant") {
    val rnd   = new Random(7L)
    val words = Vector.tabulate(500)(i => "w" + i.toString * (1 + i % 4))
    val sb    = new StringBuilder
    while sb.length < 1000000 do
      sb.append(words(rnd.nextInt(words.size))).append(if rnd.nextInt(10) == 0 then "\n\t" else " ")
    val text = sb.result()
    val p    = ChunkPolicy("chunk-policy-v1", 2000, 200)
    val cs   = chunks(text, p)
    checkInvariants(text, p, cs)
    assert(cs.size > 400)
    assert(chunks(text, p).map(_.chunkId) == cs.map(_.chunkId), "not deterministic")
  }

  test("a single 300,000-code-point token is cut hard into full-size chunks") {
    val text = "x" * 300000
    val p    = ChunkPolicy("chunk-policy-v1", 1000, 100)
    val cs   = chunks(text, p)
    checkInvariants(text, p, cs)
    assert(cs.dropRight(1).forall(_.text.length == 1000))
  }

  test("supplementary characters are never split: odd maxChars over emoji and CJK extension text") {
    val text = (u(0x1f600, 0x20000) * 2000) + " tail " + (u(0x1f600) * 101)
    List(
      ChunkPolicy("chunk-policy-v1", 7, 3),
      ChunkPolicy("chunk-policy-v1", 1, 0),
      ChunkPolicy("chunk-policy-v1", 999, 998)
    )
      .foreach(p => checkInvariants(text, p, chunks(text, p)))
  }

  test("invalid policy parameters are refused (maxChars < 1, overlap < 0, overlap >= maxChars)") {
    List(
      ChunkPolicy("v1", 0, 0),
      ChunkPolicy("v1", -5, 0),
      ChunkPolicy("v1", 10, -1),
      ChunkPolicy("v1", 10, 10),
      ChunkPolicy("v1", 10, 11),
      ChunkPolicy("v1", Int.MinValue, Int.MinValue)
    )
      .foreach(p => assert(refusedInvalid(src("Some title words."), p), p))
  }

  test("seeded fuzz: random texts and policies terminate and keep every invariant") {
    val rnd      = new Random(20261122L)
    val alphabet = Vector("a", "b", " ", "cd", "\t", "\n", u(0), u(0xe9), u(0x1f600), "xyz", "  ")
    (1 to 300).foreach { _ =>
      val len  = rnd.nextInt(400) + 1
      val text = List.fill(len)(alphabet(rnd.nextInt(alphabet.size))).mkString
      val max  = rnd.nextInt(30) + 1
      val p    = ChunkPolicy("chunk-policy-v1", max, rnd.nextInt(max))
      Chunker.chunk(src(text), p) match
        case Right(cs)                      => checkInvariants(text, p, cs)
        case Left(ChunkRefusal.Invalid(es)) =>
          assert(Chunker.normalize(text).isEmpty, s"refused non-blank text: $es")
        case Left(other) => fail(other.toString)
    }
  }

  test("chunk IDs are unique across policy versions and across works for the same text") {
    val text = "Shared text that two policies and two works both chunk into pieces of words."
    val a    = chunks(text, ChunkPolicy("chunk-policy-v1", 20, 4)).map(_.chunkId).toSet
    val b    = chunks(text, ChunkPolicy("chunk-policy-v2", 20, 4)).map(_.chunkId).toSet
    val c    = Chunker
      .chunk(src(text, work = w2.value), ChunkPolicy("chunk-policy-v1", 20, 4))
      .toOption
      .get
      .map(_.chunkId)
      .toSet
    assert(a.intersect(b).isEmpty && a.intersect(c).isEmpty && b.intersect(c).isEmpty)
  }

  // FINDING (known, deferred as F9 in decisions-2026-11-22.md) rag-engineer: the chunk ID binds the
  // policy VERSION but not its parameters, so two different policies with one version name give the
  // same chunk ID to the same chunk text.
  ignore(
    "FINDING rag-engineer: chunk IDs are unique across policies that share a version name but differ in parameters (F9, deferred)"
  ) {
    val text = "Short title."
    val a    = chunks(text, ChunkPolicy("chunk-policy-v1", 100, 10)).map(_.chunkId).toSet
    val b    = chunks(text, ChunkPolicy("chunk-policy-v1", 50, 0)).map(_.chunkId).toSet
    assert(a.intersect(b).isEmpty, s"policies (100,10) and (50,0) share $a")
  }

  test("a source that is not an input of the run, or a work ID of the wrong kind, is refused") {
    assert(
      refusedInvalid(src("Title.").copy(input = inputRun.copy(sourceIds = List("crossref"))), p1)
    )
    assert(refusedInvalid(src("Title.").copy(input = inputRun.copy(sourceIds = Nil)), p1))
  }

  test("a chunk cannot be constructed or copied outside rag (type-check)") {
    // N4: referenced outside a string so zinc recompiles this suite when the type changes
    assert(java.lang.reflect.Modifier.isFinal(classOf[Chunk].getModifiers))
    val c = chunks("Title words.", p1).head
    assert(c.text.nonEmpty)
    assertDoesNotCompile("""new Chunk("chk:x", "t", c.provenance)""")
    assertDoesNotCompile("""Chunk("chk:x", "t", c.provenance)""")
    assertDoesNotCompile("""c.copy(text = "other")""")
    assertCompiles("""Chunk.fromSource(src("x"), p1)""")
  }

  // Was FINDING TE-1 (step 2): the private Chunk constructor was reachable through the synthesized
  // Mirror.ProductOf[Chunk]. Fixed in repair 3 (plain final class, no Mirror).
  test(
    "fixed (TE-1): a Chunk cannot be fabricated outside rag through a Mirror (type-check)"
  ) {
    assert(classOf[Chunk] != null) // N4
    val c = chunks("Title words.", p1).head
    assert(c.text.nonEmpty)
    assertDoesNotCompile(
      """summon[scala.deriving.Mirror.ProductOf[Chunk]].fromProduct(("chk:x", "t", c.provenance))"""
    )
    assertDoesNotCompile("""summon[scala.deriving.Mirror.Of[Chunk]]""")
    assertDoesNotCompile("""Chunk.fromProduct(("chk:x", "t", c.provenance))""")
  }
