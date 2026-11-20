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

/** Why a Hadoop job rejected an input record. Wire names are frozen. */
enum RejectReason(val wire: String):
  case MalformedInput        extends RejectReason("malformed_input")
  case UnsupportedRecordType extends RejectReason("unsupported_record_type")
  case MissingRequiredField  extends RejectReason("missing_required_field")
  case InvalidValue          extends RejectReason("invalid_value")
  case SchemaFailure         extends RejectReason("schema_failure")
  case MissingKey            extends RejectReason("missing_key")
  case DuplicateConflict     extends RejectReason("duplicate_conflict")
  case RecordTooLarge        extends RejectReason("record_too_large")
object RejectReason:
  given ReadWriter[RejectReason] = enumRW("RejectReason", RejectReason.values, _.wire)

/** External identifier schemes handled by [[ExternalIds]]. Wire names are frozen. */
enum IdScheme(val wire: String):
  case Doi                 extends IdScheme("doi")
  case Arxiv               extends IdScheme("arxiv")
  case Orcid               extends IdScheme("orcid")
  case OpenAlexWork        extends IdScheme("openalex_work")
  case OpenAlexAuthor      extends IdScheme("openalex_author")
  case OpenAlexInstitution extends IdScheme("openalex_institution")
  case SemanticScholar     extends IdScheme("semantic_scholar")
  case DblpKey             extends IdScheme("dblp_key")
  case Ror                 extends IdScheme("ror")
  case Issn                extends IdScheme("issn")
  case Mag                 extends IdScheme("mag")
object IdScheme:
  given ReadWriter[IdScheme] = enumRW("IdScheme", IdScheme.values, _.wire)

/** What kind of entity an external identifier points at. Wire names are frozen. */
enum EntityKind(val wire: String):
  case Work        extends EntityKind("work")
  case Mention     extends EntityKind("mention")
  case Institution extends EntityKind("institution")
  case Venue       extends EntityKind("venue")
object EntityKind:
  given ReadWriter[EntityKind] = enumRW("EntityKind", EntityKind.values, _.wire)

/** Relation of the ORCID iDs of two mentions. Wire names are frozen. */
enum OrcidRelation(val wire: String):
  case BothEqual   extends OrcidRelation("both_equal")
  case BothDiffer  extends OrcidRelation("both_differ")
  case OneMissing  extends OrcidRelation("one_missing")
  case BothMissing extends OrcidRelation("both_missing")
object OrcidRelation:
  given ReadWriter[OrcidRelation] = enumRW("OrcidRelation", OrcidRelation.values, _.wire)

/** Kind of an enrichment link. Wire names are frozen. `work_cites` is deliberately not defined yet.
  */
enum LinkType(val wire: String):
  case WorkTopic          extends LinkType("work_topic")
  case MentionInstitution extends LinkType("mention_institution")
object LinkType:
  given ReadWriter[LinkType] = enumRW("LinkType", LinkType.values, _.wire)

/** Final outcome of a Phase 5 resolution decision. Wire names are frozen. */
enum ResolutionOutcome(val wire: String):
  case Accepted   extends ResolutionOutcome("accepted")
  case Rejected   extends ResolutionOutcome("rejected")
  case Unresolved extends ResolutionOutcome("unresolved")
  case Conflict   extends ResolutionOutcome("conflict")
object ResolutionOutcome:
  given ReadWriter[ResolutionOutcome] =
    enumRW("ResolutionOutcome", ResolutionOutcome.values, _.wire)

/** Which stage of the resolution cascade produced a decision. Wire names are frozen. */
enum ResolutionPath(val wire: String):
  case ExactId                    extends ResolutionPath("exact_id")
  case DeterministicBibliographic extends ResolutionPath("deterministic_bibliographic")
  case Probabilistic              extends ResolutionPath("probabilistic")
  case LlmAdjudicated             extends ResolutionPath("llm_adjudicated")
object ResolutionPath:
  given ReadWriter[ResolutionPath] = enumRW("ResolutionPath", ResolutionPath.values, _.wire)

/** Verdict recorded in an [[AdjudicationTrace]]. Wire names are frozen. */
enum AdjudicationVerdict(val wire: String):
  case Accept  extends AdjudicationVerdict("accept")
  case Reject  extends AdjudicationVerdict("reject")
  case Abstain extends AdjudicationVerdict("abstain")
object AdjudicationVerdict:
  given ReadWriter[AdjudicationVerdict] =
    enumRW("AdjudicationVerdict", AdjudicationVerdict.values, _.wire)
