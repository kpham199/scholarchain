package scholarchain.spark

import java.io.File
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files

/** Writes the default [[PipelineFixture]] (`FixtureOpts()`) to files, for local experiment runs of
  * the unchanged [[Main]]. Test scope; no Spark session, no network, no AWS.
  *
  * Usage: `scholarchain.spark.FixtureWriter --out <dir>`. Writes `<dir>/teams/{authorPaper,pair}`,
  * `<dir>/ingest/{work,mention,venue,institution,link}`,
  * `<dir>/er/{researcherCluster,workCluster,researcherDecision}` (one `part-00000.gz` NDJSON file
  * each, byte-identical to what [[PipelineSpec]] reads) and `<dir>/labels.tsv`
  * (`label<TAB>researcherId`, LF, one line per person, from `PipelineFixture.canonical`). Refuses
  * an existing non-empty `<dir>`; an existing empty directory is used.
  */
object FixtureWriter:

  def labelsTsv: String =
    PipelineFixture.labels.map((label, id) => s"$label\t$id\n").mkString

  /** Writes the fixture under `out`, or returns why it refused. */
  def write(out: File): Either[String, InputPaths] =
    if out.exists && !out.isDirectory then Left(s"--out $out exists and is not a directory")
    else if out.isDirectory && Option(out.list()).exists(_.nonEmpty) then
      Left(s"--out $out exists and is not empty; fixture output is never overwritten")
    else
      out.mkdirs()
      val paths =
        PipelineFixture.writeFixtureTo(
          PipelineFixture.mainLayoutDir(out),
          PipelineFixture.FixtureOpts()
        )
      Files.write(new File(out, "labels.tsv").toPath, labelsTsv.getBytes(UTF_8))
      Right(paths)

  def run(args: List[String]): Either[String, InputPaths] =
    args match
      case List("--out", dir) => write(new File(dir))
      case _                  => Left("usage: scholarchain.spark.FixtureWriter --out <dir>")

  def main(argv: Array[String]): Unit =
    run(argv.toList) match
      case Left(msg) => throw new IllegalArgumentException(msg)
      case Right(p)  =>
        println(s"fixture written: ${p.all.map((k, v) => s"$k=$v").mkString(" ")}")
