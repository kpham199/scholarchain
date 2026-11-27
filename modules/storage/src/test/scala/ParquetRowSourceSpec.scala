package scholarchain.storage

import java.io.EOFException
import java.nio.charset.StandardCharsets.UTF_8
import org.apache.parquet.hadoop.ParquetFileReader
import org.apache.parquet.hadoop.metadata.CompressionCodecName
import org.apache.parquet.schema.MessageTypeParser
import org.scalatest.funsuite.AnyFunSuite
import scala.jdk.CollectionConverters.*
import scholarchain.core.*
import scholarchain.storage.ParquetReadError.*
import scholarchain.storage.ParquetTestFiles.*
import scholarchain.storage.StorageFixtures.*

/** The production Parquet [[TableRowSource]] over the in-memory object store: real Parquet files
  * written in the test with the parquet example writer, read back through [[ParquetRowSource]].
  * Nothing here touches AWS.
  */
class ParquetRowSourceSpec extends AnyFunSuite:
  import Cell.*
  import ColumnType.*

  private val run = runId("parquet-source-1")

  private def c(n: String, t: ColumnType, nullable: Boolean = true) = ColumnSpec(n, t, nullable)

  private val cols = List(
    c("id", StringType, false),
    c("s", StringType),
    c("l", LongType),
    c("i", IntType),
    c("d", DoubleType),
    c("b", BooleanType),
    c("sa", StringArray),
    c("la", LongArray),
    c("ia", IntArray),
    c("da", DoubleArray),
    c(ExportSchemaVersion.ColumnName, IntType, false),
    c("bucket", IntType, false)
  )

  private val rows = Seq(
    row(
      "id"     -> Str("a"),
      "s"      -> Str("Zo\u00eb \u2013 \u5b66"),
      "l"      -> LongV(Long.MinValue),
      "i"      -> IntV(Int.MaxValue),
      "d"      -> Dbl(-1.5),
      "b"      -> Bool(true),
      "sa"     -> StrArr(List("x", "y")),
      "la"     -> LongArr(List(1L, Long.MaxValue)),
      "ia"     -> IntArr(List(-1, 0)),
      "da"     -> DblArr(List(0.25)),
      "bucket" -> IntV(0)
    ),
    row(
      "id"     -> Str("b"),
      "s"      -> Null,
      "l"      -> Null,
      "i"      -> Null,
      "d"      -> Null,
      "b"      -> Null,
      "sa"     -> StrArr(Nil),
      "la"     -> Null,
      "ia"     -> IntArr(Nil),
      "da"     -> Null,
      "bucket" -> IntV(3)
    ),
    row(
      "id"     -> Str("c"),
      "s"      -> Str(""),
      "l"      -> LongV(0L),
      "i"      -> IntV(-7),
      "d"      -> Dbl(1e300),
      "b"      -> Bool(false),
      "sa"     -> Null,
      "la"     -> LongArr(Nil),
      "ia"     -> Null,
      "da"     -> DblArr(List(-0.5, 2.0)),
      "bucket" -> IntV(3)
    )
  )

  private val tbl = table("typed_all", cols, rows.size.toLong)
  private val m   =
    manifest(LoadTarget.Neptune, run, neptuneTables(neptuneRows())).copy(tables = List(tbl))
  private val prefix   = tablePrefix(m, tbl)
  private val fileCols = cols.filterNot(_.name == "bucket")

  private def retry = Retry(settings.retry, RecordingSleeper(), () => 0.0)

  private def source(store: ObjectStore, limits: ParquetLimits = ParquetLimits()) =
    ParquetRowSource(store, retry, Set(Bucket), limits)

  private def footerCodecs(bytes: Array[Byte]): Set[CompressionCodecName] =
    val r = ParquetFileReader.open(ByteArrayInputFile(bytes))
    try r.getFooter.getBlocks.asScala.flatMap(_.getColumns.asScala.map(_.getCodec)).toSet
    finally r.close()

  /** A store holding one file at `bucket=0/part-00000.parquet` with the given schema and rows. */
  private def oneFile(schemaFields: Seq[String], rs: Seq[Row]): InMemoryObjectStore =
    val store  = InMemoryObjectStore()
    val schema = MessageTypeParser.parseMessageType(schemaText(schemaFields))
    putObject(store, prefix + "bucket=0/part-00000.parquet", write(schema, rs))
    store

  private def plain(rs: Seq[Row]): Seq[Row] = rs.map(r => Row(r.cells - "bucket"))

  test("snappy Parquet files (example GroupWriteSupport) read back into the typed rows") {
    val store = InMemoryObjectStore()
    val keys  = putTable(store, m, tbl, rows)
    assert(keys.size == 2 && keys.forall(_.startsWith(prefix + "bucket=")), keys)
    putObject(store, prefix + "_SUCCESS", Array.emptyByteArray)
    putObject(store, prefix + "bucket=0/.part-00000.crc", Array[Byte](1))
    putObject(store, prefix + "bucket=3/", Array.emptyByteArray)
    val codecs = keys.map(k => footerCodecs(store.objects((Bucket, k))._1))
    assert(codecs.forall(_ == Set(CompressionCodecName.SNAPPY)), codecs)

    val got = source(store).read(m, tbl).fold(e => fail(e.toString), identity)
    assert(got.size == rows.size)
    assert(got.toSet == rows.toSet)
    assert(RowChecks.checkTable(tbl, got).isRight)
    assert(source(store).rows(m, tbl).map(_.toSet) == Right(rows.toSet))
  }

  test("an uncompressed file is read; a codec outside the allowed set is refused before decoding") {
    val store = InMemoryObjectStore()
    putTable(store, m, tbl, rows, CompressionCodecName.UNCOMPRESSED)
    assert(source(store).read(m, tbl).map(_.toSet) == Right(rows.toSet))

    val snappy = InMemoryObjectStore()
    putTable(snappy, m, tbl, rows)
    val onlyPlain = ParquetLimits(codecs = Set(CompressionCodecName.UNCOMPRESSED))
    source(snappy, onlyPlain).read(m, tbl) match
      case Left(UnsupportedCodec(_, "SNAPPY")) => ()
      case other                               => fail(other.toString)
    val refused = List(
      CompressionCodecName.ZSTD,
      CompressionCodecName.GZIP,
      CompressionCodecName.LZ4,
      CompressionCodecName.LZ4_RAW,
      CompressionCodecName.LZO,
      CompressionCodecName.BROTLI
    )
    assert(refused.forall(c => !ParquetLimits.DefaultCodecs.contains(c)))
  }

  test("a missing column fails closed, required or nullable") {
    for name <- List("id", "l", ExportSchemaVersion.ColumnName) do
      val store = oneFile(fileCols.filterNot(_.name == name).map(field(_)), plain(rows.take(1)))
      source(store).read(m, tbl) match
        case Left(MissingColumn(k, `name`)) => assert(k.startsWith(prefix))
        case other                          => fail(s"$name: $other")
  }

  test("an undeclared column, or a partition column stored in the file, fails closed") {
    val extra = oneFile((fileCols :+ c("extra", StringType)).map(field(_)), plain(rows.take(1)))
    val key   = prefix + "bucket=0/part-00000.parquet"
    assert(source(extra).read(m, tbl) == Left(UndeclaredColumn(key, "extra")))
    val stored = oneFile(cols.map(field(_)), rows.take(1))
    source(stored).read(m, tbl) match
      case Left(PartitionColumnInFile(_, "bucket")) => ()
      case other                                    => fail(other.toString)
  }

  test("a column of another Parquet type fails closed") {
    def swap(name: String, text: String) =
      fileCols.map(s => if s.name == name then text else field(s))
    val cases = List(
      "i"  -> "optional int64 i;",
      "l"  -> "optional int32 l;",
      "s"  -> "optional binary s;",
      "s"  -> "optional binary s (JSON);",
      "d"  -> "optional float d;",
      "i"  -> "optional int32 i (DATE);",
      "sa" -> "optional group sa (LIST) { repeated binary array (STRING); }",
      "sa" -> "repeated binary sa (STRING);",
      "la" -> "optional group la (LIST) { repeated group list { required int32 element; } }"
    )
    for (name, text) <- cases do
      val store = oneFile(swap(name, text), Seq(row("id" -> Str("a"))))
      source(store).read(m, tbl) match
        case Left(UnsupportedColumnType(_, `name`, _, found)) => assert(found.nonEmpty)
        case other                                            => fail(s"$text: $other")
  }

  test("a null array element fails closed") {
    val fields = fileCols.map(s => if s.name == "sa" then field(s, "optional") else field(s))
    val store  = oneFile(fields, Seq(row("id" -> Str("a"), "sa" -> StrArr(List("x", null)))))
    source(store).read(m, tbl) match
      case Left(NullArrayElement(_, "sa")) => ()
      case other                           => fail(other.toString)
  }

  test("an object over the size bound is refused without being fetched") {
    val store = InMemoryObjectStore()
    putTable(store, m, tbl, rows)
    val small    = ParquetLimits(maxObjectBytes = 64L)
    val counting = CountingObjectStore(store)
    source(counting, small).read(m, tbl) match
      case Left(ObjectTooLarge(k, size, 64L)) => assert(k.startsWith(prefix) && size > 64L)
      case other                              => fail(other.toString)
    assert(counting.gets == 0)

    // a listing that understates the size: the fetched bytes are checked again
    val lying = CountingObjectStore(store, listedSize = Some(1L))
    source(lying, small).read(m, tbl) match
      case Left(ObjectTooLarge(_, size, 64L)) => assert(size > 64L)
      case other                              => fail(other.toString)
    assert(lying.gets == 1)
    assert(ParquetLimits().maxObjectBytes == 128L * 1024L * 1024L)
  }

  test("a corrupt or truncated file fails closed") {
    val good  = InMemoryObjectStore()
    val keys  = putTable(good, m, tbl, rows.take(1))
    val bytes = good.objects((Bucket, keys.head))._1
    val bad   = List(
      "not a parquet file".getBytes(UTF_8),
      bytes.dropRight(20),
      bytes.take(4) ++ Array.fill(64)(0.toByte) ++ bytes.takeRight(8),
      Array.emptyByteArray
    )
    for b <- bad do
      val store = InMemoryObjectStore()
      putObject(store, prefix + "bucket=0/part-00000.parquet", b)
      source(store).read(m, tbl) match
        case Left(Corrupt(k, detail)) => assert(k.startsWith(prefix) && detail.nonEmpty)
        case other                    => fail(other.toString)
  }

  test("objects outside the Spark layout fail closed; hidden files are skipped") {
    val bytes = write(schemaOf(fileCols), plain(rows.take(1)))
    val cases = List(
      "bucket=0/notes.txt"        -> "UnexpectedObject",
      "part-00000.parquet"        -> "UnexpectedObject",
      "window=0/part-0.parquet"   -> "UnexpectedObject",
      "bucket=0/x/part-0.parquet" -> "UnexpectedObject",
      "bucket=x/part-0.parquet"   -> "BadPartitionValue",
      "bucket=1%2/part-0.parquet" -> "BadPartitionValue"
    )
    for (rel, kind) <- cases do
      val store = InMemoryObjectStore()
      putObject(store, prefix + rel, bytes)
      val got = source(store).read(m, tbl)
      assert(got.left.toOption.exists(_.productPrefix == kind), s"$rel: $got")

    assert(ParquetRowSource.unescapePartitionValue("a%3Db%2F") == Right("a=b/"))
    assert(ParquetRowSource.unescapePartitionValue("50%").isLeft)
    val window = ParquetRowSource.partitionCell(c("w", StringType), "2020-2021")
    assert(window == Right(Str("2020-2021")))
    assert(ParquetRowSource.partitionCell(c("n", IntType), "007").isLeft)
    val hiveNull = ParquetRowSource.HiveNullPartition
    assert(ParquetRowSource.partitionCell(c("n", IntType), hiveNull) == Right(Null))
    assert(ParquetRowSource.partitionCell(c("a", StringArray), "x").isLeft)
    assert(escape("a=b/c") == "a%3Db%2Fc")
  }

  test("locations: only s3 in an allowed bucket; nothing is listed otherwise") {
    for root <- List("file:/tmp/run-x", "s3://another-bucket/graph/runs/run-x") do
      val store = InMemoryObjectStore()
      source(store).read(m.copy(outputRoot = root), tbl) match
        case Left(UnsupportedLocation(_, _)) => ()
        case other                           => fail(s"$root: $other")
      assert(store.lists == 0)
    val s3a = InMemoryObjectStore()
    putTable(s3a, m, tbl, rows)
    val viaS3a = m.copy(outputRoot = "s3a://example-data-bucket/graph/runs/run-x/")
    assert(source(s3a).read(viaS3a, tbl).map(_.size) == Right(rows.size))
  }

  test("a store that cannot list, too many objects, or more rows than declared fail closed") {
    val noList = new ObjectStore:
      def putIfAbsent(b: String, k: String, bytes: Array[Byte], meta: ObjectMeta) =
        Right(PutResult.Created)
      def head(b: String, k: String) = Right(None)
      def get(b: String, k: String)  = Right(None)
    source(noList).read(m, tbl) match
      case Left(ListFailed(_, _: StoreFailure.Fatal)) => ()
      case other                                      => fail(other.toString)

    val store = InMemoryObjectStore()
    putTable(store, m, tbl, rows)
    source(store, ParquetLimits(maxObjectsPerTable = 1)).read(m, tbl) match
      case Left(TooManyObjects(p, 1)) => assert(p == prefix)
      case other                      => fail(other.toString)
    source(store).read(m, tbl.copy(rows = 1L)) match
      case Left(TooManyRows("typed_all", 1L)) => ()
      case other                              => fail(other.toString)

    // no data file: no rows (the loaders then refuse on the manifest row count)
    assert(source(InMemoryObjectStore()).read(m, tbl) == Right(Nil))
    val msg = source(noList).rows(m, tbl)
    assert(msg.left.toOption.exists(_.contains("nothing loaded")))
  }

  test("the in-memory seekable stream: position, seek, bounds") {
    val in = ByteArraySeekableInputStream("abcdef".getBytes(UTF_8))
    in.seek(2L)
    assert(in.getPos() == 2L && in.read() == 'c'.toInt && in.getPos() == 3L)
    val buf = new Array[Byte](3)
    in.readFully(buf)
    assert(new String(buf, UTF_8) == "def" && in.getPos() == 6L)
    assertThrows[EOFException](in.seek(7L))
    assertThrows[EOFException](in.seek(-1L))
    assert(ByteArrayInputFile(Array[Byte](1, 2)).getLength() == 2L)
  }

  test("a footer declaring more uncompressed bytes than the bound is refused before decoding") {
    val store = InMemoryObjectStore()
    putTable(store, m, tbl, rows)
    source(store, ParquetLimits(maxUncompressedBytes = 16L)).read(m, tbl) match
      case Left(DecodedTooLarge(k, n, 16L)) => assert(k.startsWith(prefix) && n > 16L)
      case other                            => fail(other.toString)
    assert(ParquetLimits().maxUncompressedBytes == 1024L * 1024L * 1024L)
    assert(ParquetLimits.DefaultMaxUncompressedBytes >= 4L * ParquetLimits.DefaultMaxObjectBytes)
  }
