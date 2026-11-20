package scholarchain.core

import org.scalatest.funsuite.AnyFunSuite
import scala.io.Source
import scholarchain.core.Validation.*
import upickle.default.*

/** Wire-format contract: frozen JSON per record (src/test/resources/frozen), round trip,
  * schema-version rejection and provenance rejection. Changing a frozen file is a breaking contract
  * change and needs human approval.
  */
class WireContractSpec extends AnyFunSuite:
  import Fixtures.*

  private def frozen(name: String): String =
    val s = Source.fromResource(s"frozen/$name.json")(using scala.io.Codec.UTF8)
    try s.mkString
    finally s.close()

  private def codes[A](r: Either[List[ValidationError], A]): Set[ValidationCode] =
    r.left.getOrElse(Nil).map(_.code).toSet

  private def check[A: ReadWriter](
      name: String,
      value: A,
      hasProvenance: Boolean = true,
      provPath: Seq[String] = Seq("provenance")
  ): Unit =
    def provHolder(obj: upickle.core.LinkedHashMap[String, ujson.Value]) =
      provPath.dropRight(1).foldLeft(obj)((o, k) => o(k).obj)
    test(s"$name: frozen wire format is byte-identical") {
      assert(Wire.write(value) == frozen(name))
    }
    test(s"$name: reads frozen JSON back to the same value") {
      assert(Wire.read[A](frozen(name)) == Right(value))
    }
    test(s"$name: write-read-write round trip is stable") {
      val once = Wire.write(value)
      val back = Wire.read[A](once).fold(es => fail(es.toString), identity)
      assert(Wire.write(back) == once)
    }
    test(s"$name: rejects unsupported schemaVersion") {
      val bad = frozen(name).replaceFirst("\"schemaVersion\":1", "\"schemaVersion\":2")
      assert(codes(Wire.read[A](bad)).contains(ValidationCode.UnsupportedSchemaVersion))
    }
    test(s"$name: rejects missing schemaVersion") {
      val bad = frozen(name).replaceFirst("\"schemaVersion\":1,", "")
      assert(Wire.read[A](bad).isLeft)
    }
    if hasProvenance then
      test(s"$name: rejects missing provenance") {
        val obj = ujson.read(frozen(name)).obj
        provHolder(obj).remove(provPath.last)
        val r = Wire.read[A](ujson.write(obj));
        assert(codes(r) == Set(ValidationCode.MissingProvenance), r.toString)
      }
      test(s"$name: rejects blank provenance fields") {
        val obj = ujson.read(frozen(name)).obj
        provHolder(obj)(provPath.last).obj("datasetId") = ujson.Str("")
        assert(codes(Wire.read[A](ujson.write(obj))).contains(ValidationCode.MissingProvenance))
      }

  check("work", work)
  check("mention", mention)
  check("researcher", researcher)
  check("authorship", authorship)
  check("team", team)
  check("pair", pair)
  check("edge", edge)
  check("metrics", metrics)
  check("venue", venue)
  check("institution", institution)
  check("topic", topic)
  check("decision", decision)
  check("node", node)
  check("gedge", gedge)
  check("evidence", evidence)
  check("bundle", bundle)
  check("plan", plan)
  check("claim", claim)
  check("answer", answer)
  check("manifest", manifest)
  check("prov", prov, hasProvenance = false)
  // Phase 4 additions
  check("reject", Fixtures4.reject)
  check("exactidkey", Fixtures4.exactKey)
  check("exactidgroup", Fixtures4.exactGroup)
  check("matchcandidate", Fixtures4.candidate)
  check("authorpaper", Fixtures4.authorPaper)
  check("pairrecord", Fixtures4.pairRecord)
  check("workdetail", Fixtures4.workDetail)
  check("runreport", Fixtures4.runReport, provPath = Seq("manifest", "provenance"))
  check("enrichmentlink", Fixtures4.link)
  // Phase 5 additions
  check("resolutiondecision", Fixtures5.exactDecision)
  check("resolutiondecisionllm", Fixtures5.llmDecision)
  check("resolvedcluster", Fixtures5.cluster)

  test("enum wire names are frozen") {
    assert(SourceType.values.map(_.wire).toList == List("dblp", "openalex", "crossref", "orcid"))
    assert(MatchOutcome.values.map(_.wire).toList == List("match", "non_match", "review"))
    assert(
      EvidenceType.values.map(_.wire).toList == List(
        "graph_node",
        "graph_edge",
        "document",
        "chunk"
      )
    )
    assert(
      CollaborationMetric.values.map(_.wire).toList ==
        List("degree", "weighted_degree", "betweenness", "bridge_score")
    )
    assert(
      QueryOperation.values.map(_.wire).toList == List(
        "lookup_researcher",
        "find_coauthors",
        "find_bridges",
        "rank_collaborators",
        "explain_path",
        "retrieve_documents"
      )
    )
    assert(
      VerificationStatus.values.map(_.wire).toList ==
        List("supported", "partially_supported", "unsupported")
    )
  }

  test("every enum round-trips and unknown wire names are rejected") {
    SourceType.values.foreach(v => assert(read[SourceType](write(v)) == v))
    MatchOutcome.values.foreach(v => assert(read[MatchOutcome](write(v)) == v))
    EvidenceType.values.foreach(v => assert(read[EvidenceType](write(v)) == v))
    CollaborationMetric.values.foreach(v => assert(read[CollaborationMetric](write(v)) == v))
    QueryOperation.values.foreach(v => assert(read[QueryOperation](write(v)) == v))
    VerificationStatus.values.foreach(v => assert(read[VerificationStatus](write(v)) == v))
    assert(Wire.read[SourceType]("\"nope\"").isLeft)
    assert(Wire.read[VerificationStatus]("\"Supported\"").isLeft)
  }

  test("map keys are written sorted, so output is independent of insertion order") {
    val a = StringMap(Map("b" -> "2", "a" -> "1", "c" -> "3"))
    val b = StringMap(scala.collection.immutable.ListMap("c" -> "3", "a" -> "1", "b" -> "2"))
    assert(write(a) == """{"a":"1","b":"2","c":"3"}""")
    assert(write(a) == write(b))
  }

  test("garbage JSON is a typed error, not an exception") {
    assert(codes(Wire.read[WorkRecord]("{not json")) == Set(ValidationCode.MalformedWire))
  }

  test("malformed stable IDs on the wire are rejected") {
    val bad = frozen("work").replace("work:dblp:reference/vision/Elder14", "work:bogus:x")
    assert(codes(Wire.read[WorkRecord](bad)) == Set(ValidationCode.MalformedId))
    val badR =
      frozen("authorship").replace("rid:orcid:0000-0002-4451-915X", "rid:orcid:0000-0002-4451-9150")
    assert(codes(Wire.read[AuthorshipRecord](badR)) == Set(ValidationCode.MalformedId))
  }

  test("confidence outside [0,1] is rejected on read") {
    val bad = frozen("authorship").replace("\"matchConfidence\":0.95", "\"matchConfidence\":1.5")
    assert(codes(Wire.read[AuthorshipRecord](bad)) == Set(ValidationCode.ConfidenceOutOfRange))
    val neg = frozen("decision").replace("\"confidence\":0.98", "\"confidence\":-0.1")
    assert(codes(Wire.read[MatchDecision](neg)) == Set(ValidationCode.ConfidenceOutOfRange))
  }

  test("NaN confidence is rejected, in memory and on the wire") {
    assert(
      codes(authorship.copy(matchConfidence = Double.NaN).validated) ==
        Set(ValidationCode.ConfidenceOutOfRange)
    )
    assert(
      codes(authorship.copy(matchConfidence = Double.PositiveInfinity).validated) ==
        Set(ValidationCode.ConfidenceOutOfRange)
    )
    val bad = frozen("authorship").replace("\"matchConfidence\":0.95", "\"matchConfidence\":NaN")
    assert(Wire.read[AuthorshipRecord](bad).isLeft)
    val badStr =
      frozen("authorship").replace("\"matchConfidence\":0.95", "\"matchConfidence\":\"NaN\"")
    assert(Wire.read[AuthorshipRecord](badStr).isLeft)
  }

  test("a claim without evidence cannot be supported") {
    val bad = claim.copy(evidenceIds = Nil)
    assert(codes(bad.validated) == Set(ValidationCode.MissingRequired))
    assert(claim.copy(evidenceIds = Nil, status = VerificationStatus.Unsupported).validated.isRight)
    val json = frozen("claim").replace("\"evidenceIds\":[\"ev-1\"]", "\"evidenceIds\":[]")
    assert(Wire.read[AnswerClaim](json).isLeft)
  }

  test("provenance requires a git commit code version") {
    assert(
      codes(prov.copy(codeVersion = "UNKNOWN").validated) == Set(ValidationCode.MissingProvenance)
    )
    assert(prov.copy(codeVersion = "c96609e-dirty").validated.isRight)
    assert(
      codes(prov.copy(outputLocation = " ").validated) == Set(ValidationCode.MissingProvenance)
    )
  }

  test("a researcher with an ORCID must carry the ORCID based ID") {
    val bad = researcher.copy(researcherId = rLocal)
    assert(codes(bad.validated) == Set(ValidationCode.IdMismatch))
  }

  test("a self pair candidate on the wire is rejected as SelfPair") {
    val obj = ujson.read(frozen("pair"))
    obj("b") = obj("a")
    assert(
      codes(Wire.read[CoauthorPairCandidate](ujson.write(obj))) == Set(ValidationCode.SelfPair)
    )
  }

  test("a non-canonical undirected graph edge on the wire is rejected") {
    val obj  = ujson.read(frozen("gedge"))
    val from = obj("from")
    obj("from") = obj("to")
    obj("to") = from
    val res = Wire.read[GraphEdge](ujson.write(obj))
    assert(codes(res).contains(ValidationCode.NonCanonicalPair))
    // the same swap is fine for a directed edge only when the edge ID is recomputed; here the ID
    // no longer matches, so it is still rejected
    obj("directed") = true
    assert(Wire.read[GraphEdge](ujson.write(obj)).isLeft)
  }

  test("duplicate evidence IDs in a bundle are rejected") {
    assert(bundle.copy(items = List(evidence, evidence)).validated.isLeft)
  }
