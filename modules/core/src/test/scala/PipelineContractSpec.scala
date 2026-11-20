package scholarchain.core

import org.scalatest.funsuite.AnyFunSuite
import scholarchain.core.Ids.*
import scholarchain.core.Validation.*
import upickle.default.*

/** Phase 4 contracts: new IDs, enums, external ID normalization, record validation, partitioning.
  * No sample contains arXiv or Semantic Scholar IDs: the vectors for those schemes are hand-written
  * fixtures (the syntax is real, the identifiers are not taken from a dataset). ISSN vectors use
  * `0001-0782` (Fixtures) and values whose check digit was computed by hand.
  */
class PipelineContractSpec extends AnyFunSuite:
  import Fixtures.*
  import Fixtures4.*

  private def codes[A](r: Either[List[ValidationError], A]): Set[ValidationCode] =
    r.left.getOrElse(Nil).map(_.code).toSet

  private def norm(s: IdScheme, raw: String) = ExternalIds.normalize(s, raw)

  // ---------------------------------------------------------------- enums
  test("Phase 4 enum wire names are frozen and round-trip") {
    assert(
      RejectReason.values.map(_.wire).toList == List(
        "malformed_input",
        "unsupported_record_type",
        "missing_required_field",
        "invalid_value",
        "schema_failure",
        "missing_key",
        "duplicate_conflict",
        "record_too_large"
      )
    )
    assert(
      IdScheme.values.map(_.wire).toList == List(
        "doi",
        "arxiv",
        "orcid",
        "openalex_work",
        "openalex_author",
        "openalex_institution",
        "semantic_scholar",
        "dblp_key",
        "ror",
        "issn",
        "mag"
      )
    )
    assert(
      EntityKind.values.map(_.wire).toList == List("work", "mention", "institution", "venue")
    )
    assert(
      OrcidRelation.values.map(_.wire).toList ==
        List("both_equal", "both_differ", "one_missing", "both_missing")
    )
    assert(LinkType.values.map(_.wire).toList == List("work_topic", "mention_institution"))
    RejectReason.values.foreach(v => assert(read[RejectReason](write(v)) == v))
    IdScheme.values.foreach(v => assert(read[IdScheme](write(v)) == v))
    EntityKind.values.foreach(v => assert(read[EntityKind](write(v)) == v))
    OrcidRelation.values.foreach(v => assert(read[OrcidRelation](write(v)) == v))
    LinkType.values.foreach(v => assert(read[LinkType](write(v)) == v))
    assert(Wire.read[LinkType]("\"work_cites\"").isLeft)
    assert(Wire.read[RejectReason]("\"MalformedInput\"").isLeft)
  }

  // ---------------------------------------------------------------- MentionRef
  test("MentionRef formula, parse, accessors, ordering") {
    assert(sigir0.value == "mref:work:dblp:conf/sigir/LuoYWS20#0")
    assert(sigir0.workId.value == workSigir.value)
    assert(MentionRef.of(workSigir, 12).map(_.position) == Right(12))
    assert(MentionRef.parse(sigir0.value) == Right(sigir0))
    val ord = summon[Ordering[MentionRef]]
    // byte order, not numeric order: "#10" < "#2"
    val m10 = ok(MentionRef.of(workSigir, 10))
    val m2  = ok(MentionRef.of(workSigir, 2))
    assert(ord.compare(m10, m2) < 0)
    assert(ord.compare(sigir0, sigir1) < 0)
  }

  test("MentionRef rejects malformed input") {
    assert(codes(MentionRef.of(workSigir, -1)) == Set(ValidationCode.InvalidValue))
    List(
      null,
      "",
      "mref:",
      "work:dblp:x#0",
      "mref:work:dblp:conf/sigir/LuoYWS20",
      "mref:work:dblp:conf/sigir/LuoYWS20#",
      "mref:work:dblp:conf/sigir/LuoYWS20#-1",
      "mref:work:dblp:conf/sigir/LuoYWS20#01",
      "mref:work:dblp:conf/sigir/LuoYWS20#1.5",
      "mref:work:dblp:conf/sigir/LuoYWS20#9999999999",
      "mref:#0",
      "mref:work:bogus:x#0",
      "mref:work:dblp:a b#0"
    ).foreach(s => assert(MentionRef.parse(s).isLeft, String.valueOf(s)))
    val long = ok(WorkId.fromDblpKey("k/" + "x" * 500))
    assert(MentionRef.of(long, 0).isLeft)
    assert(Wire.read[MentionRef]("\"mref:bad\"").isLeft)
  }

  // ---------------------------------------------------------------- RunId path segment
  test("RunId path segment is run-<hex> and parses back") {
    val id  = manifest.runId
    val seg = id.pathSegment
    assert(seg == "run-" + id.value.drop(4))
    assert(!seg.contains(':'))
    assert(seg.matches("run-[0-9a-f]{64}"))
    assert(RunId.parsePathSegment(seg) == Right(id))
    assert(RunId.parsePathSegment(id.value).isLeft)
    assert(RunId.parsePathSegment("run-abc").isLeft)
    assert(RunId.parsePathSegment(null).isLeft)
  }

  // ---------------------------------------------------------------- partition
  test("Hashing.partition vectors (SHA-256 prefixes: e3b0c442, ca978112, ba7816bf, 1a7ec0d5)") {
    // first 4 bytes as signed big-endian int: e3b0c442 = -474954686, ca978112 = -896040686,
    // ba7816bf = -1166534977, 1a7ec0d5 = +444514517; floorMod keeps results non-negative
    assert(Hashing.partition("", 4) == 2)
    assert(Hashing.partition("", 7) == 4)
    assert(Hashing.partition("a", 4) == 2)
    assert(Hashing.partition("a", 7) == 5)
    assert(Hashing.partition("abc", 4) == 3)
    assert(Hashing.partition("abc", 7) == 1)
    assert(Hashing.partition("abc", 100) == 23)
    assert(Hashing.partition("rid:orcid:0000-0002-4451-915X", 4) == 1)
    assert(Hashing.partition("rid:orcid:0000-0002-4451-915X", 7) == 6)
    assert(Hashing.partition("work:dblp:conf/sigir/LuoYWS20", 4) == 3)
    assert(Hashing.partition("anything", 1) == 0)
  }

  test("Hashing.partition rejects n <= 0 and stays in range") {
    assertThrows[IllegalArgumentException](Hashing.partition("a", 0))
    assertThrows[IllegalArgumentException](Hashing.partition("a", -3))
    (0 until 200).foreach { i =>
      val p = Hashing.partition(s"key-$i", 13)
      assert(p >= 0 && p < 13)
    }
  }

  // ---------------------------------------------------------------- ExternalIds
  test("doi and orcid normalization reuse the existing rules") {
    assert(norm(IdScheme.Doi, "https://doi.org/10.1145/3423998") == Some("10.1145/3423998"))
    assert(norm(IdScheme.Doi, "DOI:10.1145/3397271.3401091") == Some("10.1145/3397271.3401091"))
    assert(norm(IdScheme.Doi, "11.1145/x").isEmpty)
    assert(norm(IdScheme.Doi, "10.1145/a b").isEmpty)
    assert(norm(IdScheme.Orcid, "https://orcid.org/0000-0002-4451-915x") == Some(orcidNowotny))
    assert(norm(IdScheme.Orcid, "0000-0002-4451-9150").isEmpty)
    assert(norm(IdScheme.Orcid, "0000000244519150").isEmpty)
  }

  test("OpenAlex ids accept URL forms and normalize to W/A/I + digits") {
    assert(norm(IdScheme.OpenAlexWork, "https://openalex.org/W3099376057") == Some("W3099376057"))
    assert(norm(IdScheme.OpenAlexWork, "w3099376057") == Some("W3099376057"))
    assert(
      norm(IdScheme.OpenAlexWork, "https://openalex.org/works/W3099376057") == Some("W3099376057")
    )
    assert(
      norm(IdScheme.OpenAlexInstitution, "https://openalex.org/I102322142") == Some("I102322142")
    )
    assert(norm(IdScheme.OpenAlexAuthor, "A5023888391") == Some("A5023888391"))
    // wrong letter for the scheme, non digits, empty number
    assert(norm(IdScheme.OpenAlexWork, "A5023888391").isEmpty)
    assert(norm(IdScheme.OpenAlexAuthor, "W3099376057").isEmpty)
    assert(norm(IdScheme.OpenAlexInstitution, "I").isEmpty)
    assert(norm(IdScheme.OpenAlexWork, "W12x").isEmpty)
    assert(norm(IdScheme.OpenAlexWork, "https://example.org/W1").isEmpty)
  }

  test("arXiv ids: prefixes accepted, version suffix STRIPPED, old and new style (fixtures)") {
    assert(norm(IdScheme.Arxiv, "2101.00001") == Some("2101.00001"))
    assert(norm(IdScheme.Arxiv, "arXiv:2101.00001v3") == Some("2101.00001"))
    assert(norm(IdScheme.Arxiv, "https://arxiv.org/abs/2101.00001v12") == Some("2101.00001"))
    assert(norm(IdScheme.Arxiv, "1412.6980") == Some("1412.6980"))
    assert(norm(IdScheme.Arxiv, "hep-th/9901001") == Some("hep-th/9901001"))
    assert(norm(IdScheme.Arxiv, "arXiv:hep-th/9901001v2") == Some("hep-th/9901001"))
    assert(norm(IdScheme.Arxiv, "math.GT/0309136") == Some("math/0309136"))
    // rejects: month 13, 5 digits before 1501, 4 digits from 1501, short, junk, bad old style
    assert(norm(IdScheme.Arxiv, "2113.00001").isEmpty)
    assert(norm(IdScheme.Arxiv, "1412.12345").isEmpty)
    assert(norm(IdScheme.Arxiv, "1501.1234").isEmpty)
    assert(norm(IdScheme.Arxiv, "2101.001").isEmpty)
    assert(norm(IdScheme.Arxiv, "2101.00001.5").isEmpty)
    assert(norm(IdScheme.Arxiv, "hep-th/990100").isEmpty)
    assert(norm(IdScheme.Arxiv, "hep-th/9913001").isEmpty)
    assert(norm(IdScheme.Arxiv, "not an id").isEmpty)
  }

  test("Semantic Scholar ids: 40 hex paperId or numeric CorpusId (fixtures)") {
    val pid = "649def34f8be52c8b66281af98ae884c09aef38b"
    assert(norm(IdScheme.SemanticScholar, pid) == Some(pid))
    assert(norm(IdScheme.SemanticScholar, pid.toUpperCase) == Some(pid))
    assert(
      norm(IdScheme.SemanticScholar, s"https://www.semanticscholar.org/paper/Some-Title/$pid") ==
        Some(pid)
    )
    assert(norm(IdScheme.SemanticScholar, "CorpusId:37220927") == Some("37220927"))
    assert(norm(IdScheme.SemanticScholar, "corpusid:37220927") == Some("37220927"))
    assert(norm(IdScheme.SemanticScholar, "37220927") == Some("37220927"))
    assert(
      norm(IdScheme.SemanticScholar, "https://api.semanticscholar.org/CorpusID:37220927") ==
        Some("37220927")
    )
    assert(norm(IdScheme.SemanticScholar, pid.dropRight(1)).isEmpty)
    assert(norm(IdScheme.SemanticScholar, "g" + pid.drop(1)).isEmpty)
    assert(norm(IdScheme.SemanticScholar, "0123").isEmpty)
    assert(norm(IdScheme.SemanticScholar, "CorpusId:abc").isEmpty)
    assert(norm(IdScheme.SemanticScholar, "1234567890123").isEmpty)
  }

  test("ISSN needs NNNN-NNNN with a valid mod 11 check digit, X allowed") {
    assert(norm(IdScheme.Issn, "0001-0782") == Some("0001-0782")) // Fixtures venue ISSN
    assert(norm(IdScheme.Issn, "0028-0836") == Some("0028-0836")) // 82 mod 11 = 5, check 6
    assert(norm(IdScheme.Issn, "0000-006X") == Some("0000-006X")) // 12 mod 11 = 1, check 10 = X
    assert(norm(IdScheme.Issn, "0000-006x") == Some("0000-006X"))
    assert(norm(IdScheme.Issn, "00010782") == Some("0001-0782"))
    assert(norm(IdScheme.Issn, "ISSN 0001-0782") == Some("0001-0782"))
    assert(norm(IdScheme.Issn, "urn:issn:0001-0782") == Some("0001-0782"))
    assert(norm(IdScheme.Issn, "0001-0783").isEmpty)
    assert(norm(IdScheme.Issn, "0000-0060").isEmpty) // should be X
    assert(norm(IdScheme.Issn, "0001-078").isEmpty)
    assert(norm(IdScheme.Issn, "0001_0782").isEmpty)
    assert(norm(IdScheme.Issn, "abcd-efgh").isEmpty)
  }

  test("ROR ids: bare id or URL, lower-case Crockford base32") {
    assert(norm(IdScheme.Ror, "05gq02987") == Some("05gq02987"))
    assert(norm(IdScheme.Ror, "https://ror.org/05gq02987") == Some("05gq02987"))
    assert(norm(IdScheme.Ror, "https://ror.org/00240q980") == Some("00240q980"))
    assert(norm(IdScheme.Ror, "https://ROR.org/05GQ02987") == Some("05gq02987"))
    assert(norm(IdScheme.Ror, "15gq02987").isEmpty) // must start with 0
    assert(norm(IdScheme.Ror, "05gq0298").isEmpty)
    assert(norm(IdScheme.Ror, "05gq029877").isEmpty)
    assert(norm(IdScheme.Ror, "05gu02987").isEmpty) // u is not in the alphabet
    assert(norm(IdScheme.Ror, "05gq029ab").isEmpty) // checksum part is digits
  }

  test("dblp keys are kept as is; MAG ids are positive numbers") {
    assert(norm(IdScheme.DblpKey, " conf/sigir/LuoYWS20 ") == Some("conf/sigir/LuoYWS20"))
    assert(
      norm(IdScheme.DblpKey, "https://dblp.org/rec/conf/sigir/LuoYWS20") == Some(
        "conf/sigir/LuoYWS20"
      )
    )
    assert(norm(IdScheme.DblpKey, "reference/vision/Elder14") == Some("reference/vision/Elder14"))
    assert(norm(IdScheme.DblpKey, "a b").isEmpty)
    assert(norm(IdScheme.DblpKey, "").isEmpty)
    assert(norm(IdScheme.DblpKey, "x" * 513).isEmpty)
    assert(norm(IdScheme.Mag, "2741809807") == Some("2741809807"))
    assert(norm(IdScheme.Mag, "MAG:2741809807") == Some("2741809807"))
    assert(norm(IdScheme.Mag, "0123").isEmpty)
    assert(norm(IdScheme.Mag, "12a").isEmpty)
    assert(norm(IdScheme.Mag, "-5").isEmpty)
    assert(norm(IdScheme.Mag, "1" * 19).isEmpty)
  }

  test("normalize is null-safe, blank-safe and idempotent") {
    IdScheme.values.foreach { s =>
      assert(norm(s, null).isEmpty)
      assert(norm(s, "  ").isEmpty)
    }
    val samples = List(
      IdScheme.Doi             -> "https://doi.org/10.1145/3423998",
      IdScheme.Arxiv           -> "arXiv:2101.00001v3",
      IdScheme.Orcid           -> "https://orcid.org/0000-0002-4451-915X",
      IdScheme.OpenAlexWork    -> "https://openalex.org/W3099376057",
      IdScheme.SemanticScholar -> "CorpusId:37220927",
      IdScheme.DblpKey         -> "conf/sigir/LuoYWS20",
      IdScheme.Ror             -> "https://ror.org/05gq02987",
      IdScheme.Issn            -> "00010782",
      IdScheme.Mag             -> "MAG:2741809807"
    )
    samples.foreach { (s, raw) =>
      val once = norm(s, raw).getOrElse(fail(s"$s $raw"))
      assert(norm(s, once) == Some(once))
    }
  }

  // ---------------------------------------------------------------- VenueIds
  test("VenueIds formulas reproduce the frozen venue example") {
    assert(VenueIds.fromDblpKey("reference/vision/Elder14") == Right(venue.venueId))
    assert(VenueIds.fromDblpKey("reference/vision/Elder14") == Right("venue:dblp:reference-vision"))
    assert(VenueIds.fromDblpKey("conf/sigir/LuoYWS20") == Right("venue:dblp:conf-sigir"))
    assert(VenueIds.fromDblpKey("Elder14").isLeft)
    assert(VenueIds.fromDblpKey("a/").isLeft)
    assert(VenueIds.fromDblpKey(null).isLeft)
    assert(VenueIds.fromIssn(venue.issns.head) == Right("venue:issn:0001-0782"))
    assert(VenueIds.fromIssn("0001-0783").isLeft)
    assert(
      VenueIds.fromOpenAlexSource("https://openalex.org/S4306400194") == Right(
        "venue:openalex:S4306400194"
      )
    )
    assert(VenueIds.fromOpenAlexSource("W1").isLeft)
    val fb = VenueIds.fromContainerTitle("  Some   Journal ")
    assert(fb == VenueIds.fromContainerTitle("some journal"))
    assert(fb == Right("venue:sc:" + Hashing.sha256Hex("some journal")))
    assert(VenueIds.fromContainerTitle(" ").isLeft)
    List(
      VenueIds.fromDblpKey("conf/sigir/LuoYWS20"),
      VenueIds.fromIssn("0001-0782"),
      fb
    ).foreach(v => assert(token("venueId", v.toOption.get).isEmpty))
    assert(venue.validated.isRight)
  }

  // ---------------------------------------------------------------- RejectRecord
  test("RejectRecord validation") {
    assert(reject.validated.isRight)
    assert(reject.copy(rawExcerpt = "").validated.isRight)
    assert(codes(reject.copy(rawSha256 = "abc").validated) == Set(ValidationCode.MalformedId))
    assert(codes(reject.copy(rawSha256 = reject.rawSha256.toUpperCase).validated).nonEmpty)
    assert(codes(reject.copy(jobName = " ").validated) == Set(ValidationCode.MissingRequired))
    assert(codes(reject.copy(detail = "").validated) == Set(ValidationCode.MissingRequired))
    assert(codes(reject.copy(sourceLocator = "").validated) == Set(ValidationCode.MissingRequired))
    val long = reject.copy(rawExcerpt = "x" * 513)
    assert(RejectRecord.errorsWith(long, 512).map(_.code) == List(ValidationCode.InvalidValue))
    assert(RejectRecord.errorsWith(reject.copy(rawExcerpt = "x" * 512), 512).isEmpty)
    assert(RejectRecord.errorsWith(long, 1024).isEmpty)
    assert(long.validated.isRight) // wire ceiling is larger than any configured bound
    assert(reject.copy(rawExcerpt = "x" * 8193).validated.isLeft)
    assert(
      codes(reject.copy(schemaVersion = 2).validated) == Set(
        ValidationCode.UnsupportedSchemaVersion
      )
    )
  }

  // ---------------------------------------------------------------- ExactIdKey / ExactIdGroup
  test("ExactIdKey requires a normalized value and a well-formed entity ref") {
    assert(exactKey.validated.isRight)
    assert(
      codes(exactKey.copy(value = "https://doi.org/10.1145/3397271.3401091").validated) ==
        Set(ValidationCode.MalformedId)
    )
    assert(
      codes(exactKey.copy(scheme = IdScheme.Issn).validated) == Set(ValidationCode.MalformedId)
    )
    assert(
      codes(exactKey.copy(entityRef = "not a ref").validated).contains(ValidationCode.MalformedId)
    )
    assert(
      exactKey.copy(entityKind = EntityKind.Mention, entityRef = sigir0.value).validated.isRight
    )
    assert(
      exactKey.copy(entityKind = EntityKind.Mention).validated.isLeft
    ) // a work id is no mention ref
    assert(
      exactKey
        .copy(
          scheme = IdScheme.Ror,
          value = "05gq02987",
          entityKind = EntityKind.Institution,
          entityRef = "inst:openalex:I102322142",
          source = SourceType.OpenAlex
        )
        .validated
        .isRight
    )
  }

  test("ExactIdGroup members and sources are sorted strictly ascending, at least one") {
    assert(exactGroup.validated.isRight)
    assert(exactGroup.copy(members = List(workDblp.value)).validated.isRight)
    assert(exactGroup.copy(members = Nil).validated.isLeft)
    assert(exactGroup.copy(members = exactGroup.members.reverse).validated.isLeft)
    assert(exactGroup.copy(members = List(workDblp.value, workDblp.value)).validated.isLeft)
    assert(exactGroup.copy(memberSources = Nil).validated.isLeft)
    assert(exactGroup.copy(memberSources = exactGroup.memberSources.reverse).validated.isLeft)
    assert(exactGroup.copy(memberSources = List(SourceType.Dblp, SourceType.Dblp)).validated.isLeft)
    assert(exactGroup.copy(conflict = true).validated.isRight)
    assert(exactGroup.copy(value = "10.1145/ABC").validated.isLeft)
  }

  // ---------------------------------------------------------------- MatchCandidate
  test("MatchCandidate validation: canonical pair, block keys, features") {
    assert(candidate.validated.isRight)
    assert(
      codes(candidate.copy(mentionB = candidate.mentionA).validated) == Set(ValidationCode.SelfPair)
    )
    assert(
      codes(candidate.copy(mentionA = sigir1, mentionB = sigir0).validated) ==
        Set(ValidationCode.NonCanonicalPair)
    )
    assert(candidate.copy(blockKeys = Nil).validated.isLeft)
    assert(candidate.copy(blockKeys = List("b", "a")).validated.isLeft)
    assert(candidate.copy(blockKeys = List("a", "a")).validated.isLeft)
    assert(candidate.copy(blockKeys = List("a b")).validated.isLeft)
    assert(candidate.copy(featureVersion = " ").validated.isLeft)
    assert(candidate.copy(featureVersion = "v 1").validated.isLeft)
  }

  test("MatchFeatures: every Double finite and in [0,1], counts non-negative") {
    def bad(f: MatchFeatures) = codes(candidate.copy(features = f).validated)
    assert(features.validated.isRight)
    assert(features.copy(affiliationTokenJaccard = Some(0.25)).validated.isRight)
    List(Double.NaN, Double.PositiveInfinity, -0.01, 1.01).foreach { d =>
      assert(bad(features.copy(nameSimilarity = d)) == Set(ValidationCode.ConfidenceOutOfRange))
      assert(bad(features.copy(coauthorJaccard = d)) == Set(ValidationCode.ConfidenceOutOfRange))
      assert(bad(features.copy(titleTokenJaccard = d)) == Set(ValidationCode.ConfidenceOutOfRange))
      assert(
        bad(features.copy(affiliationTokenJaccard = Some(d))) ==
          Set(ValidationCode.ConfidenceOutOfRange)
      )
    }
    assert(bad(features.copy(yearDelta = -1)) == Set(ValidationCode.InvalidValue))
    assert(bad(features.copy(sharedCoauthorSurnames = -1)) == Set(ValidationCode.InvalidValue))
    // on the wire
    val json = Wire.write(candidate).replace("\"nameSimilarity\":0.75", "\"nameSimilarity\":1.5")
    assert(codes(Wire.read[MatchCandidate](json)) == Set(ValidationCode.ConfidenceOutOfRange))
    assert(features.validated.isRight)
    assert(Wire.read[MatchFeatures](Wire.write(features)) == Right(features))
  }

  // ---------------------------------------------------------------- AuthorPaperRecord
  test("AuthorPaperRecord: mention ref must match work and position") {
    assert(authorPaper.validated.isRight)
    assert(codes(authorPaper.copy(position = 1).validated) == Set(ValidationCode.IdMismatch))
    assert(codes(authorPaper.copy(mentionRef = mref1).validated) == Set(ValidationCode.IdMismatch))
    assert(codes(authorPaper.copy(position = -1).validated) == Set(ValidationCode.InvalidValue))
    assert(codes(authorPaper.copy(year = 99).validated) == Set(ValidationCode.InvalidValue))
  }

  // ---------------------------------------------------------------- CoauthorPairRecord
  test("CoauthorPairRecord: canonical pair and consistent mention refs") {
    assert(pairRecord.validated.isRight)
    assert(codes(pairRecord.copy(b = pairRecord.a).validated).contains(ValidationCode.SelfPair))
    assert(
      codes(pairRecord.copy(a = pairRecord.b, b = pairRecord.a).validated) ==
        Set(ValidationCode.NonCanonicalPair)
    )
    assert(codes(pairRecord.copy(mentionRefA = mref1).validated) == Set(ValidationCode.IdMismatch))
    assert(codes(pairRecord.copy(mentionRefB = mref0).validated) == Set(ValidationCode.IdMismatch))
    assert(codes(pairRecord.copy(positionA = -1).validated) == Set(ValidationCode.InvalidValue))
    assert(codes(pairRecord.copy(positionB = -2).validated) == Set(ValidationCode.InvalidValue))
    assert(
      codes(pairRecord.copy(positionB = 0, mentionRefB = mref0).validated) ==
        Set(ValidationCode.InvalidValue)
    )
    assert(codes(pairRecord.copy(year = 20).validated) == Set(ValidationCode.InvalidValue))
  }

  test("a CoauthorPairRecord with a self pair on the wire is rejected") {
    val obj = ujson.read(Wire.write(pairRecord))
    obj("b") = obj("a")
    assert(
      Wire
        .read[CoauthorPairRecord](ujson.write(obj))
        .left
        .exists(_.exists(_.code == ValidationCode.SelfPair))
    )
  }

  // ---------------------------------------------------------------- WorkDetail
  test("WorkDetail optional fields must be non-blank when present") {
    assert(workDetail.validated.isRight)
    assert(workDetail.copy(pages = None, venueName = None, crossrefKey = None).validated.isRight)
    assert(
      codes(workDetail.copy(recordType = " ").validated) == Set(ValidationCode.MissingRequired)
    )
    List(
      workDetail.copy(pages = Some(" ")),
      workDetail.copy(venueName = Some("")),
      workDetail.copy(volume = Some(" ")),
      workDetail.copy(number = Some("")),
      workDetail.copy(crossrefKey = Some(" ")),
      workDetail.copy(language = Some("")),
      workDetail.copy(publicationDate = Some(" ")),
      workDetail.copy(sourceModifiedDate = Some("")),
      workDetail.copy(eeLinks = List("")),
      workDetail.copy(urls = List(" "))
    ).foreach(w => assert(codes(w.validated) == Set(ValidationCode.MissingRequired)))
  }

  // ---------------------------------------------------------------- RunReport
  test("RunReport counters are sorted, distinct and non-negative; manifest is verified") {
    assert(runReport.validated.isRight)
    assert(runReport.copy(counters = Nil).validated.isRight)
    val c = runReport.counters
    assert(runReport.copy(counters = c.reverse).validated.isLeft)
    assert(runReport.copy(counters = c ++ List(c.last)).validated.isLeft)
    assert(runReport.copy(counters = List(c(1), c(0), c(2))).validated.isLeft)
    assert(runReport.copy(counters = List(c(0).copy(value = -1L))).validated.isLeft)
    assert(runReport.copy(counters = List(c(0).copy(group = " "))).validated.isLeft)
    assert(runReport.copy(counters = List(c(0).copy(name = ""))).validated.isLeft)
    assert(runReport.copy(inputs = List(" ")).validated.isLeft)
    assert(runReport.copy(outputs = List("")).validated.isLeft)
    val badManifest = manifest.copy(jobName = "other")
    assert(
      codes(runReport.copy(manifest = badManifest).validated).contains(ValidationCode.IdMismatch)
    )
  }

  test("RunReport counter values beyond Int and Long.MaxValue round-trip") {
    val big = runReport.copy(counters = List(CounterValue("job", "bytes", Long.MaxValue)))
    assert(Wire.read[RunReport](Wire.write(big)) == Right(big))
    val big2 = runReport.copy(counters = List(CounterValue("job", "bytes", 5000000000L)))
    assert(Wire.read[RunReport](Wire.write(big2)) == Right(big2))
  }

  // ---------------------------------------------------------------- EnrichmentLink
  test("EnrichmentLink: link types, score range, reference kinds") {
    assert(link.validated.isRight)
    assert(topicLink.validated.isRight)
    assert(link.copy(score = None).validated.isRight)
    List(Double.NaN, -0.1, 1.5).foreach(d =>
      assert(
        codes(link.copy(score = Some(d)).validated) == Set(ValidationCode.ConfidenceOutOfRange)
      )
    )
    assert(
      link.copy(fromRef = workSigir.value).validated.isLeft
    ) // a mention link needs a mention ref
    assert(topicLink.copy(fromRef = sigir0.value).validated.isLeft) // a topic link needs a work id
    assert(link.copy(toRef = "a b").validated.isLeft)
    assert(link.copy(toRef = "").validated.isLeft)
  }

  // ---------------------------------------------------------------- versioning
  test("every Phase 4 record rejects an unsupported schema version in memory") {
    val un = ValidationCode.UnsupportedSchemaVersion
    assert(codes(exactKey.copy(schemaVersion = 0).validated) == Set(un))
    assert(codes(exactGroup.copy(schemaVersion = 2).validated) == Set(un))
    assert(codes(candidate.copy(schemaVersion = 2).validated) == Set(un))
    assert(codes(authorPaper.copy(schemaVersion = 2).validated) == Set(un))
    assert(codes(pairRecord.copy(schemaVersion = 2).validated) == Set(un))
    assert(codes(workDetail.copy(schemaVersion = 2).validated) == Set(un))
    assert(codes(runReport.copy(schemaVersion = 2).validated) == Set(un))
    assert(codes(link.copy(schemaVersion = 2).validated) == Set(un))
  }
