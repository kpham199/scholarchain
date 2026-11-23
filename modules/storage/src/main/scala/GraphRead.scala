package scholarchain.storage

import scholarchain.core.NeptuneSettings

/** Lexical guard: a read template must not contain a write or procedure clause. Checked once for
  * every template when [[QueryTemplate]] is initialized and again before every execution.
  */
object WriteClauseGuard:
  private val Forbidden =
    "(?i)\\b(CREATE|MERGE|SET|DELETE|DETACH|REMOVE|CALL|LOAD|FOREACH|DROP)\\b".r

  def violations(query: String): List[String] =
    Forbidden.findAllIn(Option(query).getOrElse("")).map(_.toUpperCase).toList.distinct

  def check(query: String): Either[String, String] =
    violations(query) match
      case Nil => Right(query)
      case vs  => Left(s"write clause in read query: ${vs.mkString(", ")}")

/** Closed set of named, parameterized read-only openCypher templates. Values travel only as
  * openCypher parameters (never interpolated). `$limit` is always supplied by the reader from
  * `storage.neptuneResultRowLimit`, never by the caller.
  */
enum QueryTemplate(val text: String, val params: Set[String]):
  case ResearcherById
      extends QueryTemplate(
        "MATCH (r:Researcher) WHERE id(r) = $researcherId RETURN r AS researcher LIMIT $limit",
        Set("researcherId")
      )
  case WorkById
      extends QueryTemplate(
        "MATCH (w:Work) WHERE id(w) = $workId RETURN w AS work LIMIT $limit",
        Set("workId")
      )
  case CoauthorsOf
      extends QueryTemplate(
        "MATCH (r:Researcher)-[e:COAUTHORED_WITH]-(c:Researcher) WHERE id(r) = $researcherId " +
          "RETURN id(c) AS coauthorId, id(e) AS edgeId, e.window AS window, " +
          "e.jointPublicationCount AS jointPublicationCount, " +
          "e.firstCollaborationYear AS firstCollaborationYear, " +
          "e.lastCollaborationYear AS lastCollaborationYear, e.evidenceWorkIds AS evidenceWorkIds " +
          "ORDER BY edgeId LIMIT $limit",
        Set("researcherId")
      )
  case CoauthorsInWindow
      extends QueryTemplate(
        "MATCH (r:Researcher)-[e:COAUTHORED_WITH]-(c:Researcher) " +
          "WHERE id(r) = $researcherId AND e.window = $window " +
          "RETURN id(c) AS coauthorId, id(e) AS edgeId, e.window AS window, " +
          "e.jointPublicationCount AS jointPublicationCount, " +
          "e.firstCollaborationYear AS firstCollaborationYear, " +
          "e.lastCollaborationYear AS lastCollaborationYear, e.evidenceWorkIds AS evidenceWorkIds " +
          "ORDER BY edgeId LIMIT $limit",
        Set("researcherId", "window")
      )
  case CoauthorEdgeById
      extends QueryTemplate(
        "MATCH (a:Researcher)-[e:COAUTHORED_WITH]->(b:Researcher) WHERE id(e) = $edgeId " +
          "RETURN id(a) AS a, id(b) AS b, id(e) AS edgeId, e.window AS window, " +
          "e.jointPublicationCount AS jointPublicationCount, e.evidenceWorkIds AS evidenceWorkIds " +
          "LIMIT $limit",
        Set("edgeId")
      )
  case WorksOf
      extends QueryTemplate(
        "MATCH (r:Researcher)-[e:AUTHORED]->(w:Work) WHERE id(r) = $researcherId " +
          "RETURN id(w) AS workId, w.title AS title, w.year AS year, id(e) AS edgeId " +
          "ORDER BY workId LIMIT $limit",
        Set("researcherId")
      )
  case AuthorsOfWork
      extends QueryTemplate(
        "MATCH (r:Researcher)-[e:AUTHORED]->(w:Work) WHERE id(w) = $workId " +
          "RETURN id(r) AS researcherId, e.position AS position, id(e) AS edgeId " +
          "ORDER BY position LIMIT $limit",
        Set("workId")
      )
  case VenueOfWork
      extends QueryTemplate(
        "MATCH (w:Work)-[e:PUBLISHED_IN]->(v:Venue) WHERE id(w) = $workId " +
          "RETURN id(v) AS venueId, v.name AS name, id(e) AS edgeId LIMIT $limit",
        Set("workId")
      )
  case AffiliationsOf
      extends QueryTemplate(
        "MATCH (r:Researcher)-[e:AFFILIATED_WITH]->(i:Institution) WHERE id(r) = $researcherId " +
          "RETURN id(i) AS institutionId, i.name AS name, id(e) AS edgeId " +
          "ORDER BY institutionId LIMIT $limit",
        Set("researcherId")
      )

object QueryTemplate:
  val LimitParam = "limit"

  /** Fails class initialization if any template contains a write clause. */
  val checked: List[QueryTemplate] =
    values.toList.map { t =>
      WriteClauseGuard.check(t.text).fold(e => throw new IllegalStateException(s"$t: $e"), _ => t)
    }

/** A parameter value: string or integer only. */
enum ParamValue:
  case Text(v: String)
  case Integer(v: Long)

  def json: ujson.Value = this match
    case Text(v)    => ujson.Str(v)
    case Integer(v) => ujson.Num(v.toDouble)

/** Port: executes one openCypher query with JSON parameters against the reader endpoint and returns
  * the `results` array. Implementations apply the query timeout from config.
  */
trait GraphQueryPort:
  def execute(query: String, parametersJson: String): Either[StoreFailure, ujson.Value]

/** Runtime read-only graph access (separate from [[GraphBulkLoader]]). */
trait GraphReader:
  def read(
      template: QueryTemplate,
      params: Map[String, ParamValue]
  ): Either[StoreFailure, List[ujson.Obj]]

/** The only [[GraphReader]]: closed templates, guard re-check, exact parameter set, `$limit` from
  * config, and results truncated to the same limit.
  */
final class ReadOnlyGraphReader(port: GraphQueryPort, neptune: NeptuneSettings, retry: Retry)
    extends GraphReader:
  QueryTemplate.checked // initialization check of every template

  def parametersJson(
      template: QueryTemplate,
      params: Map[String, ParamValue]
  ): Either[StoreFailure, String] =
    val keys = params.keySet
    if keys.contains(QueryTemplate.LimitParam) then
      Left(StoreFailure.Fatal("the row limit comes from config, not from the caller"))
    else if keys != template.params then
      Left(
        StoreFailure.Fatal(
          s"$template needs parameters ${template.params.toList.sorted.mkString(",")}, got ${keys.toList.sorted.mkString(",")}"
        )
      )
    else
      val obj = ujson.Obj.from(
        params.toSeq.sortBy(_._1).map((k, v) => k -> v.json) :+
          (QueryTemplate.LimitParam -> ujson.Num(neptune.resultRowLimit.toDouble))
      )
      Right(ujson.write(obj))

  def read(
      template: QueryTemplate,
      params: Map[String, ParamValue]
  ): Either[StoreFailure, List[ujson.Obj]] =
    for
      q    <- WriteClauseGuard.check(template.text).left.map(StoreFailure.Fatal(_))
      json <- parametersJson(template, params)
      res  <- retry.run(port.execute(q, json))
      rows <- res match
        case ujson.Arr(xs) =>
          Right(xs.toList.collect { case o: ujson.Obj => o }.take(neptune.resultRowLimit))
        case other =>
          Left(
            StoreFailure.Fatal(s"unexpected openCypher results: ${other.getClass.getSimpleName}")
          )
    yield rows
