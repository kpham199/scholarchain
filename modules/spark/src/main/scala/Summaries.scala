package scholarchain.spark

import org.apache.spark.sql.{Column, DataFrame}
import org.apache.spark.sql.expressions.Window
import org.apache.spark.sql.functions.*
import scholarchain.core.{GraphIds, SummaryKind}

/** Path evidence and semantic-context summaries (jobs 5 and 10).
  *
  * Every summary text is a fixed template filled with values computed by the jobs or copied from
  * source records (names, work IDs, counts). No model writes any text. Each summary carries the IDs
  * of everything it states in `evidenceIds` (researcher, edge, work, component, community and path
  * IDs, all parseable by core `GraphIds.EvidenceId`), so a runtime claim built on a summary can
  * cite them. Summary IDs are core [[GraphIds.SummaryId]]s: `sum:<kind>:<window>:<entity ID>`.
  */
object Summaries:

  private def idPrefix(kind: SummaryKind, windowLabel: String): Column =
    lit(s"${GraphIds.SummaryId.Prefix}${kind.wire}:$windowLabel:")

  /** Joins the pair status (`status`, `pathCountCapped`) of `status(src, dst, ...)` to the path
    * evidence, so that a path of a `found_truncated` pair is not presented as a shortest path.
    */
  def withPathStatus(paths: DataFrame, status: DataFrame): DataFrame =
    paths.join(status.select("src", "dst", "status", "pathCountCapped"), Seq("src", "dst"))

  /** Adds per-hop evidence to the found paths: `nodeNames`, `edgeIds`, `edgeWeights` (joint
    * publication counts) and `evidenceWorkIds` (the smallest supporting work ID of each hop).
    * Result columns: `src, dst, pathId, hops, nodes, nodeNames, edgeIds, edgeWeights,
    * evidenceWorkIds, minEdgeWeight`.
    */
  def enrichPaths(paths: DataFrame, edges: DataFrame, names: DataFrame): DataFrame =
    val hopRows = paths
      .withColumn("i", explode(sequence(lit(0), size(col("nodes")) - 2)))
      .withColumn("x", col("nodes")(col("i")))
      .withColumn("y", col("nodes")(col("i") + 1))
      .withColumn("a", least(col("x"), col("y")))
      .withColumn("b", greatest(col("x"), col("y")))
      .join(
        edges.select(
          col("a"),
          col("b"),
          col("edgeId"),
          col("weight").as("ew"),
          element_at(col("workIds"), 1).as("firstWork")
        ),
        Seq("a", "b"),
        "left"
      )
    val perPath = hopRows
      .groupBy("src", "dst", "pathId", "hops", "nodes")
      .agg(
        sort_array(collect_list(struct(col("i"), col("edgeId"), col("ew"), col("firstWork"))))
          .as("hs")
      )
      .select(
        col("src"),
        col("dst"),
        col("pathId"),
        col("hops"),
        col("nodes"),
        transform(col("hs"), h => h("edgeId")).as("edgeIds"),
        transform(col("hs"), h => h("ew")).as("edgeWeights"),
        transform(col("hs"), h => h("firstWork")).as("evidenceWorkIds")
      )
      .withColumn("minEdgeWeight", array_min(col("edgeWeights")))
    val nameRows = perPath
      .select(col("pathId"), posexplode(col("nodes")).as(Seq("pos", "nodeId")))
      .join(
        names.select(col("researcherId").as("nodeId"), col("displayName")),
        Seq("nodeId"),
        "left"
      )
      .groupBy("pathId")
      .agg(
        transform(
          sort_array(
            collect_list(struct(col("pos"), coalesce(col("displayName"), col("nodeId")).as("txt")))
          ),
          t => t.getField("txt")
        ).as("nodeNames")
      )
    perPath
      .join(nameRows, Seq("pathId"))
      .select(
        "src",
        "dst",
        "pathId",
        "hops",
        "nodes",
        "nodeNames",
        "edgeIds",
        "edgeWeights",
        "evidenceWorkIds",
        "minEdgeWeight"
      )

  private def num(c: Column): Column = round(c, 3).cast("string")

  /** `summaryId, kind, entityId, text, evidenceIds`. Kinds: `researcher`, `community`, `path`. */
  def build(
      windowLabel: String,
      names: DataFrame,
      metrics: DataFrame, // researcher metrics + component, coreness, community, bridge columns
      edges: DataFrame,
      commStats: DataFrame,
      comm: DataFrame,
      paths: DataFrame, // enriched, with the pair status (withPathStatus)
      topCollaborators: Int,
      topMembers: Int,
      lpaConverged: Boolean,
      lpaRounds: Int
  ): DataFrame =
    val nm = names.select(col("researcherId"), col("displayName"))
    // the community assignment is a heuristic; when it did not reach a fixpoint every text says so
    val caveat: Column =
      if lpaConverged then lit("")
      else lit(s" Caveat: community assignment did not converge after $lpaRounds rounds.")

    // ---------------------------------------------------------------- researchers
    val sym = edges
      .select(col("a").as("rid"), col("b").as("other"), col("weight"), col("edgeId"))
      .unionByName(
        edges.select(col("b").as("rid"), col("a").as("other"), col("weight"), col("edgeId"))
      )
      .join(
        nm.select(col("researcherId").as("other"), col("displayName").as("otherName")),
        Seq("other"),
        "left"
      )
    val ranked = sym
      .withColumn(
        "rk",
        row_number().over(Window.partitionBy("rid").orderBy(col("weight").desc, col("other")))
      )
      .where(col("rk") <= topCollaborators)
    val collab = ranked
      .groupBy("rid")
      .agg(
        concat_ws(
          "; ",
          transform(
            sort_array(
              collect_list(
                struct(
                  col("rk"),
                  concat(
                    coalesce(col("otherName"), col("other")),
                    lit(" ("),
                    col("weight").cast("long").cast("string"),
                    lit(" joint work(s))")
                  ).as("txt")
                )
              )
            ),
            t => t.getField("txt")
          )
        ).as("collabText"),
        sort_array(collect_list(col("edgeId"))).as("edgeIds"),
        sort_array(collect_list(col("other"))).as("others")
      )
    val rs = metrics
      .join(nm, Seq("researcherId"), "left")
      .join(collab, metrics("researcherId") === collab("rid"), "left")
      .select(
        concat(idPrefix(SummaryKind.Researcher, windowLabel), col("researcherId")).as("summaryId"),
        lit("researcher").as("kind"),
        col("researcherId").as("entityId"),
        concat(
          coalesce(col("displayName"), col("researcherId")),
          lit(" ("),
          col("researcherId"),
          lit(") in window "),
          lit(windowLabel),
          lit(": "),
          col("p_r").cast("string"),
          lit(" publication(s), "),
          col("c_r").cast("string"),
          lit(" distinct coauthor(s), weighted degree "),
          num(col("w_r")),
          lit("; team size mean "),
          num(col("a_r")),
          lit(", maximum "),
          col("m_r").cast("string"),
          lit(" (work(s) "),
          concat_ws(", ", col("m_work_ids")),
          lit("); component "),
          col("componentId"),
          lit(" of size "),
          col("componentSize").cast("string"),
          lit("; community "),
          col("communityId"),
          lit("; coreness "),
          col("coreness").cast("string"),
          lit("; participation coefficient "),
          num(col("participationCoefficient")),
          lit(", "),
          col("crossCommunityDegree").cast("string"),
          lit(" cross-community neighbour(s)"),
          when(col("collabText").isNotNull, concat(lit("; top collaborators: "), col("collabText")))
            .otherwise(lit("; no coauthor in this window")),
          lit("."),
          caveat
        ).as("text"),
        array_sort(
          array_distinct(
            concat(
              array(col("researcherId"), col("componentId"), col("communityId")),
              col("m_work_ids"),
              coalesce(col("edgeIds"), array().cast("array<string>")),
              coalesce(col("others"), array().cast("array<string>"))
            )
          )
        ).as("evidenceIds")
      )

    // ---------------------------------------------------------------- communities
    val memberRank = comm
      .join(
        metrics.select(col("researcherId").as("id"), col("w_r")),
        Seq("id")
      )
      .join(nm.withColumnRenamed("researcherId", "id"), Seq("id"), "left")
      .withColumn(
        "rk",
        row_number().over(Window.partitionBy("communityId").orderBy(col("w_r").desc, col("id")))
      )
      .where(col("rk") <= topMembers)
    val top = memberRank
      .groupBy("communityId")
      .agg(
        concat_ws(
          "; ",
          transform(
            sort_array(
              collect_list(
                struct(
                  col("rk"),
                  concat(
                    coalesce(col("displayName"), col("id")),
                    lit(" (weighted degree "),
                    num(col("w_r")),
                    lit(")")
                  ).as("txt")
                )
              )
            ),
            t => t.getField("txt")
          )
        ).as("topText"),
        sort_array(collect_list(col("id"))).as("topIds")
      )
    val cs = commStats
      .join(top, Seq("communityId"), "left")
      .select(
        concat(idPrefix(SummaryKind.Community, windowLabel), col("communityId")).as("summaryId"),
        lit("community").as("kind"),
        col("communityId").as("entityId"),
        concat(
          lit("Community "),
          col("communityId"),
          lit(" in window "),
          lit(windowLabel),
          lit(": "),
          col("size").cast("string"),
          lit(" researcher(s), "),
          col("internalEdges").cast("string"),
          lit(" internal and "),
          col("crossCommunityEdges").cast("string"),
          lit(" cross-community collaboration edge(s) (weight "),
          num(col("crossCommunityWeight")),
          lit("); highest weighted degree: "),
          coalesce(col("topText"), lit("none")),
          lit("."),
          caveat
        ).as("text"),
        array_sort(
          array_distinct(
            concat(
              array(col("communityId")),
              coalesce(col("topIds"), array().cast("array<string>"))
            )
          )
        ).as("evidenceIds")
      )

    rs.unionByName(cs).unionByName(pathSummaries(windowLabel, paths))

  /** Path summaries (`summaryId, kind, entityId, text, evidenceIds`) from enriched paths that carry
    * the pair status ([[withPathStatus]]). A path of a `found_truncated` pair is "A path (search
    * truncated; may not be shortest)", because its hop count is only an upper bound; every other
    * found path is a shortest path.
    */
  def pathSummaries(windowLabel: String, paths: DataFrame): DataFrame =
    val opening = when(
      col("status") === "found_truncated",
      lit("A path (search truncated; may not be shortest) in window ")
    ).otherwise(lit("Shortest path in window "))
    paths.select(
      concat(idPrefix(SummaryKind.Path, windowLabel), col("pathId")).as("summaryId"),
      lit("path").as("kind"),
      col("pathId").as("entityId"),
      concat(
        opening,
        lit(windowLabel),
        lit(" from "),
        col("nodeNames")(0),
        lit(" to "),
        element_at(col("nodeNames"), -1),
        lit(", "),
        col("hops").cast("string"),
        lit(" hop(s): "),
        concat_ws(
          " - ",
          transform(
            sequence(lit(0), size(col("nodeNames")) - 1),
            i =>
              when(
                i < size(col("edgeWeights")),
                concat(
                  col("nodeNames")(i),
                  lit(" -["),
                  col("edgeWeights")(i).cast("long").cast("string"),
                  lit(" joint work(s)]")
                )
              ).otherwise(col("nodeNames")(i))
          )
        ),
        lit(".")
      ).as("text"),
      array_sort(
        array_distinct(
          concat(array(col("pathId")), col("nodes"), col("edgeIds"), col("evidenceWorkIds"))
        )
      ).as("evidenceIds")
    )
