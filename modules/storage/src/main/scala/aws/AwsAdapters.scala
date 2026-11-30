package scholarchain.storage.aws

import java.time.Duration
import java.util.Base64
import scala.jdk.CollectionConverters.*
import scholarchain.core.*
import scholarchain.storage.*
import software.amazon.awssdk.auth.credentials.{AwsCredentialsProvider, DefaultCredentialsProvider}
import software.amazon.awssdk.awscore.exception.AwsServiceException
import software.amazon.awssdk.awscore.retry.AwsRetryStrategy
import software.amazon.awssdk.core.SdkBytes
import software.amazon.awssdk.core.client.config.ClientOverrideConfiguration
import software.amazon.awssdk.core.document.Document
import software.amazon.awssdk.core.exception.{
  ApiCallAttemptTimeoutException,
  ApiCallTimeoutException,
  SdkClientException,
  SdkException
}
import software.amazon.awssdk.core.interceptor.ExecutionInterceptor
import software.amazon.awssdk.core.sync.RequestBody
import software.amazon.awssdk.http.SdkHttpClient
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient
import software.amazon.awssdk.regions.Region
import software.amazon.awssdk.services.dynamodb.DynamoDbClient
import software.amazon.awssdk.services.dynamodb.model.{
  AttributeValue,
  ConditionalCheckFailedException,
  GetItemRequest,
  PutItemRequest
}
import software.amazon.awssdk.services.neptunedata.NeptunedataClient
import software.amazon.awssdk.services.neptunedata.model.{
  ExecuteOpenCypherQueryRequest,
  GetLoaderJobStatusRequest,
  StartLoaderJobRequest
}
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.model.{
  GetObjectRequest,
  HeadObjectRequest,
  ListObjectsV2Request,
  NoSuchKeyException,
  PutObjectRequest
}
import software.amazon.awssdk.services.s3vectors.S3VectorsClient
import software.amazon.awssdk.services.s3vectors.model.{
  PutInputVector,
  PutVectorsRequest,
  QueryVectorsRequest,
  VectorData
}

/** How SDK clients are wired. Production uses the defaults: an explicitly built
  * `UrlConnectionHttpClient` and the default AWS credential provider chain (credentials are never
  * read or printed by this code). Tests inject a stub `SdkHttpClient`, request-capturing
  * interceptors and anonymous credentials, so no network is touched.
  */
final case class AwsWiring(
    httpClient: Option[SdkHttpClient] = None,
    interceptors: List[ExecutionInterceptor] = Nil,
    credentials: Option[AwsCredentialsProvider] = None
)

/** Thin client factory. SDK-level retries are disabled: [[Retry]] owns the bounded retry policy
  * from `storage.retry.*`.
  */
object AwsClients:
  def http(w: AwsWiring): SdkHttpClient =
    w.httpClient.getOrElse(UrlConnectionHttpClient.builder().build())

  /** Socket read timeout for the Neptune bulk-loader client only (POST /loader can exceed the 30 s
    * SDK default).
    */
  private[storage] val neptuneWriterSocketTimeout: Duration = Duration.ofSeconds(180)

  private[storage] def neptuneWriterHttp(w: AwsWiring): SdkHttpClient =
    w.httpClient.getOrElse(
      UrlConnectionHttpClient.builder().socketTimeout(neptuneWriterSocketTimeout).build()
    )

  def credentials(w: AwsWiring): AwsCredentialsProvider =
    w.credentials.getOrElse(DefaultCredentialsProvider.builder().build())

  def overrides(w: AwsWiring, apiCallTimeoutMs: Option[Int]): ClientOverrideConfiguration =
    val b = ClientOverrideConfiguration.builder().retryStrategy(AwsRetryStrategy.doNotRetry())
    w.interceptors.foreach(b.addExecutionInterceptor)
    apiCallTimeoutMs.foreach(ms => b.apiCallTimeout(Duration.ofMillis(ms.toLong)))
    b.build()

  def s3(s: StorageSettings, w: AwsWiring): S3Client =
    S3Client
      .builder()
      .region(Region.of(s.awsRegion))
      .httpClient(http(w))
      .credentialsProvider(credentials(w))
      .overrideConfiguration(overrides(w, None))
      .build()

  def dynamo(s: StorageSettings, w: AwsWiring): DynamoDbClient =
    DynamoDbClient
      .builder()
      .region(Region.of(s.awsRegion))
      .httpClient(http(w))
      .credentialsProvider(credentials(w))
      .overrideConfiguration(overrides(w, None))
      .build()

  def s3vectors(s: StorageSettings, w: AwsWiring): S3VectorsClient =
    S3VectorsClient
      .builder()
      .region(Region.of(s.awsRegion))
      .httpClient(http(w))
      .credentialsProvider(credentials(w))
      .overrideConfiguration(overrides(w, None))
      .build()

  /** Writer endpoint client: bulk loader only. Not visible outside storage (F12). */
  private[storage] def neptuneWriter(s: StorageSettings, w: AwsWiring): NeptunedataClient =
    NeptunedataClient
      .builder()
      .region(Region.of(s.awsRegion))
      .endpointOverride(NeptuneEndpoints.writer(s.neptune))
      .httpClient(neptuneWriterHttp(w))
      .credentialsProvider(credentials(w))
      .overrideConfiguration(overrides(w, None))
      .build()

  /** Reader endpoint client with the query timeout from config. Not visible outside storage: the
    * only read path is [[AwsStorage.graphReader]] (F12).
    */
  private[storage] def neptuneReader(
      s: StorageSettings,
      w: AwsWiring
  ): Either[String, NeptunedataClient] =
    NeptuneEndpoints.reader(s.neptune).map { uri =>
      NeptunedataClient
        .builder()
        .region(Region.of(s.awsRegion))
        .endpointOverride(uri)
        .httpClient(http(w))
        .credentialsProvider(credentials(w))
        .overrideConfiguration(overrides(w, Some(s.neptune.queryTimeoutMs)))
        .build()
    }

  /** True when a client-side failure is an I/O failure or a timeout: an API call or attempt
    * timeout, or an `IOException` (including socket timeouts) anywhere in the cause chain.
    */
  def isIoOrTimeout(t: Throwable): Boolean =
    Iterator
      .iterate(t)(_.getCause)
      .takeWhile(_ != null)
      .take(16)
      .exists {
        case _: ApiCallTimeoutException        => true
        case _: ApiCallAttemptTimeoutException => true
        case _: java.io.IOException            => true
        case _: java.io.UncheckedIOException   => true
        case _                                 => false
      }

  /** Map an SDK exception to a [[StoreFailure]]. A client-side exception is retryable only when it
    * is an I/O failure or a timeout; other client errors (missing credentials or region, bad
    * request built locally) are fatal (F11).
    */
  def classify(t: Throwable): StoreFailure = t match
    case e: ConditionalCheckFailedException => StoreFailure.ConditionFailed(e.getMessage)
    case e: AwsServiceException if e.statusCode() == 412 =>
      StoreFailure.ConditionFailed(e.getMessage)
    case e: AwsServiceException
        if e.isThrottlingException || e.statusCode() >= 500 || e.statusCode() == 409 ||
          e.retryable() =>
      StoreFailure.Retryable(s"${e.statusCode()}: ${e.getMessage}")
    case e: AwsServiceException => StoreFailure.Fatal(s"${e.statusCode()}: ${e.getMessage}")
    case e: SdkClientException if isIoOrTimeout(e) => StoreFailure.Retryable(e.getMessage)
    case e: SdkClientException                     => StoreFailure.Fatal(e.getMessage)
    case e: SdkException                           => StoreFailure.Fatal(e.getMessage)
    case e => StoreFailure.Fatal(s"${e.getClass.getSimpleName}: ${e.getMessage}")

  def attempt[A](f: => A): Either[StoreFailure, A] =
    try Right(f)
    catch case e: Exception => Left(classify(e))

  /** SDK Document to ujson (numbers as doubles). */
  def toJson(d: Document): ujson.Value =
    if d == null || d.isNull then ujson.Null
    else if d.isString then ujson.Str(d.asString())
    else if d.isBoolean then ujson.Bool(d.asBoolean())
    else if d.isNumber then ujson.Num(d.asNumber().doubleValue())
    else if d.isList then ujson.Arr.from(d.asList().asScala.map(toJson))
    else ujson.Obj.from(d.asMap().asScala.toSeq.map((k, v) => k -> toJson(v)))

  def toDocument(v: MetaValue): Document = v match
    case MetaValue.MStr(s)     => Document.fromString(s)
    case MetaValue.MNum(n)     => Document.fromNumber(n)
    case MetaValue.MBool(b)    => Document.fromBoolean(b)
    case MetaValue.MStrList(l) => Document.fromList(l.map(Document.fromString).asJava)

  def jsonToDocument(v: ujson.Value): Document = v match
    case ujson.Str(s)  => Document.fromString(s)
    case ujson.Num(n)  => Document.fromNumber(n)
    case ujson.Bool(b) => Document.fromBoolean(b)
    case ujson.Null    => Document.fromNull()
    case ujson.Arr(xs) => Document.fromList(xs.map(jsonToDocument).asJava)
    case ujson.Obj(m)  => Document.fromMap(m.map((k, x) => k -> jsonToDocument(x)).toMap.asJava)

/** [[ObjectStore]] over S3 `PutObject` (`If-None-Match: *`, SHA-256 checksum, `sc-*` user
  * metadata), `HeadObject`, `GetObject` and `ListObjectsV2`. No delete.
  */
final class S3ObjectStore(client: S3Client, expectedOwner: Option[String]) extends ObjectStore:
  private def hexToBase64(hex: String): String =
    Base64.getEncoder.encodeToString(hex.grouped(2).map(Integer.parseInt(_, 16).toByte).toArray)

  def putIfAbsent(
      bucket: String,
      key: String,
      bytes: Array[Byte],
      meta: ObjectMeta
  ): Either[StoreFailure, PutResult] =
    val b = PutObjectRequest
      .builder()
      .bucket(bucket)
      .key(key)
      .ifNoneMatch("*")
      .contentType(meta.contentType)
      .checksumSHA256(hexToBase64(meta.sha256))
      .metadata(ObjectMeta.toUserMetadata(meta).asJava)
    expectedOwner.foreach(b.expectedBucketOwner)
    AwsClients.attempt(client.putObject(b.build(), RequestBody.fromBytes(bytes))) match
      case Right(_)                              => Right(PutResult.Created)
      case Left(_: StoreFailure.ConditionFailed) => Right(PutResult.AlreadyExists)
      case Left(f)                               => Left(f)

  def head(bucket: String, key: String): Either[StoreFailure, Option[ObjectMeta]] =
    val b = HeadObjectRequest.builder().bucket(bucket).key(key)
    expectedOwner.foreach(b.expectedBucketOwner)
    try
      val r = client.headObject(b.build())
      Right(ObjectMeta.fromUserMetadata(r.metadata().asScala.toMap, r.contentType()))
    catch
      case e: AwsServiceException if e.statusCode() == 404 => Right(None)
      case e: Exception                                    => Left(AwsClients.classify(e))

  def get(bucket: String, key: String): Either[StoreFailure, Option[Array[Byte]]] =
    val b = GetObjectRequest.builder().bucket(bucket).key(key)
    expectedOwner.foreach(b.expectedBucketOwner)
    try Right(Some(client.getObjectAsBytes(b.build()).asByteArray()))
    catch
      case _: NoSuchKeyException                           => Right(None)
      case e: AwsServiceException if e.statusCode() == 404 => Right(None)
      case e: Exception                                    => Left(AwsClients.classify(e))

  /** `ListObjectsV2` pages (at most 1000 keys each) until the listing ends or holds `maxKeys + 1`
    * keys. Read only.
    */
  override def list(
      bucket: String,
      prefix: String,
      maxKeys: Int
  ): Either[StoreFailure, List[ListedObject]] =
    AwsClients.attempt {
      val out   = List.newBuilder[ListedObject]
      var n     = 0L
      var token = Option.empty[String]
      var more  = true
      while more do
        val page = math.min(1000L, maxKeys.toLong + 1L - n).toInt
        val b    = ListObjectsV2Request.builder().bucket(bucket).prefix(prefix).maxKeys(page)
        token.foreach(b.continuationToken)
        expectedOwner.foreach(b.expectedBucketOwner)
        val r = client.listObjectsV2(b.build())
        r.contents().asScala.foreach { o =>
          out += ListedObject(o.key(), o.size().longValue())
          n += 1
        }
        token = Option(r.nextContinuationToken())
        more = java.lang.Boolean.TRUE.equals(r.isTruncated()) && token.isDefined && n <= maxKeys
      out.result()
    }

/** Low-level [[Attr]] to DynamoDB `AttributeValue` mapping (no dynamodb-enhanced). */
object AttributeValues:
  def to(a: Attr): AttributeValue = a match
    case Attr.S(v)    => AttributeValue.builder().s(v).build()
    case Attr.N(v)    => AttributeValue.builder().n(v).build()
    case Attr.Bool(v) => AttributeValue.builder().bool(v).build()
    case Attr.Null    => AttributeValue.builder().nul(true).build()
    case Attr.L(vs)   => AttributeValue.builder().l(vs.map(to).asJava).build()
    case Attr.M(m)    => AttributeValue.builder().m(m.map((k, v) => k -> to(v)).asJava).build()

  def from(v: AttributeValue): Either[String, Attr] =
    if v.s() != null then Right(Attr.S(v.s()))
    else if v.n() != null then Right(Attr.N(v.n()))
    else if v.bool() != null then Right(Attr.Bool(v.bool()))
    else if v.nul() != null && v.nul() then Right(Attr.Null)
    else if v.hasL then
      v.l()
        .asScala
        .toList
        .foldRight[Either[String, List[Attr]]](Right(Nil))((x, acc) =>
          acc.flatMap(xs => from(x).map(_ :: xs))
        )
        .map(Attr.L(_))
    else if v.hasM then itemFrom(v.m().asScala.toMap).map(Attr.M(_))
    else Left(s"unsupported attribute value type: $v")

  def itemTo(i: Item): java.util.Map[String, AttributeValue] = i.map((k, v) => k -> to(v)).asJava

  def itemFrom(m: Map[String, AttributeValue]): Either[String, Item] =
    m.foldLeft[Either[String, Item]](Right(Map.empty)) { case (acc, (k, v)) =>
      acc.flatMap(i => from(v).map(a => i + (k -> a)))
    }

/** [[KeyValueStore]] over DynamoDB `PutItem` (always with a `ConditionExpression`) and strongly
  * consistent `GetItem`.
  */
final class DynamoKeyValueStore(client: DynamoDbClient) extends KeyValueStore:
  def put(table: String, item: Item, condition: Condition): Either[StoreFailure, Unit] =
    val (expr, names, values) = condition.render
    val b                     = PutItemRequest
      .builder()
      .tableName(table)
      .item(AttributeValues.itemTo(item))
      .conditionExpression(expr)
      .expressionAttributeNames(names.asJava)
    if values.nonEmpty then b.expressionAttributeValues(AttributeValues.itemTo(values))
    AwsClients.attempt(client.putItem(b.build())).map(_ => ())

  def get(table: String, key: Item): Either[StoreFailure, Option[Item]] =
    AwsClients
      .attempt(
        client.getItem(
          GetItemRequest
            .builder()
            .tableName(table)
            .key(AttributeValues.itemTo(key))
            .consistentRead(true)
            .build()
        )
      )
      .flatMap { r =>
        if !r.hasItem || r.item().isEmpty then Right(None)
        else
          AttributeValues
            .itemFrom(r.item().asScala.toMap)
            .map(Some(_))
            .left
            .map(StoreFailure.Fatal(_))
      }

/** [[GraphBulkLoader]] over the Neptune data API on the WRITER endpoint. */
final class NeptuneBulkLoaderAdapter(client: NeptunedataClient) extends GraphBulkLoader:
  def startLoad(r: BulkLoadRequest): Either[StoreFailure, String] =
    val b = StartLoaderJobRequest
      .builder()
      .source(r.sourceUri)
      .format(r.format)
      .iamRoleArn(r.iamRoleArn)
      .s3BucketRegion(r.region)
      .failOnError(r.failOnError)
      .updateSingleCardinalityProperties(r.updateSingleCardinalityProperties)
      .queueRequest(r.queueRequest)
    if r.dependencies.nonEmpty then b.dependencies(r.dependencies.asJava)
    AwsClients.attempt(client.startLoaderJob(b.build())).flatMap { resp =>
      Option(resp.payload()).flatMap(p => Option(p.get("loadId"))) match
        case Some(id) => Right(id)
        case None => Left(StoreFailure.Fatal(s"loader response without loadId: ${resp.status()}"))
    }

  def loadStatus(loadId: String): Either[StoreFailure, String] =
    AwsClients
      .attempt(
        client.getLoaderJobStatus(GetLoaderJobStatusRequest.builder().loadId(loadId).build())
      )
      .map(r => ujson.write(AwsClients.toJson(r.payload())))

/** [[GraphQueryPort]] over `ExecuteOpenCypherQuery` on the READER endpoint (parameters as JSON).
  * Not visible outside storage: it runs any query text, so callers get it only wrapped in the
  * [[ReadOnlyGraphReader]] returned by [[AwsStorage.graphReader]] (F12). The runtime IAM policy
  * (read-only query access) is the real control and is an infra-engineer + human change.
  */
private[storage] final class NeptuneQueryAdapter(client: NeptunedataClient) extends GraphQueryPort:
  def execute(query: String, parametersJson: String): Either[StoreFailure, ujson.Value] =
    AwsClients
      .attempt(
        client.executeOpenCypherQuery(
          ExecuteOpenCypherQueryRequest
            .builder()
            .openCypherQuery(query)
            .parameters(parametersJson)
            .build()
        )
      )
      .map(r => AwsClients.toJson(r.results()))

/** [[VectorStore]] over S3 Vectors `PutVectors` and `QueryVectors`. No delete. */
final class S3VectorsAdapter(client: S3VectorsClient) extends VectorStore:
  def putVectors(
      bucket: String,
      index: String,
      vectors: Seq[VectorRecord]
  ): Either[StoreFailure, Unit] =
    val in = vectors.map { v =>
      PutInputVector
        .builder()
        .key(v.key)
        .data(VectorData.builder().float32(v.data.map(java.lang.Float.valueOf).asJava).build())
        .metadata(Document.fromMap(v.metadata.map((k, x) => k -> AwsClients.toDocument(x)).asJava))
        .build()
    }
    AwsClients
      .attempt(
        client.putVectors(
          PutVectorsRequest
            .builder()
            .vectorBucketName(bucket)
            .indexName(index)
            .vectors(in.asJava)
            .build()
        )
      )
      .map(_ => ())

  def query(
      bucket: String,
      index: String,
      vector: Vector[Float],
      topK: Int,
      filter: Option[ujson.Value]
  ): Either[StoreFailure, List[VectorHit]] =
    val b = QueryVectorsRequest
      .builder()
      .vectorBucketName(bucket)
      .indexName(index)
      .topK(topK)
      .queryVector(VectorData.builder().float32(vector.map(java.lang.Float.valueOf).asJava).build())
      .returnMetadata(true)
      .returnDistance(true)
    filter.foreach(f => b.filter(AwsClients.jsonToDocument(f)))
    AwsClients.attempt(client.queryVectors(b.build())).map { r =>
      r.vectors().asScala.toList.map { v =>
        val md = AwsClients.toJson(v.metadata()) match
          case ujson.Obj(m) => m.toMap
          case _            => Map.empty[String, ujson.Value]
        VectorHit(v.key(), Option(v.distance()).map(_.toDouble), md)
      }
    }

/** Production wiring of every port from [[StorageSettings]] only. */
object AwsStorage:
  final case class Ports(
      objects: ObjectStore,
      kv: KeyValueStore,
      vectors: VectorStore,
      bulkLoader: GraphBulkLoader
  )

  def ports(s: StorageSettings, w: AwsWiring = AwsWiring()): Ports =
    Ports(
      S3ObjectStore(AwsClients.s3(s, w), s.awsAccountId),
      DynamoKeyValueStore(AwsClients.dynamo(s, w)),
      S3VectorsAdapter(AwsClients.s3vectors(s, w)),
      NeptuneBulkLoaderAdapter(AwsClients.neptuneWriter(s, w))
    )

  /** The runtime read path: reader endpoint, timeout and row limit from config. */
  def graphReader(
      s: StorageSettings,
      retry: Retry,
      w: AwsWiring = AwsWiring()
  ): Either[String, GraphReader] =
    AwsClients
      .neptuneReader(s, w)
      .map(c => ReadOnlyGraphReader(NeptuneQueryAdapter(c), s.neptune, retry))
