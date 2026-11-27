package scholarchain.storage

import scholarchain.core.*
import scholarchain.core.Ids.*

/** A load stage of [[LoaderMain]], run in this (declaration) order whatever order is asked. */
enum LoaderStage(val wire: String, val target: LoadTarget):
  case Neptune   extends LoaderStage("neptune", LoadTarget.Neptune)
  case DynamoDb  extends LoaderStage("dynamodb", LoadTarget.DynamoDb)
  case S3Vectors extends LoaderStage("s3vectors", LoadTarget.S3Vectors)

object LoaderStage:
  def parse(s: String): Either[String, LoaderStage] =
    values
      .find(_.wire == s.trim)
      .toRight(s"unknown stage '$s' (${values.map(_.wire).mkString(", ")})")

/** Where the load manifests are: the storage layout of one graph run
  * (`<graphPrefix>runs/<run-seg>/load-manifests/<target>.json`, [[S3Keys.graphLoadManifest]]) or an
  * explicit key prefix inside `storage.dataBucket` (`<prefix><target>.json`).
  */
enum ManifestSource:
  case GraphRun(runId: RunId)
  case KeyPrefix(prefix: String)

final case class LoaderArgs(
    source: ManifestSource,
    stages: List[LoaderStage],
    neptuneConfirmPolls: Int,
    neptunePollIntervalMs: Long
)

object LoaderArgs:
  val DefaultConfirmPolls: Int    = 60
  val DefaultPollIntervalMs: Long = 30000L
  val MaxConfirmPolls: Int        = 1000
  val MinPollIntervalMs: Long     = 1L
  val MaxPollIntervalMs: Long     = 600000L
  private val KeyPrefixPattern    = "[A-Za-z0-9][A-Za-z0-9._=/-]{0,1000}/"

  val Usage: String =
    "usage: LoaderMain (--graph-run run-<64 hex> | --manifest-prefix <key prefix>/) " +
      "--stages neptune,dynamodb,s3vectors [--neptune-confirm-polls n] " +
      "[--neptune-poll-interval-ms ms]"

  def parse(argv: List[String]): Either[String, LoaderArgs] =
    @annotation.tailrec
    def pairs(xs: List[String], acc: Map[String, String]): Either[String, Map[String, String]] =
      xs match
        case Nil                                                         => Right(acc)
        case k :: _ if acc.contains(k)                                   => Left(s"$k given twice")
        case k :: v :: rest if k.startsWith("--") && !v.startsWith("--") =>
          pairs(rest, acc.updated(k, v))
        case k :: _ => Left(s"bad or incomplete argument $k")
    val known = Set(
      "--graph-run",
      "--manifest-prefix",
      "--stages",
      "--neptune-confirm-polls",
      "--neptune-poll-interval-ms"
    )
    for
      m <- pairs(argv, Map.empty)
      _ <- m.keySet
        .diff(known)
        .headOption
        .map(k => Left(s"unknown argument $k"))
        .getOrElse(Right(()))
      source <- (m.get("--graph-run"), m.get("--manifest-prefix")) match
        case (Some(r), None) =>
          val id = if r.startsWith("run-") then RunId.parsePathSegment(r) else RunId.parse(r)
          id.left
            .map(_ => s"--graph-run must be run-<64 hex> or run:<64 hex>")
            .map(ManifestSource.GraphRun(_))
        case (None, Some(p)) =>
          if p.matches(KeyPrefixPattern) && !p.contains("..") && !p.contains("//") then
            Right(ManifestSource.KeyPrefix(p))
          else Left("--manifest-prefix must be a relative key prefix ending in / (no .., no //)")
        case _ => Left("give exactly one of --graph-run and --manifest-prefix")
      stages <- m.get("--stages") match
        case None    => Left("--stages is required")
        case Some(s) =>
          s.split(",", -1).toList.traverse(LoaderStage.parse).flatMap { xs =>
            if xs.isEmpty then Left("--stages is empty")
            else if xs.distinct.size != xs.size then Left("--stages repeats a stage")
            else Right(xs.sortBy(_.ordinal))
          }
      polls <- intArg(m, "--neptune-confirm-polls", DefaultConfirmPolls.toLong, 1L, MaxConfirmPolls)
      interval <- intArg(
        m,
        "--neptune-poll-interval-ms",
        DefaultPollIntervalMs,
        MinPollIntervalMs,
        MaxPollIntervalMs
      )
    yield LoaderArgs(source, stages, polls.toInt, interval)

  private def intArg(
      m: Map[String, String],
      k: String,
      default: Long,
      min: Long,
      max: Long
  ): Either[String, Long] =
    m.get(k) match
      case None    => Right(default)
      case Some(v) =>
        v.toLongOption.filter(x => x >= min && x <= max).toRight(s"$k must be in $min..$max")

/** Every port [[LoaderMain.run]] uses. `embedder` (already capped by `budget`) is needed only for
  * the s3vectors stage.
  */
final case class LoaderPorts(
    objects: ObjectStore,
    kv: KeyValueStore,
    bulk: GraphBulkLoader,
    vectors: VectorStore,
    rows: TableRowSource,
    embedder: Option[Embedder],
    budget: Option[EmbedBudget],
    retry: Retry,
    clock: Clock,
    sleeper: Sleeper
)

/** Entry point of the `loader` ECS task (`scholarchain.storage.LoaderMain`).
  *
  * Reads storage settings (`ConfigLoader.storage`) and, only when the s3vectors stage is asked, the
  * model client settings (`ConfigLoader.modelClients`) from the layered config (defaults file,
  * `SCHOLARCHAIN_CONFIG_FILE`, environment). The loader's own code version is
  * `SCHOLARCHAIN_CODE_VERSION` (a clean commit, checked by [[LoadGuard.admitLoader]]).
  *
  * Stages run in the order neptune, dynamodb, s3vectors, each through its EXISTING loader, which
  * applies [[LoadGuard]] and records [[LoaderProvenance]] (input dataset ID and version, input and
  * loader code versions, parameters, output root and report keys) in the run ledger and the run
  * record:
  *   - neptune: [[NeptuneLoader.load]] (CSV staging and bulk-load submission through the writer),
  *     then [[NeptuneLoader.confirm]] up to `--neptune-confirm-polls` times, `--neptune-poll-
  *     interval-ms` apart. A job still pending after the polls, or a FAILED table, fails the stage
  *     (a rerun of the same run confirms first and never resubmits a pending job).
  *   - dynamodb: there is no DynamoDB manifest loader in storage (recorded gap). Asking for the
  *     stage refuses it; nothing is invented here.
  *   - s3vectors: the embedder's preflight (key present, provider implemented, budget left) runs
  *     first, then [[VectorLoader.load]]. Vectors rejected because the embedding token cap was
  *     reached fail the stage (status CAP_REACHED).
  *
  * The first stage that does not end OK stops the run; later stages print NOT_RUN. One line per
  * stage and a final summary line go to stdout. Exit codes: 0 every stage OK, 1 a refusal or
  * failure, 2 a usage or configuration error.
  */
object LoaderMain:
  val CodeVersionEnvVar: String = "SCHOLARCHAIN_CODE_VERSION"
  val PipelineRunEnvVar: String = "SCHOLARCHAIN_RUN_ID"

  /** Bound on the free-text reason in a summary line. */
  val MaxReasonChars: Int = 400

  enum Status(val wire: String):
    case Ok         extends Status("OK")
    case Refused    extends Status("REFUSED")
    case Failed     extends Status("FAILED")
    case Pending    extends Status("PENDING")
    case CapReached extends Status("CAP_REACHED")
    case NotRun     extends Status("NOT_RUN")

  final case class StageReport(stage: LoaderStage, status: Status, line: String)

  private def clean(s: String): String =
    val one = Option(s).getOrElse("").replaceAll("[\\r\\n\\t]+", " ")
    if one.length > MaxReasonChars then one.take(MaxReasonChars) + "...(truncated)" else one

  def render(r: LoadRefusal): String = clean(r.toString)

  def manifestKey(settings: StorageSettings, source: ManifestSource, target: LoadTarget): String =
    source match
      case ManifestSource.GraphRun(run) => S3Keys(settings.s3).graphLoadManifest(run, target)
      case ManifestSource.KeyPrefix(p)  => p + target.wire + ".json"

  private def readManifest(
      settings: StorageSettings,
      args: LoaderArgs,
      ports: LoaderPorts,
      target: LoadTarget
  ): Either[String, (String, LoadManifest)] =
    val key = manifestKey(settings, args.source, target)
    for
      bytes <- ports.retry
        .run(ports.objects.get(settings.s3.dataBucket, key))
        .left
        .map(f => s"manifest $key unreadable: ${f.message}")
        .flatMap(_.toRight(s"manifest $key not found in the data bucket"))
      m <- LoadManifest
        .read(new String(bytes, java.nio.charset.StandardCharsets.UTF_8))
        .left
        .map(es => s"manifest $key invalid: ${es.map(_.message).mkString("; ")}")
      _ <- args.source match
        case ManifestSource.GraphRun(run) if m.runId.value != run.value =>
          Left(s"manifest $key is for run ${m.runId.value}, not ${run.value}")
        case _ => Right(())
    yield (key, m)

  private def line(stage: LoaderStage, status: Status, fields: (String, String)*): String =
    (List("loader", s"stage=${stage.wire}", s"status=${status.wire}") ++
      fields.map((k, v) => s"$k=${clean(v)}")).mkString(" ")

  private def outcomeFields(key: String, o: LoadOutcome): List[(String, String)] = List(
    "manifest" -> key,
    "runId"    -> o.runId,
    "loaded"   -> o.tablesLoaded.mkString(","),
    "skipped"  -> o.tablesSkipped.mkString(","),
    "written"  -> o.written.toString,
    "rejected" -> o.rejected.size.toString,
    "reports"  -> o.reportKeys.mkString(",")
  )

  private def neptune(
      settings: StorageSettings,
      args: LoaderArgs,
      ports: LoaderPorts,
      codeVersion: String,
      mode: LoadMode
  ): StageReport =
    val st = LoaderStage.Neptune
    readManifest(settings, args, ports, st.target) match
      case Left(e) => StageReport(st, Status.Refused, line(st, Status.Refused, "reason" -> e))
      case Right((key, m)) =>
        val loader = NeptuneLoader(
          settings,
          ports.objects,
          ports.bulk,
          ports.kv,
          ports.retry,
          ports.clock,
          mode,
          codeVersion
        )
        loader.load(m, ports.rows) match
          case Left(r) =>
            StageReport(
              st,
              Status.Refused,
              line(st, Status.Refused, "manifest" -> key, "reason" -> render(r))
            )
          case Right(o) =>
            val base = outcomeFields(key, o)
            @annotation.tailrec
            def poll(n: Int): StageReport =
              loader.confirm(m) match
                case Left(r) =>
                  StageReport(
                    st,
                    Status.Refused,
                    line(st, Status.Refused, (base :+ ("reason" -> render(r)))*)
                  )
                case Right(statuses) =>
                  val missing = m.tables.map(_.table).filterNot(statuses.contains)
                  val failed = statuses.collect { case (t, LedgerStatus.Failed) => t }.toList.sorted
                  val pending =
                    statuses.collect { case (t, LedgerStatus.Submitted) => t }.toList.sorted
                  val summary =
                    statuses.toList.sortBy(_._1).map((t, s) => s"$t:${s.wire}").mkString(",")
                  if missing.nonEmpty then
                    StageReport(
                      st,
                      Status.Failed,
                      line(
                        st,
                        Status.Failed,
                        (base :+ ("reason" -> s"no ledger entry for ${missing.mkString(",")}"))*
                      )
                    )
                  else if failed.nonEmpty then
                    StageReport(
                      st,
                      Status.Failed,
                      line(st, Status.Failed, (base :+ ("tables" -> summary))*)
                    )
                  else if pending.isEmpty then
                    StageReport(
                      st,
                      Status.Ok,
                      line(st, Status.Ok, (base :+ ("tables" -> summary))*)
                    )
                  else if n >= args.neptuneConfirmPolls then
                    StageReport(
                      st,
                      Status.Pending,
                      line(
                        st,
                        Status.Pending,
                        (base ++ List(
                          "tables" -> summary,
                          "reason" -> s"bulk-load jobs still pending after $n polls; rerun to confirm"
                        ))*
                      )
                    )
                  else
                    ports.sleeper.sleep(args.neptunePollIntervalMs)
                    poll(n + 1)
            poll(1)

  private def vectors(
      settings: StorageSettings,
      args: LoaderArgs,
      ports: LoaderPorts,
      codeVersion: String,
      mode: LoadMode
  ): StageReport =
    val st                                 = LoaderStage.S3Vectors
    def refused(fields: (String, String)*) =
      StageReport(st, Status.Refused, line(st, Status.Refused, fields*))
    ports.embedder match
      case None    => refused("reason" -> "no embedder configured")
      case Some(e) =>
        val pre = e match
          case p: EmbedderPreflight => p.preflight()
          case _                    => Right(())
        pre match
          case Left(f)   => refused("reason" -> s"embedder preflight: ${f.message}")
          case Right(()) =>
            readManifest(settings, args, ports, st.target) match
              case Left(err)       => refused("reason" -> err)
              case Right((key, m)) =>
                VectorLoader(
                  settings,
                  ports.objects,
                  ports.vectors,
                  e,
                  ports.kv,
                  ports.retry,
                  ports.clock,
                  mode,
                  codeVersion
                ).load(m, ports.rows) match
                  case Left(r)  => refused("manifest" -> key, "reason" -> render(r))
                  case Right(o) =>
                    val capped = o.rejected.count(r =>
                      r.reason == "embedding_failed" && r.detail.contains(CappedEmbedder.CapReached)
                    )
                    if capped > 0 then
                      StageReport(
                        st,
                        Status.CapReached,
                        line(
                          st,
                          Status.CapReached,
                          (outcomeFields(key, o) :+
                            ("reason" -> s"$capped vectors not embedded: ${CappedEmbedder.CapReached}"))*
                        )
                      )
                    else StageReport(st, Status.Ok, line(st, Status.Ok, outcomeFields(key, o)*))

  /** The testable core: runs `args.stages` with the given ports and prints one line per stage and a
    * summary. Returns the exit code (0 or 1).
    */
  def run(
      args: LoaderArgs,
      settings: StorageSettings,
      codeVersion: String,
      ports: LoaderPorts,
      out: String => Unit,
      mode: LoadMode = LoadMode.Production,
      pipelineRunId: Option[String] = None
  ): Int =
    val reports = args.stages.foldLeft(List.empty[StageReport]) { (done, stage) =>
      val r =
        if done.exists(_.status != Status.Ok) then
          StageReport(
            stage,
            Status.NotRun,
            line(stage, Status.NotRun, "reason" -> "an earlier stage did not end OK")
          )
        else
          stage match
            case LoaderStage.Neptune   => neptune(settings, args, ports, codeVersion, mode)
            case LoaderStage.S3Vectors => vectors(settings, args, ports, codeVersion, mode)
            case LoaderStage.DynamoDb  =>
              StageReport(
                stage,
                Status.Refused,
                line(
                  stage,
                  Status.Refused,
                  "reason" -> "no DynamoDB manifest loader exists in storage (recorded gap); nothing loaded"
                )
              )
      out(r.line)
      done :+ r
    }
    val code   = if reports.forall(_.status == Status.Ok) then 0 else 1
    val budget = ports.budget
      .map(b =>
        List(
          s"embedTokensUsed=${b.used}",
          s"embedTokensRemaining=${b.remaining}",
          s"embedTokenCap=${b.maxEmbedTokens}"
        )
      )
      .getOrElse(Nil)
    out(
      (List(
        "loader summary",
        s"exit=$code",
        s"loaderCodeVersion=${clean(codeVersion)}",
        s"pipelineRunId=${clean(pipelineRunId.getOrElse("none"))}",
        s"stages=${reports.map(r => s"${r.stage.wire}:${r.status.wire}").mkString(",")}"
      ) ++ budget).mkString(" ")
    )
    code

  /** Builds the production ports (AWS adapters, Parquet row source, capped embedder). */
  type PortsFactory = (StorageSettings, Option[ModelClientSettings]) => LoaderPorts

  /** Config and argument handling, separate from the process (testable with a fake factory). */
  def fromConfig(
      argv: List[String],
      cfg: Either[List[ValidationError], ResolvedConfig],
      env: String => Option[String],
      factory: PortsFactory,
      out: String => Unit,
      err: String => Unit
  ): Int =
    def usage(msg: String): Int =
      err(s"loader: ${clean(msg)}")
      err(LoaderArgs.Usage)
      2
    def cfgErr(es: List[ValidationError]) =
      clean(es.map(e => s"${e.path}: ${e.message}").mkString("; "))
    LoaderArgs.parse(argv) match
      case Left(e)     => usage(e)
      case Right(args) =>
        env(CodeVersionEnvVar).map(_.trim).filter(_.nonEmpty) match
          case None     => usage(s"$CodeVersionEnvVar is not set")
          case Some(cv) =>
            val settings = cfg.flatMap(ConfigLoader.storage)
            val models   =
              if args.stages.contains(LoaderStage.S3Vectors) then
                cfg.flatMap(ConfigLoader.modelClients).map(Some(_))
              else Right(None)
            (settings, models) match
              case (Left(es), _)         => usage(s"storage config: ${cfgErr(es)}")
              case (_, Left(es))         => usage(s"model client config: ${cfgErr(es)}")
              case (Right(s), Right(mc)) =>
                run(args, s, cv, factory(s, mc), out, LoadMode.Production, env(PipelineRunEnvVar))

  /** Production wiring: AWS adapters from [[StorageSettings]] (default credential chain), the
    * provider-switched embedder for `input_type=document` capped by a fresh per-process
    * [[EmbedBudget]] of `limits.maxEmbedTokens`, and a [[ParquetRowSource]] that reads the tables
    * through the same S3 object store, from `storage.dataBucket` only.
    */
  def productionPorts(
      env: String => Option[String],
      log: String => Unit,
      awsPorts: StorageSettings => scholarchain.storage.aws.AwsStorage.Ports = s =>
        scholarchain.storage.aws.AwsStorage.ports(s)
  ): PortsFactory =
    (s, mc) =>
      val aws    = awsPorts(s)
      val retry  = Retry(s.retry, Sleeper.thread, Jitter.random())
      val budget = mc.map(m => EmbedBudget(m.caps.maxEmbedTokens))
      val emb    = for m <- mc; b <- budget
      yield CappedEmbedder(
        Embedders.fromSettings(m, EmbedInputType.Document, env, s.retry.baseBackoffMs, log = log),
        b
      )
      LoaderPorts(
        aws.objects,
        aws.kv,
        aws.bulkLoader,
        aws.vectors,
        ParquetRowSource(aws.objects, retry, Set(s.s3.dataBucket)),
        emb,
        budget,
        retry,
        Clock.system,
        Sleeper.thread
      )

  def main(argv: Array[String]): Unit =
    val env  = (k: String) => Option(System.getenv(k))
    val code = fromConfig(
      argv.toList,
      ConfigLoader.fromSystem(),
      env,
      productionPorts(env, l => System.err.println(l)),
      l => println(l),
      l => System.err.println(l)
    )
    sys.exit(code)
