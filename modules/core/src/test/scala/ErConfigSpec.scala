package scholarchain.core

import org.scalatest.funsuite.AnyFunSuite

/** Entity resolution config contract. Numeric values here are dummy test values, not the
  * PROVISIONAL proposals documented next to the keys in [[ConfigKeys.all]] (those are not code
  * defaults).
  */
class ErConfigSpec extends AnyFunSuite:

  private val shipped: String =
    val src = scala.io.Source.fromResource("scholarchain-defaults.json")(using scala.io.Codec.UTF8)
    try src.mkString
    finally src.close()

  private val erFull: Map[String, String] = Map(
    "match.autoAcceptThreshold"       -> "0.8",
    "match.reviewThreshold"           -> "0.5",
    "match.weight.nameSimilarity"     -> "1",
    "match.weight.fullNameEqual"      -> "2",
    "match.weight.sharedCoauthors"    -> "3",
    "match.weight.coauthorJaccard"    -> "4",
    "match.weight.titleTokenJaccard"  -> "5",
    "match.weight.yearProximity"      -> "6",
    "match.weight.sameVenue"          -> "7",
    "match.weight.affiliationJaccard" -> "8",
    "match.sharedCoauthorSaturation"  -> "4",
    "match.yearDecayYears"            -> "9",
    "match.work.autoAcceptThreshold"  -> "0.7",
    "match.work.reviewThreshold"      -> "0.4",
    "match.work.weight.title"         -> "0.1",
    "match.work.weight.year"          -> "0.2",
    "match.work.weight.firstAuthor"   -> "0.3",
    "match.work.weight.authorOverlap" -> "0.4",
    "match.work.maxDoiGroupYearDelta" -> "2",
    "match.adjudication.enabled"      -> "true",
    "match.adjudication.bandLow"      -> "0.55",
    "match.adjudication.bandHigh"     -> "0.75",
    "match.adjudication.maxPerRun"    -> "7",
    "match.adjudication.modelVersion" -> "none, fake adjudicator only"
  )

  private def fileJson(m: Map[String, String]): String =
    ujson.write(
      ujson.Obj(
        "configVersion" -> 1,
        "values"        -> ujson.Obj.from(m.map((k, v) => k -> ujson.Str(v)))
      )
    )

  private def resolved(
      file: Option[String] = None,
      env: Map[String, String] = Map.empty,
      overrides: Map[String, String] = Map.empty
  ) =
    ConfigLoader.resolve(shipped, file, env, overrides).fold(es => fail(es.toString), identity)

  private def codes[A](r: Either[List[ValidationError], A]): Set[ValidationCode] =
    r.left.getOrElse(Nil).map(_.code).toSet

  private def er(overrides: Map[String, String] = Map.empty, base: Map[String, String] = erFull) =
    ConfigLoader.entityResolution(resolved(Some(fileJson(base)), overrides = overrides))

  test("entityResolution loads every value, with label defaults from the shipped file") {
    val s = er().fold(es => fail(es.toString), identity)
    assert(s.autoAcceptThreshold == 0.8 && s.reviewThreshold == 0.5 && s.policyVersion == "v1")
    assert(s.mention.nameSimilarity == 1.0 && s.mention.affiliationJaccard == 8.0)
    assert(s.mention.all.size == 8)
    assert(s.sharedCoauthorSaturation == 4 && s.yearDecayYears == 9)
    assert(s.work == WorkMatchSettings(0.7, 0.4, 0.1, 0.2, 0.3, 0.4, 2))
    assert(
      s.adjudication == AdjudicationSettings(
        true,
        0.55,
        0.75,
        7,
        "adj-prompt-v1",
        "none, fake adjudicator only"
      )
    )
  }

  test("precedence: file < env var < override, for numbers, booleans and labels") {
    val env = Map(
      "SCHOLARCHAIN_MATCH_WEIGHT_SAME_VENUE"           -> "0.5",
      "SCHOLARCHAIN_MATCH_ADJUDICATION_ENABLED"        -> "false",
      "SCHOLARCHAIN_MATCH_ADJUDICATION_PROMPT_VERSION" -> "adj-prompt-v2"
    )
    val s = ConfigLoader
      .entityResolution(
        resolved(Some(fileJson(erFull)), env, Map("match.work.weight.year" -> "0.9"))
      )
      .fold(es => fail(es.toString), identity)
    assert(s.mention.sameVenue == 0.5)
    assert(!s.adjudication.enabled)
    assert(s.adjudication.promptVersion == "adj-prompt-v2")
    assert(s.work.weightYear == 0.9)
  }

  test("env vars alone supply every required value; the model label survives commas and spaces") {
    val env = erFull.map((k, v) => ConfigKeys.byName(k).envVar -> v)
    val s   =
      ConfigLoader.entityResolution(resolved(env = env)).fold(es => fail(es.toString), identity)
    assert(s.adjudication.modelVersion == "none, fake adjudicator only")
  }

  test("JSON booleans and numbers in the file are accepted") {
    val json =
      """{"configVersion":1,"values":{"match.adjudication.enabled":true,"match.adjudication.maxPerRun":5}}"""
    val r = resolved(Some(json))
    assert(r.values("match.adjudication.enabled") == "true")
    assert(r.values("match.adjudication.maxPerRun") == "5")
  }

  test("only label keys are shipped as defaults; all numeric ER values are required") {
    val r    = ConfigLoader.entityResolution(resolved())
    val errs = r.left.getOrElse(Nil)
    assert(codes(r) == Set(ValidationCode.MissingRequired))
    // 24 required keys: everything except match.policyVersion and match.adjudication.promptVersion
    assert(errs.size == 24)
    assert(errs.map(_.path).toSet == erFull.keySet)
    assert(
      errs.exists(e =>
        e.path == "match.adjudication.modelVersion" &&
          e.message.contains("SCHOLARCHAIN_MATCH_ADJUDICATION_MODEL_VERSION")
      )
    )
    assert(
      errs.exists(e =>
        e.path == "match.weight.sharedCoauthors" &&
          e.message.contains("SCHOLARCHAIN_MATCH_WEIGHT_SHARED_COAUTHORS")
      )
    )
    erFull.keys.foreach { k =>
      val partial = ConfigLoader.entityResolution(resolved(Some(fileJson(erFull - k))))
      assert(partial.left.exists(_.map(_.path) == List(k)), k)
    }
  }

  test(
    "entityResolution needs no graph, bridge, deployment or hadoop keys; other loaders unchanged"
  ) {
    assert(er().isRight)
    assert(ConfigLoader.policy(resolved(Some(fileJson(erFull)))).isLeft) // still needs graph/bridge
    assert(ConfigLoader.hadoop(resolved(Some(fileJson(erFull)))).isLeft)
    assert(ConfigLoader.deployment(resolved(Some(fileJson(erFull)))).isLeft)
  }

  test("invalid numbers, booleans and non-numbers are rejected") {
    assert(codes(er(Map("match.weight.sameVenue" -> "many"))) == Set(ValidationCode.InvalidValue))
    assert(codes(er(Map("match.weight.sameVenue" -> "NaN"))) == Set(ValidationCode.InvalidValue))
    assert(
      codes(er(Map("match.weight.sameVenue" -> "Infinity"))) == Set(ValidationCode.InvalidValue)
    )
    assert(codes(er(Map("match.weight.sameVenue" -> "-0.1"))) == Set(ValidationCode.InvalidValue))
    assert(codes(er(Map("match.work.weight.year" -> "-1"))) == Set(ValidationCode.InvalidValue))
    assert(
      codes(er(Map("match.adjudication.enabled" -> "yes"))) == Set(ValidationCode.InvalidValue)
    )
    assert(
      codes(er(Map("match.sharedCoauthorSaturation" -> "1.5"))) == Set(ValidationCode.InvalidValue)
    )
    assert(
      codes(er(Map("match.adjudication.maxPerRun" -> "x"))) == Set(ValidationCode.InvalidValue)
    )
  }

  test("each weight group needs a positive sum") {
    val zeroM = erFull ++ erFull.keys.filter(_.startsWith("match.weight.")).map(_ -> "0")
    val zeroW = erFull ++ erFull.keys.filter(_.startsWith("match.work.weight.")).map(_ -> "0")
    assert(er(base = zeroM).left.exists(_.map(_.path) == List("match.weight")))
    assert(er(base = zeroW).left.exists(_.map(_.path) == List("match.work.weight")))
    // one zero weight is fine
    assert(er(Map("match.weight.sameVenue" -> "0")).isRight)
  }

  test("thresholds: range, review <= autoAccept for both researcher and work") {
    assert(codes(er(Map("match.reviewThreshold" -> "0.9"))).contains(ValidationCode.InvalidValue))
    assert(
      codes(er(Map("match.autoAcceptThreshold" -> "1.5")))
        .contains(ValidationCode.ConfidenceOutOfRange)
    )
    assert(
      codes(er(Map("match.autoAcceptThreshold" -> "NaN")))
        .contains(ValidationCode.ConfidenceOutOfRange)
    )
    assert(
      er(Map("match.work.reviewThreshold" -> "0.8")).left
        .exists(_.exists(_.path == "match.work.reviewThreshold"))
    )
    assert(
      codes(er(Map("match.work.autoAcceptThreshold" -> "-0.1"))).contains(
        ValidationCode.ConfidenceOutOfRange
      )
    )
    assert(er(Map("match.work.reviewThreshold" -> "0.7")).isRight) // equal is allowed
  }

  test("adjudication band: reviewThreshold <= bandLow <= bandHigh <= autoAcceptThreshold") {
    def path(k: String, v: String) = er(Map(k -> v)).left.getOrElse(Nil).map(_.path)
    assert(path("match.adjudication.bandLow", "0.4") == List("match.adjudication.bandLow"))
    assert(path("match.adjudication.bandHigh", "0.9") == List("match.adjudication.bandHigh"))
    assert(path("match.adjudication.bandLow", "0.76") == List("match.adjudication.bandHigh"))
    assert(
      er(Map("match.adjudication.bandLow" -> "0.5", "match.adjudication.bandHigh" -> "0.8")).isRight
    )
    assert(
      er(Map("match.adjudication.bandLow" -> "0.6", "match.adjudication.bandHigh" -> "0.6")).isRight
    )
    assert(
      codes(er(Map("match.adjudication.bandHigh" -> "1.5")))
        .contains(ValidationCode.ConfidenceOutOfRange)
    )
  }

  test("integer bounds: saturation >= 1, decay >= 1, maxDoiGroupYearDelta >= 0, maxPerRun >= 0") {
    assert(
      codes(er(Map("match.sharedCoauthorSaturation" -> "0"))) == Set(ValidationCode.InvalidValue)
    )
    assert(er(Map("match.sharedCoauthorSaturation" -> "1")).isRight)
    assert(codes(er(Map("match.yearDecayYears" -> "0"))) == Set(ValidationCode.InvalidValue))
    assert(er(Map("match.yearDecayYears" -> "1")).isRight)
    assert(
      codes(er(Map("match.work.maxDoiGroupYearDelta" -> "-1"))) == Set(ValidationCode.InvalidValue)
    )
    assert(er(Map("match.work.maxDoiGroupYearDelta" -> "0")).isRight)
    assert(
      codes(er(Map("match.adjudication.maxPerRun" -> "-1"))) == Set(ValidationCode.InvalidValue)
    )
    assert(er(Map("match.adjudication.maxPerRun" -> "0")).isRight)
  }

  test("labels: policy and prompt versions are tokens; the model label is bounded text") {
    assert(codes(er(Map("match.policyVersion" -> "v 1"))) == Set(ValidationCode.MalformedId))
    assert(
      codes(er(Map("match.adjudication.promptVersion" -> "a b"))) == Set(ValidationCode.MalformedId)
    )
    assert(
      codes(er(Map("match.adjudication.modelVersion" -> "  "))) == Set(
        ValidationCode.MissingRequired
      )
    )
    assert(
      codes(er(Map("match.adjudication.modelVersion" -> "x" * 129))) == Set(
        ValidationCode.InvalidValue
      )
    )
    assert(er(Map("match.adjudication.modelVersion" -> "model, v1 (test)")).isRight)
  }

  test("unknown match keys are rejected in every layer") {
    List("match.weight.typo", "match.adjudication.model", "match.work.weight").foreach { k =>
      assert(
        codes(ConfigLoader.resolve(shipped, None, Map.empty, Map(k -> "1"))) ==
          Set(ValidationCode.UnknownConfigKey)
      )
      assert(
        codes(
          ConfigLoader.resolve(
            shipped,
            Some(s"""{"configVersion":1,"values":{"$k":1}}"""),
            Map.empty,
            Map.empty
          )
        ) == Set(ValidationCode.UnknownConfigKey)
      )
    }
  }

  test("new keys: SCHOLARCHAIN_MATCH_ prefix, unique, and the documented names") {
    val erKeys = ConfigKeys.all.filter(_.name.startsWith("match."))
    assert(erKeys.size == 24 + 2) // 24 required values, 2 label keys
    assert(erKeys.forall(_.envVar.startsWith("SCHOLARCHAIN_MATCH_")))
    assert(ConfigKeys.all.map(_.envVar).distinct.size == ConfigKeys.all.size)
    assert(ConfigKeys.all.map(_.name).distinct.size == ConfigKeys.all.size)
    // existing keys are not renamed
    assert(
      ConfigKeys.byName("match.autoAcceptThreshold").envVar == "SCHOLARCHAIN_MATCH_AUTO_ACCEPT"
    )
    assert(ConfigKeys.byName("match.reviewThreshold").envVar == "SCHOLARCHAIN_MATCH_REVIEW")
    assert(ConfigKeys.byName("match.policyVersion").envVar == "SCHOLARCHAIN_MATCH_POLICY_VERSION")
    assert(
      ConfigKeys.byName("match.work.maxDoiGroupYearDelta").envVar ==
        "SCHOLARCHAIN_MATCH_WORK_MAX_DOI_YEAR_DELTA"
    )
    assert(
      ConfigKeys.byName("match.weight.titleTokenJaccard").envVar ==
        "SCHOLARCHAIN_MATCH_WEIGHT_TITLE_JACCARD"
    )
  }

  test("credential-shaped values are rejected for the model label too") {
    val fake = "AKIA" + "ABCDEFGHIJKLMNOP"
    assert(
      codes(
        ConfigLoader.resolve(
          shipped,
          None,
          Map.empty,
          Map("match.adjudication.modelVersion" -> fake)
        )
      ) == Set(ValidationCode.InvalidValue)
    )
  }
