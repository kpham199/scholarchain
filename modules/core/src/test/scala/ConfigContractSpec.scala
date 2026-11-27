package scholarchain.core

import org.scalatest.funsuite.AnyFunSuite

/** Config contract: layering, precedence, fail-closed behaviour. All values are dummy test values,
  * none is a real bucket, endpoint, account or secret.
  */
class ConfigContractSpec extends AnyFunSuite:

  private val defaults =
    """{"configVersion":1,"values":{"graph.policyVersion":"v1","match.policyVersion":"v1","bridge.policyVersion":"v1","hadoop.policyVersion":"v1"}}"""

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

  test("a blank secrets.llmSecretName in the file or an override counts as unset") {
    val k     = "secrets.llmSecretName"
    val cases = List(
      "file ''"       -> resolved(Some(fileJson(full + (k -> "")))),
      "file '  '"     -> resolved(Some(fileJson(full + (k -> "  ")))),
      "override ''"   -> resolved(Some(fileJson(full)), overrides = Map(k -> "")),
      "override '  '" -> resolved(Some(fileJson(full)), overrides = Map(k -> "  "))
    )
    for (label, cfg) <- cases do
      val d = ConfigLoader.deployment(cfg).fold(es => fail(s"$label: $es"), identity)
      assert(d.llmSecretName.isEmpty, s"$label gave llmSecretName=${d.llmSecretName}")
    val named = ConfigLoader
      .deployment(resolved(Some(fileJson(full + (k -> "scholarchain/llm")))))
      .fold(es => fail(es.toString), identity)
    assert(named.llmSecretName.contains("scholarchain/llm"))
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

  test("the shipped defaults resource holds policy labels and model client defaults only") {
    val src = scala.io.Source.fromResource("scholarchain-defaults.json")(using scala.io.Codec.UTF8)
    val txt = try src.mkString
    finally src.close()
    val m = ConfigLoader.parseFile(txt).fold(es => fail(es.toString), identity)
    assert(
      m.keySet == Set(
        "graph.policyVersion",
        "match.policyVersion",
        "match.adjudication.promptVersion",
        "bridge.policyVersion",
        "hadoop.policyVersion",
        "models.embeddingProvider",
        "models.generationProvider",
        "models.embeddingEndpoint",
        "models.generationEndpoint",
        "models.embeddingApiKeyEnvVar",
        "models.generationApiKeyEnvVar",
        "models.requestTimeoutMs",
        "models.maxRetries",
        "limits.maxModelCalls",
        "limits.maxInputTokens",
        "limits.maxOutputTokens",
        "limits.maxEmbedTokens",
        "storage.ttl.auditSeconds"
      )
    )
    // no deployment value and no model ID or dimension is shipped; the only storage key is the
    // approved Audit TTL (30 days), never a table name
    assert(!m.keySet.exists(k => k.startsWith("aws.")))
    assert(m.keySet.filter(_.startsWith("storage.")) == Set("storage.ttl.auditSeconds"))
    assert(m("storage.ttl.auditSeconds") == "2592000")
    assert(!m.contains("models.embeddingDimensions") && !m.contains("models.embeddingModelId"))
    assert(m("hadoop.policyVersion") == "v1")
    assert(m("match.adjudication.promptVersion") == "adj-prompt-v1")
    // environment independent: resolve with an injected empty env, never the real process env
    assert(ConfigLoader.resolve(txt, None, Map.empty, Map.empty).isRight)
  }

  // Dummy test values, not the proposed production values (those are not code defaults).
  private val hadoopFull: Map[String, String] = Map(
    "hadoop.blocking.maxBlockSize"      -> "11",
    "hadoop.blocking.maxKeysPerMention" -> "12",
    "hadoop.team.maxSize"               -> "13",
    "hadoop.input.maxRecordBytes"       -> "14000",
    "hadoop.reject.maxExcerptChars"     -> "15",
    "hadoop.partitions"                 -> "3"
  )

  test("hadoop settings: file, env var and override precedence; policy label from defaults") {
    val h = ConfigLoader
      .hadoop(resolved(Some(fileJson(hadoopFull))))
      .fold(es => fail(es.toString), identity)
    assert(h == HadoopSettings(11, 12, 13, 14000, 15, 3, "v1"))
    val env = envOf(hadoopFull + ("hadoop.partitions" -> "5") + ("hadoop.policyVersion" -> "env"))
    val h2  = ConfigLoader
      .hadoop(resolved(Some(fileJson(hadoopFull)), env))
      .fold(es => fail(es.toString), identity)
    assert(h2.partitions == 5 && h2.policyVersion == "env")
    val h3 = ConfigLoader
      .hadoop(resolved(Some(fileJson(hadoopFull)), env, Map("hadoop.partitions" -> "9")))
      .fold(es => fail(es.toString), identity)
    assert(h3.partitions == 9)
    assert(
      ConfigKeys
        .byName("hadoop.blocking.maxBlockSize")
        .envVar == "SCHOLARCHAIN_HADOOP_BLOCK_MAX_SIZE"
    )
    assert(
      ConfigKeys
        .byName("hadoop.blocking.maxKeysPerMention")
        .envVar == "SCHOLARCHAIN_HADOOP_BLOCK_MAX_KEYS"
    )
    assert(ConfigKeys.byName("hadoop.team.maxSize").envVar == "SCHOLARCHAIN_HADOOP_TEAM_MAX_SIZE")
    assert(
      ConfigKeys
        .byName("hadoop.input.maxRecordBytes")
        .envVar == "SCHOLARCHAIN_HADOOP_MAX_RECORD_BYTES"
    )
    assert(
      ConfigKeys
        .byName("hadoop.reject.maxExcerptChars")
        .envVar == "SCHOLARCHAIN_HADOOP_REJECT_EXCERPT"
    )
    assert(ConfigKeys.byName("hadoop.partitions").envVar == "SCHOLARCHAIN_HADOOP_PARTITIONS")
    assert(ConfigKeys.byName("hadoop.policyVersion").envVar == "SCHOLARCHAIN_HADOOP_POLICY_VERSION")
  }

  test("hadoop settings: missing required values fail closed and name key and env var") {
    val r = ConfigLoader.hadoop(resolved())
    assert(codes(r) == Set(ValidationCode.MissingRequired))
    val errs = r.left.getOrElse(Nil)
    assert(errs.size == 6) // the policy label comes from the defaults file
    assert(
      errs.exists(e =>
        e.path == "hadoop.partitions" && e.message.contains("SCHOLARCHAIN_HADOOP_PARTITIONS")
      )
    )
    assert(errs.exists(_.path == "hadoop.team.maxSize"))
    // one missing value among valid ones
    val partial = hadoopFull - "hadoop.input.maxRecordBytes"
    assert(
      ConfigLoader
        .hadoop(resolved(Some(fileJson(partial))))
        .left
        .exists(_.map(_.path) == List("hadoop.input.maxRecordBytes"))
    )
  }

  test("hadoop settings: invalid values are rejected") {
    def withH(k: String, v: String) =
      ConfigLoader.hadoop(resolved(Some(fileJson(hadoopFull)), overrides = Map(k -> v)))
    hadoopFull.keys.foreach { k =>
      assert(codes(withH(k, "0")) == Set(ValidationCode.InvalidValue), k)
      assert(codes(withH(k, "-4")) == Set(ValidationCode.InvalidValue), k)
      assert(codes(withH(k, "many")) == Set(ValidationCode.InvalidValue), k)
      assert(codes(withH(k, "1.5")) == Set(ValidationCode.InvalidValue), k)
    }
    assert(
      withH("hadoop.reject.maxExcerptChars", RejectRecord.MaxExcerptCharsCeiling.toString).isRight
    )
    assert(
      codes(
        withH("hadoop.reject.maxExcerptChars", (RejectRecord.MaxExcerptCharsCeiling + 1).toString)
      ) == Set(ValidationCode.InvalidValue)
    )
    assert(codes(withH("hadoop.policyVersion", " ")) == Set(ValidationCode.MissingRequired))
  }

  test("hadoop settings do not need deployment or policy values, and unknown hadoop keys fail") {
    assert(ConfigLoader.hadoop(resolved(Some(fileJson(hadoopFull)))).isRight)
    assert(
      codes(
        ConfigLoader.resolve(defaults, None, Map.empty, Map("hadoop.blocking.maxBlock" -> "1"))
      ) == Set(ValidationCode.UnknownConfigKey)
    )
    // Settings (policy + deployment) is unchanged: it does not require hadoop keys
    assert(ConfigLoader.settings(resolved(Some(fileJson(full)))).isRight)
  }

  test("every key has a unique env var with the SCHOLARCHAIN_ prefix") {
    assert(ConfigKeys.all.map(_.envVar).distinct.size == ConfigKeys.all.size)
    assert(ConfigKeys.all.forall(_.envVar.startsWith("SCHOLARCHAIN_")))
    assert(ConfigKeys.all.map(_.name).distinct.size == ConfigKeys.all.size)
  }
