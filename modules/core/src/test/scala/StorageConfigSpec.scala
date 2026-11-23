package scholarchain.core

import org.scalatest.funsuite.AnyFunSuite

/** Storage config contract (Phase 7): the keys storage loaders need. Every value is an obvious
  * dummy: `.invalid` hosts, the documentation account 123456789012, `example-` buckets and tables.
  * None is a real bucket, endpoint, account, role or secret.
  */
class StorageConfigSpec extends AnyFunSuite:

  private val defaults =
    """{"configVersion":1,"values":{"graph.policyVersion":"v1","match.policyVersion":"v1","bridge.policyVersion":"v1","hadoop.policyVersion":"v1"}}"""

  /** The pre-Phase-7 deployment keys (same shape as ConfigContractSpec.full). */
  private val existing: Map[String, String] = Map(
    "aws.region"                 -> "us-east-1",
    "storage.dataBucket"         -> "example-data-bucket",
    "storage.vectorBucket"       -> "example-vector-bucket",
    "storage.vectorIndex"        -> "example-index",
    "storage.neptuneEndpoint"    -> "writer.neptune.example.invalid",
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

  private val dummyRole = "arn:aws:iam::123456789012:role/example-neptune-loader"

  /** Every Phase 7 storage key, with dummy values. */
  private val newKeys: Map[String, String] = Map(
    "storage.prefix.raw"                            -> "raw/",
    "storage.prefix.curated"                        -> "curated/",
    "storage.prefix.graph"                          -> "graph/",
    "storage.prefix.semanticContext"                -> "semantic-context/",
    "storage.prefix.reports"                        -> "reports/",
    "storage.prefix.logs"                           -> "logs/",
    "storage.prefix.bulkLoadStaging"                -> "staging/neptune-bulk-load/",
    "storage.neptuneReaderEndpoint"                 -> "reader.neptune.example.invalid",
    "storage.neptunePort"                           -> "8182",
    "storage.neptuneLoaderRoleArn"                  -> dummyRole,
    "storage.neptuneQueryTimeoutMs"                 -> "11000",
    "storage.neptuneResultRowLimit"                 -> "12",
    "storage.table.runLedger"                       -> "example-run-ledger",
    "storage.table.entityLinkCache"                 -> "example-entity-link-cache",
    "storage.table.querySession"                    -> "example-query-session",
    "storage.table.evidenceBundle"                  -> "example-evidence-bundle",
    "storage.table.artifactRegistry"                -> "example-artifact-registry",
    "storage.ttl.querySessionSeconds"               -> "13",
    "storage.vectorIndexes.researcherProfile"       -> "researcher-profile-v1",
    "storage.vectorIndexes.collaborationCommunity"  -> "collaboration-community-v1",
    "storage.vectorIndexes.paperAbstract"           -> "paper-abstract-v1",
    "storage.vectorIndexes.collaborationPath"       -> "collaboration-path-v1",
    "storage.vectorIndexes.topicInstitutionSummary" -> "topic-institution-summary-v1",
    "storage.vectorWriteBatchSize"                  -> "14",
    "storage.retry.maxAttempts"                     -> "5",
    "storage.retry.baseBackoffMs"                   -> "16"
  )

  private val full = existing ++ newKeys

  private val numericNewKeys = List(
    "storage.neptunePort",
    "storage.neptuneQueryTimeoutMs",
    "storage.neptuneResultRowLimit",
    "storage.ttl.querySessionSeconds",
    "storage.vectorWriteBatchSize",
    "storage.retry.maxAttempts",
    "storage.retry.baseBackoffMs"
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

  private def paths[A](r: Either[List[ValidationError], A]): Set[String] =
    r.left.getOrElse(Nil).map(_.path).toSet

  private def resolved(
      file: Option[String] = None,
      env: Map[String, String] = Map.empty,
      overrides: Map[String, String] = Map.empty
  ) =
    ConfigLoader.resolve(defaults, file, env, overrides).fold(es => fail(es.toString), identity)

  private def storageWith(k: String, v: String) =
    ConfigLoader.storage(resolved(Some(fileJson(full)), overrides = Map(k -> v)))

  private def storageOk(r: Either[List[ValidationError], StorageSettings]) =
    r.fold(es => fail(es.toString), identity)

  test("storage: every new key resolves into typed StorageSettings") {
    val s = storageOk(ConfigLoader.storage(resolved(Some(fileJson(full)))))
    assert(s.awsRegion == "us-east-1" && s.awsAccountId.isEmpty)
    assert(
      s.s3 == S3Layout(
        "example-data-bucket",
        "raw/",
        "curated/",
        "graph/",
        "semantic-context/",
        "reports/",
        "logs/",
        "staging/neptune-bulk-load/"
      )
    )
    assert(
      s.neptune == NeptuneSettings(
        "writer.neptune.example.invalid",
        "reader.neptune.example.invalid",
        8182,
        dummyRole,
        11000,
        12
      )
    )
    assert(
      s.dynamo == DynamoTables(
        "example-run-ledger",
        "example-entity-link-cache",
        "example-query-session",
        "example-evidence-bundle",
        "example-artifact-registry",
        13
      )
    )
    assert(
      s.vectors == VectorSettings(
        "example-vector-bucket",
        VectorIndexes(
          "researcher-profile-v1",
          "collaboration-community-v1",
          "paper-abstract-v1",
          "collaboration-path-v1",
          "topic-institution-summary-v1"
        ),
        "example-embedding-model",
        1024,
        14
      )
    )
    assert(s.retry == RetrySettings(5, 16))
  }

  test("storage: env vars alone supply every value; overrides beat env vars") {
    val s = storageOk(ConfigLoader.storage(resolved(env = envOf(full))))
    assert(s.neptune.readerEndpoint == "reader.neptune.example.invalid")
    val s2 = storageOk(
      ConfigLoader.storage(
        resolved(env = envOf(full), overrides = Map("storage.vectorWriteBatchSize" -> "7"))
      )
    )
    assert(s2.vectors.writeBatchSize == 7)
    assert(
      ConfigKeys
        .byName("storage.neptuneLoaderRoleArn")
        .envVar == "SCHOLARCHAIN_NEPTUNE_LOADER_ROLE_ARN"
    )
    assert(
      ConfigKeys
        .byName("storage.neptuneReaderEndpoint")
        .envVar == "SCHOLARCHAIN_NEPTUNE_READER_ENDPOINT"
    )
    assert(
      ConfigKeys
        .byName("storage.prefix.bulkLoadStaging")
        .envVar == "SCHOLARCHAIN_S3_PREFIX_BULK_LOAD_STAGING"
    )
  }

  test("storage: numbers in files are accepted as text") {
    val json = fileJson(full -- numericNewKeys).dropRight(2) +
      numericNewKeys.map(k => s""","$k":${full(k)}""").mkString + "}}"
    val s = storageOk(ConfigLoader.storage(resolved(Some(json))))
    assert(s.neptune.port == 8182 && s.retry.maxAttempts == 5)
  }

  test("storage: each missing required key is rejected, naming the key and env var") {
    newKeys.keys.foreach { k =>
      val r = ConfigLoader.storage(resolved(Some(fileJson(full - k))))
      assert(codes(r) == Set(ValidationCode.MissingRequired), k)
      assert(r.left.exists(_.map(_.path) == List(k)), k)
      assert(r.left.exists(_.head.message.contains(ConfigKeys.byName(k).envVar)), k)
    }
    val none = ConfigLoader.storage(resolved())
    assert(codes(none) == Set(ValidationCode.MissingRequired))
    assert(newKeys.keySet.subsetOf(paths(none)))
    // a blank value counts as missing
    assert(
      codes(storageWith("storage.neptuneLoaderRoleArn", " ")) == Set(ValidationCode.MissingRequired)
    )
  }

  test("storage: a bad role ARN is rejected") {
    val bad = List(
      "not-an-arn",
      "arn:aws:iam::12345:role/x",
      "arn:aws:iam::123456789012:user/example",
      "arn:aws:s3:::example-bucket",
      "arn:aws:iam:us-east-1:123456789012:role/x",
      "arn:aws:iam::123456789012:role/",
      "arn:aws:iam::123456789012:role/has space"
    )
    bad.foreach { a =>
      val r = storageWith("storage.neptuneLoaderRoleArn", a)
      assert(codes(r) == Set(ValidationCode.InvalidValue), a)
      assert(paths(r) == Set("storage.neptuneLoaderRoleArn"), a)
    }
    // other partitions and role paths are accepted
    assert(
      storageWith(
        "storage.neptuneLoaderRoleArn",
        "arn:aws-us-gov:iam::123456789012:role/svc/x"
      ).isRight
    )
    // the ARN account must match aws.accountId when that is set
    val mismatch = ConfigLoader.storage(
      resolved(Some(fileJson(full + ("aws.accountId" -> "210987654321"))))
    )
    assert(paths(mismatch) == Set("storage.neptuneLoaderRoleArn"))
    val matching =
      ConfigLoader.storage(resolved(Some(fileJson(full + ("aws.accountId" -> "123456789012")))))
    assert(storageOk(matching).awsAccountId.contains("123456789012"))
  }

  test("storage: non-positive or non-integer numeric values are rejected") {
    (numericNewKeys :+ "models.embeddingDimensions").foreach { k =>
      List("0", "-3", "many", "1.5").foreach { v =>
        assert(codes(storageWith(k, v)) == Set(ValidationCode.InvalidValue), s"$k=$v")
      }
    }
    assert(
      codes(storageWith("storage.vectorWriteBatchSize", "0")) == Set(ValidationCode.InvalidValue)
    )
    assert(codes(storageWith("storage.neptunePort", "65536")) == Set(ValidationCode.InvalidValue))
    assert(storageWith("storage.neptunePort", "65535").isRight)
    assert(storageWith("storage.vectorWriteBatchSize", "1").isRight)
  }

  test("storage: secret-shaped values are rejected in every layer") {
    val fakeKey = "AKIA" + "ABCDEFGHIJKLMNOP"
    val pem     = "-----BEGIN RSA " + "PRIVATE KEY-----"
    List(
      "storage.neptuneLoaderRoleArn",
      "storage.neptuneReaderEndpoint",
      "storage.prefix.bulkLoadStaging"
    ).foreach { k =>
      List(fakeKey, pem).foreach { v =>
        assert(
          codes(
            ConfigLoader.resolve(defaults, Some(fileJson(Map(k -> v))), Map.empty, Map.empty)
          ) ==
            Set(ValidationCode.InvalidValue),
          k
        )
        assert(
          codes(ConfigLoader.resolve(defaults, None, envOf(Map(k -> v)), Map.empty)) ==
            Set(ValidationCode.InvalidValue),
          k
        )
        assert(
          codes(ConfigLoader.resolve(defaults, None, Map.empty, Map(k -> v))) ==
            Set(ValidationCode.InvalidValue),
          k
        )
      }
    }
  }

  test("storage: bad bucket names, hosts, prefixes, table and index names are rejected") {
    def rejected(k: String, v: String) =
      assert(paths(storageWith(k, v)) == Set(k), s"$k=$v")
    List("Upper-Case", "ab", "a..b", "-start", "end-", "192.168.0.1", "under_score").foreach { b =>
      rejected("storage.dataBucket", b)
      rejected("storage.vectorBucket", b)
    }
    List("https://reader.example.invalid", "reader.example.invalid:8182", "reader", "a/b.c")
      .foreach { h =>
        rejected("storage.neptuneReaderEndpoint", h)
        rejected("storage.neptuneEndpoint", h)
      }
    List("raw", "/raw/", "raw//x/", "raw/../x/", "raw x/", "./").foreach { p =>
      rejected("storage.prefix.raw", p)
    }
    List("ab", "bad name", "x" * 256).foreach(t => rejected("storage.table.runLedger", t))
    List("Upper", "ab", "under_score", "-x-v1").foreach(i =>
      rejected("storage.vectorIndexes.paperAbstract", i)
    )
  }

  test("storage: prefixes must not overlap; tables and indexes must be distinct") {
    assert(
      paths(storageWith("storage.prefix.bulkLoadStaging", "graph/staging/")) ==
        Set("storage.prefix.bulkLoadStaging")
    )
    assert(paths(storageWith("storage.prefix.logs", "raw/")).nonEmpty)
    assert(storageWith("storage.prefix.logs", "raw-logs/").isRight) // shared text, not a parent
    assert(
      paths(storageWith("storage.table.querySession", "example-run-ledger")) == Set("storage.table")
    )
    assert(
      paths(storageWith("storage.vectorIndexes.collaborationPath", "paper-abstract-v1")) ==
        Set("storage.vectorIndexes")
    )
  }

  test("configurations without the storage keys still load for every other reader") {
    val r = resolved(Some(fileJson(existing)))
    assert(ConfigLoader.settings(r).isRight)
    assert(ConfigLoader.policy(r).isRight)
    assert(ConfigLoader.deployment(r).isRight)
    val hadoopOnly = Map(
      "hadoop.blocking.maxBlockSize"      -> "11",
      "hadoop.blocking.maxKeysPerMention" -> "12",
      "hadoop.team.maxSize"               -> "13",
      "hadoop.input.maxRecordBytes"       -> "14000",
      "hadoop.reject.maxExcerptChars"     -> "15",
      "hadoop.partitions"                 -> "3"
    )
    assert(ConfigLoader.hadoop(resolved(Some(fileJson(hadoopOnly)))).isRight)
    // the storage reader alone reports only the new keys as missing
    assert(paths(ConfigLoader.storage(r)) == newKeys.keySet)
    // the full storage config does not disturb the other readers
    assert(ConfigLoader.settings(resolved(Some(fileJson(full)))).isRight)
  }

  test("the new keys are additive: every pre-Phase-7 key keeps its name and env var") {
    val before = Map(
      "aws.region"                 -> "SCHOLARCHAIN_AWS_REGION",
      "aws.accountId"              -> "SCHOLARCHAIN_AWS_ACCOUNT_ID",
      "storage.dataBucket"         -> "SCHOLARCHAIN_DATA_BUCKET",
      "storage.vectorBucket"       -> "SCHOLARCHAIN_VECTOR_BUCKET",
      "storage.vectorIndex"        -> "SCHOLARCHAIN_VECTOR_INDEX",
      "storage.neptuneEndpoint"    -> "SCHOLARCHAIN_NEPTUNE_ENDPOINT",
      "storage.dynamoTablePrefix"  -> "SCHOLARCHAIN_DYNAMO_TABLE_PREFIX",
      "models.embeddingModelId"    -> "SCHOLARCHAIN_EMBEDDING_MODEL_ID",
      "models.embeddingDimensions" -> "SCHOLARCHAIN_EMBEDDING_DIMENSIONS"
    )
    before.foreach((k, e) => assert(ConfigKeys.byName(k).envVar == e, k))
    assert(newKeys.keySet.forall(ConfigKeys.byName.contains))
    assert(ConfigKeys.ContractVersion == 1)
  }
