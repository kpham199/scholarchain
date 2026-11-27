package scholarchain.storage

import java.io.ByteArrayOutputStream
import org.apache.parquet.example.data.Group
import org.apache.parquet.example.data.simple.SimpleGroupFactory
import org.apache.parquet.hadoop.example.ExampleParquetWriter
import org.apache.parquet.hadoop.metadata.CompressionCodecName
import org.apache.parquet.io.{OutputFile, PositionOutputStream}
import org.apache.parquet.schema.{MessageType, MessageTypeParser}
import scholarchain.core.*

/** Parquet [[OutputFile]] in memory (tests only). */
final class InMemoryOutputFile extends OutputFile:
  private val buf = new ByteArrayOutputStream()

  private def stream: PositionOutputStream = new PositionOutputStream:
    def getPos(): Long                                           = buf.size().toLong
    def write(b: Int): Unit                                      = buf.write(b)
    override def write(b: Array[Byte], off: Int, len: Int): Unit = buf.write(b, off, len)

  def create(blockSizeHint: Long): PositionOutputStream            = stream
  def createOrOverwrite(blockSizeHint: Long): PositionOutputStream = stream
  def supportsBlockSize(): Boolean                                 = false
  def defaultBlockSize(): Long                                     = 0L
  override def getPath(): String                                   = "memory:test.parquet"
  def bytes: Array[Byte]                                           = buf.toByteArray

/** Writes Parquet files in the Spark 4 layout with the parquet example writer (`GroupWriteSupport`)
  * and stores them in an object store as Spark's `Export` lays them out.
  */
object ParquetTestFiles:
  val Bucket: String = "example-data-bucket"

  private def primitive(t: ColumnType): String = t match
    case ColumnType.StringType | ColumnType.StringArray => "binary %s (STRING)"
    case ColumnType.LongType | ColumnType.LongArray     => "int64 %s"
    case ColumnType.IntType | ColumnType.IntArray       => "int32 %s"
    case ColumnType.DoubleType | ColumnType.DoubleArray => "double %s"
    case ColumnType.BooleanType                         => "boolean %s"

  /** Spark's field for a column: optional when nullable, 3-level LIST for arrays. */
  def field(spec: ColumnSpec, elementRepetition: String = "required"): String =
    val rep = if spec.nullable then "optional" else "required"
    if spec.`type`.isArray then
      val element = primitive(spec.`type`).format("element")
      s"$rep group ${spec.name} (LIST) { repeated group list { $elementRepetition $element; } }"
    else s"$rep ${primitive(spec.`type`).format(spec.name)};"

  def schemaText(fields: Seq[String]): String =
    fields.mkString("message spark_schema {\n", "\n", "\n}")

  def schemaOf(cols: Seq[ColumnSpec]): MessageType =
    MessageTypeParser.parseMessageType(schemaText(cols.map(field(_))))

  private def append(g: Group, name: String, c: Cell): Unit = c match
    case Cell.Str(v)   => g.append(name, v)
    case Cell.LongV(v) => g.append(name, v)
    case Cell.IntV(v)  => g.append(name, v)
    case Cell.Dbl(v)   => g.append(name, v)
    case Cell.Bool(v)  => g.append(name, v)
    case other         => sys.error(s"not a scalar cell: $other")

  private def elements(c: Cell): Option[List[Cell]] = c match
    case Cell.StrArr(v)  => Some(v.map(x => if x == null then Cell.Null else Cell.Str(x)))
    case Cell.LongArr(v) => Some(v.map(Cell.LongV(_)))
    case Cell.IntArr(v)  => Some(v.map(Cell.IntV(_)))
    case Cell.DblArr(v)  => Some(v.map(Cell.Dbl(_)))
    case _               => None

  /** One record per row; a [[Cell.Null]] element of an array is written as a missing element. */
  def group(schema: MessageType, row: Row): Group =
    val g = new SimpleGroupFactory(schema).newGroup()
    schema.getFields.forEach { f =>
      val name = f.getName
      row(name) match
        case Cell.Null => ()
        case c         =>
          elements(c) match
            case None     => append(g, name, c)
            case Some(es) =>
              val list = g.addGroup(name)
              es.foreach { e =>
                val element = list.addGroup("list")
                if e != Cell.Null then append(element, "element", e)
              }
    }
    g

  def write(
      schema: MessageType,
      rows: Seq[Row],
      codec: CompressionCodecName = CompressionCodecName.SNAPPY
  ): Array[Byte] =
    val out = InMemoryOutputFile()
    val w   = ExampleParquetWriter.builder(out).withType(schema).withCompressionCodec(codec).build()
    try rows.foreach(r => w.write(group(schema, r)))
    finally w.close()
    out.bytes

  /** Spark's partition path escaping (the characters `ExternalCatalogUtils` escapes). */
  def escape(v: String): String =
    val special = "\"#%'*/:=?\\\u007f{[]^".toSet
    v.flatMap(c => if c < ' ' || special.contains(c) then f"%%${c.toInt}%02X" else c.toString)

  private def render(c: Cell): String = c match
    case Cell.Null     => ParquetRowSource.HiveNullPartition
    case Cell.Str(v)   => escape(v)
    case Cell.IntV(v)  => v.toString
    case Cell.LongV(v) => v.toString
    case other         => sys.error(s"unsupported partition cell $other")

  /** Key prefix of a table: the manifest `outputRoot` key part plus the table path and `/`. */
  def tablePrefix(m: LoadManifest, t: LoadTable): String =
    LoadManifest.resolve(m, t).replaceFirst("^s3a?://[^/]+/", "") + "/"

  def putObject(store: ObjectStore, key: String, bytes: Array[Byte]): Unit =
    val meta = ObjectMeta(Hashing.sha256Hex(bytes), Nil, "test", "application/octet-stream")
    assert(store.putIfAbsent(Bucket, key, bytes, meta).isRight)

  /** Writes `rows` of `t` as Spark does: one file per partition directory, partition columns only
    * in the path. Returns the data file keys.
    */
  def putTable(
      store: ObjectStore,
      m: LoadManifest,
      t: LoadTable,
      rows: Seq[Row],
      codec: CompressionCodecName = CompressionCodecName.SNAPPY
  ): List[String] =
    val schema = schemaOf(t.columns.filterNot(c => t.partitionColumns.contains(c.name)))
    val parts  = rows.groupBy(r => t.partitionColumns.map(r(_))).toList.sortBy(_._1.toString)
    parts.zipWithIndex.map { case ((values, rs), i) =>
      val dir   = t.partitionColumns.zip(values).map((c, v) => s"$c=${render(v)}").mkString("/")
      val file  = f"part-$i%05d-0000-c000.snappy.parquet"
      val key   = tablePrefix(m, t) + (if dir.isEmpty then file else s"$dir/$file")
      val plain = rs.map(r => Row(r.cells -- t.partitionColumns))
      putObject(store, key, write(schema, plain, codec))
      key
    }

/** Counts the reads of a wrapped store; `listedSize` overrides the sizes a listing reports. */
final class CountingObjectStore(inner: ObjectStore, listedSize: Option[Long] = None)
    extends ObjectStore:
  var gets = 0

  def putIfAbsent(bucket: String, key: String, bytes: Array[Byte], meta: ObjectMeta) =
    inner.putIfAbsent(bucket, key, bytes, meta)
  def head(bucket: String, key: String) = inner.head(bucket, key)
  def get(bucket: String, key: String)  =
    gets += 1
    inner.get(bucket, key)
  override def list(bucket: String, prefix: String, maxKeys: Int) =
    inner.list(bucket, prefix, maxKeys).map(_.map(o => listedSize.fold(o)(s => o.copy(size = s))))
