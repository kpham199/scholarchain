package scholarchain.adversarial.ragadv

import java.lang.reflect.Modifier
import org.scalatest.funsuite.AnyFunSuite
import scala.compiletime.testing.{typeCheckErrors, Error as TypeError}
import scholarchain.core.*
import scholarchain.rag.*
import scholarchain.adversarial.ragadv.RagAdv.*

// Threat (N1, review-report-2): code outside rag attaches other text (an abstract, which no real
// source permits) to a document whose permission basis covers only bibliographic metadata, through
// a public constructor, apply, copy or a synthesized Mirror of RenderedDoc or EmbeddableDoc, and
// the planner accepts it because it checks the declared sources, not the text. Contract (rag
// repair 3): RenderedDoc and EmbeddableDoc are plain final classes with private[rag] constructors
// and copy; only Templates creates a RenderedDoc and only EmbeddableDoc.of creates an
// EmbeddableDoc; the gate digest binds text, text sources and basis.
//
// Every snippet below is well-typed except for the access it attempts, and the compiler message is
// checked, so a snippet cannot pass by failing for an unrelated reason (a typo, a wrong arity).
class AdversarialRagDocSealSpec extends AnyFunSuite:
  // N4: referenced outside string literals so zinc recompiles this suite when a guarded type changes
  private val guarded: List[Class[?]] = List(classOf[EmbeddableDoc], classOf[RenderedDoc])

  private lazy val rendered: RenderedDoc = get(workRendered())
  private lazy val doc: EmbeddableDoc    = get(EmbeddableDoc.of(rendered, manifest))
  private val abstractText = "An abstract sentence that no source permits to be embedded."

  private def refused(errs: List[TypeError], what: String, expected: String*): Unit =
    assert(errs.nonEmpty, s"$what compiles outside rag")
    assert(
      errs.exists(e => expected.exists(e.message.contains)),
      s"$what is refused for another reason: ${errs.map(_.message)}"
    )

  private val Access    = "cannot be accessed"
  private val NoMirror  = "No given instance"
  private val NotMember = "is not a member"

  test("positive control: both guarded types are final, and the public path type-checks") {
    assert(guarded.forall(c => Modifier.isFinal(c.getModifiers)))
    assert(doc.text == rendered.text && doc.kind == DocKind.WorkSummary)
    assertCompiles("""EmbeddableDoc.of(rendered, manifest)""")
    assertCompiles("""workRendered().flatMap(EmbeddableDoc.of(_, manifest))""")
    assertCompiles("""(doc.text, doc.permission, rendered.text, rendered.fields)""")
  }

  test("an EmbeddableDoc cannot be copied, constructed, applied or Mirror-built outside rag (N1)") {
    assertDoesNotCompile("""doc.copy(text = abstractText)""")
    refused(typeCheckErrors("""doc.copy(text = abstractText)"""), "copy(text)", Access)
    refused(
      typeCheckErrors("""doc.copy(textSources = List("dblp"), permission = basis(List("dblp")))"""),
      "copy(textSources, permission)",
      Access
    )
    assertDoesNotCompile(
      """new EmbeddableDoc(DocKind.WorkSummary, w1.value, w1.value, None, TemplateVersions.WorkSummary, abstractText, List(w1.value), List("dblp"), basis(List("dblp")), Map.empty, "0")"""
    )
    refused(
      typeCheckErrors(
        """new EmbeddableDoc(DocKind.WorkSummary, w1.value, w1.value, None, TemplateVersions.WorkSummary, abstractText, List(w1.value), List("dblp"), basis(List("dblp")), Map.empty, "0")"""
      ),
      "new",
      Access
    )
    assertDoesNotCompile(
      """EmbeddableDoc(DocKind.WorkSummary, w1.value, w1.value, None, TemplateVersions.WorkSummary, abstractText, List(w1.value), List("dblp"), basis(List("dblp")), Map.empty, "0")"""
    )
    refused(
      typeCheckErrors(
        """EmbeddableDoc(DocKind.WorkSummary, w1.value, w1.value, None, TemplateVersions.WorkSummary, abstractText, List(w1.value), List("dblp"), basis(List("dblp")), Map.empty, "0")"""
      ),
      "apply-style construction",
      Access
    )
    assertDoesNotCompile("""summon[scala.deriving.Mirror.ProductOf[EmbeddableDoc]]""")
    refused(
      typeCheckErrors("""summon[scala.deriving.Mirror.ProductOf[EmbeddableDoc]]"""),
      "Mirror.ProductOf",
      NoMirror
    )
    refused(
      typeCheckErrors("""summon[scala.deriving.Mirror.Of[EmbeddableDoc]]"""),
      "Mirror.Of",
      NoMirror
    )
    assertDoesNotCompile(
      """EmbeddableDoc.fromProduct((DocKind.WorkSummary, w1.value, w1.value, None, TemplateVersions.WorkSummary, abstractText, List(w1.value), List("dblp"), basis(List("dblp")), Map.empty[String, String], "0"))"""
    )
    refused(
      typeCheckErrors(
        """EmbeddableDoc.fromProduct((DocKind.WorkSummary, w1.value, w1.value, None, TemplateVersions.WorkSummary, abstractText, List(w1.value), List("dblp"), basis(List("dblp")), Map.empty[String, String], "0"))"""
      ),
      "companion fromProduct",
      NotMember
    )
    // the digest that binds text to basis cannot be read or recomputed outside rag
    refused(typeCheckErrors("""doc.gateDigest"""), "gateDigest", Access)
    refused(
      typeCheckErrors("""EmbeddableDoc.digest(abstractText, List("dblp"), basis(List("dblp")))"""),
      "digest",
      Access
    )
    // no subclass can override the text
    assertDoesNotCompile(
      """new EmbeddableDoc(DocKind.WorkSummary, w1.value, w1.value, None, TemplateVersions.WorkSummary, abstractText, List(w1.value), List("dblp"), basis(List("dblp")), Map.empty, "0") { }"""
    )
  }

  test("a RenderedDoc cannot be copied, constructed, applied or Mirror-built outside rag (N1)") {
    assertDoesNotCompile("""rendered.copy(text = abstractText)""")
    refused(typeCheckErrors("""rendered.copy(text = abstractText)"""), "copy(text)", Access)
    refused(
      typeCheckErrors("""rendered.copy(textSources = List("dblp"))"""),
      "copy(textSources)",
      Access
    )
    assertDoesNotCompile(
      """new RenderedDoc(DocKind.WorkSummary, w1.value, w1.value, None, TemplateIds.WorkSummary, TemplateVersions.WorkSummary, Map.empty, Nil, abstractText, List(w1.value), inputRun, List("dblp"))"""
    )
    refused(
      typeCheckErrors(
        """new RenderedDoc(DocKind.WorkSummary, w1.value, w1.value, None, TemplateIds.WorkSummary, TemplateVersions.WorkSummary, Map.empty, Nil, abstractText, List(w1.value), inputRun, List("dblp"))"""
      ),
      "new",
      Access
    )
    assertDoesNotCompile(
      """RenderedDoc(DocKind.WorkSummary, w1.value, w1.value, None, TemplateIds.WorkSummary, TemplateVersions.WorkSummary, Map.empty, Nil, abstractText, List(w1.value), inputRun, List("dblp"))"""
    )
    refused(
      typeCheckErrors(
        """RenderedDoc(DocKind.WorkSummary, w1.value, w1.value, None, TemplateIds.WorkSummary, TemplateVersions.WorkSummary, Map.empty, Nil, abstractText, List(w1.value), inputRun, List("dblp"))"""
      ),
      "apply-style construction",
      Access
    )
    assertDoesNotCompile("""summon[scala.deriving.Mirror.ProductOf[RenderedDoc]]""")
    refused(
      typeCheckErrors("""summon[scala.deriving.Mirror.ProductOf[RenderedDoc]]"""),
      "Mirror.ProductOf",
      NoMirror
    )
    refused(
      typeCheckErrors("""summon[scala.deriving.Mirror.Of[RenderedDoc]]"""),
      "Mirror.Of",
      NoMirror
    )
    assertDoesNotCompile(
      """RenderedDoc.fromProduct((DocKind.WorkSummary, w1.value, w1.value, None, TemplateIds.WorkSummary, TemplateVersions.WorkSummary, Map.empty[String, String], List.empty[Field], abstractText, List(w1.value), inputRun, List("dblp")))"""
    )
    refused(
      typeCheckErrors(
        """RenderedDoc.fromProduct((DocKind.WorkSummary, w1.value, w1.value, None, TemplateIds.WorkSummary, TemplateVersions.WorkSummary, Map.empty[String, String], List.empty[Field], abstractText, List(w1.value), inputRun, List("dblp")))"""
      ),
      "companion fromProduct",
      NotMember
    )
  }

  test(
    "N1: a legitimately built work summary is planned with exactly its rendered text; no public means re-texts it"
  ) {
    val p = plan(doc)
    // the planned text is the template's text over the rows, byte for byte
    assert(doc.text == rendered.text && p.text == rendered.text)
    assert(p.textSha256 == Hashing.sha256Hex(rendered.text))
    assert(DocRecord.parse(p.record.json).toOption.get.textSha256 == p.textSha256)
    assert(!p.text.contains(abstractText))
    // the public path is a function of the rows: re-running it gives an equal document and vector
    assert(get(workRendered().flatMap(EmbeddableDoc.of(_, manifest))) == doc)
    assert(plan(get(workRendered().flatMap(EmbeddableDoc.of(_, manifest)))) == p)
    // no copy reaches the text of either type
    assertDoesNotCompile("""doc.copy(text = abstractText)""")
    assertDoesNotCompile("""rendered.copy(text = abstractText)""")
    // the only other public producer, EmbeddableDoc.of(Chunk), yields an abstract-chunk document
    // under its own key, and a bibliographic basis does not cover it, so the planner refuses it
    val bib = SourceText(
      w1.value,
      "dblp",
      "2026-11-01",
      TextType.BibliographicMetadata,
      abstractText,
      TextPermission.Permitted(basis(List("dblp"))),
      inputRun
    )
    val cs = Chunk
      .fromSource(bib, ChunkPolicy("chunk-policy-v1", 1000, 10))
      .fold(r => fail(r.toString), identity)
    assert(cs.nonEmpty)
    cs.foreach { c =>
      val e = EmbeddableDoc.of(c)
      assert(e.kind == DocKind.AbstractChunk && e.key != doc.key)
      val r = VectorDocPlanner.plan(e, settings, ev, planRunId)
      assert(r.isLeft && r.left.toOption.get.exists(_.contains("does not cover abstract")), r)
    }
    // an abstract basis is never Permitted for any real source, so no chunk route exists either
    realSources.foreach(s =>
      assert(
        !TextPolicy
          .decide(manifest, List(s), TextType.Abstract)
          .isInstanceOf[TextPermission.Permitted],
        s
      )
    )
  }

  // FINDING rag-engineer (new, step 3): the planner's OUTPUT is not sealed. PlannedVector (and the
  // DocRecord it carries) are public case classes, so code outside rag can take a legitimately
  // planned work summary and re-text it with copy or apply, recomputing textSha256 and the record
  // with the public DocRecord.render and Hashing. The result carries the original permission
  // provenance strings. Whether this is exploitable depends on the storage write path for
  // PlannedVector (not yet written, storage-engineer): if it accepts any PlannedVector, the N1 gate
  // is bypassed one step later.
  ignore(
    "FINDING rag-engineer: a planned vector cannot be re-texted outside rag (PlannedVector copy or apply, type-check)"
  ) {
    assert(classOf[PlannedVector] != null) // N4
    val p = plan(doc)
    assert(p.text == rendered.text)
    assertDoesNotCompile(
      """p.copy(text = abstractText, textSha256 = Hashing.sha256Hex(abstractText))"""
    )
    assertDoesNotCompile(
      """PlannedVector(p.index, p.key, abstractText, p.textKey, Hashing.sha256Hex(abstractText), p.metadata, p.record, p.evidenceTotal, p.provenance)"""
    )
  }
