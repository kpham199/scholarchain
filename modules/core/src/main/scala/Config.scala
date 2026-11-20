package scholarchain.core

import scala.collection.mutable.ListBuffer

/** Layer a configuration value came from, lowest precedence first. */
enum ConfigLayer:
  case Defaults, EnvironmentFile, EnvVars, Overrides

/** One known setting: dotted key, environment variable name, and a description. */
final case class ConfigKey(name: String, envVar: String, doc: String)

/** The complete, closed list of settings. Unknown keys in any layer are rejected (fail closed).
  *
  * Environment variables (all prefixed `SCHOLARCHAIN_`; a blank value counts as unset):
  *   - `SCHOLARCHAIN_CONFIG_FILE`: path of the environment-specific JSON file (read by
  *     [[ConfigLoader.fromSystem]] only; not a setting)
  *   - `SCHOLARCHAIN_AWS_REGION`, `SCHOLARCHAIN_AWS_ACCOUNT_ID` (optional, 12 digits)
  *   - `SCHOLARCHAIN_DATA_BUCKET`, `SCHOLARCHAIN_VECTOR_BUCKET`, `SCHOLARCHAIN_VECTOR_INDEX`,
  *     `SCHOLARCHAIN_NEPTUNE_ENDPOINT`, `SCHOLARCHAIN_DYNAMO_TABLE_PREFIX`
  *   - `SCHOLARCHAIN_EMBEDDING_MODEL_ID`, `SCHOLARCHAIN_EMBEDDING_DIMENSIONS`,
  *     `SCHOLARCHAIN_GENERATION_MODEL_ID`
  *   - `SCHOLARCHAIN_LLM_SECRET_NAME`: NAME of the AWS Secrets Manager secret, never its value
  *   - `SCHOLARCHAIN_GRAPH_WINDOW_START`, `SCHOLARCHAIN_GRAPH_WINDOW_END`,
  *     `SCHOLARCHAIN_GRAPH_POLICY_VERSION`
  *   - `SCHOLARCHAIN_MATCH_AUTO_ACCEPT`, `SCHOLARCHAIN_MATCH_REVIEW`,
  *     `SCHOLARCHAIN_MATCH_POLICY_VERSION`
  *   - Entity resolution (see [[ErSettings]], loaded by [[ConfigLoader.entityResolution]]):
  *     `SCHOLARCHAIN_MATCH_WEIGHT_NAME_SIMILARITY`, `SCHOLARCHAIN_MATCH_WEIGHT_FULL_NAME_EQUAL`,
  *     `SCHOLARCHAIN_MATCH_WEIGHT_SHARED_COAUTHORS`, `SCHOLARCHAIN_MATCH_WEIGHT_COAUTHOR_JACCARD`,
  *     `SCHOLARCHAIN_MATCH_WEIGHT_TITLE_JACCARD`, `SCHOLARCHAIN_MATCH_WEIGHT_YEAR_PROXIMITY`,
  *     `SCHOLARCHAIN_MATCH_WEIGHT_SAME_VENUE`, `SCHOLARCHAIN_MATCH_WEIGHT_AFFILIATION_JACCARD`,
  *     `SCHOLARCHAIN_MATCH_SHARED_COAUTHOR_SATURATION`, `SCHOLARCHAIN_MATCH_YEAR_DECAY_YEARS`,
  *     `SCHOLARCHAIN_MATCH_WORK_AUTO_ACCEPT`, `SCHOLARCHAIN_MATCH_WORK_REVIEW`,
  *     `SCHOLARCHAIN_MATCH_WORK_WEIGHT_TITLE`, `SCHOLARCHAIN_MATCH_WORK_WEIGHT_YEAR`,
  *     `SCHOLARCHAIN_MATCH_WORK_WEIGHT_FIRST_AUTHOR`,
  *     `SCHOLARCHAIN_MATCH_WORK_WEIGHT_AUTHOR_OVERLAP`,
  *     `SCHOLARCHAIN_MATCH_WORK_MAX_DOI_YEAR_DELTA`, `SCHOLARCHAIN_MATCH_ADJUDICATION_ENABLED`,
  *     `SCHOLARCHAIN_MATCH_ADJUDICATION_BAND_LOW`, `SCHOLARCHAIN_MATCH_ADJUDICATION_BAND_HIGH`,
  *     `SCHOLARCHAIN_MATCH_ADJUDICATION_MAX_PER_RUN`,
  *     `SCHOLARCHAIN_MATCH_ADJUDICATION_PROMPT_VERSION`,
  *     `SCHOLARCHAIN_MATCH_ADJUDICATION_MODEL_VERSION`
  *   - `SCHOLARCHAIN_BRIDGE_MAX_HOPS`, `SCHOLARCHAIN_BRIDGE_MIN_SCORE`,
  *     `SCHOLARCHAIN_BRIDGE_POLICY_VERSION`
  *   - Hadoop pipeline (see [[HadoopSettings]]): `SCHOLARCHAIN_HADOOP_BLOCK_MAX_SIZE`,
  *     `SCHOLARCHAIN_HADOOP_BLOCK_MAX_KEYS`, `SCHOLARCHAIN_HADOOP_TEAM_MAX_SIZE`,
  *     `SCHOLARCHAIN_HADOOP_MAX_RECORD_BYTES`, `SCHOLARCHAIN_HADOOP_REJECT_EXCERPT`,
  *     `SCHOLARCHAIN_HADOOP_PARTITIONS`, `SCHOLARCHAIN_HADOOP_POLICY_VERSION`
  */
object ConfigKeys:
  val ConfigFileEnvVar = "SCHOLARCHAIN_CONFIG_FILE"

  /** Version of the config file format and of this key set. */
  val ContractVersion = 1

  private def k(n: String, e: String, d: String) = ConfigKey(n, "SCHOLARCHAIN_" + e, d)

  val all: List[ConfigKey] = List(
    k("aws.region", "AWS_REGION", "AWS region"),
    k("aws.accountId", "AWS_ACCOUNT_ID", "AWS account ID (optional)"),
    k("storage.dataBucket", "DATA_BUCKET", "S3 data bucket name"),
    k("storage.vectorBucket", "VECTOR_BUCKET", "S3 Vectors bucket name"),
    k("storage.vectorIndex", "VECTOR_INDEX", "S3 Vectors index name"),
    k("storage.neptuneEndpoint", "NEPTUNE_ENDPOINT", "Neptune endpoint host"),
    k("storage.dynamoTablePrefix", "DYNAMO_TABLE_PREFIX", "DynamoDB table name prefix"),
    k("models.embeddingModelId", "EMBEDDING_MODEL_ID", "embedding model ID"),
    k("models.embeddingDimensions", "EMBEDDING_DIMENSIONS", "embedding vector size"),
    k("models.generationModelId", "GENERATION_MODEL_ID", "answer generation model ID"),
    k("secrets.llmSecretName", "LLM_SECRET_NAME", "Secrets Manager secret NAME (optional)"),
    k("graph.windowStartYear", "GRAPH_WINDOW_START", "graph window start year"),
    k("graph.windowEndYear", "GRAPH_WINDOW_END", "graph window end year"),
    k("graph.policyVersion", "GRAPH_POLICY_VERSION", "graph policy version label"),
    k("match.autoAcceptThreshold", "MATCH_AUTO_ACCEPT", "auto-accept confidence threshold"),
    k("match.reviewThreshold", "MATCH_REVIEW", "send-to-review confidence threshold"),
    k("match.policyVersion", "MATCH_POLICY_VERSION", "matching policy version label"),
    // Entity resolution keys (Phase 5). Values below are PROVISIONAL proposals: first-principles
    // judgments, no gold labels exist yet. The human approves them at the phase gate. They are
    // deliberately NOT code defaults: every numeric and boolean value must come from a config
    // layer. Only the label match.adjudication.promptVersion (adj-prompt-v1) is shipped in
    // scholarchain-defaults.json. Existing keys keep their proposals: autoAcceptThreshold 0.85,
    // reviewThreshold 0.55.
    //  - weight.nameSimilarity 0.30: necessary but weak evidence for common names.
    //  - weight.fullNameEqual 0.10.
    //  - weight.sharedCoauthors 0.20: the strongest non-ID evidence.
    //  - weight.coauthorJaccard 0.10; weight.titleTokenJaccard 0.05; weight.yearProximity 0.05.
    //  - weight.sameVenue 0.10: applicable only when both venue ids share a namespace.
    //  - weight.affiliationJaccard 0.10: used only when both sides have affiliations; renormalised
    //    away otherwise.
    //  - sharedCoauthorSaturation 3 (integer >= 1): shared coauthors beyond this add no score.
    //  - yearDecayYears 10 (integer >= 1): year proximity decays to zero over this many years.
    k("match.weight.nameSimilarity", "MATCH_WEIGHT_NAME_SIMILARITY", "name similarity weight"),
    k("match.weight.fullNameEqual", "MATCH_WEIGHT_FULL_NAME_EQUAL", "full name equality weight"),
    k("match.weight.sharedCoauthors", "MATCH_WEIGHT_SHARED_COAUTHORS", "shared coauthors weight"),
    k("match.weight.coauthorJaccard", "MATCH_WEIGHT_COAUTHOR_JACCARD", "coauthor Jaccard weight"),
    k("match.weight.titleTokenJaccard", "MATCH_WEIGHT_TITLE_JACCARD", "title token Jaccard weight"),
    k("match.weight.yearProximity", "MATCH_WEIGHT_YEAR_PROXIMITY", "year proximity weight"),
    k("match.weight.sameVenue", "MATCH_WEIGHT_SAME_VENUE", "same venue weight"),
    k(
      "match.weight.affiliationJaccard",
      "MATCH_WEIGHT_AFFILIATION_JACCARD",
      "affiliation Jaccard weight"
    ),
    k(
      "match.sharedCoauthorSaturation",
      "MATCH_SHARED_COAUTHOR_SATURATION",
      "shared coauthor count at which the score saturates"
    ),
    k("match.yearDecayYears", "MATCH_YEAR_DECAY_YEARS", "years over which year proximity decays"),
    //  - work.autoAcceptThreshold 0.90, work.reviewThreshold 0.60.
    //  - work.weight.title 0.45, year 0.15, firstAuthor 0.20, authorOverlap 0.20.
    //  - work.maxDoiGroupYearDelta 1 (integer >= 0): max year difference inside one DOI group
    //    before it is reported as a conflict.
    k("match.work.autoAcceptThreshold", "MATCH_WORK_AUTO_ACCEPT", "work auto-accept threshold"),
    k("match.work.reviewThreshold", "MATCH_WORK_REVIEW", "work send-to-review threshold"),
    k("match.work.weight.title", "MATCH_WORK_WEIGHT_TITLE", "work title weight"),
    k("match.work.weight.year", "MATCH_WORK_WEIGHT_YEAR", "work year weight"),
    k(
      "match.work.weight.firstAuthor",
      "MATCH_WORK_WEIGHT_FIRST_AUTHOR",
      "work first author weight"
    ),
    k(
      "match.work.weight.authorOverlap",
      "MATCH_WORK_WEIGHT_AUTHOR_OVERLAP",
      "work author overlap weight"
    ),
    k(
      "match.work.maxDoiGroupYearDelta",
      "MATCH_WORK_MAX_DOI_YEAR_DELTA",
      "max year delta inside one DOI group"
    ),
    //  - adjudication.enabled false (boolean): adjudication is off unless switched on.
    //  - adjudication.bandLow 0.60, bandHigh 0.85: only scores in [bandLow, bandHigh] are
    //    adjudicable; reviewThreshold <= bandLow <= bandHigh <= autoAcceptThreshold.
    //  - adjudication.maxPerRun 100 (integer >= 0): cost bound per run.
    //  - adjudication.promptVersion adj-prompt-v1 (label, shipped default).
    //  - adjudication.modelVersion (required label, no shipped default): the approved value is
    //    "none, fake adjudicator only". It contains a comma and spaces on purpose; the loader
    //    accepts any non-blank text of at most 128 chars for this key (not a token).
    k("match.adjudication.enabled", "MATCH_ADJUDICATION_ENABLED", "adjudication switch (boolean)"),
    k("match.adjudication.bandLow", "MATCH_ADJUDICATION_BAND_LOW", "adjudication band low score"),
    k(
      "match.adjudication.bandHigh",
      "MATCH_ADJUDICATION_BAND_HIGH",
      "adjudication band high score"
    ),
    k(
      "match.adjudication.maxPerRun",
      "MATCH_ADJUDICATION_MAX_PER_RUN",
      "max adjudications per run"
    ),
    k(
      "match.adjudication.promptVersion",
      "MATCH_ADJUDICATION_PROMPT_VERSION",
      "adjudication prompt version label"
    ),
    k(
      "match.adjudication.modelVersion",
      "MATCH_ADJUDICATION_MODEL_VERSION",
      "adjudication model version label (required)"
    ),
    k("bridge.maxHops", "BRIDGE_MAX_HOPS", "bridge algorithm max hops"),
    k("bridge.minScore", "BRIDGE_MIN_SCORE", "bridge algorithm minimum score"),
    k("bridge.policyVersion", "BRIDGE_POLICY_VERSION", "bridge policy version label"),
    // Hadoop keys. Values below are PROVISIONAL proposals (the human approves them at the phase
    // gate). They are deliberately NOT code defaults: required values must come from a config
    // layer. Only hadoop.policyVersion (a label) is shipped in scholarchain-defaults.json.
    //  - maxBlockSize 200: a reducer buffers <= 200 mentions per block and emits at most
    //    200*199/2 = 19,900 pairs; larger blocks are skipped, counted and reported.
    //  - maxKeysPerMention 32: bounds map-side fan-out per mention.
    //  - team.maxSize 100: 100 authors = 4,950 pairs (500 would be 124,750); above it the team and
    //    author-paper records are emitted but no pairs.
    //  - maxRecordBytes 1048576 (1 MiB): hard bound for the record reader.
    //  - maxExcerptChars 512: reject excerpt bound (<= RejectRecord.MaxExcerptCharsCeiling).
    //  - partitions 4: reduce task count for local runs.
    k("hadoop.blocking.maxBlockSize", "HADOOP_BLOCK_MAX_SIZE", "max mentions buffered per block"),
    k(
      "hadoop.blocking.maxKeysPerMention",
      "HADOOP_BLOCK_MAX_KEYS",
      "max blocking keys per mention"
    ),
    k("hadoop.team.maxSize", "HADOOP_TEAM_MAX_SIZE", "max team size for which pairs are emitted"),
    k("hadoop.input.maxRecordBytes", "HADOOP_MAX_RECORD_BYTES", "max bytes of one input record"),
    k("hadoop.reject.maxExcerptChars", "HADOOP_REJECT_EXCERPT", "max chars of a reject excerpt"),
    k("hadoop.partitions", "HADOOP_PARTITIONS", "number of reduce partitions"),
    k("hadoop.policyVersion", "HADOOP_POLICY_VERSION", "hadoop pipeline policy version label")
  )
  val byName: Map[String, ConfigKey] = all.map(c => c.name -> c).toMap

/** Merged configuration plus the layer each value came from. */
final case class ResolvedConfig(values: Map[String, String], origins: Map[String, ConfigLayer])

/** Policy parameters: windows, thresholds, bridge algorithm. No deployment values. */
final case class PolicySettings(
    graphWindow: TimeWindow,
    graphPolicyVersion: String,
    matchAutoAcceptThreshold: Double,
    matchReviewThreshold: Double,
    matchPolicyVersion: String,
    bridgeMaxHops: Int,
    bridgeMinScore: Double,
    bridgePolicyVersion: String
)

/** Deployment values. Secrets are referenced by name only. */
final case class DeploymentSettings(
    awsRegion: String,
    awsAccountId: Option[String],
    dataBucket: String,
    vectorBucket: String,
    vectorIndex: String,
    neptuneEndpoint: String,
    dynamoTablePrefix: String,
    embeddingModelId: String,
    embeddingDimensions: Int,
    generationModelId: String,
    llmSecretName: Option[String]
)

/** Hadoop pipeline limits. All counts are positive. Proposed values and reasons are documented next
  * to the keys in [[ConfigKeys.all]]. Loaded with [[ConfigLoader.hadoop]]; not part of
  * [[Settings]].
  */
final case class HadoopSettings(
    blockMaxSize: Int,
    blockMaxKeysPerMention: Int,
    teamMaxSize: Int,
    maxRecordBytes: Int,
    rejectMaxExcerptChars: Int,
    partitions: Int,
    policyVersion: String
)

/** Weights of the researcher (mention pair) score. Each is finite and >= 0; the sum is > 0. */
final case class MentionWeights(
    nameSimilarity: Double,
    fullNameEqual: Double,
    sharedCoauthors: Double,
    coauthorJaccard: Double,
    titleTokenJaccard: Double,
    yearProximity: Double,
    sameVenue: Double,
    affiliationJaccard: Double
):
  def all: List[Double] = List(
    nameSimilarity,
    fullNameEqual,
    sharedCoauthors,
    coauthorJaccard,
    titleTokenJaccard,
    yearProximity,
    sameVenue,
    affiliationJaccard
  )

/** Work matching parameters. Weights are finite and >= 0 with a sum > 0. */
final case class WorkMatchSettings(
    autoAcceptThreshold: Double,
    reviewThreshold: Double,
    weightTitle: Double,
    weightYear: Double,
    weightFirstAuthor: Double,
    weightAuthorOverlap: Double,
    maxDoiGroupYearDelta: Int
)

/** Adjudication parameters. `modelVersion` is a free label (may contain spaces and commas). */
final case class AdjudicationSettings(
    enabled: Boolean,
    bandLow: Double,
    bandHigh: Double,
    maxPerRun: Int,
    promptVersion: String,
    modelVersion: String
)

/** Entity resolution settings: only the `match.*` keys. Loaded with
  * [[ConfigLoader.entityResolution]]; not part of [[Settings]] or [[PolicySettings]]. Proposed
  * values and reasons are documented next to the keys in [[ConfigKeys.all]].
  */
final case class ErSettings(
    autoAcceptThreshold: Double,
    reviewThreshold: Double,
    policyVersion: String,
    mention: MentionWeights,
    sharedCoauthorSaturation: Int,
    yearDecayYears: Int,
    work: WorkMatchSettings,
    adjudication: AdjudicationSettings
)

final case class Settings(policy: PolicySettings, deployment: DeploymentSettings)

/** Layered configuration loader.
  *
  * Precedence, lowest to highest: (1) defaults file (classpath resource
  * `scholarchain-defaults.json`, policy version labels only), (2) environment-specific file (path
  * from `SCHOLARCHAIN_CONFIG_FILE`), (3) environment variables, (4) explicit overrides. A higher
  * layer replaces a lower one key by key.
  *
  * File format (JSON, versioned):
  * `{"configVersion": 1, "values": {"<key>": <string|number|bool>}}`. An unsupported
  * `configVersion`, an unknown key, a non-scalar value, or a value that looks like a credential
  * (AWS access key ID, PEM private key) is rejected. Required settings have no code defaults; a
  * missing required value is an error naming the key and its environment variable.
  */
object ConfigLoader:
  private def err(path: String, code: ValidationCode, msg: String) =
    ValidationError(path, code, msg)

  private val Credential = """(AKIA|ASIA)[0-9A-Z]{16}|-----BEGIN [A-Z ]*PRIVATE KEY-----""".r

  private def checkValue(path: String, v: String): List[ValidationError] =
    if Credential.findFirstIn(v).isDefined then
      List(
        err(
          path,
          ValidationCode.InvalidValue,
          "value looks like a credential; reference secrets by name"
        )
      )
    else Nil

  /** Parse one config file into key to value. */
  def parseFile(json: String): Either[List[ValidationError], Map[String, String]] =
    try
      val root    = ujson.read(json).obj
      val version = root.get("configVersion").map(_.num.toInt)
      if !version.contains(ConfigKeys.ContractVersion) then
        Left(
          List(
            err(
              "configVersion",
              ValidationCode.UnsupportedConfigVersion,
              s"expected ${ConfigKeys.ContractVersion}, got ${version.getOrElse("none")}"
            )
          )
        )
      else
        val errs                                     = ListBuffer.empty[ValidationError]
        val out                                      = Map.newBuilder[String, String]
        val entries: Iterable[(String, ujson.Value)] =
          root.get("values").map(_.obj.toSeq).getOrElse(Seq.empty)
        entries.foreach { (key, v) =>
          if !ConfigKeys.byName.contains(key) then
            errs += err(key, ValidationCode.UnknownConfigKey, "unknown config key")
          else
            val s = v match
              case ujson.Str(x)  => Some(x)
              case ujson.Bool(b) => Some(b.toString)
              case ujson.Num(d)  =>
                Some(if d == d.toLong.toDouble then d.toLong.toString else d.toString)
              case _ => None
            s match
              case None =>
                errs += err(
                  key,
                  ValidationCode.InvalidValue,
                  "value must be string, number or boolean"
                )
              case Some(x) =>
                errs ++= checkValue(key, x)
                out += key -> x
        }
        if errs.isEmpty then Right(out.result()) else Left(errs.toList)
    catch
      case scala.util.control.NonFatal(t) =>
        Left(List(err("$", ValidationCode.MalformedWire, s"bad config file: ${t.getMessage}")))

  /** Pure merge of the four layers. */
  def resolve(
      defaultsJson: String,
      environmentFileJson: Option[String],
      env: Map[String, String],
      overrides: Map[String, String]
  ): Either[List[ValidationError], ResolvedConfig] =
    val errs                                                    = ListBuffer.empty[ValidationError]
    var values                                                  = Map.empty[String, String]
    var origins                                                 = Map.empty[String, ConfigLayer]
    def apply(layer: ConfigLayer, m: Map[String, String]): Unit =
      m.foreach { (k, v) =>
        values += k  -> v
        origins += k -> layer
      }
    parseFile(defaultsJson).fold(errs ++= _, apply(ConfigLayer.Defaults, _))
    environmentFileJson.foreach(j =>
      parseFile(j).fold(errs ++= _, apply(ConfigLayer.EnvironmentFile, _))
    )
    val fromEnv = ConfigKeys.all.flatMap { c =>
      env.get(c.envVar).filter(_.trim.nonEmpty).map { v =>
        errs ++= checkValue(c.envVar, v)
        c.name -> v.trim
      }
    }.toMap
    apply(ConfigLayer.EnvVars, fromEnv)
    overrides.foreach { (k, v) =>
      if !ConfigKeys.byName.contains(k) then
        errs += err(k, ValidationCode.UnknownConfigKey, "unknown override key")
      else
        errs ++= checkValue(k, v)
        apply(ConfigLayer.Overrides, Map(k -> v.trim))
    }
    if errs.isEmpty then Right(ResolvedConfig(values, origins)) else Left(errs.toList)

  /** Load from the classpath defaults, `SCHOLARCHAIN_CONFIG_FILE` and the process environment. */
  def fromSystem(
      overrides: Map[String, String] = Map.empty
  ): Either[List[ValidationError], ResolvedConfig] =
    import scala.jdk.CollectionConverters.*
    val in = ConfigLoader.getClass.getResourceAsStream("/scholarchain-defaults.json")
    if in == null then
      Left(
        List(
          err(
            "defaults",
            ValidationCode.MissingRequired,
            "scholarchain-defaults.json not on classpath"
          )
        )
      )
    else
      val defaults = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8)
      in.close()
      val env = System.getenv().asScala.toMap
      try
        val file = env
          .get(ConfigKeys.ConfigFileEnvVar)
          .filter(_.trim.nonEmpty)
          .map(p =>
            new String(
              java.nio.file.Files.readAllBytes(java.nio.file.Paths.get(p)),
              java.nio.charset.StandardCharsets.UTF_8
            )
          )
        resolve(defaults, file, env, overrides)
      catch
        case scala.util.control.NonFatal(t) =>
          Left(
            List(
              err(
                ConfigKeys.ConfigFileEnvVar,
                ValidationCode.MalformedWire,
                s"cannot read config file: ${t.getMessage}"
              )
            )
          )

  private final class Extract(cfg: ResolvedConfig):
    val errors                           = ListBuffer.empty[ValidationError]
    def opt(key: String): Option[String] = cfg.values.get(key)
    def str(key: String): String         = cfg.values.get(key) match
      case Some(v) if v.trim.nonEmpty => v
      case _                          =>
        errors += err(
          key,
          ValidationCode.MissingRequired,
          s"required; set ${ConfigKeys.byName(key).envVar} or the file key"
        )
        ""
    private def present(key: String): Boolean = cfg.values.get(key).exists(_.trim.nonEmpty)
    def int(key: String): Int                 = str(key).toIntOption.getOrElse {
      if present(key) then errors += err(key, ValidationCode.InvalidValue, "not an integer")
      0
    }
    def dbl(key: String): Double = str(key).toDoubleOption.getOrElse {
      if present(key) then errors += err(key, ValidationCode.InvalidValue, "not a number")
      Double.NaN
    }
    def bool(key: String): Boolean = str(key).trim.toLowerCase(java.util.Locale.ROOT) match
      case "true"  => true
      case "false" => false
      case _       =>
        if present(key) then errors += err(key, ValidationCode.InvalidValue, "not true or false")
        false

  def policy(cfg: ResolvedConfig): Either[List[ValidationError], PolicySettings] =
    val x = Extract(cfg)
    val p = PolicySettings(
      TimeWindow(x.int("graph.windowStartYear"), x.int("graph.windowEndYear")),
      x.str("graph.policyVersion"),
      x.dbl("match.autoAcceptThreshold"),
      x.dbl("match.reviewThreshold"),
      x.str("match.policyVersion"),
      x.int("bridge.maxHops"),
      x.dbl("bridge.minScore"),
      x.str("bridge.policyVersion")
    )
    if x.errors.isEmpty then
      val errs = Validation.timeWindow("graph.window", p.graphWindow) ++
        Validation.confidence("match.autoAcceptThreshold", p.matchAutoAcceptThreshold) ++
        Validation.confidence("match.reviewThreshold", p.matchReviewThreshold) ++
        (if p.matchReviewThreshold > p.matchAutoAcceptThreshold then
           List(
             err(
               "match.reviewThreshold",
               ValidationCode.InvalidValue,
               "must be <= autoAcceptThreshold"
             )
           )
         else Nil) ++
        (if p.bridgeMaxHops < 1 then
           List(err("bridge.maxHops", ValidationCode.InvalidValue, "must be >= 1"))
         else Nil) ++
        Validation.finite("bridge.minScore", p.bridgeMinScore)
      if errs.isEmpty then Right(p) else Left(errs)
    else Left(x.errors.toList)

  def deployment(cfg: ResolvedConfig): Either[List[ValidationError], DeploymentSettings] =
    val x = Extract(cfg)
    val d = DeploymentSettings(
      x.str("aws.region"),
      x.opt("aws.accountId"),
      x.str("storage.dataBucket"),
      x.str("storage.vectorBucket"),
      x.str("storage.vectorIndex"),
      x.str("storage.neptuneEndpoint"),
      x.str("storage.dynamoTablePrefix"),
      x.str("models.embeddingModelId"),
      x.int("models.embeddingDimensions"),
      x.str("models.generationModelId"),
      x.opt("secrets.llmSecretName")
    )
    if x.errors.isEmpty then
      val errs =
        (if d.awsRegion.matches("[a-z]{2}(-[a-z]+)+-[0-9]") then Nil
         else List(err("aws.region", ValidationCode.InvalidValue, "not an AWS region name"))) ++
          d.awsAccountId
            .filterNot(_.matches("[0-9]{12}"))
            .map(_ => err("aws.accountId", ValidationCode.InvalidValue, "must be 12 digits"))
            .toList ++
          (if d.embeddingDimensions > 0 then Nil
           else
             List(err("models.embeddingDimensions", ValidationCode.InvalidValue, "must be > 0"))) ++
          d.llmSecretName
            .filter(_.exists(Character.isWhitespace))
            .map(_ =>
              err(
                "secrets.llmSecretName",
                ValidationCode.InvalidValue,
                "secret name must not contain whitespace"
              )
            )
            .toList
      if errs.isEmpty then Right(d) else Left(errs)
    else Left(x.errors.toList)

  def hadoop(cfg: ResolvedConfig): Either[List[ValidationError], HadoopSettings] =
    val x = Extract(cfg)
    val h = HadoopSettings(
      x.int("hadoop.blocking.maxBlockSize"),
      x.int("hadoop.blocking.maxKeysPerMention"),
      x.int("hadoop.team.maxSize"),
      x.int("hadoop.input.maxRecordBytes"),
      x.int("hadoop.reject.maxExcerptChars"),
      x.int("hadoop.partitions"),
      x.str("hadoop.policyVersion")
    )
    if x.errors.isEmpty then
      def positive(key: String, v: Int) =
        if v >= 1 then Nil else List(err(key, ValidationCode.InvalidValue, "must be >= 1"))
      val errs = positive("hadoop.blocking.maxBlockSize", h.blockMaxSize) ++
        positive("hadoop.blocking.maxKeysPerMention", h.blockMaxKeysPerMention) ++
        positive("hadoop.team.maxSize", h.teamMaxSize) ++
        positive("hadoop.input.maxRecordBytes", h.maxRecordBytes) ++
        positive("hadoop.reject.maxExcerptChars", h.rejectMaxExcerptChars) ++
        positive("hadoop.partitions", h.partitions) ++
        (if h.rejectMaxExcerptChars > RejectRecord.MaxExcerptCharsCeiling then
           List(
             err(
               "hadoop.reject.maxExcerptChars",
               ValidationCode.InvalidValue,
               s"must be <= ${RejectRecord.MaxExcerptCharsCeiling}"
             )
           )
         else Nil)
      if errs.isEmpty then Right(h) else Left(errs)
    else Left(x.errors.toList)

  /** Reads ONLY the `match.*` keys (no graph, bridge, deployment or hadoop keys). Every numeric and
    * boolean value is required; there are no code defaults.
    */
  def entityResolution(cfg: ResolvedConfig): Either[List[ValidationError], ErSettings] =
    val x = Extract(cfg)
    val s = ErSettings(
      x.dbl("match.autoAcceptThreshold"),
      x.dbl("match.reviewThreshold"),
      x.str("match.policyVersion"),
      MentionWeights(
        x.dbl("match.weight.nameSimilarity"),
        x.dbl("match.weight.fullNameEqual"),
        x.dbl("match.weight.sharedCoauthors"),
        x.dbl("match.weight.coauthorJaccard"),
        x.dbl("match.weight.titleTokenJaccard"),
        x.dbl("match.weight.yearProximity"),
        x.dbl("match.weight.sameVenue"),
        x.dbl("match.weight.affiliationJaccard")
      ),
      x.int("match.sharedCoauthorSaturation"),
      x.int("match.yearDecayYears"),
      WorkMatchSettings(
        x.dbl("match.work.autoAcceptThreshold"),
        x.dbl("match.work.reviewThreshold"),
        x.dbl("match.work.weight.title"),
        x.dbl("match.work.weight.year"),
        x.dbl("match.work.weight.firstAuthor"),
        x.dbl("match.work.weight.authorOverlap"),
        x.int("match.work.maxDoiGroupYearDelta")
      ),
      AdjudicationSettings(
        x.bool("match.adjudication.enabled"),
        x.dbl("match.adjudication.bandLow"),
        x.dbl("match.adjudication.bandHigh"),
        x.int("match.adjudication.maxPerRun"),
        x.str("match.adjudication.promptVersion"),
        x.str("match.adjudication.modelVersion")
      )
    )
    if x.errors.nonEmpty then Left(x.errors.toList)
    else
      def bad(key: String, msg: String) = List(err(key, ValidationCode.InvalidValue, msg))
      def weights(group: String, ws: List[(String, Double)]) =
        ws.flatMap((k, v) =>
          Validation.finite(k, v) ++ (if v < 0.0 then bad(k, "must be >= 0") else Nil)
        ) ++
          (if ws.forall((_, v) => !v.isNaN && !v.isInfinite && v >= 0.0) && ws.map(_._2).sum <= 0.0
           then bad(group, "weights must have a sum > 0")
           else Nil)
      def thresholds(autoKey: String, reviewKey: String, auto: Double, review: Double) =
        Validation.confidence(autoKey, auto) ++ Validation.confidence(reviewKey, review) ++
          (if review > auto then bad(reviewKey, s"must be <= $autoKey") else Nil)
      val m       = s.mention
      val w       = s.work
      val a       = s.adjudication
      val bandsOk = !s.reviewThreshold.isNaN && !s.autoAcceptThreshold.isNaN && !a.bandLow.isNaN &&
        !a.bandHigh.isNaN
      val errs =
        thresholds(
          "match.autoAcceptThreshold",
          "match.reviewThreshold",
          s.autoAcceptThreshold,
          s.reviewThreshold
        ) ++
          thresholds(
            "match.work.autoAcceptThreshold",
            "match.work.reviewThreshold",
            w.autoAcceptThreshold,
            w.reviewThreshold
          ) ++
          weights(
            "match.weight",
            List(
              "match.weight.nameSimilarity"     -> m.nameSimilarity,
              "match.weight.fullNameEqual"      -> m.fullNameEqual,
              "match.weight.sharedCoauthors"    -> m.sharedCoauthors,
              "match.weight.coauthorJaccard"    -> m.coauthorJaccard,
              "match.weight.titleTokenJaccard"  -> m.titleTokenJaccard,
              "match.weight.yearProximity"      -> m.yearProximity,
              "match.weight.sameVenue"          -> m.sameVenue,
              "match.weight.affiliationJaccard" -> m.affiliationJaccard
            )
          ) ++
          weights(
            "match.work.weight",
            List(
              "match.work.weight.title"         -> w.weightTitle,
              "match.work.weight.year"          -> w.weightYear,
              "match.work.weight.firstAuthor"   -> w.weightFirstAuthor,
              "match.work.weight.authorOverlap" -> w.weightAuthorOverlap
            )
          ) ++
          (if s.sharedCoauthorSaturation < 1 then
             bad("match.sharedCoauthorSaturation", "must be >= 1")
           else Nil) ++
          (if s.yearDecayYears < 1 then bad("match.yearDecayYears", "must be >= 1") else Nil) ++
          (if w.maxDoiGroupYearDelta < 0 then bad("match.work.maxDoiGroupYearDelta", "must be >= 0")
           else Nil) ++
          (if a.maxPerRun < 0 then bad("match.adjudication.maxPerRun", "must be >= 0") else Nil) ++
          Validation.confidence("match.adjudication.bandLow", a.bandLow) ++
          Validation.confidence("match.adjudication.bandHigh", a.bandHigh) ++
          (if bandsOk && a.bandLow < s.reviewThreshold then
             bad("match.adjudication.bandLow", "must be >= match.reviewThreshold")
           else Nil) ++
          (if bandsOk && a.bandLow > a.bandHigh then
             bad("match.adjudication.bandHigh", "must be >= bandLow")
           else Nil) ++
          (if bandsOk && a.bandHigh > s.autoAcceptThreshold then
             bad("match.adjudication.bandHigh", "must be <= match.autoAcceptThreshold")
           else Nil) ++
          Validation.token("match.policyVersion", s.policyVersion) ++
          Validation.token("match.adjudication.promptVersion", a.promptVersion) ++
          AdjudicationTrace.modelVersionErrors("match.adjudication.modelVersion", a.modelVersion)
      if errs.isEmpty then Right(s) else Left(errs)

  /** Both sections; errors from both are reported together. */
  def settings(cfg: ResolvedConfig): Either[List[ValidationError], Settings] =
    (policy(cfg), deployment(cfg)) match
      case (Right(p), Right(d)) => Right(Settings(p, d))
      case (a, b)               => Left(a.left.getOrElse(Nil) ++ b.left.getOrElse(Nil))
