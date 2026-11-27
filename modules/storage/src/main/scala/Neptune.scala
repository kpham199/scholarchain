package scholarchain.storage

import java.net.URI
import scholarchain.core.*
import scholarchain.core.GraphIds.*
import scholarchain.core.Ids.*

/** Column names of the Phase 6 Spark exports that the Neptune planner relies on beyond the key
  * roles in the manifest. They mirror `modules/spark` (Export.scala, CoauthorGraph.scala,
  * Pipeline.scala) and are checked against the manifest columns before use; a missing column
  * refuses the table.
  */
object SparkExportColumns:
  val Window         = "window"
  val WindowStart    = "windowStart"
  val WindowEnd      = "windowEnd"
  val Bucket         = "bucket"
  val CoauthorWorks  = "workIds"
  val JointCount     = "jointPublicationCount"
  val FirstYear      = "firstCollaborationYear"
  val LastYear       = "lastCollaborationYear"
  val CoauthoredWith = "COAUTHORED_WITH"

  /** Run parameter (manifest provenance) holding the graph policy version that Spark used in
    * `CoauthorEdgeId.of` (modules/spark Pipeline.scala `graph.policyVersion`).
    */
  val GraphPolicyVersionParam = "graph.policyVersion"

/** Expected endpoint labels (from, to) of every edge label the planner accepts. An edge label not
  * in this table refuses its table; an endpoint that is a vertex of another label is rejected.
  */
object EdgeEndpoints:
  val labels: Map[String, (String, String)] = Map(
    SparkExportColumns.CoauthoredWith -> ("Researcher", "Researcher"),
    "AUTHORED"                        -> ("Researcher", "Work"),
    "PUBLISHED_IN"                    -> ("Work", "Venue"),
    "AFFILIATED_WITH"                 -> ("Researcher", "Institution")
  )

/** Neptune openCypher CSV rendering (bulk-loader format `opencypher`).
  *
  * Vertex files: `:ID,:LABEL,<prop>:<Type>,...`. Edge files: `:ID,:START_ID,:END_ID,:TYPE,...`.
  * Types: String, Long, Int, Double, Bool. Array columns are stored as ONE String property holding
  * a JSON array (a design choice: multi-valued property support in the openCypher loader format is
  * UNVERIFIED, and JSON keeps values containing `;` intact). Null and non-finite doubles are empty
  * fields. Fields are RFC 4180 quoted when they contain `,`, `"`, CR or LF. The header field shapes
  * are UNVERIFIED against current AWS documentation (not retrieved this session).
  */
object NeptuneCsv:
  def typeName(t: ColumnType): String = t match
    case ColumnType.StringType  => "String"
    case ColumnType.LongType    => "Long"
    case ColumnType.IntType     => "Int"
    case ColumnType.DoubleType  => "Double"
    case ColumnType.BooleanType => "Bool"
    case _                      => "String" // arrays: JSON text

  def field(c: Cell): String = c match
    case Cell.Str(v)                            => v
    case Cell.LongV(v)                          => v.toString
    case Cell.IntV(v)                           => v.toString
    case Cell.Dbl(v) if v.isNaN || v.isInfinite => ""
    case Cell.Dbl(v)                            => BigDecimal(v).bigDecimal.toPlainString
    case Cell.Bool(v)                           => v.toString
    case Cell.StrArr(v)                         => ujson.write(ujson.Arr.from(v.map(ujson.Str(_))))
    case Cell.LongArr(v) => ujson.write(ujson.Arr.from(v.map(x => ujson.Num(x.toDouble))))
    case Cell.IntArr(v)  => ujson.write(ujson.Arr.from(v.map(x => ujson.Num(x.toDouble))))
    case Cell.DblArr(v)  => ujson.write(ujson.Arr.from(v.map(ujson.Num(_))))
    case Cell.Null       => ""

  def quote(s: String): String =
    if s.exists(ch => ch == ',' || ch == '"' || ch == '\n' || ch == '\r') then
      "\"" + s.replace("\"", "\"\"") + "\""
    else s

  def render(header: List[String], lines: List[List[String]]): String =
    (header :: lines).map(_.map(quote).mkString(",")).mkString("", "\n", "\n")

/** One property column of a rendered file: output name, type, and how to read it from a row. */
final case class PropColumn(name: String, typeName: String, read: Row => Cell)

final case class CsvFile(
    table: String,
    part: String,
    header: List[String],
    lines: List[List[String]]
):
  def text: String = NeptuneCsv.render(header, lines)

  /** Values of one header column, for tests and audits. */
  def column(name: String): List[String] =
    val i = header.indexOf(name)
    lines.map(_(i))

final case class NeptunePlan(files: List[CsvFile], rejected: List[Rejection]):
  def nodeFiles: List[CsvFile] = files.filter(_.part == "nodes")
  def edgeFiles: List[CsvFile] = files.filter(_.part == "edges")

/** Builds Neptune bulk-load CSVs from an admitted `neptune` manifest and its rows.
  *
  * IDs: a vertex `:ID` is the row's `idColumn` value verbatim (Phase 6 Spark IDs). An edge `:ID` is
  * the `idColumn` value verbatim when the manifest names one (COAUTHORED_WITH: `edgeId`, the core
  * [[CoauthorEdgeId]]), otherwise [[LoadManifest.derivedEdgeId]]. No ID is re-derived any other
  * way.
  *
  * Checks (failing elements become [[Rejection]]s, never silently dropped):
  *   - vertex IDs parse as the core ID of their label; duplicates are rejected;
  *   - edge endpoints exist as vertices of the load AND carry the expected label of
  *     [[EdgeEndpoints]]; undirected edges are in canonical order;
  *   - every COAUTHORED_WITH edge is supported by work evidence: a non-empty `workIds` list of
  *     distinct work IDs that are all Work vertices of this load, `jointPublicationCount` equal to
  *     the number of distinct workIds (core `CoauthorEdge` rule), first year <= last year, a valid
  *     window label that agrees with `windowStart`/`windowEnd`, and an `edgeId` equal to
  *     `CoauthorEdgeId.of(a, b, window, graph.policyVersion)` recomputed here (the policy version
  *     comes from the manifest provenance parameter; without it the table is refused);
  *   - `vertex_properties` rows attach to an existing vertex of the label; per-window property sets
  *     are kept apart by property name `<column>__w<start>_<end>`, never overwritten;
  *   - every `vertex_properties` value property `P` gets its own run stamp `P__loadRunId`, written
  *     in the same row with the run ID only when `P` is non-empty in this run (an empty `P` gets an
  *     empty stamp). A value that is null or missing in this run therefore never carries this run's
  *     stamp, whether the bulk loader keeps or clears a property on an empty field (UNVERIFIED). A
  *     table with a column named `loadRunId` or ending in `__loadRunId` is refused. Nothing is
  *     deleted: staleness is detected on read ([[GraphRunStamps]]).
  *
  * Rejections are returned sorted by (table, key, reason, detail), so identical inputs give an
  * identical rejection report (and report key).
  */
object NeptunePlanner:
  private val LabelKinds: Map[String, EvidenceKind] = Map(
    "Researcher"  -> EvidenceKind.Researcher,
    "Work"        -> EvidenceKind.Work,
    "Venue"       -> EvidenceKind.Venue,
    "Institution" -> EvidenceKind.Institution,
    "Topic"       -> EvidenceKind.Topic
  )

  val RunIdProperty = "loadRunId"

  private def idErrors(label: String, id: String): Option[String] =
    LabelKinds.get(label) match
      case None       => Some(s"label $label has no core ID type")
      case Some(kind) =>
        EvidenceId.parse(id) match
          case Right(ref) if ref.kind == kind => None
          case Right(ref) => Some(s"ID $id is a ${ref.kind.wire} ID, expected ${kind.wire}")
          case Left(es)   => Some(es.map(_.message).mkString("; "))

  private def excluded(t: LoadTable, keys: NeptuneKeys): Set[String] =
    Set(ExportSchemaVersion.ColumnName) ++ keys.idColumn ++ keys.fromColumn ++ keys.toColumn ++
      t.partitionColumns.filterNot(_ == SparkExportColumns.Window)

  private def props(t: LoadTable, skip: Set[String]): List[PropColumn] =
    t.columns.filterNot(c => skip.contains(c.name)).map { c =>
      PropColumn(c.name, NeptuneCsv.typeName(c.`type`), _(c.name))
    }

  private def header(base: List[String], ps: List[PropColumn]): List[String] =
    base ++ ps.map(p => s"${p.name}:${p.typeName}") :+ s"$RunIdProperty:String"

  def plan(m: LoadManifest, rows: Map[String, Seq[Row]]): Either[LoadRefusal, NeptunePlan] =
    val run      = m.runId.value
    val rejected = List.newBuilder[Rejection]
    def reject(table: String, key: String, reason: String, detail: String): Unit =
      rejected += Rejection(run, LoadTarget.Neptune.wire, table, key, reason, detail)

    val tables = m.tables.map(t => (t, t.neptune.get))

    // ---- vertices
    val vertexTables = tables.filter(_._2.element == NeptuneElement.Vertex)
    val unknownLabel =
      tables.find((_, k) => k.element != NeptuneElement.Edge && !LabelKinds.contains(k.label))
    if unknownLabel.isDefined then
      val (t, k) = unknownLabel.get
      return Left(LoadRefusal.TableInvalid(t.table, List(s"label ${k.label} has no core ID type")))
    val unknownEdge =
      tables.find((_, k) =>
        k.element == NeptuneElement.Edge && !EdgeEndpoints.labels.contains(k.label)
      )
    if unknownEdge.isDefined then
      val (t, k) = unknownEdge.get
      return Left(
        LoadRefusal.TableInvalid(t.table, List(s"edge label ${k.label} has no endpoint labels"))
      )

    val vertexFiles = vertexTables.map { (t, k) =>
      val idCol = k.idColumn.get
      val rs    = rows(t.table)
      val dups  = rs.groupBy(_.str(idCol)).collect { case (Some(id), g) if g.size > 1 => id }.toSet
      val ps    = props(t, excluded(t, k))
      val ok    = rs.flatMap { r =>
        val id = r.str(idCol).getOrElse("")
        if dups.contains(id) then
          reject(t.table, id, "duplicate_vertex_id", s"${k.label} ID appears more than once")
          None
        else
          idErrors(k.label, id) match
            case Some(e) =>
              reject(t.table, id, "malformed_vertex_id", e)
              None
            case None => Some(id -> r)
      }
      (t, k, ok, ps)
    }
    val vertexIds: Map[String, Set[String]] =
      vertexFiles.groupMapReduce(_._2.label)(_._3.map(_._1).toSet)(_ ++ _)
    val allVertexIds = vertexIds.values.flatten.toSet

    val nameClash = vertexFiles.collectFirst {
      case (t, k, _, _)
          if k.label == ResearcherName.Label &&
            t.columns.exists(c => ResearcherName.ReservedColumns.contains(c.name)) =>
        t.table
    }
    if nameClash.isDefined then
      return Left(
        LoadRefusal.TableInvalid(
          nameClash.get,
          List(s"a column name collides with ${ResearcherName.ReservedColumns.mkString(", ")}")
        )
      )

    val renderedVertices = vertexFiles.map { (t, k, ok, ps) =>
      val named = ResearcherName.applies(k.label, t)
      val lines = ok.sortBy(_._1)(using IdOrder).map { (id, r) =>
        val name =
          if named then
            val n = ResearcherName.normalized(r)
            List(n, if n.isEmpty then "" else run)
          else Nil
        (List(id, k.label) ++ ps.map(p => NeptuneCsv.field(p.read(r))) ++ name) :+ run
      }
      val hdr0 = header(List(":ID", ":LABEL"), ps)
      val hdr  =
        if named then hdr0.init ++ ResearcherName.headerFields :+ hdr0.last
        else hdr0
      CsvFile(t.table, "nodes", hdr, lines.toList)
    }

    // ---- vertex properties (per window kept apart by property name)
    val stampClash = tables.collectFirst {
      case (t, k)
          if k.element == NeptuneElement.VertexProperties &&
            t.columns.exists(c =>
              c.name == RunIdProperty || c.name.endsWith(GraphRunStamps.PropertySuffix)
            ) =>
        t.table
    }
    if stampClash.isDefined then
      return Left(
        LoadRefusal.TableInvalid(
          stampClash.get,
          List(s"a column name collides with the run stamp properties ($RunIdProperty)")
        )
      )
    val propertyFiles =
      tables.filter(_._2.element == NeptuneElement.VertexProperties).map { (t, k) =>
        val idCol    = k.idColumn.get
        val windowed = t.cardinality == TableCardinality.PerWindow
        val skip     = excluded(t, k) ++
          (if windowed then
             Set(
               SparkExportColumns.Window,
               SparkExportColumns.WindowStart,
               SparkExportColumns.WindowEnd
             )
           else Set.empty)
        val base  = props(t, skip)
        val known = vertexIds.getOrElse(k.label, Set.empty)
        val valid = rows(t.table).flatMap { r =>
          val id = r.str(idCol).getOrElse("")
          val w  = if windowed then r.str(t.windowColumn.get) else Some("")
          if !known.contains(id) then
            reject(
              t.table,
              id,
              "properties_for_missing_vertex",
              s"no ${k.label} vertex $id in this load"
            )
            None
          else
            w match
              case Some("")    => Some((id, "", r))
              case Some(label) =>
                WindowLabel.parse(label) match
                  case Right(tw) => Some((id, s"__w${tw.startYear}_${tw.endYear}", r))
                  case Left(_)   =>
                    reject(t.table, id, "malformed_window", s"window $label")
                    None
              case None =>
                reject(t.table, id, "missing_window", "window column is null")
                None
        }
        val dupKeys =
          valid.groupBy(x => (x._1, x._2)).collect { case (key, g) if g.size > 1 => key }.toSet
        dupKeys.toList.sorted.foreach((id, sfx) =>
          reject(t.table, id, "duplicate_vertex_properties", s"window suffix $sfx")
        )
        val kept     = valid.filterNot(x => dupKeys.contains((x._1, x._2)))
        val suffixes = kept.map(_._2).distinct.sorted
        val cols     = for sfx <- suffixes; p <- base yield (sfx, p)
        // C-F2: each value property P is followed by its own run stamp P__loadRunId, written in
        // the same row and only when P is non-empty in this run (see GraphRunStamps).
        val hdr = List(":ID", ":LABEL") ++ cols.flatMap((sfx, p) =>
          List(
            s"${p.name}$sfx:${p.typeName}",
            s"${GraphRunStamps.propertyStamp(p.name + sfx)}:String"
          )
        ) :+ s"$RunIdProperty:String"
        val byId  = kept.groupBy(_._1)
        val lines = byId.keys.toList.sorted(using IdOrder).map { id =>
          val perSfx = byId(id).map(x => x._2 -> x._3).toMap
          List(id, k.label) ++ cols.flatMap { (sfx, p) =>
            val v = perSfx.get(sfx).map(r => NeptuneCsv.field(p.read(r))).getOrElse("")
            List(v, if v.isEmpty then "" else run)
          } :+ run
        }
        CsvFile(t.table, "nodes", hdr, lines)
      }

    // ---- edges
    val edgeTables      = tables.filter(_._2.element == NeptuneElement.Edge)
    val coauthorMissing = edgeTables.collectFirst {
      case (t, k)
          if k.label == SparkExportColumns.CoauthoredWith &&
            !List(
              SparkExportColumns.CoauthorWorks,
              SparkExportColumns.JointCount,
              SparkExportColumns.FirstYear,
              SparkExportColumns.LastYear,
              SparkExportColumns.Window
            ).forall(c => t.columns.exists(_.name == c)) =>
        t.table
    }
    if coauthorMissing.isDefined then
      return Left(
        LoadRefusal.TableInvalid(
          coauthorMissing.get,
          List("COAUTHORED_WITH table lacks the evidence columns of the Spark export")
        )
      )
    val policy = m.provenance.parameters.values
      .get(SparkExportColumns.GraphPolicyVersionParam)
      .filter(p => p != null && !p.isBlank)
    val coauthorTable = edgeTables.collectFirst {
      case (t, k) if k.label == SparkExportColumns.CoauthoredWith => t.table
    }
    if coauthorTable.isDefined && policy.isEmpty then
      return Left(
        LoadRefusal.TableInvalid(
          coauthorTable.get,
          List(
            s"manifest provenance lacks ${SparkExportColumns.GraphPolicyVersionParam}; " +
              "COAUTHORED_WITH edge IDs cannot be recomputed"
          )
        )
      )
    val works = vertexIds.getOrElse("Work", Set.empty)

    val edgeFiles = edgeTables.map { (t, k) =>
      val from     = k.fromColumn.get
      val to       = k.toColumn.get
      val directed = k.directed.get
      val coauthor = k.label == SparkExportColumns.CoauthoredWith
      val skip     =
        excluded(t, k) ++ (if coauthor then Set(SparkExportColumns.CoauthorWorks) else Set())
      val ps0 = props(t, skip)
      val ps  =
        if coauthor then
          ps0 :+ PropColumn("evidenceWorkIds", "String", _(SparkExportColumns.CoauthorWorks)) :+
            PropColumn(
              "evidenceCount",
              "Long",
              r =>
                Cell.LongV(
                  r.strList(SparkExportColumns.CoauthorWorks).map(_.size.toLong).getOrElse(0L)
                )
            )
        else ps0

      val candidates = rows(t.table).flatMap { r =>
        val a                           = r.str(from).getOrElse("")
        val b                           = r.str(to).getOrElse("")
        val idE: Either[String, String] = k.idColumn match
          case Some(c) =>
            val v = r.str(c).getOrElse("")
            if coauthor then
              CoauthorEdgeId.parse(v).left.map(_.map(_.message).mkString("; ")).map(_ => v)
            else EvidenceId.parse(v).left.map(_.map(_.message).mkString("; ")).map(_ => v)
          case None =>
            LoadManifest
              .derivedEdgeId(k.label, a, b, directed)
              .left
              .map(_.map(_.message).mkString("; "))
              .map(_.value)
        val (fromLabel, toLabel) = EdgeEndpoints.labels(k.label)
        val fromIds              = vertexIds.getOrElse(fromLabel, Set.empty)
        val toIds                = vertexIds.getOrElse(toLabel, Set.empty)
        idE match
          case Left(e) =>
            reject(t.table, s"$a->$b", "malformed_edge_id", e)
            None
          case Right(id) =>
            if !allVertexIds.contains(a) || !allVertexIds.contains(b) then
              reject(
                t.table,
                id,
                "dangling_endpoint",
                s"endpoint $a or $b is not a vertex of this load"
              )
              None
            else if !fromIds.contains(a) || !toIds.contains(b) then
              reject(
                t.table,
                id,
                "wrong_endpoint_label",
                s"${k.label} needs $fromLabel $a to $toLabel $b"
              )
              None
            else if !directed && IdOrder.compare(a, b) >= 0 then
              reject(t.table, id, "non_canonical_pair", s"undirected edge needs $a < $b")
              None
            else if coauthor then
              coauthorEvidence(r, works) match
                case Some(e) =>
                  reject(t.table, id, "unsupported_coauthor_edge", e)
                  None
                case None =>
                  coauthorIdErrors(r, a, b, id, policy.get) match
                    case Some((reason, e)) =>
                      reject(t.table, id, reason, e)
                      None
                    case None => Some((id, a, b, r))
            else Some((id, a, b, r))
      }
      val dups = candidates.groupBy(_._1).collect { case (id, g) if g.size > 1 => id }.toSet
      dups.toList
        .sorted(using IdOrder)
        .foreach(id => reject(t.table, id, "duplicate_edge_id", "edge ID appears more than once"))
      val lines = candidates
        .filterNot(c => dups.contains(c._1))
        .sortBy(_._1)(using IdOrder)
        .map((id, a, b, r) =>
          List(id, a, b, k.label) ++ ps.map(p => NeptuneCsv.field(p.read(r))) :+ run
        )
      CsvFile(
        t.table,
        "edges",
        header(List(":ID", ":START_ID", ":END_ID", ":TYPE"), ps),
        lines.toList
      )
    }

    Right(
      NeptunePlan(
        renderedVertices ++ propertyFiles ++ edgeFiles,
        rejected.result().sorted(using Rejection.ordering)
      )
    )

  /** None when the coauthor edge row is supported by work evidence present in the load. */
  def coauthorEvidence(r: Row, works: Set[String]): Option[String] =
    val ids   = r.strList(SparkExportColumns.CoauthorWorks).getOrElse(Nil)
    val refs  = ids.map(EvidenceId.parse)
    val count = r.long(SparkExportColumns.JointCount).getOrElse(0L)
    val first = r.long(SparkExportColumns.FirstYear)
    val last  = r.long(SparkExportColumns.LastYear)
    val win   = r.str(SparkExportColumns.Window).map(WindowLabel.parse)
    if ids.isEmpty then Some("no supporting work evidence (workIds is empty)")
    else if refs.exists(x => x.isLeft || x.exists(_.kind != EvidenceKind.Work)) then
      Some(s"evidence is not a list of work IDs: ${ids.mkString(",")}")
    else if ids.distinct.size != ids.size then
      Some(s"evidence repeats work IDs: ${ids.diff(ids.distinct).distinct.mkString(",")}")
    else if !ids.forall(works.contains) then
      Some(s"evidence works missing from this load: ${ids.filterNot(works.contains).mkString(",")}")
    else if count < 1 then Some(s"jointPublicationCount must be >= 1, was $count")
    else if count != ids.size.toLong then
      Some(s"jointPublicationCount $count != ${ids.size} distinct evidence works")
    else if first.isEmpty || last.isEmpty || first.get > last.get then
      Some(s"bad collaboration years $first..$last")
    else if !win.exists(_.isRight) then Some(s"bad window ${r.str(SparkExportColumns.Window)}")
    else None

  /** None when the row's window agrees with `windowStart`/`windowEnd` (when present) and `id`
    * equals the recomputed `CoauthorEdgeId.of(a, b, window, policyVersion)`; otherwise the
    * rejection reason and detail.
    */
  def coauthorIdErrors(
      r: Row,
      a: String,
      b: String,
      id: String,
      policyVersion: String
  ): Option[(String, String)] =
    val label = r.str(SparkExportColumns.Window).getOrElse("")
    val msg   = (es: List[ValidationError]) => es.map(_.message).mkString("; ")
    WindowLabel.parse(label) match
      case Left(es) => Some(("unsupported_coauthor_edge", s"bad window $label: ${msg(es)}"))
      case Right(w) =>
        val start = r.long(SparkExportColumns.WindowStart)
        val end   = r.long(SparkExportColumns.WindowEnd)
        if start.exists(_ != w.startYear.toLong) || end.exists(_ != w.endYear.toLong) then
          Some(
            ("window_mismatch", s"window $label disagrees with windowStart $start, windowEnd $end")
          )
        else
          val expected =
            for
              ra <- ResearcherId.parse(a)
              rb <- ResearcherId.parse(b)
              e  <- CoauthorEdgeId.of(ra, rb, w, policyVersion)
            yield e.value
          expected match
            case Left(es)            => Some(("edge_id_mismatch", msg(es)))
            case Right(e) if e != id =>
              Some(
                (
                  "edge_id_mismatch",
                  s"edgeId $id != CoauthorEdgeId.of($a, $b, $label, $policyVersion) = $e"
                )
              )
            case Right(_) => None

/** Normalized researcher name, written by the planner on every `Researcher` vertex file whose table
  * has a `displayName` column (the Phase 6 Spark `nodes_researcher` export carries `displayName`
  * and `nameVariants`, but no normalized name):
  *
  *   - `normalizedName` = `scholarchain.core.Names.normalize(displayName)`; an empty field when
  *     `displayName` is null or normalizes to the empty string;
  *   - `normalizedName__loadRunId` = the run ID, written in the same row only when `normalizedName`
  *     is non-empty (the C-F2 property stamp rule of [[GraphRunStamps]]), so a name left over from
  *     an earlier run never carries the current run's stamp.
  *
  * Only `displayName` is normalized; `nameVariants` are not indexed by this property. A Researcher
  * table that already has a column named like either property is refused.
  */
object ResearcherName:
  val Label: String                 = "Researcher"
  val DisplayNameColumn             = "displayName"
  val Property: String              = "normalizedName"
  val StampProperty: String         = GraphRunStamps.propertyStamp(Property)
  val ReservedColumns: List[String] = List(Property, StampProperty)

  def headerFields: List[String] = List(s"$Property:String", s"$StampProperty:String")

  def applies(label: String, t: LoadTable): Boolean =
    label == Label && t.columns.exists(c =>
      c.name == DisplayNameColumn && c.`type` == ColumnType.StringType
    )

  def normalized(r: Row): String = r.str(DisplayNameColumn).map(Names.normalize).getOrElse("")

/** Neptune bulk-loader request. `format` is `opencypher`. */
final case class BulkLoadRequest(
    sourceUri: String,
    format: String,
    iamRoleArn: String,
    region: String,
    failOnError: Boolean,
    updateSingleCardinalityProperties: Boolean,
    queueRequest: Boolean,
    dependencies: List[String]
)

/** Port: Neptune bulk loader (writer endpoint). Separate from [[GraphReader]]. */
trait GraphBulkLoader:
  def startLoad(request: BulkLoadRequest): Either[StoreFailure, String]
  def loadStatus(loadId: String): Either[StoreFailure, String]

/** Writer and reader endpoint URIs from config (`https://<host>:<port>`). The reader must be a
  * different host from the writer, so runtime reads never go to the writer instance.
  */
object NeptuneEndpoints:
  def writer(n: NeptuneSettings): URI = URI.create(s"https://${n.writerEndpoint}:${n.port}")

  def reader(n: NeptuneSettings): Either[String, URI] =
    if n.readerEndpoint == null || n.readerEndpoint.isBlank then Left("no Neptune reader endpoint")
    else if n.readerEndpoint.equalsIgnoreCase(n.writerEndpoint) then
      Left("the Neptune reader endpoint must differ from the writer endpoint")
    else Right(URI.create(s"https://${n.readerEndpoint}:${n.port}"))

/** State of one Neptune bulk-load job, from the `overallStatus.status` field of the loader status
  * payload. The status names are UNVERIFIED against current AWS documentation (aws-docs was not
  * connected): `LOAD_COMPLETED` is done; `LOAD_NOT_STARTED`, `LOAD_IN_QUEUE` and `LOAD_IN_PROGRESS`
  * are pending; every other status (for example `LOAD_FAILED`) is treated as failed (fail closed).
  */
enum BulkJobState:
  case Done(status: String)
  case Pending(status: String)
  case Failed(status: String)

object BulkJobState:
  val CompletedStatus = "LOAD_COMPLETED"
  val PendingStatuses = Set("LOAD_NOT_STARTED", "LOAD_IN_QUEUE", "LOAD_IN_PROGRESS")

  def of(status: String): BulkJobState =
    if status == CompletedStatus then Done(status)
    else if PendingStatuses.contains(status) then Pending(status)
    else Failed(status)

  /** Parse the status payload (JSON) returned by [[GraphBulkLoader.loadStatus]]. */
  def parse(payload: String): Either[StoreFailure, BulkJobState] =
    scala.util
      .Try(ujson.read(payload)("overallStatus")("status").str)
      .toEither
      .left
      .map(e => StoreFailure.Fatal(s"unreadable bulk-load status payload: ${e.getMessage}"))
      .map(of)

/** Fixed bulk-load request flags (recorded as loader parameters). */
object NeptuneBulkFlags:
  val Format                            = "opencypher"
  val FailOnError                       = true
  val UpdateSingleCardinalityProperties = true
  val QueueRequest                      = true

/** Loads a `neptune` manifest: CSVs to the bulk-load staging prefix, then two loader jobs (nodes,
  * then edges depending on nodes), recorded as SUBMITTED. [[confirm]] polls the jobs and advances
  * each entry to COMPLETED (no rejected rows), COMPLETED_WITH_REJECTIONS or FAILED.
  *
  * Rerun of the same run: every ledger entry is read first (read only; other content for the same
  * run is a conflict before any write). SUBMITTED entries are confirmed first; a job that is still
  * pending refuses the reload (no duplicate job). Only COMPLETED tables with the same content are
  * skipped ([[RunLedger.skips]]); if every table is skipped nothing is written. A new run upserts
  * by ID (`updateSingleCardinalityProperties`).
  *
  * `loaderCodeVersion` is the git commit of the storage build that runs this loader, supplied by
  * the caller (an approved script). It must be a clean commit ([[LoadGuard.admitLoader]]) and is
  * recorded, with the effective parameters, in the run record and the ledger detail.
  */
final class NeptuneLoader(
    settings: StorageSettings,
    objects: ObjectStore,
    bulk: GraphBulkLoader,
    kv: KeyValueStore,
    retry: Retry,
    clock: Clock,
    mode: LoadMode,
    loaderCodeVersion: String
):
  private val keys     = S3Keys(settings.s3)
  private val writer   = ObjectWriter(objects, settings.s3.dataBucket, retry)
  private val ledger   = RunLedger(kv, settings.dynamo.runLedger, retry, clock)
  private val registry = ArtifactRegistry(kv, settings.dynamo.artifactRegistry, retry, clock)
  private val loader   = LoaderProvenance(loaderCodeVersion, LoaderParameters.neptune(settings))
  private def ports    = Seq(objects, bulk, kv)

  def load(manifest: LoadManifest, source: TableRowSource): Either[LoadRefusal, LoadOutcome] =
    for
      m        <- LoadGuard.admit(manifest, LoadTarget.Neptune, mode, ports :+ source)
      _        <- LoadGuard.admitLoader(loaderCodeVersion, mode, ports :+ source)
      entries0 <- Loaders.inspect(ledger, m)
      entries  <- confirmEntries(entries0)
      _        <- stillPending(m, entries)
      skips = m.tables.filter(t => RunLedger.skips(entries(t.table), m, t)).map(_.table).toSet
      result <-
        if skips.size == m.tables.size then
          Right(LoadOutcome(m.runId.value, m.target.wire, Nil, m.tables.map(_.table), 0L, Nil, Nil))
        else doLoad(m, source, skips)
    yield result

  private def stillPending(
      m: LoadManifest,
      entries: Map[String, Option[LedgerEntry]]
  ): Either[LoadRefusal, Unit] =
    val pending =
      entries.collect { case (t, Some(e)) if e.status == LedgerStatus.Submitted => t }.toList.sorted
    if pending.isEmpty then Right(())
    else
      Left(
        LoadRefusal.Conflict(
          s"bulk-load jobs of run ${m.runId.value} are still pending for " +
            s"${pending.mkString(",")}; call confirm before reloading"
        )
      )

  /** Confirm step: polls the bulk-load job of every SUBMITTED table of the run once and advances it
    * to COMPLETED / COMPLETED_WITH_REJECTIONS (job `LOAD_COMPLETED`) or FAILED (any failed job
    * status). Pending jobs stay SUBMITTED; call again later. Returns the status of every table that
    * has a ledger entry.
    */
  def confirm(manifest: LoadManifest): Either[LoadRefusal, Map[String, LedgerStatus]] =
    for
      m       <- LoadGuard.admit(manifest, LoadTarget.Neptune, mode, ports)
      _       <- LoadGuard.admitLoader(loaderCodeVersion, mode, ports)
      entries <- Loaders.inspect(ledger, m)
      updated <- confirmEntries(entries)
    yield updated.collect { case (t, Some(e)) => t -> e.status }

  private def jobKey(e: LedgerEntry): String =
    if e.table.neptune.exists(_.element == NeptuneElement.Edge) then "edgesLoadId"
    else "nodesLoadId"

  private def confirmEntries(
      entries: Map[String, Option[LedgerEntry]]
  ): Either[LoadRefusal, Map[String, Option[LedgerEntry]]] =
    val submitted = entries.toList
      .collect { case (_, Some(e)) if e.status == LedgerStatus.Submitted => e }
      .sortBy(_.table.table)
    val jobIds = submitted.flatMap(e => e.detail.get(jobKey(e))).distinct.sorted
    def to(e: LedgerEntry, status: LedgerStatus, loadStatus: String) =
      ledger
        .advance(
          e,
          status,
          e.written,
          e.rejected,
          loader.ledgerDetail + ("loadStatus" -> loadStatus)
        )
        .map(Some(_))
    for
      states <- Loaders.st(
        jobIds.traverse(id =>
          retry.run(bulk.loadStatus(id)).flatMap(BulkJobState.parse).map(id -> _)
        )
      )
      byId = states.toMap
      advanced <- Loaders.st(submitted.traverse { e =>
        e.detail.get(jobKey(e)).map(byId) match
          case Some(BulkJobState.Done(s))    => to(e, LedgerStatus.finished(e.rejected), s)
          case Some(BulkJobState.Failed(s))  => to(e, LedgerStatus.Failed, s)
          case Some(BulkJobState.Pending(_)) => Right(None)
          case None => to(e, LedgerStatus.Failed, s"no ${jobKey(e)} recorded")
      })
    yield entries ++ advanced.flatten.map(e => e.table.table -> Some(e))

  private def doLoad(
      m: LoadManifest,
      source: TableRowSource,
      skips: Set[String]
  ): Either[LoadRefusal, LoadOutcome] =
    for
      rows <- LoadGuard.readTables(m, source)
      plan <- NeptunePlanner.plan(m, rows)
      todo = m.tables.filterNot(t => skips.contains(t.table))
      entries <- Loaders.startAll(ledger, m, todo, loader)
      files = plan.files.filter(f => todo.exists(_.table == f.table))
      written <- Loaders.st(files.traverse { f =>
        val key = keys.bulkLoadStaging(m.runId, f.part, f.table)
        writer
          .writeText(
            key,
            f.text,
            "text/csv",
            List(LoadManifest.resolve(m, m.tables.find(_.table == f.table).get)),
            m.runId
          )
          .flatMap(w =>
            registry
              .register(
                Artifact(m.runId, key, settings.s3.dataBucket, w.sha256, "neptune-csv", Nil)
              )
              .map(_ => w)
          )
      })
      reports <- Loaders.writeReports(
        writer,
        registry,
        keys,
        m,
        plan.rejected,
        settings.s3.dataBucket,
        loader
      )
      loadIds <- Loaders.st(submit(m, files))
      _       <- Loaders.st(entries.traverse { e =>
        val rej = plan.rejected.count(_.table == e.table.table).toLong
        val n   = files.filter(_.table == e.table.table).map(_.lines.size.toLong).sum
        ledger.advance(
          e,
          LedgerStatus.Submitted,
          n,
          rej,
          loader.ledgerDetail ++ loadIds ++ Map("reports" -> reports.mkString(" "))
        )
      })
    yield LoadOutcome(
      m.runId.value,
      m.target.wire,
      todo.map(_.table),
      skips.toList.sorted,
      files.map(_.lines.size.toLong).sum,
      plan.rejected,
      written.map(_.key) ++ reports
    )

  /** Submits the jobs. `startLoad` is NOT retried: a retried submission whose first attempt reached
    * Neptune would start a duplicate job. A failed submission leaves the entries STARTED, so a
    * rerun resumes them.
    */
  private def submit(
      m: LoadManifest,
      files: List[CsvFile]
  ): Either[StoreFailure, Map[String, String]] =
    def req(part: String, deps: List[String]) = BulkLoadRequest(
      keys.s3Uri(keys.bulkLoadStagingRoot(m.runId) + part + "/"),
      NeptuneBulkFlags.Format,
      settings.neptune.loaderRoleArn,
      settings.awsRegion,
      failOnError = NeptuneBulkFlags.FailOnError,
      updateSingleCardinalityProperties = NeptuneBulkFlags.UpdateSingleCardinalityProperties,
      queueRequest = NeptuneBulkFlags.QueueRequest,
      dependencies = deps
    )
    val hasNodes = files.exists(_.part == "nodes")
    val hasEdges = files.exists(_.part == "edges")
    for
      nodes <- if hasNodes then bulk.startLoad(req("nodes", Nil)).map(Some(_)) else Right(None)
      edges <-
        if hasEdges then bulk.startLoad(req("edges", nodes.toList)).map(Some(_))
        else Right(None)
    yield nodes.map("nodesLoadId" -> _).toMap ++ edges.map("edgesLoadId" -> _)

  def status(loadId: String): Either[StoreFailure, String] = retry.run(bulk.loadStatus(loadId))

extension [A](xs: List[A])
  private[storage] def traverse[E, B](f: A => Either[E, B]): Either[E, List[B]] =
    xs.foldRight[Either[E, List[B]]](Right(Nil))((a, acc) => acc.flatMap(bs => f(a).map(_ :: bs)))

/** Shared loader steps. */
private[storage] object Loaders:
  def st[A](e: Either[StoreFailure, A]): Either[LoadRefusal, A] =
    e.left.map(LoadRefusal.StoreFailed(_))

  /** Reads the ledger entry of every table (read only). An entry of the same run that recorded
    * other table content is a conflict, refused before any write.
    */
  def inspect(
      ledger: RunLedger,
      m: LoadManifest
  ): Either[LoadRefusal, Map[String, Option[LedgerEntry]]] =
    st(m.tables.traverse(t => ledger.find(m.runId, m.target, t.table).map(e => (t, e)))).flatMap {
      es =>
        es.collectFirst { case (t, Some(e)) if e.table != t => t.table } match
          case Some(name) =>
            Left(
              LoadRefusal.Conflict(
                s"run ${m.runId.value} already recorded different content for table $name"
              )
            )
          case None => Right(es.map((t, e) => t.table -> e).toMap)
    }

  def startAll(
      ledger: RunLedger,
      m: LoadManifest,
      ts: List[LoadTable],
      loader: LoaderProvenance
  ): Either[LoadRefusal, List[LedgerEntry]] =
    ts.traverse(t =>
      ledger.start(m, t, loader.ledgerDetail).left.map {
        case f: StoreFailure.ConditionFailed => LoadRefusal.Conflict(f.message)
        case f                               => LoadRefusal.StoreFailed(f)
      }
    )

  /** Rejections (JSON lines) and the run record, content-addressed under the reports prefix. The
    * run record carries the input provenance (`provenance`) and, next to it, the storage loader's
    * own code version and effective parameters (`loader`).
    */
  def writeReports(
      writer: ObjectWriter,
      registry: ArtifactRegistry,
      keys: S3Keys,
      m: LoadManifest,
      rejected: List[Rejection],
      bucket: String,
      loader: LoaderProvenance,
      extra: Map[String, String] = Map.empty
  ): Either[LoadRefusal, List[String]] =
    val rejText = Rejection.jsonLines(rejected)
    val record  = ujson.Obj(
      "runId"      -> m.runId.value,
      "target"     -> m.target.wire,
      "provenance" -> ujson.read(upickle.default.write(m.provenance)),
      "loader"     -> loader.json,
      "tables"     -> ujson.Arr.from(m.tables.map(t => ujson.Str(t.table))),
      "rejected"   -> rejected.size,
      "detail"     -> ujson.Obj.from(extra.toSeq.sortBy(_._1).map((k, v) => k -> ujson.Str(v)))
    )
    val recText = ujson.write(record)
    val files   =
      (if rejected.nonEmpty then
         List(s"rejected-${m.target.wire}-${Hashing.sha256Hex(rejText).take(16)}.jsonl" -> rejText)
       else Nil) :+ (s"load-run-${Hashing.sha256Hex(recText).take(16)}.json" -> recText)
    st(files.traverse { (name, text) =>
      val key = keys.report(m.target, m.runId, name)
      writer
        .writeText(key, text, "application/json", List(m.outputRoot), m.runId)
        .flatMap(w =>
          registry.register(Artifact(m.runId, key, bucket, w.sha256, "report", Nil)).map(_ => key)
        )
    })
