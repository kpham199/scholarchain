package scholarchain.ragoutside

import org.scalatest.funsuite.AnyFunSuite
import scholarchain.rag.*

/** Compiled outside package `scholarchain.rag`, as any caller of rag (services) is: the gates
  * cannot be bypassed by constructing their values directly (F4, TE-1, N1 and the text-permission
  * design).
  *
  * N4: the guarded types are also referenced outside string literals ([[tracked]]), so incremental
  * compilation recompiles this spec whenever one of them changes and the `typeChecks` results can
  * never be stale. Each negative snippet is well-typed apart from the access it tests: the
  * in-package controls in `GateTypesSpec` type-check the same constructor calls inside rag.
  */
class OutsideRagSpec extends AnyFunSuite:
  import compiletime.testing.typeChecks

  private val tracked: List[Class[?]] = List(
    classOf[Chunk],
    classOf[PermissionBasis],
    classOf[LicenseClause],
    classOf[GrantRule],
    classOf[DenyRule],
    classOf[RenderedDoc],
    classOf[EmbeddableDoc]
  )

  test("callers outside rag cannot construct or copy a Chunk, a PermissionBasis or policy rules") {
    assert(tracked.size == 7)
    // controls: the public API is visible from here
    assert(typeChecks("TextPolicy.decide(null, Nil, TextType.Abstract)"))
    assert(typeChecks("Chunker.chunk(null, null)"))
    // gated values
    assert(!typeChecks("""Chunk("chk:x", "forged", null)"""))
    assert(!typeChecks("""new Chunk("chk:x", "forged", null)"""))
    assert(!typeChecks("""(null: Chunk).copy(text = "forged")"""))
    assert(!typeChecks("""PermissionBasis(TextType.Abstract, "v", "p", "d", Nil)"""))
    assert(!typeChecks("""new PermissionBasis(TextType.Abstract, "v", "p", "d", Nil)"""))
    assert(!typeChecks("""(null: PermissionBasis).copy(textType = TextType.Abstract)"""))
    assert(!typeChecks("""LicenseClause("license_name", "anything")"""))
    assert(!typeChecks("""new LicenseClause("license_name", "anything")"""))
    assert(!typeChecks("""GrantRule("x", TextType.Abstract, Nil, Nil)"""))
    assert(!typeChecks("""new GrantRule("x", TextType.Abstract, Nil, Nil)"""))
    assert(!typeChecks("""new DenyRule("x", TextType.Abstract, null)"""))
    assert(!typeChecks("""TextPolicy.decideWith(Nil, Nil, null, Nil, TextType.Abstract)"""))
  }

  test(
    "no Mirror: PermissionBasis, Chunk and the policy rules cannot be built via fromProduct (TE-1)"
  ) {
    // control: a Mirror is summonable for an ordinary public case class
    assert(typeChecks("summon[scala.deriving.Mirror.ProductOf[SourceGrant]]"))
    assert(!typeChecks("summon[scala.deriving.Mirror.ProductOf[PermissionBasis]]"))
    assert(
      !typeChecks(
        """summon[scala.deriving.Mirror.ProductOf[PermissionBasis]].fromProduct((TextType.Abstract, "v", "p", "d", Nil))"""
      )
    )
    assert(
      !typeChecks("""PermissionBasis.fromProduct((TextType.Abstract, "v", "p", "d", Nil))""")
    )
    assert(!typeChecks("summon[scala.deriving.Mirror.ProductOf[Chunk]]"))
    assert(!typeChecks("""Chunk.fromProduct(("chk:x", "forged", null))"""))
    assert(!typeChecks("summon[scala.deriving.Mirror.ProductOf[GrantRule]]"))
    assert(!typeChecks("summon[scala.deriving.Mirror.ProductOf[DenyRule]]"))
    assert(!typeChecks("summon[scala.deriving.Mirror.ProductOf[LicenseClause]]"))
  }

  test("RenderedDoc and EmbeddableDoc: no apply, new, copy or Mirror outside rag (N1)") {
    // controls: the gated entry points are visible
    assert(typeChecks("EmbeddableDoc.of((null: RenderedDoc), (null: LicenseManifest))"))
    assert(typeChecks("EmbeddableDoc.of((null: Chunk))"))
    assert(typeChecks("(null: EmbeddableDoc).text"))
    assert(typeChecks("(null: RenderedDoc).text"))
    // RenderedDoc
    assert(
      !typeChecks(
        """new RenderedDoc(DocKind.WorkSummary, "s", "e", None, "t", "v", Map.empty, Nil, "abstract text", Nil, (null: InputRun), Nil)"""
      )
    )
    assert(
      !typeChecks(
        """RenderedDoc(DocKind.WorkSummary, "s", "e", None, "t", "v", Map.empty, Nil, "abstract text", Nil, (null: InputRun), Nil)"""
      )
    )
    assert(!typeChecks("""(null: RenderedDoc).copy(text = "abstract text")"""))
    assert(!typeChecks("summon[scala.deriving.Mirror.ProductOf[RenderedDoc]]"))
    // EmbeddableDoc
    assert(
      !typeChecks(
        """new EmbeddableDoc(DocKind.WorkSummary, "s", "e", None, "t", "abstract text", Nil, Nil, (null: PermissionBasis), Map.empty, "d")"""
      )
    )
    assert(
      !typeChecks(
        """EmbeddableDoc(DocKind.WorkSummary, "s", "e", None, "t", "abstract text", Nil, Nil, (null: PermissionBasis), Map.empty, "d")"""
      )
    )
    assert(!typeChecks("""(null: EmbeddableDoc).copy(text = "abstract text")"""))
    assert(!typeChecks("""(null: EmbeddableDoc).gateDigest"""))
    assert(!typeChecks("summon[scala.deriving.Mirror.ProductOf[EmbeddableDoc]]"))
  }
