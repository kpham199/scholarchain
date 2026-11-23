package scholarchain.rag

import org.scalatest.funsuite.AnyFunSuite
import scholarchain.rag.RagFixtures.{*, given}

/** The gate types (TE-1, N1) from inside package rag.
  *
  *   - Controls: the constructor calls that `OutsideRagSpec` expects NOT to type-check outside rag
  *     do type-check here, so those negatives fail for the access reason only.
  *   - No Mirror exists even inside rag: the types are plain classes, not case classes.
  *   - A document whose text, text sources or basis changed after the permission gate is refused by
  *     the planner (N1), even when every other check passes.
  */
class GateTypesSpec extends AnyFunSuite:
  import compiletime.testing.typeChecks

  private def get[A](e: Either[List[String], A]): A =
    e.fold(es => fail(es.mkString("; ")), identity)

  private val tracked: List[Class[?]] =
    List(classOf[Chunk], classOf[PermissionBasis], classOf[RenderedDoc], classOf[EmbeddableDoc])

  test("controls: the gated constructors type-check inside rag") {
    assert(tracked.size == 4)
    assert(typeChecks("""new PermissionBasis(TextType.Abstract, "v", "p", "d", Nil)"""))
    assert(typeChecks("""new LicenseClause("license_name", "anything")"""))
    assert(typeChecks("""new GrantRule("x", TextType.Abstract, Nil, Nil)"""))
    assert(typeChecks("""new DenyRule("x", TextType.Abstract, null)"""))
    assert(
      typeChecks(
        """new RenderedDoc(DocKind.WorkSummary, "s", "e", None, "t", "v", Map.empty, Nil, "abstract text", Nil, (null: InputRun), Nil)"""
      )
    )
    assert(
      typeChecks(
        """new EmbeddableDoc(DocKind.WorkSummary, "s", "e", None, "t", "abstract text", Nil, Nil, (null: PermissionBasis), Map.empty, "d")"""
      )
    )
  }

  test("no Mirror is synthesized for the gate types, even inside rag (TE-1)") {
    assert(typeChecks("summon[scala.deriving.Mirror.ProductOf[SourceGrant]]")) // control
    assert(!typeChecks("summon[scala.deriving.Mirror.ProductOf[PermissionBasis]]"))
    assert(!typeChecks("summon[scala.deriving.Mirror.ProductOf[Chunk]]"))
    assert(!typeChecks("summon[scala.deriving.Mirror.ProductOf[LicenseClause]]"))
    assert(!typeChecks("summon[scala.deriving.Mirror.ProductOf[GrantRule]]"))
    assert(!typeChecks("summon[scala.deriving.Mirror.ProductOf[DenyRule]]"))
    assert(!typeChecks("summon[scala.deriving.Mirror.ProductOf[RenderedDoc]]"))
    assert(!typeChecks("summon[scala.deriving.Mirror.ProductOf[EmbeddableDoc]]"))
  }

  test("value semantics are kept: equal inputs give equal bases, chunks and documents") {
    val a = TextPolicy.decide(manifest, List("dblp"), TextType.BibliographicMetadata)
    val b = TextPolicy.decide(manifest, List("dblp"), TextType.BibliographicMetadata)
    assert(a == b && a.hashCode == b.hashCode)
    val d1 = get(Templates.workSummary(work1, authored1, names, venues, params))
    val d2 = get(Templates.workSummary(work1, authored1, names, venues, params))
    assert(d1 == d2 && embeddable(d1) == embeddable(d2))
    assert(d1 != d1.copy(text = d1.text + "x"))
  }

  test("a document whose text, sources or basis changed after the gate cannot be planned (N1)") {
    val plan = (d: EmbeddableDoc) => VectorDocPlanner.plan(d, settings, stubEmbedding, planRunId)
    val doc  = embeddable(get(Templates.workSummary(work1, authored1, names, venues, params)))
    val abstractText = "An abstract sentence that no manifest field permits to be embedded."
    val changed      = "text, text sources or permission changed after the permission gate"
    assert(plan(doc).isRight) // control
    // fields the gate does not decide on stay subject to their own checks only
    assert(plan(doc.copy(evidenceIds = doc.evidenceIds.reverse)).isRight)
    // substituted text: every other check passes, only the gate binding refuses it
    val swapped = plan(doc.copy(text = abstractText))
    assert(swapped.left.exists(_ == List(changed)), swapped)
    assert(plan(doc.copy(textSources = List("dblp"))).left.exists(_.contains(changed)))
    val dblpOnly = TextPolicy.decide(manifest, List("dblp"), TextType.BibliographicMetadata) match
      case TextPermission.Permitted(b) => b
      case other                       => fail(other.toString)
    assert(plan(doc.copy(permission = dblpOnly)).left.exists(_.contains(changed)))
  }
