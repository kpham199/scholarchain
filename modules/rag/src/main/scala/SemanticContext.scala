package scholarchain.rag

import scholarchain.core.*
import scholarchain.core.GraphIds.*

/** A deterministic graph value with the IDs it rests on. `value = None` states that the data does
  * not contain the value; it is serialized as JSON `null`, never guessed.
  */
final case class GraphFact(
    subjectId: String,
    attribute: String,
    value: Option[String],
    window: Option[String],
    evidenceIds: List[String],
    retrievalStep: String
)

object GraphFact:
  /** The facts of a rendered document: one per field, with the document's subject and window.
    * Derived fields (counts rag computes from the rows it was given) are not graph facts and are
    * left out (F5); they stay, labelled as derived, in the document text.
    */
  def fromDoc(d: RenderedDoc, retrievalStep: String): List[GraphFact] =
    d.fields
      .filterNot(_.derived)
      .map(f =>
        GraphFact(
          d.entityId,
          f.attribute,
          f.value,
          d.window,
          f.evidenceIds.distinct.sorted(using IdOrder),
          retrievalStep
        )
      )

/** Description text found by semantic retrieval. `text` is UNTRUSTED data: it is quoted, never
  * interpreted, and it is not evidence by itself; its `evidenceIds` point to the graph.
  *
  * `evidenceIds` is the bounded selection carried in vector metadata; `evidenceTotal` is the size
  * of the full list, which is in the S3 record at `evidenceRef`. `provenance` is the record's
  * provenance: input run and dataset version, template ID, version and parameters (or chunk policy
  * and its parameters), the permission basis, the embedding model, and the planning run (F3).
  */
final case class SemanticDescription(
    key: String,
    kind: DocKind,
    entityId: String,
    window: Option[String],
    text: String,
    textSha256: String,
    evidenceIds: List[String],
    retrievalStep: String,
    distance: Option[Double],
    template: String,
    runId: String,
    evidenceTotal: Int,
    evidenceRef: String,
    provenance: Map[String, String]
)

/** The compact context handed to the synthesis agent: graph facts and semantic descriptions in two
  * separate arrays, plus provenance (models, template versions, retrieval parameters).
  *
  * Wire format (JSON, keys in this order, arrays in a fixed order):
  * {{{
  * {"format":"scholarchain-semantic-context-v1",
  *  "graphFacts":[{"id":"F1","subject":..,"attribute":..,"value":..|null,"window":..|null,
  *                 "evidence":[..],"step":..}, ...],
  *  "semanticDescriptions":[{"id":"D1","untrusted":true,"key":..,"kind":..,"entity":..,
  *                 "window":..|null,"evidence":[..],"evidenceTotal":..,"evidenceRef":..,
  *                 "step":..,"distance":..|null,"template":..,"runId":..,"textSha256":..,
  *                 "provenance":{..sorted..},"text":..}, ...],
  *  "provenance":{..sorted by key..}}
  * }}}
  * Facts are sorted by (subject, window, attribute, step, value, evidence) and descriptions by
  * (step, key, textSha256): total orders, because two facts with the same (subject, window,
  * attribute, step) or two descriptions with the same (step, key) that differ in anything else are
  * refused as a conflict (F6). Text is a JSON string, so no description content can add a fact, a
  * key or a provenance entry.
  */
final case class SemanticContext(
    facts: List[GraphFact],
    descriptions: List[SemanticDescription],
    provenance: Map[String, String]
):
  def toJson: String =
    def opt(o: Option[String]): ujson.Value = o.fold(ujson.Null)(ujson.Str(_))
    def ids(xs: List[String]): ujson.Value  = ujson.Arr.from(xs.map(ujson.Str(_)))
    def sorted(m: Map[String, String])      =
      ujson.Obj.from(m.toSeq.sortBy(_._1).map((k, v) => k -> ujson.Str(v)))
    val fs = facts.zipWithIndex.map { (f, i) =>
      ujson.Obj(
        "id"        -> s"F${i + 1}",
        "subject"   -> f.subjectId,
        "attribute" -> f.attribute,
        "value"     -> opt(f.value),
        "window"    -> opt(f.window),
        "evidence"  -> ids(f.evidenceIds),
        "step"      -> f.retrievalStep
      )
    }
    val ds = descriptions.zipWithIndex.map { (d, i) =>
      ujson.Obj(
        "id"            -> s"D${i + 1}",
        "untrusted"     -> true,
        "key"           -> d.key,
        "kind"          -> d.kind.wire,
        "entity"        -> d.entityId,
        "window"        -> opt(d.window),
        "evidence"      -> ids(d.evidenceIds),
        "evidenceTotal" -> d.evidenceTotal,
        "evidenceRef"   -> d.evidenceRef,
        "step"          -> d.retrievalStep,
        "distance"      -> d.distance
          .filter(x => !x.isNaN && !x.isInfinite)
          .fold(ujson.Null)(ujson.Num(_)),
        "template"   -> d.template,
        "runId"      -> d.runId,
        "textSha256" -> d.textSha256,
        "provenance" -> sorted(d.provenance),
        "text"       -> d.text
      )
    }
    ujson.write(
      ujson.Obj(
        "format"               -> SemanticContext.Format,
        "graphFacts"           -> ujson.Arr.from(fs),
        "semanticDescriptions" -> ujson.Arr.from(ds),
        "provenance"           -> sorted(provenance)
      )
    )

object SemanticContext:
  val Format = "scholarchain-semantic-context-v1"

  private val factOrder: Ordering[GraphFact] =
    Ordering.by((f: GraphFact) =>
      (
        (f.subjectId, f.window.getOrElse(""), f.attribute),
        (f.retrievalStep, f.value.fold("0")("1" + _), f.evidenceIds.mkString("\u0000"))
      )
    )(using
      Ordering.Tuple2(
        Ordering.Tuple3(IdOrder, Ordering.String, Ordering.String),
        Ordering.Tuple3(Ordering.String, Ordering.String, Ordering.String)
      )
    )

  private val descOrder: Ordering[SemanticDescription] =
    Ordering.by((d: SemanticDescription) => (d.retrievalStep, d.key, d.textSha256))(using
      Ordering.Tuple3(Ordering.String, IdOrder, Ordering.String)
    )

  /** Validates, normalizes and orders. Every fact and description needs at least one parseable
    * evidence ID and a retrieval step; a fact or description without them is refused, not passed on
    * as context. Exact duplicates (after sorting evidence) are merged; conflicting duplicates are
    * refused. Every window must be a valid window label (TE-8), and a description's distance must
    * be absent or a finite number >= 0 (TE-5); `toJson` writes any other distance as `null`, never
    * as the string "NaN".
    */
  def build(
      facts: List[GraphFact],
      descriptions: List[SemanticDescription],
      provenance: Map[String, String]
  ): Either[List[String], SemanticContext] =
    def evidence(what: String, xs: List[String]): List[String] =
      (if xs.isEmpty then List(s"$what has no evidence IDs") else Nil) ++
        xs.flatMap(EvidenceId.errors(s"$what.evidence", _)).map(e => s"${e.path}: ${e.message}")
    // every window must be a valid label, so None and Some("") never tie in the order (TE-8)
    def windowErrors(what: String, w: Option[String]): List[String] =
      w.toList.flatMap(l =>
        WindowLabel.parse(l).left.getOrElse(Nil).map(e => s"$what: window $l: ${e.message}")
      )
    val fs =
      facts.map(f => f.copy(evidenceIds = f.evidenceIds.distinct.sorted(using IdOrder))).distinct
    val ds = descriptions
      .map(d => d.copy(evidenceIds = d.evidenceIds.distinct.sorted(using IdOrder)))
      .distinct
    val conflicts =
      fs.groupBy(f => (f.subjectId, f.window, f.attribute, f.retrievalStep))
        .collect {
          case ((s, w, a, st), g) if g.size > 1 =>
            s"conflicting facts for $s/${w.getOrElse("-")}/$a at $st"
        }
        .toList
        .sorted ++
        ds.groupBy(d => (d.retrievalStep, d.key))
          .collect {
            case ((st, k), g) if g.size > 1 =>
              s"conflicting descriptions for $k at $st"
          }
          .toList
          .sorted
    val errs =
      fs.flatMap(f =>
        evidence(s"fact ${f.subjectId}/${f.attribute}", f.evidenceIds) ++
          Option.when(f.retrievalStep.isBlank)(s"fact ${f.attribute} has no retrieval step") ++
          windowErrors(s"fact ${f.subjectId}/${f.attribute}", f.window)
      ) ++ ds.flatMap(d =>
        evidence(s"description ${d.key}", d.evidenceIds) ++
          Option.when(d.retrievalStep.isBlank)(s"description ${d.key} has no retrieval step") ++
          windowErrors(s"description ${d.key}", d.window) ++
          d.distance
            .filter(x => x.isNaN || x.isInfinite || x < 0)
            .map(x => s"description ${d.key} has distance $x, not a finite number >= 0")
      ) ++ conflicts
    if errs.nonEmpty then Left(errs)
    else Right(SemanticContext(fs.sorted(using factOrder), ds.sorted(using descOrder), provenance))
