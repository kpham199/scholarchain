package scholarchain.adversarial

import org.scalatest.funsuite.AnyFunSuite
import scholarchain.core.*
import scholarchain.core.Ids.*
import scholarchain.core.Validation.*

// Threat: a load manifest that a storage loader trusts while it points outside the export, keys
// a store wrongly, or decodes differently in two readers. Each test quotes the contract text
// from modules/core/src/main/scala/LoadManifest.scala and LoadManifestChecks.scala. Tests named
// "PENDING domain-engineer" are ignored on purpose: they state the behavior the contract asks
// for (or should ask for) where the current code differs; see the FINDING comment above each.
// All values are SYNTHETIC (bucket, run ID, fingerprints); no file, network or cloud access.
class AdversarialLoadManifestSpec extends AnyFunSuite:

  private def ok[A](e: Either[List[ValidationError], A]): A =
    e.fold(es => throw new AssertionError(es.toString), identity)

  private def codes[A](r: Either[List[ValidationError], A]): Set[ValidationCode] =
    r.left.getOrElse(Nil).map(_.code).toSet

  private def has(m: LoadManifest, path: String, code: ValidationCode): Unit =
    val es = m.validate
    assert(es.exists(e => e.path == path && e.code == code), es.toString)

  private val Invalid = ValidationCode.InvalidValue

  private val Missing = ValidationCode.MissingRequired

  private val runHex = "0123456789abcdef" * 4

  private val runId = ok(RunId.parse(s"run:$runHex"))

  private val root = s"s3://synthetic-test-bucket/spark/run-$runHex"

  private val prov = Provenance(
    "dblp",
    "dblp.xml.gz Last-Modified 2026-11-19",
    "c96609e",
    Map("recordType" -> "incollection"),
    "datasets/samples/dblp/dblp-head-sample.xml"
  )

  private def c(name: String, t: ColumnType, nullable: Boolean = false): ColumnSpec =
    ColumnSpec(name, t, nullable)

  private val S = ColumnType.StringType

  private val stamp = c(ExportSchemaVersion.ColumnName, ColumnType.IntType)

  private val fp = Fingerprint(FingerprintAlgorithm.SparkMurmur3RowHashSum, "-24394147026")

  private def tbl(
      name: String,
      columns: List[ColumnSpec],
      cardinality: TableCardinality,
      windowColumn: Option[String]
  ): LoadTable =
    LoadTable(
      name,
      ExportSchemaVersion.Current,
      name,
      TableFormat.Parquet,
      Nil,
      1015L,
      fp,
      stamp :: columns,
      cardinality,
      windowColumn,
      None,
      None,
      None
    )

  private val researchers = tbl(
    "nodes_researcher",
    List(
      c("researcherId", S),
      c("displayName", S, nullable = true),
      c("nameVariants", ColumnType.StringArray),
      c("score", ColumnType.DoubleType),
      c("active", ColumnType.BooleanType)
    ),
    TableCardinality.Global,
    None
  )

  private val edges = tbl(
    "edges_coauthored",
    List(
      c("edgeId", S),
      c("a", S),
      c("b", S),
      c("weight", ColumnType.DoubleType),
      c("remark", S, nullable = true),
      c("window", S)
    ),
    TableCardinality.Global,
    Some("window")
  )

  private val metrics = tbl(
    "researcher_metrics",
    List(
      c("researcherId", S),
      c("componentId", S),
      c("p_r", ColumnType.LongType),
      c("window", S)
    ),
    TableCardinality.PerWindow,
    Some("window")
  )

  private val summaries = tbl(
    "summaries",
    List(
      c("summaryId", S),
      c("kind", S),
      c("entityId", S),
      c("text", S),
      c("title", S, nullable = true),
      c("evidenceIds", ColumnType.StringArray),
      c("window", S)
    ),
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
      List("adversarial fixture")
    )

  private val vertexKeys =
    NeptuneKeys(NeptuneElement.Vertex, "Researcher", Some("researcherId"), None, None, None)

  private def edgeKeys(id: Option[String], from: String, to: String): NeptuneKeys =
    NeptuneKeys(NeptuneElement.Edge, "COAUTHORED_WITH", id, Some(from), Some(to), Some(false))

  private val propsKeys = NeptuneKeys(
    NeptuneElement.VertexProperties,
    "Researcher",
    Some("researcherId"),
    None,
    None,
    None
  )

  // neptuneM tables: 0 researchers, 1 edges, 2 metrics.
  private val neptuneM = mk(
    LoadTarget.Neptune,
    List(
      researchers.copy(neptune = Some(vertexKeys)),
      edges.copy(neptune = Some(edgeKeys(Some("edgeId"), "a", "b"))),
      metrics.copy(neptune = Some(propsKeys))
    )
  )

  // dynamoM tables: 0 metrics, 1 summaries, 2 researchers.
  private val dynamoM = mk(
    LoadTarget.DynamoDb,
    List(
      metrics.copy(dynamodb = Some(DynamoDbKeys("metrics", "researcherId", Some("window")))),
      summaries.copy(dynamodb = Some(DynamoDbKeys("summaries", "summaryId", None))),
      researchers.copy(dynamodb = Some(DynamoDbKeys("researchers", "researcherId", None)))
    )
  )

  private val vectorKeys =
    S3VectorsKeys("summaryId", "text", List("kind", "entityId", "window", "evidenceIds"))

  // vecM tables: 0 summaries.
  private val vecM = mk(LoadTarget.S3Vectors, List(summaries.copy(s3vectors = Some(vectorKeys))))

  // s3M tables: 0 researchers, 1 edges, 2 metrics, 3 summaries.
  private val s3M = mk(LoadTarget.S3, List(researchers, edges, metrics, summaries))

  private def at(m: LoadManifest, i: Int)(f: LoadTable => LoadTable): LoadManifest =
    m.copy(tables = m.tables.updated(i, f(m.tables(i))))

  private def nk(m: LoadManifest, i: Int)(f: NeptuneKeys => NeptuneKeys): LoadManifest =
    at(m, i)(t => t.copy(neptune = t.neptune.map(f)))

  private def dk(m: LoadManifest, i: Int)(f: DynamoDbKeys => DynamoDbKeys): LoadManifest =
    at(m, i)(t => t.copy(dynamodb = t.dynamodb.map(f)))

  private def vk(m: LoadManifest, i: Int)(f: S3VectorsKeys => S3VectorsKeys): LoadManifest =
    at(m, i)(t => t.copy(s3vectors = t.s3vectors.map(f)))

  private def swapColumn(t: LoadTable, col: ColumnSpec): LoadTable =
    t.copy(columns = t.columns.map(x => if x.name == col.name then col else x))

  private def json(m: LoadManifest): upickle.core.LinkedHashMap[String, ujson.Value] =
    ujson.read(LoadManifest.write(m)).obj

  private def readBack(obj: upickle.core.LinkedHashMap[String, ujson.Value]) =
    LoadManifest.read(ujson.write(obj))

  // ---------------------------------------------------------------- fixture guard
  test("baseline: the adversarial fixture manifests are valid for every target") {
    List(neptuneM, dynamoM, vecM, s3M).foreach(m => assert(m.validate == Nil, m.target.wire))
  }

  // ---------------------------------------------------------------- outputRoot
  // Contract (LoadManifest): outputRoot is an absolute URI with scheme s3, s3a or file.
  test("outputRoot: foreign or mis-cased schemes are rejected") {
    val bad = List(
      "hdfs://namenode:8020/exports/run",
      "https://synthetic-test-bucket.s3.amazonaws.com/run",
      "s3n://synthetic-test-bucket/run",
      "S3A://synthetic-test-bucket/run",
      "FILE:///tmp/run",
      "ftp://host/run",
      "jar:file:///tmp/run.jar!/x"
    )
    bad.foreach(r => has(s3M.copy(outputRoot = r), "outputRoot", Invalid))
  }

  // Contract (LoadChecks.outputRoot): file URIs need an absolute path.
  test("outputRoot: file URIs without an absolute path are rejected") {
    List("file:", "file://", "file:C:/exports/run", "file:tmp/run", "file:./run").foreach { r =>
      has(s3M.copy(outputRoot = r), "outputRoot", Invalid)
    }
  }

  // Contract (LoadChecks.outputRoot): a hierarchical URI without query (or fragment).
  test("outputRoot: query strings and fragments, even empty ones, are rejected") {
    val bad = List(
      "s3://synthetic-test-bucket/run#frag",
      "s3://synthetic-test-bucket/run#",
      "s3://synthetic-test-bucket/run?",
      "file:///tmp/run?versionId=3",
      "s3a://synthetic-test-bucket/run?x=1#y"
    )
    bad.foreach(r => has(s3M.copy(outputRoot = r), "outputRoot", Invalid))
  }

  // Contract (LoadChecks.outputRoot): must not contain '..', percent-encoded or not.
  test("outputRoot: '..' is rejected also when percent-encoded") {
    val bad = List(
      "s3://synthetic-test-bucket/a/%2e%2e/b",
      "s3://synthetic-test-bucket/a/%2E%2E",
      "s3://synthetic-test-bucket/a/.%2e/b",
      "file:///tmp/run/%2e%2e/%2e%2e/etc",
      "s3://synthetic-test-bucket/a/..%2fb"
    )
    bad.foreach(r => has(s3M.copy(outputRoot = r), "outputRoot", Invalid))
  }

  // Contract (LoadManifest): an absolute URI; s3 and s3a need a bucket.
  test("outputRoot: backslashes, whitespace, bare Windows paths and missing buckets fail") {
    val bad = List(
      "s3://synthetic-test-bucket\\run",
      "file:///C:\\exports\\run",
      "D:\\exports\\run",
      "s3://synthetic-test-bucket/run ",
      " s3://synthetic-test-bucket/run",
      "s3://synthetic-test-bucket/a b",
      "s3a:/synthetic-test-bucket/run",
      "s3:synthetic-test-bucket/run"
    )
    bad.foreach(r => has(s3M.copy(outputRoot = r), "outputRoot", Invalid))
  }

  // FINDING F5a (fixed by domain-engineer, Phase 7 step 1): user-info (credentials) in an s3
  // root, and file URIs with a host (including a Windows drive letter parsed as host "C:"),
  // were accepted. LoadChecks.outputRoot now rejects user-info for every scheme and any file
  // authority.
  test("outputRoot with user-info or a file host is rejected") {
    val bad = List(
      "s3://user:pw@synthetic-test-bucket/run",
      "file://otherhost/share/run",
      "file://C:/exports/run"
    )
    bad.foreach(r => has(s3M.copy(outputRoot = r), "outputRoot", Invalid))
  }

  // FINDING D8 (fixed by domain-engineer): resolve strips one trailing '/', so a root ending in
  // "//" resolved to ".../run//t", a different S3 key from ".../run/t". The fix REJECTS empty
  // segments in outputRoot (never normalizes them), so such a root never reaches resolve.
  test("empty segments in outputRoot never reach resolve") {
    List("s3://synthetic-test-bucket/run//", "s3://synthetic-test-bucket/a//run").foreach { r =>
      has(s3M.copy(outputRoot = r), "outputRoot", Invalid)
    }
  }

  // ---------------------------------------------------------------- table paths
  // Contract (LoadTable.path): relative to outputRoot, '/'-separated, no leading '/', no '\' or
  // ':', no '..', '.' or empty segment.
  test("table path: drive letters, dot segments, backslashes and escapes are rejected") {
    val bad = List(
      "C:nodes",
      "c:\\nodes",
      "./nodes",
      "nodes/.",
      "nodes/..",
      "a/../../b",
      "a\\..\\b",
      "\\\\server\\share\\nodes",
      "/",
      "//nodes",
      "nodes//",
      "."
    )
    bad.foreach(p => has(at(s3M, 0)(_.copy(path = p)), "tables[0].path", Invalid))
  }

  // Contract (LoadChecks.relativePath): the path must also be a valid token.
  test("table path: whitespace and control characters are rejected as malformed tokens") {
    List("nodes x", "nodes\n", "\tnodes", "nodes\u0000").foreach { p =>
      has(at(s3M, 0)(_.copy(path = p)), "tables[0].path", ValidationCode.MalformedId)
    }
  }

  // FINDING D2 (fixed by domain-engineer): relativePath checked segments literally, so "%2e%2e"
  // passed, yet URI consumers (java.net.URI.getPath, new File(URI), Hadoop Path) decode it to
  // "..". '?' and '#' turned the rest into a query or fragment. The fix rejects '%' (it never
  // decodes), '?' and '#'.
  test("encoded traversal, '?' and '#' in paths are rejected") {
    val bad = List("%2e%2e/nodes", "a/%2E%2E/%2e%2e/b", "nodes%2f..%2fx", "nodes?x=1", "nodes#f")
    bad.foreach(p => has(at(s3M, 0)(_.copy(path = p)), "tables[0].path", Invalid))
    has(s3M.copy(runRecordPath = "%2e%2e/_RUN.json"), "runRecordPath", Invalid)
  }

  // FINDING F5b (fixed by domain-engineer, Phase 7 step 1): two tables could share one path,
  // nest one inside the other, or alias the run record, so a loader would read another table's
  // files as this table. LoadChecks.disjointPaths now rejects these.
  test("table paths are disjoint and never alias runRecordPath") {
    val same = at(s3M, 1)(_.copy(path = "nodes_researcher"))
    assert(same.validate.nonEmpty)
    val nested = at(s3M, 1)(_.copy(path = "nodes_researcher/edges"))
    assert(nested.validate.nonEmpty)
    val record = at(s3M, 1)(_.copy(path = "_RUN.json"))
    assert(record.validate.nonEmpty)
  }

  // ---------------------------------------------------------------- runRecordPath
  // Contract (LoadManifest): runRecordPath is the relative path of the run's _RUN.json.
  test("runRecordPath: absolute, escaping or misnamed run records are rejected") {
    val bad = List(
      "../_RUN.json",
      "./_RUN.json",
      "meta//_RUN.json",
      "file:///tmp/run/_RUN.json",
      "s3://synthetic-test-bucket/_RUN.json",
      "C:\\run\\_RUN.json",
      "_RUN.json/",
      "_RUN.json.bak",
      "_run.json",
      "x_RUN.json",
      "_RUN.json/x"
    )
    bad.foreach(p => has(s3M.copy(runRecordPath = p), "runRecordPath", Invalid))
    has(s3M.copy(runRecordPath = ""), "runRecordPath", Missing)
    has(s3M.copy(runRecordPath = null), "runRecordPath", Missing)
  }

  // ---------------------------------------------------------------- names
  // Contract (LoadTable.table): `[a-z][a-z0-9_]{0,127}`, unique within the manifest, so a
  // case-only variant can never become a second valid table.
  test("table names differing only in case: the upper-case twin is rejected") {
    val twin = researchers.copy(table = "NODES_RESEARCHER", path = "nodes_researcher_2")
    val m    = s3M.copy(tables = s3M.tables :+ twin)
    has(m, "tables[4].table", Invalid)
    val mixed = s3M.copy(tables = s3M.tables :+ researchers.copy(table = "Nodes_researcher"))
    has(mixed, "tables[4].table", Invalid)
  }

  // FINDING (contract silent): column names differing only in case pass the distinct check, but
  // Spark resolves Parquet columns case-insensitively by default (spark.sql.caseSensitive=false).
  ignore("PENDING domain-engineer: column names differing only in case are rejected") {
    val twice = at(s3M, 0)(t => t.copy(columns = t.columns :+ c("researcherid", S)))
    has(twice, "tables[0].columns.name", Invalid)
  }

  // ---------------------------------------------------------------- key roles
  // Contract (LoadChecks.keyColumn): every key column is a non-null string, long or int column.
  test("key columns of type double or boolean, or nullable, are rejected for every role") {
    val pkDouble = dk(dynamoM, 2)(_.copy(partitionKey = "score"))
    has(pkDouble, "tables[2].dynamodb.partitionKey", Invalid)
    val skBool = dk(dynamoM, 2)(_.copy(sortKey = Some("active")))
    has(skBool, "tables[2].dynamodb.sortKey", Invalid)
    val idDouble = nk(neptuneM, 0)(_.copy(idColumn = Some("score")))
    has(idDouble, "tables[0].neptune.idColumn", Invalid)
    val fromDouble = nk(neptuneM, 1)(_.copy(fromColumn = Some("weight")))
    has(fromDouble, "tables[1].neptune.fromColumn", Invalid)
    val toNullable = nk(neptuneM, 1)(_.copy(toColumn = Some("remark")))
    has(toNullable, "tables[1].neptune.toColumn", Invalid)
    val edgeIdDouble = nk(neptuneM, 1)(_.copy(idColumn = Some("weight")))
    has(edgeIdDouble, "tables[1].neptune.idColumn", Invalid)
    val vecNullable = vk(vecM, 0)(_.copy(keyColumn = "title"))
    has(vecNullable, "tables[0].s3vectors.keyColumn", Invalid)
    val vecArray = vk(vecM, 0)(_.copy(keyColumn = "evidenceIds"))
    has(vecArray, "tables[0].s3vectors.keyColumn", Invalid)
  }

  // Contract (LoadTable.windowColumn): the column holding the window label is a non-null string.
  test("a nullable window column is rejected") {
    val m = at(s3M, 2)(t => swapColumn(t, c("window", S, nullable = true)))
    has(m, "tables[2].windowColumn", Invalid)
  }

  // Contract (DynamoDbKeys): a perWindow table must use its window column as sortKey or as
  // partitionKey.
  test("perWindow DynamoDB tables keyed by other columns only are rejected") {
    val otherSort = dk(dynamoM, 0)(_.copy(sortKey = Some("p_r")))
    has(otherSort, "tables[0].dynamodb.sortKey", Invalid)
    val keys     = DynamoDbKeys("metrics", "componentId", Some("researcherId"))
    val noWindow = dk(dynamoM, 0)(_ => keys)
    has(noWindow, "tables[0].dynamodb.sortKey", Invalid)
  }

  // FINDING D6 (fixed by domain-engineer): consumers of a perWindow table key by (key, window),
  // but partitionKey = window with no sortKey passed, so all rows of a window shared one item
  // key. The rule now needs a sortKey, with exactly one of partitionKey/sortKey the window.
  test("a perWindow DynamoDB key is never the window column alone") {
    val windowOnly = dk(dynamoM, 0)(_ => DynamoDbKeys("metrics", "window", None))
    has(windowOnly, "tables[0].dynamodb.sortKey", Invalid)
    val windowFirst = dk(dynamoM, 0)(_ => DynamoDbKeys("metrics", "window", Some("researcherId")))
    assert(windowFirst.validate == Nil, windowFirst.validate.toString)
  }

  // Contract (LoadChecks.s3vectors): metadata columns are declared and distinct.
  test("S3 Vectors: duplicate metadata columns are rejected") {
    val dup = vk(vecM, 0)(_.copy(metadataColumns = List("kind", "window", "kind")))
    has(dup, "tables[0].s3vectors.metadataColumns", Invalid)
  }

  // FINDING (contract silent): metadata may repeat the vector key or carry the whole text column
  // (S3 Vectors bounds metadata size). Asserts CURRENT behavior so that a change is visible.
  test("S3 Vectors: metadata naming the key or the text column is currently accepted") {
    val withKey = vk(vecM, 0)(k => k.copy(metadataColumns = k.metadataColumns :+ "summaryId"))
    assert(withKey.validate == Nil)
    val withText = vk(vecM, 0)(k => k.copy(metadataColumns = k.metadataColumns :+ "text"))
    assert(withText.validate == Nil)
  }

  // ---------------------------------------------------------------- fingerprint and rows
  // Contract (FingerprintAlgorithm): the value is a canonical signed 64-bit decimal string.
  test("fingerprint values with whitespace, exponents, radix or out-of-range digits fail") {
    val bad = List(
      " 1",
      "1 ",
      "1\n",
      "-",
      "--1",
      "-007",
      "00",
      "1e3",
      "0x10",
      "1_000",
      "1,000",
      "18446744073709551616",
      "-9223372036854775809",
      "\u0661\u0662",
      null
    )
    bad.foreach { v =>
      val m = at(s3M, 0)(_.copy(fingerprint = fp.copy(value = v)))
      has(m, "tables[0].fingerprint.value", Invalid)
    }
    val max = at(s3M, 0)(_.copy(fingerprint = fp.copy(value = "9223372036854775807")))
    assert(max.validate == Nil)
  }

  // Contract (FingerprintAlgorithm): wire names are frozen and matched exactly.
  test("fingerprint algorithm near-misses are rejected on read") {
    val names = List(
      "SPARK-MURMUR3-ROW-HASH-SUM-V1",
      "spark-murmur3-row-hash-sum-v2",
      "spark-murmur3-row-hash-sum-v1 ",
      "spark-murmur3-row-hash-sum"
    )
    names.foreach { n =>
      val obj = json(s3M)
      obj("tables")(0)("fingerprint")("algorithm") = ujson.Str(n)
      assert(codes(readBack(obj)).contains(Invalid), n)
    }
  }

  // FINDING D7 (deferred known limitation, human decision): the contract defines the
  // fingerprint of an empty table as 0, yet rows = 0 with a non-zero fingerprint passes.
  ignore("PENDING domain-engineer: an empty table must have fingerprint 0") {
    val empty = at(s3M, 0)(_.copy(rows = 0L, fingerprint = fp.copy(value = "5")))
    has(empty, "tables[0].fingerprint.value", Invalid)
  }

  // Contract (LoadTable.rows): row count >= 0.
  test("rows: 0 with fingerprint 0 is valid; Long.MinValue and -1 are rejected") {
    val empty = at(s3M, 0)(_.copy(rows = 0L, fingerprint = fp.copy(value = "0")))
    assert(empty.validate == Nil)
    has(at(s3M, 0)(_.copy(rows = Long.MinValue)), "tables[0].rows", Invalid)
    val obj = json(s3M)
    obj("tables")(0)("rows") = ujson.Num(-1)
    assert(codes(readBack(obj)).contains(Invalid))
  }

  // ---------------------------------------------------------------- header
  // Contract: manifestFormat is exactly scholarchain-load-manifest and formatVersion is in
  // LoadManifest.SupportedVersions = {1}.
  test("formatVersion 0, negative or extreme, and near-miss format names are rejected") {
    List(0, -1, Int.MaxValue, Int.MinValue).foreach { v =>
      has(s3M.copy(formatVersion = v), "formatVersion", ValidationCode.UnsupportedSchemaVersion)
    }
    List(0, -1).foreach { v =>
      val obj = json(s3M)
      obj("formatVersion") = ujson.Num(v)
      assert(codes(readBack(obj)).contains(ValidationCode.UnsupportedSchemaVersion), v.toString)
    }
    val names = List(
      "Scholarchain-Load-Manifest",
      " scholarchain-load-manifest",
      "scholarchain-load-manifest ",
      "scholarchain-load-manifest-v1",
      "",
      null
    )
    names.foreach(n => has(s3M.copy(manifestFormat = n), "manifestFormat", Invalid))
  }

  // ---------------------------------------------------------------- wire decoding
  // Contract: LoadManifest.read validates everything; every non-Option field is required.
  test("missing required fields are rejected on read at every level") {
    val top = List(
      "manifestFormat",
      "formatVersion",
      "target",
      "runId",
      "outputRoot",
      "runRecordPath",
      "tables",
      "notes"
    )
    top.foreach { k =>
      val obj = json(s3M)
      obj.remove(k)
      assert(readBack(obj).isLeft, k)
    }
    val perTable = List(
      "table",
      "schemaVersion",
      "path",
      "format",
      "partitionColumns",
      "rows",
      "fingerprint",
      "columns",
      "cardinality"
    )
    perTable.foreach { k =>
      val obj = json(s3M)
      obj("tables")(0).obj.remove(k)
      assert(readBack(obj).isLeft, k)
    }
    List("name", "type", "nullable").foreach { k =>
      val obj = json(s3M)
      obj("tables")(0)("columns")(1).obj.remove(k)
      assert(readBack(obj).isLeft, k)
    }
    List("tableSuffix", "partitionKey").foreach { k =>
      val obj = json(dynamoM)
      obj("tables")(0)("dynamodb").obj.remove(k)
      assert(readBack(obj).isLeft, k)
    }
    val noValue = json(s3M)
    noValue("tables")(0)("fingerprint").obj.remove("value")
    assert(readBack(noValue).isLeft)
  }

  // FINDING (contract silent): unknown fields are ignored on read and dropped on write, so a
  // newer producer's field (for example a delete policy) is silently lost by a v1 reader.
  // Asserts CURRENT behavior.
  test("unknown JSON fields are currently ignored on read and dropped on re-write") {
    val obj = json(s3M)
    obj("deleteMissing") = ujson.True
    val table = obj("tables")(0)
    table("extraField") = ujson.Num(1)
    val back = readBack(obj)
    assert(back == Right(s3M), back.toString)
    assert(back.map(LoadManifest.write) == Right(LoadManifest.write(s3M)))
  }

  // FINDING (contract silent): with a duplicated key one copy silently wins, so two readers
  // (or a human reviewer) may disagree about the bucket a manifest points to.
  ignore("PENDING domain-engineer: duplicate JSON keys are rejected on read") {
    val text  = LoadManifest.write(s3M)
    val field = s""""outputRoot":"$root""""
    val dup   = text.replace(field, s""""outputRoot":"s3://other-bucket/x",$field""")
    assert(text.contains(field))
    assert(LoadManifest.read(dup).isLeft)
  }

  // FINDING D3 (fixed by domain-engineer): uPickle decodes JSON null for a List field as a Scala
  // null, and LoadChecks mapped null collections to Nil, so these manifests were ACCEPTED with
  // null fields; writing them back or iterating the field later threw NullPointerException.
  test("JSON null for a list field is rejected on read") {
    val parts = json(s3M)
    parts("tables")(0)("partitionColumns") = ujson.Null
    assert(readBack(parts).fold(_ => true, m => m.tables.head.partitionColumns != null))
    val notes = json(s3M)
    notes("notes") = ujson.Null
    assert(readBack(notes).fold(_ => true, m => m.notes != null))
    val meta = json(vecM)
    meta("tables")(0)("s3vectors")("metadataColumns") = ujson.Null
    val back = readBack(meta)
    assert(back.fold(_ => true, m => m.tables.head.s3vectors.exists(_.metadataColumns != null)))
  }

  // FINDING D1 (fixed by domain-engineer): the RunId reader was a uPickle bimap, which passes
  // JSON null through without calling RunId.parse, and LoadChecks.manifest never checked runId,
  // so "runId": null was accepted; isIdempotentSkip treated two null run IDs as the same run.
  test("a null runId is rejected and never an idempotent skip") {
    val obj = json(s3M)
    obj("runId") = ujson.Null
    assert(readBack(obj).isLeft)
    val nullRun = null.asInstanceOf[RunId]
    assert(s3M.copy(runId = nullRun).validate.nonEmpty)
    assert(!LoadManifest.isIdempotentSkip(nullRun, researchers, nullRun, researchers))
  }

  // FINDING D4 (fixed by domain-engineer): enum readers pass JSON null through and no rule
  // checked ColumnSpec.type, so a column without a type was accepted; write then failed on it.
  test("a column with a null type is rejected") {
    val obj = json(s3M)
    obj("tables")(0)("columns")(1)("type") = ujson.Null
    assert(readBack(obj).isLeft)
    val untyped = at(s3M, 0)(t => swapColumn(t, ColumnSpec("displayName", null, true)))
    assert(untyped.validate.nonEmpty)
  }

  // FINDING D5 (fixed by domain-engineer): validate threw NullPointerException instead of
  // returning errors for a null Neptune element (k.element.wire), and for two duplicate-name
  // groups when one name is null (IdOrder).
  test("validate never throws on null enum or name fields") {
    val noElement = nk(neptuneM, 0)(_.copy(element = null))
    val r1        = scala.util.Try(noElement.validate)
    assert(r1.toOption.exists(_.nonEmpty), r1.toString)
    val tables = List(researchers, researchers, edges.copy(table = null), edges.copy(table = null))
    val r2     = scala.util.Try(s3M.copy(tables = tables).validate)
    assert(r2.toOption.exists(_.nonEmpty), r2.toString)
  }

  // ---------------------------------------------------------------- round-trip stability
  // Contract: write is canonical; reading and re-writing is byte-identical whatever the
  // whitespace or key order of the input.
  test("pretty-printed or key-reordered input re-serializes to the canonical bytes") {
    List(neptuneM, dynamoM, vecM, s3M).foreach { m =>
      val canonical = LoadManifest.write(m)
      val pretty    = ujson.write(ujson.read(canonical), indent = 2)
      val reordered = ujson.write(ujson.Obj.from(ujson.read(canonical).obj.toSeq.reverse))
      assert(LoadManifest.read(pretty).map(LoadManifest.write) == Right(canonical), m.target.wire)
      assert(LoadManifest.read(reordered).map(LoadManifest.write) == Right(canonical))
    }
  }

  // Contract: `rows` is written by the uPickle Long codec; a row count above 2^53 must not be
  // rounded through a double, and escaped note text must survive unchanged.
  test("large row counts and escaped note text survive write, read, write exactly") {
    val big   = at(s3M, 0)(_.copy(rows = 9007199254740993L))
    val noted = big.copy(notes = List("caf\u00e9 \"q\" \\ \u2028 \ud83d\ude00"))
    val once  = LoadManifest.write(noted)
    val back  = LoadManifest.read(once)
    assert(back == Right(noted), back.toString)
    assert(back.map(LoadManifest.write) == Right(once))
  }

  // ---------------------------------------------------------------- idempotency
  // Contract (isIdempotentSkip): a skip needs the same runId, table name, schema version, rows
  // and fingerprint; a new runId means upsert, never a skip.
  test("idempotency: identical inputs skip; any single difference is an upsert") {
    val other = ok(RunId.parse("run:" + "f" * 64))
    val t     = researchers
    assert(LoadManifest.isIdempotentSkip(runId, t, runId, t))
    assert(!LoadManifest.isIdempotentSkip(runId, t, other, t))
    assert(!LoadManifest.isIdempotentSkip(other, t, runId, t))
    assert(!LoadManifest.isIdempotentSkip(runId, t, runId, t.copy(table = "nodes_researcher2")))
    assert(!LoadManifest.isIdempotentSkip(runId, t, runId, t.copy(schemaVersion = 2)))
    val empty = t.copy(rows = 0L, fingerprint = fp.copy(value = "0"))
    assert(!LoadManifest.isIdempotentSkip(runId, empty, other, empty))
    assert(!LoadManifest.isIdempotentSkip(runId, t, runId, empty))
    runHex.indices.foreach { i =>
      val hex = runHex.updated(i, if runHex(i) == '0' then '1' else '0')
      assert(!LoadManifest.isIdempotentSkip(runId, t, ok(RunId.parse(s"run:$hex")), t), hex)
    }
  }

  // ---------------------------------------------------------------- Phase 7 (F1, F3, F5)
  // Attack (F1): a JSON null in a required number or boolean field. uPickle used to read it as 0
  // or false, so "rows": null became an empty table and "nullable": null a non-null column.
  // Contract (Phase 7 step 1): null in formatVersion, tables[i].schemaVersion, tables[i].rows or
  // columns[i].nullable is rejected on read; a null provenance.schemaVersion fails validation.
  test("F1: JSON null in formatVersion, schemaVersion, rows or nullable is rejected on read") {
    type Obj = upickle.core.LinkedHashMap[String, ujson.Value]
    val cases: List[(String, LoadManifest, Obj => Unit)] = List(
      ("formatVersion", s3M, o => o("formatVersion") = ujson.Null),
      ("tables[0].schemaVersion", s3M, o => o("tables")(0)("schemaVersion") = ujson.Null),
      ("tables[3].schemaVersion", s3M, o => o("tables")(3)("schemaVersion") = ujson.Null),
      ("tables[0].rows", s3M, o => o("tables")(0)("rows") = ujson.Null),
      ("tables[2].rows", s3M, o => o("tables")(2)("rows") = ujson.Null),
      (
        "tables[0].columns[0].nullable",
        s3M,
        o => o("tables")(0)("columns")(0)("nullable") = ujson.Null
      ),
      (
        "tables[0].columns[2].nullable",
        s3M,
        o => o("tables")(0)("columns")(2)("nullable") = ujson.Null
      ),
      (
        "tables[1].columns[5].nullable",
        neptuneM,
        o => o("tables")(1)("columns")(5)("nullable") = ujson.Null
      ),
      ("provenance.schemaVersion", s3M, o => o("provenance")("schemaVersion") = ujson.Null),
      (
        "tables[1].neptune.directed",
        neptuneM,
        o => o("tables")(1)("neptune")("directed") = ujson.Null
      )
    )
    val accepted = cases.flatMap { (name, m, f) =>
      val obj = json(m)
      f(obj)
      readBack(obj).toOption.map(back => s"$name -> $back")
    }
    assert(accepted.isEmpty, s"accepted with a JSON null: ${accepted.mkString("\n")}")
  }

  // Attack (F1, type confusion): JSON false, a string or a float where a number or boolean is
  // required must not be coerced either.
  // FINDING (domain-engineer, LoadManifest StrictPrimitives; found in Phase 7 step 5): the
  // strict readers reject null, true/false-for-number and 0-for-boolean, but still accept the
  // uPickle lenient forms "formatVersion": "1" and 1.5 (read as 1, silently truncated),
  // "rows": "1015" (a JSON string) and "nullable": "false" (a JSON string). A strict JSON reader
  // in another language rejects these, so two readers disagree about one manifest.
  // FIXED (Phase 7 repair, review F10): StrictPrimitives now rejects these forms. Re-enabled.
  test("PENDING domain-engineer: wrong JSON types in rows, nullable, versions are rejected") {
    type Obj = upickle.core.LinkedHashMap[String, ujson.Value]
    val cases: List[(String, Obj => Unit)] = List(
      ("formatVersion=\"1\"", o => o("formatVersion") = ujson.Str("1")),
      ("formatVersion=1.5", o => o("formatVersion") = ujson.Num(1.5)),
      ("schemaVersion=true", o => o("tables")(0)("schemaVersion") = ujson.True),
      ("rows=\"1015\"", o => o("tables")(0)("rows") = ujson.Str("1015")),
      ("rows=false", o => o("tables")(0)("rows") = ujson.False),
      ("nullable=0", o => o("tables")(0)("columns")(1)("nullable") = ujson.Num(0)),
      ("nullable=\"false\"", o => o("tables")(0)("columns")(1)("nullable") = ujson.Str("false"))
    )
    val accepted = cases.flatMap { (name, f) =>
      val obj = json(s3M)
      f(obj)
      readBack(obj).toOption.map(_ => name)
    }
    assert(accepted.isEmpty, s"accepted: ${accepted.mkString(", ")}")
  }

  // Attack (F3): a "." segment in outputRoot. URI consumers normalize "a/./b" to "a/b", so two
  // spellings name one location and a loader's key differs from the producer's. Percent-encoded
  // "%2e" decodes to "." in java.net.URI.getPath and Hadoop Path.
  // Contract (Phase 7 step 1): a "." segment of the decoded path is rejected.
  test("F3: a '.' segment in outputRoot is rejected, also when percent-encoded") {
    val bad = List(
      "s3://synthetic-test-bucket/a/./b",
      "s3://synthetic-test-bucket/./run",
      "s3://synthetic-test-bucket/run/.",
      "s3a://synthetic-test-bucket/a/./b",
      "file:///tmp/./run",
      "s3://synthetic-test-bucket/a/%2e/b",
      "s3://synthetic-test-bucket/a/%2E/b",
      "s3://synthetic-test-bucket/run/%2e",
      "file:///tmp/%2E/run",
      "s3://synthetic-test-bucket/a/.%2fb"
    )
    bad.foreach(r => has(s3M.copy(outputRoot = r), "outputRoot", Invalid))
  }

  // Guard against over-rejection: names that merely contain or start with a dot are valid.
  test("F3: dotted names such as '.run' and 'run.v1' stay valid outputRoot segments") {
    List(
      "s3://synthetic-test-bucket/.run/x",
      "s3://synthetic-test-bucket/run.v1",
      "file:///tmp/run.v1/.hidden"
    ).foreach(r => assert(s3M.copy(outputRoot = r).validate == Nil, r))
  }

  // Attack (F5a, variants): credentials, ports and hosts smuggled into the authority.
  test("F5a: user-info in any form, ports, odd bucket names and file hosts are rejected") {
    val bad = List(
      "s3://AKIAEXAMPLE@synthetic-test-bucket/run",
      "s3a://user:pw@synthetic-test-bucket/run",
      "file://user@/tmp/run",
      "s3://synthetic-test-bucket:443/run",
      "s3://Synthetic-Test-Bucket/run",
      "s3://synthetic_test_bucket/run",
      "s3://192.168.10.1/run",
      "file://localhost/tmp/run"
    )
    bad.foreach(r => has(s3M.copy(outputRoot = r), "outputRoot", Invalid))
    // The error message must never echo the user-info, which may hold a credential.
    val es = s3M.copy(outputRoot = "s3://user:SECRETVALUE@synthetic-test-bucket/run").validate
    assert(es.nonEmpty && !es.exists(_.message.contains("SECRETVALUE")), es.toString)
  }

  // Attack (F5b, variants): aliasing by case, trailing dots, nesting depth and run-record name.
  test("F5b: table paths aliasing by case, trailing dots or _RUN.json at depth are rejected") {
    val variants = List(
      "Nodes_Researcher",
      "NODES_RESEARCHER/x",
      "nodes_researcher./x",
      "nodes_researcher...",
      "x/_RUN.json",
      "x/_run.JSON",
      "_RUN.json./y"
    )
    val accepted = variants.filter(p => at(s3M, 1)(_.copy(path = p)).validate.isEmpty)
    assert(accepted.isEmpty, s"accepted aliasing paths: $accepted")
    // A table that contains the run record path is rejected too.
    val withRecord = s3M.copy(runRecordPath = "meta/_RUN.json")
    assert(withRecord.validate == Nil, "baseline: a nested run record path is itself valid")
    assert(at(withRecord, 1)(_.copy(path = "meta")).validate.nonEmpty)
    // Siblings and plain string prefixes stay valid.
    assert(at(s3M, 1)(_.copy(path = "nodes_researcher_2")).validate == Nil)
  }
