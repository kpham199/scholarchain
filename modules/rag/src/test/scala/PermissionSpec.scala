package scholarchain.rag

import org.scalatest.funsuite.AnyFunSuite
import scholarchain.rag.RagFixtures.{*, given}

/** Text permission decided from the license fields of the real `datasets/dataset-manifest.yaml`
  * (human decision 2026-11-22). No license term is invented: every grant quotes manifest text.
  */
class PermissionSpec extends AnyFunSuite:
  private val all = List("crossref", "dblp", "openalex", "orcid")

  private def basis(p: TextPermission): PermissionBasis = p match
    case TextPermission.Permitted(b) => b
    case other                       => fail(other.toString)

  test("the manifest is read verbatim: four sources, license fields only, valid") {
    assert(manifest.path == TextPolicy.ManifestPath)
    assert(manifest.manifestDate == "2026-11-20")
    assert(manifest.sources.map(_.sourceId).sorted == all)
    assert(manifest.errors.isEmpty, manifest.errors)
    manifest.sources.foreach(s =>
      assert(s.fields.keySet == TextPolicy.LicenseFields.toSet, s.sourceId)
    )
  }

  test("every quoted ground and limit of policy v1 is present in the manifest field it names") {
    TextPolicy.grants.foreach { g =>
      val fs = manifest.sources.find(_.sourceId == g.sourceId).get.fields
      (g.grounds ++ g.limits).foreach(c =>
        assert(c.holdsIn(fs), s"${g.sourceId} ${c.field}: ${c.quote}")
      )
    }
    TextPolicy.denials.foreach { d =>
      val fs = manifest.sources.find(_.sourceId == d.sourceId).get.fields
      assert(d.ground.holdsIn(fs), s"${d.sourceId} ${d.ground.field}")
    }
  }

  test(
    "bibliographic metadata: Permitted for each source, with source IDs and the fields it rests on"
  ) {
    all.foreach { s =>
      val b = basis(TextPolicy.decide(manifest, List(s), TextType.BibliographicMetadata))
      assert(b.sourceIds == List(s) && b.textType == TextType.BibliographicMetadata)
      assert(b.policyVersion == TextPolicy.Version && b.manifestPath == TextPolicy.ManifestPath)
      assert(b.grants.head.grounds.nonEmpty)
      b.grants.head.grounds.foreach((f, _) => assert(TextPolicy.LicenseFields.contains(f)))
    }
    val m = basis(TextPolicy.decide(manifest, all.reverse, TextType.BibliographicMetadata)).asMap
    assert(m("permission.sources") == "crossref,dblp,openalex,orcid")
    assert(
      m("permission.crossref.grounds.license_redistribution") ==
        "almost none of the metadata is subject to copyright, and you may use it for any purpose"
    )
    assert(m("permission.orcid.limits.license_redistribution").contains("privacy and publicity"))
  }

  test(
    "abstracts: LIMITED. crossref Denied by its own field, the others Unknown, mixtures refused"
  ) {
    TextPolicy.decide(manifest, List("crossref"), TextType.Abstract) match
      case TextPermission.Denied(r) =>
        assert(r.contains("crossref abstract: license_redistribution"))
      case other => fail(other.toString)
    List("dblp", "openalex", "orcid").foreach(s =>
      assert(
        TextPolicy.decide(manifest, List(s), TextType.Abstract).isInstanceOf[TextPermission.Unknown]
      )
    )
    assert(TextPolicy.decide(manifest, all, TextType.Abstract).isInstanceOf[TextPermission.Denied])
  }

  test("Unknown stays refused: unlisted sources, no sources, and a manifest that lost its words") {
    assert(
      TextPolicy
        .decide(manifest, List("dblp", "acm"), TextType.BibliographicMetadata)
        .isInstanceOf[TextPermission.Unknown]
    )
    assert(
      TextPolicy
        .decide(manifest, Nil, TextType.BibliographicMetadata)
        .isInstanceOf[TextPermission.Unknown]
    )
    val edited = manifest.copy(sources =
      manifest.sources.map(s =>
        if s.sourceId == "dblp" then
          s.copy(fields = s.fields + ("license_redistribution" -> "Not stated."))
        else s
      )
    )
    assert(
      TextPolicy
        .decide(edited, List("dblp"), TextType.BibliographicMetadata)
        .isInstanceOf[TextPermission.Unknown]
    )
    val dup = manifest.copy(sources = manifest.sources :+ manifest.sources.head)
    assert(
      TextPolicy
        .decide(dup, List("dblp"), TextType.BibliographicMetadata)
        .isInstanceOf[TextPermission.Unknown]
    )
  }

  private def edit(src: String)(f: Map[String, String] => Map[String, String]): LicenseManifest =
    manifest.copy(sources =
      manifest.sources.map(s => if s.sourceId == src then s.copy(fields = f(s.fields)) else s)
    )

  private val ruleFields: Map[String, List[String]] = TextPolicy.grants
    .groupBy(_.sourceId)
    .map((s, gs) => s -> gs.flatMap(g => (g.grounds ++ g.limits).map(_.field)).distinct)

  test(
    "revocation (policy v2): no quoted field of the committed manifest contains a revocation phrase"
  ) {
    assert(TextPolicy.Version == "text-permission-policy-v2")
    assert(TextPolicy.RevocationPhrasesVersion == "revocation-phrases-v1")
    ruleFields.foreach { (src, fs) =>
      val fields = manifest.sources.find(_.sourceId == src).get.fields
      fs.foreach(f => assert(TextPolicy.revocationsIn(fields(f)).isEmpty, s"$src $f"))
    }
    // the existing negations are not revocations
    List(
      "ORCID does not impose conditions on access and use",
      "the waiver does not cover resources linked from an ORCID record",
      "do not modify data so as to make it false",
      "The formal license file in the snapshot bucket root was not read.",
      "Our samplers do not select abstracts."
    ).foreach(s => assert(TextPolicy.revocationsIn(s).isEmpty, s))
  }

  test(
    "revocation (policy v2): a quoted field that also revokes or prohibits fails closed (TE-3)"
  ) {
    val appended = List(
      " UPDATE: the statement above was withdrawn; reuse is NOT permitted.",
      " Reuse is prohibited.",
      " This permission has been REVOKED.",
      " You may not redistribute this data."
    )
    ruleFields.foreach { (src, fs) =>
      fs.foreach { f =>
        appended.foreach { tail =>
          val m = edit(src)(x => x + (f -> (x(f) + tail)))
          TextPolicy.decide(m, List(src), TextType.BibliographicMetadata) match
            case TextPermission.Unknown(r) =>
              assert(r.contains("revocation or prohibition language"), r)
            case other => fail(s"$src $f +$tail: $other")
          // joint text with a revoked source is refused too; other sources are unaffected
          assert(
            !TextPolicy
              .decide(
                m,
                List("crossref", "dblp", "openalex", "orcid"),
                TextType.BibliographicMetadata
              )
              .isInstanceOf[TextPermission.Permitted]
          )
          all.filterNot(_ == src).foreach { o =>
            assert(
              TextPolicy
                .decide(m, List(o), TextType.BibliographicMetadata)
                .isInstanceOf[TextPermission.Permitted]
            )
          }
        }
      }
    }
    val notCc0 = edit("dblp")(
      _ + ("license_url" -> "NOT https://creativecommons.org/publicdomain/zero/1.0/")
    )
    assert(
      TextPolicy
        .decide(notCc0, List("dblp"), TextType.BibliographicMetadata)
        .isInstanceOf[TextPermission.Unknown]
    )
    // a revocation in a field no rule quotes does not change the decision
    val elsewhere = edit("dblp")(_ + ("license_attribution" -> "Reuse is NOT permitted."))
    assert(
      TextPolicy
        .decide(elsewhere, List("dblp"), TextType.BibliographicMetadata)
        .isInstanceOf[TextPermission.Permitted]
    )
    // a denial is never weakened: crossref abstracts stay Denied with a revocation appended
    val crossRevoked = edit("crossref")(x =>
      x + ("license_redistribution" -> (x("license_redistribution") + " Withdrawn."))
    )
    assert(
      TextPolicy
        .decide(crossRevoked, List("crossref"), TextType.Abstract)
        .isInstanceOf[TextPermission.Denied]
    )
  }
