// ScholarChain multi-module build. All versions come from project/Dependencies.scala.
// Module edges follow the boundary table in CLAUDE.md exactly. Nothing depends on services.
// Environment variables read by this build: none.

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

lazy val core = (project in file("modules/core"))
  .settings(commonSettings, libraryDependencies += Dependencies.upickle)

lazy val hadoop = (project in file("modules/hadoop"))
  .dependsOn(core)
  .settings(
    commonSettings,
    jobAssemblySettings,
    libraryDependencies += Dependencies.hadoopClientApi,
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

lazy val storage = (project in file("modules/storage"))
  .dependsOn(core)
  .settings(commonSettings)

lazy val rag = (project in file("modules/rag"))
  .dependsOn(core, storage)
  .settings(commonSettings)

// services is the only HTTP layer. No HTTP library is declared yet: service-engineer chooses one
// and asks for it to be added to the ledger. It is also the only module packaged as a container.
lazy val services = (project in file("modules/services"))
  .enablePlugins(JavaAppPackaging, DockerPlugin)
  .dependsOn(core, rag, storage)
  .settings(
    commonSettings,
    libraryDependencies += Dependencies.logback,
    Docker / packageName := "scholarchain-services",
    dockerBaseImage      := Packaging.dockerBaseImage,
    Docker / daemonUser  := Packaging.dockerUser,
    Universal / javaOptions += Packaging.dockerMemoryOption
  )

lazy val allModules =
  ScopeFilter(inProjects(core, hadoop, entityResolution, sparkAnalytics, storage, rag, services))

lazy val root = (project in file("."))
  .aggregate(core, hadoop, entityResolution, sparkAnalytics, storage, rag, services)
  .settings(
    name           := "scholarchain",
    publish / skip := true,
    // Ordered strictly after every module's tests: the task graph runs the tests first, and a
    // failing test fails this task before its body executes. It writes nothing to disk. The Stop
    // hook records the test-run marker itself when it observes the exact `sbt check` succeed.
    markTestRun := {
      (Test / test).all(allModules).value
      streams.value.log.info("markTestRun: formatting, compilation and all tests passed.")
    }
  )

// fmt: rewrite formatting. check: the repository definition of done (never weaken it).
// check = format checks, compile of every module incl. tests, all tests, contract tests, then
// markTestRun last. It needs no Docker and no AWS.
addCommandAlias("fmt", "scalafmtAll; scalafmtSbt")
addCommandAlias(
  "check",
  "scalafmtCheckAll; scalafmtSbtCheck; Test/compile; test; contractTest; markTestRun"
)
// packageJobs: fat jars for the Hadoop and Spark jobs (Provided dependencies excluded).
addCommandAlias("packageJobs", "hadoop/assembly; sparkAnalytics/assembly")
// dockerLocal: builds the services image into the local Docker daemon. Needs Docker; not part of check.
addCommandAlias("dockerLocal", "services/Docker/publishLocal")
