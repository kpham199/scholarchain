package scholarchain.spark

import org.apache.spark.sql.{DataFrame, Row, SparkSession}
import org.apache.spark.sql.functions.*
import org.apache.spark.sql.types.*

/** Collaboration breadth and team-size statistics (job 3), one row per researcher and window. Every
  * component is its own column; there is no combined score.
  *
  * Definitions (all inside the window; a work belongs to it by the inclusion rule in [[Windows]]).
  * The brief names the six symbols without defining them; these are the definitions this module
  * uses (see the run manifest and the report, open item for the human):
  *   - `p_r`: P_r, publications: number of distinct canonical works the researcher authored.
  *   - `c_r`: C_r, coauthors: number of distinct coauthors = degree in the coauthorship graph of
  *     the window. Collaborators on works whose team is over the Hadoop team limit (no pair
  *     records) are not counted; the run counts such works (`worksWithTeamOver1ButNoPairs`).
  *   - `t_r`: T_r, total team size: sum of the team sizes of the researcher's works (team size =
  *     number of distinct canonical researchers on the work, the researcher included, where an
  *     unresolved cross-source author slot counts once: see below).
  *
  * Unresolved cross-source slots (graph.unresolvedSlotPolicy): when two source records of one
  * canonical work list different researchers at the same position and entity resolution left that
  * mention pair open (unresolved or conflict), the slot is ONE team position. On that work only the
  * researcher from the preferred source (dblp, crossref, openalex, then the smaller ID) takes part
  * in the window graph; the other is shadowed on that work (no team membership, no pair, so it adds
  * nothing to anyone's p_r, c_r, t_r or w_r through that work). No researcher IDs are merged; both
  * nodes and both `edges_authored` rows stay. So C_r counts distinct coauthor IDs, and a split slot
  * contributes one of them per work. Counters: `canonical.work.unresolvedSlotSplit`,
  * `canonical.slot.openSplit*`, `canonical.authored.unresolvedSlotShadowed`,
  * `pair.unresolvedSlotShadowed.dropped`, `canonical.work.teamSizeAboveMaxSourceTeam`.
  *   - `a_r`: A_r, average team size = t_r / p_r.
  *   - `m_r`: M_r, maximum team size over the researcher's works; `m_work_ids` lists every work
  *     that attains it (sorted).
  *   - `w_r`: W_r, weighted degree = sum of jointPublicationCount over the researcher's edges.
  */
object Metrics:

  def researcher(wd: WindowData, deg: DataFrame): DataFrame =
    val a   = wd.authorship
    val pub = a
      .groupBy("researcherId")
      .agg(
        count(lit(1)).cast("long").as("p_r"),
        sum(col("teamSize")).cast("long").as("t_r"),
        avg(col("teamSize")).as("a_r"),
        max(col("teamSize")).cast("int").as("m_r")
      )
    val mWorks = a
      .join(pub.select(col("researcherId"), col("m_r")), Seq("researcherId"))
      .where(col("teamSize") === col("m_r"))
      .groupBy("researcherId")
      .agg(array_sort(collect_set(col("workId"))).as("m_work_ids"))
    pub
      .join(mWorks, Seq("researcherId"))
      .join(
        deg.select(
          col("id").as("researcherId"),
          col("degree").as("c_r"),
          col("weightedDegree").as("w_r")
        ),
        Seq("researcherId")
      )
      .select("researcherId", "p_r", "c_r", "t_r", "a_r", "m_r", "w_r", "m_work_ids")

  /** Window summary row with the observed scalars. */
  def windowSummary(
      spark: SparkSession,
      rows: List[(String, Map[String, Double])]
  ): DataFrame =
    val keys   = rows.flatMap(_._2.keys).distinct.sorted
    val schema = StructType(
      StructField("window", StringType) +: keys.map(k => StructField(k, DoubleType))
    )
    val data = new java.util.ArrayList[Row]()
    rows.foreach { (w, m) =>
      data.add(Row.fromSeq(w +: keys.map(k => m.get(k).map(Double.box).orNull)))
    }
    spark.createDataFrame(data, schema)

  /** Long form of selected per-researcher metrics over all windows: `window, researcherId, metric,
    * value`. Use it to compare yearly slices with each other and with the full window.
    */
  def temporal(perWindow: List[(String, DataFrame)]): DataFrame =
    perWindow
      .map { (label, m) =>
        m.select(
          lit(label).as("window"),
          col("researcherId"),
          expr(
            "stack(8, 'p_r', cast(p_r as double), 'c_r', cast(c_r as double), " +
              "'t_r', cast(t_r as double), 'a_r', a_r, 'm_r', cast(m_r as double), 'w_r', w_r, " +
              "'coreness', cast(coreness as double), 'componentSize', cast(componentSize as double)) " +
              "as (metric, value)"
          )
        )
      }
      .reduce(_.unionByName(_))

  /** Edge and node overlap between two windows: how much of the first window survives in the second
    * (`window_transitions`).
    */
  def transition(
      spark: SparkSession,
      fromLabel: String,
      from: WindowData,
      toLabel: String,
      to: WindowData
  ): Map[String, Double] =
    val ef = from.edges.select("a", "b")
    val et = to.edges.select("a", "b")
    val nf = from.nodes
    val nt = to.nodes
    Map(
      "edgesFrom" -> ef.count().toDouble,
      "edgesTo"   -> et.count().toDouble,
      "edgesBoth" -> ef.join(et, Seq("a", "b"), "left_semi").count().toDouble,
      "nodesFrom" -> nf.count().toDouble,
      "nodesTo"   -> nt.count().toDouble,
      "nodesBoth" -> nf.join(nt, Seq("researcherId"), "left_semi").count().toDouble
    )

  def transitions(
      spark: SparkSession,
      rows: List[(String, String, Map[String, Double])]
  ): DataFrame =
    val keys   = rows.flatMap(_._3.keys).distinct.sorted
    val schema = StructType(
      Seq(StructField("fromWindow", StringType), StructField("toWindow", StringType)) ++
        keys.map(k => StructField(k, DoubleType))
    )
    val data = new java.util.ArrayList[Row]()
    rows.foreach { (f, t, m) =>
      data.add(Row.fromSeq(Seq(f, t) ++ keys.map(k => m.get(k).map(Double.box).orNull)))
    }
    spark.createDataFrame(data, schema)
