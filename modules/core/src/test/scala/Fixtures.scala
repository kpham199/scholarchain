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
