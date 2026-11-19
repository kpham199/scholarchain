package scholarchain.core

import org.scalatest.funsuite.AnyFunSuite
import scholarchain.core.Ids.*
import scholarchain.core.Validation.*
import upickle.default.*

/** Stable ID contract. Every expected hex value below was produced by running the formula and then
  * frozen; the researcher hash was also cross-checked with `sha256sum` on the documented byte
  * layout. Changing any of them is a breaking contract change.
  */
class IdContractSpec extends AnyFunSuite:
  import Fixtures.*

  private def codes[A](r: Either[List[ValidationError], A]): Set[ValidationCode] =
    r.left.getOrElse(Nil).map(_.code).toSet

  test("hashing primitives match known vectors") {
    assert(
      Hashing.sha256Hex("abc") == "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
    )
    // sha256 of the bytes "1:a|2:bc|"
    assert(
      Hashing.digestParts(Seq("a", "bc")) ==
        "b44ce7dcd1e61162d9d4d634c69e4bc171bb04e12054bdd240ea1045a5d019fe"
    )
    assert(Hashing.digestParts(Seq("a", "bc")) != Hashing.digestParts(Seq("ab", "c")))
  }

  test("work IDs from real sample values (DBLP key, DOI URL, OpenAlex URL)") {
    assert(workDblp.value == "work:dblp:reference/vision/Elder14")
    assert(workDoi.value == "work:doi:10.1145/3423998")
    assert(workOa.value == "work:openalex:W3099376057")
  }

  test("DOI normalization is case and prefix insensitive") {
    val variants = List("10.1145/3423998", "doi:10.1145/3423998", "HTTPS://DOI.ORG/10.1145/3423998")
    variants.foreach(v => assert(WorkId.fromDoi(v) == Right(workDoi), v))
    assert(codes(WorkId.fromDoi("not-a-doi")) == Set(ValidationCode.MalformedId))
  }

  test("content fallback work ID is frozen") {
    assert(
      WorkId.fromContent("Example Title.", 2014, "Thomas Nowotny").value ==
        "work:sc:376a76c89aa66a55682e9439980b597b9f780ce879d41524eb9ccb8aa88ffc46"
    )
    assert(
      WorkId.fromContent("  EXAMPLE   title. ", 2014, "thomas nowotny") ==
        WorkId.fromContent("Example Title.", 2014, "Thomas Nowotny")
    )
  }

  test("ORCID checksum accepts real iDs including a trailing X and rejects bad ones") {
    assert(Orcid.isValid("0000-0002-1825-0097"))
    assert(Orcid.isValid("0000-0002-4451-915X"))
    assert(!Orcid.isValid("0000-0002-1825-0098"))
    assert(!Orcid.isValid("0000-0002-4451-9150"))
    assert(!Orcid.isValid("000000021825009"))
    assert(ResearcherId.fromOrcid("https://orcid.org/0000-0002-4451-915x") == Right(rNowotny))
    assert(codes(ResearcherId.fromOrcid("0000-0002-1825-0098")) == Set(ValidationCode.MalformedId))
  }

  test("researcher ID: ORCID based when valid, frozen identity hash otherwise") {
    assert(rNowotny.value == "rid:orcid:0000-0002-4451-915X")
    assert(
      rLocal.value == "rid:sc:4c0424b4c56518361dc4baffdfd54c99a07dd3983a8333462f8ba77dbffa360d"
    )
    assert(
      ResearcherId.resolve(
        Some("0000-0002-1825-0098"),
        SourceType.Dblp,
        dblpKey,
        "Manish Singh 0001"
      ) ==
        rLocal
    )
    assert(ResearcherId.resolve(Some(orcidDemo), SourceType.Dblp, dblpKey, "x") == rDemo)
    assert(ResearcherId.resolve(None, SourceType.Dblp, dblpKey, "Manish Singh 0001") == rLocal)
  }

  test("identity hash ignores case, spacing and Unicode normalization form, keeps homonym suffix") {
    val nfc = java.text.Normalizer.normalize("Jos\u00e9 Garc\u00eda", java.text.Normalizer.Form.NFC)
    val nfd = java.text.Normalizer.normalize(nfc, java.text.Normalizer.Form.NFD); assert(nfc != nfd)
    assert(
      ResearcherId.fromIdentity(SourceType.Dblp, "k", nfc) ==
        ResearcherId.fromIdentity(
          SourceType.Dblp,
          "k",
          "  " + nfd.toUpperCase(java.util.Locale.ROOT).replace(" ", "   ")
        )
    )
    assert(
      ResearcherId.fromIdentity(SourceType.Dblp, "k", "A B 0001") !=
        ResearcherId.fromIdentity(SourceType.Dblp, "k", "A B 0002")
    )
    assert(
      ResearcherId.fromIdentity(SourceType.Dblp, "k", "A B") !=
        ResearcherId.fromIdentity(SourceType.OpenAlex, "k", "A B")
    )
  }

  test("pair canonicalization: a < b over UTF-8 bytes; self pairs rejected") {
    assert(IdOrder.compare("rid:orcid:x", "rid:sc:x") < 0)
    assert(IdOrder.compare("a", "é") < 0) // 0x61 < 0xC3 unsigned
    assert(IdOrder.compare("é", "￿") < 0) // 0xC3 < 0xEF unsigned
    assert(Ids.canonicalPair(rLocal, rNowotny) == Right((rNowotny, rLocal)))
    assert(Ids.canonicalPair(rNowotny, rLocal) == Right((rNowotny, rLocal)))
    assert(codes(Ids.canonicalPair(rNowotny, rNowotny)) == Set(ValidationCode.SelfPair))
    assert(pa == rNowotny && pb == rLocal)
  }

  test("non-canonical and self pairs are rejected by records and by the wire") {
    assert(codes(pair.copy(a = pb, b = pa).validated) == Set(ValidationCode.NonCanonicalPair))
    assert(codes(pair.copy(b = pa).validated) == Set(ValidationCode.SelfPair))
    assert(codes(edge.copy(a = pb, b = pa).validated).contains(ValidationCode.NonCanonicalPair))
    assert(
      codes(team.copy(researcherIds = List(pb, pa)).validated) == Set(
        ValidationCode.NonCanonicalPair
      )
    )
    assert(codes(team.copy(researcherIds = List(pa, pa)).validated) == Set(ValidationCode.SelfPair))
    val swapped = ujson.read(scala.io.Source.fromResource("frozen/pair.json").mkString)
    val (a, b)  = (swapped("a"), swapped("b"))
    swapped("a") = b
    swapped("b") = a
    assert(
      codes(Wire.read[CoauthorPairCandidate](ujson.write(swapped))) == Set(
        ValidationCode.NonCanonicalPair
      )
    )
    assert(codes(CoauthorEdgeId.of(pb, pa, window, "v1")) == Set(ValidationCode.NonCanonicalPair))
    assert(codes(CoauthorEdgeId.of(pa, pa, window, "v1")) == Set(ValidationCode.SelfPair))
  }

  test("time windows: start after end is rejected everywhere") {
    assert(TimeWindow(2020, 2020).validated.isRight)
    assert(codes(TimeWindow(2021, 2020).validated) == Set(ValidationCode.InvalidTimeWindow))
    assert(
      codes(edge.copy(window = TimeWindow(2021, 2020)).validated)
        .contains(ValidationCode.InvalidTimeWindow)
    )
    assert(
      codes(CoauthorEdgeId.of(pa, pb, TimeWindow(2021, 2020), "v1"))
        .contains(ValidationCode.InvalidTimeWindow)
    )
    val bad = scala.io.Source
      .fromResource("frozen/edge.json")
      .mkString
      .replace("\"startYear\":2015,\"endYear\":2020", "\"startYear\":2021,\"endYear\":2020")
    assert(codes(Wire.read[CoauthorEdge](bad)).contains(ValidationCode.InvalidTimeWindow))
  }

  test("coauthor edge ID is frozen and depends on pair, window and policy") {
    assert(
      edgeId.value == "cae:7ae3b52015ccf09472d35ab6d8119cf2f2a06fa0d5506f6c38eb9b7a853b4b3c"
    )
    assert(ok(CoauthorEdgeId.of(pa, pb, TimeWindow(2015, 2021), "v1")) != edgeId)
    assert(ok(CoauthorEdgeId.of(pa, pb, window, "v2")) != edgeId)
    assert(codes(edge.copy(policyVersion = "v2").validated) == Set(ValidationCode.IdMismatch))
  }

  test("chunk ID is frozen and sensitive to every input") {
    assert(chunkId.value == "chk:47572ef8b6cee9fc316847fa42e03385ff4ced958cb9a4812cd7fd102a52bf40")
    val e = rNowotny.value
    val t = "Thomas Nowotny is a researcher."
    assert(ChunkId.of(e, "dblp-2026-11-19", "profile", None, t) == chunkId)
    assert(ChunkId.of(e, "dblp-2026-11-19", "profile", Some(0), t) != chunkId)
    assert(ChunkId.of(e, "dblp-2026-11-20", "profile", None, t) != chunkId)
    assert(ChunkId.of(e, "dblp-2026-11-19", "abstract", None, t) != chunkId)
    assert(ChunkId.of(e, "dblp-2026-11-19", "profile", None, t + " ") != chunkId)
    assert(ChunkId.of(rDemo.value, "dblp-2026-11-19", "profile", None, t) != chunkId)
  }

  test("graph edge ID is frozen, ignores evidence order, and enforces canonical endpoints") {
    assert(
      graphEdgeId.value == "gre:20dbf01fe410e93d0b8be4c85648287618c1e2a89bf2c3a73aafeac4838f4101"
    )
    assert(
      ok(
        GraphEdgeId.of("COAUTHOR", pa.value, pb.value, false, "v1", Seq("ev-1", "ev-2", "ev-1"))
      ) == graphEdgeId
    )
    assert(
      ok(GraphEdgeId.of("COAUTHOR", pa.value, pb.value, false, "v1", Seq("ev-1"))) != graphEdgeId
    )
    assert(
      ok(
        GraphEdgeId.of("COAUTHOR", pa.value, pb.value, true, "v1", Seq("ev-1", "ev-2"))
      ) != graphEdgeId
    )
    assert(
      codes(GraphEdgeId.of("COAUTHOR", pb.value, pa.value, false, "v1", Nil)) == Set(
        ValidationCode.NonCanonicalPair
      )
    )
    assert(GraphEdgeId.of("CITES", pb.value, pa.value, true, "v1", Nil).isRight)
    assert(
      codes(GraphEdgeId.of("CITES", pa.value, pa.value, true, "v1", Nil)) == Set(
        ValidationCode.SelfPair
      )
    )
    assert(
      codes(gedge.copy(evidenceIds = List("ev-9")).validated) == Set(ValidationCode.IdMismatch)
    )
  }

  test("run ID is frozen, tamper evident, and unique per nonce without any clock") {
    assert(
      manifest.runId.value == "run:484b7ef3c95110d423a1f63ed9eeb66b9d76a3caded7cae6d7cf215d3def4229"
    )
    val again =
      ok(RunManifest.create("123e4567-e89b-42d3-a456-426614174000", "coauthor-graph-build", prov))
    assert(again == manifest)
    val other =
      ok(RunManifest.create("123e4567-e89b-42d3-a456-426614174001", "coauthor-graph-build", prov))
    assert(other.runId != manifest.runId)
    assert(codes(manifest.copy(jobName = "other").validated) == Set(ValidationCode.IdMismatch))
    assert(codes(RunManifest.create("not-a-uuid", "j", prov)).contains(ValidationCode.MalformedId))
    val n1 = RunManifest.freshNonce()
    assert(n1 != RunManifest.freshNonce())
    assert(ok(RunManifest.create(n1, "j", prov)).runId.value.startsWith("run:"))
  }

  test("IDs do not depend on the JVM default locale (hostile tr-TR)") {
    // Covers the default locale only. The default charset (file.encoding) is fixed at JVM start
    // and cannot be changed at runtime; the ID code uses explicit UTF-8 and Locale.ROOT, which
    // this test cannot prove for other charsets. Locale.setDefault is JVM global; this is safe
    // here because build.sbt forks test JVMs and does not enable testForkedParallel, so suites
    // run one after another inside the forked JVM. The finally block restores the locale.
    val turkish = java.util.Locale.forLanguageTag("tr-TR")
    assert("I".toLowerCase(turkish) != "I".toLowerCase(java.util.Locale.ROOT)) // hostile for real
    def snapshot(): List[String] =
      List(
        WorkId.fromContent("Example Title.", 2014, "Thomas Nowotny").value,
        WorkId.fromContent("IDENTITY Index.", 2014, "ISAAC IRVING").value,
        ResearcherId.fromIdentity(SourceType.Dblp, dblpKey, "Manish Singh 0001").value,
        ResearcherId.fromIdentity(SourceType.Dblp, "K1", "ISAAC IRVING").value,
        ResearcherId.fromOrcid("https://orcid.org/0000-0002-4451-915x").map(_.value).toOption.get,
        WorkId.fromDoi("HTTPS://DOI.ORG/10.1145/3423998").map(_.value).toOption.get,
        ok(CoauthorEdgeId.of(pa, pb, window, "v1")).value,
        ChunkId
          .of(rNowotny.value, "dblp-2026-11-19", "profile", None, "Thomas Nowotny is a researcher.")
          .value,
        ok(GraphEdgeId.of("COAUTHOR", pa.value, pb.value, false, "v1", Seq("ev-2", "ev-1"))).value,
        ok(
          RunManifest.create("123e4567-e89b-42d3-a456-426614174000", "coauthor-graph-build", prov)
        ).runId.value
      )
    val saved = java.util.Locale.getDefault
    val base  =
      try
        java.util.Locale.setDefault(java.util.Locale.ROOT)
        snapshot()
      finally java.util.Locale.setDefault(saved)
    val hostile =
      try
        java.util.Locale.setDefault(turkish)
        snapshot()
      finally java.util.Locale.setDefault(saved)
    assert(java.util.Locale.getDefault == saved)
    assert(hostile == base)
    // frozen values, re-asserted under the hostile locale
    assert(hostile(0) == "work:sc:376a76c89aa66a55682e9439980b597b9f780ce879d41524eb9ccb8aa88ffc46")
    assert(
      hostile(2) == "rid:sc:4c0424b4c56518361dc4baffdfd54c99a07dd3983a8333462f8ba77dbffa360d"
    )
    assert(hostile(4) == rNowotny.value)
    assert(hostile(5) == "work:doi:10.1145/3423998")
    assert(
      hostile(6) == "cae:7ae3b52015ccf09472d35ab6d8119cf2f2a06fa0d5506f6c38eb9b7a853b4b3c"
    )
    assert(
      hostile(7) == "chk:47572ef8b6cee9fc316847fa42e03385ff4ced958cb9a4812cd7fd102a52bf40"
    )
    assert(
      hostile(8) == "gre:20dbf01fe410e93d0b8be4c85648287618c1e2a89bf2c3a73aafeac4838f4101"
    )
    assert(
      hostile(9) == "run:484b7ef3c95110d423a1f63ed9eeb66b9d76a3caded7cae6d7cf215d3def4229"
    )
  }

  test("ID parsers reject malformed strings") {
    List(
      "",
      "work:",
      "work:dblp:",
      "work:sc:abc",
      "work:doi:not-doi",
      "work:openalex:x1",
      "w:dblp:k"
    ).foreach { s =>
      assert(WorkId.parse(s).isLeft, s)
    }
    List("rid:", "rid:sc:xyz", "rid:orcid:0000-0002-1825-0098").foreach(s =>
      assert(ResearcherId.parse(s).isLeft, s)
    )
    assert(CoauthorEdgeId.parse("cae:" + "A" * 64).isLeft)
    assert(ChunkId.parse("chk:123").isLeft)
    assert(GraphEdgeId.parse("xxx:" + "0" * 64).isLeft)
    assert(RunId.parse("run:" + "0" * 63).isLeft)
    assert(Wire.read[WorkId]("\"work:bogus:1\"").isLeft)
    assert(read[WorkId]("\"work:dblp:abc\"") == ok(WorkId.fromDblpKey("abc")))
  }
