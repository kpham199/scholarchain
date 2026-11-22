package scholarchain.spark

import java.io.File
import org.apache.spark.sql.functions.*

/** Prints distributions of the exported metrics of one run (`--run <run directory>`), for the run
  * report. Read only: nothing is written. Quantiles are exact (`percentile`) over the researcher
  * rows of each window.
  */
object Describe:
  private val Metrics = List(
    "p_r",
    "c_r",
    "t_r",
    "a_r",
    "m_r",
    "w_r",
    "coreness",
    "componentSize",
    "communitySize",
    "crossCommunityDegree",
    "participationCoefficient"
  )

  def main(argv: Array[String]): Unit =
    val run = argv.dropWhile(_ != "--run").drop(1).headOption.getOrElse(sys.error("missing --run"))
    val tmp = argv.dropWhile(_ != "--tmp").drop(1).headOption.getOrElse(sys.error("missing --tmp"))
    val spark = SparkSessions.local("describe", 2, new File(tmp))
    try
      val m = spark.read.parquet(s"$run/researcher_metrics")
      for w <- m.select("window").distinct().collect().map(_.getString(0)).sorted do
        val d = m.where(col("window") === w)
        println(s"WINDOW $w researchers=${d.count()}")
        for c <- Metrics do
          val r = d
            .agg(
              min(col(c)).cast("double"),
              percentile(col(c).cast("double"), lit(0.5)),
              percentile(col(c).cast("double"), lit(0.9)),
              max(col(c)).cast("double"),
              avg(col(c).cast("double"))
            )
            .head()
          println(
            f"DIST $w%-10s $c%-26s min=${r.getDouble(0)}%.3f median=${r.getDouble(1)}%.3f " +
              f"p90=${r.getDouble(2)}%.3f max=${r.getDouble(3)}%.3f mean=${r.getDouble(4)}%.3f"
          )
        val cs = d
          .select("componentId", "componentSize")
          .distinct()
          .groupBy("componentSize")
          .count()
          .orderBy(col("componentSize").desc)
          .limit(5)
          .collect()
          .map(r => s"size ${r.getLong(0)} x${r.getLong(1)}")
        println(s"COMPSIZES $w top5 (size x count): ${cs.mkString(", ")}")
        val bridges = d.where(col("isBridge")).count()
        println(s"BRIDGES $w researchers flagged isBridge=$bridges")
      val ps = spark.read.parquet(s"$run/path_status")
      ps.groupBy("window", "status").count().orderBy("window", "status").collect().foreach { r =>
        println(s"PATHSTATUS ${r.getString(0)} ${r.getString(1)} ${r.getLong(2)}")
      }
      val pe = spark.read.parquet(s"$run/path_evidence")
      pe.groupBy("window", "hops").count().orderBy("window", "hops").collect().foreach { r =>
        println(s"PATHROWS ${r.getString(0)} hops=${r.getInt(1)} paths=${r.getLong(2)}")
      }
      spark.read.parquet(s"$run/window_summary").orderBy("window").collect().foreach { r =>
        println(s"WINDOWSUMMARY ${r.getValuesMap[Any](r.schema.fieldNames.toSeq)}")
      }
      // window_transitions exists only when the window list has at least two yearly slices
      scala.util.Try(spark.read.parquet(s"$run/window_transitions")).toOption.foreach {
        _.collect().foreach { r =>
          println(s"TRANSITION ${r.getValuesMap[Any](r.schema.fieldNames.toSeq)}")
        }
      }
    finally spark.stop()
