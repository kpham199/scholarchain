package scholarchain.core

import scholarchain.core.Ids.*

/** Shared test values. The identifiers are real values from `datasets/samples`; the pairings of
  * identifiers with titles, names, years and venues are synthetic:
  *   - DBLP key `reference/vision/Elder14` (dblp-head-sample.xml)
  *   - DOI `10.1145/3423998` and OpenAlex `W3099376057` (openalex-works-sample.json)
  *   - ORCID `0000-0002-4451-915X` (dblp sample, author Thomas Nowotny)
  *   - ORCID `0000-0002-1825-0097` (ORCID demonstration account)
  */
object Fixtures:
  def ok[A](e: Either[List[ValidationError], A]): A =
    e.fold(es => throw new AssertionError(es.toString), identity)

  val prov: Provenance = Provenance(
    "dblp",
    "dblp.xml.gz Last-Modified 2026-11-19",
    "c96609e",
    Map("sampleByteCap" -> "400000", "recordType" -> "incollection"),
    "datasets/samples/dblp/dblp-head-sample.xml"
  )

  val dblpKey     = "reference/vision/Elder14"
  val doiUrl      = "https://doi.org/10.1145/3423998"
  val openAlexUrl = "https://openalex.org/W3099376057"

  val workDblp: WorkId = ok(WorkId.fromDblpKey(dblpKey))
  val workDoi: WorkId  = ok(WorkId.fromDoi(doiUrl))
  val workOa: WorkId   = ok(WorkId.fromOpenAlex(openAlexUrl))

  val orcidNowotny           = "0000-0002-4451-915X"
  val orcidDemo              = "0000-0002-1825-0097"
  val rNowotny: ResearcherId = ok(ResearcherId.fromOrcid(orcidNowotny))
  val rDemo: ResearcherId    = ok(ResearcherId.fromOrcid(orcidDemo))
  val rLocal: ResearcherId   =
    ResearcherId.fromIdentity(SourceType.Dblp, dblpKey, "Manish Singh 0001")

  val (pa, pb): (ResearcherId, ResearcherId) = ok(Ids.canonicalPair(rLocal, rNowotny))

  val window: TimeWindow       = TimeWindow(2015, 2020)
  val edgeId: CoauthorEdgeId   = ok(CoauthorEdgeId.of(pa, pb, window, "v1"))
  val graphEdgeId: GraphEdgeId = ok(
    GraphEdgeId.of("COAUTHOR", pa.value, pb.value, false, "v1", Seq("ev-2", "ev-1"))
  )

  val work = WorkRecord(
    1,
    workDblp,
    SourceType.Dblp,
    dblpKey,
    "Example Title.",
    2014,
    Some("10.1145/3423998"),
    Some("venue:dblp:reference-vision"),
    prov
  )
  val mention =
    AuthorMention(1, workDblp, 0, SourceType.Dblp, "Thomas Nowotny", Some(orcidNowotny), None, prov)
  val researcher =
    CanonicalResearcher(1, rNowotny, "Thomas Nowotny", Some(orcidNowotny), List("T. Nowotny"), prov)
  val authorship = AuthorshipRecord(1, workDblp, rNowotny, 0, "author", 0.95, prov)
  val team       = PublicationTeam(1, workDblp, 2014, List(pa, pb), prov)
  val pair       = CoauthorPairCandidate(1, pa, pb, workDblp, 2014, prov)
  val edge       = CoauthorEdge(1, edgeId, pa, pb, window, "v1", 1, List(workDblp), prov)
  val metrics    = ResearcherMetrics(
    1,
    rNowotny,
    window,
    "v1",
    List(
      MetricValue(CollaborationMetric.Degree, 3.0),
      MetricValue(CollaborationMetric.BridgeScore, 0.25)
    ),
    prov
  )
  val venue = Venue(
    1,
    "venue:dblp:reference-vision",
    "Encyclopedia of Computer Vision",
    List("0001-0782"),
    prov
  )
  val institution =
    Institution(1, "inst:ror:example", "Example University", Some("ror:example"), prov)
  val topic    = Topic(1, "topic:graph-theory", "Graph theory", prov)
  val decision = MatchDecision(
    1,
    "dblp:reference/vision/Elder14:0",
    rNowotny,
    MatchOutcome.Match,
    0.98,
    "v1",
    List("orcid-exact"),
    prov
  )
  val node = GraphNode(
    1,
    rNowotny.value,
    "Researcher",
    StringMap(Map("name" -> "Thomas Nowotny", "a" -> "1")),
    prov
  )
  val gedge = GraphEdge(
    1,
    graphEdgeId,
    "COAUTHOR",
    pa.value,
    pb.value,
    false,
    "v1",
    List("ev-2", "ev-1"),
    1.0,
    prov
  )
  val evidence = EvidenceItem(
    1,
    "ev-1",
    EvidenceType.GraphEdge,
    graphEdgeId.value,
    "graph-expand-1",
    Some("coauthored in 2014"),
    0.9,
    prov
  )
  val bundle = EvidenceBundle(1, "bundle-1", List(evidence), prov)
  val plan   = QueryPlan(
    1,
    "plan-1",
    "Who coauthored with Thomas Nowotny?",
    List(PlanStep(QueryOperation.FindCoauthors, StringMap(Map("researcher" -> rNowotny.value)))),
    Some(window),
    prov
  )
  val claim = AnswerClaim(
    1,
    "claim-1",
    "They coauthored in 2014.",
    List("ev-1"),
    VerificationStatus.Supported,
    0.9,
    prov
  )
  val answer = AnswerResponse(1, "plan-1", "bundle-1", "One coauthor found.", List(claim), prov)
  val manifest: RunManifest = ok(
    RunManifest.create("123e4567-e89b-42d3-a456-426614174000", "coauthor-graph-build", prov)
  )
  val chunkId: ChunkId = ChunkId.of(
    rNowotny.value,
    "dblp-2026-11-19",
    "profile",
    None,
    "Thomas Nowotny is a researcher."
  )

/** Phase 5 additions. Identifiers are real values from `datasets/samples` and the Phase 3 and 4
  * fixtures: dblp key `reference/vision/Elder14` (Elder14) with DOI `10.1145/3423998` (the work
  * appears under both IDs), dblp key `conf/sigir/LuoYWS20`, ORCID `0000-0002-4451-915X`. SYNTHETIC:
  * the pairings of mentions, the scores, the policy and feature labels, the evidence and reason
  * codes, the adjudication trace and its cache key (SHA-256 of the text
  * `example-adjudication-cache-input`). The model label is the approved `none, fake adjudicator
  * only`.
  */
object Fixtures5:
  import Fixtures.*
  import Fixtures4.*

  /** Mention of the same dblp work under its DOI ID; sorts after `mref0` by IdOrder. */
  val mrefDoi0: MentionRef = ok(MentionRef.of(workDoi, 0))

  val exactDecision = ResolutionDecision(
    1,
    EntityKind.Mention,
    mref0.value,
    mrefDoi0.value,
    ResolutionOutcome.Accepted,
    ResolutionPath.ExactId,
    None,
    "v1",
    "features-v1",
    List("ev-orcid-" + orcidNowotny),
    List("orcid-exact"),
    None,
    prov
  )
  val trace = AdjudicationTrace(
    "adj-prompt-v1",
    "none, fake adjudicator only",
    Hashing.sha256Hex("example-adjudication-cache-input"),
    AdjudicationVerdict.Accept
  )
  val llmDecision = ResolutionDecision(
    1,
    EntityKind.Mention,
    sigir0.value,
    mref0.value,
    ResolutionOutcome.Accepted,
    ResolutionPath.LlmAdjudicated,
    Some(0.7),
    "v1",
    "features-v1",
    Nil,
    List("adjudicated-accept"),
    Some(trace),
    prov
  )
  val workDecision = ResolutionDecision(
    1,
    EntityKind.Work,
    workDblp.value,
    workDoi.value,
    ResolutionOutcome.Accepted,
    ResolutionPath.DeterministicBibliographic,
    Some(0.95),
    "v1",
    "work-features-v1",
    Nil,
    List("doi-group"),
    None,
    prov
  )
  val cluster =
    ResolvedCluster(
      1,
      EntityKind.Mention,
      rNowotny.value,
      List(mref0.value, mrefDoi0.value),
      "v1",
      prov
    )
  val workCluster =
    ResolvedCluster(
      1,
      EntityKind.Work,
      workDblp.value,
      List(workDblp.value, workDoi.value),
      "v1",
      prov
    )

/** Phase 4 additions. Identifiers are real values from `datasets/samples`: dblp key
  * `conf/sigir/LuoYWS20` with its `ee` DOI `10.1145/3397271.3401091`, pages, crossref key and mdate
  * (dblp-inproceedings-sigir-mobisys-2020-sample.xml), plus the Phase 3 values above and the
  * OpenAlex institution `I102322142` (openalex samples). Pairings, positions, features, counters,
  * hashes and the topic are synthetic. The shared `prov` still names the earlier dblp head sample.
  * No sample contains arXiv or Semantic Scholar IDs; tests for those schemes use fixtures.
  */
object Fixtures4:
  import Fixtures.*

  val dblpKeySigir      = "conf/sigir/LuoYWS20"
  val doiSigir          = "10.1145/3397271.3401091"
  val workSigir: WorkId = ok(WorkId.fromDblpKey(dblpKeySigir))

  val mref0: MentionRef  = ok(MentionRef.of(workDblp, 0))
  val mref1: MentionRef  = ok(MentionRef.of(workDblp, 1))
  val sigir0: MentionRef = ok(MentionRef.of(workSigir, 0))
  val sigir1: MentionRef = ok(MentionRef.of(workSigir, 1))

  val rawExcerpt = "<inproceedings mdate=\"2020-07-27\" key=\"conf/sigir/LuoYWS20\">"

  val reject = RejectRecord(
    1,
    "dblp-parse",
    RejectReason.MissingRequiredField,
    "inproceedings without <year>",
    "dblp-inproceedings-sigir-mobisys-2020-sample.xml@0",
    rawExcerpt,
    Hashing.sha256Hex(rawExcerpt),
    prov
  )
  val exactKey = ExactIdKey(
    1,
    IdScheme.Doi,
    doiSigir,
    EntityKind.Work,
    workSigir.value,
    SourceType.Dblp,
    prov
  )
  val exactGroup = ExactIdGroup(
    1,
    IdScheme.Doi,
    "10.1145/3423998",
    List(workDblp.value, workDoi.value),
    List(SourceType.Dblp, SourceType.OpenAlex),
    false,
    prov
  )
  val features = MatchFeatures(
    surnameEqual = true,
    givenNameInitialsCompatible = true,
    normalizedNameEqual = false,
    nameSimilarity = 0.75,
    orcidRelation = OrcidRelation.BothMissing,
    sharedCoauthorSurnames = 2,
    coauthorJaccard = 0.5,
    titleTokenJaccard = 0.0,
    yearDelta = 1,
    sameVenue = true,
    affiliationTokenJaccard = None,
    sameSource = true
  )
  val candidate = MatchCandidate(
    1,
    sigir0,
    sigir1,
    List("sn:luo", "sn:luo|g:k"),
    features,
    "features-v1",
    prov
  )
  val authorPaper = AuthorPaperRecord(1, mref0, workDblp, 0, rNowotny, 2014, SourceType.Dblp, prov)
  val pairRecord  = CoauthorPairRecord(1, pa, pb, workDblp, 2014, 0, 1, mref0, mref1, prov)
  val workDetail  = WorkDetail(
    1,
    workSigir,
    "inproceedings",
    List("https://doi.org/10.1145/3397271.3401091"),
    List("db/conf/sigir/sigir2020.html#LuoYWS20"),
    Some("1269-1278"),
    Some("SIGIR"),
    None,
    None,
    Some("conf/sigir/2020"),
    None,
    None,
    Some("2020-07-27"),
    prov
  )
  val runReport = RunReport(
    1,
    manifest,
    List(
      CounterValue("job", "records_in", 3L),
      CounterValue("job", "records_out", 3L),
      CounterValue("reject", "malformed_input", 0L)
    ),
    List("datasets/samples/dblp/dblp-inproceedings-sigir-mobisys-2020-sample.xml"),
    List("target/hadoop-out/works")
  )
  val link = EnrichmentLink(
    1,
    LinkType.MentionInstitution,
    sigir0.value,
    "inst:openalex:I102322142",
    Some(0.5),
    SourceType.OpenAlex,
    prov
  )
  val topicLink = EnrichmentLink(
    1,
    LinkType.WorkTopic,
    workSigir.value,
    "topic:graph-theory",
    None,
    SourceType.OpenAlex,
    prov
  )
