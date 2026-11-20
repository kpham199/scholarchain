package scholarchain.hadoop

import java.io.{ByteArrayOutputStream, InputStream}
import java.nio.charset.{Charset, StandardCharsets}
import java.security.MessageDigest
import org.apache.hadoop.conf.Configuration
import org.apache.hadoop.fs.{FileSystem, Path, PathFilter}
import org.apache.hadoop.io.{LongWritable, Text}
import org.apache.hadoop.io.compress.CompressionCodecFactory
import org.apache.hadoop.mapreduce.{InputSplit, JobContext, RecordReader, TaskAttemptContext}
import org.apache.hadoop.mapreduce.lib.input.{FileInputFormat, FileSplit}
import scholarchain.core.Hashing

/** Buffered byte source with a position counter and limited look-ahead. */
final class ByteSource(in: InputStream, startPos: Long, bufSize: Int = 1 << 16):
  private var buf = new Array[Byte](bufSize)
  private var i   = 0
  private var n   = 0
  var pos: Long   = startPos

  private def fill(): Boolean =
    n = in.read(buf, 0, buf.length)
    i = 0
    if n < 0 then n = 0
    n > 0

  def read(): Int =
    if i < n || fill() then
      val b = buf(i) & 0xff
      i += 1
      pos += 1
      b
    else -1

  /** Byte `k` positions ahead of the next one, or -1 past the end of the input. */
  def peek(k: Int): Int =
    if n - i <= k then
      if buf.length < k + 1 then buf = java.util.Arrays.copyOf(buf, k + 1)
      val rest = n - i
      System.arraycopy(buf, i, buf, 0, rest)
      i = 0
      n = rest
      var eof = false
      while n <= k && !eof do
        val r = in.read(buf, n, buf.length - n)
        if r < 0 then eof = true else n += r
    if n - i > k then buf(i + k) & 0xff else -1

  def matches(s: Array[Byte]): Boolean =
    var j = 0
    while j < s.length do
      if peek(j) != (s(j) & 0xff) then return false
      j += 1
    true

/** Reads whole XML records. A record is never split: XML files are NOT splittable at all (one split
  * per file). A split that starts in the middle of a file cannot know whether it begins inside a
  * CDATA section or a comment and could fabricate a record, so a file is always read from its first
  * byte by one task. (The real dblp dump is one gzip stream, which is not splittable either, so
  * nothing is lost for it.)
  *
  * The key is the byte offset of the record start (in the uncompressed stream). The value is a
  * [[Sentinel]]: `rec` (the record text plus the SHA-256 of its original raw bytes, so a reject
  * hashes the file bytes whatever the encoding), or `malformed` / `toolarge` for records over
  * `scholarchain.maxRecordBytes`, unterminated records (the next record starts first, or the file
  * ends) and records that are not valid in the file's encoding. Nothing is dropped silently.
  *
  * Record detection: comments, CDATA sections and processing instructions are opaque. In
  * `depthBased` mode (dblp) every element that is a direct child of the root is a record, whatever
  * its name, so an unsupported record type is read and rejected by the mapper; inside a record only
  * the known record names start a new record (an unterminated record). Otherwise (ORCID, where the
  * record may itself be the root) only the listed names start a record.
  */
abstract class XmlRecordInputFormat extends FileInputFormat[LongWritable, Text]:
  def recordTags: List[String]

  /** True when every child of the root element is a record. */
  def depthBased: Boolean = false

  override def isSplitable(ctx: JobContext, file: Path): Boolean = false

  override def createRecordReader(
      split: InputSplit,
      ctx: TaskAttemptContext
  ): RecordReader[LongWritable, Text] = new XmlRecordReader(recordTags, depthBased)

final class DblpXmlInputFormat extends XmlRecordInputFormat:
  def recordTags: List[String]     = DblpParser.RecordTypes
  override def depthBased: Boolean = true

final class OrcidXmlInputFormat extends XmlRecordInputFormat:
  def recordTags: List[String] = List("record:record", "record")

final class XmlRecordReader(tags: List[String], depthBased: Boolean)
    extends RecordReader[LongWritable, Text]:
  private val tagSet           = tags.toSet
  private var src: ByteSource  = _
  private var maxBytes         = 1 << 20
  private var charset: Charset = StandardCharsets.UTF_8
  private var in: InputStream  = _
  private val k                = new LongWritable()
  private val v                = new Text()
  private var pendingStart     = false
  private var pendingOff       = 0L
  private var finished         = false
  private var rootSeen         = false

  override def initialize(split: InputSplit, ctx: TaskAttemptContext): Unit =
    val fs    = split.asInstanceOf[FileSplit]
    val conf  = ctx.getConfiguration
    val path  = fs.getPath
    val files = path.getFileSystem(conf)
    require(fs.getStart == 0L, "XML input is not splittable")
    maxBytes = conf.getInt("scholarchain.maxRecordBytes", 1 << 20)
    val codec = new CompressionCodecFactory(conf).getCodec(path)
    charset = Prolog.charset(files, path, conf)
    val raw = files.open(path)
    in = if codec == null then raw else codec.createInputStream(raw)
    src = new ByteSource(in, 0L)

  /** The '<' was just consumed: the element name that follows, if this is a start tag. */
  private def peekName(): Option[(String, Int)] =
    var n  = 0
    val sb = new StringBuilder
    var c  = src.peek(0)
    while isNameChar(c) && n < 64 do
      sb.append(c.toChar)
      n += 1
      c = src.peek(n)
    if n == 0 || !isNameEnd(c) || !sb.charAt(0).isLetter then None else Some((sb.toString, n))

  /** Inside a record: only the known record names start another record. */
  private def startTagLen(): Option[(String, Int)] = peekName().filter((n, _) => tagSet(n))

  private def isNameChar(c: Int): Boolean =
    (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '_' ||
      c == ':' || c == '-' || c == '.'

  private def isNameEnd(c: Int): Boolean =
    c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '>' || c == '/'

  override def nextKeyValue(): Boolean =
    if finished then false
    else
      var startOff = -1L
      var tag      = ""
      var tagLen   = 0
      if pendingStart then
        startOff = pendingOff
        pendingStart = false
        startTagLen().foreach((t, l) =>
          tag = t
          tagLen = l
        )
      else
        var searching = true
        while searching do
          val b = src.read()
          if b < 0 then
            finished = true
            searching = false
          else if b == '<' then
            skipMarkup(_ => (), -1) match
              case Some(true)  => ()
              case Some(false) =>
                finished = true
                searching = false
              case None =>
                peekName() match
                  case Some((t, l)) =>
                    if tagSet(t) || (depthBased && rootSeen) then
                      startOff = src.pos - 1
                      tag = t
                      tagLen = l
                      searching = false
                    else if depthBased then rootSeen = true
                  case None => ()
      if finished || startOff < 0 then
        finished = true
        false
      else readRecord(startOff, tag, tagLen)

  private def readRecord(startOff: Long, tag: String, tagLen: Int): Boolean =
    val out               = new ByteArrayOutputStream(1024)
    val sha               = MessageDigest.getInstance("SHA-256")
    var total             = 0L
    def put(b: Int): Unit =
      sha.update(b.toByte)
      total += 1
      if out.size() <= maxBytes then out.write(b)
    put('<')
    val closing      = ("</" + tag + ">").getBytes(StandardCharsets.UTF_8)
    var inStart      = true
    var prev         = '<'.toInt
    var result       = Option.empty[String] // None = keep going
    var unterminated = false
    while result.isEmpty do
      val b = src.read()
      if b < 0 then
        unterminated = true
        result = Some("unterminated record at end of file")
      else if b == '<' then
        if src.peek(0) == '/' && src.matches(
            java.util.Arrays.copyOfRange(closing, 1, closing.length)
          )
        then
          put(b)
          var j = 1
          while j < closing.length do
            put(src.read())
            j += 1
          result = Some("")
        else
          // comments, CDATA sections and processing instructions are opaque: a record boundary or
          // an element start inside them is text
          skipMarkup(put, b) match
            case Some(true)  => ()
            case Some(false) =>
              unterminated = true
              result = Some("unterminated record at end of file")
            case None =>
              if startTagLen().isDefined then
                // a new record starts before this one ended
                pendingStart = true
                pendingOff = src.pos - 1
                unterminated = true
                result = Some("unterminated record, next record starts first")
              else put(b)
      else
        put(b)
        if inStart && b == '>' then
          inStart = false
          if prev == '/' then result = Some("")
        prev = b
    val sha256 = Hashing.hex(sha.digest())
    k.set(startOff)
    val bytes = out.toByteArray
    if unterminated then
      v.set(
        Sentinel.encode(
          Sentinel
            .Bad("malformed", result.get, total, sha256, new String(bytes.take(2048), charset))
        )
      )
    else if total > maxBytes then
      v.set(
        Sentinel.encode(
          Sentinel.Bad(
            "toolarge",
            s"record is $total bytes, limit $maxBytes",
            total,
            sha256,
            new String(bytes.take(2048), charset)
          )
        )
      )
    else
      Strict.decode(bytes, charset) match
        case Right(text) => v.set(Sentinel.rec(text, sha256, total))
        case Left(msg)   =>
          v.set(
            Sentinel.encode(
              Sentinel.Bad("malformed", msg, total, sha256, new String(bytes.take(2048), charset))
            )
          )
    true

  private val CommentOpen = "!--".getBytes(StandardCharsets.UTF_8)
  private val CdataOpen   = "![CDATA[".getBytes(StandardCharsets.UTF_8)

  /** The '<' was just consumed. When a comment, CDATA section or processing instruction starts at
    * the next bytes, consume it through its terminator (`-->`, `]]>`, `?>`), passing every byte to
    * `sink`. Some(true): consumed; Some(false): the input ended inside it; None: not such a
    * construct (nothing consumed).
    */
  private def skipMarkup(sink: Int => Unit, lead: Int): Option[Boolean] =
    val (open, term) =
      if src.matches(CommentOpen) then (CommentOpen, "-->")
      else if src.matches(CdataOpen) then (CdataOpen, "]]>")
      else if src.peek(0) == '?' then (Array('?'.toByte), "?>")
      else (Array.emptyByteArray, "")
    if open.isEmpty then None
    else
      if lead >= 0 then sink(lead)
      open.foreach(_ => sink(src.read()))
      val t    = term.getBytes(StandardCharsets.UTF_8)
      val tail = new Array[Int](t.length)
      var n    = 0
      var done = false
      var eof  = false
      while !done && !eof do
        val b = src.read()
        if b < 0 then eof = true
        else
          sink(b)
          var i = 0
          while i < t.length - 1 do
            tail(i) = tail(i + 1)
            i += 1
          tail(t.length - 1) = b
          n += 1
          if n >= t.length && t.indices.forall(j => tail(j) == (t(j) & 0xff)) then done = true
      Some(done)

  override def getCurrentKey: LongWritable = k
  override def getCurrentValue: Text       = v
  override def getProgress: Float          = if finished then 1.0f else 0.0f
  override def close(): Unit               = if in != null then in.close()

/** Reads the XML declaration of a file to find its encoding (default UTF-8). */
object Prolog:
  private val Enc = """encoding\s*=\s*["']([A-Za-z0-9._:-]+)["']""".r
  def charset(fs: FileSystem, path: Path, conf: Configuration): Charset =
    val codec = new CompressionCodecFactory(conf).getCodec(path)
    val raw   = fs.open(path)
    val in    = if codec == null then raw else codec.createInputStream(raw)
    try
      val b = new Array[Byte](256)
      val n = in.read(b)
      val s = if n > 0 then new String(b, 0, n, StandardCharsets.ISO_8859_1) else ""
      Enc
        .findFirstMatchIn(s)
        .flatMap(m => scala.util.Try(Charset.forName(m.group(1))).toOption)
        .getOrElse(StandardCharsets.UTF_8)
    finally in.close()

/** Whole-file JSON input (OpenAlex and Crossref API envelopes, a JSON array, or NDJSON). One record
  * per work. Not splittable. `.jsonl`/`.ndjson` files (also `.gz`) are streamed line by line, other
  * files are read whole (bounded by 64 x `scholarchain.maxRecordBytes`) and split into the elements
  * of `results` or `message.items`, of a top-level array, or into lines when the file is not one
  * JSON document. The key is the element ordinal; the value is the element JSON. For envelope
  * elements the reject hash is the SHA-256 of that compact JSON text.
  */
final class JsonRecordInputFormat extends FileInputFormat[LongWritable, Text]:
  override def isSplitable(ctx: JobContext, file: Path): Boolean = false
  override def createRecordReader(
      split: InputSplit,
      ctx: TaskAttemptContext
  ): RecordReader[LongWritable, Text] = new JsonRecordReader

final class JsonRecordReader extends RecordReader[LongWritable, Text]:
  private var items: Iterator[String] = Iterator.empty
  private var ordinal                 = -1L
  private val k                       = new LongWritable()
  private val v                       = new Text()
  private var lineIn: InputStream     = _

  private def bad(kind: String, detail: String, bytes: Array[Byte]): String =
    Sentinel.encode(
      Sentinel.Bad(
        kind,
        detail,
        bytes.length.toLong,
        Hashing.sha256Hex(bytes),
        new String(bytes.take(2048), StandardCharsets.UTF_8)
      )
    )

  override def initialize(split: InputSplit, ctx: TaskAttemptContext): Unit =
    val fs    = split.asInstanceOf[FileSplit]
    val conf  = ctx.getConfiguration
    val path  = fs.getPath
    val maxB  = conf.getInt("scholarchain.maxRecordBytes", 1 << 20)
    val codec = new CompressionCodecFactory(conf).getCodec(path)
    val raw   = path.getFileSystem(conf).open(path)
    val in    = if codec == null then raw else codec.createInputStream(raw)
    val name  = path.getName.toLowerCase(java.util.Locale.ROOT)
    if name.contains(".jsonl") || name.contains(".ndjson") then
      lineIn = in
      items = JsonRecordReader.lines(in, maxB, bad)
    else
      try
        val limit = maxB.toLong * 64
        val bytes = in.readNBytes((limit + 1).toInt.min(Int.MaxValue - 8))
        if bytes.length > limit then
          items = Iterator.single(bad("toolarge", s"file exceeds $limit bytes", bytes))
        else items = JsonRecordReader.elements(bytes, bad)
      finally in.close()

  override def nextKeyValue(): Boolean =
    if items.hasNext then
      ordinal += 1
      k.set(ordinal)
      v.set(items.next())
      true
    else false
  override def getCurrentKey: LongWritable = k
  override def getCurrentValue: Text       = v
  override def getProgress: Float          = if items.hasNext then 0.0f else 1.0f
  override def close(): Unit               = if lineIn != null then lineIn.close()

object JsonRecordReader:
  private val CR = String.valueOf(13.toChar)
  type Bad = (String, String, Array[Byte]) => String

  def elements(bytes: Array[Byte], bad: Bad): Iterator[String] =
    Strict.decode(Strict.stripBom(bytes), StandardCharsets.UTF_8) match
      case Left(msg)   => Iterator.single(bad("malformed", msg, bytes))
      case Right(text) => parseText(text, bytes, bad)

  private def parseText(text: String, bytes: Array[Byte], bad: Bad): Iterator[String] =
    try
      ujson.read(text) match
        case o: ujson.Obj =>
          val results = o.value.get("results").collect { case a: ujson.Arr => a }
          val items   = o.value
            .get("message")
            .collect { case m: ujson.Obj => m }
            .flatMap(_.value.get("items"))
            .collect { case a: ujson.Arr => a }
          results.orElse(items) match
            case Some(a) => a.value.iterator.map(e => ujson.write(e))
            case None    => Iterator.single(ujson.write(o))
        case a: ujson.Arr => a.value.iterator.map(e => ujson.write(e))
        case _ => Iterator.single(bad("malformed", "json value is neither object nor array", bytes))
    catch
      case scala.util.control.NonFatal(_) =>
        // not one JSON document: treat as NDJSON held in memory
        text.linesIterator.filter(_.trim.nonEmpty)

  /** Streaming line reader; a line over `maxBytes` becomes a too-large sentinel. */
  def lines(in: InputStream, maxBytes: Int, bad: Bad): Iterator[String] =
    new Iterator[String]:
      private var nextLine: Option[String] = None
      private var done                     = false
      private var firstLine                = true
      private def advance(): Unit          =
        if nextLine.isEmpty && !done then
          val out   = new ByteArrayOutputStream()
          val sha   = MessageDigest.getInstance("SHA-256")
          var total = 0L
          var c     = in.read()
          var any   = false
          while c >= 0 && c != '\n' do
            any = true
            sha.update(c.toByte)
            total += 1
            if out.size() <= maxBytes then out.write(c)
            c = in.read()
          if c < 0 then done = true
          if !any then
            if !done then advance()
          else if total > maxBytes then
            nextLine = Some(
              Sentinel.encode(
                Sentinel.Bad(
                  "toolarge",
                  s"line is $total bytes, limit $maxBytes",
                  total,
                  Hashing.hex(sha.digest()),
                  new String(out.toByteArray.take(2048), StandardCharsets.UTF_8)
                )
              )
            )
          else
            val raw = if firstLine then Strict.stripBom(out.toByteArray) else out.toByteArray
            firstLine = false
            Strict.decode(raw, StandardCharsets.UTF_8) match
              case Left(msg) =>
                nextLine = Some(
                  Sentinel.encode(
                    Sentinel.Bad(
                      "malformed",
                      msg,
                      total,
                      Hashing.hex(sha.digest()),
                      new String(raw.take(2048), StandardCharsets.UTF_8)
                    )
                  )
                )
              case Right(t) =>
                val s = t.stripSuffix(CR)
                if s.trim.nonEmpty then
                  nextLine = Some(Sentinel.rec(s, Hashing.hex(sha.digest()), total))
                else if !done then advance()
      def hasNext: Boolean =
        advance()
        nextLine.isDefined
      def next(): String =
        advance()
        val r = nextLine.get
        nextLine = None
        r

/** Excludes sidecar and hidden files from input directories. */
final class SampleFilePathFilter extends PathFilter:
  override def accept(p: Path): Boolean =
    val n = p.getName
    !n.startsWith("_") && !n.startsWith(".") && !n.endsWith(".meta") && !n.endsWith(".crc")

/** Strict text decoding: bytes that are not valid in the charset are an error, never silently
  * replaced by U+FFFD.
  */
object Strict:
  def decode(bytes: Array[Byte], cs: Charset): Either[String, String] =
    try
      Right(
        cs.newDecoder()
          .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
          .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
          .decode(java.nio.ByteBuffer.wrap(bytes))
          .toString
      )
    catch
      case e: java.nio.charset.CharacterCodingException =>
        Left(s"invalid ${cs.name} byte sequence: ${e.getMessage}")

  /** Drops a leading UTF-8 byte order mark (EF BB BF). */
  def stripBom(bytes: Array[Byte]): Array[Byte] =
    if bytes.length >= 3 && bytes(0) == 0xef.toByte && bytes(1) == 0xbb.toByte && bytes(
        2
      ) == 0xbf.toByte
    then bytes.drop(3)
    else bytes
