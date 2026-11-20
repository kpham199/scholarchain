package scholarchain.hadoop

import java.io.File
import scala.jdk.CollectionConverters.*

/** Runs job 1 alone on small in-memory input files. */
object IngestHarness:
  import TestEnv.*

  var counters: Map[String, Long] = Map.empty

  def ingest(
      name: String,
      files: Map[String, List[(String, String)]],
      raw: Map[String, List[(String, Array[Byte])]] = Map.empty,
      s: scholarchain.core.HadoopSettings = settings
  ): File =
    val root = freshDir(name)
    val ins  = (files
      .map((d, l) => d -> l.map((n, t) => (n, t.getBytes("UTF-8"))))
      .toList ++ raw.toList).groupMap(_._1)(_._2).view.mapValues(_.flatten.toList).toMap.map {
      (ds, fs) =>
        ds -> fs.map { (fn, text) =>
          val f = new File(root, s"in-$ds-$fn")
          java.nio.file.Files.write(f.toPath, text)
          new org.apache.hadoop.fs.Path(f.toURI.toString)
        }
    }
    val p = RunParams(
      s,
      CodeVersion,
      "snap",
      root.toURI.getPath + "logical",
      Map("dblp" -> "dblp-v", "openalex" -> "oa-v", "crossref" -> "cr-v", "orcid" -> "or-v")
    )
    val out  = new File(root, "out")
    val conf = localConf(new File(root, "_work"))
    val job  = IngestJob.build(conf, p, ins, new org.apache.hadoop.fs.Path(out.toURI.toString))
    assert(job.waitForCompletion(false), "ingest job failed")
    counters = job.getCounters.getGroupNames.asScala.toList.flatMap { g =>
      job.getCounters.getGroup(g).asScala.toList.map(c => s"$g/${c.getName}" -> c.getValue)
    }.toMap
    out

  def linesIn(out: File, kind: String): List[String] =
    val d = new File(out, kind)
    if !d.exists() then Nil
    else
      d.listFiles()
        .toList
        .filter(f => f.getName.startsWith("part-") && f.getName.endsWith(".gz"))
        .sortBy(_.getName)
        .flatMap { f =>
          val in = new java.util.zip.GZIPInputStream(java.nio.file.Files.newInputStream(f.toPath))
          try scala.io.Source.fromInputStream(in, "UTF-8").getLines().toList
          finally in.close()
        }
