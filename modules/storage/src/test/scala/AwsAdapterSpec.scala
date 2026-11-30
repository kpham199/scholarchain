package scholarchain.storage

import java.io.ByteArrayInputStream
import java.nio.charset.StandardCharsets.UTF_8
import scala.jdk.CollectionConverters.*
import org.scalatest.funsuite.AnyFunSuite
import scholarchain.core.*
import scholarchain.storage.StorageFixtures.*
import scholarchain.storage.aws.*
import software.amazon.awssdk.auth.credentials.AnonymousCredentialsProvider
import software.amazon.awssdk.http.{
  AbortableInputStream,
  ExecutableHttpRequest,
  HttpExecuteRequest,
  HttpExecuteResponse,
  SdkHttpClient,
  SdkHttpFullRequest,
  SdkHttpResponse
}

/** A stub HTTP client: records every request and answers with canned responses. No network. */
final class StubHttpClient(respond: SdkHttpFullRequest => (Int, Map[String, String], String))
    extends SdkHttpClient:
  var requests = List.empty[(SdkHttpFullRequest, String)]

  def prepareRequest(req: HttpExecuteRequest): ExecutableHttpRequest =
    val full = req.httpRequest().asInstanceOf[SdkHttpFullRequest]
    val body = req
      .contentStreamProvider()
      .map(p => new String(p.newStream().readAllBytes(), UTF_8))
      .orElse("")
    requests :+= (full -> body)
    new ExecutableHttpRequest:
      def call(): HttpExecuteResponse =
        val (status, headers, text) = respond(full)
        val r                       = SdkHttpResponse.builder().statusCode(status)
        headers.foreach((k, v) => r.putHeader(k, v))
        HttpExecuteResponse
          .builder()
          .response(r.build())
          .responseBody(AbortableInputStream.create(new ByteArrayInputStream(text.getBytes(UTF_8))))
          .build()
      def abort(): Unit = ()

  def close(): Unit = ()

/** SDK adapters over a stub HTTP client with anonymous credentials: request shapes and error
  * mapping. Nothing here touches AWS.
  */
class AwsAdapterSpec extends AnyFunSuite:
  private val json10 = Map("Content-Type" -> "application/x-amz-json-1.0")
  private val json   = Map("Content-Type" -> "application/json")

  private def wiring(stub: StubHttpClient) =
    AwsWiring(Some(stub), Nil, Some(AnonymousCredentialsProvider.create()))

  private def header(r: SdkHttpFullRequest, h: String): Option[String] =
    r.firstMatchingHeader(h).toScala

  extension [A](o: java.util.Optional[A])
    private def toScala: Option[A] = if o.isPresent then Some(o.get) else None

  test("production wiring builds UrlConnectionHttpClient explicitly") {
    assert(AwsClients.http(AwsWiring()).getClass.getName.endsWith("UrlConnectionHttpClient"))
  }

  test(
    "Neptune writer client uses a 180 s socket read timeout; default client builds; injected wins"
  ) {
    assert(AwsClients.neptuneWriterSocketTimeout == java.time.Duration.ofSeconds(180))
    assert(
      AwsClients.neptuneWriterHttp(AwsWiring()).getClass.getName.endsWith("UrlConnectionHttpClient")
    )
    val stub = StubHttpClient(_ => (200, Map.empty, ""))
    assert(AwsClients.neptuneWriterHttp(wiring(stub)) eq stub)
  }

  test("S3 put: If-None-Match, SHA-256 checksum, sc-* metadata, owner check; 412 means exists") {
    val stub = StubHttpClient(_ => (200, Map("ETag" -> "\"e\""), ""))
    val s3   = S3ObjectStore(AwsClients.s3(settings, wiring(stub)), settings.awsAccountId)
    val sha  = Hashing.sha256Hex("hello")
    val meta = ObjectMeta(sha, List("sum:a"), runId("A").value, "text/plain")
    assert(
      s3.putIfAbsent(
        "example-data-bucket",
        "semantic-context/x.txt",
        "hello".getBytes(UTF_8),
        meta
      ) == Right(PutResult.Created)
    )
    val (req, _) = stub.requests.head
    assert(req.method().name() == "PUT")
    assert(header(req, "If-None-Match").contains("*"))
    assert(header(req, "x-amz-meta-sc-sha256").contains(sha))
    assert(header(req, "x-amz-meta-sc-run-id").contains(runId("A").value))
    assert(header(req, "x-amz-checksum-sha256").isDefined)
    assert(header(req, "x-amz-expected-bucket-owner").contains("123456789012"))

    val exists = StubHttpClient(_ =>
      (
        412,
        Map("Content-Type" -> "application/xml"),
        "<Error><Code>PreconditionFailed</Code><Message>At least one of the pre-conditions you specified did not hold</Message></Error>"
      )
    )
    val s3b = S3ObjectStore(AwsClients.s3(settings, wiring(exists)), None)
    assert(
      s3b.putIfAbsent("example-data-bucket", "k", Array[Byte](1), meta) == Right(
        PutResult.AlreadyExists
      )
    )
  }

  test("S3 list: ListObjectsV2 pages by continuation token, with prefix, owner check and bound") {
    val xml = Map("Content-Type" -> "application/xml")

    def page(keys: List[(String, Long)], next: Option[String]): String =
      val body  = keys.map((k, s) => s"<Contents><Key>$k</Key><Size>$s</Size></Contents>")
      val token = next.map(t => s"<NextContinuationToken>$t</NextContinuationToken>").getOrElse("")
      val more  = s"<IsTruncated>${next.isDefined}</IsTruncated>$token"
      "<?xml version=\"1.0\" encoding=\"UTF-8\"?>" +
        "<ListBucketResult xmlns=\"http://s3.amazonaws.com/doc/2006-03-01/\">" +
        "<Name>example-data-bucket</Name><Prefix>t/</Prefix>" + more + body.mkString +
        "</ListBucketResult>"
    def query(r: SdkHttpFullRequest): Map[String, List[String]] =
      r.rawQueryParameters().asScala.toMap.map((k, v) => k -> v.asScala.toList)

    val stub = StubHttpClient { r =>
      if query(r).get("continuation-token").contains(List("tok-1")) then
        (200, xml, page(List("t/b.parquet" -> 7L), None))
      else (200, xml, page(List("t/a.parquet" -> 5L), Some("tok-1")))
    }
    val s3     = S3ObjectStore(AwsClients.s3(settings, wiring(stub)), settings.awsAccountId)
    val listed = s3.list("example-data-bucket", "t/", 10)
    assert(listed == Right(List(ListedObject("t/a.parquet", 5L), ListedObject("t/b.parquet", 7L))))
    assert(stub.requests.size == 2)
    stub.requests.foreach { (req, _) =>
      assert(req.method().name() == "GET")
      assert(query(req).get("list-type").contains(List("2")))
      assert(query(req).get("prefix").contains(List("t/")))
      assert(header(req, "x-amz-expected-bucket-owner").contains("123456789012"))
    }

    // the listing stops once it holds maxKeys + 1 keys
    val two     = page(List("t/a.parquet" -> 5L, "t/b.parquet" -> 7L), Some("tok-1"))
    val bounded = StubHttpClient(_ => (200, xml, two))
    val s3b     = S3ObjectStore(AwsClients.s3(settings, wiring(bounded)), None)
    assert(s3b.list("example-data-bucket", "t/", 1).map(_.size) == Right(2))
    assert(bounded.requests.size == 1)
    assert(query(bounded.requests.head._1).get("max-keys").contains(List("2")))
  }

  test(
    "DynamoDB put carries the condition expression; ConditionalCheckFailed maps to ConditionFailed"
  ) {
    val stub = StubHttpClient(_ => (200, json10, "{}"))
    val kv   = DynamoKeyValueStore(AwsClients.dynamo(settings, wiring(stub)))
    val cond = Condition.NotExistsOrDiffers("sourceRef", "runId", Attr.S("run:x"))
    assert(
      kv.put(
        "example-entity-link-cache",
        Map("sourceRef" -> Attr.S("s"), "linkType" -> Attr.S("l")),
        cond
      ) == Right(())
    )
    val (req, body) = stub.requests.head
    assert(header(req, "X-Amz-Target").contains("DynamoDB_20120810.PutItem"))
    val b = ujson.read(body)
    assert(b("TableName").str == "example-entity-link-cache")
    assert(b("ConditionExpression").str == "attribute_not_exists(#pk) OR #a <> :v")
    assert(b("ExpressionAttributeNames").obj("#a").str == "runId")
    assert(b("ExpressionAttributeValues")(":v")("S").str == "run:x")

    val failing = StubHttpClient(_ =>
      (
        400,
        json10,
        """{"__type":"com.amazonaws.dynamodb.v20120810#ConditionalCheckFailedException","message":"The conditional request failed"}"""
      )
    )
    val kv2 = DynamoKeyValueStore(AwsClients.dynamo(settings, wiring(failing)))
    assert(
      kv2
        .put("t", Map("runId" -> Attr.S("r"), "entry" -> Attr.S("e")), Condition.NotExists("runId"))
        .left
        .exists(_.isInstanceOf[StoreFailure.ConditionFailed])
    )
    val throttled = StubHttpClient(_ =>
      (
        400,
        json10,
        """{"__type":"com.amazonaws.dynamodb.v20120810#ProvisionedThroughputExceededException","message":"slow down"}"""
      )
    )
    val kv3 = DynamoKeyValueStore(AwsClients.dynamo(settings, wiring(throttled)))
    assert(
      kv3
        .put("t", Map("runId" -> Attr.S("r")), Condition.NotExists("runId"))
        .left
        .exists(_.isRetryable)
    )
    assert(throttled.requests.size == 1, "SDK retries are disabled; Retry owns the policy")
  }

  test("DynamoDB get is strongly consistent and maps the item back") {
    val stub = StubHttpClient(_ => (200, json10, """{"Item":{"runId":{"S":"r"},"n":{"N":"3"}}}"""))
    val kv   = DynamoKeyValueStore(AwsClients.dynamo(settings, wiring(stub)))
    assert(
      kv.get("t", Map("runId" -> Attr.S("r"))) == Right(
        Some(Map("runId" -> Attr.S("r"), "n" -> Attr.N("3")))
      )
    )
    assert(ujson.read(stub.requests.head._2)("ConsistentRead").bool)
  }

  test("Neptune reads go to the reader endpoint with openCypher parameters") {
    val stub   = StubHttpClient(_ => (200, json, """{"results":[{"coauthorId":"rid:x"}]}"""))
    val reader = AwsStorage
      .graphReader(settings, Retry(settings.retry, RecordingSleeper(), () => 0.0), wiring(stub))
      .fold(fail(_), identity)
    val rows =
      reader.read(QueryTemplate.CoauthorsOf, Map("researcherId" -> ParamValue.Text(r1.value)))
    assert(rows == Right(List(ujson.Obj("coauthorId" -> "rid:x"))))
    val (req, body) = stub.requests.head
    assert(req.host() == "reader.neptune.example.invalid" && req.port() == 8182)
    assert(req.encodedPath().endsWith("/opencypher"))
    val b = ujson.read(body)
    assert(b("query").str == QueryTemplate.CoauthorsOf.text)
    assert(ujson.read(b("parameters").str) == ujson.Obj("researcherId" -> r1.value, "limit" -> 3))
  }

  test("Neptune bulk loads go to the writer endpoint with format opencypher and the role ARN") {
    val stub =
      StubHttpClient(_ => (200, json, """{"status":"200 OK","payload":{"loadId":"abc-1"}}"""))
    val bl = NeptuneBulkLoaderAdapter(AwsClients.neptuneWriter(settings, wiring(stub)))
    val r  = BulkLoadRequest(
      "s3://example-data-bucket/staging/x/nodes/",
      "opencypher",
      settings.neptune.loaderRoleArn,
      "us-east-1",
      true,
      true,
      true,
      List("dep-1")
    )
    assert(bl.startLoad(r) == Right("abc-1"))
    val (req, body) = stub.requests.head
    assert(req.host() == "writer.neptune.example.invalid")
    val b = ujson.read(body)
    assert(b("format").str == "opencypher")
    assert(b("iamRoleArn").str == settings.neptune.loaderRoleArn)
    assert(b("source").str == "s3://example-data-bucket/staging/x/nodes/")
    assert(b("dependencies").arr.map(_.str).toList == List("dep-1"))
    assert(b("updateSingleCardinalityProperties").bool && b("failOnError").bool)
  }

  test("F11: only I/O or timeout client failures are retryable; other client errors are fatal") {
    import software.amazon.awssdk.core.exception.{
      ApiCallAttemptTimeoutException,
      ApiCallTimeoutException,
      SdkClientException
    }
    val io = SdkClientException
      .builder()
      .message("Unable to execute HTTP request")
      .cause(new java.net.SocketTimeoutException("read timed out"))
      .build()
    assert(AwsClients.classify(io).isRetryable)
    assert(
      AwsClients.classify(ApiCallTimeoutException.builder().message("api").build()).isRetryable
    )
    assert(
      AwsClients
        .classify(ApiCallAttemptTimeoutException.builder().message("try").build())
        .isRetryable
    )
    List(
      SdkClientException.create("Unable to load region from any of the providers in the chain"),
      SdkClientException.builder().message("bad").cause(new IllegalArgumentException("x")).build()
    ).foreach(e => assert(AwsClients.classify(e).isInstanceOf[StoreFailure.Fatal], e.getMessage))
  }

  test("S3 Vectors put sends bucket, index, keys, float32 data and metadata") {
    val stub = StubHttpClient(_ => (200, json, "{}"))
    val vs   = S3VectorsAdapter(AwsClients.s3vectors(settings, wiring(stub)))
    val rec  = VectorRecord(
      "sum:k",
      Vector(0.5f, -1f),
      Map("kind" -> MetaValue.MStr("researcher"), "n" -> MetaValue.MNum(2))
    )
    assert(vs.putVectors("example-vector-bucket", "researcher-profile-v1", List(rec)) == Right(()))
    val b = ujson.read(stub.requests.head._2)
    assert(b("vectorBucketName").str == "example-vector-bucket")
    assert(b("indexName").str == "researcher-profile-v1")
    val v = b("vectors")(0)
    assert(v("key").str == "sum:k")
    assert(v("data")("float32").arr.map(_.num).toList == List(0.5, -1.0))
    assert(v("metadata")("kind").str == "researcher")
  }
