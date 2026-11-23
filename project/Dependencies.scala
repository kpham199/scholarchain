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
  val hadoopClient = "3.4.3"  // hadoop-client-api (compile-time API jar only)
  val logback      = "1.5.38" // logging implementation, Runtime scope
  val slf4j        = "2.0.17" // slf4j-api and jcl-over-slf4j, Test scope for local MapReduce tests
  // Deliberately differs from hadoopClient: 3.4.2 is the release in the local cache, and the
  // runtime jar holds only shaded and third-party classes, so it works with the 3.4.3 API jar.
  // dependency-updater may align it with hadoopClient later (about 30 MB download).
  val hadoopClientRuntime = "3.4.2" // hadoop-client-runtime, Test scope only
  val javaBaseImage = "eclipse-temurin:17.0.21_9-jre" // pinned container base image
  // AWS SDK for Java v2, one value for every software.amazon.awssdk artifact. 2.57.11 was published
  // on Maven Central 2026-11-06 (over two weeks old at pin time) and resolves s3vectors/neptunedata.
  val awsSdk = "2.57.11"
}

object Packaging {
  val dockerBaseImage    = Versions.javaBaseImage
  val dockerUser         = "scholarchain"                // non-root user inside the image
  val dockerMemoryOption = "-J-XX:MaxRAMPercentage=75.0" // percentage based, never absolute -Xmx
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
