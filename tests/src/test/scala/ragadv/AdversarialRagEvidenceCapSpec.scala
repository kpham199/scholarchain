package scholarchain.adversarial.ragadv

import org.scalatest.funsuite.AnyFunSuite
import scholarchain.core.*
import scholarchain.core.Ids.*
import scholarchain.rag.*
import scholarchain.storage.*
import scholarchain.adversarial.ragadv.RagAdv.*

// Threat: a hub entity with unbounded evidence breaks the S3 Vectors metadata limits (the vector
// cannot be written, or is silently truncated with no record of the rest); duplicate or
// separator-bearing evidence IDs corrupt the selection, the record or the metadata/record subset
// check; or a cap outside the documented bounds is accepted. Contract (rag EvidenceCap, DocRecord,
// F1): metadata carries at most `cap` (default 64, max 256) distinct IDs selected by
// cited-in-text-first-then-IdOrder-v1; the S3 record holds every distinct ID and evidenceTotal;
// metadata stays within storage's UNVERIFIED bounds; retrieval accepts the round trip.
//
// Since the N1 sealing (repair 3) documents are built only through Templates + EmbeddableDoc.of, so
// evidence is driven through Spark-export rows: a profile's coauthor edge carries the uncited work
// IDs, its m_work_ids the cited ones, and a work summary's venue the separator-bearing IDs. Every
// profile also carries and cites its frame (researcher, peer, edge ID: RagAdv.profileFrame).
class AdversarialRagEvidenceCapSpec extends AnyFunSuite:
  private def works(n: Int): List[String] =
    (0 until n).toList.map(i => ok(WorkId.fromDblpKey(f"conf/hub/P$i%05d")).value)

  private val frame = profileFrame()

  private def mdEvidence(p: PlannedVector): List[String] =
    p.metadata(RagVectorMetadata.EvidenceIds) match
      case MetaValue.MStrList(xs) => xs
      case other                  => fail(s"evidenceIds is $other")

  private def record(p: PlannedVector): DocRecord.Parsed =
    DocRecord.parse(p.record.json).fold(e => fail(e), identity)

  private def withinLimits(p: PlannedVector): Unit =
    assert(VectorMetadata.errors(p.metadata, p.text, VectorDocPlanner.TextColumn).isEmpty)
    assert(p.metadata.size <= S3VectorsLimits.MaxMetadataKeysUnverified)
    assert(VectorMetadata.byteSize(p.metadata) <= S3VectorsLimits.MaxMetadataBytesUnverified)

  test(
    "10,000 uncited evidence IDs: metadata keeps the default cap with cited IDs first, the record holds all, retrieval accepts the round trip"
  ) {
    val ev10k = works(10000)
    // the text cites three IDs from the end of IdOrder (plus the frame), so they are selected first
    val cited = ev10k.takeRight(3)
    val p     = plan(profileDoc(cited = cited, uncited = ev10k.reverse))
    withinLimits(p)
    val md       = mdEvidence(p)
    val citedAll = (frame ++ cited).toList.sorted(using IdOrder)
    assert(cited.forall(c => p.text.contains(c)) && !p.text.contains(ev10k.head))
    assert(md.size == EvidenceCap.Default)
    assert(md.take(citedAll.size) == citedAll)
    assert(
      md.drop(citedAll.size) == ev10k
        .filterNot(cited.contains)
        .sorted(using IdOrder)
        .take(EvidenceCap.Default - citedAll.size)
    )
    val total = 10000 + frame.size
    val rec   = record(p)
    assert(
      rec.evidenceIds.size == total && rec.evidenceIds.toSet == ev10k.toSet ++ frame && rec.evidenceTotal == total
    )
    assert(p.evidenceTotal == total && p.provenance("evidence.total") == total.toString)
    assert(p.provenance("evidence.inMetadata") == EvidenceCap.Default.toString)
    val d = accept(researcherIndex, honest(p)).fold(r => fail(r.reason), identity)
    assert(d.evidenceTotal == total && d.evidenceRef == p.record.key && d.evidenceIds.size == 64)
  }

  test(
    "duplicate evidence IDs (repeated in a row and across rows) are counted once in metadata, record and evidenceTotal"
  ) {
    val distinct = works(5000)
    val p        = plan(
      profileDoc(
        cited = distinct.take(7) ++ distinct.take(7),
        uncited = distinct ++ distinct.reverse ++ distinct.take(7)
      )
    )
    val md = mdEvidence(p)
    assert(md.distinct == md)
    val rec = record(p)
    assert(rec.evidenceIds.distinct == rec.evidenceIds && rec.evidenceIds.size == 5000 + frame.size)
    assert(rec.evidenceTotal == 5000 + frame.size && p.evidenceTotal == 5000 + frame.size)
  }

  test("the cap is honoured at exactly Max (256) and refused outside 1..Max") {
    val ids = works(1000)
    val p   = plan(profileDoc(uncited = ids), EvidenceCap.Max)
    withinLimits(p)
    assert(mdEvidence(p).size == EvidenceCap.Max)
    assert(accept(researcherIndex, honest(p)).isRight)
    List(0, -1, EvidenceCap.Max + 1, Int.MaxValue, Int.MinValue).foreach { c =>
      assert(
        VectorDocPlanner.plan(profileDoc(uncited = ids), settings, ev, planRunId, c).isLeft,
        s"cap $c"
      )
    }
    val one = plan(profileDoc(uncited = ids), 1)
    assert(mdEvidence(one).size == 1 && record(one).evidenceIds.size == 1000 + frame.size)
  }

  test("fewer IDs than the cap: all of them are in metadata and in the record") {
    val p = plan(profileDoc(uncited = List(w2.value)))
    assert(mdEvidence(p).toSet == frame + w2.value)
    assert(record(p).evidenceIds.toSet == frame + w2.value)
  }

  test(
    "evidence IDs that contain separators (',', '[', ']', '#', '/', '@', ':') survive plan, record and retrieval intact"
  ) {
    // The venue ID is the only untyped evidence ID a template takes, so each odd ID is the venue of
    // its own work summary. The summary text cites it as "[<id>]", so separator splitting is
    // exercised in selection. (Before N1 these used topic: and inst: prefixes too; no template
    // takes those, so the same characters are carried under venue:.)
    val odd = List(
      "venue:a,b",
      "venue:x]y",
      "venue:[z",
      "venue:t#doc-record",
      "venue:a/b/../c",
      "venue:v@1",
      "venue:rag:v1:researcher:sum:x"
    )
    val q = query(kinds = List(DocKind.WorkSummary), window = None)
    odd.foreach { v =>
      val p        = plan(workDoc(w1, Some(v)))
      val expected = Set(w1.value, r1.value, v)
      withinLimits(p)
      assert(p.text.contains(s"[$v]"), v)
      assert(record(p).evidenceIds.toSet == expected, v)
      assert(mdEvidence(p).toSet == expected, v)
      val d = accept(paperIndex, honest(p), q).fold(r => fail(s"$v: ${r.reason}"), identity)
      assert(d.evidenceIds.toSet == expected, v)
      val ctx = get(
        SemanticContext.build(Nil, List(d.copy(retrievalStep = "vector:i:rank-000001")), Map.empty)
      )
      val back = ujson.read(ctx.toJson)("semanticDescriptions")(0)("evidence").arr.map(_.str).toSet
      assert(back == expected, v)
    }
  }

  test(
    "evidence IDs with whitespace, control characters, lookalike colons or unknown prefixes are refused on the public path"
  ) {
    // The planner re-check of raw evidence lists is covered inside rag (VectorDocsSpec); outside
    // rag the only way to put an ID into a document is a row, so the whole public path is asserted.
    List(
      "venue:a b",
      "venue:a\tb",
      "venue:a\u0000",
      "venue" + u(0xff1a) + "a",
      "Venue:a",
      "venue:",
      "evil:a",
      "",
      "venue:" + "x" * 600
    ).foreach { bad =>
      assert(publicPlan(workRendered(venueId = Some(bad))).isLeft, s"'$bad' planned")
    }
    // the same IDs as work evidence of a profile
    List("work:dblp:a b", "work:dblp:", "Work:dblp:a", "work" + u(0xff1a) + "dblp:a").foreach {
      bad =>
        assert(publicPlan(profileRendered(uncited = List(bad))).isLeft, s"'$bad' planned")
        assert(publicPlan(profileRendered(cited = List(bad))).isLeft, s"'$bad' planned")
    }
  }

  test(
    "maximal-length evidence IDs: the default cap stays within the metadata limit; Max is refused cleanly, not thrown"
  ) {
    val long = (0 until 300).toList.map(i => "work:dblp:" + f"$i%04d" + "v" * (512 - 14))
    assert(long.forall(_.length == 512))
    assert(long.forall(WorkId.parse(_).isRight))
    val p = plan(profileDoc(uncited = long))
    withinLimits(p)
    assert(record(p).evidenceIds.size == 300 + frame.size)
    val atMax =
      VectorDocPlanner.plan(profileDoc(uncited = long), settings, ev, planRunId, EvidenceCap.Max)
    assert(
      atMax.isLeft && atMax.left.toOption.get.exists(_.contains("metadata too large")),
      atMax.map(_.key)
    )
  }

  test(
    "selection is a function of the evidence SET and the text: input order and duplicates do not change it"
  ) {
    val ids = works(500)
    val rnd = new scala.util.Random(64L)
    val ref = mdEvidence(plan(profileDoc(cited = List(ids(250)), uncited = ids)))
    (1 to 10).foreach { _ =>
      val shuffled = rnd.shuffle(ids ++ ids.take(rnd.nextInt(50)))
      assert(mdEvidence(plan(profileDoc(cited = List(ids(250)), uncited = shuffled))) == ref)
    }
    // the cited work (late in IdOrder among 500) is selected with the frame, before the others
    assert(ref.take(frame.size + 1).toSet == frame + ids(250))
  }

  test("metadata evidence over Max, or not a subset of the record, is rejected at retrieval") {
    val p    = plan(profileDoc(uncited = works(400)), EvidenceCap.Max)
    val over = forge(
      p,
      md = _ + (RagVectorMetadata.EvidenceIds -> MetaValue.MStrList(
        record(p).evidenceIds.take(EvidenceCap.Max + 1)
      ))
    )
    assert(accept(researcherIndex, over).isLeft)
    val foreign = forge(
      p,
      md = _ + (RagVectorMetadata.EvidenceIds -> MetaValue.MStrList(
        List(ok(WorkId.fromDblpKey("conf/hub/NOT")).value)
      ))
    )
    assert(reason(researcherIndex, foreign).contains("evidenceIds"))
  }
