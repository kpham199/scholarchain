import sbt._

/** The single dependency ledger: every library, language and tool version the build uses.
  *
  * build-engineer owns the structure of this file. dependency-updater owns the values of the `val`s
  * in [[Versions]] (and nothing else). Every version is an explicit, pinned release.
  *
  * Exceptions that cannot live here, for technical reasons:
  *   - the sbt version (project/build.properties, read by the sbt launcher before any build code)
  *   - the sbt plugin versions (project/plugins.sbt: plugins load before this file is compiled)
  *   - the scalafmt version (.scalafmt.conf, read by the scalafmt tool)
  *   - the container base image tag (named in [[Packaging]] below, so it is in this file)
  */
object Versions {
  val scala3       = "3.3.9"  // Scala 3 LTS line
  val upickle      = "4.4.3"  // the one JSON library
  val scalatest    = "3.2.20" // the one test framework
  val spark        = "4.1.4"  // Scala 2.13 artifacts, used from Scala 3 via for3Use2_13
  val hadoopClient = "3.4.3"  // hadoop-client-api: Provided in hadoop, compile scope in storage
  val logback      = "1.5.38" // logging implementation, Runtime scope
  val slf4j        = "2.0.17" // jcl-over-slf4j (storage compile, hadoop Test) and slf4j-api
  // Deliberately differs from hadoopClient: 3.4.2 is the release in the local cache, and the
  // runtime jar holds only shaded and third-party classes, so it works with the 3.4.3 API jar.
  // Since the Parquet change it is also compile scope in storage and ships in the services
  // container next to hadoop-client-api 3.4.3: the mismatch is now a production-runtime one.
  // Aligning it with hadoopClient belongs to dependency-updater (about 30 MB download).
  val hadoopClientRuntime = "3.4.2" // hadoop-client-runtime: Test in hadoop, compile in storage
  val javaBaseImage = "eclipse-temurin:17.0.21_9-jre" // pinned container base image
  // AWS SDK for Java v2, one value for every software.amazon.awssdk artifact. 2.57.11 was published
  // on Maven Central 2026-11-06 (over two weeks old at pin time) and resolves s3vectors/neptunedata.
  val awsSdk = "2.57.11"
  // Parquet reading in storage. parquet is the version Spark 4.1.4 ships
  // (spark-parent_2.13-4.1.4.pom, property parquet.version). The two codec values are the
  // versions spark-parent pins (property snappy.version and its aircompressor entry); they
  // replace parquet's own 1.1.10.7 and 2.0.2.
  val parquet       = "1.16.0"
  val snappyJava    = "1.1.10.8"
  val aircompressor = "2.0.3"
}

/** Container image settings (structure owned by build-engineer). One image per ECR repository in
  * infra/terraform (keys query-api and loader); packaging/images.tsv lists the same layout for
  * scripts. Heap sizes are percentages of the container memory limit, never an absolute -Xmx, so
  * the heap follows the Fargate task size. ExitOnOutOfMemoryError makes an exhausted JVM exit (ECS
  * replaces the task, Step Functions sees the failure) instead of running on in a broken state.
  */
object Packaging {
  val dockerBaseImage = Versions.javaBaseImage
  val dockerUser      = "scholarchain" // non-root user inside both images (uid 1001, gid 0)

  // query-api: the services module (ServiceMain), the long-running ECS service on port 8080.
  // 70 % of the 1024 MiB default task is about 717 MiB of heap, leaving about 307 MiB for
  // metaspace, thread stacks, code cache and direct buffers.
  val queryApiImage       = "query-api"
  val queryApiMainClass   = "scholarchain.services.ServiceMain"
  val queryApiPort        = 8080
  val queryApiJavaOptions = Seq(
    "-J-XX:InitialRAMPercentage=25.0",
    "-J-XX:MaxRAMPercentage=70.0",
    "-J-XX:+ExitOnOutOfMemoryError"
  )

  // loader: the storage module (LoaderMain), the one-off Step Functions task. Human-ordered
  // heap: MaxRAMPercentage=70 (4096 MiB default task -> about 2.8 GiB), modest initial heap.
  val loaderImage       = "loader"
  val loaderMainClass   = "scholarchain.storage.LoaderMain"
  val loaderJavaOptions = Seq(
    "-J-XX:InitialRAMPercentage=25.0",
    "-J-XX:MaxRAMPercentage=70.0",
    "-J-XX:+ExitOnOutOfMemoryError",
    // snappy-java normally extracts libsnappyjava.so to a temp dir at run time. On ECS Fargate the
    // image runs non-root with a read-only root filesystem, /tmp is not writable by that user and
    // /dev/shm is noexec, so every .snappy.parquet read failed. The build ships the library at
    // /opt/docker/native (see the storage project in build.sbt) and these two options load it
    // from there. No -J prefix: the start script passes -D options to the JVM unchanged.
    "-Dorg.xerial.snappy.lib.path=/opt/docker/native",
    "-Dorg.xerial.snappy.lib.name=libsnappyjava.so"
  )
}

object Dependencies {
  val upickle = "com.lihaoyi" %% "upickle" % Versions.upickle

  // Spark publishes only Scala 2.13 artifacts. Provided: the cluster runtime supplies Spark.
  val sparkSql =
    ("org.apache.spark" %% "spark-sql" % Versions.spark % Provided)
      .cross(CrossVersion.for3Use2_13)

  // Hadoop API jar for compiling MapReduce code. Provided: the cluster supplies Hadoop.
  val hadoopClientApi = "org.apache.hadoop" % "hadoop-client-api" % Versions.hadoopClient % Provided

  // Test-scope jars for local MapReduce tests (LocalJobRunner). Never Provided or Runtime, so they
  // stay out of the hadoop assembly jar. hadoop-client-runtime is intransitive: its POM would
  // otherwise pull hadoop-client-api 3.4.2, commons-logging, reload4j, slf4j 1.7 and snappy.
  // jcl-over-slf4j supplies org.apache.commons.logging, so commons-logging must stay off the path.
  val hadoopClientRuntime =
    ("org.apache.hadoop" % "hadoop-client-runtime" % Versions.hadoopClientRuntime % Test)
      .intransitive()
  val slf4jApi     = "org.slf4j" % "slf4j-api"      % Versions.slf4j % Test
  val jclOverSlf4j = "org.slf4j" % "jcl-over-slf4j" % Versions.slf4j % Test

  val logback = "ch.qos.logback" % "logback-classic" % Versions.logback % Runtime

  val scalatest = "org.scalatest" %% "scalatest" % Versions.scalatest % Test

  // AWS SDK for Java v2 (Java artifacts, no Scala cross-version; usable from Scala 3 as-is).
  // Used only by the storage module. The HTTP client is always url-connection-client, built
  // explicitly by the adapters, so the Netty and Apache clients are excluded from every SDK
  // artifact. Per-dependency exclusions travel with the dependency to rag and services.
  val awsSdkHttpClientExclusions: Seq[ExclusionRule] = Seq(
    ExclusionRule("software.amazon.awssdk", "netty-nio-client"),
    ExclusionRule("software.amazon.awssdk", "apache-client"),
    // Declared at runtime by the SDK services parent POM since the 2.5x line (Apache HttpClient 5).
    ExclusionRule("software.amazon.awssdk", "apache5-client")
  )
  private def awsSdk(artifact: String): ModuleID =
    ("software.amazon.awssdk" % artifact % Versions.awsSdk)
      .excludeAll(awsSdkHttpClientExclusions: _*)

  val awsS3                  = awsSdk("s3")
  val awsDynamoDb            = awsSdk("dynamodb")
  val awsNeptuneData         = awsSdk("neptunedata")
  val awsS3Vectors           = awsSdk("s3vectors")
  val awsUrlConnectionClient = awsSdk("url-connection-client")
  // Runtime: the default credential provider chain loads STS reflectively (web identity, assume role).
  val awsSts = awsSdk("sts") % Runtime

  // Parquet reading for the storage module (example Group record reader: ParquetReader and
  // GroupReadSupport). Not Provided: storage runs inside services, which has no cluster runtime.
  // Exclusions:
  //   - parquet-avro and all of org.apache.avro: no Avro (approved spec). Belt and braces:
  //     parquet-hadoop 1.16.0 declares neither.
  //   - zstd-jni: 7.4 MB of native libraries, needed only for ZSTD-compressed files. spark-parent
  //     excludes it from parquet-hadoop too. The project writes Spark's default codec (snappy).
  //   - commons-pool 1.6: spark-parent excludes it from parquet-hadoop; not on the read path.
  //   - javax.annotation-api: spark-parent excludes it; only source-retention @Generated on
  //     the Thrift classes.
  val parquetExclusions: Seq[ExclusionRule] = Seq(
    ExclusionRule("org.apache.parquet", "parquet-avro"),
    ExclusionRule("org.apache.avro"),
    ExclusionRule("com.github.luben", "zstd-jni"),
    ExclusionRule("commons-pool", "commons-pool"),
    ExclusionRule("javax.annotation", "javax.annotation-api")
  )
  val parquetHadoop =
    ("org.apache.parquet" % "parquet-hadoop" % Versions.parquet).excludeAll(parquetExclusions: _*)
  // Codec jars parquet-hadoop needs at compile scope, declared directly at Spark's versions so any
  // module that sees both Spark and storage resolves a single version (and the cached one).
  val snappyJava    = "org.xerial.snappy" % "snappy-java"   % Versions.snappyJava
  val aircompressor = "io.airlift"        % "aircompressor" % Versions.aircompressor
  // parquet-hadoop marks Hadoop as provided. The smallest Hadoop set that loads Configuration, Path
  // and the local FileSystem: the client API jar at the pinned API version, plus the shaded
  // third-party jar (woodstox, Hadoop's Guava), intransitive as in the hadoop module.
  // jcl-over-slf4j supplies org.apache.commons.logging, which ReflectionUtils in
  // hadoop-client-api references.
  val storageHadoopClientApi     = "org.apache.hadoop" % "hadoop-client-api" % Versions.hadoopClient
  val storageHadoopClientRuntime =
    ("org.apache.hadoop" % "hadoop-client-runtime" % Versions.hadoopClientRuntime).intransitive()
  val storageJclOverSlf4j = "org.slf4j" % "jcl-over-slf4j" % Versions.slf4j

  val parquetStorage: Seq[ModuleID] = Seq(
    parquetHadoop,
    snappyJava,
    aircompressor,
    storageHadoopClientApi,
    storageHadoopClientRuntime,
    storageJclOverSlf4j
  )

  val awsSdkStorage: Seq[ModuleID] =
    Seq(awsS3, awsDynamoDb, awsNeptuneData, awsS3Vectors, awsUrlConnectionClient, awsSts)

  // Scope-free overrides for storage, rag and services. slf4j-api is aligned with the 2.x line that
  // logback needs. The SDK core artifacts are pinned to Versions.awsSdk so mixed versions cannot arise.
  val awsSdkCoreArtifacts: Seq[String] = Seq(
    "annotations",
    "arns",
    "auth",
    "aws-core",
    "aws-json-protocol",
    "aws-query-protocol",
    "aws-xml-protocol",
    "checksums",
    "checksums-spi",
    "endpoints-spi",
    "http-auth",
    "http-auth-aws",
    "http-auth-aws-eventstream",
    "http-auth-spi",
    "http-client-spi",
    "identity-spi",
    "json-utils",
    "metrics-spi",
    "profiles",
    "protocol-core",
    "regions",
    "retries",
    "retries-spi",
    "sdk-core",
    "third-party-jackson-core",
    "utils"
  )
  val runtimeOverrides: Seq[ModuleID] =
    ("org.slf4j" % "slf4j-api" % Versions.slf4j) +:
      awsSdkCoreArtifacts.map(a => "software.amazon.awssdk" % a % Versions.awsSdk)
}
