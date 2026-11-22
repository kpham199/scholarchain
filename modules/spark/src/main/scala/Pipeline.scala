package scholarchain.spark

import org.apache.spark.sql.{DataFrame, Row, SparkSession}
import org.apache.spark.sql.functions.*
import org.apache.spark.sql.types.*
import scala.util.chaining.*
import scholarchain.core.*
import scholarchain.core.Ids.*

/** Algorithm and output parameters that are NOT in the Phase 3 configuration key set (the key set
  * is closed and owned by domain-engineer). They are explicit here, validated, and written to the
  * run manifest. Windows and the bridge settings come from [[PolicySettings]] (core loader).
  */
final case class JobParams(
    partitions: Int,
    buckets: Int,
    checkpointDir: String,
    checkpointEvery: Int,
    componentsMaxRounds: Int,
    kcoreMaxRounds: Int,
    lpaMaxRounds: Int,
    pathTopK: Int,
    maxPathsPerNode: Int,
    maxFrontierPerPair: Int,
    extraPathPairs: List[(String, String)],
    summaryTopCollaborators: Int,
    summaryTopMembers: Int
):
  require(partitions >= 1 && buckets >= 1, "partitions and buckets must be >= 1")
  require(checkpointEvery >= 1, "checkpointEvery must be >= 1")
  require(
    componentsMaxRounds >= 1 && kcoreMaxRounds >= 1 && lpaMaxRounds >= 1,
    "round limits must be >= 1"
  )
  require(pathTopK >= 0 && maxPathsPerNode >= 1 && maxFrontierPerPair >= 1, "bad path bounds")
  require(summaryTopCollaborators >= 1 && summaryTopMembers >= 1, "bad summary sizes")

object JobParams:
  /** Values used when a caller does not choose: small, for the sample scale. PROVISIONAL. */
  def default(checkpointDir: String): JobParams = JobParams(
    partitions = 4,
    buckets = 4,
    checkpointDir = checkpointDir,
    checkpointEvery = 1,
    componentsMaxRounds = 200, // exact algorithms: a run that hits the limit fails
    kcoreMaxRounds = 1000,
    lpaMaxRounds = 50, // heuristic: hitting the limit is flagged in every output
    pathTopK = 6,
    maxPathsPerNode = 5,
    maxFrontierPerPair = 10000,
    extraPathPairs = Nil,
    summaryTopCollaborators = 3,
    summaryTopMembers = 3
  )

/** Run result for tests and the report. */
final case class RunResult(
    runId: String,
    outputDir: String,
    counters: List[(String, Long)],
    tables: List[TableInfo],
    windowSummary: List[Map[String, Double]]
)

object Pipeline:
  val JobName = "spark-collaboration-analysis"

  private def withWindow(df: DataFrame, w: TimeWindow): DataFrame =
    df.withColumn("window", lit(WindowLabel.of(w)))
      .withColumn("windowStart", lit(w.startYear))
      .withColumn("windowEnd", lit(w.endYear))

  private def emptyDf(spark: SparkSession, schema: StructType): DataFrame =
    spark.createDataFrame(new java.util.ArrayList[Row](), schema)

  /** The per-window analytics. */
  final case class WindowOut(
      metrics: DataFrame,
      components: DataFrame,
      communities: DataFrame,
      communityStats: DataFrame,
      bridges: DataFrame,
      paths: DataFrame,
      pathStatus: DataFrame,
      summaries: DataFrame,
      scalars: Map[String, Double]
  )

  private def analyze(
      spark: SparkSession,
      wd: WindowData,
      canon: Canonical,
      pol: PolicySettings,
      p: JobParams,
      ck: Checkpointer,
      c: Counters
  ): WindowOut =
    val l      = WindowLabel.of(wd.window)
    val ck0    = (df: DataFrame) => ck(df, 0)
    val nodes  = wd.nodes.withColumnRenamed("researcherId", "id").pipe(ck0)
    val edges  = wd.edges.select("a", "b", "weight", "edgeId", "workIds").pipe(ck0)
    val nNodes = nodes.count()
    val nEdges = edges.count()

    val deg             = GraphAlgos.degrees(nodes, edges).pipe(ck0)
    val (comps, ccInfo) = GraphAlgos.components(nodes, edges, ck, p.componentsMaxRounds)
    // Components and k-core are exact: a partial result is wrong, so hitting the limit fails the run.
    if !ccInfo.converged then
      throw new IllegalStateException(
        s"connected components did not converge in window $l after ${ccInfo.rounds} rounds (job.componentsMaxRounds)"
      )
    val compsP           = comps.pipe(ck0)
    val (core, coreInfo) = GraphAlgos.coreness(nodes, edges, ck, p.kcoreMaxRounds)
    if !coreInfo.converged then
      throw new IllegalStateException(
        s"k-core did not converge in window $l after ${coreInfo.rounds} rounds (job.kcoreMaxRounds)"
      )
    val coreP = core.pipe(ck0)
    // Label propagation is a heuristic: not converging is reported in every output, not fatal.
    val (comm, lpaInfo) = GraphAlgos.communities(nodes, edges, ck, p.lpaMaxRounds)
    val commP           = comm.pipe(ck0)
    val cStats          = GraphAlgos.communityStats(commP, edges).pipe(ck0)
    val modularity      = GraphAlgos.modularity(cStats)
    val br              = GraphAlgos.bridges(nodes, edges, commP, pol.bridgeMinScore).pipe(ck0)

    // ---- invariants (hard): a failure stops the run before anything is exported
    val inv = List(
      "edgeNotCanonicalOrder"  -> edges.where(col("a") >= col("b")).count(),
      "edgeWeightNotWorkCount" -> edges.where(col("weight") =!= size(col("workIds"))).count(),
      "edgeYearOutsideWindow"  -> wd.edges
        .where(
          col("firstCollaborationYear") < wd.window.startYear ||
            col("lastCollaborationYear") > wd.window.endYear ||
            col("firstCollaborationYear") > col("lastCollaborationYear")
        )
        .count(),
      "componentRowsNotNodes"  -> math.abs(compsP.count() - nNodes),
      "communityRowsNotNodes"  -> math.abs(commP.count() - nNodes),
      "corenessRowsNotNodes"   -> math.abs(coreP.count() - nNodes),
      "communitySizesNotNodes" -> math.abs(
        cStats.agg(coalesce(sum(col("size")), lit(0L))).head().getLong(0) - nNodes
      ),
      "degreeHandshake" -> math.abs(
        deg.agg(coalesce(sum(col("degree")), lit(0L))).head().getLong(0) - 2 * nEdges
      ),
      "coreAboveDegree" -> core
        .join(deg, Seq("id"))
        .where(col("coreness") > col("degree"))
        .count()
    )
    inv.foreach((n, v) => c.add(s"invariantFailure.$l.$n", v))
    val failed = inv.filter(_._2 != 0)
    if failed.nonEmpty then
      throw new IllegalStateException(s"invariant failure in window $l: ${failed.mkString(", ")}")

    c.add(s"window.$l.components.rounds", ccInfo.rounds.toLong)
    c.add(s"window.$l.components.converged", if ccInfo.converged then 1L else 0L)
    c.add(s"window.$l.kcore.rounds", coreInfo.rounds.toLong)
    c.add(s"window.$l.kcore.converged", if coreInfo.converged then 1L else 0L)
    c.add(s"window.$l.communities.rounds", lpaInfo.rounds.toLong)
    c.add(s"window.$l.communities.converged", if lpaInfo.converged then 1L else 0L)

    val compAgg = compsP
      .agg(
        countDistinct(col("componentId")).as("n"),
        max(col("componentSize")).as("largest"),
        sum(when(col("componentSize") === 1, 1).otherwise(0)).as("singletons")
      )
      .head()
    val nComp     = compAgg.getLong(0)
    val largest   = if compAgg.isNullAt(1) then 0L else compAgg.getLong(1)
    val singles   = if compAgg.isNullAt(2) then 0L else compAgg.getLong(2)
    val nComm     = cStats.count()
    val maxCore   = coreP.agg(coalesce(max(col("coreness")), lit(0L))).head().getLong(0)
    val crossEdge =
      cStats.agg(coalesce(sum(col("crossCommunityEdges")), lit(0L))).head().getLong(0) / 2
    c.add(s"window.$l.componentCount", nComp)
    c.add(s"window.$l.largestComponentSize", largest)
    c.add(s"window.$l.singletonComponents", singles)
    c.add(s"window.$l.communityCount", nComm)
    c.add(s"window.$l.crossCommunityEdges", crossEdge)
    c.add(s"window.$l.maxCoreness", maxCore)

    // ---- metrics table: every component is its own column
    val base    = Metrics.researcher(wd, deg)
    val metrics = base
      .join(
        compsP.select(col("id").as("researcherId"), col("componentId"), col("componentSize")),
        Seq("researcherId")
      )
      .join(coreP.select(col("id").as("researcherId"), col("coreness")), Seq("researcherId"))
      .join(
        commP
          .join(
            cStats.select(col("communityId"), col("size").as("communitySize")),
            Seq("communityId")
          )
          .select(col("id").as("researcherId"), col("communityId"), col("communitySize")),
        Seq("researcherId")
      )
      .join(
        br.select(
          col("id").as("researcherId"),
          col("crossCommunityDegree"),
          col("neighbourCommunities"),
          col("participationCoefficient"),
          col("isBridge")
        ),
        Seq("researcherId")
      )
      .pipe(ck0)
    c.add(s"window.$l.metricRows", metrics.count())

    // ---- bounded paths for selected pairs
    val bestComp = compsP.orderBy(col("componentSize").desc, col("componentId")).limit(1)
    val top      = deg
      .join(compsP.join(bestComp.select("componentId"), Seq("componentId")), Seq("id"), "left_semi")
      .orderBy(col("weightedDegree").desc, col("id"))
      .limit(p.pathTopK)
      .select("id")
      .pipe(ck0)
    val l1        = top.withColumnRenamed("id", "src")
    val r1        = top.withColumnRenamed("id", "dst")
    val autoPairs = l1.crossJoin(r1).where(col("src") < col("dst"))
    val extra     =
      if p.extraPathPairs.isEmpty then
        emptyDf(
          spark,
          StructType(Seq(StructField("src", StringType), StructField("dst", StringType)))
        )
      else
        val rows = new java.util.ArrayList[Row]()
        p.extraPathPairs.foreach((x, y) => rows.add(Row(x, y)))
        spark.createDataFrame(
          rows,
          StructType(Seq(StructField("src", StringType), StructField("dst", StringType)))
        )
    val pairs                  = autoPairs.unionByName(extra).distinct()
    val (rawPaths, pstat, pcs) = GraphAlgos.shortestPaths(
      spark,
      nodes,
      edges.select("a", "b", "weight"),
      pairs,
      GraphAlgos.PathBounds(pol.bridgeMaxHops, p.maxPathsPerNode, p.maxFrontierPerPair),
      ck
    )
    val enriched = Summaries.enrichPaths(rawPaths, edges, canon.researcher).pipe(ck0)
    pcs.foreach((k, v) => c.add(s"window.$l.paths.$k", v))
    c.add(s"window.$l.paths.rows", enriched.count())
    val statusP = pstat.pipe(ck0)
    statusP
      .groupBy("status")
      .count()
      .collect() // at most four rows: one count per status value
      .foreach(r => c.add(s"window.$l.paths.pairs.${r.getString(0)}", r.getLong(1)))

    val summaries = Summaries.build(
      l,
      canon.researcher,
      metrics,
      wd.edges,
      cStats,
      commP,
      enriched,
      p.summaryTopCollaborators,
      p.summaryTopMembers,
      lpaInfo.converged,
      lpaInfo.rounds
    )
    c.add(s"window.$l.summaries", summaries.count())
    // the community convergence flag travels with every table that depends on the communities
    def withLpa(df: DataFrame): DataFrame =
      df.withColumn("communitiesConverged", lit(lpaInfo.converged))
        .withColumn("communityRounds", lit(lpaInfo.rounds))

    val avgDeg = if nNodes == 0 then 0.0 else 2.0 * nEdges / nNodes
    WindowOut(
      withLpa(metrics),
      compsP,
      withLpa(
        commP.join(
          cStats.select(col("communityId"), col("size").as("communitySize")),
          Seq("communityId")
        )
      ),
      withLpa(cStats),
      withLpa(br),
      enriched,
      statusP,
      summaries,
      Map(
        "nodes"                    -> nNodes.toDouble,
        "edges"                    -> nEdges.toDouble,
        "meanDegree"               -> avgDeg,
        "components"               -> nComp.toDouble,
        "largestComponentSize"     -> largest.toDouble,
        "largestComponentFraction" -> (if nNodes == 0 then 0.0 else largest.toDouble / nNodes),
        "singletonComponents"      -> singles.toDouble,
        "communities"              -> nComm.toDouble,
        "modularity"               -> modularity,
        "crossCommunityEdges"      -> crossEdge.toDouble,
        "maxCoreness"              -> maxCore.toDouble,
        "componentsRounds"         -> ccInfo.rounds.toDouble,
        "componentsConverged"      -> 1.0,
        "kcoreRounds"              -> coreInfo.rounds.toDouble,
        "kcoreConverged"           -> 1.0,
        "communityRounds"          -> lpaInfo.rounds.toDouble,
        "communitiesConverged"     -> (if lpaInfo.converged then 1.0 else 0.0)
      )
    )

  /** Provenance of the inputs that a run accepted. */
  final case class InputProvenance(
      datasetId: String,
      datasetVersion: String,
      codeVersion: String,
      policyVersion: String,
      hadoopCodeVersions: String
  )

  /** Checks that the Hadoop work records and the entity resolution output describe the same
    * dataset, and that both cluster files come from one entity resolution run. `hadoop` are the
    * distinct (datasetId, datasetVersion, codeVersion) of the work records, `er` the distinct
    * (datasetId, datasetVersion, codeVersion, policyVersion) of the cluster files. A Hadoop (id,
    * version) is consistent when the ER pair is equal to it, or when the ER dataset ID is a `+`
    * joined list that contains the ID and the ER version contains `id=version` (the form the entity
    * resolution job writes for several sources). Anything else throws.
    */
  def checkProvenance(
      hadoop: List[(String, String, String)],
      er: List[(String, String, String, String)]
  ): InputProvenance =
    require(hadoop.nonEmpty, "the work records carry no provenance")
    require(
      hadoop.forall((d, v, k) => d != null && v != null && k != null),
      "a work record has incomplete provenance (datasetId, datasetVersion or codeVersion is null)"
    )
    require(
      er.length == 1,
      s"researcherCluster and workCluster must come from one entity resolution run: found ${er.length} distinct provenance rows"
    )
    val (eid, ever, ecode, epolicy) = er.head
    require(
      eid != null && ever != null && ecode != null,
      "the cluster files have incomplete provenance"
    )
    hadoop.foreach { (d, v, _) =>
      val ok = (eid == d && ever == v) ||
        (eid.split("\\+").contains(d) && ever.contains(s"$d=$v"))
      require(
        ok,
        s"inconsistent input provenance: Hadoop work records are from $d version '$v', " +
          s"the entity resolution output is from $eid version '$ever'"
      )
    }
    InputProvenance(eid, ever, ecode, epolicy, hadoop.map(_._3).distinct.sorted.mkString(","))

  /** Run all jobs and export. `runNonce` is stored in the manifest; pass a fixed UUID v4 for a
    * reproducible run ID, [[RunManifest.freshNonce]] otherwise. `codeVersion` is the git commit (7
    * to 40 hex digits, optional `-dirty`).
    */
  def run(
      spark: SparkSession,
      in: InputPaths,
      pol: PolicySettings,
      p: JobParams,
      outRoot: String,
      codeVersion: String,
      runNonce: String,
      mode: String
  ): RunResult =
    require(mode == "local" || mode == "cluster", s"mode must be local or cluster, was $mode")
    val c      = new Counters
    val frames = Inputs.load(spark, in)
    frames.all.foreach((k, df) => c.add(s"input.$k.rows", df.count()))

    // ---- input checks: any broken input stops the run before anything is computed (decision:
    // fail, not reject; the inputs are core-validated outputs of Phase 4 and 5, so a violation
    // means the upstream job is broken and silently dropping rows would hide it)
    def failIf(name: String, n: Long, what: String): Unit =
      c.add(name, n)
      require(n == 0L, s"$n $what")
    frames.all.foreach { (k, df) =>
      failIf(
        s"violation.input.$k.unsupportedSchemaVersion",
        df.where(col("schemaVersion").isNull || col("schemaVersion") =!= 1).count(),
        s"record(s) of input $k have a schemaVersion other than 1"
      )
    }
    def badIds(k: String, df: DataFrame, checks: (String, String)*): Unit =
      val bad = checks
        .map((name, kind) => !udf(new IdValidUdf(kind), BooleanType)(col(name)))
        .reduce(_ || _)
      failIf(
        s"violation.input.$k.invalidId",
        df.where(bad).count(),
        s"record(s) of input $k hold an ID rejected by the core parsers"
      )
    badIds(
      "pair",
      frames.pair,
      "a"           -> "researcher",
      "b"           -> "researcher",
      "workId"      -> "work",
      "mentionRefA" -> "mention",
      "mentionRefB" -> "mention"
    )
    badIds(
      "authorPaper",
      frames.authorPaper,
      "mentionRef"   -> "mention",
      "workId"       -> "work",
      "researcherId" -> "researcher"
    )
    badIds("work", frames.work, "workId"       -> "work")
    badIds("mention", frames.mention, "workId" -> "work")
    badIds(
      "researcherCluster",
      frames.researcherCluster.select(col("resolvedId"), explode(col("members")).as("member")),
      "resolvedId" -> "researcher",
      "member"     -> "mention"
    )
    badIds(
      "workCluster",
      frames.workCluster.select(col("resolvedId"), explode(col("members")).as("member")),
      "resolvedId" -> "work",
      "member"     -> "work"
    )

    // ---- provenance: the Hadoop work records and both cluster files must describe one dataset
    val provCols = Seq(
      col("provenance.datasetId").as("d"),
      col("provenance.datasetVersion").as("v"),
      col("provenance.codeVersion").as("code")
    )
    val hadoopProv = frames.work
      .select(provCols*)
      .distinct()
      .collect() // a handful of distinct provenance rows
      .toList
      .map(r => (r.getString(0), r.getString(1), r.getString(2)))
    val erRows = frames.researcherCluster
      .select(provCols :+ col("policyVersion").as("policy")*)
      .unionByName(frames.workCluster.select(provCols :+ col("policyVersion").as("policy")*))
      .distinct()
      .collect() // exactly one row is required
      .toList
      .map(r => (r.getString(0), r.getString(1), r.getString(2), r.getString(3)))
    val er = checkProvenance(hadoopProv, erRows)
    val ck = new Checkpointer(
      spark,
      s"${p.checkpointDir.stripSuffix("/")}/$runNonce",
      p.checkpointEvery
    )
    val canon   = Canonical.build(spark, frames, c, ck)
    val pairs   = CoauthorGraph.pairWork(frames, canon, c, ck)
    val windows = Windows.of(pol.graphWindow)
    val wds     =
      windows.map(w => CoauthorGraph.forWindow(w, pol.graphPolicyVersion, canon, pairs, c, ck))
    val outs = wds.map(wd => analyze(spark, wd, canon, pol, p, ck, c))

    val params = Map(
      "input.datasetId"              -> er.datasetId,
      "input.datasetVersion"         -> er.datasetVersion,
      "hadoop.codeVersion"           -> er.hadoopCodeVersions,
      "er.codeVersion"               -> er.codeVersion,
      "er.policyVersion"             -> er.policyVersion,
      "execution.mode"               -> mode,
      "spark.master"                 -> spark.sparkContext.master,
      "spark.version"                -> spark.version,
      "spark.sql.shuffle.partitions" -> spark.conf.get("spark.sql.shuffle.partitions"),
      "graph.windows"                -> windows.map(WindowLabel.of).mkString(","),
      "graph.configuredWindow"       -> WindowLabel.of(pol.graphWindow),
      "graph.policyVersion"          -> pol.graphPolicyVersion,
      "bridge.maxHops"               -> pol.bridgeMaxHops.toString,
      "bridge.minScore"              -> pol.bridgeMinScore.toString,
      "bridge.policyVersion"         -> pol.bridgePolicyVersion,
      "job.partitions"               -> p.partitions.toString,
      "job.buckets"                  -> p.buckets.toString,
      "job.checkpointEvery"          -> p.checkpointEvery.toString,
      "job.componentsMaxRounds"      -> p.componentsMaxRounds.toString,
      "job.kcoreMaxRounds"           -> p.kcoreMaxRounds.toString,
      "job.lpaMaxRounds"             -> p.lpaMaxRounds.toString,
      "job.pathTopK"                 -> p.pathTopK.toString,
      "job.maxPathsPerNode"          -> p.maxPathsPerNode.toString,
      "job.maxFrontierPerPair"       -> p.maxFrontierPerPair.toString,
      "job.extraPathPairs"           -> p.extraPathPairs.map((a, b) => s"$a|$b").mkString(","),
      "job.summaryTopCollaborators"  -> p.summaryTopCollaborators.toString,
      "job.summaryTopMembers"        -> p.summaryTopMembers.toString,
      "config.status"                -> "PROVISIONAL (human ratifies at the Phase 6 gate)"
    ) ++ in.all.map((k, v) => s"input.$k.path" -> v)
    val prov     = Provenance(er.datasetId, er.datasetVersion, codeVersion, params, outRoot)
    val manifest = RunManifest.create(runNonce, JobName, prov) match
      case Right(m) => m
      case Left(es) => throw new IllegalArgumentException(s"invalid run manifest: $es")
    val runDir = s"$outRoot/${manifest.runId.pathSegment}"

    // ---- export
    val tables = scala.collection.mutable.ListBuffer.empty[TableInfo]
    def canonTable(name: String, df: DataFrame, key: String): Unit =
      tables += Export.bucketTable(spark, df, runDir, name, key, p.buckets, p.partitions)
    canonTable("nodes_researcher", canon.researcher, "researcherId")
    canonTable("nodes_work", canon.work, "workId")
    canonTable("nodes_venue", canon.venue, "venueId")
    canonTable("nodes_institution", canon.institution, "institutionId")
    canonTable("nodes_topic", canon.topic, "topicId")
    canonTable("edges_authored", canon.authored, "workId")
    canonTable("edges_affiliated", canon.affiliated, "researcherId")
    canonTable("edges_published_in", canon.publishedIn, "workId")
    canonTable("mention_resolution", canon.mentionMap, "mentionRef")
    canonTable("unlinked_mention_pairs", canon.openPairs, "mentionRefLeft")
    canonTable("rejects", canon.rejects, "entity")

    def windowUnion(f: (TimeWindow, WindowData, WindowOut) => DataFrame): DataFrame =
      windows
        .lazyZip(wds)
        .lazyZip(outs)
        .map((w, wd, o) => withWindow(f(w, wd, o), w))
        .reduce(_.unionByName(_))
    def winTable(name: String, df: DataFrame, sortBy: List[String]): Unit =
      tables += Export.windowTable(spark, df, runDir, name, sortBy, p.partitions)

    winTable("edges_coauthored", windowUnion((_, wd, _) => wd.edges), List("a", "b"))
    winTable("researcher_metrics", windowUnion((_, _, o) => o.metrics), List("researcherId"))
    winTable(
      "components",
      windowUnion((_, _, o) => o.components.withColumnRenamed("id", "researcherId")),
      List("researcherId")
    )
    winTable(
      "communities",
      windowUnion((_, _, o) => o.communities.withColumnRenamed("id", "researcherId")),
      List("researcherId")
    )
    winTable("community_stats", windowUnion((_, _, o) => o.communityStats), List("communityId"))
    winTable(
      "bridge_measures",
      windowUnion((_, _, o) => o.bridges.withColumnRenamed("id", "researcherId")),
      List("researcherId")
    )
    winTable("path_evidence", windowUnion((_, _, o) => o.paths), List("src", "dst", "pathId"))
    winTable("path_status", windowUnion((_, _, o) => o.pathStatus), List("src", "dst"))
    winTable("summaries", windowUnion((_, _, o) => o.summaries), List("summaryId"))
    val wsum = Metrics.windowSummary(spark, windows.map(WindowLabel.of).zip(outs.map(_.scalars)))
    winTable("window_summary", wsum, List("window"))
    val temporal = Metrics.temporal(windows.map(WindowLabel.of).zip(outs.map(_.metrics)))
    winTable("temporal_metrics", temporal, List("researcherId", "metric"))
    val trans = Metrics.transitions(
      spark,
      windows
        .filter(w => w.startYear == w.endYear)
        .zip(wds.filter(wd => wd.window.startYear == wd.window.endYear))
        .sliding(2)
        .collect { case Seq((w1, d1), (w2, d2)) =>
          (
            WindowLabel.of(w1),
            WindowLabel.of(w2),
            Metrics.transition(spark, WindowLabel.of(w1), d1, WindowLabel.of(w2), d2)
          )
        }
        .toList
    )
    if !trans.isEmpty then
      winTable(
        "window_transitions",
        trans.withColumnRenamed("fromWindow", "window"),
        List("toWindow")
      )

    // ---- run files
    val cs            = c.result
    val counterValues = cs
      .map { (n, v) =>
        require(v >= 0L, s"counter $n is negative ($v): a bug, not a value to clamp")
        CounterValue("scholarchain.spark", n, v)
      }
      .sortBy(x => (x.group, x.name))(using Ordering.Tuple2(IdOrder, IdOrder))
    val report = RunReport(
      RunReport.SchemaVersion,
      manifest,
      counterValues,
      in.all.map(_._2),
      tables.toList.map(_.path)
    )
    val errs = summon[Validator[RunReport]].errors(report)
    require(errs.isEmpty, s"run report invalid: $errs")
    Export.writeText(spark, s"$runDir/_RUN.json", Wire.write(report))

    val convergence = ujson.Obj.from(
      windows.map(WindowLabel.of).zip(outs.map(_.scalars)).map { (w, s) =>
        def one(rounds: String, converged: String) = ujson.Obj(
          "rounds"    -> ujson.Num(s(rounds)),
          "converged" -> ujson.Bool(s(converged) == 1.0)
        )
        w -> (ujson.Obj(
          "components"  -> one("componentsRounds", "componentsConverged"),
          "kcore"       -> one("kcoreRounds", "kcoreConverged"),
          "communities" -> one("communityRounds", "communitiesConverged")
        ): ujson.Value)
      }
    )
    val unconverged = windows
      .map(WindowLabel.of)
      .zip(outs.map(_.scalars))
      .filter((_, s) => s("communitiesConverged") != 1.0)
      .map(_._1)
    val scaleNote =
      if mode == "local" then
        s"Local-mode run (spark.master=${spark.sparkContext.master}); no cluster run was made. Skew on high-degree nodes, shuffle volume and iteration counts at scale are unmeasured."
      else
        s"Cluster-mode run (spark.master=${spark.sparkContext.master}). Skew, shuffle volume and iteration counts were not analysed by this module."
    val details = ujson.Obj(
      "runId"     -> manifest.runId.value,
      "status"    -> "PROVISIONAL configuration",
      "execution" -> ujson.Obj(
        "mode"                         -> mode,
        "spark.master"                 -> spark.sparkContext.master,
        "spark.version"                -> spark.version,
        "spark.sql.shuffle.partitions" -> spark.conf.get("spark.sql.shuffle.partitions"),
        "jobPartitions"                -> ujson.Num(p.partitions.toDouble)
      ),
      "provenanceNote" -> "Provenance.outputLocation in _RUN.json is the output root; the per-table paths are in this file (tables) and in _RUN.json outputs.",
      "windows" -> ujson.Arr.from(windows.map(w => ujson.Str(WindowLabel.of(w)))),
      "windowRule" -> ("A canonical work is in a window when its canonical year (preferred source record: dblp, crossref, openalex) lies in [start, end] inclusive. " +
        "Yearly slices are inside the configured window. Edge counts, components and communities are not additive across windows; first and last collaboration year are computed inside the window only. " +
        "Works whose year is outside the configured window are excluded from every window."),
      "inputs" -> ujson.Obj.from(in.all.map((k, v) => k -> (ujson.Str(v): ujson.Value))),
      "tables" -> ujson.Arr.from(
        tables.toList.map(t =>
          ujson.Obj(
            "table"       -> t.name,
            "path"        -> t.path,
            "rows"        -> ujson.Num(t.rows.toDouble),
            "partitions"  -> ujson.Num(t.partitions.toDouble),
            "files"       -> ujson.Num(t.files.toDouble),
            "partitionBy" -> ujson.Arr.from(t.partitionColumns.map(ujson.Str(_))),
            "fingerprint" -> t.fingerprint.toString
          )
        )
      ),
      "algorithms" -> ujson.Obj(
        "convergence" -> convergence,
        "components" -> "min-label propagation, DataFrame joins, checkpointed; the run fails when it hits job.componentsMaxRounds",
        "communities" -> "weighted label propagation, deterministic, pseudo random half of the nodes moves per round, stops at a fixpoint or at job.lpaMaxRounds; modularity reported per window; communitiesConverged and communityRounds are columns of communities, community_stats, bridge_measures and researcher_metrics",
        "kcore" -> "exact peeling, one degree aggregation per round; the run fails when it hits job.kcoreMaxRounds",
        "bridges" -> "crossCommunityDegree and participationCoefficient (exact), isBridge = crossCommunityDegree >= 1 and participationCoefficient >= bridge.minScore",
        "paths" -> s"multi-pair BFS, all shortest paths capped, at most ${pol.bridgeMaxHops} hops (bridge.maxHops)"
      ),
      "limitations" -> ujson.Arr(
        scaleNote,
        "Label propagation is a heuristic; communities and bridge measures depend on it." +
          (if unconverged.isEmpty then ""
           else
             s" Label propagation did NOT converge in window(s) ${unconverged.mkString(", ")}: the community assignment, the community statistics, the bridge measures and the community and researcher summaries of those windows are not a fixpoint."),
        "isBridge with bridge.minScore 0.0 only requires crossCommunityDegree >= 1 (the participation coefficient is always >= 0); a node with P = 0 has no neighbour outside its community and is never a bridge.",
        "C_r and W_r exclude collaborators on works above the Hadoop team size limit (no pair records).",
        "Symbols P_r, C_r, T_r, A_r, M_r, W_r are defined in Metrics.scala; the brief did not define them.",
        "The Phase 4 output has no Topic records and no work_topic links: the Topic table is empty.",
        "Configuration values are PROVISIONAL until the human ratifies them."
      )
    )
    Export.writeText(spark, s"$runDir/run-details.json", ujson.write(details, indent = 2))
    LoadManifests.build(manifest.runId.value, runDir, tables.toList).foreach { (f, txt) =>
      Export.writeText(spark, s"$runDir/load-manifests/$f", txt)
    }

    RunResult(
      manifest.runId.value,
      runDir,
      cs,
      tables.toList,
      outs.map(_.scalars)
    )
