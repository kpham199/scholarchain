package scholarchain.core

import scholarchain.core.Ids.*
import scholarchain.core.Validation.*

/** Validation rules of the load-manifest contract ([[LoadManifest]]).
  *
  * Null safety: every rule returns errors and never throws, whatever field is `null` (a JSON `null`
  * decodes to a Scala `null` for list, record, string and enum fields). A `null` list is rejected
  * (it is never read as empty), and so are `null` list entries, `null` enum values and a `null`
  * Option field.
  */
private[core] object LoadChecks:
  private def err(path: String, code: ValidationCode, msg: String): List[ValidationError] =
    List(ValidationError(path, code, msg))

  private def prefixed(prefix: String, es: List[ValidationError]): List[ValidationError] =
    es.map(e => e.copy(path = s"$prefix.${e.path}"))

  private def when(cond: Boolean)(es: => List[ValidationError]): List[ValidationError] =
    if cond then es else Nil

  /** A required (non-Option) reference that must not be null. */
  private def required(path: String, x: Any): List[ValidationError] =
    when(x == null)(err(path, ValidationCode.MissingRequired, "required, must not be null"))

  /** A required list: JSON `null` is not an empty list, and no entry is null. */
  private def requiredList(path: String, xs: List[?]): List[ValidationError] =
    if xs == null then err(path, ValidationCode.MissingRequired, "required list, must not be null")
    else when(xs.exists(_ == null))(err(path, ValidationCode.MissingRequired, "null list entry"))

  /** An Option field must be `None` or `Some`, never `null`. */
  private def notNullOption(path: String, o: Option[?]): List[ValidationError] =
    when(o == null)(err(path, ValidationCode.InvalidValue, "must be absent or a value, not null"))

  /** A null Option reads as `None` so that the remaining rules never throw. */
  private def opt[A](o: Option[A]): Option[A] = if o == null then None else o

  /** A null list reads as empty so that the remaining rules never throw. */
  private def lst[A](xs: List[A]): List[A] = if xs == null then Nil else xs

  private val TableName      = "[a-z][a-z0-9_]{0,127}"
  private val SuffixPattern  = "[A-Za-z0-9_.-]{1,200}"
  private val OutputSchemes  = Set("s3", "s3a", "file")
  private val KeyColumnTypes = Set(ColumnType.StringType, ColumnType.LongType, ColumnType.IntType)

  /** Plain S3 bucket name (general purpose bucket naming shape): 3 to 63 characters of lower-case
    * letters, digits, `.` and `-`, starting and ending with a letter or digit, no `..`, and not
    * shaped like an IPv4 address. No user-info, no port.
    */
  private val BucketName = "[a-z0-9][a-z0-9.-]{1,61}[a-z0-9]"
  private val IpV4Shape  = "[0-9]+\\.[0-9]+\\.[0-9]+\\.[0-9]+"

  private def plainBucket(auth: String): Boolean =
    auth.matches(BucketName) && !auth.contains("..") && !auth.matches(IpV4Shape)

  /** Absolute URI with scheme s3, s3a or file.
    *   - No user-info (credentials) for any scheme.
    *   - s3 and s3a: the authority is exactly a plain bucket name ([[BucketName]]): no user-info,
    *     no port, nothing else.
    *   - file: no authority at all (`file:/p` or `file:///p`), and an absolute path; a host,
    *     `localhost` or a drive letter in the authority (`file://C:/x`) is rejected.
    *   - The path (percent-decoded) has no `..`, `.` or empty segment (no `//`); one trailing `/`
    *     is allowed and is dropped by [[LoadManifest.resolve]]. Such segments are rejected, never
    *     normalized.
    */
  def outputRoot(path: String, s: String): List[ValidationError] =
    val uri = Option(s).flatMap(x => scala.util.Try(new java.net.URI(x)).toOption)
    uri match
      case None    => err(path, ValidationCode.InvalidValue, s"not a valid URI: $s")
      case Some(u) =>
        val scheme = Option(u.getScheme).getOrElse("")
        val p      = Option(u.getPath).getOrElse("")
        val auth   = Option(u.getRawAuthority).getOrElse("")
        // Segments after the leading '/', without one trailing '/'.
        val inner = p.split("/", -1).toList.drop(1)
        val body  = if inner.lastOption.contains("") then inner.init else inner
        if u.getRawUserInfo != null || auth.contains("@") then
          // Checked first and never echoed: the value may hold credentials.
          err(path, ValidationCode.InvalidValue, "must not contain user-info (credentials)")
        else if !OutputSchemes.contains(scheme) then
          err(path, ValidationCode.InvalidValue, s"URI scheme must be s3, s3a or file: $s")
        else if u.isOpaque || u.getRawQuery != null || u.getRawFragment != null then
          err(path, ValidationCode.InvalidValue, s"must be a hierarchical URI without query: $s")
        else if scheme != "file" && auth.isEmpty then
          err(path, ValidationCode.InvalidValue, s"$scheme URI needs a bucket: $s")
        else if scheme != "file" && !plainBucket(auth) then
          err(
            path,
            ValidationCode.InvalidValue,
            s"$scheme authority must be a plain bucket name ($BucketName, no port): $s"
          )
        else if scheme == "file" && auth.nonEmpty then
          err(path, ValidationCode.InvalidValue, s"file URI must not have a host: $s")
        else if scheme == "file" && !p.startsWith("/") then
          err(path, ValidationCode.InvalidValue, s"file URI needs an absolute path: $s")
        else if p.split("/").contains("..") then
          err(path, ValidationCode.InvalidValue, s"must not contain '..': $s")
        else if p.split("/").contains(".") then
          err(path, ValidationCode.InvalidValue, s"must not contain a '.' segment: $s")
        else if body.contains("") then
          err(path, ValidationCode.InvalidValue, s"must not contain an empty segment (//): $s")
        else Nil

  /** Characters a relative path must not contain: `\` and `:` (drive letters, schemes), `%`
    * (percent-encoding is rejected, never decoded, so `%2e%2e` cannot become `..` in a URI
    * consumer), `?` and `#` (they would start a query or a fragment).
    */
  private val ForbiddenPathChars: Set[Char] = Set('\\', ':', '%', '?', '#')

  /** Path relative to `outputRoot`: no leading `/`, none of the characters `\ : % ? #`, no `..`,
    * `.` or empty segment, and a valid token.
    */
  def relativePath(path: String, s: String): List[ValidationError] =
    val segments = Option(s).getOrElse("").split("/", -1).toList
    if s == null || s.isEmpty then err(path, ValidationCode.MissingRequired, "must not be blank")
    else if s.startsWith("/") || s.exists(ForbiddenPathChars.contains) then
      err(
        path,
        ValidationCode.InvalidValue,
        s"must be relative (no leading /) and contain none of \\ : % ? #: $s"
      )
    else if segments.exists(seg => seg.isEmpty || seg == "." || seg == "..") then
      err(path, ValidationCode.InvalidValue, s"must not contain '..', '.' or empty segments: $s")
    else token(path, s)

  def table(target: LoadTarget, t: LoadTable): List[ValidationError] =
    if t == null then err("table", ValidationCode.MissingRequired, "table entry must not be null")
    else if target == null then err("target", ValidationCode.MissingRequired, "required")
    else tableChecks(target, t)

  private def tableChecks(target: LoadTarget, t: LoadTable): List[ValidationError] =
    val cols         = lst(t.columns).filter(_ != null)
    val byName       = cols.map(c => c.name -> c).toMap
    val partitions   = lst(t.partitionColumns)
    val perWindow    = t.cardinality == TableCardinality.PerWindow
    val where        = s"a ${target.wire} manifest"
    val windowColumn = opt(t.windowColumn)

    def declared(path: String, name: String): List[ValidationError] =
      when(!byName.contains(name))(
        err(path, ValidationCode.InvalidValue, s"column $name is not declared in columns")
      )

    def keyColumn(path: String, name: String): List[ValidationError] =
      val ok = byName.get(name).exists(c => !c.nullable && KeyColumnTypes.contains(c.`type`))
      declared(path, name) ++ when(byName.contains(name) && !ok)(
        err(path, ValidationCode.InvalidValue, s"key column $name must be non-null string/long/int")
      )

    def absent(path: String, o: Option[?]): List[ValidationError] =
      when(opt(o).isDefined)(err(path, ValidationCode.InvalidValue, s"not allowed in $where"))

    def present[K](path: String, o: Option[K])(
        check: K => List[ValidationError]
    ): List[ValidationError] =
      opt(o) match
        case Some(k) if k != null => check(k)
        case _ => err(path, ValidationCode.MissingRequired, s"required in $where")

    def neptune(k: NeptuneKeys): List[ValidationError] =
      val element    = Option(k.element).map(_.wire).getOrElse("Neptune element")
      val idColumn   = opt(k.idColumn)
      val fromColumn = opt(k.fromColumn)
      val toColumn   = opt(k.toColumn)
      val directed   = opt(k.directed)

      def need(field: String, o: Option[String]): List[ValidationError] =
        o.fold(err(s"neptune.$field", ValidationCode.MissingRequired, s"required for $element"))(
          keyColumn(s"neptune.$field", _)
        )
      def forbid(field: String, o: Option[?]): List[ValidationError] =
        when(o.isDefined)(
          err(s"neptune.$field", ValidationCode.InvalidValue, s"not allowed for $element")
        )
      val isEdge   = k.element == NeptuneElement.Edge
      val isVertex = !isEdge
      val sameEnds = fromColumn.isDefined && fromColumn == toColumn

      val nulls = List(
        required("neptune.element", k.element),
        notNullOption("neptune.idColumn", k.idColumn),
        notNullOption("neptune.fromColumn", k.fromColumn),
        notNullOption("neptune.toColumn", k.toColumn),
        notNullOption("neptune.directed", k.directed)
      ).flatten

      val roles = List(
        when(isVertex)(need("idColumn", idColumn)),
        when(isVertex)(forbid("fromColumn", fromColumn)),
        when(isVertex)(forbid("toColumn", toColumn)),
        when(isVertex)(forbid("directed", directed)),
        when(isEdge)(idColumn.toList.flatMap(keyColumn("neptune.idColumn", _))),
        when(isEdge)(need("fromColumn", fromColumn)),
        when(isEdge)(need("toColumn", toColumn)),
        when(isEdge && directed.isEmpty)(
          err("neptune.directed", ValidationCode.MissingRequired, "required for edge")
        ),
        when(isEdge && sameEnds)(
          err("neptune.toColumn", ValidationCode.InvalidValue, "must differ from fromColumn")
        )
      ).flatten

      val scope = when(perWindow && k.element != NeptuneElement.VertexProperties)(
        err("cardinality", ValidationCode.InvalidValue, s"a Neptune $element must be global")
      )
      nulls ++ token("neptune.label", k.label) ++ roles ++ scope

    def dynamodb(k: DynamoDbKeys): List[ValidationError] =
      val suffixOk = k.tableSuffix != null && k.tableSuffix.matches(SuffixPattern)
      val sortKey  = opt(k.sortKey)
      // perWindow: the item key is (key, window), so one key attribute is the window column and
      // the other a different, non-window column. The window column alone is never the key.
      val windowKeyed =
        windowColumn.exists(w => sortKey.isDefined && (k.partitionKey == w || sortKey.contains(w)))
      List(
        notNullOption("dynamodb.sortKey", k.sortKey),
        when(!suffixOk)(
          err("dynamodb.tableSuffix", ValidationCode.InvalidValue, s"must match $SuffixPattern")
        ),
        keyColumn("dynamodb.partitionKey", k.partitionKey),
        sortKey.toList.flatMap(keyColumn("dynamodb.sortKey", _)),
        when(sortKey.contains(k.partitionKey))(
          err("dynamodb.sortKey", ValidationCode.InvalidValue, "must differ from partitionKey")
        ),
        when(perWindow && windowColumn.isDefined && !windowKeyed)(
          err(
            "dynamodb.sortKey",
            ValidationCode.InvalidValue,
            "a perWindow table is keyed by (key, window): the window column must be the sortKey " +
              "or the partitionKey, and the other key a non-window column"
          )
        )
      ).flatten

    def s3vectors(k: S3VectorsKeys): List[ValidationError] =
      val metadata = lst(k.metadataColumns)
      val textOk   = byName.get(k.textColumn).forall(_.`type` == ColumnType.StringType)
      List(
        requiredList("s3vectors.metadataColumns", k.metadataColumns),
        keyColumn("s3vectors.keyColumn", k.keyColumn),
        declared("s3vectors.textColumn", k.textColumn),
        when(!textOk)(
          err("s3vectors.textColumn", ValidationCode.InvalidValue, "must be a string column")
        ),
        metadata.flatMap(declared("s3vectors.metadataColumns", _)),
        distinct("s3vectors.metadataColumns", metadata),
        when(perWindow)(
          err("cardinality", ValidationCode.InvalidValue, "S3 Vectors keys must be global")
        )
      ).flatten

    val keys = target match
      case LoadTarget.Neptune =>
        List(
          present("neptune", t.neptune)(neptune),
          absent("dynamodb", t.dynamodb),
          absent("s3vectors", t.s3vectors)
        ).flatten
      case LoadTarget.DynamoDb =>
        List(
          absent("neptune", t.neptune),
          present("dynamodb", t.dynamodb)(dynamodb),
          absent("s3vectors", t.s3vectors)
        ).flatten
      case LoadTarget.S3Vectors =>
        List(
          absent("neptune", t.neptune),
          absent("dynamodb", t.dynamodb),
          present("s3vectors", t.s3vectors)(s3vectors)
        ).flatten
      case LoadTarget.S3 =>
        List(
          absent("neptune", t.neptune),
          absent("dynamodb", t.dynamodb),
          absent("s3vectors", t.s3vectors)
        ).flatten

    val stampName = ExportSchemaVersion.ColumnName
    val stampOk   = byName.get(stampName).exists(c => c.`type` == ColumnType.IntType && !c.nullable)
    val window    = windowColumn.flatMap(byName.get)
    val windowOk  = window.forall(c => c.`type` == ColumnType.StringType && !c.nullable)
    val nameOk    = t.table != null && t.table.matches(TableName)
    val versionOk = ExportSchemaVersion.Supported.contains(t.schemaVersion)

    val fingerprintErrors =
      if t.fingerprint == null then
        err("fingerprint", ValidationCode.MissingRequired, "fingerprint is required")
      else prefixed("fingerprint", Fingerprint.validator.errors(t.fingerprint))

    val nullFields = List(
      requiredList("columns", t.columns),
      requiredList("partitionColumns", t.partitionColumns),
      notNullOption("windowColumn", t.windowColumn),
      notNullOption("neptune", t.neptune),
      notNullOption("dynamodb", t.dynamodb),
      notNullOption("s3vectors", t.s3vectors),
      cols.flatMap(c => required("columns.type", c.`type`))
    ).flatten

    List(
      nullFields,
      when(!nameOk)(err("table", ValidationCode.InvalidValue, s"must match $TableName")),
      when(!versionOk)(
        err(
          "schemaVersion",
          ValidationCode.UnsupportedSchemaVersion,
          s"unsupported export schema version ${t.schemaVersion}"
        )
      ),
      relativePath("path", t.path),
      when(t.format == null)(err("format", ValidationCode.MissingRequired, "required")),
      when(t.columns != null && cols.isEmpty)(
        err("columns", ValidationCode.MissingRequired, "at least one column")
      ),
      cols.flatMap(c => token("columns.name", c.name)),
      distinct("columns.name", cols.map(_.name)),
      when(!stampOk)(
        err("columns", ValidationCode.MissingRequired, s"needs $stampName as a non-null int")
      ),
      partitions.flatMap(declared("partitionColumns", _)),
      distinct("partitionColumns", partitions),
      when(t.rows < 0)(err("rows", ValidationCode.InvalidValue, s"must be >= 0: ${t.rows}")),
      fingerprintErrors,
      when(t.cardinality == null)(err("cardinality", ValidationCode.MissingRequired, "required")),
      windowColumn.toList.flatMap(declared("windowColumn", _)),
      when(!windowOk)(
        err("windowColumn", ValidationCode.InvalidValue, "must be a non-null string column")
      ),
      when(perWindow && windowColumn.isEmpty)(
        err("windowColumn", ValidationCode.MissingRequired, "perWindow requires windowColumn")
      ),
      keys
    ).flatten

  /** `runId`: required (never null) and a well-formed [[RunId]]. */
  def runId(path: String, r: RunId): List[ValidationError] =
    val s = r.value
    if s == null then err(path, ValidationCode.MissingRequired, "runId is required")
    else RunId.parse(s).left.getOrElse(Nil).map(_.copy(path = path))

  /** Location key of a valid relative path, for overlap checks: per segment, Unicode NFC, lower
    * case (`Locale.ROOT`), trailing `.` characters removed. Case-insensitive file systems (Windows,
    * macOS) and Windows' trailing-dot stripping map such variants to the same file.
    */
  private def locationKey(p: String): List[String] =
    p.split("/", -1)
      .toList
      .map(seg =>
        java.text.Normalizer
          .normalize(seg, java.text.Normalizer.Form.NFC)
          .toLowerCase(java.util.Locale.ROOT)
          .replaceAll("\\.+$", "")
      )

  /** Table paths must be disjoint locations: no table path equals, is nested inside, or contains
    * another table's path, and none equals, contains or is nested inside `runRecordPath`; no
    * segment of a table path is the run record file name. All comparisons use [[locationKey]], so
    * case and trailing-dot variants count as the same location. Only paths that pass
    * [[relativePath]] are compared (`.`, `..`, empty segments and `%` are already rejected there).
    */
  private def disjointPaths(m: LoadManifest, tables: List[LoadTable]): List[ValidationError] =
    def valid(p: String): Boolean = p != null && relativePath("path", p).isEmpty
    val runKey                    = Option(m.runRecordPath).filter(valid).map(locationKey)
    val runFileKey                = locationKey(LoadManifest.RunRecordFile)
    val located                   = tables.zipWithIndex.collect {
      case (t, i) if t != null && valid(t.path) => (i, locationKey(t.path))
    }
    def overlap(a: List[String], b: List[String]): Boolean = a.startsWith(b) || b.startsWith(a)
    located.flatMap { (i, k) =>
      val others = located.collect { case (j, kj) if j != i && overlap(k, kj) => j }
      val record = k.exists(runFileKey.contains) || runKey.exists(overlap(k, _))
      List(
        others.headOption.toList.flatMap(j =>
          err(
            s"tables[$i].path",
            ValidationCode.InvalidValue,
            s"overlaps tables[$j].path (equal, nested or containing; case and trailing '.' ignored)"
          )
        ),
        when(record)(
          err(
            s"tables[$i].path",
            ValidationCode.InvalidValue,
            s"must not equal, contain or alias the run record (${LoadManifest.RunRecordFile})"
          )
        )
      ).flatten
    }

  def manifest(m: LoadManifest): List[ValidationError] =
    val tables     = lst(m.tables)
    val names      = tables.filter(_ != null).map(_.table).filter(_ != null)
    val duplicates = names.groupBy(identity).filter(_._2.size > 1).keys.toList
    val runRecord  = relativePath("runRecordPath", m.runRecordPath)
    val lastPart   = Option(m.runRecordPath).map(_.split("/").last)
    val runFileOk  = runRecord.nonEmpty || lastPart.contains(LoadManifest.RunRecordFile)
    List(
      when(m.manifestFormat != LoadManifest.FormatName)(
        err("manifestFormat", ValidationCode.InvalidValue, s"must be ${LoadManifest.FormatName}")
      ),
      when(!LoadManifest.SupportedVersions.contains(m.formatVersion))(
        err(
          "formatVersion",
          ValidationCode.UnsupportedSchemaVersion,
          s"unsupported load-manifest format version ${m.formatVersion}"
        )
      ),
      when(m.target == null)(err("target", ValidationCode.MissingRequired, "required")),
      runId("runId", m.runId),
      outputRoot("outputRoot", m.outputRoot),
      runRecord,
      when(!runFileOk)(
        err("runRecordPath", ValidationCode.InvalidValue, "must point to _RUN.json")
      ),
      provenance("provenance", m.provenance),
      requiredList("tables", m.tables),
      when(m.tables != null && tables.isEmpty)(
        err("tables", ValidationCode.MissingRequired, "at least one table")
      ),
      duplicates
        .sorted(using IdOrder)
        .flatMap(n => err("tables.table", ValidationCode.InvalidValue, s"duplicate: $n")),
      when(m.target != null)(
        tables.zipWithIndex.flatMap { (t, i) =>
          // A null entry is reported by requiredList("tables", ...).
          if t == null then Nil else prefixed(s"tables[$i]", table(m.target, t))
        }
      ),
      disjointPaths(m, tables),
      requiredList("notes", m.notes),
      lst(m.notes).filter(_ != null).flatMap(nonBlank("notes", _))
    ).flatten
