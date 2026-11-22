package scholarchain.adversarial

import org.scalatest.funsuite.AnyFunSuite
import scholarchain.core.*
import scholarchain.core.GraphIds.*
import scholarchain.core.Ids.*

// Threat: an evidence ID that a runtime claim cites but that names a different entity than the
// reader thinks (wrong kind, invisible characters, a swapped prefix), or a graph ID that two
// different paths or windows share. Each test quotes the contract text from
// modules/core/src/main/scala/GraphIds.scala. Tests named "PENDING domain-engineer" are ignored
// on purpose: they state the behavior the contract asks for (or should ask for) where the
// current code differs; see the FINDING comment above each. All IDs are built in the test from
// the ORCID iDs and DBLP key used by the core fixtures, plus a SYNTHETIC hex body.
class AdversarialGraphIdSpec extends AnyFunSuite:

  private def ok[A](e: Either[List[ValidationError], A]): A =
    e.fold(es => throw new AssertionError(es.toString), identity)

  private def codes[A](r: Either[List[ValidationError], A]): Set[ValidationCode] =
    r.left.getOrElse(Nil).map(_.code).toSet

  private val malformed = Set(ValidationCode.MalformedId)

  private val rA = ok(ResearcherId.fromOrcid("0000-0002-4451-915X"))

  private val rB = ok(ResearcherId.fromOrcid("0000-0002-1825-0097"))

  private val rC =
    ResearcherId.fromIdentity(SourceType.Dblp, "reference/vision/Elder14", "Manish Singh 0001")

  private val hex = "0123456789abcdef" * 4

  private val w = TimeWindow(2020, 2021)

  // ---------------------------------------------------------------- evidence ID parser
  // Contract (EvidenceId.parse): the prefix selects the kind and that kind's parser validates
  // the rest, so a bare prefix (with or without its colon) is never a valid evidence ID.
  test("evidence IDs that are a bare prefix, with or without the colon, are rejected") {
    EvidenceKind.values.foreach { k =>
      assert(EvidenceId.parse(k.prefix + ":").isLeft, k.prefix + ":")
      assert(EvidenceId.parse(k.prefix).isLeft, k.prefix)
    }
    List("cc:", "com:", "pth:", "sum:", "venue:", "inst:", "topic:").foreach { s =>
      assert(codes(EvidenceId.parse(s)) == malformed, s)
    }
  }

  // Contract (EvidenceId.parse): prefixes are frozen and exact; an unknown prefix is rejected
  // with MalformedId. Run IDs are not an evidence kind.
  test("unknown, upper-case or padded prefixes are rejected as MalformedId") {
    val rid = rA.value
    val bad = List(
      "RID:" + rid.drop(4),
      "Rid:" + rid.drop(4),
      "CC:" + rid,
      "Cc:" + rid,
      "VENUE:dblp:x",
      "Topic:graphs",
      "SUM:researcher:2020-2021:" + rid,
      " " + rid,
      ":" + rid,
      "run:" + hex,
      "ridx:" + rid.drop(4),
      "evidence:" + rid
    )
    bad.foreach(s => assert(codes(EvidenceId.parse(s)) == malformed, s))
  }

  // Contract (Validation.token and every typed parser): no whitespace or control characters.
  test("embedded whitespace, newlines or control characters are rejected for every kind") {
    val ids = List(
      rA.value,
      "cc:" + rA.value,
      "com:" + rA.value,
      "pth:" + hex,
      "cae:" + hex,
      "gre:" + hex,
      "chk:" + hex,
      "work:dblp:reference/vision/Elder14",
      "mref:work:dblp:reference/vision/Elder14#0",
      "sum:researcher:2020-2021:" + rA.value,
      "venue:dblp:reference-vision",
      "inst:ror:example",
      "topic:graph-theory"
    )
    ids.foreach(id => assert(EvidenceId.parse(id).isRight, id))
    val suffixes = List("\n", " ", "\t", "\r\n", "\u0000", "\u001b")
    ids.foreach { id =>
      suffixes.foreach(x => assert(codes(EvidenceId.parse(id + x)) == malformed, id + x))
      val inner = id.patch(5, " ", 0)
      assert(codes(EvidenceId.parse(inner)) == malformed, inner)
    }
  }

  // Contract (Validation.token): at most 512 characters; the parser must stay total on huge
  // input.
  test("over-long evidence IDs are rejected and the 512-character boundary holds") {
    val atLimit = "venue:" + "a" * 506
    assert(EvidenceId.parse(atLimit).map(_.kind) == Right(EvidenceKind.Venue))
    assert(codes(EvidenceId.parse(atLimit + "a")) == malformed)
    assert(codes(EvidenceId.parse("topic:" + "x" * 1000000)) == malformed)
    assert(codes(EvidenceId.parse("x" * 1000000)) == malformed)
    assert(codes(EvidenceId.parse("pth:" + hex * 1000)) == malformed)
    assert(codes(EvidenceId.parse("sum:researcher:2020-2021:" + "r" * 100000)) == malformed)
  }

  // Contract (EvidenceKind): the prefix alone selects the kind, so a body that is valid for one
  // kind must not become valid under another kind's prefix.
  test("a body valid for one kind is rejected under another kind's prefix") {
    val rid = rA.value
    val cc  = ComponentId.of(rA).value
    val bad = List(
      "chk:" + rid.drop(4),
      "cae:" + rid.drop(4),
      "com:" + cc,
      "cc:" + CommunityId.of(rA).value,
      "cc:work:sc:" + hex,
      "pth:" + rid,
      "gre:pth:" + hex,
      "rid:sc:pth:" + hex,
      "mref:" + rid + "#0",
      "sum:researcher:2020-2021:" + cc,
      "sum:community:2020-2021:" + cc,
      "sum:path:2020-2021:cae:" + hex,
      "sum:path:2020-2021:" + rid
    )
    bad.foreach(s => assert(EvidenceId.parse(s).isLeft, s))
  }

  // Contract (EvidenceKind): kinds are selected by prefix; one hashed body under different
  // prefixes names different entities and must never compare equal.
  test("one hashed body under different prefixes yields different kinds and refs") {
    val kinds = List("cae", "gre", "chk", "pth").map(p => EvidenceId.kindOf(p + ":" + hex))
    assert(kinds.distinct.size == 4, kinds.toString)
    assert(kinds.head == Right(EvidenceKind.CoauthorEdge))
    assert(kinds.last == Right(EvidenceKind.Path))
    assert(EvidenceId.kindOf("cc:" + rA.value) == Right(EvidenceKind.Component))
    assert(EvidenceId.kindOf("com:" + rA.value) == Right(EvidenceKind.Community))
    assert(EvidenceId.parse("cc:" + rA.value) != EvidenceId.parse("com:" + rA.value))
  }

  // FINDING: Validation.token relies on Character.isWhitespace and isISOControl, which miss
  // no-break and figure spaces, zero-width and bidi-override characters and the BOM. Venue,
  // institution and topic evidence IDs are only token-checked, so visually identical but
  // distinct IDs are accepted (the token doc says "no whitespace or control chars"; ambiguous).
  ignore("PENDING domain-engineer: invisible Unicode characters in evidence IDs are rejected") {
    val bad = List(
      "topic:graph\u00a0theory",
      "topic:graph\u2007theory",
      "topic:graph\u200btheory",
      "venue:dblp:abc\u202etxt",
      "inst:ror:\ufeffexample"
    )
    bad.foreach(s => assert(EvidenceId.parse(s).isLeft, s))
  }

  // FINDING D9 (fixed by domain-engineer): the typed-ID and EvidenceRef readers were uPickle
  // bimaps over String, which pass JSON null through without calling parse, so null decoded as
  // an ID instead of an error.
  test("JSON null never decodes as an evidence or graph ID") {
    assert(Wire.read[EvidenceRef]("null").isLeft)
    assert(Wire.read[List[EvidenceRef]]("[null]").isLeft)
    assert(Wire.read[ComponentId]("null").isLeft)
    assert(Wire.read[PathId]("null").isLeft)
    assert(Wire.read[SummaryId]("null").isLeft)
  }

  // ---------------------------------------------------------------- PathId
  // Contract (PathId): n >= 2 nodes, no repeated node.
  test("PathId: empty, single, adjacent-duplicate and repeated-node paths are rejected") {
    assert(codes(PathId.of(Nil)) == Set(ValidationCode.InvalidValue))
    assert(codes(PathId.of(Seq(rA))) == Set(ValidationCode.InvalidValue))
    assert(codes(PathId.of(Seq(rA, rA))) == Set(ValidationCode.InvalidValue))
    assert(codes(PathId.of(Seq(rA, rB, rB))) == Set(ValidationCode.InvalidValue))
    assert(codes(PathId.of(Seq(rA, rB, rC, rA))) == Set(ValidationCode.InvalidValue))
  }

  // Contract (PathId): traversal order is not canonicalized; the reverse path has a different ID.
  test("PathId: every ordering of three nodes has its own ID and reversal always differs") {
    val ids = Seq(rA, rB, rC).permutations.map(p => ok(PathId.of(p)).value).toList
    assert(ids.size == 6)
    assert(ids.distinct.size == 6, ids.toString)
    val fwd = ok(PathId.of(Seq(rA, rB, rC)))
    assert(fwd != ok(PathId.of(Seq(rC, rB, rA))))
    assert(PathId.parse(fwd.value) == Right(fwd))
    assert(ok(PathId.of(Seq(rA, rB))) != ok(PathId.of(Seq(rA, rB, rC))))
  }

  // ---------------------------------------------------------------- SummaryId
  // Contract (WindowLabel, SummaryId): the window part is `<startYear>-<endYear>`, four ASCII
  // digits each, years 1000..9999, start <= end.
  test("SummaryId with a malformed or inverted window label is rejected") {
    val rid = rA.value
    assert(ok(SummaryId.of(SummaryKind.Researcher, w, rid)).value.contains(":2020-2021:"))
    val labels = List(
      "2021-2020",
      "20-21",
      "2020-21",
      "21-2020",
      "2020/2021",
      "2020_2021",
      "2020--2021",
      "2020-2021-2022",
      "",
      " 2020-2021",
      "2020-2021 ",
      "\uff12\uff10\uff12\uff10-2021",
      "0999-2020",
      "2020-10000",
      "+2020-2021"
    )
    labels.foreach { l =>
      val id = "sum:researcher:" + l + ":" + rid
      assert(SummaryId.parse(id).isLeft, id)
      assert(EvidenceId.parse(id).isLeft, id)
    }
    val inverted = SummaryId.parse("sum:researcher:2021-2020:" + rid)
    assert(codes(inverted).contains(ValidationCode.InvalidTimeWindow))
    assert(SummaryId.of(SummaryKind.Researcher, TimeWindow(2021, 2020), rid).isLeft)
    assert(SummaryId.of(SummaryKind.Researcher, TimeWindow(999, 2020), rid).isLeft)
    assert(SummaryId.of(SummaryKind.Researcher, TimeWindow(2020, 10000), rid).isLeft)
  }
