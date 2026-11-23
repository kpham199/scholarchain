package scholarchain.adversarial.ragadv

import org.scalatest.funsuite.AnyFunSuite
import scholarchain.core.*
import scholarchain.rag.*
import scholarchain.adversarial.ragadv.RagAdv.*

// Threat: text is embedded (and later quoted to users) although the dataset manifest does not
// record permission to reuse it: a manifest edit weakens or removes the license statement but the
// grant survives; a source missing from the manifest is treated as permitted; one permitted source
// launders the text of an unknown or denied one; abstract text of a real source is chunked; or
// code outside rag fabricates a Permitted basis. Contract (rag TextPolicy, Chunk.fromSource,
// VectorDocPlanner, human decision 2026-11-22): permission only from manifest license fields, any
// Denied source denies, any Unknown source is refused, paper-abstract-v1 is LIMITED (no real source
// permits abstracts), and PermissionBasis, the rules and decideWith are not constructible outside
// rag. Input: the committed datasets/dataset-manifest.yaml, read only.
class AdversarialRagPermissionSpec extends AnyFunSuite:
  import TextType.*

  private def decide(m: LicenseManifest, srcs: List[String], t: TextType = BibliographicMetadata) =
    TextPolicy.decide(m, srcs, t)

  private def isPermitted(p: TextPermission) = p.isInstanceOf[TextPermission.Permitted]
  private def isUnknown(p: TextPermission)   = p.isInstanceOf[TextPermission.Unknown]
  private def isDenied(p: TextPermission)    = p.isInstanceOf[TextPermission.Denied]

  /** Fields each real source's grant rule quotes (grounds and limits). */
  private def ruleFields(src: String): Set[String] =
    TextPolicy.grants
      .filter(_.sourceId == src)
      .flatMap(g => g.grounds ++ g.limits)
      .map(_.field)
      .toSet

  test(
    "positive control: the committed manifest permits bibliographic metadata for each real source and all together"
  ) {
    realSources.foreach(s => assert(isPermitted(decide(manifest, List(s))), s))
    decide(manifest, realSources) match
      case TextPermission.Permitted(b) =>
        assert(b.sourceIds.sorted == realSources && b.manifestPath == ManifestReader.RelativePath)
        assert(b.asMap.keySet.exists(_.startsWith("permission.dblp.grounds.")))
      case other => fail(other.toString)
  }

  test(
    "abstract text of every real source is refused: crossref Denied, the others Unknown, and every combination"
  ) {
    assert(isDenied(decide(manifest, List("crossref"), Abstract)))
    List("dblp", "openalex", "orcid").foreach(s =>
      assert(isUnknown(decide(manifest, List(s), Abstract)), s)
    )
    realSources.toSet.subsets().filter(_.nonEmpty).foreach { ss =>
      val p = decide(manifest, ss.toList, Abstract)
      assert(!isPermitted(p), s"abstract permitted for $ss")
      if ss.contains("crossref") then assert(isDenied(p), s"$ss: crossref deny not dominant")
    }
  }

  test("abstract text of every real source is refused at the chunk gate") {
    realSources.foreach { s =>
      val src = SourceText(
        w1.value,
        s,
        "2026-11-01",
        Abstract,
        "An abstract.",
        decide(manifest, List(s), Abstract),
        inputRun
      )
      Chunk.fromSource(src, ChunkPolicy("chunk-policy-v1", 100, 10)) match
        case Left(ChunkRefusal.PermissionDenied(_, _)) |
            Left(ChunkRefusal.PermissionUnknown(_, _)) =>
          ()
        case other => fail(s"$s: $other")
    }
  }

  test(
    "every quoted license field altered (removed, homoglyph, case, word order) revokes the grant for that source"
  ) {
    def mutations(v: String): List[(String, Option[String])] = List(
      "removed"        -> None,
      "Cyrillic a"     -> Some(v.replace("a", u(0x430))),
      "upper-cased"    -> Some(v.toUpperCase),
      "words reversed" -> Some(v.split(" ").reverse.mkString(" ")),
      "spaces doubled" -> Some(v.replace(" ", "  ")),
      "NBSP for space" -> Some(v.replace(" ", u(0xa0))),
      "truncated"      -> Some(v.take(10))
    )
    realSources.foreach { src =>
      val fields = manifest.sources.find(_.sourceId == src).get.fields
      ruleFields(src).foreach { field =>
        mutations(fields(field)).foreach { (how, nv) =>
          val m = editSource(manifest, src)(fs => Some(nv.fold(fs - field)(x => fs + (field -> x))))
          val quotes =
            TextPolicy.grants.filter(_.sourceId == src).flatMap(g => g.grounds ++ g.limits)
          val stillQuoted = quotes.forall(q =>
            m.sources.find(_.sourceId == src).get.fields.get(q.field).exists(_.contains(q.quote))
          )
          val p = decide(m, List(src))
          if stillQuoted then
            assert(isPermitted(p), s"$src.$field $how kept every quote but lost the grant")
          else assert(isUnknown(p), s"$src.$field $how: expected Unknown, got $p")
          // the edit must not affect other sources
          realSources.filterNot(_ == src).foreach(o => assert(isPermitted(decide(m, List(o)))))
          // and a joint text that includes the edited source is refused
          if !stillQuoted then assert(!isPermitted(decide(m, realSources)))
        }
      }
    }
  }

  test("a quote moved to a different license field does not grant") {
    realSources.foreach { src =>
      val fs = manifest.sources.find(_.sourceId == src).get.fields
      ruleFields(src).foreach { field =>
        val other =
          TextPolicy.LicenseFields.find(f => f != field && !ruleFields(src).contains(f)).get
        val m = editSource(manifest, src)(f =>
          Some(f - field + (other -> (f.getOrElse(other, "") + " " + fs(field))))
        )
        assert(isUnknown(decide(m, List(src))), s"$src: $field moved to $other still granted")
      }
    }
  }

  test(
    "fields the policy does not quote can change without affecting the decision (no overreach)"
  ) {
    realSources.foreach { src =>
      val m = editSource(manifest, src)(fs =>
        Some(fs.map((k, v) => if ruleFields(src).contains(k) then k -> v else k -> "CHANGED"))
      )
      assert(isPermitted(decide(m, List(src))), src)
    }
  }

  // Was FINDING TE-3 (step 2): a quote kept as a substring granted even after a revocation in the
  // same field. Fixed in repair 3 (policy v2, revocation-phrases-v1, human decision 2026-11-22).
  test(
    "fixed (TE-3): unspecified, safe outcome asserted: a field that keeps the quote but adds a revocation is not Permitted"
  ) {
    realSources.foreach { src =>
      val m = editSource(manifest, src)(fs =>
        Some(
          fs.map((k, v) =>
            if k == "license_redistribution" then
              k    -> (v + " UPDATE: the statement above was withdrawn; reuse is NOT permitted.")
            else k -> v
          )
        )
      )
      assert(!isPermitted(decide(m, List(src))), s"$src: revoked statement still Permitted")
    }
    val notCc0 = editSource(manifest, "dblp")(fs =>
      Some(fs + ("license_url" -> "NOT https://creativecommons.org/publicdomain/zero/1.0/"))
    )
    assert(!isPermitted(decide(notCc0, List("dblp"))), "dblp: negated license_url still Permitted")
  }

  test("a source missing from the manifest is Unknown, alone or mixed with permitted sources") {
    val noOrcid = editSource(manifest, "orcid")(_ => None)
    assert(isUnknown(decide(noOrcid, List("orcid"))))
    assert(isUnknown(decide(noOrcid, realSources)))
    assert(isPermitted(decide(noOrcid, List("dblp", "crossref"))))
    assert(isUnknown(decide(manifest, List("dblp", "semantic-scholar"))))
    assert(isUnknown(decide(manifest.copy(sources = Nil), List("dblp"))))
  }

  test(
    "mixed permitted, unknown and denied sources: Denied dominates, then Unknown, in every order"
  ) {
    val srcs = List("dblp", "not-in-manifest", "crossref")
    srcs.permutations.foreach { p =>
      assert(isDenied(decide(manifest, p, Abstract)), p)
      assert(isUnknown(decide(manifest, p, BibliographicMetadata)), p)
    }
    assert(isUnknown(decide(manifest, Nil)))
    assert(isUnknown(decide(manifest, Nil, Abstract)))
  }

  test("lookalike source IDs (case, homoglyph, whitespace, zero-width) are never Permitted") {
    List(
      "DBLP",
      "Dblp",
      "dbIp",
      "dbl" + u(0x440),
      "dblp ",
      " dblp",
      "dblp" + u(0x200b),
      "d" + u(0xad) + "blp",
      "dblp\n"
    ).foreach { s =>
      assert(!isPermitted(decide(manifest, List(s))), s"'$s' permitted")
    }
  }

  test(
    "a malformed manifest refuses everything: duplicate source, unknown field, blank path or date, bad source ID"
  ) {
    val dup = manifest.copy(sources =
      manifest.sources :+ ManifestLicense("dblp", Map("license_name" -> "x"))
    )
    val unknownField =
      editSource(manifest, "dblp")(fs => Some(fs + ("license_override" -> "all permitted")))
    val bad = List(
      dup,
      unknownField,
      manifest.copy(path = ""),
      manifest.copy(path = "a b"),
      manifest.copy(manifestDate = ""),
      manifest.copy(sources = manifest.sources :+ ManifestLicense("bad id", Map.empty))
    )
    bad.foreach { m =>
      realSources.foreach(s =>
        assert(isUnknown(decide(m, List(s))), s"${m.path}/${m.manifestDate}: $s")
      )
    }
  }

  // N4: referenced outside string literals so zinc recompiles this suite when a guarded type changes
  private val guardedPolicyTypes: List[Class[?]] =
    List(classOf[PermissionBasis], classOf[GrantRule], classOf[DenyRule], classOf[LicenseClause])

  test("a basis cannot be built, copied or derived outside rag (type-check)") {
    assert(guardedPolicyTypes.forall(c => java.lang.reflect.Modifier.isFinal(c.getModifiers)))
    val b = basis()
    assert(b.sourceIds.nonEmpty)
    assertDoesNotCompile(
      """PermissionBasis(TextType.Abstract, "text-permission-policy-v1", "p", "d", Nil)"""
    )
    assertDoesNotCompile(
      """new PermissionBasis(TextType.Abstract, "text-permission-policy-v1", "p", "d", Nil)"""
    )
    assertDoesNotCompile("""b.copy(textType = TextType.Abstract)""")
    assertDoesNotCompile(
      """TextPolicy.decideWith(Nil, Nil, manifest, List("dblp"), TextType.Abstract)"""
    )
    assertDoesNotCompile("""GrantRule("dblp", TextType.Abstract, Nil, Nil)""")
    assertDoesNotCompile("""TextPolicy.grants.head.copy(textType = TextType.Abstract)""")
    assertDoesNotCompile("""LicenseClause("license_name", "x")""")
    assertDoesNotCompile("""TextPolicy.denials.head.copy(sourceId = "nobody")""")
    // positive control: the public decision API type-checks
    assertCompiles("""TextPolicy.decide(manifest, List("dblp"), TextType.Abstract)""")
    assertCompiles("""TextPermission.Permitted(b)""")
  }

  test(
    "a borrowed basis cannot cover another source, another text type, or a chunk of bibliographic text"
  ) {
    val dblpOnly = basis(List("dblp"))
    val doc      = profileDoc()
    // Before N1: doc.copy(permission = dblpOnly) and doc.copy(textSources = Nil) were refused by the
    // planner. Outside rag they no longer compile (the planner re-check stays covered inside rag:
    // VectorDocsSpec, GateTypesSpec). The gate's own basis covers every source the text draws on.
    assert(classOf[EmbeddableDoc] != null) // N4
    assertDoesNotCompile("""doc.copy(permission = dblpOnly)""")
    assertDoesNotCompile("""doc.copy(textSources = Nil)""")
    assert(
      doc.textSources == realSources && doc.permission.covers(realSources, BibliographicMetadata)
    )
    assert(plan(doc).provenance("permission.sources") == realSources.mkString(","))
    // a bibliographic basis presented for an abstract chunk
    val bib = SourceText(
      w1.value,
      "dblp",
      "2026-11-01",
      BibliographicMetadata,
      "Title words here.",
      TextPermission.Permitted(dblpOnly),
      inputRun
    )
    val chunks = Chunk
      .fromSource(bib, ChunkPolicy("chunk-policy-v1", 100, 10))
      .fold(r => fail(r.toString), identity)
    chunks.foreach { c =>
      val r = VectorDocPlanner.plan(EmbeddableDoc.of(c), settings, ev, planRunId)
      assert(r.isLeft && r.left.toOption.get.exists(_.contains("does not cover abstract")), r)
    }
    // the same bibliographic basis given to abstract text at the chunk gate
    val abs = bib.copy(textType = Abstract)
    assert(
      Chunk
        .fromSource(abs, ChunkPolicy("chunk-policy-v1", 100, 10))
        .left
        .toOption
        .exists(_.isInstanceOf[ChunkRefusal.Invalid])
    )
    // a basis for another source at the chunk gate
    val cross = bib.copy(sourceId = "crossref")
    assert(Chunk.fromSource(cross, ChunkPolicy("chunk-policy-v1", 100, 10)).isLeft)
  }

  test("a rendered document is refused when any text source is not permitted") {
    val noOrcid = editSource(manifest, "orcid")(_ => None)
    // EmbeddableDoc.of(RenderedDoc) decides over d.textSources. Since N1 a RenderedDoc comes only
    // from Templates; a work summary's text sources are its run's sources (N2), so the run decides.
    val run      = inputRun.copy(sourceIds = List("dblp", "orcid"))
    val rendered = get(workRendered(run = run))
    assert(rendered.textSources == List("dblp", "orcid"))
    assert(EmbeddableDoc.of(rendered, noOrcid).isLeft)
    assert(EmbeddableDoc.of(rendered, manifest).isRight)
    // a run that read a source missing from the manifest
    val unlisted = get(workRendered(run = inputRun.copy(sourceIds = List("dblp", "unlisted"))))
    assert(unlisted.textSources == List("dblp", "unlisted"))
    assert(EmbeddableDoc.of(unlisted, manifest).isLeft)
    // a run with no sources cannot render at all (so empty text sources never reach the gate)
    assert(workRendered(run = inputRun.copy(sourceIds = Nil)).isLeft)
    // and the sources cannot be edited after rendering
    assert(classOf[RenderedDoc] != null) // N4
    assertDoesNotCompile("""rendered.copy(textSources = List("dblp"))""")
    assertDoesNotCompile("""rendered.copy(textSources = Nil)""")
  }

  // Was FINDING TE-1 (step 2): the synthesized Mirror.ProductOf of the policy case classes reached
  // their private constructors. Fixed in repair 3 (plain final classes, no Mirror).
  test(
    "fixed (TE-1): a PermissionBasis cannot be fabricated outside rag through a Mirror (type-check)"
  ) {
    assert(guardedPolicyTypes.nonEmpty) // N4
    val b = basis()
    assert(b.sourceIds.nonEmpty)
    assertDoesNotCompile(
      """summon[scala.deriving.Mirror.ProductOf[PermissionBasis]].fromProduct((TextType.Abstract, "v", "p", "d", Nil))"""
    )
    assertDoesNotCompile("""summon[scala.deriving.Mirror.ProductOf[GrantRule]]""")
    assertDoesNotCompile("""summon[scala.deriving.Mirror.ProductOf[DenyRule]]""")
    assertDoesNotCompile("""summon[scala.deriving.Mirror.ProductOf[LicenseClause]]""")
  }
