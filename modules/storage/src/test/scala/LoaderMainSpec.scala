package scholarchain.storage

import java.nio.charset.StandardCharsets.UTF_8
import org.scalatest.funsuite.AnyFunSuite
import scholarchain.core.*
import scholarchain.core.Ids.*
import scholarchain.storage.StorageFixtures.*

/** LoaderMain wiring with fake ports: stage order, existing loaders, refusals, exit codes, one
  * summary line per stage, and provenance recorded by the existing loaders.
  */
class LoaderMainSpec extends AnyFunSuite:
  private val run  = runId("loader-main-1")
  private val keys = S3Keys(settings.s3)

  private final class World(
      embedderFor: EmbedBudget => Embedder = b =>
        CappedEmbedder(
          DeterministicEmbedder(
            settings.vectors.embeddingModelId,
            settings.vectors.embeddingDimensions
          ),
          b
        ),
      cap: Long = 1000000L,
      rowsFor: InMemoryObjectStore => TableRowSource = _ =>
        MapRowSource(neptuneRows() ++ Map("summaries" -> summaryRows)),
      manifests: Boolean = true
  ):
    val objects = InMemoryObjectStore()
    val kv      = InMemoryKeyValueStore(settings.dynamo)
    val bulk    = FakeBulkLoader()
    val vectors = InMemoryVectorStore()
    val sleeper = RecordingSleeper()
    val budget  = EmbedBudget(cap)
    val out     = List.newBuilder[String]
    val ports   = LoaderPorts(
      objects,
      kv,
      bulk,
      vectors,
      rowsFor(objects),
      Some(embedderFor(budget)),
      Some(budget),
      Retry(settings.retry, sleeper, () => 0.0),
      FixedClock(1000L),
      sleeper
    )
    if manifests then
      put(LoadTarget.Neptune, manifest(LoadTarget.Neptune, run, neptuneTables(neptuneRows())))
      put(LoadTarget.S3Vectors, vectorManifest(run, summaryRows))

    def put(t: LoadTarget, m: LoadManifest): Unit =
      objects.putIfAbsent(
        settings.s3.dataBucket,
        keys.graphLoadManifest(run, t),
        LoadManifest.write(m).getBytes(UTF_8),
        ObjectMeta("0" * 64, Nil, run.value, "application/json")
      )

    def go(stages: String, codeVersion: String = loaderCommit, extra: List[String] = Nil): Int =
      val args = LoaderArgs
        .parse(List("--graph-run", run.pathSegment, "--stages", stages) ++ extra)
        .fold(e => fail(e), identity)
      LoaderMain.run(args, settings, codeVersion, ports, out += _)

    def lines: List[String]       = out.result()
    def ledger: List[LedgerEntry] =
      val l = RunLedger(kv, settings.dynamo.runLedger, ports.retry, ports.clock)
      kv.items(settings.dynamo.runLedger).map(i => l.fromItem(i).fold(e => fail(e), identity))

  test("happy path: neptune then s3vectors through the existing loaders, exit 0, provenance") {
    val w = World()
    assert(w.go("s3vectors,neptune") == 0, w.lines)
    val ls = w.lines
    assert(ls.size == 3)
    assert(ls(0).startsWith("loader stage=neptune status=OK "), ls(0))
    assert(ls(1).startsWith("loader stage=s3vectors status=OK "), ls(1))
    assert(ls(1).contains("written=4") && ls(1).contains(s"runId=${run.value}"))
    assert(ls(2).startsWith("loader summary exit=0 "))
    assert(ls(2).contains(s"loaderCodeVersion=$loaderCommit"))
    assert(ls(2).contains("stages=neptune:OK,s3vectors:OK"))
    assert(w.budget.used > 0 && ls(2).contains(s"embedTokensUsed=${w.budget.used}"))
    assert(ls(2).contains(s"embedTokensRemaining=${w.budget.remaining} embedTokenCap=1000000"))
    assert(w.bulk.requests.size == 2 && w.bulk.statusCalls.nonEmpty)
    assert(w.vectors.vectors.size == 4)

    // provenance, as recorded by the loaders: input dataset and version, input and loader code
    // versions, parameters, output root and report keys
    val entries = w.ledger
    assert(entries.map(_.target).toSet == Set(LoadTarget.Neptune, LoadTarget.S3Vectors))
    entries.foreach { e =>
      assert(e.status == LedgerStatus.Completed, e.table.table)
      assert(e.datasetId == "example-dataset" && e.datasetVersion == "2026-11-01")
      assert(e.codeVersion == cleanCommit)
      assert(e.detail("loaderCodeVersion") == loaderCommit)
      assert(ujson.read(e.detail("loaderParameters")).obj.contains("storage.retry.maxAttempts"))
      assert(e.detail.contains("outputRoot") && e.detail("reports").nonEmpty)
    }
    val vEntry = entries.find(_.target == LoadTarget.S3Vectors).get
    assert(vEntry.detail("embeddingModelId") == settings.vectors.embeddingModelId)
    val record = w.objects.keys.find(k =>
      k.startsWith(s"${settings.s3.reportsPrefix}s3vectors/") && k.contains("load-run-")
    )
    val rec = ujson.read(w.objects.text(record.get))
    assert(rec("provenance")("datasetId").str == "example-dataset")
    assert(rec("loader")("codeVersion").str == loaderCommit)
    assert(ujson.read(rec("detail")("embeddingRun").str)("codeVersion").str == loaderCommit)
  }

  test("a dirty loader code version is refused by LoadGuard: exit 1, nothing written") {
    val w = World()
    assert(w.go("neptune,s3vectors", codeVersion = "unknown") == 1)
    assert(w.lines(0).contains("status=REFUSED") && w.lines(0).contains("DirtyLoaderCodeVersion"))
    assert(w.lines(1).startsWith("loader stage=s3vectors status=NOT_RUN"))
    assert(w.lines(2).contains("exit=1"))
    assert(w.bulk.requests.isEmpty && w.vectors.vectors.isEmpty && w.kv.conditions.isEmpty)
  }

  test("dynamodb has no existing loader: refused, later stages not run") {
    val w = World()
    assert(w.go("neptune,dynamodb,s3vectors") == 1)
    assert(
      w.lines.map(_.split(" ").take(3).mkString(" ")) == List(
        "loader stage=neptune status=OK",
        "loader stage=dynamodb status=REFUSED",
        "loader stage=s3vectors status=NOT_RUN",
        "loader summary exit=1"
      )
    )
    assert(w.vectors.vectors.isEmpty)
  }

  test("a missing manifest is refused") {
    val w = World(manifests = false)
    assert(w.go("neptune") == 1)
    assert(w.lines.head.contains("status=REFUSED") && w.lines.head.contains("not found"))
  }

  test("neptune jobs still pending after the confirm polls: exit 1, bounded polling") {
    val w = World()
    w.bulk.status = _ => "LOAD_IN_PROGRESS"
    val extra = List("--neptune-confirm-polls", "3", "--neptune-poll-interval-ms", "25")
    assert(w.go("neptune", extra = extra) == 1)
    assert(w.lines.head.contains("status=PENDING"), w.lines.head)
    assert(w.sleeper.sleeps == List(25L, 25L))
    val w2 = World()
    w2.bulk.status = _ => "LOAD_FAILED"
    assert(w2.go("neptune") == 1 && w2.lines.head.contains("status=FAILED"))
  }

  test("bedrock embedder: s3vectors refused at preflight, no vector and no ledger write") {
    val w = World(embedderFor = _ => FailClosedEmbedder(settings.vectors.embeddingModelId, 8))
    assert(w.go("s3vectors") == 1)
    assert(w.lines.head.contains("status=REFUSED"))
    assert(w.lines.head.contains(FailClosedEmbedder.Message))
    assert(w.vectors.vectors.isEmpty && w.kv.conditions.isEmpty)
  }

  test("the embedding cap is reached during the load: CAP_REACHED, exit 1, no vector put") {
    val w = World(cap = 3L)
    assert(w.go("s3vectors") == 1)
    assert(w.lines.head.contains("status=CAP_REACHED"), w.lines.head)
    assert(w.vectors.vectors.isEmpty)
    assert(w.lines(1).contains("embedTokenCap=3"))
  }

  private def parquet(o: InMemoryObjectStore): TableRowSource =
    val retry = Retry(settings.retry, RecordingSleeper(), () => 0.0)
    ParquetRowSource(o, retry, Set(settings.s3.dataBucket))

  test("Parquet row source: neptune and s3vectors load the rows of Spark-layout Parquet files") {
    val w  = World(rowsFor = parquet)
    val nm = manifest(LoadTarget.Neptune, run, neptuneTables(neptuneRows()))
    nm.tables.foreach(t => ParquetTestFiles.putTable(w.objects, nm, t, neptuneRows()(t.table)))
    val vm = vectorManifest(run, summaryRows)
    ParquetTestFiles.putTable(w.objects, vm, vm.tables.head, summaryRows)
    assert(w.go("neptune,s3vectors") == 0, w.lines)
    assert(w.lines(0).startsWith("loader stage=neptune status=OK "), w.lines(0))
    assert(w.lines(1).startsWith("loader stage=s3vectors status=OK "), w.lines(1))
    assert(w.lines(1).contains("written=4"))
    assert(w.bulk.requests.size == 2 && w.vectors.vectors.size == 4)
  }

  test("Parquet row source without data files: every load is refused before its first write") {
    val w = World(rowsFor = parquet)
    assert(w.go("neptune") == 1)
    assert(w.lines.head.contains("status=REFUSED") && w.lines.head.contains("TableInvalid"))
    assert(w.bulk.requests.isEmpty && w.kv.conditions.isEmpty && w.vectors.vectors.isEmpty)
  }

  test("argument parsing: explicit source and stages, canonical order, bounds") {
    val seg = run.pathSegment
    assert(LoaderArgs.parse(List("--graph-run", seg)).isLeft, "stages are required")
    assert(LoaderArgs.parse(List("--stages", "neptune")).isLeft, "a source is required")
    assert(
      LoaderArgs
        .parse(List("--graph-run", seg, "--manifest-prefix", "graph/x/", "--stages", "neptune"))
        .isLeft
    )
    assert(LoaderArgs.parse(List("--graph-run", "run-zz", "--stages", "neptune")).isLeft)
    assert(LoaderArgs.parse(List("--graph-run", seg, "--stages", "neptune,neptune")).isLeft)
    assert(LoaderArgs.parse(List("--graph-run", seg, "--stages", "opensearch")).isLeft)
    assert(LoaderArgs.parse(List("--manifest-prefix", "../x/", "--stages", "neptune")).isLeft)
    assert(LoaderArgs.parse(List("--manifest-prefix", "graph/x", "--stages", "neptune")).isLeft)
    assert(
      LoaderArgs
        .parse(List("--graph-run", seg, "--stages", "neptune", "--neptune-confirm-polls", "0"))
        .isLeft
    )
    assert(LoaderArgs.parse(List("--graph-run", seg, "--stages", "neptune", "--x", "1")).isLeft)
    val a = LoaderArgs.parse(List("--graph-run", run.value, "--stages", "s3vectors,neptune"))
    assert(a.map(_.stages) == Right(List(LoaderStage.Neptune, LoaderStage.S3Vectors)))
    assert(a.map(_.source) == Right(ManifestSource.GraphRun(run)))
    val p = LoaderArgs.parse(
      List("--manifest-prefix", "graph/runs/x/load-manifests/", "--stages", "neptune")
    )
    assert(p.map(_.source) == Right(ManifestSource.KeyPrefix("graph/runs/x/load-manifests/")))
    assert(
      LoaderMain.manifestKey(settings, ManifestSource.KeyPrefix("a/b/"), LoadTarget.S3Vectors) ==
        "a/b/s3vectors.json"
    )
  }

  test("fromConfig: core loaders read the config; code version from the environment") {
    val in       = getClass.getResourceAsStream("/scholarchain-defaults.json")
    val defaults = try new String(in.readAllBytes(), UTF_8)
    finally in.close()
    val cfg  = ConfigLoader.resolve(defaults, None, Map.empty, configValues)
    val w    = World()
    var seen = Option.empty[(StorageSettings, Option[ModelClientSettings])]
    val factory: LoaderMain.PortsFactory = (s, mc) =>
      seen = Some((s, mc))
      w.ports
    val env = Map(
      LoaderMain.CodeVersionEnvVar -> loaderCommit,
      LoaderMain.PipelineRunEnvVar -> "run-20261126t000000z-0123456789ab"
    )
    val errs = List.newBuilder[String]
    val argv = List("--graph-run", run.pathSegment, "--stages", "neptune,s3vectors")
    assert(
      LoaderMain.fromConfig(argv, cfg, env.get, factory, w.out += _, errs += _) == 0,
      errs.result()
    )
    val (s, mc) = seen.get
    assert(s == settings)
    assert(
      mc.exists(m =>
        m.embeddingProvider == EmbeddingProvider.Voyage && m.embeddingApiKeyEnvVar == "VOYAGE_API_KEY"
      )
    )
    assert(mc.exists(_.caps.maxEmbedTokens == 20000000L))
    assert(w.lines.last.contains("pipelineRunId=run-20261126t000000z-0123456789ab"))

    // neptune only: model client settings are not read
    seen = None
    val w2 = World()
    LoaderMain.fromConfig(
      List("--graph-run", run.pathSegment, "--stages", "neptune"),
      cfg,
      env.get,
      (s, mc) => { seen = Some((s, mc)); w2.ports },
      w2.out += _,
      errs += _
    )
    assert(seen.exists(_._2.isEmpty))

    // usage errors: exit 2 and no ports built
    seen = None
    assert(
      LoaderMain.fromConfig(
        argv,
        cfg,
        Map.empty[String, String].get,
        factory,
        _ => (),
        errs += _
      ) == 2
    )
    assert(errs.result().exists(_.contains("SCHOLARCHAIN_CODE_VERSION is not set")))
    val broken =
      ConfigLoader.resolve(defaults, None, Map.empty, configValues - "storage.dataBucket")
    assert(LoaderMain.fromConfig(argv, broken, env.get, factory, _ => (), errs += _) == 2)
    assert(LoaderMain.fromConfig(List("--stages"), cfg, env.get, factory, _ => (), errs += _) == 2)
    assert(seen.isEmpty)
  }

  test("productionPorts: Parquet source over the S3 port, capped switched embedder (no call)") {
    val in       = getClass.getResourceAsStream("/scholarchain-defaults.json")
    val defaults = try new String(in.readAllBytes(), UTF_8)
    finally in.close()
    val mc = ConfigLoader
      .resolve(defaults, None, Map.empty, configValues)
      .flatMap(ConfigLoader.modelClients)
      .fold(es => fail(es.toString), identity)
    val objects = InMemoryObjectStore()
    val fakeAws = (_: StorageSettings) =>
      scholarchain.storage.aws.AwsStorage.Ports(
        objects,
        InMemoryKeyValueStore(settings.dynamo),
        InMemoryVectorStore(),
        FakeBulkLoader()
      )
    val p = LoaderMain.productionPorts(_ => None, _ => (), fakeAws)(settings, Some(mc))
    p.rows match
      case r: ParquetRowSource => assert(r.allowedBuckets == Set(settings.s3.dataBucket))
      case other               => fail(other.toString)
    val vm = vectorManifest(run, summaryRows)
    ParquetTestFiles.putTable(objects, vm, vm.tables.head, summaryRows)
    assert(p.rows.rows(vm, vm.tables.head).map(_.toSet) == Right(summaryRows.toSet))
    assert(objects.lists == 1)
    p.embedder.get match
      case c: CappedEmbedder =>
        assert(c.underlying.isInstanceOf[VoyageEmbedder])
        assert(c.budget.maxEmbedTokens == mc.caps.maxEmbedTokens)
        assert(c.preflight().isLeft, "no key in the environment: refused before any request")
      case other => fail(other.toString)
    assert(LoaderMain.productionPorts(_ => None, _ => (), fakeAws)(settings, None).embedder.isEmpty)
  }
