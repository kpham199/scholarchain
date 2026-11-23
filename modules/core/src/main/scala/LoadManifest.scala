package scholarchain.core

import scholarchain.core.Ids.*
import scholarchain.core.Validation.*
import upickle.default.*

/** Schema version of the rows of every exported table (Phase 6 Parquet exports). The producer
  * stamps it into each table as the non-nullable int column [[ColumnName]], and the load manifest
  * records it per table ([[LoadTable.schemaVersion]]). A change of any exported table's columns,
  * types or key meaning needs a new version.
  */
object ExportSchemaVersion:
  val Current: Int        = 1
  val Supported: Set[Int] = Set(1)
  val ColumnName: String  = "schemaVersion"

/** Strict number and boolean codecs of the load-manifest contract. uPickle's primitive readers
  * decode JSON `null` as `0` or `false`, parse JSON strings (`"1015"`), truncate fractions (`1.5`
  * to `1`) and wrap out-of-range integers. These readers accept only:
  *   - `Int` and `Long`: a JSON number whose value is integral and in range (`1`, `1.0` and `10e-1`
  *     read as 1; `1.5`, `4294967297` for an `Int`, `9223372036854775808` are rejected). For `Long`
  *     only, also a canonical decimal JSON string whose magnitude exceeds 2^53 (or is
  *     `Long.MinValue`): that is exactly the form in which uPickle's own writer emits such a Long.
  *   - `Boolean`: JSON `true` or `false` only.
  *
  * JSON `null` is rejected with [[ValidationCode.MissingRequired]]; every other wrong type or value
  * with [[ValidationCode.InvalidValue]]. The writers are uPickle's own, so the wire format does not
  * change. Each load-manifest record companion takes them as local givens, so its derived codec
  * uses them for its `Int`, `Long` and `Boolean` fields. `Option[Boolean]` fields are unaffected:
  * their reader maps `null` to `None` before this reader is reached.
  */
private[core] object StrictPrimitives:
  private def fail(code: ValidationCode, msg: String): Nothing =
    throw new ContractViolation(List(ValidationError("$", code, msg)))

  private def wrong(what: String, got: String): Nothing =
    fail(ValidationCode.InvalidValue, s"JSON $got where a $what is expected")

  /** Largest magnitude up to which uPickle writes a Long as a bare JSON number. */
  private val JsonSafe: Long = 9007199254740992L

  private abstract class Strict[T](what: String) extends SimpleReader[T]:
    override def expectedMsg: String      = s"expected $what"
    override def visitNull(index: Int): T =
      fail(
        ValidationCode.MissingRequired,
        s"JSON null where a required $what is expected (at input index $index)"
      )
    override def visitTrue(index: Int): T                     = wrong(what, "true")
    override def visitFalse(index: Int): T                    = wrong(what, "false")
    override def visitString(s: CharSequence, index: Int): T  = wrong(what, "string")
    override def visitChar(s: Char, index: Int): T            = wrong(what, "char")
    override def visitFloat64(d: Double, index: Int): T       = wrong(what, "number")
    override def visitFloat32(d: Float, index: Int): T        = wrong(what, "number")
    override def visitInt32(i: Int, index: Int): T            = wrong(what, "number")
    override def visitInt64(i: Long, index: Int): T           = wrong(what, "number")
    override def visitUInt64(i: Long, index: Int): T          = wrong(what, "number")
    override def visitFloat64String(s: String, index: Int): T = wrong(what, "number")
    override def visitFloat64StringParts(s: CharSequence, d: Int, e: Int, index: Int): T =
      wrong(what, "number")
    override def visitArray(length: Int, index: Int): upickle.core.ArrVisitor[Any, T] =
      wrong(what, "array")
    override def visitObject(
        length: Int,
        jsonableKeys: Boolean,
        index: Int
    ): upickle.core.ObjVisitor[Any, T] = wrong(what, "object")
    override def visitBinary(bytes: Array[Byte], offset: Int, len: Int, index: Int): T =
      wrong(what, "binary")
    override def visitExt(tag: Byte, bytes: Array[Byte], offset: Int, len: Int, index: Int): T =
      wrong(what, "ext")

  /** Integral JSON numbers in `[min, max]`; `from` narrows the range-checked `Long`. */
  private abstract class StrictIntegral[T](what: String, min: Long, max: Long, from: Long => T)
      extends Strict[T](what):
    private def ranged(v: Long): T =
      if v < min || v > max then wrong(what, s"number $v out of range") else from(v)

    private def text(s: String): T =
      val n =
        try BigDecimal(s)
        catch
          case _: NumberFormatException => wrong(what, "malformed number")
      // Range first, so a huge exponent never expands into a huge integer.
      if n < BigDecimal(min) || n > BigDecimal(max) then wrong(what, "number out of range")
      else if !n.isWhole then wrong(what, s"non-integral number $s")
      else from(n.toLongExact)

    override def visitInt32(i: Int, index: Int): T   = ranged(i.toLong)
    override def visitInt64(i: Long, index: Int): T  = ranged(i)
    override def visitUInt64(i: Long, index: Int): T =
      if i < 0 then wrong(what, "number out of range") else ranged(i)
    override def visitFloat64(d: Double, index: Int): T =
      if d.isNaN || d.isInfinite then wrong(what, "non-finite number")
      else text(new java.math.BigDecimal(d).toString)
    override def visitFloat32(d: Float, index: Int): T        = visitFloat64(d.toDouble, index)
    override def visitFloat64String(s: String, index: Int): T = text(s)
    override def visitFloat64StringParts(s: CharSequence, d: Int, e: Int, index: Int): T =
      text(s.toString)

  private object IntReader
      extends StrictIntegral[Int]("int", Int.MinValue.toLong, Int.MaxValue.toLong, _.toInt)

  private object LongReader
      extends StrictIntegral[Long]("long", Long.MinValue, Long.MaxValue, identity):
    // uPickle writes a Long beyond 2^53 as a canonical decimal string; accept exactly that form.
    override def visitString(s: CharSequence, index: Int): Long =
      val str = s.toString
      str.toLongOption match
        case Some(v) if v.toString == str && (v == Long.MinValue || math.abs(v) > JsonSafe) => v
        case _ => wrong("long", "string")

  private object BooleanReader extends Strict[Boolean]("boolean"):
    override def visitTrue(index: Int): Boolean  = true
    override def visitFalse(index: Int): Boolean = false

  val int: ReadWriter[Int]         = ReadWriter.join(IntReader, readwriter[Int])
  val long: ReadWriter[Long]       = ReadWriter.join(LongReader, readwriter[Long])
  val boolean: ReadWriter[Boolean] = ReadWriter.join(BooleanReader, readwriter[Boolean])

/** Store a load manifest feeds. Wire names are frozen. */
enum LoadTarget(val wire: String):
  case Neptune   extends LoadTarget("neptune")
  case DynamoDb  extends LoadTarget("dynamodb")
  case S3Vectors extends LoadTarget("s3vectors")
  case S3        extends LoadTarget("s3")
object LoadTarget:
  given ReadWriter[LoadTarget] = enumRW("LoadTarget", LoadTarget.values, _.wire)

/** File format of an exported table. Wire names are frozen. */
enum TableFormat(val wire: String):
  case Parquet extends TableFormat("parquet")
object TableFormat:
  given ReadWriter[TableFormat] = enumRW("TableFormat", TableFormat.values, _.wire)

/** Key uniqueness scope of a table. `global`: the key is unique across the whole table (it may
  * still have a window column, as summaries and coauthor edges do, whose IDs embed the window).
  * `perWindow`: the key is unique only within one window, so every consumer must key by (key,
  * window); requires `windowColumn`. Wire names are frozen.
  */
enum TableCardinality(val wire: String):
  case Global    extends TableCardinality("global")
  case PerWindow extends TableCardinality("perWindow")
object TableCardinality:
  given ReadWriter[TableCardinality] =
    enumRW("TableCardinality", TableCardinality.values, _.wire)

/** Closed set of logical column types. Array elements are never null. Wire names are frozen. */
enum ColumnType(val wire: String, val isArray: Boolean):
  case StringType  extends ColumnType("string", false)
  case LongType    extends ColumnType("long", false)
  case IntType     extends ColumnType("int", false)
  case DoubleType  extends ColumnType("double", false)
  case BooleanType extends ColumnType("boolean", false)
  case StringArray extends ColumnType("array<string>", true)
  case LongArray   extends ColumnType("array<long>", true)
  case IntArray    extends ColumnType("array<int>", true)
  case DoubleArray extends ColumnType("array<double>", true)
object ColumnType:
  given ReadWriter[ColumnType] = enumRW("ColumnType", ColumnType.values, _.wire)

/** Table fingerprint algorithm. Wire names are frozen.
  *
  * `spark-murmur3-row-hash-sum-v1`: the sum, as a signed 64-bit integer with wrap-around, of
  * Spark's `hash(all columns)` (Murmur3, seed 42) cast to long, over every row read back from the
  * written files; 0 for an empty table. Order independent. The row hash is taken over the table's
  * columns in the order of the manifest entry's `columns` list (the same order as
  * `LoadTable.columns`). Written as a canonical decimal string. It is an equality check only, valid
  * for the same Spark and Parquet versions, and weak against collisions: idempotency also relies on
  * `runId` and `rows`. Known limitation: the rule that an empty table (`rows` = 0) has fingerprint
  * value `0` is not yet enforced by validation.
  */
enum FingerprintAlgorithm(val wire: String):
  case SparkMurmur3RowHashSum extends FingerprintAlgorithm("spark-murmur3-row-hash-sum-v1")
object FingerprintAlgorithm:
  given ReadWriter[FingerprintAlgorithm] =
    enumRW("FingerprintAlgorithm", FingerprintAlgorithm.values, _.wire)

/** What a Neptune table entry loads. `vertex`: one vertex per row, keyed by `idColumn`. `edge`: one
  * edge per row from `fromColumn` to `toColumn`. `vertex_properties`: attributes of existing
  * vertices of `label`, keyed by `idColumn`; when the table is `perWindow` the loader must keep one
  * attribute set per window (the representation is storage's choice) and must never overwrite
  * window by window. Wire names are frozen.
  */
enum NeptuneElement(val wire: String):
  case Vertex           extends NeptuneElement("vertex")
  case Edge             extends NeptuneElement("edge")
  case VertexProperties extends NeptuneElement("vertex_properties")
object NeptuneElement:
  given ReadWriter[NeptuneElement] = enumRW("NeptuneElement", NeptuneElement.values, _.wire)

/** Fingerprint of one table. `value` format depends on `algorithm`. */
final case class Fingerprint(algorithm: FingerprintAlgorithm, value: String)
object Fingerprint:
  given validator: Validator[Fingerprint] = f =>
    if f.algorithm == null then
      List(ValidationError("algorithm", ValidationCode.MissingRequired, "algorithm is required"))
    else
      f.algorithm match
        case FingerprintAlgorithm.SparkMurmur3RowHashSum =>
          if f.value != null && f.value.toLongOption.exists(_.toString == f.value) then Nil
          else
            List(
              ValidationError(
                "value",
                ValidationCode.InvalidValue,
                s"must be a canonical signed 64-bit decimal, was ${f.value}"
              )
            )
  given ReadWriter[Fingerprint] = macroRW[Fingerprint]

/** One column: name, logical type, nullability. The wire field is named `type`. */
final case class ColumnSpec(name: String, `type`: ColumnType, nullable: Boolean)
object ColumnSpec:
  private given ReadWriter[Boolean] = StrictPrimitives.boolean
  given ReadWriter[ColumnSpec]      = macroRW[ColumnSpec]

/** Neptune key roles. See [[NeptuneElement]] for which fields each element needs.
  *
  * Undirected edges (`directed = false`) are stored with `fromColumn < toColumn` by [[IdOrder]] in
  * every row (canonical `a < b` order, as [[Ids.canonicalPair]]); a loader stores one edge and
  * queries traverse both directions. An edge without `idColumn` gets the ID
  * [[LoadManifest.derivedEdgeId]].
  */
final case class NeptuneKeys(
    element: NeptuneElement,
    label: String,
    idColumn: Option[String],
    fromColumn: Option[String],
    toColumn: Option[String],
    directed: Option[Boolean]
)
object NeptuneKeys:
  given ReadWriter[NeptuneKeys] = macroRW[NeptuneKeys]

/** DynamoDB key roles. The table name is `<prefix> + tableSuffix`; the prefix comes from the
  * storage configuration. A `perWindow` table is keyed by (key, window): it must have a `sortKey`,
  * one of `partitionKey` and `sortKey` must be its window column, and the other a non-window
  * column. The window column alone is never a valid key.
  */
final case class DynamoDbKeys(tableSuffix: String, partitionKey: String, sortKey: Option[String])
object DynamoDbKeys:
  given ReadWriter[DynamoDbKeys] = macroRW[DynamoDbKeys]

/** S3 Vectors roles: the vector key, the text to embed (embedding is storage's job), and metadata
  * columns. Vector keys must be unique across the table, so the table must be `global`.
  */
final case class S3VectorsKeys(keyColumn: String, textColumn: String, metadataColumns: List[String])
object S3VectorsKeys:
  given ReadWriter[S3VectorsKeys] = macroRW[S3VectorsKeys]

/** One exported table in a load manifest.
  *
  * @param table
  *   table name, `[a-z][a-z0-9_]{0,127}`, unique within the manifest
  * @param schemaVersion
  *   [[ExportSchemaVersion]] of the rows; the table also carries it as a column
  * @param path
  *   location RELATIVE to the manifest `outputRoot`: `/`-separated, no leading `/`, none of the
  *   characters `\ : % ? #` (percent-encoding is rejected, never decoded), no `..`, `.` or empty
  *   segment
  * @param rows
  *   row count read back from the files, >= 0
  * @param columns
  *   every column of the table, names distinct; must include [[ExportSchemaVersion.ColumnName]] as
  *   a non-nullable int
  * @param windowColumn
  *   column holding the [[WindowLabel]] (non-nullable string); required when `perWindow`
  * @param neptune
  *   present exactly in a `neptune` manifest; likewise `dynamodb` and `s3vectors`; none of the
  *   three in an `s3` manifest
  */
final case class LoadTable(
    table: String,
    schemaVersion: Int,
    path: String,
    format: TableFormat,
    partitionColumns: List[String],
    rows: Long,
    fingerprint: Fingerprint,
    columns: List[ColumnSpec],
    cardinality: TableCardinality,
    windowColumn: Option[String],
    neptune: Option[NeptuneKeys],
    dynamodb: Option[DynamoDbKeys],
    s3vectors: Option[S3VectorsKeys]
)
object LoadTable:
  private given ReadWriter[Int]  = StrictPrimitives.int
  private given ReadWriter[Long] = StrictPrimitives.long
  given ReadWriter[LoadTable]    = macroRW[LoadTable]

  /** Validation of one entry in a manifest for `target`. */
  def errorsFor(target: LoadTarget, t: LoadTable): List[ValidationError] =
    LoadChecks.table(target, t)

/** Versioned load-manifest contract (`scholarchain-load-manifest`, formatVersion 1). One manifest
  * per target store tells a storage loader which exported table feeds the store and which column
  * plays which key role. Producers (spark) write it with [[LoadManifest.write]]; loaders read it
  * with [[LoadManifest.read]], which validates everything below.
  *
  * Contract:
  *   - `outputRoot` is an absolute URI with scheme `s3`, `s3a` or `file`, without user-info,
  *     without a `..`, `.` or empty segment (no `//`; such segments are rejected, never normalized)
  *     and with at most one trailing `/`; table paths are relative to it
  *     ([[LoadManifest.resolve]]). For `s3`/`s3a` the authority is exactly a plain bucket name (no
  *     port); a `file` URI has no authority (`file:/p` or `file:///p`).
  *   - Table paths are disjoint locations: none equals, is nested inside or contains another, none
  *     equals, contains or is nested inside `runRecordPath`, and no segment is `_RUN.json`.
  *     Comparison ignores case and trailing `.` (see `LoadChecks.disjointPaths`).
  *   - Every number and boolean field (`formatVersion`, `schemaVersion`, `rows`, `nullable`) is
  *     required: JSON `null` is rejected, never read as `0` or `false`. Numbers must be integral
  *     JSON numbers in range and booleans JSON `true` or `false`; strings, fractions and other
  *     types are rejected (the one exception is uPickle's quoted form of a Long beyond 2^53).
  *   - `runId` is required and a well-formed [[RunId]]; JSON `null` is rejected.
  *   - Every list field (`tables`, `notes`, `columns`, `partitionColumns`,
  *     `s3vectors.metadataColumns`) is required: JSON `null` is rejected, never read as empty, and
  *     so are `null` entries. Every enum field, including `ColumnSpec.type`, is required.
  *   - `provenance` (the core [[Provenance]] record) is REQUIRED, and so is `runRecordPath`, the
  *     relative path of the run's `_RUN.json` (same path rules as a table path). A loader may
  *     refuse `-dirty` code versions; that policy is not part of this contract.
  *   - Undirected coauthor edges are in canonical order `a < b` by [[IdOrder]].
  *   - Key uniqueness: a `perWindow` table's key is unique only within a window; component,
  *     community and path IDs are window-scoped ([[GraphIds]]); summary and coauthor edge IDs
  *     include the window.
  *   - Idempotency: loading a table again with the same `runId`, `rows` and fingerprint is a skip
  *     ([[LoadManifest.isIdempotentSkip]]). A new `runId` means upsert by key, never delete.
  *     Removing items written by an earlier run is data destruction and a human escalation.
  *   - Numbers: `rows` is a JSON integer written by the uPickle Long codec; fingerprint values are
  *     decimal strings.
  */
final case class LoadManifest(
    manifestFormat: String,
    formatVersion: Int,
    target: LoadTarget,
    runId: RunId,
    outputRoot: String,
    runRecordPath: String,
    provenance: Provenance,
    tables: List[LoadTable],
    notes: List[String]
)
object LoadManifest:
  val FormatName: String          = "scholarchain-load-manifest"
  val CurrentVersion: Int         = 1
  val SupportedVersions: Set[Int] = Set(1)
  val RunRecordFile: String       = "_RUN.json"

  /** Policy version used for [[derivedEdgeId]]. Frozen. */
  val DerivedEdgePolicyVersion: String = "load-manifest-v1"

  /** Build a manifest with the current format name and version, validated. */
  def create(
      target: LoadTarget,
      runId: RunId,
      outputRoot: String,
      runRecordPath: String,
      provenance: Provenance,
      tables: List[LoadTable],
      notes: List[String]
  ): Either[List[ValidationError], LoadManifest] =
    LoadManifest(
      FormatName,
      CurrentVersion,
      target,
      runId,
      outputRoot,
      runRecordPath,
      provenance,
      tables,
      notes
    ).validated

  def write(m: LoadManifest): String = Wire.write(m)

  def read(json: String): Either[List[ValidationError], LoadManifest] =
    Wire.read[LoadManifest](json)

  /** Location of a table: `outputRoot` without trailing `/`, then `/`, then the relative path. */
  def resolve(m: LoadManifest, t: LoadTable): String =
    m.outputRoot.stripSuffix("/") + "/" + t.path

  /** Deterministic Neptune edge ID for an edge row without an `idColumn`:
    * [[GraphEdgeId.of]]`(label, from, to, directed, DerivedEdgePolicyVersion, Nil)`.
    */
  def derivedEdgeId(
      label: String,
      from: String,
      to: String,
      directed: Boolean
  ): Either[List[ValidationError], GraphEdgeId] =
    GraphEdgeId.of(label, from, to, directed, DerivedEdgePolicyVersion, Nil)

  /** True when `incoming` is the same table content already loaded from the same run: same runId,
    * table name, schema version, row count and fingerprint. Anything else is an upsert. Never true
    * when a run ID is null or malformed, or a table or its fingerprint is null.
    */
  def isIdempotentSkip(
      loadedRunId: RunId,
      loaded: LoadTable,
      incomingRunId: RunId,
      incoming: LoadTable
  ): Boolean =
    LoadChecks.runId("runId", loadedRunId).isEmpty &&
      LoadChecks.runId("runId", incomingRunId).isEmpty && loaded != null && incoming != null &&
      loaded.fingerprint != null && loadedRunId.value == incomingRunId.value &&
      loaded.table == incoming.table &&
      loaded.schemaVersion == incoming.schemaVersion && loaded.rows == incoming.rows &&
      loaded.fingerprint == incoming.fingerprint

  given validator: Validator[LoadManifest] = m => LoadChecks.manifest(m)
  private given ReadWriter[Int]            = StrictPrimitives.int
  given ReadWriter[LoadManifest]           = Wire.checked(macroRW[LoadManifest])
