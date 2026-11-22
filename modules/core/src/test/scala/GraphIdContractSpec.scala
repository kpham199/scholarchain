package scholarchain.core

import org.scalatest.funsuite.AnyFunSuite
import scholarchain.core.GraphIds.*
import scholarchain.core.Ids.*

/** Graph-output IDs (component, community, path, summary), window labels and the evidence-ID
  * parser. The two path hashes were computed with `sha256sum` over the documented
  * [[Hashing.digestParts]] byte layout (`20:scholarchain-path-v1|29:<node 1>|29:<node 2>|`); the
  * same layout reproduces the frozen `digestParts` vector of IdContractSpec. Changing any expected
  * value here is a breaking contract change.
  */
class GraphIdContractSpec extends AnyFunSuite:
  import Fixtures.*

  private def codes[A](r: Either[List[ValidationError], A]): Set[ValidationCode] =
    r.left.getOrElse(Nil).map(_.code).toSet

  private val w2020_2021 = TimeWindow(2020, 2021)

  private val pathFwd = "pth:6fba26121666cac0218d71e0e73cfc5f1db5ea1129ce8f3e62e6484ba9979a05"
  private val pathRev = "pth:18c1ded4e6711b33d91090110ec58f3148120e3b77b712de5dcabf4b33e37b3a"

  // ---------------------------------------------------------------- window labels
  test("window labels are <start>-<end> and round-trip") {
    assert(WindowLabel.of(w2020_2021) == "2020-2021")
    assert(WindowLabel.parse("2020-2021") == Right(w2020_2021))
    assert(WindowLabel.parse("2020-2020") == Right(TimeWindow(2020, 2020)))
  }

  test("malformed or inverted window labels are rejected") {
    assert(codes(WindowLabel.parse("2021-2020")) == Set(ValidationCode.InvalidTimeWindow))
    assert(codes(WindowLabel.parse("2020")) == Set(ValidationCode.InvalidTimeWindow))
    assert(codes(WindowLabel.parse("20-21")) == Set(ValidationCode.InvalidTimeWindow))
    assert(codes(WindowLabel.parse(null)) == Set(ValidationCode.InvalidTimeWindow))
    assert(WindowLabel.parse("0999-2020").isLeft)
  }

  // ---------------------------------------------------------------- component and community
  test("component and community IDs are prefix + smallest member researcher ID") {
    val cc  = ComponentId.of(rNowotny)
    val com = CommunityId.of(rNowotny)
    assert(cc.value == "cc:rid:orcid:0000-0002-4451-915X")
    assert(com.value == "com:rid:orcid:0000-0002-4451-915X")
    assert(cc.anchor == rNowotny)
    assert(com.anchor == rNowotny)
    assert(ComponentId.parse(cc.value) == Right(cc))
    assert(CommunityId.parse(com.value) == Right(com))
    assert(ComponentId.of(rLocal).value == "cc:" + rLocal.value)
  }

  test("component and community IDs with a bad prefix or anchor are rejected") {
    val bad = List(
      "cc:",
      "cc:nobody",
      "cc:rid:orcid:0000-0002-4451-9150",
      "com:rid:orcid:0000-0002-4451-915X",
      "CC:rid:orcid:0000-0002-4451-915X"
    )
    bad.foreach(s => assert(codes(ComponentId.parse(s)) == Set(ValidationCode.MalformedId), s))
    assert(codes(CommunityId.parse("cc:" + rNowotny.value)) == Set(ValidationCode.MalformedId))
    assert(codes(CommunityId.parse("com:x")) == Set(ValidationCode.MalformedId))
    assert(codes(ComponentId.parse(null)) == Set(ValidationCode.MalformedId))
  }

  // ---------------------------------------------------------------- path
  test("path IDs are frozen and depend on traversal order") {
    assert(PathId.of(Seq(rNowotny, rDemo)).map(_.value) == Right(pathFwd))
    assert(PathId.of(Seq(rDemo, rNowotny)).map(_.value) == Right(pathRev))
    assert(PathId.of(Seq(rNowotny, rDemo)) == PathId.of(Seq(rNowotny, rDemo)))
    assert(PathId.parse(pathFwd).map(_.value) == Right(pathFwd))
  }

  test("paths need at least two distinct nodes, and malformed path IDs are rejected") {
    assert(codes(PathId.of(Seq(rNowotny))) == Set(ValidationCode.InvalidValue))
    assert(codes(PathId.of(Seq(rNowotny, rDemo, rNowotny))) == Set(ValidationCode.InvalidValue))
    assert(codes(PathId.parse(pathFwd.drop(4))) == Set(ValidationCode.MalformedId))
    assert(codes(PathId.parse(pathFwd.toUpperCase)) == Set(ValidationCode.MalformedId))
    assert(codes(PathId.parse("path:" + pathFwd.drop(4))) == Set(ValidationCode.MalformedId))
  }

  // ---------------------------------------------------------------- summary
  test("summary IDs embed kind, window label and a typed entity ID") {
    val r = ok(SummaryId.of(SummaryKind.Researcher, w2020_2021, rNowotny.value))
    assert(r.value == "sum:researcher:2020-2021:rid:orcid:0000-0002-4451-915X")
    assert(r.kind == SummaryKind.Researcher)
    assert(r.window == w2020_2021)
    assert(r.entityId == rNowotny.value)
    val c = ok(SummaryId.of(SummaryKind.Community, w2020_2021, CommunityId.of(rDemo).value))
    assert(c.value == "sum:community:2020-2021:com:rid:orcid:0000-0002-1825-0097")
    val p = ok(SummaryId.of(SummaryKind.Path, w2020_2021, pathFwd))
    assert(p.value == s"sum:path:2020-2021:$pathFwd")
    assert(p.kind == SummaryKind.Path)
    assert(SummaryId.parse(p.value) == Right(p))
    assert(SummaryKind.values.map(_.wire).toList == List("researcher", "community", "path"))
  }

  test("summary IDs with an unknown kind, bad window or mismatched entity are rejected") {
    val rid = rNowotny.value
    assert(SummaryId.parse(s"sum:team:2020-2021:$rid").isLeft)
    assert(
      codes(SummaryId.parse(s"sum:researcher:2021-2020:$rid")) ==
        Set(ValidationCode.InvalidTimeWindow)
    )
    assert(codes(SummaryId.parse(s"sum:community:2020-2021:$rid")).nonEmpty)
    assert(codes(SummaryId.parse(s"sum:path:2020-2021:$rid")).nonEmpty)
    assert(codes(SummaryId.parse("sum:researcher:2020-2021")) == Set(ValidationCode.MalformedId))
    assert(codes(SummaryId.parse(s"summary:researcher:2020-2021:$rid")).nonEmpty)
  }

  test("graph IDs round-trip on the wire and bad prefixes are rejected on read") {
    val cc = ComponentId.of(rNowotny)
    assert(Wire.read[ComponentId](Wire.write(cc)) == Right(cc))
    val p = ok(PathId.parse(pathFwd))
    assert(Wire.read[PathId](Wire.write(p)) == Right(p))
    assert(codes(Wire.read[ComponentId]("\"com:x\"")) == Set(ValidationCode.MalformedId))
    assert(codes(Wire.read[CommunityId]("\"cc:x\"")) == Set(ValidationCode.MalformedId))
    assert(codes(Wire.read[SummaryId]("\"sum:x\"")) == Set(ValidationCode.MalformedId))
  }

  // ---------------------------------------------------------------- evidence IDs
  test("evidence kind wire names and prefixes are frozen and pairwise distinct") {
    assert(
      EvidenceKind.values.map(k => s"${k.wire}=${k.prefix}").toList == List(
        "researcher=rid",
        "work=work",
        "mention=mref",
        "coauthor_edge=cae",
        "graph_edge=gre",
        "chunk=chk",
        "component=cc",
        "community=com",
        "path=pth",
        "summary=sum",
        "venue=venue",
        "institution=inst",
        "topic=topic"
      )
    )
    assert(EvidenceKind.values.map(_.prefix).distinct.length == EvidenceKind.values.length)
  }

  test("one parser maps every evidence ID to its kind") {
    val mref    = ok(MentionRef.of(workDblp, 0))
    val summary = ok(SummaryId.of(SummaryKind.Path, w2020_2021, pathFwd))
    val samples = List(
      rNowotny.value                 -> EvidenceKind.Researcher,
      workDblp.value                 -> EvidenceKind.Work,
      mref.value                     -> EvidenceKind.Mention,
      edgeId.value                   -> EvidenceKind.CoauthorEdge,
      graphEdgeId.value              -> EvidenceKind.GraphEdge,
      chunkId.value                  -> EvidenceKind.Chunk,
      ComponentId.of(rNowotny).value -> EvidenceKind.Component,
      CommunityId.of(rNowotny).value -> EvidenceKind.Community,
      pathFwd                        -> EvidenceKind.Path,
      summary.value                  -> EvidenceKind.Summary,
      "venue:dblp:reference-vision"  -> EvidenceKind.Venue,
      "inst:ror:example"             -> EvidenceKind.Institution,
      "topic:graph-theory"           -> EvidenceKind.Topic
    )
    samples.foreach { (id, kind) =>
      assert(EvidenceId.parse(id) == Right(EvidenceRef(kind, id)), id)
      assert(EvidenceId.kindOf(id) == Right(kind), id)
    }
  }

  test("evidence IDs with an unknown prefix or a malformed body are rejected") {
    val bad = List(
      "foo:bar",
      "abc",
      "",
      "rid:bogus",
      "cc:nobody",
      "com:",
      "pth:xyz",
      "sum:researcher:2020-2021:x",
      "cae:00",
      "venue:",
      "topic:has space"
    )
    bad.foreach(s => assert(codes(EvidenceId.parse(s)) == Set(ValidationCode.MalformedId), s))
    assert(codes(EvidenceId.parse(null)) == Set(ValidationCode.MalformedId))
    assert(EvidenceId.errors("evidenceIds", "foo:bar").map(_.path) == List("evidenceIds"))
    assert(EvidenceId.errors("evidenceIds", rNowotny.value).isEmpty)
  }

  test("an evidence reference is a bare string on the wire") {
    val ref = EvidenceRef(EvidenceKind.Component, ComponentId.of(rNowotny).value)
    assert(Wire.write(ref) == "\"cc:rid:orcid:0000-0002-4451-915X\"")
    assert(Wire.read[EvidenceRef](Wire.write(ref)) == Right(ref))
    val kinds = Wire.read[List[EvidenceRef]]("[\"inst:ror:example\"]").map(_.map(_.kind))
    assert(kinds == Right(List(EvidenceKind.Institution)))
    assert(codes(Wire.read[EvidenceRef]("\"foo:bar\"")) == Set(ValidationCode.MalformedId))
    EvidenceKind.values.foreach(k => assert(Wire.read[EvidenceKind](Wire.write(k)) == Right(k)))
    assert(Wire.read[EvidenceKind]("\"Researcher\"").isLeft)
  }

  // D9: the string-backed ID readers used to skip JSON null (uPickle bimap) and decode it as a
  // null ID. They now run the parser on null and reject it; the written form is unchanged.
  test("JSON null never decodes as an evidence, graph or core ID; wire form unchanged") {
    assert(codes(Wire.read[EvidenceRef]("null")) == Set(ValidationCode.MalformedId))
    assert(codes(Wire.read[List[EvidenceRef]]("[null]")) == Set(ValidationCode.MalformedId))
    assert(Wire.read[ComponentId]("null").isLeft)
    assert(Wire.read[CommunityId]("null").isLeft)
    assert(Wire.read[PathId]("null").isLeft)
    assert(Wire.read[SummaryId]("null").isLeft)
    assert(Wire.read[RunId]("null").isLeft)
    assert(Wire.read[ResearcherId]("null").isLeft)
    assert(Wire.read[WorkId]("null").isLeft)
    assert(Wire.read[MentionRef]("null").isLeft)
    assert(Wire.read[CoauthorEdgeId]("null").isLeft)
    assert(Wire.read[ChunkId]("null").isLeft)
    assert(Wire.read[GraphEdgeId]("null").isLeft)
    assert(Wire.read[List[ResearcherId]]("[null]").isLeft)
    // An absent optional ID is still None, and valid IDs keep the bare-string wire form.
    assert(Wire.read[Option[ComponentId]]("null") == Right(None))
    val cc = ComponentId.of(rNowotny)
    assert(Wire.write(cc) == "\"cc:rid:orcid:0000-0002-4451-915X\"")
    assert(Wire.read[ComponentId](Wire.write(cc)) == Right(cc))
    assert(Wire.write(rNowotny) == "\"rid:orcid:0000-0002-4451-915X\"")
    assert(Wire.read[ResearcherId](Wire.write(rNowotny)) == Right(rNowotny))
  }
