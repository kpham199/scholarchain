package scholarchain.core

import upickle.default.*

/** Builds a ReadWriter that uses a stable string wire name; unknown names are rejected. */
private[core] def enumRW[E](name: String, all: Array[E], wire: E => String): ReadWriter[E] =
  readwriter[String].bimap[E](
    wire,
    s =>
      all
        .find(e => wire(e) == s)
        .getOrElse(
          throw new ContractViolation(
            List(ValidationError(name, ValidationCode.InvalidValue, s"unknown $name wire name: $s"))
          )
        )
  )

/** Upstream bibliographic source. Wire names are frozen. */
enum SourceType(val wire: String):
  case Dblp     extends SourceType("dblp")
  case OpenAlex extends SourceType("openalex")
  case Crossref extends SourceType("crossref")
  case Orcid    extends SourceType("orcid")
object SourceType:
  given ReadWriter[SourceType] = enumRW("SourceType", SourceType.values, _.wire)

/** Outcome of an entity-resolution decision. */
enum MatchOutcome(val wire: String):
  case Match    extends MatchOutcome("match")
  case NonMatch extends MatchOutcome("non_match")
  case Review   extends MatchOutcome("review")
object MatchOutcome:
  given ReadWriter[MatchOutcome] = enumRW("MatchOutcome", MatchOutcome.values, _.wire)

/** What an evidence item points at. */
enum EvidenceType(val wire: String):
  case GraphNode extends EvidenceType("graph_node")
  case GraphEdge extends EvidenceType("graph_edge")
  case Document  extends EvidenceType("document")
  case Chunk     extends EvidenceType("chunk")
object EvidenceType:
  given ReadWriter[EvidenceType] = enumRW("EvidenceType", EvidenceType.values, _.wire)

/** Collaboration metrics computed over the coauthorship graph. */
enum CollaborationMetric(val wire: String):
  case Degree         extends CollaborationMetric("degree")
  case WeightedDegree extends CollaborationMetric("weighted_degree")
  case Betweenness    extends CollaborationMetric("betweenness")
  case BridgeScore    extends CollaborationMetric("bridge_score")
object CollaborationMetric:
  given ReadWriter[CollaborationMetric] =
    enumRW("CollaborationMetric", CollaborationMetric.values, _.wire)

/** Steps a query plan may contain. */
enum QueryOperation(val wire: String):
  case LookupResearcher  extends QueryOperation("lookup_researcher")
  case FindCoauthors     extends QueryOperation("find_coauthors")
  case FindBridges       extends QueryOperation("find_bridges")
  case RankCollaborators extends QueryOperation("rank_collaborators")
  case ExplainPath       extends QueryOperation("explain_path")
  case RetrieveDocuments extends QueryOperation("retrieve_documents")
object QueryOperation:
  given ReadWriter[QueryOperation] = enumRW("QueryOperation", QueryOperation.values, _.wire)

/** Claim verification state. A claim without evidence is `Unsupported`, never `Supported`. */
enum VerificationStatus(val wire: String):
  case Supported          extends VerificationStatus("supported")
  case PartiallySupported extends VerificationStatus("partially_supported")
  case Unsupported        extends VerificationStatus("unsupported")
object VerificationStatus:
  given ReadWriter[VerificationStatus] =
    enumRW("VerificationStatus", VerificationStatus.values, _.wire)
