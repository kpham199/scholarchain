package scholarchain.er.io

import java.io.{BufferedReader, InputStreamReader, OutputStreamWriter}
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, Path, Paths}
import java.util.zip.{GZIPInputStream, GZIPOutputStream}
import scala.jdk.CollectionConverters.*
import scholarchain.core.*
import upickle.default.*

/** Gzip NDJSON as written by the Phase 4 jobs (`part-r-NNNNN.gz`, one JSON record per line), read
  * through core codecs only. Any bad line fails loudly with file and line number.
  */
object Ndjson:
  def readDir[T: Reader](dir: Path): List[T] =
    require(Files.isDirectory(dir), s"not a directory: $dir")
    val listing = Files.list(dir)
    val files   =
      try
        listing
          .iterator()
          .asScala
          .filter(p => p.getFileName.toString.endsWith(".gz"))
          .toList
          .sortBy(_.getFileName.toString)
      finally listing.close()
    files.flatMap { f =>
      val in = new BufferedReader(
        new InputStreamReader(new GZIPInputStream(Files.newInputStream(f)), UTF_8)
      )
      try
        Iterator
          .continually(in.readLine())
          .takeWhile(_ != null)
          .zipWithIndex
          .filter(_._1.trim.nonEmpty)
          .map { (line, i) =>
            try read[T](line)
            catch
              case scala.util.control.NonFatal(t) =>
                throw new IllegalArgumentException(s"${f.getFileName}:${i + 1}: ${t.getMessage}", t)
          }
          .toList
      finally in.close()
    }

  /** Write `items` as `<dir>/part-00000.gz` (one gzip member, fixed header, deterministic). */
  def writeGz[T: Writer](dir: Path, items: List[T]): Path =
    Files.createDirectories(dir)
    val f   = dir.resolve("part-00000.gz")
    val out = new OutputStreamWriter(new GZIPOutputStream(Files.newOutputStream(f)), UTF_8)
    try items.foreach(i => out.write(write(i) + "\n"))
    finally out.close()
    f
