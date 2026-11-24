package scholarchain.adversarial.p11adv

import org.scalatest.funsuite.AnyFunSuite
import scholarchain.adversarial.ragadv.CollabAdv
import scholarchain.adversarial.ragadv.CollabAdv.{breadthPlan, fixed, ScriptedLlm}
import scholarchain.core.*
import scholarchain.rag.*
import scholarchain.services.*
import scholarchain.storage.StorageFixtures

/** Phase 11 (test-engineer), category 21: configuration omissions.
  *
  * Threat: a required setting missing, blank or whitespace-only in some layer is silently replaced
  * by a default, by an empty string, or by a value from another layer; or a refusal message echoes
  * a value (which may be a misplaced secret). Contracts: core `ConfigLoader` (required values have
  * no code defaults; blank env vars count as unset), services `ServiceSettings.fromEnv` (never
  * silently defaulted), rag `GraphRunContext.fromManifest` (a missing value refuses the context)
  * and `RuntimeConfig` (an invalid config refuses the runtime). All values are dummies.
  */
class AdversarialP11ConfigSpec extends AnyFunSuite:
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

  private def resolved(
      file: Option[String] = None,
      env: Map[String, String] = Map.empty,
      overrides: Map[String, String] = Map.empty
  ): ResolvedConfig =
    ConfigLoader.resolve(defaults, file, env, overrides).fold(es => fail(es.toString), identity)

  test(
    "core: each required key blank or whitespace in the file fails closed, naming key and env var"
  ) {
    for
      k     <- full.keys.toList.sorted
      blank <- List("", "   ", "\t")
    do
      val r    = ConfigLoader.settings(resolved(Some(fileJson(full + (k -> blank)))))
      val errs = r.left.getOrElse(fail(s"$k=${blank.length} blanks was accepted: $r"))
      assert(
        errs.map(e => (e.path, e.code)) == List((k, ValidationCode.MissingRequired)),
        s"$k: $errs"
      )
      assert(errs.head.message.contains(ConfigKeys.byName(k).envVar), errs)
  }

  test("core: each required key removed alone gives exactly one MissingRequired for that key") {
    full.keys.toList.sorted.foreach { k =>
      val r = ConfigLoader.settings(resolved(Some(fileJson(full - k))))
      assert(
        r.left.toOption.map(_.map(e => (e.path, e.code))) ==
          Some(List((k, ValidationCode.MissingRequired))),
        s"$k: $r"
      )
    }
  }

  test("core: a blank env var keeps the file value; a blank override is refused, never a default") {
    val k  = "storage.dataBucket"
    val r1 = resolved(Some(fileJson(full)), env = envOf(Map(k -> "  ")))
    assert(r1.values(k) == "example-data-bucket")
    assert(r1.origins(k) == ConfigLayer.EnvironmentFile)
    assert(ConfigLoader.settings(r1).isRight)
    val r2 = ConfigLoader.settings(resolved(Some(fileJson(full)), overrides = Map(k -> "  ")))
    assert(
      r2.left.toOption.map(_.map(e => (e.path, e.code))) == Some(
        List((k, ValidationCode.MissingRequired))
      )
    )
  }

  test("core: a blank optional secret NAME is never accepted as a configured secret name") {
    val k     = "secrets.llmSecretName"
    val cases = List(
      "file ''"       -> resolved(Some(fileJson(full + (k -> "")))),
      "override '  '" -> resolved(Some(fileJson(full)), overrides = Map(k -> "  ")),
      "env var '   '" -> resolved(Some(fileJson(full)), env = envOf(Map(k -> "   ")))
    )
    // D1 fix (domain-engineer): blank counts as unset in every layer, exactly like a blank env var
    for (label, cfg) <- cases do
      assert(ConfigLoader.deployment(cfg).map(_.llmSecretName) == Right(None), label)
    // control: a real NAME is kept verbatim from the file and from an override
    assert(
      ConfigLoader
        .deployment(resolved(Some(fileJson(full + (k -> "scholarchain/llm")))))
        .map(_.llmSecretName) == Right(Some("scholarchain/llm"))
    )
    assert(
      ConfigLoader
        .deployment(resolved(Some(fileJson(full)), overrides = Map(k -> "other/llm")))
        .map(_.llmSecretName) == Right(Some("other/llm"))
    )
  }

  // ---------------------------------------------------------------- services
  test("services: every SCHOLARCHAIN_SERVICES_* variable set blank is refused, never defaulted") {
    assert(ServiceSettings.envNames.size >= 30)
    // control: fromEnv is not refusing everything; the full default environment round-trips
    assert(
      ServiceSettings.fromEnv(ServiceSettings.toEnv(ServiceSettings()).get) == Right(
        ServiceSettings()
      )
    )
    for
      n     <- ServiceSettings.envNames
      blank <- List("", "  ")
    do assert(ServiceSettings.fromEnv(Map(n -> blank).get).isLeft, s"$n='$blank' was accepted")
  }

  test("services: a refusal never echoes the supplied value (it may be a misplaced secret)") {
    val marker = "Leak-Marker-q9Z value"
    ServiceSettings.envNames.foreach { n =>
      val r = ServiceSettings.fromEnv(Map(n -> marker).get)
      assert(r.isLeft, s"$n accepted '$marker'")
      r.left.foreach(es => assert(!es.mkString.contains("Leak-Marker"), s"$n: $es"))
    }
  }

  // ---------------------------------------------------------------- rag
  private val goodParams = Map(
    "graph.policyVersion"  -> "v1",
    "bridge.policyVersion" -> "v1",
    "graph.windows"        -> "2018-2019,2020-2021"
  )

  private def manifest(params: Map[String, String]): LoadManifest =
    import StorageFixtures.*
    val m = StorageFixtures.manifest(
      LoadTarget.Neptune,
      runId("p11-ctx"),
      neptuneTables(neptuneRows())
    )
    m.copy(
      provenance = m.provenance.copy(parameters = StringMap(params)),
      tables = m.tables :+ m.tables.head.copy(table = "researcher_metrics", schemaVersion = 1)
    )

  test("rag: positive control: a complete neptune manifest gives the graph run context") {
    val c = GraphRunContext.fromManifest(manifest(goodParams)).fold(e => fail(e.toString), identity)
    assert(c.windows == List("2018-2019", "2020-2021"))
    assert(c.defaultWindow == "2020-2021") // equal widths: the latest wins
    assert(c.graphPolicyVersion == "v1" && c.bridgePolicyVersion == "v1")
  }

  test("rag: each missing or blank manifest parameter refuses the context, naming the parameter") {
    for
      k <- goodParams.keys.toList.sorted
      m <- List(goodParams - k, goodParams + (k -> ""), goodParams + (k -> "   "))
    do
      assert(
        GraphRunContext.fromManifest(manifest(m)) == Left(
          List(s"manifest parameter $k is missing")
        ),
        s"$k: $m"
      )
  }

  test("rag: windows that are only separators, or malformed, refuse the context") {
    val empty = GraphRunContext.fromManifest(manifest(goodParams + ("graph.windows" -> " , ,")))
    assert(empty.left.toOption.exists(_.contains("no windows")), empty)
    val bad = GraphRunContext.fromManifest(
      manifest(goodParams + ("graph.windows" -> "2020-2021,20x0-2021"))
    )
    // refused for the malformed label itself, not for some other reason
    assert(bad == Left(List("expected <startYear>-<endYear>, got 20x0-2021")), bad)
  }

  test("rag: wrong target, missing metrics table and bad input provenance refuse the context") {
    val m = manifest(goodParams)
    assert(
      GraphRunContext
        .fromManifest(m.copy(target = LoadTarget.S3Vectors))
        .left
        .toOption
        .exists(
          _.exists(_.startsWith("expected a neptune manifest"))
        )
    )
    assert(
      GraphRunContext.fromManifest(
        m.copy(tables = m.tables.filterNot(_.table == "researcher_metrics"))
      ) ==
        Left(List("manifest has no researcher_metrics table"))
    )
    val noCommit = m.copy(provenance = m.provenance.copy(codeVersion = ""))
    assert(
      GraphRunContext.fromManifest(noCommit).left.toOption.exists(_.exists(_.startsWith("input."))),
      GraphRunContext.fromManifest(noCommit)
    )
  }

  test(
    "rag: a blank model ID, a non-commit code version or a context without windows refuse the runtime"
  ) {
    assert(RuntimeModels("example-generation-model").errors.isEmpty)
    List("", "   ", "model\nid").foreach(m => assert(RuntimeModels(m).errors.nonEmpty, m))
    val s   = CollabAdv.settings(50)
    val llm = ScriptedLlm(fixed(breadthPlan))
    def build(models: RuntimeModels, run: GraphRunContext, cv: String): Unit =
      val reader = scholarchain.storage.ReadOnlyGraphReader(
        CollabAdv.AdvNeptune(),
        s.neptune,
        scholarchain.storage.Retry(s.retry, _ => (), () => 0.0)
      )
      CollaborationRuntime(
        RuntimeDeps(
          llm,
          reader,
          CollabAdv.AdvDirectory(),
          CollabAdv.AdvSemantic(),
          CollabAdv.MemoryAudit(),
          CollabAdv.FakeClock()
        ),
        RuntimeConfig.fromSettings(models, RagLimits.default, run, s.neptune, cv)
      )
      ()
    build(CollabAdv.models, CollabAdv.graphRun, CollabAdv.codeVersion) // control: builds
    // each refusal must be for the named reason, not some unrelated failure
    def refused(why: String)(f: => Unit): Unit =
      val e = intercept[IllegalArgumentException](f)
      assert(e.getMessage.contains("invalid runtime config") && e.getMessage.contains(why), e)
    refused("must be 1..512 chars without whitespace or control")(
      build(RuntimeModels(""), CollabAdv.graphRun, CollabAdv.codeVersion)
    )
    refused("codeVersion must be a git commit")(build(CollabAdv.models, CollabAdv.graphRun, ""))
    refused("codeVersion must be a git commit")(build(CollabAdv.models, CollabAdv.graphRun, "HEAD"))
    refused("no windows")(
      build(CollabAdv.models, CollabAdv.graphRun.copy(windows = Nil), CollabAdv.codeVersion)
    )
    refused("must not be blank")(
      build(
        CollabAdv.models,
        CollabAdv.graphRun.copy(graphPolicyVersion = " "),
        CollabAdv.codeVersion
      )
    )
    assert(llm.requests.isEmpty)
  }
