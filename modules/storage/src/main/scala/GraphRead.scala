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
  *
  * Run stamps (Phase 11b C-F1): every template returns the `loadRunId` property of EVERY edge and
  * vertex variable it binds, under the result columns listed in `runStamps` (see
  * [[GraphRunStamps]]). The loader only upserts, so elements of earlier graph runs stay in Neptune;
  * a reader refuses a row unless every stamp column equals the run it serves.
  */
enum QueryTemplate(val text: String, val params: Set[String], val runStamps: List[String]):
  case ResearcherById
      extends QueryTemplate(
        "MATCH (r:Researcher) WHERE id(r) = $researcherId " +
          "RETURN r AS researcher, r.loadRunId AS researcherLoadRunId LIMIT $limit",
        Set("researcherId"),
        List("researcherLoadRunId")
      )
  case WorkById
      extends QueryTemplate(
        "MATCH (w:Work) WHERE id(w) = $workId " +
          "RETURN w AS work, w.loadRunId AS workLoadRunId LIMIT $limit",
        Set("workId"),
        List("workLoadRunId")
      )
  case CoauthorsOf
      extends QueryTemplate(
        "MATCH (r:Researcher)-[e:COAUTHORED_WITH]-(c:Researcher) WHERE id(r) = $researcherId " +
          "RETURN id(c) AS coauthorId, id(e) AS edgeId, e.window AS window, " +
          "e.jointPublicationCount AS jointPublicationCount, " +
          "e.firstCollaborationYear AS firstCollaborationYear, " +
          "e.lastCollaborationYear AS lastCollaborationYear, e.evidenceWorkIds AS evidenceWorkIds, " +
          "e.loadRunId AS edgeLoadRunId, r.loadRunId AS researcherLoadRunId, " +
          "c.loadRunId AS coauthorLoadRunId " +
          "ORDER BY edgeId LIMIT $limit",
        Set("researcherId"),
        List("edgeLoadRunId", "researcherLoadRunId", "coauthorLoadRunId")
      )
  case CoauthorsInWindow
      extends QueryTemplate(
        "MATCH (r:Researcher)-[e:COAUTHORED_WITH]-(c:Researcher) " +
          "WHERE id(r) = $researcherId AND e.window = $window " +
          "RETURN id(c) AS coauthorId, id(e) AS edgeId, e.window AS window, " +
          "e.jointPublicationCount AS jointPublicationCount, " +
          "e.firstCollaborationYear AS firstCollaborationYear, " +
          "e.lastCollaborationYear AS lastCollaborationYear, e.evidenceWorkIds AS evidenceWorkIds, " +
          "e.loadRunId AS edgeLoadRunId, r.loadRunId AS researcherLoadRunId, " +
          "c.loadRunId AS coauthorLoadRunId " +
          "ORDER BY edgeId LIMIT $limit",
        Set("researcherId", "window"),
        List("edgeLoadRunId", "researcherLoadRunId", "coauthorLoadRunId")
      )
  case CoauthorEdgeById
      extends QueryTemplate(
        "MATCH (a:Researcher)-[e:COAUTHORED_WITH]->(b:Researcher) WHERE id(e) = $edgeId " +
          "RETURN id(a) AS a, id(b) AS b, id(e) AS edgeId, e.window AS window, " +
          "e.jointPublicationCount AS jointPublicationCount, e.evidenceWorkIds AS evidenceWorkIds, " +
          "e.loadRunId AS edgeLoadRunId, a.loadRunId AS aLoadRunId, b.loadRunId AS bLoadRunId " +
          "LIMIT $limit",
        Set("edgeId"),
        List("edgeLoadRunId", "aLoadRunId", "bLoadRunId")
      )
  case WorksOf
      extends QueryTemplate(
        "MATCH (r:Researcher)-[e:AUTHORED]->(w:Work) WHERE id(r) = $researcherId " +
          "RETURN id(w) AS workId, w.title AS title, w.year AS year, id(e) AS edgeId, " +
          "e.loadRunId AS edgeLoadRunId, r.loadRunId AS researcherLoadRunId, " +
          "w.loadRunId AS workLoadRunId " +
          "ORDER BY workId LIMIT $limit",
        Set("researcherId"),
        List("edgeLoadRunId", "researcherLoadRunId", "workLoadRunId")
      )
  case AuthorsOfWork
      extends QueryTemplate(
        "MATCH (r:Researcher)-[e:AUTHORED]->(w:Work) WHERE id(w) = $workId " +
          "RETURN id(r) AS researcherId, e.position AS position, id(e) AS edgeId, " +
          "e.loadRunId AS edgeLoadRunId, r.loadRunId AS researcherLoadRunId, " +
          "w.loadRunId AS workLoadRunId " +
          "ORDER BY position LIMIT $limit",
        Set("workId"),
        List("edgeLoadRunId", "researcherLoadRunId", "workLoadRunId")
      )
  case VenueOfWork
      extends QueryTemplate(
        "MATCH (w:Work)-[e:PUBLISHED_IN]->(v:Venue) WHERE id(w) = $workId " +
          "RETURN id(v) AS venueId, v.name AS name, id(e) AS edgeId, " +
          "e.loadRunId AS edgeLoadRunId, w.loadRunId AS workLoadRunId, " +
          "v.loadRunId AS venueLoadRunId LIMIT $limit",
        Set("workId"),
        List("edgeLoadRunId", "workLoadRunId", "venueLoadRunId")
      )
  case AffiliationsOf
      extends QueryTemplate(
        "MATCH (r:Researcher)-[e:AFFILIATED_WITH]->(i:Institution) WHERE id(r) = $researcherId " +
          "RETURN id(i) AS institutionId, i.name AS name, id(e) AS edgeId, " +
          "e.loadRunId AS edgeLoadRunId, r.loadRunId AS researcherLoadRunId, " +
          "i.loadRunId AS institutionLoadRunId " +
          "ORDER BY institutionId LIMIT $limit",
        Set("researcherId"),
        List("edgeLoadRunId", "researcherLoadRunId", "institutionLoadRunId")
      )

  /** Researcher vertices by `normalizedName` ([[ResearcherName]]; the caller normalizes with
    * `Names.normalize`, see [[ResearcherNames.lookup]]). The name travels only as the
    * `$normalizedName` parameter. Stamps: the vertex `loadRunId` and the property stamp
    * `normalizedName__loadRunId`, so a name surviving from an earlier run is foreign.
    */
  case ResearcherByNormalizedName
      extends QueryTemplate(
        "MATCH (r:Researcher) WHERE r.normalizedName = $normalizedName " +
          "RETURN id(r) AS researcherId, r.displayName AS displayName, " +
          "r.normalizedName AS normalizedName, r.nameVariants AS nameVariants, " +
          "r.loadRunId AS researcherLoadRunId, " +
          "r.normalizedName__loadRunId AS normalizedNameLoadRunId " +
          "ORDER BY researcherId LIMIT $limit",
        Set("normalizedName"),
        List("researcherLoadRunId", "normalizedNameLoadRunId")
      )

object QueryTemplate:
  val LimitParam = "limit"

  /** Fails class initialization if any template contains a write clause. */
  val checked: List[QueryTemplate] =
    values.toList.map { t =>
      WriteClauseGuard.check(t.text).fold(e => throw new IllegalStateException(s"$t: $e"), _ => t)
    }

/** Read-side run-stamp rules (Phase 11b C-F1, C-F2). Storage makes staleness detectable on read; it
  * never deletes. Every rule fails closed: a missing, null, blank or non-string stamp is foreign.
  *
  *   - Row rule: a row of template `t` is from run `X` only when every column in `t.runStamps` is
  *     the string `X` ([[foreignStamps]] is empty).
  *   - Property rule: a vertex-property value `P` written by the Neptune planner from a
  *     `vertex_properties` table (per window `<column>__w<start>_<end>`, otherwise `<column>`) is
  *     from run `X` only when the property `P__loadRunId` ([[propertyStamp]]) is `X`. The vertex
  *     `loadRunId` says nothing about such a value. The planner writes `P__loadRunId` in the same
  *     CSV row as `P`, and only when `P` is non-empty in that run, so a value that is null or
  *     missing in run `X` never carries stamp `X`, whatever the loader does with empty fields.
  */
object GraphRunStamps:
  val PropertySuffix: String = "__" + NeptunePlanner.RunIdProperty

  def propertyStamp(property: String): String = property + PropertySuffix

  private def str(v: Option[ujson.Value]): Option[String] =
    v.collect { case ujson.Str(s) if s.trim.nonEmpty => s }

  /** The stamp columns of `row` that are not exactly `runId` (empty: the row is from `runId`). */
  def foreignStamps(template: QueryTemplate, row: ujson.Obj, runId: String): List[String] =
    template.runStamps.filterNot(c => str(row.value.get(c)).contains(runId))

  /** The value of vertex property `property` for run `runId`, from the vertex property map.
    *   - Right(Some(v)): stamped `runId` and stored;
    *   - Right(None): no value survives at all (not stored);
    *   - Left(reason): a value survives that is not stamped `runId` (stale), or a stamp `runId`
    *     without a value (inconsistent). Never use the value; treat it as not stored in `runId`.
    */
  def currentProperty(
      props: Map[String, ujson.Value],
      property: String,
      runId: String
  ): Either[String, Option[ujson.Value]] =
    val stamp = str(props.get(propertyStamp(property)))
    val value = props.get(property).filterNot(_ == ujson.Null)
    (stamp.contains(runId), value) match
      case (true, Some(v))  => Right(Some(v))
      case (true, None)     => Left(s"$property is stamped $runId but has no value")
      case (false, None)    => Right(None)
      case (false, Some(_)) =>
        Left(s"$property is from run ${stamp.getOrElse("<unstamped>")}, not $runId (stale)")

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

/** Result rows of one read plus how many raw result rows were not JSON objects (dropped). */
final case class GraphRows(rows: List[ujson.Obj], nonObject: Int)

/** Runtime read-only graph access (separate from [[GraphBulkLoader]]). */
trait GraphReader:
  def read(
      template: QueryTemplate,
      params: Map[String, ParamValue]
  ): Either[StoreFailure, List[ujson.Obj]]

  /** Like [[read]], and also counts the result rows that were not JSON objects, which `read` drops.
    * The default reports 0; a reader that sees the raw results ([[ReadOnlyGraphReader]]) overrides
    * it, so callers can count those rows as invalid instead of losing them silently.
    */
  def readCounted(
      template: QueryTemplate,
      params: Map[String, ParamValue]
  ): Either[StoreFailure, GraphRows] =
    read(template, params).map(GraphRows(_, 0))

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
    readCounted(template, params).map(_.rows)

  /** The JSON object rows of the result, at most `resultRowLimit` of them (non-object rows never
    * take a slot, so a cut result still has exactly `resultRowLimit` rows); every non-object row of
    * the whole result is dropped and counted in [[GraphRows.nonObject]].
    */
  override def readCounted(
      template: QueryTemplate,
      params: Map[String, ParamValue]
  ): Either[StoreFailure, GraphRows] =
    for
      q    <- WriteClauseGuard.check(template.text).left.map(StoreFailure.Fatal(_))
      json <- parametersJson(template, params)
      res  <- retry.run(port.execute(q, json))
      rows <- res match
        case ujson.Arr(xs) =>
          val objs = xs.toList.collect { case o: ujson.Obj => o }
          Right(GraphRows(objs.take(neptune.resultRowLimit), xs.size - objs.size))
        case other =>
          Left(
            StoreFailure.Fatal(s"unexpected openCypher results: ${other.getClass.getSimpleName}")
          )
    yield rows

/** One researcher vertex found by normalized name (storage-level; rag maps it to its own directory
  * entry). `nameVariants` is the JSON-array string property decoded; an undecodable value is
  * reported in [[ResearcherNameLookup.invalid]] and the row is dropped.
  */
final case class ResearcherNameRow(
    researcherId: String,
    displayName: Option[String],
    normalizedName: String,
    nameVariants: List[String]
)

/** Rows of run `runId`, plus how many rows were dropped as stale (a stamp column is not `runId`) or
  * invalid (a result row that is not a JSON object, missing ID, mismatching name, undecodable
  * variants).
  */
final case class ResearcherNameLookup(rows: List[ResearcherNameRow], stale: Int, invalid: Int)

object ResearcherNames:
  /** Bound on the asked name (characters, after normalization). */
  val MaxNameLength: Int = 512

  /** Normalizes `name` with `Names.normalize`, reads [[QueryTemplate.ResearcherByNormalizedName]]
    * (row limit from config, via the reader) and keeps only rows whose every stamp column is
    * `runId` ([[GraphRunStamps.foreignStamps]]).
    */
  def lookup(
      reader: GraphReader,
      name: String,
      runId: String
  ): Either[StoreFailure, ResearcherNameLookup] =
    val n = Option(name).map(scholarchain.core.Names.normalize).getOrElse("")
    if n.isEmpty then Left(StoreFailure.Fatal("researcher name is blank"))
    else if n.length > MaxNameLength then
      Left(StoreFailure.Fatal(s"researcher name longer than $MaxNameLength characters"))
    else if runId == null || runId.isBlank then Left(StoreFailure.Fatal("run ID is blank"))
    else
      val t = QueryTemplate.ResearcherByNormalizedName
      reader.readCounted(t, Map("normalizedName" -> ParamValue.Text(n))).map { got =>
        val (current, stale) =
          got.rows.partition(GraphRunStamps.foreignStamps(t, _, runId).isEmpty)
        val parsed = current.map(row(_, n))
        ResearcherNameLookup(parsed.flatten, stale.size, parsed.count(_.isEmpty) + got.nonObject)
      }

  private def str(o: ujson.Obj, k: String): Option[String] =
    o.value.get(k).collect { case ujson.Str(s) => s }

  private def row(o: ujson.Obj, asked: String): Option[ResearcherNameRow] =
    val variants: Option[List[String]] = o.value.get("nameVariants") match
      case None | Some(ujson.Null) => Some(Nil)
      case Some(ujson.Str(s))      =>
        try
          ujson.read(s) match
            case ujson.Arr(xs) if xs.forall(_.isInstanceOf[ujson.Str]) => Some(xs.map(_.str).toList)
            case _                                                     => None
        catch case scala.util.control.NonFatal(_) => None
      case _ => None
    for
      id <- str(o, "researcherId").filter(_.nonEmpty)
      nn <- str(o, "normalizedName").filter(_ == asked)
      vs <- variants
    yield ResearcherNameRow(id, str(o, "displayName"), nn, vs)
