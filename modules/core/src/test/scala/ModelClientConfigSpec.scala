package scholarchain.core

import java.net.URI

import org.scalatest.funsuite.AnyFunSuite

/** Model client and spend cap config contract (Phase 13b). Every value is a dummy: model IDs are
  * `example-` labels, fake endpoints are loopback or `.invalid` hosts, and the "secret" strings are
  * obvious canaries, never real keys.
  */
class ModelClientConfigSpec extends AnyFunSuite:

  /** The real shipped defaults resource (the approved defaults live there, not in code). */
  private val shipped: String =
    val src = scala.io.Source.fromResource("scholarchain-defaults.json")(using scala.io.Codec.UTF8)
    try src.mkString
    finally src.close()

  /** The required model keys that have no shipped default. */
  private val required: Map[String, String] = Map(
    "models.embeddingModelId"    -> "example-embedding-model",
    "models.embeddingDimensions" -> "1024",
    "models.generationModelId"   -> "example-generation-model"
  )

  /** Canary shaped like a Voyage AI key (`pa-` prefix). Not a real key. */
  private val voyageCanary = "pa-CANARY-not-a-real-key-0123456789"

  /** Canary shaped like an Anthropic key (`sk-ant-` prefix). Not a real key. */
  private val anthropicCanary = "sk-ant-CANARY-not-a-real-key-0123456789"

  private val embedKey = "models.embeddingEndpoint"
  private val genKey   = "models.generationEndpoint"

  private def fileJson(m: Map[String, String]): String =
    ujson.write(
      ujson.Obj(
        "configVersion" -> 1,
        "values"        -> ujson.Obj.from(m.map((k, v) => k -> ujson.Str(v)))
      )
    )

  private def envOf(m: Map[String, String]): Map[String, String] =
    m.map((k, v) => ConfigKeys.byName(k).envVar -> v)

  /** Resolve and load in one step; resolve errors (credential shapes) are returned, not thrown. */
  private def run(
      env: Map[String, String] = Map.empty,
      overrides: Map[String, String] = Map.empty,
      file: Map[String, String] = required
  ): Either[List[ValidationError], ModelClientSettings] =
    ConfigLoader
      .resolve(shipped, Some(fileJson(file)), env, overrides)
      .flatMap(ConfigLoader.modelClients)

  private def resolved(
      env: Map[String, String] = Map.empty,
      overrides: Map[String, String] = Map.empty,
      file: Map[String, String] = required
  ): ResolvedConfig =
    ConfigLoader
      .resolve(shipped, Some(fileJson(file)), env, overrides)
      .fold(es => fail(es.toString), identity)

  private def load(overrides: Map[String, String]) = run(overrides = overrides)

  private def ok(overrides: Map[String, String]): ModelClientSettings =
    load(overrides).fold(es => fail(s"$overrides: $es"), identity)

  private def codes[A](r: Either[List[ValidationError], A]): Set[ValidationCode] =
    r.left.getOrElse(Nil).map(_.code).toSet

  private def paths[A](r: Either[List[ValidationError], A]): Set[String] =
    r.left.getOrElse(Nil).map(_.path).toSet

  private def rejectedWith(overrides: Map[String, String], key: String): Unit =
    val r = load(overrides)
    assert(codes(r) == Set(ValidationCode.InvalidValue), s"$overrides gave $r")
    assert(paths(r) == Set(key), s"$overrides gave $r")

  private def rejected(key: String, value: String): Unit = rejectedWith(Map(key -> value), key)

  /** The error list rendered as text, for "never echoes the value" checks. */
  private def errorText[A](r: Either[List[ValidationError], A]): String =
    r.left.getOrElse(fail(s"expected a rejection, got $r")).toString

  test("defaults load from the shipped defaults file with exactly the approved values") {
    val cfg = resolved()
    val s   = ConfigLoader.modelClients(cfg).fold(es => fail(es.toString), identity)
    assert(s.embeddingProvider == EmbeddingProvider.Voyage)
    assert(s.generationProvider == GenerationProvider.Anthropic)
    assert(s.embeddingEndpoint.contains(new URI("https://api.voyageai.com/v1/embeddings")))
    assert(s.generationEndpoint.contains(new URI("https://api.anthropic.com/v1/messages")))
    assert(s.embeddingApiKeyEnvVar == "VOYAGE_API_KEY")
    assert(s.generationApiKeyEnvVar == "ANTHROPIC_API_KEY")
    assert(s.requestTimeoutMs == 30000)
    assert(s.maxRetries == 2)
    assert(s.caps == SpendCaps(300, 1500000L, 300000L, 20000000L))
    assert(s.embeddingModelId == "example-embedding-model")
    assert(s.embeddingDimensions == 1024)
    assert(s.generationModelId == "example-generation-model")
    assert(ConfigLoader.spendCaps(cfg) == Right(s.caps))
    // the approved values come from the defaults layer, so any higher layer can replace them
    List("models.embeddingProvider", "models.maxRetries", "limits.maxEmbedTokens").foreach { k =>
      assert(cfg.origins(k) == ConfigLayer.Defaults, k)
    }
  }

  test("modelClients reads no aws, storage, policy, match or hadoop key, and they ignore it") {
    // invalid values in keys modelClients must not read do not affect it
    val foreignBad = Map(
      "aws.region"                -> "nowhere",
      "aws.accountId"             -> "123",
      "storage.dataBucket"        -> "Not_A_Bucket",
      "storage.neptunePort"       -> "0",
      "graph.windowStartYear"     -> "not-a-year",
      "match.autoAcceptThreshold" -> "9",
      "hadoop.partitions"         -> "-1"
    )
    assert(load(foreignBad).isRight)
    // and invalid new model client values do not affect the existing deployment reader
    val deployment = Map(
      "aws.region"                -> "us-east-1",
      "storage.dataBucket"        -> "example-data-bucket",
      "storage.vectorBucket"      -> "example-vector-bucket",
      "storage.vectorIndex"       -> "example-index",
      "storage.neptuneEndpoint"   -> "neptune.example.invalid",
      "storage.dynamoTablePrefix" -> "example_"
    )
    val badModels = Map(
      "models.embeddingProvider"      -> "openai",
      genKey                          -> "http://evil.example.invalid/",
      "models.generationApiKeyEnvVar" -> "AWS_SECRET_ACCESS_KEY",
      "models.requestTimeoutMs"       -> "0"
    )
    val cfg = resolved(file = required ++ deployment, overrides = badModels)
    assert(ConfigLoader.modelClients(cfg).isLeft)
    // each bad value is reported on its own key, so removing any one check fails this test
    val r = ConfigLoader.modelClients(cfg)
    assert(codes(r) == Set(ValidationCode.InvalidValue), r)
    assert(paths(r) == badModels.keySet, r)
    assert(ConfigLoader.deployment(cfg).isRight)
    // a bad cap is reported on its own key too, and still leaves the deployment reader alone
    val capBad = Map("limits.maxModelCalls" -> "0")
    val capCfg = resolved(file = required ++ deployment, overrides = capBad)
    val c      = ConfigLoader.modelClients(capCfg)
    assert(codes(c) == Set(ValidationCode.InvalidValue), c)
    assert(paths(c) == Set("limits.maxModelCalls"), c)
    assert(ConfigLoader.deployment(capCfg).isRight)
  }

  test("each key round-trips through file, env var and override layers") {
    val values: Map[String, String] = Map(
      embedKey                        -> "https://127.0.0.1:8443/v9/embed",
      genKey                          -> "http://localhost:9000/v9/gen",
      "models.embeddingApiKeyEnvVar"  -> "EXAMPLE_EMBED_KEY_VAR",
      "models.generationApiKeyEnvVar" -> "EXAMPLE_GEN_KEY_VAR_2",
      "models.requestTimeoutMs"       -> "1234",
      "models.maxRetries"             -> "5",
      "limits.maxModelCalls"          -> "7",
      "limits.maxInputTokens"         -> "8",
      "limits.maxOutputTokens"        -> "9",
      "limits.maxEmbedTokens"         -> "10"
    )
    val expected = ModelClientSettings(
      EmbeddingProvider.Voyage,
      GenerationProvider.Anthropic,
      "example-embedding-model",
      1024,
      "example-generation-model",
      Some(new URI("https://127.0.0.1:8443/v9/embed")),
      Some(new URI("http://localhost:9000/v9/gen")),
      "EXAMPLE_EMBED_KEY_VAR",
      "EXAMPLE_GEN_KEY_VAR_2",
      1234,
      5,
      SpendCaps(7, 8L, 9L, 10L)
    )
    val layers = List(
      "file"     -> run(file = required ++ values),
      "env"      -> run(env = envOf(values)),
      "override" -> run(overrides = values)
    )
    for (label, r) <- layers do assert(r == Right(expected), label)
    // the providers round-trip too; bedrock carries no endpoint
    val bedrock =
      Map("models.embeddingProvider" -> "bedrock", "models.generationProvider" -> "bedrock")
    for r <- List(
        run(file = required ++ bedrock),
        run(env = envOf(bedrock)),
        run(overrides = bedrock)
      )
    do
      val s = r.fold(es => fail(es.toString), identity)
      assert(s.embeddingProvider == EmbeddingProvider.Bedrock && s.embeddingEndpoint.isEmpty)
      assert(s.generationProvider == GenerationProvider.Bedrock && s.generationEndpoint.isEmpty)
    // each key individually, so a key that is ignored by the loader is caught on its own
    val defaults = ok(Map.empty)
    (values ++ bedrock).foreach((k, v) => assert(ok(Map(k -> v)) != defaults, s"$k=$v was ignored"))
  }

  test("env var names follow the SCHOLARCHAIN_ pattern") {
    val expected = Map(
      "models.embeddingProvider"      -> "SCHOLARCHAIN_EMBEDDING_PROVIDER",
      "models.generationProvider"     -> "SCHOLARCHAIN_GENERATION_PROVIDER",
      "models.embeddingEndpoint"      -> "SCHOLARCHAIN_EMBEDDING_ENDPOINT",
      "models.generationEndpoint"     -> "SCHOLARCHAIN_GENERATION_ENDPOINT",
      "models.embeddingApiKeyEnvVar"  -> "SCHOLARCHAIN_EMBEDDING_API_KEY_ENV_VAR",
      "models.generationApiKeyEnvVar" -> "SCHOLARCHAIN_GENERATION_API_KEY_ENV_VAR",
      "models.requestTimeoutMs"       -> "SCHOLARCHAIN_MODEL_REQUEST_TIMEOUT_MS",
      "models.maxRetries"             -> "SCHOLARCHAIN_MODEL_MAX_RETRIES",
      "limits.maxModelCalls"          -> "SCHOLARCHAIN_LIMIT_MAX_MODEL_CALLS",
      "limits.maxInputTokens"         -> "SCHOLARCHAIN_LIMIT_MAX_INPUT_TOKENS",
      "limits.maxOutputTokens"        -> "SCHOLARCHAIN_LIMIT_MAX_OUTPUT_TOKENS",
      "limits.maxEmbedTokens"         -> "SCHOLARCHAIN_LIMIT_MAX_EMBED_TOKENS"
    )
    expected.foreach((k, e) => assert(ConfigKeys.byName(k).envVar == e, k))
  }

  test("unknown providers are rejected") {
    List("openai", "Voyage", "VOYAGE", "anthropic", "voyage-4-lite").foreach(
      rejected("models.embeddingProvider", _)
    )
    assert(
      codes(load(Map("models.embeddingProvider" -> ""))) == Set(ValidationCode.MissingRequired)
    )
    List("openai", "Anthropic", "voyage", "claude").foreach(
      rejected("models.generationProvider", _)
    )
  }

  test("endpoints: each provider allows only its own host over https") {
    rejected(embedKey, "https://api.example.invalid/v1/embeddings")
    rejected(embedKey, "https://api.anthropic.com/v1/embeddings") // the other provider's host
    rejected(embedKey, "https://api.voyageai.com.evil.invalid/v1/embeddings")
    rejected(embedKey, "https://evil.api.voyageai.com/v1/embeddings")
    rejected(genKey, "https://api.example.invalid/v1/messages")
    rejected(genKey, "https://api.voyageai.com/v1/messages")
    rejected(genKey, "https://api.anthropic.com.evil.invalid/v1/messages")
    assert(
      ok(Map(embedKey -> "https://api.voyageai.com:443/v1/embeddings")).embeddingEndpoint
        .contains(new URI("https://api.voyageai.com:443/v1/embeddings"))
    )
    assert(
      ok(Map(genKey -> "https://API.anthropic.com/v1/messages")).generationEndpoint
        .contains(new URI("https://API.anthropic.com/v1/messages"))
    )
  }

  test("endpoints: http to a non-loopback host is rejected, even the allowlisted host") {
    for k <- List(embedKey, genKey) do
      rejected(k, "http://api.example.invalid/v1")
      rejected(k, "http://10.0.0.5:8080/v1")
      rejected(k, "http://127.0.0.2/v1") // only the exact loopback hosts are allowed
      rejected(k, "http://localhost.example.invalid/v1")
      rejected(k, "http://localhost@evil.example.invalid/")
      rejected(k, "http://127.0.0.1.evil.invalid/")
      rejected(k, "http://localhost./")
      rejected(k, "https://localhost@evil.example.invalid/")
    rejected(embedKey, "http://api.voyageai.com/v1/embeddings")
    rejected(genKey, "http://api.anthropic.com/v1/messages")
  }

  test("endpoints: http or https to a loopback host is accepted") {
    for
      (k, get) <- List[(String, ModelClientSettings => Option[URI])](
        embedKey -> (_.embeddingEndpoint),
        genKey   -> (_.generationEndpoint)
      )
      v <- List(
        "http://127.0.0.1:18080/v1/embeddings",
        "https://127.0.0.1:18443/v1/embeddings",
        "http://localhost:9999/v1/messages",
        "http://LOCALHOST/v1",
        "http://[::1]:7000/v1",
        "https://[::1]/v1",
        "http://127.0.0.1:65535/v1"
      )
    do assert(get(ok(Map(k -> v))).contains(new URI(v)), s"$k=$v")
  }

  test("endpoints: ports outside 1..65535 are rejected") {
    for
      (k, host) <- List(embedKey -> "api.voyageai.com", genKey -> "api.anthropic.com")
      port      <- List("0", "65536", "99999", "99999999999")
    do rejected(k, s"https://$host:$port/v1")
    rejected(embedKey, "http://127.0.0.1:0/v1")
    rejected(genKey, "http://localhost:70000/v1")
  }

  test("endpoints: relative, opaque, non-http(s), credential-carrying and malformed URIs fail") {
    for
      k <- List(embedKey, genKey)
      v <- List(
        "/v1/embeddings",
        "api.voyageai.com/v1/embeddings",
        "ftp://127.0.0.1/x",
        "mailto:someone@example.invalid",
        "https://user:pass@127.0.0.1/v1",
        "https://127.0.0.1/v1?key=abc",
        "https://127.0.0.1/v1#frag",
        "https://exa mple.invalid/v1",
        "https:///v1"
      )
    do rejected(k, v)
  }

  test("a bedrock provider neither uses nor validates its endpoint") {
    val evil = "http://evil.example.invalid/steal"
    val e    = ok(Map("models.embeddingProvider" -> "bedrock", embedKey -> evil))
    assert(e.embeddingProvider == EmbeddingProvider.Bedrock && e.embeddingEndpoint.isEmpty)
    val g = ok(Map("models.generationProvider" -> "bedrock", genKey -> evil))
    assert(g.generationProvider == GenerationProvider.Bedrock && g.generationEndpoint.isEmpty)
    // the other provider's endpoint is still checked
    rejectedWith(Map("models.embeddingProvider" -> "bedrock", genKey -> evil), genKey)
    rejectedWith(Map("models.generationProvider" -> "bedrock", embedKey -> evil), embedKey)
    // the same endpoint is rejected once the provider that uses it is selected
    rejected(embedKey, evil)
    rejected(genKey, evil)
  }

  test("a bad API key env var name is rejected") {
    for
      k <- List("models.embeddingApiKeyEnvVar", "models.generationApiKeyEnvVar")
      v <- List("voyage_api_key", "1KEY", "MY-KEY", "MY KEY", "KEY$", "A" * 129)
    do rejected(k, v)
  }

  test("API key env var names must match the allowlist [A-Z][A-Z0-9_]{2,63}") {
    // lower or mixed case; not starting with a letter; too short (1, 2); too long (65, and 128,
    // which the old [A-Z_][A-Z0-9_]{0,127} rule accepted)
    for
      k <- List("models.embeddingApiKeyEnvVar", "models.generationApiKeyEnvVar")
      v <- List(
        "voyage_api_key",
        "Voyage_API_KEY",
        "vOYAGE_API_KEY",
        "_VOYAGE_API_KEY",
        "9VOYAGE_API_KEY",
        "A",
        "AB",
        "A" * 65,
        "A" * 128
      )
    do rejected(k, v)
    // the boundaries are inclusive: 3 and 64 characters
    assert(ok(Map("models.embeddingApiKeyEnvVar" -> "ABC")).embeddingApiKeyEnvVar == "ABC")
    val longest = "A" + ("B_9" * 21)
    assert(longest.length == 64)
    assert(ok(Map("models.generationApiKeyEnvVar" -> longest)).generationApiKeyEnvVar == longest)
    // the denylist still applies to names the allowlist accepts
    rejected("models.generationApiKeyEnvVar", "AWS_SECRET_ACCESS_KEY")
    rejected("models.embeddingApiKeyEnvVar", "SCHOLARCHAIN_X")
  }

  test("API key env var names starting with AWS_ or SCHOLARCHAIN_ are rejected") {
    for
      k <- List("models.embeddingApiKeyEnvVar", "models.generationApiKeyEnvVar")
      v <- List(
        "AWS_SECRET_ACCESS_KEY",
        "AWS_SESSION_TOKEN",
        "AWS_",
        "SCHOLARCHAIN_API_TOKEN",
        "SCHOLARCHAIN_GENERATION_API_KEY_ENV_VAR"
      )
    do rejected(k, v)
    // the prefix rule is exact: these are ordinary names
    assert(
      ok(Map("models.generationApiKeyEnvVar" -> "AWSX_KEY")).generationApiKeyEnvVar == "AWSX_KEY"
    )
    assert(
      ok(Map("models.embeddingApiKeyEnvVar" -> "MY_AWS_KEY")).embeddingApiKeyEnvVar == "MY_AWS_KEY"
    )
  }

  test("the reviewed attack (AWS key name plus attacker endpoint) fails in every layer") {
    val attack = Map(
      "models.generationApiKeyEnvVar" -> "AWS_SECRET_ACCESS_KEY",
      genKey                          -> "https://attacker.example.invalid/v1/messages"
    )
    for r <- List(run(file = required ++ attack), run(env = envOf(attack)), run(overrides = attack))
    do
      assert(codes(r) == Set(ValidationCode.InvalidValue))
      assert(paths(r) == Set("models.generationApiKeyEnvVar", genKey))
  }

  test("timeout and retries out of range are rejected") {
    List("0", "-1", "600001", "many", "1.5").foreach(rejected("models.requestTimeoutMs", _))
    List("-1", "6", "x").foreach(rejected("models.maxRetries", _))
    assert(ok(Map("models.maxRetries" -> "0")).maxRetries == 0)
    assert(ok(Map("models.maxRetries" -> "5")).maxRetries == 5)
    assert(ok(Map("models.requestTimeoutMs" -> "1")).requestTimeoutMs == 1)
    assert(ok(Map("models.requestTimeoutMs" -> "600000")).requestTimeoutMs == 600000)
    assert(ModelClientSettings.MaxRequestTimeoutMs == 600000)
  }

  test("spend caps out of range are rejected, and the ceilings are inclusive") {
    val ceilings = Map(
      "limits.maxModelCalls"   -> SpendCaps.MaxModelCallsCeiling.toLong,
      "limits.maxInputTokens"  -> SpendCaps.MaxInputTokensCeiling,
      "limits.maxOutputTokens" -> SpendCaps.MaxOutputTokensCeiling,
      "limits.maxEmbedTokens"  -> SpendCaps.MaxEmbedTokensCeiling
    )
    ceilings.foreach { (k, ceiling) =>
      List("0", "-1", (ceiling + 1).toString, "lots", "1.5").foreach(rejected(k, _))
      assert(load(Map(k -> ceiling.toString)).isRight, k)
      assert(load(Map(k -> "1")).isRight, k)
      // spendCaps alone enforces the same bounds
      val r = ConfigLoader.spendCaps(resolved(overrides = Map(k -> (ceiling + 1).toString)))
      assert(paths(r) == Set(k))
    }
  }

  test("the cap ceilings are pinned (changing one is a reviewed contract change)") {
    assert(SpendCaps.MaxModelCallsCeiling == 600)
    assert(SpendCaps.MaxInputTokensCeiling == 3000000L)
    assert(SpendCaps.MaxOutputTokensCeiling == 600000L)
    assert(SpendCaps.MaxEmbedTokensCeiling == 50000000L)
  }

  test("each approved ceiling is accepted at its value and rejected at value + 1") {
    // literal values, so a ceiling constant that drifts from the approved number fails here
    val approved = List(
      "limits.maxModelCalls"   -> 600L,
      "limits.maxInputTokens"  -> 3000000L,
      "limits.maxOutputTokens" -> 600000L,
      "limits.maxEmbedTokens"  -> 50000000L
    )
    for (k, ceiling) <- approved do
      val at = ConfigLoader.spendCaps(resolved(overrides = Map(k -> ceiling.toString)))
      assert(at.isRight, s"$k=$ceiling gave $at")
      assert(load(Map(k -> ceiling.toString)).isRight, k)
      rejected(k, (ceiling + 1).toString)
      val over = ConfigLoader.spendCaps(resolved(overrides = Map(k -> (ceiling + 1).toString)))
      assert(codes(over) == Set(ValidationCode.InvalidValue), k)
      assert(paths(over) == Set(k), k)
    // the approved defaults stay within the new ceilings
    val d = ConfigLoader.spendCaps(resolved()).fold(es => fail(es.toString), identity)
    assert(d == SpendCaps(300, 1500000L, 300000L, 20000000L))
    assert(d.maxModelCalls * 2 == SpendCaps.MaxModelCallsCeiling)
    assert(d.maxInputTokens * 2 == SpendCaps.MaxInputTokensCeiling)
    assert(d.maxOutputTokens * 2 == SpendCaps.MaxOutputTokensCeiling)
    assert(d.maxEmbedTokens * 5 == SpendCaps.MaxEmbedTokensCeiling * 2)
  }

  test("Int and Long values are parsed alike: padded file values are rejected for both") {
    for k <- List("limits.maxModelCalls", "limits.maxInputTokens", "models.requestTimeoutMs") do
      val r = run(file = required + (k -> " 7 "))
      assert(codes(r) == Set(ValidationCode.InvalidValue), k)
      assert(paths(r) == Set(k), k)
  }

  test("embeddingDimensions stays required: no shipped or code default") {
    val r = ConfigLoader.modelClients(resolved(file = required - "models.embeddingDimensions"))
    assert(codes(r) == Set(ValidationCode.MissingRequired))
    assert(
      r.left.toOption.get.exists(e =>
        e.path == "models.embeddingDimensions" &&
          e.message.contains("SCHOLARCHAIN_EMBEDDING_DIMENSIONS")
      )
    )
    rejected("models.embeddingDimensions", "0")
  }

  test("missing values (no shipped defaults) fail closed and name the key and env var") {
    val r = ConfigLoader.modelClients(
      ConfigLoader
        .resolve("""{"configVersion":1}""", None, Map.empty, Map.empty)
        .fold(es => fail(es.toString), identity)
    )
    assert(codes(r) == Set(ValidationCode.MissingRequired))
    val errs = r.left.toOption.get
    assert(
      errs.exists(e =>
        e.path == "limits.maxEmbedTokens" && e.message.contains(
          "SCHOLARCHAIN_LIMIT_MAX_EMBED_TOKENS"
        )
      )
    )
    assert(errs.exists(_.path == "models.generationProvider"))
  }

  test("no API key value is read, stored, or shown in toString") {
    // the key value sits in the named env var; core must never pick it up
    val env = Map("VOYAGE_API_KEY" -> voyageCanary, "ANTHROPIC_API_KEY" -> anthropicCanary)
    val cfg = resolved(env = env)
    assert(!cfg.values.values.exists(v => v.contains(voyageCanary) || v.contains(anthropicCanary)))
    val s = ConfigLoader.modelClients(cfg).fold(es => fail(es.toString), identity)
    assert(!s.toString.contains(voyageCanary) && !s.toString.contains(anthropicCanary))
    assert(s.toString.contains("VOYAGE_API_KEY")) // the NAME only
  }

  test("API key shaped values are rejected in every model field, unechoed, in every layer") {
    val fields = List(
      "models.embeddingModelId",
      "models.generationModelId",
      "models.embeddingApiKeyEnvVar",
      "models.generationApiKeyEnvVar",
      "models.embeddingProvider"
    )
    for
      canary <- List(voyageCanary, anthropicCanary)
      k      <- fields
    do
      val o = run(overrides = Map(k -> canary))
      assert(paths(o) == Set(k), s"$k override")
      val f = run(file = required + (k -> canary))
      assert(paths(f) == Set(k), s"$k file")
      val e = run(env = Map(ConfigKeys.byName(k).envVar -> canary))
      assert(paths(e) == Set(ConfigKeys.byName(k).envVar), s"$k env")
      for r <- List(o, f, e) do
        assert(codes(r) == Set(ValidationCode.InvalidValue), k)
        assert(!errorText(r).contains(canary), k)
    // a model ID that only contains a canary is caught too
    val embedded = run(overrides = Map("models.generationModelId" -> s"model/$anthropicCanary"))
    assert(paths(embedded) == Set("models.generationModelId"))
    assert(!errorText(embedded).contains(anthropicCanary))
  }

  test("API key shaped values in an endpoint are rejected and never echoed") {
    for
      canary    <- List(voyageCanary, anthropicCanary)
      (k, host) <- List(embedKey -> "api.voyageai.com", genKey -> "api.anthropic.com")
      v         <- List(
        s"https://$host/v1/$canary", // an https path on the allowlisted host
        s"https://$host/$canary/embeddings",
        s"https://u:$canary@$host/v1",
        s"https://$host/v1?api_key=$canary",
        s"http://api.example.invalid/$canary"
      )
    do
      val r = load(Map(k -> v))
      assert(paths(r) == Set(k), v)
      assert(codes(r) == Set(ValidationCode.InvalidValue), v)
      assert(!errorText(r).contains(canary), v)
  }

  test("ordinary model IDs and paths are not mistaken for credentials") {
    val s = ok(
      Map(
        "models.embeddingModelId"  -> "voyage-4-lite",
        "models.generationModelId" -> "example-claude-model-pa-1",
        embedKey                   -> "https://api.voyageai.com/v1/paper-abstracts/embeddings"
      )
    )
    assert(s.embeddingModelId == "voyage-4-lite")
    assert(s.generationModelId == "example-claude-model-pa-1")
  }

  test("a lower-case hyphenated label starting with pa- is never taken for a credential") {
    // each has 16+ token chars after `pa-`, which the earlier pattern rejected
    val labels = List(
      "pa-researcher-profile-collaboration-v1",
      "pa-0123456789abcdefghij",
      "example-pa-paper-abstract-embeddings-2026",
      "pa-paper-abstract-v1-pa-collaboration-path-v2"
    )
    for l <- labels do
      val s = ok(Map("models.generationModelId" -> l, "models.embeddingModelId" -> l))
      assert(s.generationModelId == l && s.embeddingModelId == l, l)
      val path = s"https://api.voyageai.com/v1/$l/embeddings"
      assert(ok(Map(embedKey -> path)).embeddingEndpoint.contains(new URI(path)), l)
  }

  test("the pa- credential shape is still rejected after the label narrowing") {
    // dummy tokens, not real keys: mixed case, or with an underscore, 16+ chars after `pa-`
    val shapes = List(
      voyageCanary,
      "pa-Xk3vQ9mZt2LbR8wYc5NdH7jFp4GsA1eUo6TiK0qVyB",
      "pa-abcdefghijklmnop_qrstuvwxyz0123",
      "pa-0123456789abcdeF"
    )
    for v <- shapes do
      val r = run(overrides = Map("models.generationModelId" -> v))
      assert(codes(r) == Set(ValidationCode.InvalidValue), v)
      assert(paths(r) == Set("models.generationModelId"), v)
      assert(!errorText(r).contains(v), v)
    // below the 16-char minimum, or glued to a preceding letter or digit, it is not the shape
    for v <- List("pa-ABCDEFGHIJKLMNO", "xpa-ABCDEFGHIJKLMNOPQ") do
      assert(ok(Map("models.generationModelId" -> v)).generationModelId == v)
  }

  test("an endpoint is required only when its provider is selected") {
    // a defaults layer without the two endpoint keys
    val noEndpoints = ujson.read(shipped)
    noEndpoints("values").obj.remove(embedKey)
    noEndpoints("values").obj.remove(genKey)
    def runWithout(overrides: Map[String, String]) =
      ConfigLoader
        .resolve(ujson.write(noEndpoints), Some(fileJson(required)), Map.empty, overrides)
        .flatMap(ConfigLoader.modelClients)
    val bedrock =
      Map("models.embeddingProvider" -> "bedrock", "models.generationProvider" -> "bedrock")
    val s = runWithout(bedrock).fold(es => fail(es.toString), identity)
    assert(s.embeddingEndpoint.isEmpty && s.generationEndpoint.isEmpty)
    // voyage or anthropic selected: the missing endpoint fails closed, naming key and env var
    val v = runWithout(Map("models.generationProvider" -> "bedrock"))
    assert(codes(v) == Set(ValidationCode.MissingRequired), v)
    assert(paths(v) == Set(embedKey), v)
    assert(errorText(v).contains("SCHOLARCHAIN_EMBEDDING_ENDPOINT"))
    val a = runWithout(Map("models.embeddingProvider" -> "bedrock"))
    assert(codes(a) == Set(ValidationCode.MissingRequired), a)
    assert(paths(a) == Set(genKey), a)
    assert(errorText(a).contains("SCHOLARCHAIN_GENERATION_ENDPOINT"))
  }

  test("there is no config key for an API key value") {
    assert(!ConfigKeys.all.exists(c => c.name.toLowerCase.endsWith("apikey")))
    assert(
      !ConfigKeys.all.exists(c =>
        c.envVar.endsWith("_API_KEY") || c.envVar == "VOYAGE_API_KEY" ||
          c.envVar == "ANTHROPIC_API_KEY"
      )
    )
  }
