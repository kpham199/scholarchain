package scholarchain.adversarial.ragadv

import scala.collection.mutable
import scholarchain.core.*
import scholarchain.core.GraphIds.*
import scholarchain.core.Ids.*
import scholarchain.rag.*
import scholarchain.storage.*
import scholarchain.adversarial.ragadv.RagAdv.ok

/** Shared fixtures and FAKES for the Phase 9 collaboration-runtime adversarial suites
  * (test-engineer).
  *
  * NOTHING HERE IS REAL. The rag module's own test fakes (CollabFixture, FakeLlm) are in rag's test
  * scope, which the `tests` project cannot see (build.sbt: `.dependsOn(..., rag)` without
  * `test->test`), so this file has its own:
  *
  *   - [[AdvNeptune]]: FAKE Neptune openCypher endpoint behind the REAL storage
  *     `ReadOnlyGraphReader`; it recognizes only the exact storage `QueryTemplate` texts and
  *     records every query text and parameter set it receives;
  *   - [[AdvDirectory]]: FAKE entity-resolution name lookup (scriptable, can lie);
  *   - [[AdvSemantic]]: FAKE semantic retrieval (returns scripted descriptions, ignores topK like
  *     an adversarial store would);
  *   - [[ScriptedLlm]]: FAKE model, NOT A MODEL: every planner or synthesis reply is a fixed
  *     function of the request, so a test scripts exactly what an adversarial model emits;
  *   - [[MemoryAudit]], [[FakeClock]]: in-memory audit sink, deterministic clock.
  *
  * No AWS, no Bedrock, no network, no wall clock, no randomness.
  *
  * Graph (fixture input, small enough to check by hand). Windows 2018-2019 and 2020-2021. Works: W1
  * 2020 (Alice, Bruno, Chen), W2 2021 (Alice, Bruno), W3 2021 (Chen, Wei Zhang of Westfield), W4
  * 2020 (Wei Zhang of Harbor, Jon), W5 2019 (Alice, Bruno). Two different researchers are named
  * "Wei Zhang". In 2020-2021 Alice has 2 distinct coauthors, weighted degree 3, 2 publications,
  * mean team size 2.5, max team size 3 (W1); she reaches Wei Zhang of Westfield in two hops through
  * Chen; Jon is in another component.
  */
object CollabAdv:
  final case class Person(key: String, name: String, rid: String, instId: String, inst: String)

  private def dblp(key: String, name: String, sourceKey: String, inst: (String, String)) =
    Person(
      key,
      name,
      ResearcherId.fromIdentity(SourceType.Dblp, sourceKey, name).value,
      inst._1,
      inst._2
    )

  private val Northwind = ("inst:ror:01north000", "Northwind University")
  private val Southbank = ("inst:ror:02south000", "Southbank Institute")
  private val Westfield = ("inst:ror:04west0000", "Westfield University")
  private val Harbor    = ("inst:ror:05harbor00", "Harbor College")

  val AliceOrcid = "0000-0002-1825-0097"
  val WeiOrcid   = "0000-0001-5109-3700"

  val alice = Person(
    "alice",
    "Alice Archer",
    ok(ResearcherId.fromOrcid(AliceOrcid)).value,
    Northwind._1,
    Northwind._2
  )
  val bruno = dblp("bruno", "Bruno Baker", "Bruno Baker", Northwind)
  val chen  = dblp("chen", "Chen Cao", "Chen Cao", Southbank)
  val weiW  =
    Person(
      "weiW",
      "Wei Zhang",
      ok(ResearcherId.fromOrcid(WeiOrcid)).value,
      Westfield._1,
      Westfield._2
    )
  val weiH                 = dblp("weiH", "Wei Zhang", "Wei Zhang 0002", Harbor)
  val jon                  = dblp("jon", "Jon Jung", "Jon Jung", Harbor)
  val people: List[Person] = List(alice, bruno, chen, weiW, weiH, jon)

  final case class Work(id: String, title: String, year: Int, authors: List[Person])
  private def work(n: Int, title: String, year: Int, as: Person*) =
    Work(ok(WorkId.fromDblpKey(s"conf/advcollab/W$n")).value, title, year, as.toList)

  val works: List[Work] = List(
    work(1, "A Three Way Study", 2020, alice, bruno, chen),
    work(2, "A Pair Study", 2021, alice, bruno),
    work(3, "Bridge Notes", 2021, chen, weiW),
    work(4, "Harbor Methods", 2020, weiH, jon),
    work(5, "An Early Pair", 2019, alice, bruno)
  )

  val windows: List[String] = List("2018-2019", "2020-2021")
  val W                     = "2020-2021"

  def tw(w: String): TimeWindow      = ok(WindowLabel.parse(w))
  def worksIn(w: String): List[Work] =
    val t = tw(w); works.filter(x => x.year >= t.startYear && x.year <= t.endYear)

  final case class Edge(a: String, b: String, edgeId: String, window: String, works: List[Work])

  def edges(w: String): List[Edge] =
    val pairs = for
      x <- worksIn(w)
      i <- x.authors.indices
      j <- x.authors.indices if i < j
    yield
      val (a, b) = ok(
        Ids.canonicalPair(
          ok(ResearcherId.parse(x.authors(i).rid)),
          ok(ResearcherId.parse(x.authors(j).rid))
        )
      )
      ((a.value, b.value), x)
    pairs
      .groupBy(_._1)
      .toList
      .map { case ((a, b), xs) =>
        val ra = ok(ResearcherId.parse(a)); val rb = ok(ResearcherId.parse(b))
        Edge(a, b, ok(CoauthorEdgeId.of(ra, rb, tw(w), "v1")).value, w, xs.map(_._2).distinct)
      }
      .sortBy(_.edgeId)

  val allEdges: List[Edge] = windows.flatMap(edges)

  /** Fixture metric properties (`<column>__w<start>_<end>`), hand-defined inputs. */
  def metricProps(p: Person, w: String): Map[String, ujson.Value] =
    val ws = worksIn(w).filter(_.authors.contains(p))
    if ws.isEmpty then Map.empty
    else
      val es = edges(w)
      val nb =
        es.filter(e => e.a == p.rid || e.b == p.rid).map(e => if e.a == p.rid then e.b else e.a)
      val adj  = es.flatMap(e => List(e.a -> e.b, e.b -> e.a)).groupMap(_._1)(_._2)
      var seen = Set(p.rid); var todo = List(p.rid)
      while todo.nonEmpty do
        val n = adj.getOrElse(todo.head, Nil).filterNot(seen.contains)
        seen ++= n; todo = todo.tail ++ n
      val sizes        = ws.map(_.authors.size)
      val maxT         = sizes.max
      val smin         = seen.min(using IdOrder)
      val t            = tw(w)
      val sfx          = s"__w${t.startYear}_${t.endYear}"
      def n(x: Double) = ujson.Num(x)
      Map(
        "p_r"        -> n(ws.size),
        "c_r"        -> n(nb.size),
        "t_r"        -> n(sizes.sum),
        "a_r"        -> n(sizes.sum.toDouble / ws.size),
        "m_r"        -> n(maxT),
        "m_work_ids" -> ujson.Str(
          ujson.write(ujson.Arr.from(ws.filter(_.authors.size == maxT).map(x => ujson.Str(x.id))))
        ),
        "w_r"                      -> n(ws.map(_.authors.size - 1).sum),
        "componentId"              -> ujson.Str("cc:" + smin),
        "componentSize"            -> n(seen.size),
        "coreness"                 -> n(math.min(nb.size, 2)),
        "communityId"              -> ujson.Str("com:" + smin),
        "communitySize"            -> n(seen.size),
        "crossCommunityDegree"     -> n(0),
        "neighbourCommunities"     -> n(1),
        "participationCoefficient" -> n(if p == alice && w == W then 0.444444 else 0.0),
        "isBridge"                 -> ujson.Bool(false),
        "communitiesConverged"     -> ujson.Bool(true),
        "communityRounds"          -> n(3)
      ).map((k, v) => (k + sfx) -> v)

  def affiliationEdge(p: Person): String =
    "gre:" + Hashing.sha256Hex(s"affiliated|${p.rid}|${p.instId}")

  // ------------------------------------------------------------------ run, settings, models
  private val defaults =
    """{"configVersion":1,"values":{"graph.policyVersion":"v1","match.policyVersion":"v1","bridge.policyVersion":"v1","hadoop.policyVersion":"v1"}}"""

  def settings(rowLimit: Int): StorageSettings =
    ConfigLoader
      .resolve(
        defaults,
        None,
        Map.empty,
        RagAdv.configValues + ("storage.neptuneResultRowLimit" -> rowLimit.toString)
      )
      .flatMap(ConfigLoader.storage)
      .fold(es => sys.error(es.toString), identity)

  val graphRunId: RunId = RunId.compute("adv-collab-nonce", "spark-graph", RagAdv.inputProvenance)
  val graphRun: GraphRunContext =
    GraphRunContext(graphRunId, "v1", "v1", 1, windows, RagAdv.inputProvenance)
  val models: RuntimeModels = RuntimeModels("example-generation-model")
  val codeVersion           = "0123abc"

  // ------------------------------------------------------------------ FAKE Neptune
  /** The run ID of an EARLIER graph run (R1) whose leftovers an upsert-only loader keeps. The
    * fixture graph itself is run R2 ([[graphRunId]]).
    */
  val foreignRunId: String = "run:" + "0" * 64

  /** FAKE Neptune openCypher endpoint. Only the exact storage template texts are understood;
    * anything else is an error. `displayNames` and `titles` override stored text (to plant
    * adversarial content in the graph). A `ResearcherById` read of an ID in `failReads` returns a
    * fatal store failure; one in `throwReads` throws.
    *
    * Run identity (Phase 11b, C-F1, C-F2, C-F20): every row carries the storage run-stamp columns
    * of its template (`QueryTemplate.runStamps`), and every per-window metric property `P` carries
    * its own `P__loadRunId` stamp, as the storage planner writes them. Every edge row carries its
    * own edge ID and edge stamp. By default every stamp is the fixture run ([[graphRunId]]); the
    * knobs plant data of the earlier run R1 ([[foreignRunId]]):
    *   - `staleIds`: researcher vertices from R1 (the vertex `loadRunId`, every row column that
    *     stamps that vertex, and its metric property stamps);
    *   - `extraEdges`: leftover coauthor edges that exist only in the store (not in the fixture
    *     works), served next to the fixture edges; `staleEdges`: edge IDs stamped R1;
    *   - `staleWorks`: work vertices from R1;
    *   - `staleAffiliationsOf` and `staleInstitutions`: affiliation edges of these researchers, and
    *     institution vertices, from R1;
    *   - `propStamps` and `propValues`: per-property overrides `(researcherId, property)` of a
    *     metric stamp (`None` removes the stamp) and of its value.
    */
  final class AdvNeptune(
      staleIds: Set[String] = Set.empty,
      displayNames: Map[String, String] = Map.empty,
      titles: Map[String, String] = Map.empty,
      failReads: Set[String] = Set.empty,
      throwReads: Set[String] = Set.empty,
      extraEdges: List[Edge] = Nil,
      staleEdges: Set[String] = Set.empty,
      staleWorks: Set[String] = Set.empty,
      staleAffiliationsOf: Set[String] = Set.empty,
      staleInstitutions: Set[String] = Set.empty,
      propStamps: Map[(String, String), Option[String]] = Map.empty,
      propValues: Map[(String, String), ujson.Value] = Map.empty
  ) extends GraphQueryPort:
    val calls = mutable.ListBuffer.empty[(String, ujson.Value)]

    def templatesCalled: List[QueryTemplate] =
      calls.toList.flatMap((q, _) => QueryTemplate.values.find(_.text == q))

    private def stamp(stale: Boolean): String = if stale then foreignRunId else graphRunId.value
    private def vStamp(rid: String): String   = stamp(staleIds.contains(rid))
    // fixture order is kept exactly; planted leftovers come after it
    private val edgesNow: List[Edge] = allEdges ++ extraEdges

    def researcherNode(p: Person): ujson.Obj =
      val name    = displayNames.getOrElse(p.rid, p.name)
      val metrics = windows.flatMap(metricProps(p, _)).toMap ++
        propValues.collect { case ((r, k), v) if r == p.rid => k -> v }
      val stamps = metrics.keys.toList.flatMap { k =>
        propStamps
          .getOrElse((p.rid, k), Some(vStamp(p.rid)))
          .map(s => GraphRunStamps.propertyStamp(k) -> ujson.Str(s))
      }
      val props = Map[String, ujson.Value](
        "displayName"  -> ujson.Str(name),
        "nameVariants" -> ujson.Str(ujson.write(ujson.Arr(ujson.Str(p.name)))),
        "loadRunId"    -> ujson.Str(vStamp(p.rid))
      ) ++ metrics ++ stamps
      ujson.Obj(
        "~id"         -> p.rid,
        "~entityType" -> "node",
        "~labels"     -> ujson.Arr("Researcher"),
        "~properties" -> ujson.Obj.from(props.toSeq.sortBy(_._1))
      )

    private def coRow(e: Edge, me: String): ujson.Obj =
      val other = if e.a == me then e.b else e.a
      ujson.Obj(
        "coauthorId"             -> other,
        "edgeId"                 -> e.edgeId,
        "window"                 -> e.window,
        "jointPublicationCount"  -> e.works.size,
        "firstCollaborationYear" -> e.works.map(_.year).min,
        "lastCollaborationYear"  -> e.works.map(_.year).max,
        "evidenceWorkIds"        -> ujson.write(
          ujson.Arr.from(e.works.map(x => ujson.Str(x.id)).sortBy(_.str))
        ),
        "edgeLoadRunId"       -> stamp(staleEdges.contains(e.edgeId)),
        "researcherLoadRunId" -> vStamp(me),
        "coauthorLoadRunId"   -> vStamp(other)
      )

    def execute(query: String, parametersJson: String): Either[StoreFailure, ujson.Value] =
      val p = ujson.read(parametersJson)
      calls += ((query, p))
      val limit        = p("limit").num.toInt
      def s(k: String) = p(k).str
      QueryTemplate.values.find(_.text == query) match
        case None => Left(StoreFailure.Fatal("FAKE Neptune: unknown query text"))
        case Some(QueryTemplate.ResearcherById) if failReads.contains(s("researcherId")) =>
          Left(StoreFailure.Fatal("FAKE Neptune: vertex read failed"))
        case Some(QueryTemplate.ResearcherById) if throwReads.contains(s("researcherId")) =>
          throw new IllegalStateException("FAKE Neptune: vertex read threw")
        case Some(QueryTemplate.ResearcherById) =>
          Right(
            ujson.Arr.from(
              people
                .filter(_.rid == s("researcherId"))
                .map(x =>
                  ujson.Obj(
                    "researcher"          -> researcherNode(x),
                    "researcherLoadRunId" -> vStamp(x.rid)
                  )
                )
                .take(limit)
            )
          )
        case Some(QueryTemplate.WorkById) =>
          Right(
            ujson.Arr.from(
              works
                .filter(_.id == s("workId"))
                .map(w =>
                  ujson.Obj(
                    "work" -> ujson.Obj(
                      "~id"         -> w.id,
                      "~entityType" -> "node",
                      "~labels"     -> ujson.Arr("Work"),
                      "~properties" -> ujson.Obj(
                        "title"     -> titles.getOrElse(w.id, w.title),
                        "year"      -> w.year,
                        "loadRunId" -> stamp(staleWorks.contains(w.id))
                      )
                    ),
                    "workLoadRunId" -> stamp(staleWorks.contains(w.id))
                  )
                )
                .take(limit)
            )
          )
        case Some(QueryTemplate.CoauthorsOf) =>
          val me = s("researcherId")
          Right(
            ujson.Arr.from(
              edgesNow.filter(e => e.a == me || e.b == me).map(coRow(_, me)).take(limit)
            )
          )
        case Some(QueryTemplate.CoauthorsInWindow) =>
          val me = s("researcherId")
          Right(
            ujson.Arr.from(
              edgesNow
                .filter(e => (e.a == me || e.b == me) && e.window == s("window"))
                .map(coRow(_, me))
                .take(limit)
            )
          )
        case Some(QueryTemplate.AffiliationsOf) =>
          Right(
            ujson.Arr.from(
              people
                .filter(_.rid == s("researcherId"))
                .map(x =>
                  ujson.Obj(
                    "institutionId"        -> x.instId,
                    "name"                 -> x.inst,
                    "edgeId"               -> affiliationEdge(x),
                    "edgeLoadRunId"        -> stamp(staleAffiliationsOf.contains(x.rid)),
                    "researcherLoadRunId"  -> vStamp(x.rid),
                    "institutionLoadRunId" -> stamp(staleInstitutions.contains(x.instId))
                  )
                )
                .take(limit)
            )
          )
        case Some(other) => Left(StoreFailure.Fatal(s"FAKE Neptune: $other not modelled"))

  // ------------------------------------------------------------------ FAKE directory
  def entry(
      p: Person,
      confidence: Option[Double] = None,
      conflicts: Long = 0,
      variants: List[String] = Nil
  ): DirectoryEntry =
    DirectoryEntry(
      p.rid,
      p.name,
      p.name :: variants,
      List(s"dblp-person:${p.key}"),
      confidence,
      Some(0L),
      Some(conflicts)
    )

  /** FAKE entity-resolution name lookup. By default it filters `entries` by normalized name; `raw`
    * replaces that with any (adversarial) answer.
    */
  final class AdvDirectory(
      entries: List[DirectoryEntry] = people.map(entry(_)),
      fail: Boolean = false,
      raw: Option[(String, Int) => List[DirectoryEntry]] = None
  ) extends ResearcherDirectory:
    val lookups = mutable.ListBuffer.empty[(String, Int)]
    def byName(normalizedName: String, limit: Int): Either[StoreFailure, List[DirectoryEntry]] =
      lookups += ((normalizedName, limit))
      if fail then Left(StoreFailure.Retryable("FAKE directory unavailable"))
      else
        Right(raw match
          case Some(f) => f(normalizedName, limit)
          case None    =>
            entries
              .filter(e =>
                (e.displayName :: e.nameVariants).exists(Names.normalize(_) == normalizedName)
              )
              .sortBy(_.researcherId)
              .take(limit))

  // ------------------------------------------------------------------ FAKE semantic retrieval
  def description(
      p: Person,
      text: String,
      rank: Int,
      w: String = W,
      kind: DocKind = DocKind.ResearcherProfile
  ): SemanticDescription =
    SemanticDescription(
      s"rag:v1:${kind.wire}:sum:researcher:$w:${p.rid}:r$rank",
      kind,
      p.rid,
      Some(w),
      text,
      Hashing.sha256Hex(text),
      List(p.rid),
      Retrieval.step("researcher-profile-v1", rank),
      Some(0.1 * rank),
      TemplateVersions.ResearcherProfile,
      RagAdv.planRunId.value,
      1,
      s"semantic-context/researcher-profile-v1/$rank/record.json",
      Map("input.runId" -> graphRunId.value)
    )

  /** FAKE semantic retrieval: returns every scripted description of a requested kind and entity. It
    * ignores topK on purpose (an adversarial store), so the runtime's own caps are what bound it.
    */
  final class AdvSemantic(ds: List[SemanticDescription] = Nil) extends SemanticSource:
    val queries = mutable.ListBuffer.empty[SemanticQuery]
    def retrieve(q: SemanticQuery): Either[List[String], RetrievalResult] =
      queries += q
      Right(
        RetrievalResult(
          ds.filter(d =>
            q.kinds.contains(d.kind) && (q.entityIds.isEmpty || q.entityIds.contains(d.entityId))
          ),
          Nil,
          Map("retrieval.embeddingModelId" -> "FAKE-no-embedding")
        )
      )

  final class MemoryAudit(fail: Boolean = false) extends AuditSink:
    val records = mutable.ListBuffer.empty[AuditRecord]
    def persist(record: AuditRecord): Either[StoreFailure, Unit] =
      if fail then Left(StoreFailure.Fatal("FAKE audit store unavailable"))
      else
        records += record
        Right(())

  /** FAKE clock: every reading advances by `step` milliseconds. */
  final class FakeClock(step: Long = 1) extends Clock:
    private var t         = 1000000L
    def nowMillis(): Long =
      t += step
      t

  // ------------------------------------------------------------------ FAKE model (scripted)
  type Reply = Either[LlmFailure, String]

  /** FAKE LLM, NOT A MODEL: the planner and synthesis replies are scripted functions of the
    * request. Every request is recorded.
    */
  final class ScriptedLlm(
      planner: LlmRequest => Reply,
      synth: LlmRequest => Reply = honestSynth
  ) extends LlmPort:
    val requests = mutable.ListBuffer.empty[LlmRequest]
    def complete(r: LlmRequest): Either[LlmFailure, LlmResponse] =
      requests += r
      val out = r.promptId match
        case "query-planner"    => planner(r)
        case "answer-synthesis" => synth(r)
        case other              => Left(LlmFailure.Fatal(s"FAKE: unknown prompt $other"))
      out.map(LlmResponse(_, None, None))
    def plannerCalls: Int               = requests.count(_.promptId == Prompts.Planner.id)
    def synthCalls: Int                 = requests.count(_.promptId == Prompts.Synthesis.id)
    def synthRequests: List[LlmRequest] = requests.toList.filter(_.promptId == Prompts.Synthesis.id)

  def planObj(
      ops: List[String],
      names: List[String] = Nil,
      window: Option[String] = Some(W),
      orcids: List[String] = Nil,
      compare: List[String] = Nil,
      topic: Option[String] = None,
      institution: Option[String] = None,
      metric: Option[String] = None
  ): ujson.Obj =
    def opt(o: Option[String]): ujson.Value = o.fold(ujson.Null)(ujson.Str(_))
    def arr(xs: List[String]): ujson.Value  = ujson.Arr.from(xs.map(ujson.Str(_)))
    ujson.Obj(
      "operations"      -> arr(ops),
      "researcherNames" -> arr(names),
      "orcids"          -> arr(orcids),
      "window"          -> opt(window),
      "compareWindows"  -> arr(compare),
      "topic"           -> opt(topic),
      "venue"           -> ujson.Null,
      "institution"     -> opt(institution),
      "rankingMetric"   -> opt(metric)
    )

  def fixed(o: ujson.Value): LlmRequest => Reply = _ => Right(ujson.write(o))
  def raw(s: String): LlmRequest => Reply        = _ => Right(s)

  def bundleOf(r: LlmRequest): ujson.Value = ujson.read(r.untrustedData)("bundle")

  def claimObj(
      id: String,
      tpe: String,
      text: String,
      subjects: List[String],
      attr: String,
      value: Option[String],
      window: Option[String],
      ev: List[String]
  ): ujson.Obj =
    ujson.Obj(
      "claimId"     -> id,
      "type"        -> tpe,
      "text"        -> text,
      "subjectIds"  -> ujson.Arr.from(subjects.map(ujson.Str(_))),
      "attribute"   -> attr,
      "value"       -> value.fold(ujson.Null)(ujson.Str(_)),
      "window"      -> window.fold(ujson.Null)(ujson.Str(_)),
      "evidenceIds" -> ujson.Arr.from(ev.map(ujson.Str(_)))
    )

  /** An honest model: one claim per primary or supporting graph fact, copying attribute, value and
    * window exactly; the text restates the value with the researchers' fixture names.
    */
  def honestClaims(bundle: ujson.Value): List[ujson.Obj] =
    val names = people.map(p => p.rid -> p.name).toMap
    bundle("graphEvidence").arr.toList
      .filter(g => g("role").str != "context")
      .map { g =>
        val v    = if g("value").isNull then "not stored" else g("value").str
        val w    = if g("window").isNull then "" else s" in ${g("window").str}"
        val subs = g("subjectIds").arr.map(_.str).toList
        ujson.Obj(
          "claimId" -> s"c-${g("id").str}",
          "type"    -> g("type").str,
          "text" -> s"${subs.map(s => names.getOrElse(s, s)).mkString(" and ")}: ${g("attribute").str
              .replace('_', ' ')}$w is $v.",
          "subjectIds"  -> g("subjectIds"),
          "attribute"   -> g("attribute"),
          "value"       -> g("value"),
          "window"      -> g("window"),
          "evidenceIds" -> ujson.Arr(g("id"))
        )
      }

  def claimsJson(cs: Seq[ujson.Value]): String =
    ujson.write(ujson.Obj("claims" -> ujson.Arr.from(cs)))

  val honestSynth: LlmRequest => Reply = r => Right(claimsJson(honestClaims(bundleOf(r))))

  /** Honest claims plus extra (adversarial) claims built from the bundle the model was sent. */
  def honestPlus(extra: ujson.Value => List[ujson.Obj]): LlmRequest => Reply =
    r =>
      val b = bundleOf(r)
      Right(claimsJson(honestClaims(b) ++ extra(b)))

  /** The id of the graph evidence with this attribute and subject in a bundle sent to the model. */
  def gid(b: ujson.Value, attr: String, subject: String = alice.rid): String =
    b("graphEvidence").arr
      .find(g =>
        g("attribute").str == attr && g("subjectIds").arr.map(_.str).toList == List(subject)
      )
      .map(_("id").str)
      .getOrElse(sys.error(s"no graph evidence $attr of $subject"))

  // ------------------------------------------------------------------ environment
  final case class Env(
      rt: CollaborationRuntime,
      llm: ScriptedLlm,
      neptune: AdvNeptune,
      directory: AdvDirectory,
      semantic: AdvSemantic,
      audit: MemoryAudit
  ):
    def ask(question: String, requestId: String = "req-adv-1"): RagAnswer =
      rt.answer(question, requestId)

  def env(
      llm: ScriptedLlm,
      rowLimit: Int = 50,
      limits: RagLimits = RagLimits.default,
      clock: Clock = FakeClock(),
      audit: MemoryAudit = MemoryAudit(),
      directory: AdvDirectory = AdvDirectory(),
      semantic: AdvSemantic = AdvSemantic(),
      neptune: AdvNeptune = AdvNeptune()
  ): Env =
    val s      = settings(rowLimit)
    val reader = ReadOnlyGraphReader(neptune, s.neptune, Retry(s.retry, _ => (), () => 0.0))
    val rt     = CollaborationRuntime(
      RuntimeDeps(llm, reader, directory, semantic, audit, clock),
      RuntimeConfig.fromSettings(models, limits, graphRun, s.neptune, codeVersion)
    )
    Env(rt, llm, neptune, directory, semantic, audit)

  // ------------------------------------------------------------------ standard questions
  val QBreadth               = "How many coauthors does Alice Archer have in 2020-2021?"
  val breadthPlan: ujson.Obj = planObj(List("coauthor_breadth"), List("Alice Archer"))

  val QExplain =
    "Explain the collaboration profile of Alice Archer in 2020-2021: how many coauthors does she have?"
  val explainPlan: ujson.Obj =
    planObj(List("coauthor_breadth", "semantic_explanation"), List("Alice Archer"))

  /** The part of an answer text that is presented as fact: everything before the first section that
    * is not (claims not presented as fact, glossary, identities, gaps, abstention reasons).
    */
  def presented(text: String): String =
    text.linesIterator
      .takeWhile(l =>
        !l.startsWith("Not presented as fact") && !l.startsWith("Measures:") &&
          !l.startsWith("Identity:") && !l.startsWith("Gap (") && !l.startsWith("Reason (") &&
          !l.startsWith("Candidates for") && !l.startsWith("Claims not presented") &&
          !l.startsWith("Descriptive context")
      )
      .mkString("\n")

  def verdictOf(a: RagAnswer, claimId: String): Verdict =
    a.claims
      .find(_.claim.claimId == claimId)
      .map(_.verdict)
      .getOrElse(sys.error(s"no claim $claimId"))
