package scholarchain.storage

import java.io.{ByteArrayInputStream, EOFException}
import org.apache.parquet.example.data.Group
import org.apache.parquet.hadoop.api.ReadSupport
import org.apache.parquet.hadoop.example.GroupReadSupport
import org.apache.parquet.hadoop.metadata.CompressionCodecName
import org.apache.parquet.hadoop.{ParquetFileReader, ParquetReader}
import org.apache.parquet.io.{DelegatingSeekableInputStream, InputFile, SeekableInputStream}
import org.apache.parquet.schema.PrimitiveType.PrimitiveTypeName
import org.apache.parquet.schema.{LogicalTypeAnnotation, MessageType, PrimitiveType, Type}
import scala.jdk.CollectionConverters.*
import scala.util.control.NonFatal
import scholarchain.core.*

/** A [[ByteArrayInputStream]] whose position can be read and set (bounded by the array). */
private[storage] final class PositionedBytes(bytes: Array[Byte])
    extends ByteArrayInputStream(bytes):
  def position: Long = pos.toLong

  def seekTo(p: Long): Unit =
    if p < 0L || p > count.toLong then throw new EOFException(s"seek to $p outside 0..$count")
    pos = p.toInt

/** Parquet [[SeekableInputStream]] over an in-memory byte array. */
final class ByteArraySeekableInputStream private[storage] (s: PositionedBytes)
    extends DelegatingSeekableInputStream(s):
  override def getPos(): Long           = s.position
  override def seek(newPos: Long): Unit = s.seekTo(newPos)

object ByteArraySeekableInputStream:
  def apply(bytes: Array[Byte]): ByteArraySeekableInputStream =
    new ByteArraySeekableInputStream(new PositionedBytes(bytes))

/** Parquet [[InputFile]] over the bytes of one object fetched through [[ObjectStore.get]]. No
  * Hadoop FileSystem and no hadoop-aws are involved.
  */
final class ByteArrayInputFile(bytes: Array[Byte]) extends InputFile:
  def getLength(): Long                = bytes.length.toLong
  def newStream(): SeekableInputStream = ByteArraySeekableInputStream(bytes)

/** Parquet example record reader (`GroupReadSupport`, `Group` records) over an [[InputFile]]. */
private final class GroupReaderBuilder(file: InputFile) extends ParquetReader.Builder[Group](file):
  override protected def getReadSupport(): ReadSupport[Group] = new GroupReadSupport()

/** Bounds and codecs of [[ParquetRowSource]].
  *
  * @param maxObjectBytes
  *   largest object read. A larger object is refused from its listed size, before it is fetched,
  *   and again on the fetched bytes. One object is held in memory at a time.
  * @param maxObjectsPerTable
  *   largest number of objects under one table location (the listing stops after one more)
  * @param codecs
  *   compression codecs read; any other codec in a footer is refused before decompression
  * @param maxUncompressedBytes
  *   largest decoded (uncompressed) size of one file: the sum of `totalUncompressedSize` over every
  *   column chunk of every row group in the footer, checked before any page is read
  */
final case class ParquetLimits(
    maxObjectBytes: Long = ParquetLimits.DefaultMaxObjectBytes,
    maxObjectsPerTable: Int = ParquetLimits.DefaultMaxObjectsPerTable,
    codecs: Set[CompressionCodecName] = ParquetLimits.DefaultCodecs,
    maxUncompressedBytes: Long = ParquetLimits.DefaultMaxUncompressedBytes
):
  require(maxObjectBytes >= 1L && maxObjectBytes <= Int.MaxValue - 8L, "maxObjectBytes")
  require(maxObjectsPerTable >= 1, "maxObjectsPerTable")
  require(maxUncompressedBytes >= 1L, "maxUncompressedBytes")

object ParquetLimits:

  /** 128 MiB: Parquet's default row-group size (`parquet.block.size`), which Spark keeps, so a
    * normally written part file of one row group fits. The object, its decompressed pages and the
    * decoded rows of one file must fit the loader task's heap together.
    */
  val DefaultMaxObjectBytes: Long = 128L * 1024L * 1024L

  /** Spark writes at most (tasks x partition directories) part files per table. */
  val DefaultMaxObjectsPerTable: Int = 10000

  /** Spark's default codec (snappy, through snappy-java) and uncompressed. ZSTD is refused because
    * zstd-jni is excluded from the build. GZIP, LZ4_RAW, LZ4, LZO and BROTLI are refused because no
    * test exercises them with the chosen Hadoop jars.
    */
  val DefaultCodecs: Set[CompressionCodecName] =
    Set(CompressionCodecName.UNCOMPRESSED, CompressionCodecName.SNAPPY)

  /** 1 GiB, 8 times [[DefaultMaxObjectBytes]]. A normal Spark snappy part file decodes to about 1.5
    * to 4 times its size, so a 128 MiB file stays well under it; a crafted footer declaring huge
    * pages is refused before allocation. Residual: parquet-mr allocates per page from the page
    * header, which this check does not see; a file whose page headers disagree with its footer is
    * not caught here.
    */
  val DefaultMaxUncompressedBytes: Long = 1024L * 1024L * 1024L

/** Why a Parquet table read was refused. Any error means no row of the table is returned. */
enum ParquetReadError:
  case UnsupportedLocation(location: String, reason: String)
  case ListFailed(prefix: String, failure: StoreFailure)
  case TooManyObjects(prefix: String, maxObjects: Int)
  case UnexpectedObject(key: String, reason: String)
  case BadPartitionValue(key: String, column: String, detail: String)
  case ObjectTooLarge(key: String, bytes: Long, maxBytes: Long)
  case DecodedTooLarge(key: String, uncompressedBytes: Long, maxBytes: Long)
  case ObjectMissing(key: String)
  case GetFailed(key: String, failure: StoreFailure)
  case UnsupportedCodec(key: String, codec: String)
  case MissingColumn(key: String, column: String)
  case UndeclaredColumn(key: String, column: String)
  case PartitionColumnInFile(key: String, column: String)
  case UnsupportedColumnType(key: String, column: String, expected: String, found: String)
  case NullArrayElement(key: String, column: String)
  case TooManyRows(table: String, manifestRows: Long)
  case Corrupt(key: String, detail: String)
  case MissingRuntimeClass(key: String, detail: String)

  def message: String = s"Parquet read refused, nothing loaded: $this"

/** Production [[TableRowSource]]: reads the Spark Parquet export of one table through the
  * [[ObjectStore]] port (S3 `ListObjectsV2` and `GetObject`), with the parquet example record API
  * (`GroupReadSupport`) over [[ByteArrayInputFile]]. No Avro, no Hadoop FileSystem.
  *
  * Layout (spark `Export`): the table location is `LoadManifest.resolve(manifest, table)`, an
  * `s3://` or `s3a://` URI in one of `allowedBuckets`. Under it, data files sit in Hive partition
  * directories, one `column=value` segment per entry of `partitionColumns` in order (values
  * percent-escaped as Spark does; `__HIVE_DEFAULT_PARTITION__` is null), and end in `.parquet`.
  * Segments starting with `.`, or with `_` and holding no `=`, are hidden (`_SUCCESS`, committer
  * files) and skipped, as are zero-byte keys ending in `/`. Partition columns come from the
  * directory and must not be stored in the file. Files are read in key order.
  *
  * Column mapping (Spark 4 Parquet writer, default non-legacy format):
  *   - string: BINARY annotated STRING; long: INT64; int: INT32 (no annotation, or a signed INT of
  *     the same width); double: DOUBLE; boolean: BOOLEAN;
  *   - array<T>: the 3-level LIST group (`group (LIST) { repeated group list { element } }`) with
  *     an element of the scalar mapping above. A null element is refused (core rule).
  *   - a value absent in a record (optional field) is [[Cell.Null]]; nullability is then checked by
  *     [[RowChecks]].
  *
  * Fails closed with a [[ParquetReadError]] and no rows: a location outside the allowed buckets or
  * not on S3, a listing over the object bound, an unexpected object, an object over the size bound
  * (never fetched), a codec outside `limits.codecs` or a declared uncompressed size over
  * `limits.maxUncompressedBytes` (both checked on the footer before any page is decompressed), a
  * missing, undeclared or differently typed column, a corrupt file, more rows than the manifest
  * declares, or a missing runtime class.
  *
  * Heap: while one file is decoded, at most `limits.maxObjectBytes` (its bytes) plus the pages
  * parquet-mr decompresses for it (declared total at most `limits.maxUncompressedBytes`) are held
  * transiently. The decoded rows of the table are kept and returned: at most `table.rows` rows, so
  * the retained size is about `table.rows` times the decoded row size (the JVM objects of every
  * cell, several times the Parquet bytes). There is no bound across tables here; see
  * [[LoadGuard.readTables]].
  */
final class ParquetRowSource(
    store: ObjectStore,
    retry: Retry,
    val allowedBuckets: Set[String],
    val limits: ParquetLimits = ParquetLimits()
) extends TableRowSource:
  import ParquetReadError.*
  import ParquetRowSource.*

  def rows(manifest: LoadManifest, table: LoadTable): Either[String, Seq[Row]] =
    read(manifest, table).left.map(_.message)

  def read(manifest: LoadManifest, table: LoadTable): Either[ParquetReadError, Seq[Row]] =
    for
      loc    <- location(LoadManifest.resolve(manifest, table))
      listed <- retry
        .run(store.list(loc.bucket, loc.prefix, limits.maxObjectsPerTable))
        .left
        .map(ListFailed(loc.prefix, _))
      _ <-
        if listed.size > limits.maxObjectsPerTable then
          Left(TooManyObjects(loc.prefix, limits.maxObjectsPerTable))
        else Right(())
      found <- collect(listed.sortBy(_.key))(o => dataFile(loc.prefix, table, o))
      files = found.flatten
      _    <- collect(files)(sizeCheck)
      rows <- readAll(loc.bucket, table, files)
    yield rows

  private def location(uri: String): Either[ParquetReadError, Location] = uri match
    case S3Uri(_, bucket, path) if allowedBuckets.contains(bucket) =>
      Right(Location(bucket, path.stripSuffix("/") + "/"))
    case S3Uri(_, bucket, _) =>
      Left(UnsupportedLocation(uri, s"bucket $bucket is not an allowed bucket"))
    case _ => Left(UnsupportedLocation(uri, "only s3:// and s3a:// table locations are read"))

  private def sizeCheck(f: DataFile): Either[ParquetReadError, Unit] =
    if f.size > limits.maxObjectBytes then
      Left(ObjectTooLarge(f.key, f.size, limits.maxObjectBytes))
    else Right(())

  /** None for a hidden object or a directory marker. */
  private def dataFile(
      prefix: String,
      table: LoadTable,
      o: ListedObject
  ): Either[ParquetReadError, Option[DataFile]] =
    val rel  = o.key.stripPrefix(prefix)
    val segs = rel.split("/", -1).toList
    if !o.key.startsWith(prefix) then Left(UnexpectedObject(o.key, s"not under $prefix"))
    else if segs.exists(hidden) then Right(None)
    else if o.key.endsWith("/") && o.size == 0L then Right(None)
    else if segs.size != table.partitionColumns.size + 1 then
      Left(
        UnexpectedObject(
          o.key,
          s"expected the partition directories ${table.partitionColumns.mkString("/")} and a file"
        )
      )
    else if !segs.last.endsWith(".parquet") || segs.last == ".parquet" then
      Left(UnexpectedObject(o.key, "not a .parquet data file"))
    else
      val dirs  = table.partitionColumns.zip(segs.init)
      val parts = collect(dirs)((col, seg) => partition(o.key, table, col, seg))
      parts.map(pv => Some(DataFile(o.key, o.size, pv.toMap)))

  private def partition(
      key: String,
      table: LoadTable,
      col: String,
      seg: String
  ): Either[ParquetReadError, (String, Cell)] =
    val p = col + "="
    table.columns.find(_.name == col) match
      case None                          => Left(MissingColumn(key, col))
      case Some(_) if !seg.startsWith(p) =>
        Left(UnexpectedObject(key, s"partition directory $seg is not $col=<value>"))
      case Some(spec) =>
        val cell = partitionCell(spec, seg.drop(p.length))
        cell.left.map(BadPartitionValue(key, col, _)).map(col -> _)

  private def readAll(
      bucket: String,
      table: LoadTable,
      files: List[DataFile]
  ): Either[ParquetReadError, Seq[Row]] =
    val out                           = Vector.newBuilder[Row]
    var total                         = 0L
    var err: Option[ParquetReadError] = None
    val it                            = files.iterator
    while err.isEmpty && it.hasNext do
      val f = it.next()
      fetch(bucket, f).flatMap(bytes => decode(table, f, bytes, table.rows - total)) match
        case Left(e)   => err = Some(e)
        case Right(rs) =>
          out ++= rs
          total += rs.size
    err.toLeft(out.result())

  private def fetch(bucket: String, f: DataFile): Either[ParquetReadError, Array[Byte]] =
    retry
      .run(store.get(bucket, f.key))
      .left
      .map(GetFailed(f.key, _))
      .flatMap(_.toRight(ObjectMissing(f.key)))
      .flatMap { b =>
        if b.length.toLong > limits.maxObjectBytes then
          Left(ObjectTooLarge(f.key, b.length.toLong, limits.maxObjectBytes))
        else Right(b)
      }

  /** Rows of one file. `budget` is how many rows the manifest still allows. */
  private def decode(
      table: LoadTable,
      f: DataFile,
      bytes: Array[Byte],
      budget: Long
  ): Either[ParquetReadError, Vector[Row]] =
    try
      val file   = ByteArrayInputFile(bytes)
      val footer =
        val r = ParquetFileReader.open(file)
        try r.getFooter
        finally r.close()
      val blocks = footer.getBlocks.asScala.toList
      val chunks = blocks.flatMap(_.getColumns.asScala)
      val codecs = chunks.map(_.getCodec).distinct
      val sizes  = chunks.map(_.getTotalUncompressedSize)
      codecs.find(c => !limits.codecs.contains(c)) match
        case Some(c) => Left(UnsupportedCodec(f.key, c.name()))
        case None    =>
          val decoded = decodedSize(f.key, sizes, limits.maxUncompressedBytes)
          val planned = decoded.flatMap(_ => plan(f, table, footer.getFileMetaData.getSchema))
          planned.flatMap { cols =>
            val declared = blocks.map(_.getRowCount).sum
            if declared > budget then Left(TooManyRows(table.table, table.rows))
            else
              val reader = GroupReaderBuilder(file).build()
              try records(f, cols, reader, declared)
              finally reader.close()
          }
    catch
      case e: LinkageError => Left(MissingRuntimeClass(f.key, describe(e)))
      case NonFatal(e)     => Left(Corrupt(f.key, describe(e)))

  private def records(
      f: DataFile,
      cols: List[Plan],
      reader: ParquetReader[Group],
      declared: Long
  ): Either[ParquetReadError, Vector[Row]] =
    val out                           = Vector.newBuilder[Row]
    var n                             = 0L
    var err: Option[ParquetReadError] = None
    var g                             = reader.read()
    while err.isEmpty && g != null do
      if n >= declared then err = Some(Corrupt(f.key, s"more records than the $declared declared"))
      else
        toRow(f, cols, g) match
          case Left(e)  => err = Some(e)
          case Right(r) =>
            out += r
            n += 1
            g = reader.read()
    err match
      case Some(e)               => Left(e)
      case None if n != declared =>
        Left(Corrupt(f.key, s"read $n records, the footer declares $declared"))
      case None => Right(out.result())

  /** How each declared column is read from this file. */
  private def plan(
      f: DataFile,
      table: LoadTable,
      schema: MessageType
  ): Either[ParquetReadError, List[Plan]] =
    val declared = table.columns.map(_.name).toSet
    val inFile   = schema.getFields.asScala.toList.map(_.getName)
    val extra    = inFile.find(n => !declared.contains(n))
    val stored   = inFile.find(n => f.partitions.contains(n))
    (extra, stored) match
      case (Some(n), _) => Left(UndeclaredColumn(f.key, n))
      case (_, Some(n)) => Left(PartitionColumnInFile(f.key, n))
      case _            =>
        collect[ColumnSpec, Plan, ParquetReadError](table.columns)(spec => column(f, schema, spec))

  private def column(
      f: DataFile,
      schema: MessageType,
      spec: ColumnSpec
  ): Either[ParquetReadError, Plan] =
    f.partitions.get(spec.name) match
      case Some(cell)                               => Right(Plan.Partition(spec, cell))
      case None if !schema.containsField(spec.name) => Left(MissingColumn(f.key, spec.name))
      case None                                     =>
        val index  = schema.getFieldIndex(spec.name)
        val actual = schema.getType(index)
        if shapeMatches(spec.`type`, actual) then Right(Plan.Field(spec, index))
        else
          val found = actual.toString.replaceAll("\\s+", " ").trim
          Left(UnsupportedColumnType(f.key, spec.name, spec.`type`.wire, found))

  private def toRow(f: DataFile, cols: List[Plan], g: Group): Either[ParquetReadError, Row] =
    collect[Plan, (String, Cell), ParquetReadError](cols) {
      case Plan.Partition(spec, cell) => Right(spec.name -> cell)
      case Plan.Field(spec, i)        => field(f, spec, g, i).map(spec.name -> _)
    }.map(cs => Row(cs.toMap))

  private def field(
      f: DataFile,
      spec: ColumnSpec,
      g: Group,
      i: Int
  ): Either[ParquetReadError, Cell] =
    if g.getFieldRepetitionCount(i) == 0 then Right(Cell.Null)
    else if !spec.`type`.isArray then Right(scalar(spec.`type`, g, i))
    else
      val list  = g.getGroup(i, 0)
      val n     = list.getFieldRepetitionCount(0)
      val et    = elementType(spec.`type`)
      val cells = List.newBuilder[Cell]
      var j     = 0
      var bad   = false
      while !bad && j < n do
        val e = list.getGroup(0, j)
        if e.getFieldRepetitionCount(0) == 0 then bad = true
        else cells += scalar(et, e, 0)
        j += 1
      if bad then Left(NullArrayElement(f.key, spec.name))
      else Right(arrayCell(spec.`type`, cells.result()))

object ParquetRowSource:
  private val S3Uri = "(s3|s3a)://([^/]+)/(.+)".r

  /** Spark's null partition value. */
  val HiveNullPartition: String = "__HIVE_DEFAULT_PARTITION__"

  private final case class Location(bucket: String, prefix: String)

  private final case class DataFile(key: String, size: Long, partitions: Map[String, Cell])

  private enum Plan:
    case Partition(spec: ColumnSpec, cell: Cell)
    case Field(spec: ColumnSpec, index: Int)

  private def hidden(seg: String): Boolean =
    seg.startsWith(".") || (seg.startsWith("_") && !seg.contains("="))

  /** Sum of the declared uncompressed chunk sizes (saturating), refused over `max`. */
  private def decodedSize(
      key: String,
      sizes: List[Long],
      max: Long
  ): Either[ParquetReadError, Long] =
    if sizes.exists(_ < 0L) then
      Left(ParquetReadError.Corrupt(key, "negative uncompressed size in the footer"))
    else
      val total =
        sizes.foldLeft(0L)((a, s) => if s > Long.MaxValue - a then Long.MaxValue else a + s)
      if total > max then Left(ParquetReadError.DecodedTooLarge(key, total, max)) else Right(total)

  private def describe(t: Throwable): String =
    val m = Option(t.getMessage).getOrElse("").replaceAll("\\s+", " ")
    s"${t.getClass.getName}: ${if m.length > 300 then m.take(300) + "..." else m}"

  /** Left to right, stopping at the first error. */
  private def collect[A, B, E](xs: List[A])(f: A => Either[E, B]): Either[E, List[B]] =
    val out            = List.newBuilder[B]
    var err: Option[E] = None
    val it             = xs.iterator
    while err.isEmpty && it.hasNext do
      f(it.next()) match
        case Left(e)  => err = Some(e)
        case Right(b) => out += b
    err.toLeft(out.result())

  /** Spark's partition path unescaping: `%XX` (two hex digits) is the character with that code. Any
    * other `%` is refused (Spark always escapes `%`).
    */
  def unescapePartitionValue(s: String): Either[String, String] =
    val sb = new StringBuilder
    var i  = 0
    var ok = true
    while ok && i < s.length do
      val c = s.charAt(i)
      if c != '%' then
        sb += c
        i += 1
      else if i + 2 < s.length && isHex(s.charAt(i + 1)) && isHex(s.charAt(i + 2)) then
        sb += Integer.parseInt(s.substring(i + 1, i + 3), 16).toChar
        i += 3
      else ok = false
    if ok then Right(sb.result()) else Left(s"malformed escape in partition value $s")

  private def isHex(c: Char): Boolean = Character.digit(c, 16) >= 0

  /** Typed cell of a partition directory value. Array columns cannot be partition columns. */
  def partitionCell(spec: ColumnSpec, raw: String): Either[String, Cell] =
    if raw == HiveNullPartition then Right(Cell.Null)
    else
      unescapePartitionValue(raw).flatMap { v =>
        val bad = s"value '$v' is not a ${spec.`type`.wire}"
        spec.`type` match
          case ColumnType.StringType => Right(Cell.Str(v))
          case ColumnType.IntType    =>
            v.toIntOption.filter(_.toString == v).map(Cell.IntV(_)).toRight(bad)
          case ColumnType.LongType =>
            v.toLongOption.filter(_.toString == v).map(Cell.LongV(_)).toRight(bad)
          case ColumnType.DoubleType  => v.toDoubleOption.map(Cell.Dbl(_)).toRight(bad)
          case ColumnType.BooleanType =>
            if v == "true" then Right(Cell.Bool(true))
            else if v == "false" then Right(Cell.Bool(false))
            else Left(bad)
          case other => Left(s"${other.wire} cannot be a partition column")
      }

  private def elementType(t: ColumnType): ColumnType = t match
    case ColumnType.StringArray => ColumnType.StringType
    case ColumnType.LongArray   => ColumnType.LongType
    case ColumnType.IntArray    => ColumnType.IntType
    case ColumnType.DoubleArray => ColumnType.DoubleType
    case other                  => other

  private def scalar(t: ColumnType, g: Group, i: Int): Cell = t match
    case ColumnType.StringType  => Cell.Str(g.getString(i, 0))
    case ColumnType.LongType    => Cell.LongV(g.getLong(i, 0))
    case ColumnType.IntType     => Cell.IntV(g.getInteger(i, 0))
    case ColumnType.DoubleType  => Cell.Dbl(g.getDouble(i, 0))
    case ColumnType.BooleanType => Cell.Bool(g.getBoolean(i, 0))
    case other => throw new IllegalStateException(s"not a scalar column type: ${other.wire}")

  private def arrayCell(t: ColumnType, cs: List[Cell]): Cell = t match
    case ColumnType.StringArray => Cell.StrArr(cs.collect { case Cell.Str(v) => v })
    case ColumnType.LongArray   => Cell.LongArr(cs.collect { case Cell.LongV(v) => v })
    case ColumnType.IntArray    => Cell.IntArr(cs.collect { case Cell.IntV(v) => v })
    case ColumnType.DoubleArray => Cell.DblArr(cs.collect { case Cell.Dbl(v) => v })
    case other => throw new IllegalStateException(s"not an array column type: ${other.wire}")

  private def signedInt(ann: LogicalTypeAnnotation, bits: Int): Boolean = ann match
    case null                                              => true
    case i: LogicalTypeAnnotation.IntLogicalTypeAnnotation => i.getBitWidth == bits && i.isSigned
    case _                                                 => false

  /** True when the Parquet primitive `p` is the Spark encoding of the scalar column type `t`. */
  def scalarMatches(t: ColumnType, p: PrimitiveType): Boolean =
    val ann = p.getLogicalTypeAnnotation
    (t, p.getPrimitiveTypeName) match
      case (ColumnType.StringType, PrimitiveTypeName.BINARY) =>
        ann.isInstanceOf[LogicalTypeAnnotation.StringLogicalTypeAnnotation]
      case (ColumnType.LongType, PrimitiveTypeName.INT64)      => signedInt(ann, 64)
      case (ColumnType.IntType, PrimitiveTypeName.INT32)       => signedInt(ann, 32)
      case (ColumnType.DoubleType, PrimitiveTypeName.DOUBLE)   => ann == null
      case (ColumnType.BooleanType, PrimitiveTypeName.BOOLEAN) => ann == null
      case _                                                   => false

  /** True when the top-level field `f` has the Spark shape of the column type `t`. */
  def shapeMatches(t: ColumnType, f: Type): Boolean =
    if f.isRepetition(Type.Repetition.REPEATED) then false
    else if !t.isArray then f.isPrimitive && scalarMatches(t, f.asPrimitiveType)
    else if f.isPrimitive then false
    else
      val g      = f.asGroupType
      val isList =
        g.getLogicalTypeAnnotation.isInstanceOf[LogicalTypeAnnotation.ListLogicalTypeAnnotation]
      isList && g.getFieldCount == 1 && !g.getType(0).isPrimitive &&
      g.getType(0).isRepetition(Type.Repetition.REPEATED) && {
        val rep = g.getType(0).asGroupType
        rep.getFieldCount == 1 && rep.getType(0).isPrimitive &&
        !rep.getType(0).isRepetition(Type.Repetition.REPEATED) &&
        scalarMatches(elementType(t), rep.getType(0).asPrimitiveType)
      }
