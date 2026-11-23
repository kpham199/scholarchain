package scholarchain.core

import org.scalatest.funsuite.AnyFunSuite
import scholarchain.core.Ids.*
import scholarchain.core.Validation.*

/** Load-manifest contract (`scholarchain-load-manifest`, formatVersion 1): validation, wire names,
  * round trip, a frozen hand-written manifest, and one rejection test per rule. Table and column
  * names, the run ID and the fingerprint values are taken from the Phase 6 real-data run 3
  * manifests (`modules/spark/target/real-run-3/.../load-manifests`); the bucket name and the
  * `file:` root are SYNTHETIC.
  */
class LoadManifestContractSpec extends AnyFunSuite:
  import Fixtures.*

  private def codes[A](r: Either[List[ValidationError], A]): Set[ValidationCode] =
    r.left.getOrElse(Nil).map(_.code).toSet

  private def has(m: LoadManifest, path: String, code: ValidationCode): Unit =
    val es = m.validate
    assert(es.exists(e => e.path == path && e.code == code), es.toString)

  private val runHex = "26de72d1b5b69e50978c104a7a70120325eb0fe94b57022b4d10448bf9489cd7"
  private val runId  = ok(RunId.parse(s"run:$runHex"))
  private val root   = s"s3://scholarchain-dev-exports/spark/run-$runHex"

  private val Invalid = ValidationCode.InvalidValue
  private val Missing = ValidationCode.MissingRequired

  private def c(name: String, t: ColumnType, nullable: Boolean = false): ColumnSpec =
    ColumnSpec(name, t, nullable)

  private val S     = ColumnType.StringType
  private val stamp = c(ExportSchemaVersion.ColumnName, ColumnType.IntType)
  private val fp    = Fingerprint(FingerprintAlgorithm.SparkMurmur3RowHashSum, "-24394147026")

  private def tbl(
      name: String,
      columns: List[ColumnSpec],
      partitions: List[String],
      cardinality: TableCardinality,
      windowColumn: Option[String]
  ): LoadTable =
    LoadTable(
      name,
      ExportSchemaVersion.Current,
      name,
      TableFormat.Parquet,
      partitions,
      1015L,
      fp,
      stamp :: columns,
      cardinality,
      windowColumn,
      None,
      None,
      None
    )

  private val researcherNodes = tbl(
    "nodes_researcher",
    List(
      c("researcherId", S),
      c("displayName", S, nullable = true),
      c("nameVariants", ColumnType.StringArray),
      c("bucket", ColumnType.IntType)
    ),
    List("bucket"),
    TableCardinality.Global,
    None
  )

  private val coauthorEdges = tbl(
    "edges_coauthored",
    List(c("edgeId", S), c("a", S), c("b", S), c("weight", ColumnType.DoubleType), c("window", S)),
    List("window"),
    TableCardinality.Global,
    Some("window")
  )

  private val authoredEdges = tbl(
    "edges_authored",
    List(c("researcherId", S), c("workId", S), c("bucket", ColumnType.IntType)),
    List("bucket"),
    TableCardinality.Global,
    None
  )

  private val metricsTable = tbl(
    "researcher_metrics",
    List(
      c("researcherId", S),
      c("p_r", ColumnType.LongType),
      c("m_work_ids", ColumnType.StringArray),
      c("componentId", S),
      c("window", S)
    ),
    List("window"),
    TableCardinality.PerWindow,
    Some("window")
  )

  private val summariesTable = tbl(
    "summaries",
    List(
      c("summaryId", S),
      c("kind", S),
      c("entityId", S),
      c("text", S),
      c("evidenceIds", ColumnType.StringArray),
      c("window", S)
    ),
    List("window"),
    TableCardinality.Global,
    Some("window")
  )

  private def mk(target: LoadTarget, tables: List[LoadTable]): LoadManifest =
    LoadManifest(
      LoadManifest.FormatName,
      LoadManifest.CurrentVersion,
      target,
      runId,
      root,
      "_RUN.json",
      prov,
      tables,
      List("built by the contract test")
    )

  private def vertexKeys(label: String, id: String): NeptuneKeys =
    NeptuneKeys(NeptuneElement.Vertex, label, Some(id), None, None, None)

  private def edgeKeys(label: String, id: Option[String], ends: (String, String), d: Boolean) =
    NeptuneKeys(NeptuneElement.Edge, label, id, Some(ends._1), Some(ends._2), Some(d))

  private val windowProps = NeptuneKeys(
    NeptuneElement.VertexProperties,
    "Researcher",
    Some("researcherId"),
    None,
    None,
    None
  )

  private val coauthorKeys = edgeKeys("COAUTHORED_WITH", Some("edgeId"), ("a", "b"), false)
  private val authoredKeys = edgeKeys("AUTHORED", None, ("researcherId", "workId"), true)

  private val neptuneM = mk(
    LoadTarget.Neptune,
    List(
      researcherNodes.copy(neptune = Some(vertexKeys("Researcher", "researcherId"))),
      coauthorEdges.copy(neptune = Some(coauthorKeys)),
      authoredEdges.copy(neptune = Some(authoredKeys)),
      metricsTable.copy(neptune = Some(windowProps))
    )
  )

  private val metricsDynamo = DynamoDbKeys("researcher_metrics", "researcherId", Some("window"))

  private val dynamoM = mk(
    LoadTarget.DynamoDb,
    List(
      metricsTable.copy(dynamodb = Some(metricsDynamo)),
      summariesTable.copy(dynamodb = Some(DynamoDbKeys("summaries", "summaryId", None))),
      researcherNodes.copy(dynamodb = Some(DynamoDbKeys("researchers", "researcherId", None)))
    )
  )

  private val vectorKeys =
    S3VectorsKeys("summaryId", "text", List("kind", "entityId", "window", "evidenceIds"))

  private val vectorsM =
    mk(LoadTarget.S3Vectors, List(summariesTable.copy(s3vectors = Some(vectorKeys))))

  private val s3M = mk(
    LoadTarget.S3,
    List(researcherNodes, coauthorEdges, authoredEdges, metricsTable, summariesTable)
  )

  private val all = List(neptuneM, dynamoM, vectorsM, s3M)

  private def at(m: LoadManifest, i: Int)(f: LoadTable => LoadTable): LoadManifest =
    m.copy(tables = m.tables.updated(i, f(m.tables(i))))

  private def nk(m: LoadManifest, i: Int)(f: NeptuneKeys => NeptuneKeys): LoadManifest =
    at(m, i)(t => t.copy(neptune = t.neptune.map(f)))

  private def dk(m: LoadManifest, i: Int)(f: DynamoDbKeys => DynamoDbKeys): LoadManifest =
    at(m, i)(t => t.copy(dynamodb = t.dynamodb.map(f)))

  private def vk(m: LoadManifest, i: Int)(f: S3VectorsKeys => S3VectorsKeys): LoadManifest =
    at(m, i)(t => t.copy(s3vectors = t.s3vectors.map(f)))

  private def json(m: LoadManifest): upickle.core.LinkedHashMap[String, ujson.Value] =
    ujson.read(LoadManifest.write(m)).obj

  private def readBack(obj: upickle.core.LinkedHashMap[String, ujson.Value]) =
    LoadManifest.read(ujson.write(obj))

  // ---------------------------------------------------------------- valid manifests and codec
  test("valid manifests for every target pass validation and create") {
    all.foreach(m => assert(m.validate == Nil, m.target.wire))
    all.foreach { m =>
      val created = LoadManifest.create(
        m.target,
        m.runId,
        m.outputRoot,
        m.runRecordPath,
        m.provenance,
        m.tables,
        m.notes
      )
      assert(created == Right(m), m.target.wire)
    }
  }

  test("every manifest round-trips and re-serializes byte-identically") {
    all.foreach { m =>
      val once = LoadManifest.write(m)
      val back = LoadManifest.read(once)
      assert(back == Right(m), m.target.wire)
      assert(back.map(LoadManifest.write) == Right(once), m.target.wire)
    }
  }

  test("frozen hand-written manifest reads to the expected value and is written identically") {
    val venues = LoadTable(
      "nodes_venue",
      1,
      "nodes_venue",
      TableFormat.Parquet,
      List("bucket"),
      31L,
      Fingerprint(FingerprintAlgorithm.SparkMurmur3RowHashSum, "-6569117001"),
      List(
        stamp,
        c("venueId", S),
        c("issns", ColumnType.StringArray, nullable = true),
        c("bucket", ColumnType.IntType)
      ),
      TableCardinality.Global,
      None,
      None,
      None,
      None
    )
    val expected = LoadManifest(
      "scholarchain-load-manifest",
      1,
      LoadTarget.S3,
      runId,
      "file:///C:/exports/run-x",
      "_RUN.json",
      prov,
      List(venues),
      Nil
    )
    val text = List(
      """{"manifestFormat":"scholarchain-load-manifest","formatVersion":1,"target":"s3",""",
      s""""runId":"run:$runHex","outputRoot":"file:///C:/exports/run-x",""",
      s""""runRecordPath":"_RUN.json","provenance":${Wire.write(prov)},""",
      """"tables":[{"table":"nodes_venue","schemaVersion":1,"path":"nodes_venue",""",
      """"format":"parquet","partitionColumns":["bucket"],"rows":31,""",
      """"fingerprint":{"algorithm":"spark-murmur3-row-hash-sum-v1","value":"-6569117001"},""",
      """"columns":[{"name":"schemaVersion","type":"int","nullable":false},""",
      """{"name":"venueId","type":"string","nullable":false},""",
      """{"name":"issns","type":"array<string>","nullable":true},""",
      """{"name":"bucket","type":"int","nullable":false}],"cardinality":"global",""",
      """"windowColumn":null,"neptune":null,"dynamodb":null,"s3vectors":null}],"notes":[]}"""
    ).mkString
    assert(LoadManifest.read(text) == Right(expected))
    assert(LoadManifest.write(expected) == text)
  }

  test("wire names of the manifest enums and constants are frozen") {
    assert(LoadManifest.FormatName == "scholarchain-load-manifest")
    assert(LoadManifest.CurrentVersion == 1)
    assert(ExportSchemaVersion.Current == 1)
    assert(ExportSchemaVersion.ColumnName == "schemaVersion")
    assert(LoadTarget.values.map(_.wire).toList == List("neptune", "dynamodb", "s3vectors", "s3"))
    assert(
      ColumnType.values.map(_.wire).toList == List(
        "string",
        "long",
        "int",
        "double",
        "boolean",
        "array<string>",
        "array<long>",
        "array<int>",
        "array<double>"
      )
    )
    assert(TableCardinality.values.map(_.wire).toList == List("global", "perWindow"))
    assert(
      NeptuneElement.values.map(_.wire).toList == List("vertex", "edge", "vertex_properties")
    )
    assert(
      FingerprintAlgorithm.values.map(_.wire).toList == List("spark-murmur3-row-hash-sum-v1")
    )
    assert(TableFormat.values.map(_.wire).toList == List("parquet"))
    val obj = json(neptuneM)
    assert(obj("tables")(3)("cardinality").str == "perWindow")
    assert(obj("tables")(3)("neptune")("element").str == "vertex_properties")
    assert(obj("tables")(0)("columns")(3)("type").str == "array<string>")
  }

  // ---------------------------------------------------------------- paths and roots
  test("absolute table paths are rejected") {
    List("/data/nodes_researcher", "C:/out/nodes_researcher", "a\\b", "s3://b/x").foreach { p =>
      has(at(s3M, 0)(_.copy(path = p)), "tables[0].path", Invalid)
    }
  }

  test("table paths with '..', '.' or empty segments are rejected") {
    List("..", "../nodes", "a/../b", "a/./b", "a//b", "a/").foreach { p =>
      has(at(s3M, 0)(_.copy(path = p)), "tables[0].path", Invalid)
    }
    has(at(s3M, 0)(_.copy(path = "")), "tables[0].path", Missing)
    assert(at(s3M, 0)(_.copy(path = "exports/nodes_researcher")).validate == Nil)
  }

  test("outputRoot must be an s3, s3a or file URI") {
    val good = List(
      "s3://bucket/prefix",
      "s3://bucket/prefix/",
      "s3a://bucket",
      "file:///C:/exports/run",
      "file:/tmp/run"
    )
    good.foreach(r => assert(s3M.copy(outputRoot = r).validate == Nil, r))
    val bad = List(
      "C:/Users/someone/run",
      "/abs/run",
      "relative/run",
      "http://host/run",
      "S3://bucket/run",
      "s3:///no-bucket",
      "s3://bucket/a/../b",
      "file:relative",
      "s3://bucket/x?y=1",
      "",
      null
    )
    bad.foreach(r => has(s3M.copy(outputRoot = r), "outputRoot", Invalid))
  }

  test("runRecordPath must be a relative path to _RUN.json") {
    assert(s3M.copy(runRecordPath = "meta/_RUN.json").validate == Nil)
    has(s3M.copy(runRecordPath = "run-details.json"), "runRecordPath", Invalid)
    has(s3M.copy(runRecordPath = "/abs/_RUN.json"), "runRecordPath", Invalid)
  }

  test("resolve joins outputRoot and the relative path") {
    assert(LoadManifest.resolve(s3M, researcherNodes) == s"$root/nodes_researcher")
    val slash = s3M.copy(outputRoot = root + "/")
    assert(LoadManifest.resolve(slash, researcherNodes) == s"$root/nodes_researcher")
  }

  // ---------------------------------------------------------------- header fields
  test("unknown target is rejected on read") {
    val obj = json(s3M)
    obj("target") = ujson.Str("redshift")
    val r = readBack(obj)
    assert(codes(r).contains(Invalid), r.toString)
  }

  test("wrong manifest format name or version is rejected") {
    val legacy = s3M.copy(manifestFormat = "scholarchain-spark-load-v1")
    has(legacy, "manifestFormat", Invalid)
    has(s3M.copy(formatVersion = 2), "formatVersion", ValidationCode.UnsupportedSchemaVersion)
    val obj = json(s3M)
    obj("formatVersion") = ujson.Num(2)
    assert(codes(readBack(obj)).contains(ValidationCode.UnsupportedSchemaVersion))
  }

  test("a run ID with a bad prefix is rejected on read") {
    val obj = json(s3M)
    obj("runId") = ujson.Str(s"rx:$runHex")
    assert(codes(readBack(obj)).contains(ValidationCode.MalformedId))
  }

  test("provenance is required and validated") {
    has(s3M.copy(provenance = null), "provenance", ValidationCode.MissingProvenance)
    val dirtyless = s3M.copy(provenance = prov.copy(codeVersion = "main"))
    has(dirtyless, "provenance.codeVersion", ValidationCode.MissingProvenance)
    val obj = json(s3M)
    obj.remove("provenance")
    assert(codes(readBack(obj)).contains(ValidationCode.MissingProvenance))
  }

  test("tables must be non-empty with unique names, and notes non-blank") {
    has(s3M.copy(tables = Nil), "tables", Missing)
    val dup = s3M.copy(tables = s3M.tables :+ researcherNodes)
    has(dup, "tables.table", Invalid)
    has(s3M.copy(notes = List(" ")), "notes", Missing)
  }

  // ---------------------------------------------------------------- table fields
  test("table name, schema version, rows and partition columns are checked") {
    has(at(s3M, 0)(_.copy(table = "Nodes-Researcher")), "tables[0].table", Invalid)
    val v2 = at(s3M, 0)(_.copy(schemaVersion = 2))
    has(v2, "tables[0].schemaVersion", ValidationCode.UnsupportedSchemaVersion)
    has(at(s3M, 0)(_.copy(rows = -1L)), "tables[0].rows", Invalid)
    val parts = at(s3M, 0)(_.copy(partitionColumns = List("nope")))
    has(parts, "tables[0].partitionColumns", Invalid)
  }

  test("every table declares the export schemaVersion column as a non-null int") {
    val noStamp = at(s3M, 0)(t => t.copy(columns = t.columns.filterNot(_ == stamp)))
    has(noStamp, "tables[0].columns", Missing)
    val nullStamp = stamp.copy(nullable = true)
    val swap      = (x: ColumnSpec) => if x == stamp then nullStamp else x
    val nullable  = at(s3M, 0)(t => t.copy(columns = t.columns.map(swap)))
    has(nullable, "tables[0].columns", Missing)
  }

  test("column names must be distinct") {
    val twice = at(s3M, 0)(t => t.copy(columns = t.columns :+ c("researcherId", S)))
    has(twice, "tables[0].columns.name", Invalid)
  }

  test("unknown column type is rejected on read") {
    val obj = json(s3M)
    obj("tables")(0)("columns")(1)("type") = ujson.Str("map<string,string>")
    val r = readBack(obj)
    assert(codes(r).contains(Invalid), r.toString)
  }

  test("fingerprint without an algorithm is rejected") {
    val missing = json(s3M)
    missing("tables")(0)("fingerprint").obj.remove("algorithm")
    assert(readBack(missing).isLeft)
    val blank = json(s3M)
    blank("tables")(0)("fingerprint")("algorithm") = ujson.Str("")
    assert(codes(readBack(blank)).contains(Invalid))
    val unknown = json(s3M)
    unknown("tables")(0)("fingerprint")("algorithm") = ujson.Str("md5")
    assert(codes(readBack(unknown)).contains(Invalid))
    has(at(s3M, 0)(_.copy(fingerprint = null)), "tables[0].fingerprint", Missing)
  }

  test("murmur3 fingerprint values must be canonical signed 64-bit decimals") {
    List("abc", "007", "+1", "", "-0", "9223372036854775808").foreach { v =>
      val m = at(s3M, 0)(_.copy(fingerprint = fp.copy(value = v)))
      has(m, "tables[0].fingerprint.value", Invalid)
    }
    List("0", "-9223372036854775808", "37797179924").foreach { v =>
      assert(at(s3M, 0)(_.copy(fingerprint = fp.copy(value = v))).validate == Nil, v)
    }
  }

  // ---------------------------------------------------------------- cardinality and window
  test("perWindow without windowColumn is rejected") {
    val m = at(s3M, 3)(_.copy(windowColumn = None))
    has(m, "tables[3].windowColumn", Missing)
    assert(at(s3M, 0)(_.copy(windowColumn = None)).validate == Nil)
  }

  test("windowColumn must be a declared non-null string column") {
    has(at(s3M, 3)(_.copy(windowColumn = Some("year"))), "tables[3].windowColumn", Invalid)
    has(at(s3M, 3)(_.copy(windowColumn = Some("p_r"))), "tables[3].windowColumn", Invalid)
  }

  test("perWindow DynamoDB tables must key by the window column") {
    has(dk(dynamoM, 0)(_.copy(sortKey = None)), "tables[0].dynamodb.sortKey", Invalid)
    val swapped     = DynamoDbKeys("researcher_metrics", "window", Some("researcherId"))
    val windowFirst = dk(dynamoM, 0)(_ => swapped)
    assert(windowFirst.validate == Nil)
  }

  // ---------------------------------------------------------------- key roles
  test("key columns missing from columns are rejected for every target") {
    val missing = Invalid
    has(nk(neptuneM, 0)(_.copy(idColumn = Some("nope"))), "tables[0].neptune.idColumn", missing)
    has(nk(neptuneM, 2)(_.copy(fromColumn = Some("nope"))), "tables[2].neptune.fromColumn", missing)
    has(nk(neptuneM, 2)(_.copy(toColumn = Some("nope"))), "tables[2].neptune.toColumn", missing)
    has(dk(dynamoM, 1)(_.copy(partitionKey = "nope")), "tables[1].dynamodb.partitionKey", missing)
    has(dk(dynamoM, 0)(_.copy(sortKey = Some("nope"))), "tables[0].dynamodb.sortKey", missing)
    has(vk(vectorsM, 0)(_.copy(keyColumn = "nope")), "tables[0].s3vectors.keyColumn", missing)
    has(vk(vectorsM, 0)(_.copy(textColumn = "nope")), "tables[0].s3vectors.textColumn", missing)
    val meta = vk(vectorsM, 0)(_.copy(metadataColumns = List("kind", "nope")))
    has(meta, "tables[0].s3vectors.metadataColumns", missing)
  }

  test("key columns must be non-null scalar string, long or int columns") {
    val nullable = nk(neptuneM, 0)(_.copy(idColumn = Some("displayName")))
    has(nullable, "tables[0].neptune.idColumn", Invalid)
    val array = nk(neptuneM, 0)(_.copy(idColumn = Some("nameVariants")))
    has(array, "tables[0].neptune.idColumn", Invalid)
    val nullablePk = dk(dynamoM, 2)(_.copy(partitionKey = "displayName"))
    has(nullablePk, "tables[2].dynamodb.partitionKey", Invalid)
  }

  test("key roles must match the manifest target") {
    has(at(neptuneM, 0)(_.copy(neptune = None)), "tables[0].neptune", Missing)
    val extra = at(neptuneM, 0)(_.copy(dynamodb = Some(DynamoDbKeys("x", "researcherId", None))))
    has(extra, "tables[0].dynamodb", Invalid)
    val s3Keys = at(s3M, 0)(_.copy(neptune = Some(vertexKeys("Researcher", "researcherId"))))
    has(s3Keys, "tables[0].neptune", Invalid)
    has(at(vectorsM, 0)(_.copy(s3vectors = None)), "tables[0].s3vectors", Missing)
    has(at(dynamoM, 1)(_.copy(dynamodb = None)), "tables[1].dynamodb", Missing)
  }

  test("Neptune element rules: vertex, edge and vertex_properties") {
    has(nk(neptuneM, 0)(_.copy(idColumn = None)), "tables[0].neptune.idColumn", Missing)
    val vertexWithFrom = nk(neptuneM, 0)(_.copy(fromColumn = Some("researcherId")))
    has(vertexWithFrom, "tables[0].neptune.fromColumn", Invalid)
    has(nk(neptuneM, 1)(_.copy(directed = None)), "tables[1].neptune.directed", Missing)
    has(nk(neptuneM, 1)(_.copy(toColumn = Some("a"))), "tables[1].neptune.toColumn", Invalid)
    has(nk(neptuneM, 0)(_.copy(label = "")), "tables[0].neptune.label", ValidationCode.MalformedId)
    val perWindowVertex = at(neptuneM, 0)(_.copy(cardinality = TableCardinality.PerWindow))
    has(perWindowVertex, "tables[0].cardinality", Invalid)
    val perWindowEdge = at(neptuneM, 1)(_.copy(cardinality = TableCardinality.PerWindow))
    has(perWindowEdge, "tables[1].cardinality", Invalid)
  }

  test("S3 Vectors tables must be global and embed a string column") {
    val perWindow = at(vectorsM, 0)(_.copy(cardinality = TableCardinality.PerWindow))
    has(perWindow, "tables[0].cardinality", Invalid)
    val arrayText = vk(vectorsM, 0)(_.copy(textColumn = "evidenceIds"))
    has(arrayText, "tables[0].s3vectors.textColumn", Invalid)
  }

  test("DynamoDB table suffix and distinct key columns are checked") {
    has(dk(dynamoM, 1)(_.copy(tableSuffix = "bad name")), "tables[1].dynamodb.tableSuffix", Invalid)
    val same = dk(dynamoM, 1)(_.copy(sortKey = Some("summaryId")))
    has(same, "tables[1].dynamodb.sortKey", Invalid)
  }

  // ---------------------------------------------------------------- idempotency and edge IDs
  test("same runId, rows and fingerprint is an idempotent skip; anything else is an upsert") {
    val other = ok(RunId.parse("run:" + "0" * 64))
    val t     = researcherNodes
    assert(LoadManifest.isIdempotentSkip(runId, t, runId, t))
    assert(!LoadManifest.isIdempotentSkip(runId, t, other, t))
    assert(!LoadManifest.isIdempotentSkip(runId, t, runId, t.copy(rows = 1016L)))
    val changed = t.copy(fingerprint = fp.copy(value = "1"))
    assert(!LoadManifest.isIdempotentSkip(runId, t, runId, changed))
  }

  test("edges without an idColumn get a deterministic derived graph edge ID") {
    val a = LoadManifest.derivedEdgeId("AUTHORED", rNowotny.value, workDblp.value, directed = true)
    val expected =
      GraphEdgeId.of("AUTHORED", rNowotny.value, workDblp.value, true, "load-manifest-v1", Nil)
    assert(a.isRight)
    assert(a == expected)
    assert(a == LoadManifest.derivedEdgeId("AUTHORED", rNowotny.value, workDblp.value, true))
    val reversed = LoadManifest.derivedEdgeId("COAUTHORED_WITH", pb.value, pa.value, false)
    assert(codes(reversed) == Set(ValidationCode.NonCanonicalPair))
  }

  // ---------------------------------------------------------------- null and path hardening
  // D1
  test("a null runId is rejected on read and in validate, and is never an idempotent skip") {
    val obj = json(s3M)
    obj("runId") = ujson.Null
    assert(readBack(obj).isLeft)
    val nullRun = null.asInstanceOf[RunId]
    has(s3M.copy(runId = nullRun), "runId", Missing)
    val t = researcherNodes
    assert(!LoadManifest.isIdempotentSkip(nullRun, t, nullRun, t))
    assert(!LoadManifest.isIdempotentSkip(runId, t, nullRun, t))
    assert(!LoadManifest.isIdempotentSkip(nullRun, t, runId, t))
    assert(!LoadManifest.isIdempotentSkip(runId, null, runId, null))
    val noFp = t.copy(fingerprint = null)
    assert(!LoadManifest.isIdempotentSkip(runId, noFp, runId, noFp))
    assert(LoadManifest.isIdempotentSkip(runId, t, runId, t))
  }

  // D2
  test("percent-encoding, '?' and '#' are rejected in table paths and runRecordPath") {
    val bad = List(
      "%2e%2e/nodes",
      "a/%2E%2E/%2e%2e/b",
      "nodes%2f..%2fx",
      "nodes%20x",
      "nodes?x=1",
      "nodes#f"
    )
    bad.foreach(p => has(at(s3M, 0)(_.copy(path = p)), "tables[0].path", Invalid))
    List("%2e%2e/_RUN.json", "meta?x/_RUN.json", "meta#/_RUN.json").foreach { p =>
      has(s3M.copy(runRecordPath = p), "runRecordPath", Invalid)
    }
    assert(at(s3M, 0)(_.copy(path = "exports/nodes_researcher")).validate == Nil)
    assert(s3M.copy(runRecordPath = "meta/_RUN.json").validate == Nil)
  }

  // D3
  test("JSON null for a list field, or a null list entry, is rejected") {
    def nulled(m: LoadManifest)(
        f: upickle.core.LinkedHashMap[String, ujson.Value] => Unit
    ): Either[List[ValidationError], LoadManifest] =
      val obj = json(m)
      f(obj)
      readBack(obj)
    val onRead = List(
      nulled(s3M)(o => o("tables")(0)("partitionColumns") = ujson.Null),
      nulled(s3M)(o => o("notes") = ujson.Null),
      nulled(s3M)(o => o("tables") = ujson.Null),
      nulled(s3M)(o => o("tables")(0)("columns") = ujson.Null),
      nulled(vectorsM)(o => o("tables")(0)("s3vectors")("metadataColumns") = ujson.Null),
      nulled(s3M)(o => o("tables")(0)("partitionColumns") = ujson.Arr(ujson.Null)),
      nulled(s3M)(o => o("notes") = ujson.Arr(ujson.Null))
    )
    onRead.zipWithIndex.foreach((r, i) => assert(codes(r).contains(Missing), s"$i: $r"))
    // A null record entry is rejected either by the decoder or by the validator.
    assert(nulled(s3M)(o => o("tables")(0)("columns")(1) = ujson.Null).isLeft)
    assert(nulled(s3M)(o => o("tables")(1) = ujson.Null).isLeft)
    has(at(s3M, 0)(_.copy(partitionColumns = null)), "tables[0].partitionColumns", Missing)
    has(s3M.copy(notes = null), "notes", Missing)
    has(s3M.copy(tables = null), "tables", Missing)
    has(s3M.copy(tables = s3M.tables :+ null), "tables", Missing)
    has(at(s3M, 0)(_.copy(columns = null)), "tables[0].columns", Missing)
    val meta = vk(vectorsM, 0)(_.copy(metadataColumns = null))
    has(meta, "tables[0].s3vectors.metadataColumns", Missing)
  }

  // D4
  test("a column with a null type is rejected on read and in validate") {
    val obj = json(s3M)
    obj("tables")(0)("columns")(1)("type") = ujson.Null
    assert(codes(readBack(obj)).contains(Missing))
    val untyped = at(s3M, 0)(t => t.copy(columns = t.columns.updated(1, c("displayName", null))))
    has(untyped, "tables[0].columns.type", Missing)
  }

  // D5
  test("validate returns errors and never throws on null enum, name, list or Option fields") {
    def safe(label: String, m: LoadManifest): Unit =
      val r = scala.util.Try(m.validate)
      assert(r.toOption.exists(_.nonEmpty), s"$label: $r")
    val noElement = nk(neptuneM, 0)(_.copy(element = null))
    safe("element", noElement)
    has(noElement, "tables[0].neptune.element", Missing)
    val nullNames = List(
      researcherNodes,
      researcherNodes,
      coauthorEdges.copy(table = null),
      coauthorEdges.copy(table = null)
    )
    safe("table names", s3M.copy(tables = nullNames))
    safe("format", at(s3M, 0)(_.copy(format = null)))
    safe("cardinality", at(s3M, 3)(_.copy(cardinality = null)))
    safe("path", at(s3M, 0)(_.copy(path = null)))
    safe("windowColumn", at(s3M, 3)(_.copy(windowColumn = null)))
    has(at(s3M, 3)(_.copy(windowColumn = null)), "tables[3].windowColumn", Invalid)
    safe("neptune", at(neptuneM, 0)(_.copy(neptune = null)))
    safe("Some(null)", at(neptuneM, 0)(_.copy(neptune = Some(null))))
    val edgeNulls = nk(neptuneM, 1)(
      _.copy(label = null, idColumn = null, fromColumn = null, toColumn = null, directed = null)
    )
    safe("edge keys", edgeNulls)
    safe("dynamodb keys", dk(dynamoM, 0)(_.copy(tableSuffix = null, partitionKey = null)))
    safe("sortKey", dk(dynamoM, 0)(_.copy(sortKey = null)))
    safe("vector keys", vk(vectorsM, 0)(_.copy(keyColumn = null, textColumn = null)))
    safe("column names", at(s3M, 0)(t => t.copy(columns = t.columns.map(_.copy(name = null)))))
    val header = s3M.copy(target = null, manifestFormat = null, outputRoot = null)
    safe("header", header.copy(runRecordPath = null))
    val e1 = scala.util.Try(LoadTable.errorsFor(LoadTarget.S3, null))
    assert(e1.toOption.exists(_.nonEmpty), e1.toString)
    val e2 = scala.util.Try(LoadTable.errorsFor(null, researcherNodes))
    assert(e2.toOption.exists(_.nonEmpty), e2.toString)
  }

  // D6
  test("a perWindow DynamoDB key is never the window column alone") {
    val windowOnly = dk(dynamoM, 0)(_ => DynamoDbKeys("researcher_metrics", "window", None))
    has(windowOnly, "tables[0].dynamodb.sortKey", Invalid)
    val windowFirst = DynamoDbKeys("researcher_metrics", "window", Some("researcherId"))
    assert(dk(dynamoM, 0)(_ => windowFirst).validate == Nil)
    assert(dynamoM.validate == Nil)
  }

  // D8: empty segments are rejected (not normalized), so resolve never produces "//".
  test("outputRoot with an empty segment is rejected and resolve never yields '//'") {
    val bad = List(
      s"$root//",
      "s3://scholarchain-dev-exports//spark",
      "s3://scholarchain-dev-exports/a//run",
      "s3://scholarchain-dev-exports//",
      "file:///tmp//run"
    )
    bad.foreach(r => has(s3M.copy(outputRoot = r), "outputRoot", Invalid))
    val good = List(root, s"$root/", "s3a://bucket", "s3://bucket/", "file:///C:/exports/run")
    good.foreach { r =>
      val m = s3M.copy(outputRoot = r)
      assert(m.validate == Nil, r)
      assert(!LoadManifest.resolve(m, m.tables.head).split("://", 2)(1).contains("//"), r)
    }
  }

  // F1 (Phase 6 contract review): a JSON null in a number or boolean field used to decode as 0 or
  // false (uPickle's primitive readers), so `"rows": null` passed as 0 rows and
  // `"nullable": null` passed as a non-nullable key column.
  test("JSON null for a number or boolean field is rejected, never read as 0 or false") {
    def nulled(m: LoadManifest)(
        f: upickle.core.LinkedHashMap[String, ujson.Value] => Unit
    ): Either[List[ValidationError], LoadManifest] =
      val obj = json(m)
      f(obj)
      readBack(obj)
    val cases = List(
      "tables[0].rows"          -> nulled(s3M)(o => o("tables")(0)("rows") = ujson.Null),
      "tables[0].schemaVersion" -> nulled(s3M)(o => o("tables")(0)("schemaVersion") = ujson.Null),
      "tables[0].columns[1].nullable" ->
        nulled(s3M)(o => o("tables")(0)("columns")(1)("nullable") = ujson.Null),
      "tables[0].columns[0].nullable" ->
        nulled(neptuneM)(o => o("tables")(0)("columns")(0)("nullable") = ujson.Null),
      "formatVersion"            -> nulled(s3M)(o => o("formatVersion") = ujson.Null),
      "provenance.schemaVersion" -> nulled(s3M)(o => o("provenance")("schemaVersion") = ujson.Null)
    )
    val accepted = cases.collect { case (label, Right(_)) => label }
    assert(accepted.isEmpty, s"accepted with a JSON null: ${accepted.mkString(", ")}")
    // The fields owned by the load-manifest contract are rejected as a missing required value.
    cases.take(5).foreach((label, r) => assert(codes(r).contains(Missing), s"$label: $r"))
    // A non-null value still reads, and a well-formed manifest round-trips unchanged.
    all.foreach(m => assert(LoadManifest.read(LoadManifest.write(m)) == Right(m)))
  }

  // F3 (Phase 6 contract review): `s3://b/./run` passed, and resolve gave a literal "./" key that
  // Hadoop's Path normalizes away, so a loader and a writer could address different keys.
  test("outputRoot with a '.' segment is rejected, also when percent-encoded") {
    val bad = List(
      "s3://scholarchain-dev-exports/./run",
      "s3://scholarchain-dev-exports/run/.",
      "s3://scholarchain-dev-exports/run/./",
      "s3://scholarchain-dev-exports/.",
      "s3a://scholarchain-dev-exports/a/%2e/b",
      "file:///tmp/./run",
      "file:///C:/exports/./run"
    )
    bad.foreach(r => has(s3M.copy(outputRoot = r), "outputRoot", Invalid))
    val good = List("s3://scholarchain-dev-exports/.run", "s3://scholarchain-dev-exports/run.v1/x")
    good.foreach(r => assert(s3M.copy(outputRoot = r).validate == Nil, r))
  }

  // F5a (Phase 6 contract review): credentials or a non-bucket authority in outputRoot were
  // accepted and written into the manifest.
  test("outputRoot rejects user-info, ports, non-bucket authorities and file hosts") {
    val bad = List(
      "s3://user:pw@scholarchain-dev-exports/run",
      "s3://user@scholarchain-dev-exports/run",
      "s3a://:pw@scholarchain-dev-exports/run",
      "s3://scholarchain-dev-exports:9000/run",
      "s3://Scholarchain-Dev-Exports/run",
      "s3://scholarchain_dev_exports/run",
      "s3://-scholarchain/run",
      "s3://scholarchain-/run",
      "s3://ab/run",
      "s3://" + "b" * 64 + "/run",
      "s3://scholarchain..exports/run",
      "s3://192.168.10.20/run",
      "file://otherhost/share/run",
      "file://C:/exports/run",
      "file://localhost/tmp/run",
      "file://user:pw@localhost/tmp/run"
    )
    bad.foreach(r => has(s3M.copy(outputRoot = r), "outputRoot", Invalid))
    val good = List(
      "s3://scholarchain-dev-exports/run",
      "s3://my.exports.bucket/run",
      "s3a://abc",
      "s3://" + "b" * 63 + "/run",
      "s3://1bucket9/run",
      "file:///C:/exports/run",
      "file:/tmp/run"
    )
    good.foreach(r => assert(s3M.copy(outputRoot = r).validate == Nil, r))
  }

  // F5b (Phase 6 contract review): two tables could share a path, nest one inside the other, or
  // alias the run record, so a loader would read another table's (or the run record's) files.
  test("table paths are disjoint from each other and from the run record") {
    def overlaps(m: LoadManifest, i: Int): Unit = has(m, s"tables[$i].path", Invalid)
    // equal, nested inside, or containing another table's path
    overlaps(at(s3M, 1)(_.copy(path = "nodes_researcher")), 1)
    overlaps(at(s3M, 1)(_.copy(path = "nodes_researcher/edges")), 1)
    overlaps(at(s3M, 0)(_.copy(path = "edges_coauthored/nodes")), 0)
    // case variants and a trailing '.' (Windows drops it) are the same location
    overlaps(at(s3M, 1)(_.copy(path = "NODES_Researcher")), 1)
    overlaps(at(s3M, 1)(_.copy(path = "Nodes_Researcher/x")), 1)
    overlaps(at(s3M, 1)(_.copy(path = "nodes_researcher.")), 1)
    // the run record file, by any case or trailing-dot variant, at any depth
    List("_RUN.json", "_run.JSON", "x/_RUN.json", "_RUN.json./x", "_RUN.json.").foreach { p =>
      overlaps(at(s3M, 1)(_.copy(path = p)), 1)
    }
    // a table directory that contains, or equals, a nested run record
    val meta = s3M.copy(runRecordPath = "meta/_RUN.json")
    assert(meta.validate == Nil)
    overlaps(at(meta, 1)(_.copy(path = "meta")), 1)
    overlaps(at(meta, 1)(_.copy(path = "META")), 1)
    overlaps(at(meta, 1)(_.copy(path = "meta/_RUN.json")), 1)
    // siblings and plain string prefixes are distinct locations
    assert(at(meta, 1)(_.copy(path = "meta/edges")).validate == Nil)
    assert(at(s3M, 1)(_.copy(path = "nodes_researcher_2")).validate == Nil)
    val siblings = at(at(s3M, 0)(_.copy(path = "out/a")), 1)(_.copy(path = "out/b"))
    assert(siblings.validate == Nil)
    all.foreach(m => assert(m.validate == Nil, m.target.wire))
  }

  // F10 (Phase 7 review; test-engineer finding 9): the strict readers rejected only JSON null, so
  // `"formatVersion":"1"`, `1.5` (truncated to 1), `"rows":"1015"` and `"nullable":"false"` read.
  test("wrong JSON types, non-integral and out-of-range numbers are rejected in number fields") {
    val base                                       = LoadManifest.write(s3M)
    def sub(target: String, value: String): String =
      assert(base.contains(target), target)
      base.replaceFirst(java.util.regex.Pattern.quote(target), value)
    val version = """"formatVersion":1,"""
    val schema  = """"schemaVersion":1,"path""""
    val rows    = s""""rows":${s3M.tables.head.rows},"""
    val nulls   = """"nullable":false"""
    val bad     = List(
      "formatVersion string"             -> sub(version, """"formatVersion":"1","""),
      "formatVersion 1.5"                -> sub(version, """"formatVersion":1.5,"""),
      "formatVersion 1e-1"               -> sub(version, """"formatVersion":1e-1,"""),
      "formatVersion true"               -> sub(version, """"formatVersion":true,"""),
      "formatVersion 2^32 + 1"           -> sub(version, """"formatVersion":4294967297,"""),
      "formatVersion huge exponent"      -> sub(version, """"formatVersion":1e1000000000,"""),
      "schemaVersion string"             -> sub(schema, """"schemaVersion":"1","path""""),
      "schemaVersion 1.25"               -> sub(schema, """"schemaVersion":1.25,"path""""),
      "schemaVersion array"              -> sub(schema, """"schemaVersion":[1],"path""""),
      "rows string"                      -> sub(rows, """"rows":"1015","""),
      "rows big but small-enough string" -> sub(rows, """"rows":"9007199254740992","""),
      "rows non-canonical big string"    -> sub(rows, """"rows":"09007199254740993","""),
      "rows 1015.5"                      -> sub(rows, """"rows":1015.5,"""),
      "rows 2^63"                        -> sub(rows, """"rows":9223372036854775808,"""),
      "rows 1e19"                        -> sub(rows, """"rows":1e19,"""),
      "rows false"                       -> sub(rows, """"rows":false,"""),
      "nullable string"                  -> sub(nulls, """"nullable":"false""""),
      "nullable 0"                       -> sub(nulls, """"nullable":0"""),
      "nullable object"                  -> sub(nulls, """"nullable":{}""")
    )
    val accepted = bad.collect { case (label, j) if LoadManifest.read(j).isRight => label }
    assert(accepted.isEmpty, s"accepted: ${accepted.mkString(", ")}")
    bad.foreach((label, j) => assert(codes(LoadManifest.read(j)).contains(Invalid), label))
    // Integral numbers in every form still read, including uPickle's quoted form of a Long
    // beyond 2^53 and integral values written with a fraction or exponent.
    val good = List(
      sub(rows, s""""rows":${s3M.tables.head.rows}.0,"""),
      sub(version, """"formatVersion":1.0,"""),
      sub(version, """"formatVersion":10e-1,""")
    )
    good.foreach(j => assert(LoadManifest.read(j) == Right(s3M), j))
    val bigRows = List(9007199254740992L, 9007199254740993L, Long.MaxValue)
      .map(n => at(s3M, 0)(_.copy(rows = n)))
    bigRows.foreach { m =>
      val w = LoadManifest.write(m)
      assert(LoadManifest.read(w) == Right(m), w)
      assert(LoadManifest.write(LoadManifest.read(w).toOption.get) == w)
    }
    // The wire format is unchanged: uPickle still quotes a Long beyond 2^53 and nothing else.
    assert(LoadManifest.write(bigRows(1)).contains(""""rows":"9007199254740993","""))
    assert(LoadManifest.write(bigRows(0)).contains(""""rows":9007199254740992,"""))
    all.foreach(m => assert(LoadManifest.read(LoadManifest.write(m)) == Right(m)))
  }
