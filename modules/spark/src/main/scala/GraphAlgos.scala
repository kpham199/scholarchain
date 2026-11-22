package scholarchain.spark

import org.apache.spark.sql.{Column, DataFrame, SparkSession}
import org.apache.spark.sql.expressions.Window
import org.apache.spark.sql.functions.*
import org.apache.spark.sql.types.*
import scholarchain.core.GraphIds

/** Truncates the lineage of iterative algorithms. Every `every` rounds the DataFrame is written to
  * Parquet under the checkpoint directory (a shared file system path on a cluster) and read back;
  * in between it is only persisted.
  *
  * Why Parquet and not `Dataset.checkpoint()`: a checkpointed DataFrame keeps the size estimate of
  * the plan it came from, and Spark estimates the size of a join as the product of its inputs, so
  * after a few rounds the estimate is a number with millions of bits and planning (and then the
  * heap) is exhausted (seen with jstack: `BigInteger.multiplyToomCook3` in the optimizer, and an
  * OutOfMemoryError in `InjectRuntimeFilter`). A DataFrame read from files gets its real file size
  * as the estimate. The directory is never overwritten: every call writes a new sub directory.
  */
final class Checkpointer(spark: SparkSession, dir: String, every: Int):
  require(every >= 1, "checkpoint interval must be >= 1")
  private val counter                             = new java.util.concurrent.atomic.AtomicLong(0L)
  private val base                                = dir.stripSuffix("/")
  def apply(df: DataFrame, round: Int): DataFrame =
    if round % every == 0 then
      val path = s"$base/ck-${counter.incrementAndGet()}"
      df.write.mode(org.apache.spark.sql.SaveMode.ErrorIfExists).parquet(path)
      spark.read.schema(df.schema).parquet(path)
    else df.persist()

/** Result of an iterative algorithm: rounds run and whether it stopped by convergence. */
final case class IterInfo(rounds: Int, converged: Boolean)

/** Graph algorithms over DataFrames. No algorithm collects the graph on the driver: the driver sees
  * only scalar counts (change counts per round). The graph is undirected and simple: `edges(a, b,
  * weight)` with a < b, each pair once; `nodes(id)` lists every node including isolated ones.
  *
  * Partitioning: every join and group is keyed on a node id (hash partitioned by Spark with
  * `spark.sql.shuffle.partitions`). One round of a propagation algorithm is one join of the
  * symmetrised edge list with the label table (shuffle 1) and one group by node (shuffle 2). A
  * high-degree node makes one skewed partition; the sample scale does not show it, a cluster run
  * must (see the run manifest, `limitations`).
  */
object GraphAlgos:

  def symmetric(edges: DataFrame): DataFrame =
    edges
      .select(col("a").as("src"), col("b").as("dst"), col("weight"))
      .unionByName(edges.select(col("b").as("src"), col("a").as("dst"), col("weight")))

  // ------------------------------------------------------------------ degree

  /** `id, degree, weightedDegree` for every node (zero for isolated nodes). */
  def degrees(nodes: DataFrame, edges: DataFrame): DataFrame =
    val d = symmetric(edges)
      .groupBy("src")
      .agg(count(lit(1)).cast("long").as("degree"), sum(col("weight")).as("weightedDegree"))
    nodes
      .join(d, nodes("id") === d("src"), "left")
      .select(
        col("id"),
        coalesce(col("degree"), lit(0L)).as("degree"),
        coalesce(col("weightedDegree"), lit(0.0)).as("weightedDegree")
      )

  // ------------------------------------------------------------------ connected components

  /** Min-label propagation. Each node starts with its own id as label; each round it takes the
    * smallest label among itself and its neighbours; it stops when no label changes. Rounds needed
    * are bounded by the diameter of the largest component. Result: `id, componentId, componentSize`
    * with `componentId = "cc:" + smallest member id` (core [[GraphIds.ComponentId]]; the Spark
    * string minimum is the unsigned byte order of core `IdOrder`).
    */
  def components(
      nodes: DataFrame,
      edges: DataFrame,
      ck: Checkpointer,
      maxRounds: Int
  ): (DataFrame, IterInfo) =
    val sym    = symmetric(edges).select("src", "dst").persist()
    var labels = ck(nodes.select(col("id"), col("id").as("label")), 0)
    var round  = 0
    var done   = false
    while !done && round < maxRounds do
      round += 1
      val nmin = sym
        .join(labels.withColumnRenamed("id", "dst"), Seq("dst"))
        .groupBy("src")
        .agg(min(col("label")).as("nmin"))
      val next = ck(
        labels
          .join(nmin, labels("id") === nmin("src"), "left")
          .select(col("id"), least(col("label"), coalesce(col("nmin"), col("label"))).as("label")),
        round
      )
      val changed = next
        .join(labels.withColumnRenamed("label", "old"), Seq("id"))
        .where(col("label") =!= col("old"))
        .count()
      val prev = labels
      labels = next
      if prev ne next then prev.unpersist()
      done = changed == 0
    val sized = labels.groupBy("label").agg(count(lit(1)).cast("long").as("componentSize"))
    val out   = labels
      .join(sized, Seq("label"))
      .select(
        col("id"),
        concat(lit(GraphIds.ComponentId.Prefix), col("label")).as("componentId"),
        col("componentSize")
      )
    sym.unpersist()
    (out, IterInfo(round, done))

  // ------------------------------------------------------------------ k-core

  /** Coreness by peeling. For k = 1, 2, ...: repeatedly remove every node whose degree among the
    * remaining nodes is < k; nodes removed while peeling at k have coreness k - 1. A node of degree
    * 0 has coreness 0. Exact for simple undirected graphs. Cost: one degree aggregation per peeling
    * round, `rounds` is reported. Result: `id, coreness`.
    */
  def coreness(
      nodes: DataFrame,
      edges: DataFrame,
      ck: Checkpointer,
      maxRounds: Int
  ): (DataFrame, IterInfo) =
    var alive  = ck(nodes.select("id"), 0)
    var e      = ck(edges.select("a", "b"), 0)
    var result = ck(
      nodes.select(col("id"), lit(0L).as("coreness")).where(lit(false)),
      0
    )
    var k      = 1L
    var round  = 0
    var remain = alive.count()
    while remain > 0 && round < maxRounds do
      round += 1
      val deg = e
        .select(col("a").as("id"))
        .unionByName(e.select(col("b").as("id")))
        .groupBy("id")
        .agg(count(lit(1)).as("deg"))
      val remove = alive
        .join(deg, Seq("id"), "left")
        .where(coalesce(col("deg"), lit(0L)) < k)
        .select("id")
        .persist()
      val n = remove.count()
      if n == 0 then k += 1
      else
        result = ck(result.unionByName(remove.select(col("id"), lit(k - 1).as("coreness"))), round)
        alive = ck(alive.join(remove, Seq("id"), "left_anti"), round)
        val a2 = alive.withColumnRenamed("id", "a")
        val b2 = alive.withColumnRenamed("id", "b")
        e = ck(e.join(a2, Seq("a"), "left_semi").join(b2, Seq("b"), "left_semi"), round)
        remain = remain - n
      remove.unpersist()
    (result, IterInfo(round, remain == 0))

  // ------------------------------------------------------------------ communities

  /** Weighted label propagation (Raghavan, Albert, Kumara 2007) in a deterministic, semi
    * synchronous form.
    *
    * Every node starts with its own id as label. In round i every node computes the label with the
    * largest sum of edge weights among its neighbours (ties: its own current label when it is among
    * the best, otherwise the smallest label). The run stops when no node would change (a fixpoint,
    * `converged = true`) or at `maxRounds` (`converged = false`, reported). Only a pseudo random
    * but deterministic half of the nodes (`xxhash64(id, round) % 2 == 0`, a non linear hash: CRC
    * parities are affine, so they split the nodes into two fixed sets) moves in a round, because
    * plain synchronous updates oscillate (for example on a single edge). No true randomness: the
    * result depends only on the graph. LPA is a heuristic: it finds no optimum, large cliques can
    * need many rounds, and different algorithms give different partitions; the modularity of the
    * result is reported per window.
    *
    * Result: `id, communityId` with `communityId = "com:" + smallest member id` (core
    * [[GraphIds.CommunityId]]).
    */
  def communities(
      nodes: DataFrame,
      edges: DataFrame,
      ck: Checkpointer,
      maxRounds: Int
  ): (DataFrame, IterInfo) =
    val sym    = symmetric(edges).persist()
    var labels = ck(nodes.select(col("id"), col("id").as("label")), 0)
    var round  = 0
    var fixed  = false
    while !fixed && round < maxRounds do
      round += 1
      val nl = sym
        .join(labels.withColumnRenamed("id", "dst"), Seq("dst"))
        .groupBy("src", "label")
        .agg(sum(col("weight")).as("score"))
      val best = nl.groupBy("src").agg(max(col("score")).as("best"))
      val pick = nl
        .join(best, Seq("src"))
        .where(col("score") === col("best"))
        .join(labels.withColumnRenamed("id", "src").withColumnRenamed("label", "own"), Seq("src"))
        .groupBy("src")
        .agg(
          min(struct((col("label") =!= col("own")).as("notOwn"), col("label"))).as("m")
        )
        .select(col("src"), col("m.label").as("proposed"))
      // materialise the proposals: cuts the plan and tells whether any node would still change
      val prop = ck(
        labels
          .join(pick, labels("id") === pick("src"), "left")
          .select(col("id"), col("label"), coalesce(col("proposed"), col("label")).as("proposed")),
        round
      )
      val pending = prop.where(col("proposed") =!= col("label")).count()
      if pending == 0 then fixed = true
      else
        // a pseudo random but deterministic half of the nodes moves this round (plain synchronous
        // updates oscillate, for example on a single edge)
        val active = pmod(
          xxhash64(col("id"), lit(round)),
          lit(2L)
        ) === 0L
        labels = ck(
          prop.select(
            col("id"),
            when(active, col("proposed")).otherwise(col("label")).as("label")
          ),
          round
        )
    val anchor = labels.groupBy("label").agg(min(col("id")).as("anchor"))
    val out    = labels
      .join(anchor, Seq("label"))
      .select(col("id"), concat(lit(GraphIds.CommunityId.Prefix), col("anchor")).as("communityId"))
    sym.unpersist()
    (out, IterInfo(round, fixed))

  /** Per community: `communityId, size, internalEdges, internalWeight, crossCommunityEdges,
    * crossCommunityWeight` (a cross edge counts once for each of its two communities).
    */
  def communityStats(comm: DataFrame, edges: DataFrame): DataFrame =
    val ca       = comm.select(col("id").as("a"), col("communityId").as("ca"))
    val cb       = comm.select(col("id").as("b"), col("communityId").as("cb"))
    val ec       = edges.join(ca, Seq("a")).join(cb, Seq("b"))
    val internal = ec
      .where(col("ca") === col("cb"))
      .groupBy(col("ca").as("communityId"))
      .agg(count(lit(1)).cast("long").as("internalEdges"), sum(col("weight")).as("internalWeight"))
    val cross = ec
      .where(col("ca") =!= col("cb"))
      .select(col("ca").as("communityId"), col("weight"))
      .unionByName(
        ec.where(col("ca") =!= col("cb")).select(col("cb").as("communityId"), col("weight"))
      )
      .groupBy("communityId")
      .agg(
        count(lit(1)).cast("long").as("crossCommunityEdges"),
        sum(col("weight")).as("crossCommunityWeight")
      )
    comm
      .groupBy("communityId")
      .agg(count(lit(1)).cast("long").as("size"))
      .join(internal, Seq("communityId"), "left")
      .join(cross, Seq("communityId"), "left")
      .select(
        col("communityId"),
        col("size"),
        coalesce(col("internalEdges"), lit(0L)).as("internalEdges"),
        coalesce(col("internalWeight"), lit(0.0)).as("internalWeight"),
        coalesce(col("crossCommunityEdges"), lit(0L)).as("crossCommunityEdges"),
        coalesce(col("crossCommunityWeight"), lit(0.0)).as("crossCommunityWeight")
      )

  /** Weighted modularity Q = sum_c [ in_c / m - (tot_c / (2m))^2 ], m = total edge weight, in_c =
    * weight inside c, tot_c = in_c * 2 + weight leaving c. NaN-free: 0.0 for an edgeless graph.
    * Computed from the per-community aggregates (a handful of rows per community, one scalar out).
    */
  def modularity(stats: DataFrame): Double =
    val r = stats
      .agg(
        sum(col("internalWeight")).as("in"),
        sum(col("crossCommunityWeight")).as("crossTwice"),
        sum(
          pow(
            col("internalWeight") * 2.0 + col("crossCommunityWeight"),
            lit(2.0)
          )
        ).as("totSq")
      )
      .head()
    val inside = if r.isNullAt(0) then 0.0 else r.getDouble(0)
    val cross  = if r.isNullAt(1) then 0.0 else r.getDouble(1) / 2.0
    val m      = inside + cross
    if m == 0.0 then 0.0
    else
      val totSq = if r.isNullAt(2) then 0.0 else r.getDouble(2)
      inside / m - totSq / (4.0 * m * m)

  // ------------------------------------------------------------------ bridges

  /** Bridge measures per node (`id, degree, crossCommunityDegree, neighbourCommunities,
    * participationCoefficient, isBridge`).
    *
    *   - crossCommunityDegree: number of neighbours in another community.
    *   - participationCoefficient (Guimera and Amaral 2005): P_i = 1 - sum_c (k_ic / k_i)^2 with
    *     k_ic the number of neighbours of i in community c and k_i the degree. Scale: 0 (all
    *     neighbours in one community) up to 1 - 1/C when neighbours are spread evenly over C
    *     communities. It is the bridge score of this run.
    *   - isBridge: crossCommunityDegree >= 1 and participationCoefficient >= minScore
    *     (`bridge.minScore`).
    *
    * Exact, not approximate, and a function of the community assignment: a different community
    * algorithm or tie rule gives different values. A node with a single neighbour has P = 0. These
    * are structural measures, not betweenness centrality and not evidence of brokerage on their
    * own.
    */
  def bridges(
      nodes: DataFrame,
      edges: DataFrame,
      comm: DataFrame,
      minScore: Double
  ): DataFrame =
    val sym     = symmetric(edges)
    val own     = comm.select(col("id").as("src"), col("communityId").as("ownC"))
    val nc      = comm.select(col("id").as("dst"), col("communityId").as("nC"))
    val perComm = sym
      .join(own, Seq("src"))
      .join(nc, Seq("dst"))
      .groupBy("src", "ownC", "nC")
      .agg(count(lit(1)).cast("double").as("k"))
    val perNode = perComm
      .groupBy("src")
      .agg(
        sum(col("k")).as("kTotal"),
        sum(when(col("ownC") =!= col("nC"), col("k")).otherwise(0.0)).as("cross"),
        sum(col("k") * col("k")).as("kSq"),
        count(lit(1)).cast("long").as("neighbourCommunities")
      )
    nodes
      .join(perNode, nodes("id") === perNode("src"), "left")
      .select(
        col("id"),
        coalesce(col("kTotal"), lit(0.0)).cast("long").as("degree"),
        coalesce(col("cross"), lit(0.0)).cast("long").as("crossCommunityDegree"),
        coalesce(col("neighbourCommunities"), lit(0L)).as("neighbourCommunities"),
        when(col("kTotal").isNull, lit(0.0))
          .otherwise(lit(1.0) - col("kSq") / (col("kTotal") * col("kTotal")))
          .as("participationCoefficient")
      )
      .withColumn(
        "isBridge",
        col("crossCommunityDegree") >= 1 && col("participationCoefficient") >= minScore
      )

  // ------------------------------------------------------------------ bounded shortest paths

  /** Core [[GraphIds.PathId]] of a node sequence, computed in Spark: `pth:` + the lower-case hex
    * SHA-256 of the core `Hashing.digestParts` stream of the parts "scholarchain-path-v1" and the
    * nodes in order, each part written as its UTF-8 byte length, `:`, its UTF-8 bytes and `|`. Byte
    * identical to `PathId.of` (compared with it in the tests), and defined for any strings.
    */
  def pathId(nodes: Column): Column =
    val tag  = "scholarchain-path-v1"
    val head = s"${tag.getBytes(java.nio.charset.StandardCharsets.UTF_8).length}:$tag|"
    val part = (x: Column) => concat(octet_length(x).cast("string"), lit(":"), x, lit("|"))
    concat(
      lit(GraphIds.PathId.Prefix),
      sha2(concat(lit(head), array_join(transform(nodes, part), "")), 256)
    )

  /** Bounds of a path search. */
  final case class PathBounds(maxHops: Int, maxPathsPerNode: Int, maxFrontierPerPair: Int)

  /** Shortest paths (all of them, capped) for the selected pairs `pairs(src, dst)` by a breadth
    * first search run for all pairs at once. Nothing is collected: the frontier is a table of
    * `(pairId, node, path)`; each hop joins it with the symmetrised edge list (one shuffle on the
    * node id), drops nodes the pair has already visited (anti join), keeps at most
    * `maxPathsPerNode` paths per (pair, node) and at most `maxFrontierPerPair` frontier rows per
    * pair (both orderings are by path text, so the cut is deterministic), and finishes a pair at
    * the first hop that reaches its target. A search never goes beyond `maxHops` hops, so a missing
    * path means "no path within maxHops", not "no path". All-pairs shortest paths are never
    * computed: the work is bounded by (number of pairs) x (frontier cap) x (hops).
    *
    * Result: `paths(src, dst, pathId, hops, nodes)`, `status(src, dst, status, hops, pathCount)`
    * where status is `found`, `found_truncated` (found, but the frontier cap cut the search before
    * it finished: `hops` is an upper bound and `pathCount` a lower bound),
    * `not_found_within_max_hops`, `truncated_within_max_hops` (not found, and the frontier cap cut
    * the search: a path may exist), `same_node` or `node_missing`; `pathCountCapped` says the
    * per-node path cap dropped paths. The counters `dropped.pathCap` and `dropped.frontierCap`.
    */
  def shortestPaths(
      spark: SparkSession,
      nodes: DataFrame,
      edges: DataFrame,
      pairs: DataFrame,
      bounds: PathBounds,
      ck: Checkpointer
  ): (DataFrame, DataFrame, Map[String, Long]) =
    val sym = symmetric(edges).select("src", "dst").persist()
    val ps  = pairs
      .select("src", "dst")
      .distinct()
      .withColumn("pairId", concat_ws("|", col("src"), col("dst")))
    val nodeIds = nodes.select("id")
    val present = ps
      .join(nodeIds.withColumnRenamed("id", "src"), Seq("src"), "left_semi")
      .join(nodeIds.withColumnRenamed("id", "dst"), Seq("dst"), "left_semi")
    val searchable = present.where(col("src") =!= col("dst")).persist()
    val targets    = searchable.select(col("pairId"), col("dst").as("target"))
    val pairOnly   = StructType(Seq(StructField("pairId", StringType)))
    val emptyPairs =
      spark.createDataFrame(new java.util.ArrayList[org.apache.spark.sql.Row](), pairOnly)
    var frontier = ck(
      searchable.select(col("pairId"), col("src").as("node"), array(col("src")).as("path")),
      0
    )
    var visited              = ck(searchable.select(col("pairId"), col("src").as("node")), 0)
    var found: DataFrame     = null
    var truncated: DataFrame =
      ck(emptyPairs, 0) // pairs whose frontier was cut before they finished
    var capHit: DataFrame = ck(emptyPairs, 0) // pairs where paths were dropped by the path cap
    var droppedPath       = 0L
    var droppedFrontier   = 0L
    var hop               = 0
    var live              = true
    while live && hop < bounds.maxHops do
      hop += 1
      val raw = frontier
        .join(sym, frontier("node") === sym("src"))
        .select(
          col("pairId"),
          col("dst").as("node"),
          concat(col("path"), array(col("dst"))).as("path")
        )
        .join(visited, Seq("pairId", "node"), "left_anti")
        .withColumn("pathText", concat_ws(">", col("path")))
      val perNode = raw.withColumn(
        "rn",
        row_number().over(Window.partitionBy("pairId", "node").orderBy("pathText"))
      )
      // `capped` holds every node reached at this hop (at most maxPathsPerNode paths each).
      val capped  = ck(perNode.where(col("rn") <= bounds.maxPathsPerNode).drop("rn"), hop)
      val perPair = capped.withColumn(
        "rn",
        row_number().over(Window.partitionBy("pairId").orderBy("node", "pathText"))
      )
      val bounded = perPair.where(col("rn") <= bounds.maxFrontierPerPair).drop("rn")
      droppedPath += raw.count() - capped.count()
      // hits are tested on every reached node, not only on the nodes kept for the next hop
      val hitsC = ck(
        capped
          .join(targets, Seq("pairId"))
          .where(col("node") === col("target"))
          .select(col("pairId"), lit(hop).as("hops"), col("path")),
        hop
      )
      found = if found == null then hitsC else found.unionByName(hitsC)
      found = ck(found, hop)
      val hitPairs = hitsC.select("pairId").distinct()
      // path cap: at the hit hop only the target node counts, before that any node
      val overCap =
        perNode.where(col("rn") > bounds.maxPathsPerNode).select("pairId", "node").distinct()
      val capNow = overCap
        .join(hitPairs, Seq("pairId"), "left_anti")
        .select("pairId")
        .unionByName(
          overCap
            .join(targets, Seq("pairId"))
            .where(col("node") === col("target"))
            .select("pairId")
        )
        .distinct()
      capHit = ck(capHit.unionByName(capNow).distinct(), hop)
      // frontier cut: counts only for pairs that continue after this hop
      val cutPairs = perPair
        .where(col("rn") > bounds.maxFrontierPerPair)
        .select("pairId")
        .distinct()
        .join(hitPairs, Seq("pairId"), "left_anti")
      if hop < bounds.maxHops then truncated = ck(truncated.unionByName(cutPairs).distinct(), hop)
      val boundedC = ck(bounded, hop)
      droppedFrontier += capped.count() - boundedC.count()
      // every reached node is visited, including those cut from the frontier
      visited = ck(visited.unionByName(capped.select("pairId", "node").distinct()), hop)
      frontier = ck(
        boundedC.join(hitPairs, Seq("pairId"), "left_anti").select("pairId", "node", "path"),
        hop
      )
      live = !frontier.isEmpty
    sym.unpersist()
    searchable.unpersist()
    val pathsFound =
      if found == null then
        spark.createDataFrame(
          new java.util.ArrayList[org.apache.spark.sql.Row](),
          StructType(
            Seq(
              StructField("pairId", StringType),
              StructField("hops", IntegerType, nullable = false),
              StructField("path", ArrayType(StringType))
            )
          )
        )
      else found
    val paths = pathsFound
      .join(ps.select("pairId", "src", "dst"), Seq("pairId"))
      .select(
        col("src"),
        col("dst"),
        pathId(col("path")).as("pathId"),
        col("hops"),
        col("path").as("nodes")
      )
    val counts = paths
      .groupBy("src", "dst")
      .agg(count(lit(1)).cast("long").as("pathCount"), min(col("hops")).as("hops"))
    val truncFlag = truncated.withColumn("isTruncated", lit(true))
    val capFlag   = capHit.withColumn("isCapped", lit(true))
    val status    = ps
      .join(counts, Seq("src", "dst"), "left")
      .join(
        present.select("src", "dst").withColumn("bothPresent", lit(true)),
        Seq("src", "dst"),
        "left"
      )
      .join(truncFlag, Seq("pairId"), "left")
      .join(capFlag, Seq("pairId"), "left")
      .select(
        col("src"),
        col("dst"),
        when(col("src") === col("dst"), "same_node")
          .when(col("bothPresent").isNull, "node_missing")
          .when(col("pathCount").isNotNull && col("isTruncated").isNotNull, "found_truncated")
          .when(col("pathCount").isNotNull, "found")
          .when(col("isTruncated").isNotNull, "truncated_within_max_hops")
          .otherwise("not_found_within_max_hops")
          .as("status"),
        col("hops"),
        coalesce(col("pathCount"), lit(0L)).as("pathCount"),
        coalesce(col("isCapped"), lit(false)).as("pathCountCapped")
      )
    (
      paths,
      status,
      Map(
        "dropped.pathCap"     -> droppedPath,
        "dropped.frontierCap" -> droppedFrontier,
        "hopsRun"             -> hop.toLong
      )
    )
