package scholarchain.core

import org.scalatest.funsuite.AnyFunSuite

/** Config contract: layering, precedence, fail-closed behaviour. All values are dummy test values,
  * none is a real bucket, endpoint, account or secret.
  */
class ConfigContractSpec extends AnyFunSuite:

  private val defaults =
    """{"configVersion":1,"values":{"graph.policyVersion":"v1","match.policyVersion":"v1","bridge.policyVersion":"v1"}}"""

  private val full: Map[String, String] = Map(
    "aws.region"                 -> "us-east-1",
    "storage.dataBucket"         -> "example-data-bucket",
    "storage.vectorBucket"       -> "example-vector-bucket",
    "storage.vectorIndex"        -> "example-index",
    "storage.neptuneEndpoint"    -> "neptune.example.invalid",
    "storage.dynamoTablePrefix"  -> "example_",
    "models.embeddingModelId"    -> "example-embedding-model",
    "models.embeddingDimensions" -> "1024",
    "models.generationModelId"   -> "example-generation-model",
    "graph.windowStartYear"      -> "2015",
    "graph.windowEndYear"        -> "2020",
    "match.autoAcceptThreshold"  -> "0.9",
    "match.reviewThreshold"      -> "0.6",
    "bridge.maxHops"             -> "3",
    "bridge.minScore"            -> "0.1"
  )

  private def fileJson(m: Map[String, String]): String =
    ujson.write(
      ujson.Obj(
        "configVersion" -> 1,
        "values"        -> ujson.Obj.from(m.map((k, v) => k -> ujson.Str(v)))
      )
    )

  private def envOf(m: Map[String, String]): Map[String, String] =
    m.map((k, v) => ConfigKeys.byName(k).envVar -> v)

  private def codes[A](r: Either[List[ValidationError], A]): Set[ValidationCode] =
    r.left.getOrElse(Nil).map(_.code).toSet

  private def resolved(
      file: Option[String] = None,
      env: Map[String, String] = Map.empty,
      overrides: Map[String, String] = Map.empty
  ) =
    ConfigLoader.resolve(defaults, file, env, overrides).fold(es => fail(es.toString), identity)

  test("precedence: defaults < environment file < env vars < overrides") {
    val file = fileJson(
      Map(
        "graph.policyVersion"  -> "file",
        "match.policyVersion"  -> "file",
        "bridge.policyVersion" -> "file"
      )
    )
    val env = envOf(Map("match.policyVersion" -> "env", "bridge.policyVersion" -> "env"))
    val ov  = Map("bridge.policyVersion" -> "override")
    val r   = resolved(Some(file), env, ov)
    assert(r.values("graph.policyVersion") == "file")
    assert(r.values("match.policyVersion") == "env")
    assert(r.values("bridge.policyVersion") == "override")
    assert(r.origins("graph.policyVersion") == ConfigLayer.EnvironmentFile)
    assert(r.origins("match.policyVersion") == ConfigLayer.EnvVars)
    assert(r.origins("bridge.policyVersion") == ConfigLayer.Overrides)
    assert(resolved().origins("graph.policyVersion") == ConfigLayer.Defaults)
  }

  test("full configuration yields typed settings") {
    val s =
      ConfigLoader.settings(resolved(Some(fileJson(full)))).fold(es => fail(es.toString), identity)
    assert(s.policy.graphWindow == TimeWindow(2015, 2020))
    assert(s.policy.matchAutoAcceptThreshold == 0.9)
    assert(s.policy.bridgeMaxHops == 3)
    assert(s.policy.graphPolicyVersion == "v1")
    assert(s.deployment.dataBucket == "example-data-bucket")
    assert(s.deployment.embeddingDimensions == 1024)
    assert(s.deployment.llmSecretName.isEmpty)
  }

  test("env vars alone can supply every required value; blank env vars count as unset") {
    val env = envOf(
      full
    ) + ("SCHOLARCHAIN_AWS_ACCOUNT_ID" -> " ") + ("SCHOLARCHAIN_LLM_SECRET_NAME" -> "scholarchain/llm")
    val s = ConfigLoader.settings(resolved(env = env)).fold(es => fail(es.toString), identity)
    assert(s.deployment.awsAccountId.isEmpty)
    assert(s.deployment.llmSecretName.contains("scholarchain/llm"))
  }

  test("missing required values fail closed and name the key and env var") {
    val r = ConfigLoader.settings(resolved())
    assert(codes(r) == Set(ValidationCode.MissingRequired))
    val msgs = r.left.getOrElse(Nil)
    assert(
      msgs.exists(e =>
        e.path == "storage.dataBucket" && e.message.contains("SCHOLARCHAIN_DATA_BUCKET")
      )
    )
    assert(msgs.exists(_.path == "graph.windowStartYear"))
    assert(msgs.exists(_.path == "models.generationModelId"))
  }

  test("policy section does not need deployment values") {
    val policyOnly = full.filter((k, _) =>
      !k.startsWith("storage.") && !k.startsWith("models.") && !k.startsWith("aws.")
    )
    assert(ConfigLoader.policy(resolved(Some(fileJson(policyOnly)))).isRight)
    assert(ConfigLoader.deployment(resolved(Some(fileJson(policyOnly)))).isLeft)
  }

  test("invalid values are rejected") {
    def withFull(k: String, v: String) =
      ConfigLoader.settings(resolved(Some(fileJson(full)), overrides = Map(k -> v)))
    assert(
      codes(withFull("graph.windowStartYear", "2021")) == Set(ValidationCode.InvalidTimeWindow)
    )
    assert(
      codes(withFull("match.autoAcceptThreshold", "NaN")) == Set(
        ValidationCode.ConfidenceOutOfRange
      )
    )
    assert(
      codes(withFull("match.autoAcceptThreshold", "1.5")) == Set(
        ValidationCode.ConfidenceOutOfRange
      )
    )
    assert(codes(withFull("match.reviewThreshold", "0.95")) == Set(ValidationCode.InvalidValue))
    assert(codes(withFull("bridge.maxHops", "zero")) == Set(ValidationCode.InvalidValue))
    assert(codes(withFull("aws.region", "nowhere")) == Set(ValidationCode.InvalidValue))
    assert(codes(withFull("aws.accountId", "123")) == Set(ValidationCode.InvalidValue))
    assert(codes(withFull("models.embeddingDimensions", "0")) == Set(ValidationCode.InvalidValue))
  }

  test("unknown keys, bad versions and non-scalar values are rejected") {
    assert(
      codes(
        ConfigLoader.resolve(
          defaults,
          Some("""{"configVersion":1,"values":{"typo.key":"x"}}"""),
          Map.empty,
          Map.empty
        )
      ) == Set(ValidationCode.UnknownConfigKey)
    )
    assert(
      codes(
        ConfigLoader.resolve(
          defaults,
          Some("""{"configVersion":2,"values":{}}"""),
          Map.empty,
          Map.empty
        )
      ) == Set(ValidationCode.UnsupportedConfigVersion)
    )
    assert(
      codes(ConfigLoader.resolve(defaults, Some("""{"values":{}}"""), Map.empty, Map.empty)) == Set(
        ValidationCode.UnsupportedConfigVersion
      )
    )
    assert(
      codes(
        ConfigLoader.resolve(
          defaults,
          Some("""{"configVersion":1,"values":{"aws.region":["x"]}}"""),
          Map.empty,
          Map.empty
        )
      ) == Set(ValidationCode.InvalidValue)
    )
    assert(
      codes(ConfigLoader.resolve(defaults, Some("not json"), Map.empty, Map.empty)) == Set(
        ValidationCode.MalformedWire
      )
    )
    assert(
      codes(ConfigLoader.resolve(defaults, None, Map.empty, Map("nope" -> "x"))) == Set(
        ValidationCode.UnknownConfigKey
      )
    )
  }

  test("credential-shaped values are rejected in every layer") {
    val fake = "AKIA" + "ABCDEFGHIJKLMNOP"
    assert(
      codes(
        ConfigLoader.resolve(
          defaults,
          Some(fileJson(Map("storage.dataBucket" -> fake))),
          Map.empty,
          Map.empty
        )
      ) == Set(ValidationCode.InvalidValue)
    )
    assert(
      codes(
        ConfigLoader.resolve(defaults, None, Map("SCHOLARCHAIN_DATA_BUCKET" -> fake), Map.empty)
      ) == Set(ValidationCode.InvalidValue)
    )
    assert(
      codes(
        ConfigLoader.resolve(defaults, None, Map.empty, Map("storage.dataBucket" -> fake))
      ) == Set(ValidationCode.InvalidValue)
    )
  }

  test("numbers and booleans in files are accepted as text") {
    val r = resolved(
      Some("""{"configVersion":1,"values":{"graph.windowStartYear":2015,"bridge.maxHops":3}}""")
    )
    assert(r.values("graph.windowStartYear") == "2015")
    assert(r.values("bridge.maxHops") == "3")
  }

  test("the shipped defaults resource loads and holds only policy version labels") {
    val src = scala.io.Source.fromResource("scholarchain-defaults.json")(using scala.io.Codec.UTF8)
    val txt = try src.mkString
    finally src.close()
    val m = ConfigLoader.parseFile(txt).fold(es => fail(es.toString), identity)
    assert(m.keySet == Set("graph.policyVersion", "match.policyVersion", "bridge.policyVersion"))
    // environment independent: resolve with an injected empty env, never the real process env
    assert(ConfigLoader.resolve(txt, None, Map.empty, Map.empty).isRight)
  }

  test("every key has a unique env var with the SCHOLARCHAIN_ prefix") {
    assert(ConfigKeys.all.map(_.envVar).distinct.size == ConfigKeys.all.size)
    assert(ConfigKeys.all.forall(_.envVar.startsWith("SCHOLARCHAIN_")))
    assert(ConfigKeys.all.map(_.name).distinct.size == ConfigKeys.all.size)
  }
