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
  *   - `SCHOLARCHAIN_BRIDGE_MAX_HOPS`, `SCHOLARCHAIN_BRIDGE_MIN_SCORE`,
  *     `SCHOLARCHAIN_BRIDGE_POLICY_VERSION`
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
    k("bridge.maxHops", "BRIDGE_MAX_HOPS", "bridge algorithm max hops"),
    k("bridge.minScore", "BRIDGE_MIN_SCORE", "bridge algorithm minimum score"),
    k("bridge.policyVersion", "BRIDGE_POLICY_VERSION", "bridge policy version label")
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

  /** Both sections; errors from both are reported together. */
  def settings(cfg: ResolvedConfig): Either[List[ValidationError], Settings] =
    (policy(cfg), deployment(cfg)) match
      case (Right(p), Right(d)) => Right(Settings(p, d))
      case (a, b)               => Left(a.left.getOrElse(Nil) ++ b.left.getOrElse(Nil))
