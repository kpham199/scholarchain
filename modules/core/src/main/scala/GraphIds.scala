package scholarchain.core

import scholarchain.core.Ids.*
import upickle.default.*

/** Text label of a [[TimeWindow]]: `<startYear>-<endYear>`, for example `2020-2021`. This is the
  * value of the `window` column of every exported window table and the window part of a
  * [[GraphIds.SummaryId]]. Years are 1000..9999, so the label always has 9 characters and
  * `of(parse(s)) == s` for every valid label.
  */
object WindowLabel:
  private val Pattern = "([0-9]{4})-([0-9]{4})".r

  def of(w: TimeWindow): String = s"${w.startYear}-${w.endYear}"

  def parse(s: String): Either[List[ValidationError], TimeWindow] = s match
    case null =>
      Left(List(ValidationError("window", ValidationCode.InvalidTimeWindow, "null")))
    case Pattern(a, b) =>
      val w = TimeWindow(a.toInt, b.toInt)
      Validation.timeWindow("window", w) match
        case Nil => Right(w)
        case es  => Left(es)
    case _ =>
      Left(
        List(
          ValidationError(
            "window",
            ValidationCode.InvalidTimeWindow,
            s"expected <startYear>-<endYear>, got $s"
          )
        )
      )

/** Kind of an exported summary. Wire names are frozen. */
enum SummaryKind(val wire: String):
  case Researcher extends SummaryKind("researcher")
  case Community  extends SummaryKind("community")
  case Path       extends SummaryKind("path")
object SummaryKind:
  given ReadWriter[SummaryKind] = enumRW("SummaryKind", SummaryKind.values, _.wire)

/** Closed set of evidence ID kinds. Each kind owns one ID prefix (the text before the first `:`);
  * the prefixes are pairwise distinct, so the prefix alone selects the kind. Wire names and
  * prefixes are frozen. Adding a kind is additive; changing or removing one is a breaking change.
  */
enum EvidenceKind(val wire: String, val prefix: String):
  case Researcher   extends EvidenceKind("researcher", "rid")
  case Work         extends EvidenceKind("work", "work")
  case Mention      extends EvidenceKind("mention", "mref")
  case CoauthorEdge extends EvidenceKind("coauthor_edge", "cae")
  case GraphEdge    extends EvidenceKind("graph_edge", "gre")
  case Chunk        extends EvidenceKind("chunk", "chk")
  case Component    extends EvidenceKind("component", "cc")
  case Community    extends EvidenceKind("community", "com")
  case Path         extends EvidenceKind("path", "pth")
  case Summary      extends EvidenceKind("summary", "sum")
  case Venue        extends EvidenceKind("venue", "venue")
  case Institution  extends EvidenceKind("institution", "inst")
  case Topic        extends EvidenceKind("topic", "topic")
object EvidenceKind:
  given ReadWriter[EvidenceKind] = enumRW("EvidenceKind", EvidenceKind.values, _.wire)

/** A parsed evidence ID. `id` is the full prefixed ID string and `kind` is derived from its prefix
  * by [[GraphIds.EvidenceId.parse]].
  *
  * Representation choice: evidence IDs are prefixed strings, not `{kind, id}` objects. Every core
  * ID already carries a distinct prefix, the existing contracts (`GraphEdge.evidenceIds`,
  * `AnswerClaim`, the Parquet `evidenceIds` column) hold plain strings, and a flat `array<string>`
  * maps directly onto DynamoDB lists and S3 Vectors metadata. One core parser recovers the kind, so
  * no second field can disagree with the ID. The wire form of an [[EvidenceRef]] is therefore the
  * bare ID string.
  */
final case class EvidenceRef(kind: EvidenceKind, id: String)
object EvidenceRef:
  /** Wire form: the bare ID string. JSON `null` is rejected ([[Ids.strictStringRW]]). */
  given ReadWriter[EvidenceRef] =
    Ids.strictStringRW[EvidenceRef](GraphIds.EvidenceId.parse, _.id)

/** Stable IDs of graph-analytics outputs (Phase 6 exports) and the evidence-ID parser.
  *
  * Formulas (H = [[Hashing.digestParts]]):
  *   - ComponentId: `cc:` + the smallest member [[ResearcherId]] of the connected component by
  *     [[IdOrder]].
  *   - CommunityId: `com:` + the smallest member [[ResearcherId]] of the community by [[IdOrder]].
  *   - PathId: `pth:` + H("scholarchain-path-v1", node 1, ..., node n), the researcher IDs of the
  *     path in traversal order from source to destination, n >= 2, no repeated node. The order is
  *     not canonicalized: the reverse path has a different ID.
  *   - SummaryId: `sum:<kind>:<window label>:<entity ID>`, kind in {researcher, community, path};
  *     the entity ID is a ResearcherId, CommunityId or PathId respectively, and the window label is
  *     [[WindowLabel]].
  *
  * Uniqueness scope: component, community and path IDs are unique only WITHIN one window. The same
  * ID can appear in several windows (the same smallest member, or the same node sequence), with
  * different members or attributes. Any store keyed by them must add the window to the key. Summary
  * IDs and coauthor edge IDs ([[CoauthorEdgeId]]) already include the window and are unique across
  * windows.
  */
object GraphIds:

  private def bad(path: String, msg: String): Left[List[ValidationError], Nothing] =
    Left(List(ValidationError(path, ValidationCode.MalformedId, msg)))

  private def rw[T](
      parse: String => Either[List[ValidationError], T],
      show: T => String
  ): ReadWriter[T] = Ids.strictStringRW(parse, show)

  private val Hex64 = "[0-9a-f]{64}"

  private def ridString(r: ResearcherId): String = r.value

  private def anchoredErrors(prefix: String, s: String, what: String): List[ValidationError] =
    if s == null || !s.startsWith(prefix) || ResearcherId.parse(s.drop(prefix.length)).isLeft
    then
      List(
        ValidationError(what, ValidationCode.MalformedId, s"expected $prefix<researcherId>, got $s")
      )
    else Nil

  private def anchorOf(prefix: String, s: String): ResearcherId =
    ResearcherId.parse(s.drop(prefix.length)).fold(es => throw new ContractViolation(es), identity)

  // ---------------- ComponentId ----------------
  /** Connected component in one window. Unique only within that window. */
  opaque type ComponentId = String
  object ComponentId:
    val Prefix: String = "cc:"

    extension (id: ComponentId)
      def value: String        = id
      def anchor: ResearcherId = anchorOf(Prefix, id)

    def parse(s: String): Either[List[ValidationError], ComponentId] =
      anchoredErrors(Prefix, s, "componentId") match
        case Nil => Right(s)
        case es  => Left(es)

    /** `smallestMember` must be the smallest member of the component by [[IdOrder]]. */
    def of(smallestMember: ResearcherId): ComponentId = Prefix + ridString(smallestMember)

    given ReadWriter[ComponentId] = rw(parse, identity)
    given Ordering[ComponentId]   = IdOrder

  // ---------------- CommunityId ----------------
  /** Community (label propagation) in one window. Unique only within that window. */
  opaque type CommunityId = String
  object CommunityId:
    val Prefix: String = "com:"

    extension (id: CommunityId)
      def value: String        = id
      def anchor: ResearcherId = anchorOf(Prefix, id)

    def parse(s: String): Either[List[ValidationError], CommunityId] =
      anchoredErrors(Prefix, s, "communityId") match
        case Nil => Right(s)
        case es  => Left(es)

    /** `smallestMember` must be the smallest member of the community by [[IdOrder]]. */
    def of(smallestMember: ResearcherId): CommunityId = Prefix + ridString(smallestMember)

    given ReadWriter[CommunityId] = rw(parse, identity)
    given Ordering[CommunityId]   = IdOrder

  // ---------------- PathId ----------------
  /** Researcher path in one window. Unique only within that window. */
  opaque type PathId = String
  object PathId:
    val Prefix: String = "pth:"

    extension (id: PathId) def value: String = id

    def parse(s: String): Either[List[ValidationError], PathId] =
      if s != null && s.startsWith(Prefix) && s.drop(Prefix.length).matches(Hex64) then Right(s)
      else bad("pathId", s"expected pth:<64 lower-case hex>, got $s")

    def of(nodes: Seq[ResearcherId]): Either[List[ValidationError], PathId] =
      val ns = nodes.map(ridString)
      if ns.size < 2 then
        Left(
          List(
            ValidationError("nodes", ValidationCode.InvalidValue, "a path needs at least 2 nodes")
          )
        )
      else if ns.distinct.size != ns.size then
        Left(
          List(ValidationError("nodes", ValidationCode.InvalidValue, "a path repeats a node"))
        )
      else Right(Prefix + Hashing.digestParts(Seq("scholarchain-path-v1") ++ ns))

    given ReadWriter[PathId] = rw(parse, identity)
    given Ordering[PathId]   = IdOrder

  // ---------------- SummaryId ----------------
  /** Summary of one entity in one window. Includes the window, so it is unique across windows. */
  opaque type SummaryId = String
  object SummaryId:
    val Prefix: String = "sum:"

    extension (id: SummaryId)
      def value: String      = id
      def kind: SummaryKind  = SummaryKind.values.find(_.wire == id.split(":", 4)(1)).get
      def window: TimeWindow = WindowLabel.parse(id.split(":", 4)(2)).toOption.get
      def entityId: String   = id.split(":", 4)(3)

    private def entityErrors(k: SummaryKind, e: String): List[ValidationError] = k match
      case SummaryKind.Researcher => ResearcherId.parse(e).left.getOrElse(Nil)
      case SummaryKind.Community  => CommunityId.parse(e).left.getOrElse(Nil)
      case SummaryKind.Path       => PathId.parse(e).left.getOrElse(Nil)

    def parse(s: String): Either[List[ValidationError], SummaryId] =
      if s == null then bad("summaryId", "null")
      else
        s.split(":", 4) match
          case Array("sum", k, w, e) =>
            SummaryKind.values.find(_.wire == k) match
              case None     => bad("summaryId", s"unknown summary kind in $s")
              case Some(sk) =>
                val errs = WindowLabel.parse(w).left.getOrElse(Nil) ++ entityErrors(sk, e) ++
                  Validation.token("summaryId", s)
                if errs.isEmpty then Right(s) else Left(errs)
          case _ => bad("summaryId", s"expected sum:<kind>:<window>:<entityId>, got $s")

    def of(
        summaryKind: SummaryKind,
        w: TimeWindow,
        entityId: String
    ): Either[List[ValidationError], SummaryId] =
      parse(s"$Prefix${summaryKind.wire}:${WindowLabel.of(w)}:$entityId")

    given ReadWriter[SummaryId] = rw(parse, identity)
    given Ordering[SummaryId]   = IdOrder

  // ---------------- EvidenceId ----------------
  /** The one parser for evidence IDs. The prefix (text before the first `:`) selects the
    * [[EvidenceKind]]; the rest is validated by that kind's own ID parser. Venue, institution and
    * topic IDs have no typed core ID yet, so for them only the prefix and the token rules are
    * checked. An unknown prefix is rejected with `MalformedId`.
    *
    * Evidence IDs of window-scoped kinds (component, community, path) are interpreted in the window
    * of the row that cites them.
    */
  object EvidenceId:
    private def untyped(s: String, head: String): List[ValidationError] =
      if s.length <= head.length + 1 then
        List(ValidationError("evidenceId", ValidationCode.MalformedId, s"empty ID: $s"))
      else Validation.token("evidenceId", s)

    def parse(s: String): Either[List[ValidationError], EvidenceRef] =
      if s == null then bad("evidenceId", "null")
      else
        val head = s.takeWhile(_ != ':')
        EvidenceKind.values.find(_.prefix == head) match
          case None    => bad("evidenceId", s"unknown evidence ID prefix: $s")
          case Some(k) =>
            val errs = k match
              case EvidenceKind.Researcher   => ResearcherId.parse(s).left.getOrElse(Nil)
              case EvidenceKind.Work         => WorkId.parse(s).left.getOrElse(Nil)
              case EvidenceKind.Mention      => MentionRef.parse(s).left.getOrElse(Nil)
              case EvidenceKind.CoauthorEdge => CoauthorEdgeId.parse(s).left.getOrElse(Nil)
              case EvidenceKind.GraphEdge    => GraphEdgeId.parse(s).left.getOrElse(Nil)
              case EvidenceKind.Chunk        => ChunkId.parse(s).left.getOrElse(Nil)
              case EvidenceKind.Component    => ComponentId.parse(s).left.getOrElse(Nil)
              case EvidenceKind.Community    => CommunityId.parse(s).left.getOrElse(Nil)
              case EvidenceKind.Path         => PathId.parse(s).left.getOrElse(Nil)
              case EvidenceKind.Summary      => SummaryId.parse(s).left.getOrElse(Nil)
              case EvidenceKind.Venue        => untyped(s, head)
              case EvidenceKind.Institution  => untyped(s, head)
              case EvidenceKind.Topic        => untyped(s, head)
            if errs.isEmpty then Right(EvidenceRef(k, s)) else Left(errs)

    def kindOf(s: String): Either[List[ValidationError], EvidenceKind] = parse(s).map(_.kind)

    /** Errors for one evidence ID, reported at `path`. */
    def errors(path: String, s: String): List[ValidationError] =
      parse(s).left.getOrElse(Nil).map(_.copy(path = path))
