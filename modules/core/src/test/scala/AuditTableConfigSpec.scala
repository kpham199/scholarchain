package scholarchain.core

import org.scalatest.funsuite.AnyFunSuite

/** Audit table config contract (Phase 13b): `storage.table.audit` and `storage.ttl.auditSeconds`.
  * Every table name is a dummy `example-` value.
  */
class AuditTableConfigSpec extends AnyFunSuite:

  /** The real shipped defaults resource (the approved TTL default lives there, not in code). */
  private val shipped: String =
    val src = scala.io.Source.fromResource("scholarchain-defaults.json")(using scala.io.Codec.UTF8)
    try src.mkString
    finally src.close()

  private val tableKey = "storage.table.audit"
  private val ttlKey   = "storage.ttl.auditSeconds"

  private def fileJson(m: Map[String, String]): String =
    ujson.write(
      ujson.Obj(
        "configVersion" -> 1,
        "values"        -> ujson.Obj.from(m.map((k, v) => k -> ujson.Str(v)))
      )
    )

  private def run(
      file: Map[String, String] = Map(tableKey -> "example-audit"),
      env: Map[String, String] = Map.empty,
      overrides: Map[String, String] = Map.empty
  ): Either[List[ValidationError], AuditTableSettings] =
    ConfigLoader
      .resolve(shipped, Some(fileJson(file)), env, overrides)
      .flatMap(ConfigLoader.auditTable)

  private def codes[A](r: Either[List[ValidationError], A]): Set[ValidationCode] =
    r.left.getOrElse(Nil).map(_.code).toSet

  private def paths[A](r: Either[List[ValidationError], A]): Set[String] =
    r.left.getOrElse(Nil).map(_.path).toSet

  private def rejected(overrides: Map[String, String], key: String): Unit =
    val r = run(overrides = overrides)
    assert(codes(r) == Set(ValidationCode.InvalidValue), s"$overrides gave $r")
    assert(paths(r) == Set(key), s"$overrides gave $r")

  test("the keys exist with the requested names and env vars") {
    assert(ConfigKeys.byName(tableKey).envVar == "SCHOLARCHAIN_DYNAMO_TABLE_AUDIT")
    assert(ConfigKeys.byName(ttlKey).envVar == "SCHOLARCHAIN_DYNAMO_TTL_AUDIT_SECONDS")
  }

  test("the TTL defaults to 2592000 seconds (30 days) from the shipped defaults file") {
    assert(AuditTableSettings.DefaultTtlSeconds == 2592000)
    assert(AuditTableSettings.DefaultTtlSeconds == 30 * 24 * 60 * 60)
    assert(run() == Right(AuditTableSettings("example-audit", 2592000)))
    val cfg = ConfigLoader
      .resolve(shipped, Some(fileJson(Map(tableKey -> "example-audit"))), Map.empty, Map.empty)
      .fold(es => fail(es.toString), identity)
    assert(cfg.origins(ttlKey) == ConfigLayer.Defaults)
  }

  test("each key round-trips through file, env var and override layers") {
    val values   = Map(tableKey -> "example-audit-2", ttlKey -> "77")
    val env      = values.map((k, v) => ConfigKeys.byName(k).envVar -> v)
    val expected = Right(AuditTableSettings("example-audit-2", 77))
    assert(run(file = values) == expected)
    assert(run(file = Map.empty, env = env) == expected)
    assert(run(file = Map.empty, overrides = values) == expected)
  }

  test("the table name is required: no shipped or code default") {
    val r = run(file = Map.empty)
    assert(codes(r) == Set(ValidationCode.MissingRequired))
    assert(paths(r) == Set(tableKey))
    assert(r.left.toOption.get.exists(_.message.contains("SCHOLARCHAIN_DYNAMO_TABLE_AUDIT")))
  }

  test("a TTL that is not a positive integer is rejected") {
    List("0", "-1", "-2592000").foreach(v => rejected(Map(ttlKey -> v), ttlKey))
    List("x", "1.5", "2592000000").foreach(v => rejected(Map(ttlKey -> v), ttlKey))
    assert(run(overrides = Map(ttlKey -> "1")) == Right(AuditTableSettings("example-audit", 1)))
  }

  test("a bad table name is rejected, and the boundaries of the name rule are accepted") {
    val badNames = List("ab", "has space", "bad/slash", "a" * 256)
    for v <- badNames do rejected(Map(tableKey -> v), tableKey)
    for v <- List("abc", "Example_Audit.v1-2", "a" * 255) do
      assert(run(overrides = Map(tableKey -> v)).map(_.tableName) == Right(v), v)
  }

  test("the audit table name must differ from every other table name that is set") {
    val others = List(
      "storage.table.runLedger",
      "storage.table.entityLinkCache",
      "storage.table.querySession",
      "storage.table.evidenceBundle",
      "storage.table.artifactRegistry"
    )
    for other <- others do
      rejected(Map(tableKey -> "example-shared", other -> "example-shared"), tableKey)
      assert(run(overrides = Map(other -> "example-other")).isRight, other)
  }

  test("auditTable reads no other key, and the storage reader is unaffected by the audit keys") {
    val foreignBad = Map(
      "aws.region"                      -> "nowhere",
      "storage.neptunePort"             -> "0",
      "storage.ttl.querySessionSeconds" -> "0",
      "limits.maxModelCalls"            -> "0"
    )
    assert(run(overrides = foreignBad) == Right(AuditTableSettings("example-audit", 2592000)))
    // invalid audit values do not reach any existing reader
    val cfg = ConfigLoader
      .resolve(shipped, None, Map.empty, Map(tableKey -> "x", ttlKey -> "0"))
      .fold(es => fail(es.toString), identity)
    assert(ConfigLoader.hadoop(cfg).left.getOrElse(Nil).forall(e => !e.path.contains("audit")))
    assert(ConfigLoader.storage(cfg).left.getOrElse(Nil).forall(e => !e.path.contains("audit")))
  }

  test("a credential-shaped audit value is rejected and never echoed") {
    val fake = "AKIA" + "ABCDEFGHIJKLMNOP"
    val r    = run(overrides = Map(tableKey -> fake))
    assert(codes(r) == Set(ValidationCode.InvalidValue))
    assert(!r.left.toOption.get.toString.contains(fake))
  }
