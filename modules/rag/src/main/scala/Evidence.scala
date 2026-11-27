package scholarchain.rag

import scholarchain.core.*
import scholarchain.core.Validation.validated

/** Claim and evidence types. A claim of one type is verified only against evidence of the same
  * type; `semantic` is the only type that semantic context can support.
  */
enum ClaimType(val wire: String):
  case Identity    extends ClaimType("identity")
  case Metric      extends ClaimType("metric")
  case Coauthor    extends ClaimType("coauthor")
  case Path        extends ClaimType("path")
  case Component   extends ClaimType("component")
  case Community   extends ClaimType("community")
  case Bridge      extends ClaimType("bridge")
  case Temporal    extends ClaimType("temporal")
  case Ranking     extends ClaimType("ranking")
  case Publication extends ClaimType("publication")
  case Affiliation extends ClaimType("affiliation")
  case Semantic    extends ClaimType("semantic")

object ClaimType:
  def fromWire(s: String): Option[ClaimType] = values.find(_.wire == s)

/** Key of a graph fact: its subjects (sorted canonical IDs), attribute and window. */
final case class FactKey(subjects: List[String], attribute: String, window: Option[String])

/** A deterministic graph fact before numbering. `refs` are the canonical graph IDs it rests on
  * (nodes, edges, works, components, communities, paths); `step` is the retrieval step that read
  * it. A derived fact is computed by rag from other facts (`derivedFrom`, all of which must be in
  * the same bundle); its `note` states the computation and its scope. `priority` orders trimming
  * under the context budget: 0 is the direct answer, 1 supporting, 2 neighbourhood context.
  */
final case class Fact(
    tpe: ClaimType,
    subjects: List[String],
    attribute: String,
    value: Option[String],
    window: Option[String],
    refs: List[String],
    step: String,
    derivedFrom: List[FactKey],
    priority: Int,
    note: String
):
  def key: FactKey = FactKey(subjects, attribute, window)

object Fact:
  def apply(
      tpe: ClaimType,
      subject: String,
      attribute: String,
      value: Option[String],
      window: Option[String],
      refs: List[String],
      step: String,
      priority: Int,
      note: String
  ): Fact =
    Fact(tpe, List(subject), attribute, value, window, refs, step, Nil, priority, note)

  def derived(
      tpe: ClaimType,
      subjects: List[String],
      attribute: String,
      value: Option[String],
      window: Option[String],
      from: List[Fact],
      priority: Int,
      note: String
  ): Fact =
    Fact(
      tpe,
      subjects.distinct.sorted(using IdOrder),
      attribute,
      value,
      window,
      from.flatMap(_.refs).distinct.sorted(using IdOrder),
      "derived:rag",
      from.map(_.key).distinct,
      priority,
      note
    )

/** A recorded gap: something asked for that the evidence cannot answer, or a bound that cut it. */
final case class Gap(code: String, detail: String)

/** A numbered graph fact (`G<n>`). */
final case class GraphEvidence(id: String, fact: Fact, derivedFromIds: List[String])

/** A numbered piece of semantic context (`S<n>`). `text` is UNTRUSTED retrieved text, truncated to
  * the snippet budget; it describes, it never proves. `pointers` are the graph IDs its source
  * record cites; `distance` is the vector distance (lower is closer), a similarity, not evidence.
  */
final case class SemanticEvidence(
    id: String,
    key: String,
    kind: DocKind,
    entityId: String,
    window: Option[String],
    text: String,
    truncated: Boolean,
    textSha256: String,
    distance: Option[Double],
    pointers: List[String],
    step: String,
    sourceRef: String
)

/** A researcher identity used by the answer. */
final case class ResolvedIdentity(
    name: String,
    researcherId: String,
    displayName: String,
    basis: String,
    confidence: Option[Double],
    unresolvedPairCount: Option[Long],
    step: String
)

/** The bounded evidence of one request. Deterministic graph evidence (`graph`) and descriptive
  * semantic context (`semantic`) are separate lists with separate ID spaces, and the prompt form
  * keeps them in separate arrays.
  */
final case class RagBundle(
    bundleId: String,
    planId: String,
    identities: List[ResolvedIdentity],
    graph: List[GraphEvidence],
    semantic: List[SemanticEvidence],
    gaps: List[Gap],
    graphRunId: String,
    metricVersion: String,
    provenance: Map[String, String],
    promptGapLimit: Int = RagBundle.MaxPromptGaps
):
  lazy val graphById: Map[String, GraphEvidence]       = graph.map(g => g.id -> g).toMap
  lazy val semanticById: Map[String, SemanticEvidence] = semantic.map(s => s.id -> s).toMap

  /** Every canonical ID the bundle knows: identities, fact subjects and refs, semantic entities. */
  lazy val knownIds: Set[String] =
    (identities.map(_.researcherId) ++ graph.flatMap(g => g.fact.subjects ++ g.fact.refs) ++
      semantic.map(_.entityId)).toSet

  def evidenceIds: List[String] = graph.map(_.id) ++ semantic.map(_.id)

  /** The form sent to the synthesis model. `gaps` holds every recorded gap (for the answer and the
    * audit); the prompt carries at most `promptGapLimit` of them, cut short, plus one summary, so
    * that the measured budget is the budget of what is sent.
    */
  def promptJson: ujson.Obj =
    RagBundle.content(
      planId,
      identities,
      graph,
      semantic,
      RagBundle.promptGaps(gaps, promptGapLimit),
      graphRunId,
      metricVersion
    )

  /** The core [[EvidenceBundle]]: one item per graph fact (`graph_node` / `graph_edge`) and per
    * semantic description (`document`). Scores: graph facts 1.0 (exact stored values, not a
    * similarity); semantic items `1/(1+distance)`, a similarity only.
    */
  def toCore(p: Provenance): Either[List[ValidationError], EvidenceBundle] =
    val gs = graph.map { g =>
      val ref = g.fact.refs.headOption.getOrElse(g.fact.subjects.head)
      val tpe =
        if ref.startsWith("cae:") || ref.startsWith("gre:") then EvidenceType.GraphEdge
        else EvidenceType.GraphNode
      EvidenceItem(
        EvidenceItem.SchemaVersion,
        g.id,
        tpe,
        ref,
        g.fact.step,
        Some(s"${g.fact.attribute}=${g.fact.value.getOrElse("null")}").map(_.take(500)),
        1.0,
        p
      )
    }
    val ss = semantic.map { s =>
      EvidenceItem(
        EvidenceItem.SchemaVersion,
        s.id,
        EvidenceType.Document,
        s.key,
        s.step,
        Some(s.text),
        s.distance.filter(d => d >= 0 && !d.isInfinite).fold(0.0)(d => 1.0 / (1.0 + d)),
        p
      )
    }
    EvidenceBundle(EvidenceBundle.SchemaVersion, bundleId, gs ++ ss, p).validated

object RagBundle:
  val MaxPromptGaps      = 6
  val MaxPromptGapDetail = 120

  /** At most `limit` gaps, each cut to [[MaxPromptGapDetail]] characters, and one bounded
    * `gaps_summarised` gap that counts the rest by code.
    */
  def promptGaps(gs: List[Gap], limit: Int): List[Gap] =
    val cut = gs.map(g => Gap(Redact.short(g.code, 40), Redact.short(g.detail, MaxPromptGapDetail)))
    if cut.size <= limit then cut
    else
      val rest   = gs.drop(limit)
      val counts = rest
        .groupBy(_.code)
        .toList
        .sortBy(_._1)
        .take(8)
        .map((c, xs) => s"${Redact.short(c, 40)} x${xs.size}")
      cut.take(limit) :+ Gap(
        "gaps_summarised",
        Redact.short(
          s"${rest.size} more gaps are reported with the answer, not here: ${counts.mkString(", ")}",
          300
        )
      )

  private def opt(o: Option[String]): ujson.Value = o.fold(ujson.Null)(ujson.Str(_))
  private def arr(xs: List[String]): ujson.Value  = ujson.Arr.from(xs.map(ujson.Str(_)))

  def content(
      planId: String,
      identities: List[ResolvedIdentity],
      graph: List[GraphEvidence],
      semantic: List[SemanticEvidence],
      gaps: List[Gap],
      graphRunId: String,
      metricVersion: String
  ): ujson.Obj =
    ujson.Obj(
      "format"        -> SchemaVersions.EvidenceBundle,
      "planId"        -> planId,
      "graphRunId"    -> graphRunId,
      "metricVersion" -> metricVersion,
      "identities"    -> ujson.Arr.from(identities.map { i =>
        ujson.Obj(
          "name"         -> i.name,
          "researcherId" -> i.researcherId,
          "displayName"  -> i.displayName,
          "basis"        -> i.basis,
          "confidence"   -> i.confidence.fold(ujson.Null)(ujson.Num(_))
        )
      }),
      "graphEvidence" -> ujson.Arr.from(graph.map { g =>
        ujson.Obj(
          "id"   -> g.id,
          "type" -> g.fact.tpe.wire,
          "role" -> (g.fact.priority match
            case 0 => "primary"
            case 1 => "supporting"
            case _ => "context"),
          "subjectIds"  -> arr(g.fact.subjects),
          "attribute"   -> g.fact.attribute,
          "value"       -> opt(g.fact.value),
          "window"      -> opt(g.fact.window),
          "refs"        -> arr(g.fact.refs),
          "step"        -> g.fact.step,
          "derived"     -> g.derivedFromIds.nonEmpty,
          "derivedFrom" -> arr(g.derivedFromIds),
          "note"        -> g.fact.note
        )
      }),
      "semanticContext" -> ujson.Arr.from(semantic.map { s =>
        ujson.Obj(
          "id"        -> s.id,
          "untrusted" -> true,
          "kind"      -> s.kind.wire,
          "entityId"  -> s.entityId,
          "window"    -> opt(s.window),
          "distance"  -> s.distance
            .filter(d => !d.isNaN && !d.isInfinite)
            .fold(ujson.Null)(ujson.Num(_)),
          "pointers"  -> arr(s.pointers),
          "step"      -> s.step,
          "truncated" -> s.truncated,
          "text"      -> s.text
        )
      }),
      "gaps" -> ujson.Arr.from(gaps.map(g => ujson.Obj("code" -> g.code, "detail" -> g.detail)))
    )

/** EvidenceBuilderAgent: numbers, bounds and budgets the evidence.
  *
  *   - exact duplicate facts (same key, value, refs) are merged; the first read wins;
  *   - a derived fact whose inputs are not all in the bundle is dropped (gap
  *     `derived_input_missing`);
  *   - at most `maxGraphEvidence` facts and `maxSemanticEvidence` descriptions, each description
  *     cut to `maxSnippetChars`;
  *   - the prompt form ([[RagBundle.promptJson]], gaps included, bounded as the prompt bounds them)
  *     must fit `contextTokenBudget - reserveTokens` (estimated as characters / 4; the reserve is
  *     the question's share of the synthesis input): semantic context is dropped first, then facts
  *     by descending priority, each drop recorded as a gap. If nothing is left to drop, the prompt
  *     carries only a gap summary; the runtime refuses to send an input over the budget.
  *
  * Numbering is deterministic: graph facts in collection order (`G1..`), descriptions in
  * retrieval-step order (`S1..`). The bundle ID is a SHA-256 of its content.
  */
object EvidenceBuilder:
  /** Tokens of text exactly as sent: characters / 4, rounded up. The one measure of the runtime. */
  def estimateTextTokens(text: String): Int = (text.length + 3) / 4

  /** Tokens of the compact serialization of `json` (the form the runtime sends). A `String` must be
    * measured with [[estimateTextTokens]]: passed here it would be wrapped as a JSON string literal
    * and measured with its quotes and escapes.
    */
  def estimateTokens(json: ujson.Value): Int = estimateTextTokens(ujson.write(json))

  def build(
      plan: RagPlan,
      identities: List[ResolvedIdentity],
      facts: List[Fact],
      semantic: List[SemanticDescription],
      gaps: List[Gap],
      run: GraphRunContext,
      limits: RagLimits,
      provenance: Map[String, String],
      reserveTokens: Int = 0
  ): RagBundle =
    val extraGaps = List.newBuilder[Gap]
    val unique    = facts.foldLeft(List.empty[Fact]) { (acc, f) =>
      if acc.exists(x => x.key == f.key && x.value == f.value && x.tpe == f.tpe) then acc
      else acc :+ f
    }
    val conflicting =
      unique.groupBy(_.key).collect { case (k, g) if g.map(_.value).distinct.size > 1 => k }
    conflicting.toList
      .sortBy(_.toString)
      .foreach(k =>
        extraGaps += Gap(
          "conflicting_graph_values",
          s"${k.subjects.mkString("+")}/${k.attribute}/${k.window.getOrElse("-")}"
        )
      )
    val bounded =
      if unique.size <= limits.maxGraphEvidence then unique
      else
        extraGaps += Gap(
          "graph_evidence_cap",
          s"${unique.size - limits.maxGraphEvidence} facts over the cap were dropped"
        )
        unique.zipWithIndex
          .sortBy((f, i) => (f.priority, i))
          .take(limits.maxGraphEvidence)
          .sortBy(_._2)
          .map(_._1)
    val sem = semantic
      .sortBy(d => (d.retrievalStep, d.key))
      .take(limits.maxSemanticEvidence)
    if semantic.size > sem.size then
      extraGaps += Gap(
        "semantic_evidence_cap",
        s"${semantic.size - sem.size} descriptions over the cap were dropped"
      )

    def number(
        fs: List[Fact],
        ds: List[SemanticDescription]
    ): (List[GraphEvidence], List[SemanticEvidence]) =
      // drop derived facts whose inputs are missing, repeatedly (a derived input may itself drop)
      @annotation.tailrec
      def closed(xs: List[Fact]): List[Fact] =
        val keys = xs.map(_.key).toSet
        val ok   = xs.filter(_.derivedFrom.forall(keys.contains))
        if ok.size == xs.size then xs else closed(ok)
      val kept  = closed(fs)
      val ids   = kept.zipWithIndex.map((f, i) => f -> s"G${i + 1}")
      val byKey = ids.groupBy(_._1.key).view.mapValues(_.map(_._2)).toMap
      val gs    = ids.map((f, id) =>
        GraphEvidence(id, f, f.derivedFrom.flatMap(k => byKey.getOrElse(k, Nil)).distinct)
      )
      val ss = ds.zipWithIndex.map { (d, i) =>
        val cut = d.text.length > limits.maxSnippetChars
        SemanticEvidence(
          s"S${i + 1}",
          d.key,
          d.kind,
          d.entityId,
          d.window,
          if cut then d.text.take(limits.maxSnippetChars) else d.text,
          cut,
          d.textSha256,
          d.distance,
          d.evidenceIds,
          d.retrievalStep,
          d.evidenceRef
        )
      }
      (gs, ss)

    def droppedDerived(fs: List[Fact], gs: List[GraphEvidence]): List[Gap] =
      val keptKeys = gs.map(_.fact).toSet
      fs.filterNot(keptKeys.contains)
        .map(f =>
          Gap(
            "derived_input_missing",
            s"${f.attribute} of ${f.subjects.mkString("+")}: an input fact is not in the bundle"
          )
        )

    // the budget of the bundle: the question's share of the synthesis input is reserved
    val budget = math.max(0, limits.contextTokenBudget - math.max(0, reserveTokens))
    val pre    = extraGaps.result()

    def tokens(gs: List[GraphEvidence], ss: List[SemanticEvidence], all: List[Gap], lim: Int) =
      estimateTokens(
        RagBundle.content(
          plan.planId,
          identities,
          gs,
          ss,
          RagBundle.promptGaps(all, lim),
          run.runId.value,
          run.metricVersion
        )
      )

    // Measures exactly what promptJson will send: the final gaps (including the drops and derived
    // gaps this very bundle records), bounded as the prompt bounds them.
    @annotation.tailrec
    def fit(
        fs: List[Fact],
        ds: List[SemanticDescription],
        drops: List[Gap]
    ): (List[GraphEvidence], List[SemanticEvidence], List[Gap], Int) =
      val (gs, ss) = number(fs, ds)
      val all      = (gaps ++ pre ++ drops ++ droppedDerived(fs, gs)).distinct
      if tokens(gs, ss, all, RagBundle.MaxPromptGaps) <= budget then
        (gs, ss, all, RagBundle.MaxPromptGaps)
      else if ds.nonEmpty then
        fit(
          fs,
          ds.init,
          drops :+ Gap(
            "context_budget",
            s"semantic description ${ds.last.key} dropped to fit the token budget"
          )
        )
      else if fs.nonEmpty then
        val worst = fs.zipWithIndex.maxBy((f, i) => (f.priority, i))
        fit(
          fs.patch(worst._2, Nil, 1),
          ds,
          drops :+ Gap(
            "context_budget",
            s"fact ${worst._1.attribute} of ${worst._1.subjects.mkString("+")} dropped to fit the token budget"
          )
        )
      else (gs, ss, all, 0) // nothing left to drop: the prompt carries only the gap summary

    val (gs, ss, allGaps, gapLimit) = fit(bounded, sem, Nil)
    val body                        = RagBundle.content(
      plan.planId,
      identities,
      gs,
      ss,
      allGaps,
      run.runId.value,
      run.metricVersion
    )
    RagBundle(
      "bundle:" + Hashing.sha256Hex(ujson.write(body)),
      plan.planId,
      identities,
      gs,
      ss,
      allGaps,
      run.runId.value,
      run.metricVersion,
      provenance,
      gapLimit
    )
