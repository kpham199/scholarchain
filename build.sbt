// ScholarChain multi-module build. All versions come from project/Dependencies.scala.
// Module edges follow the boundary table in CLAUDE.md exactly. Nothing depends on services.
// Environment variables read by this build: none.

import com.typesafe.sbt.packager.docker.ExecCmd

ThisBuild / scalaVersion := Versions.scala3
ThisBuild / organization := "org.scholarchain"
ThisBuild / version      := "0.1.0-SNAPSHOT"
ThisBuild / scalacOptions ++= Seq("-deprecation", "-feature", "-unchecked")

val contractTest =
  taskKey[Unit]("Run contract tests (names ending ContractSpec or ContractTest); no AWS.")
val markTestRun = taskKey[Unit]("Final gate of check: runs only after every test task passed.")

// Shared settings for every module: one test framework, Test scope, forked test JVMs.
lazy val commonSettings = Seq(
  libraryDependencies += Dependencies.scalatest,
  Test / fork  := true,
  contractTest := (Test / testOnly).toTask(" *ContractSpec *ContractTest").value
)

// Fat job artifacts for the Hadoop and Spark clusters. Provided dependencies are not bundled.
lazy val jobAssemblySettings = Seq(
  assembly / assemblyMergeStrategy := {
    case PathList("META-INF", "services", _*) => MergeStrategy.concat
    case PathList("META-INF", _*)             => MergeStrategy.discard
    case "module-info.class"                  => MergeStrategy.discard
    case _                                    => MergeStrategy.first
  }
)

// Image build step for query-api: /bin/bash must exist and support /dev/tcp, because the ECS
// liveness check is `/bin/bash -c "exec 3<>/dev/tcp/127.0.0.1/<port> ..."`. A connect to closed
// port 1 on loopback answers "Connection refused" when /dev/tcp works, and "No such file or
// directory" when it does not. Exec form, so no /bin/sh is involved; no double quotes inside.
lazy val bashDevTcpCheck = ExecCmd(
  "RUN",
  "/bin/bash",
  "-c",
  "out=$( (exec 3<>/dev/tcp/127.0.0.1/1) 2>&1 ) && exit 0; case $out in *refused*) exit 0 ;; esac; " +
    "echo bash-dev-tcp-check failed: $out >&2; exit 1"
)

lazy val core = (project in file("modules/core"))
  .settings(commonSettings, libraryDependencies += Dependencies.upickle)

lazy val hadoop = (project in file("modules/hadoop"))
  .dependsOn(core)
  .settings(
    commonSettings,
    jobAssemblySettings,
    libraryDependencies ++= Seq(
      Dependencies.hadoopClientApi,
      Dependencies.hadoopClientRuntime,
      Dependencies.slf4jApi,
      Dependencies.jclOverSlf4j,
      Dependencies.logback // Runtime scope, also on the Test classpath (logback-test.xml)
    ),
    // Windows-only test sources (a small Java shim). Mixed Java/Scala is sbt's default.
    Test / unmanagedSourceDirectories ++= {
      if (sys.props("os.name").startsWith("Windows"))
        Seq(baseDirectory.value / "src" / "test-windows")
      else Nil
    },
    assembly / assemblyJarName := "scholarchain-hadoop-job.jar"
  )

lazy val entityResolution = (project in file("modules/entity-resolution"))
  .dependsOn(core)
  .settings(commonSettings)

lazy val sparkAnalytics = (project in file("modules/spark"))
  .dependsOn(core, entityResolution)
  .settings(
    commonSettings,
    jobAssemblySettings,
    assembly / assemblyJarName := "scholarchain-spark-job.jar",
    libraryDependencies += Dependencies.sparkSql,
    // Spark brings scala-xml_2.13; ScalaTest brings scala-xml_3. Keep only the 2.13 jar here.
    excludeDependencies += ExclusionRule("org.scala-lang.modules", "scala-xml_3"),
    // Spark on Java 17 needs these module opens in forked test JVMs.
    Test / javaOptions ++= Seq(
      "--add-opens=java.base/java.lang=ALL-UNNAMED",
      "--add-opens=java.base/java.nio=ALL-UNNAMED",
      "--add-opens=java.base/java.util=ALL-UNNAMED",
      "--add-opens=java.base/sun.nio.ch=ALL-UNNAMED"
    )
  )

// storage holds the only AWS SDK dependencies (S3, DynamoDB, Neptune data API, S3 Vectors)
// and the Parquet reader for job outputs.
lazy val storage = (project in file("modules/storage"))
  .enablePlugins(JavaAppPackaging, DockerPlugin)
  .dependsOn(core)
  .settings(
    commonSettings,
    libraryDependencies ++= Dependencies.awsSdkStorage,
    // Parquet reading: parquet-hadoop at Spark's version, no Avro, no hadoop-aws. See the ledger.
    libraryDependencies ++= Dependencies.parquetStorage,
    // Belt and braces with the per-dependency exclusions in the ledger: url-connection-client only.
    excludeDependencies ++= Dependencies.awsSdkHttpClientExclusions,
    dependencyOverrides ++= Dependencies.runtimeOverrides,
    // The loader image (LoaderMain). Packaging adds no module edge and changes no library jar.
    Compile / mainClass  := Some(Packaging.loaderMainClass),
    executableScriptName := Packaging.loaderImage,
    Docker / packageName := Packaging.loaderImage,
    dockerBaseImage      := Packaging.dockerBaseImage,
    Docker / daemonUser  := Packaging.dockerUser,
    dockerExposedPorts   := Nil,
    // Exec form; the trailing "--" makes the start script stop reading its own options, so every
    // container Command argument (Step Functions overrides CMD) reaches LoaderMain unchanged.
    dockerEntrypoint := Seq(s"/opt/docker/bin/${Packaging.loaderImage}", "--"),
    dockerCmd        := Nil,
    Universal / javaOptions ++= Packaging.loaderJavaOptions,
    // Ship snappy-java's native library inside the image (loaded via the -D options above).
    Universal / mappings += {
      val entry = "org/xerial/snappy/native/Linux/x86_64/libsnappyjava.so"
      val jar   = (Runtime / dependencyClasspath).value
        .map(_.data)
        .find(f => f.getName.startsWith("snappy-java") && f.getName.endsWith(".jar"))
        .getOrElse(sys.error("snappy-java jar not found on the storage Runtime classpath"))
      val outDir = target.value / "snappy-native"
      IO.delete(outDir)
      IO.createDirectory(outDir)
      val extracted = IO.unzip(jar, outDir, (name: String) => name == entry)
      if (extracted.isEmpty)
        sys.error(s"$entry is missing from ${jar.getName}; cannot ship the snappy native library")
      (outDir / entry) -> "native/libsnappyjava.so"
    }
  )

lazy val rag = (project in file("modules/rag"))
  .dependsOn(core, storage)
  .settings(commonSettings, dependencyOverrides ++= Dependencies.runtimeOverrides)

// services is the only HTTP layer. No HTTP library is declared yet: service-engineer chooses one
// and asks for it to be added to the ledger. It is packaged as the query-api image; storage is
// packaged as the loader image. Both are sbt-native-packager images (packaging/images.tsv).
lazy val services = (project in file("modules/services"))
  .enablePlugins(JavaAppPackaging, DockerPlugin)
  .dependsOn(core, rag, storage)
  .settings(
    commonSettings,
    libraryDependencies += Dependencies.logback,
    dependencyOverrides ++= Dependencies.runtimeOverrides,
    Compile / mainClass  := Some(Packaging.queryApiMainClass),
    executableScriptName := Packaging.queryApiImage,
    Docker / packageName := Packaging.queryApiImage,
    dockerBaseImage      := Packaging.dockerBaseImage,
    Docker / daemonUser  := Packaging.dockerUser,
    dockerExposedPorts   := Seq(Packaging.queryApiPort),
    dockerEntrypoint     := Seq(s"/opt/docker/bin/${Packaging.queryApiImage}"),
    dockerCmd            := Nil,
    // The ECS liveness check runs /bin/bash with /dev/tcp (infra/terraform/modules/runtime).
    // This build step fails the image build unless exactly that works in the image.
    dockerCommands := {
      val (before, after) = dockerCommands.value.span {
        case ExecCmd("ENTRYPOINT", _*) => false
        case _                         => true
      }
      before ++ Seq(bashDevTcpCheck) ++ after
    },
    Universal / javaOptions ++= Packaging.queryApiJavaOptions
  )

// Top-level tests/ project: may depend on any module (CLAUDE.md). Core, hadoop, storage,
// entity-resolution, spark, rag and services for now; add more with `.dependsOn(...)`.
// `hadoop % "compile->compile;test->test"` also brings the Test-scope Hadoop jars
// (client-runtime, slf4j) for running MapReduce there.
// `storage % "compile->compile;test->test"` brings storage's in-memory fakes and fixtures.
// Never published, and not part of any assembly.
lazy val tests = (project in file("tests"))
  .dependsOn(
    core,
    hadoop  % "compile->compile;test->test",
    storage % "compile->compile;test->test",
    entityResolution,
    sparkAnalytics,
    rag,
    services
  )
  .settings(
    commonSettings,
    publish / skip := true,
    // Provided jars do not travel across dependsOn, so the Hadoop API jar is repeated here.
    libraryDependencies += Dependencies.hadoopClientApi,
    // Same classpath rules as storage: url-connection-client only, slf4j-api and SDK core aligned.
    excludeDependencies ++= Dependencies.awsSdkHttpClientExclusions,
    dependencyOverrides ++= Dependencies.runtimeOverrides
  )

lazy val allModules =
  ScopeFilter(
    inProjects(core, hadoop, entityResolution, sparkAnalytics, storage, rag, services, tests)
  )

lazy val root = (project in file("."))
  .aggregate(core, hadoop, entityResolution, sparkAnalytics, storage, rag, services, tests)
  .settings(
    name           := "scholarchain",
    publish / skip := true,
    // Ordered strictly after every module's tests: the task graph runs the tests first, and a
    // failing test fails this task before its body executes. It writes nothing to disk. The
    // test-run marker is written by `bash .claude/hooks/verify-tests-ran.sh run`, which runs
    // `sbt check` and writes the marker only if sbt exits 0 with success output and the source
    // fingerprint is unchanged between the start and end of the run. (A plain foreground
    // `sbt check` is still recorded by the PostToolUse `record` mode.)
    markTestRun := {
      (Test / test).all(allModules).value
      streams.value.log.info("markTestRun: formatting, compilation and all tests passed.")
    }
  )

// fmt: rewrite formatting. check: the repository definition of done (never weaken it).
// check = format checks, compile of every module incl. tests, contract tests, then markTestRun,
// whose dependency `(Test / test).all(allModules)` runs every test of every module exactly once.
// There is no standalone `test` step: a separate alias command would re-run every suite. A
// failing test fails markTestRun, so it fails check. It needs no Docker and no AWS.
addCommandAlias("fmt", "scalafmtAll; scalafmtSbt")
addCommandAlias(
  "check",
  "scalafmtCheckAll; scalafmtSbtCheck; Test/compile; contractTest; markTestRun"
)
// quick: fast local iteration only. NOT the definition of done and never runs markTestRun.
// testQuick reruns only failed tests and tests whose dependencies changed. Formatting is not
// checked. `sbt check` is still required: the Stop hook only accepts a successful `sbt check`.
// Module-scoped form: sbt "sparkAnalytics/testQuick" (or "core/testQuick", etc.).
addCommandAlias("quick", "Test/compile; testQuick")
// packageJobs: fat jars for the Hadoop and Spark jobs (Provided dependencies excluded).
addCommandAlias("packageJobs", "hadoop/assembly; sparkAnalytics/assembly")
// dockerStage: writes both image build contexts (Dockerfile + files) without Docker:
// modules/services/target/docker/stage (query-api) and modules/storage/target/docker/stage (loader).
addCommandAlias("dockerStage", "services/Docker/stage; storage/Docker/stage")
// dockerLocal: builds both images into the local Docker daemon. Needs Docker; not part of check.
addCommandAlias("dockerLocal", "services/Docker/publishLocal; storage/Docker/publishLocal")
