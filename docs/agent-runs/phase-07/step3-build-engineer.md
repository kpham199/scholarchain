1. **STATUS:** BLOCKED-ON. The ledger and build work is finished and `sbt quick` passed. The block is only the `sbt check` marker. I also need one human decision on `apache5-client` (see section 9).

BLOCKED-ON: sbt check marker (owner: human; replaced by sbt quick for this phase)

2. **REQUEST:** Phase 7 Step 3. Pin the AWS SDK v2 dependencies the human approved in `project/Dependencies.scala` and wire them into `storage` in `build.sbt`. Add the slf4j and SDK-core overrides on storage, rag and services. No Bedrock, no Parquet, no new Test dependencies.

3. **FILES CHANGED:**
- `C:\Users\kalvi\scholarchain\project\Dependencies.scala` (modified)
- `C:\Users\kalvi\scholarchain\build.sbt` (modified: storage settings, plus one `dependencyOverrides` line each on rag and services. Nothing else changed.)
- The working tree also has changes to `modules/core/...LoadManifest*.scala` and `docs/agent-runs/phase-07/`. They were already there before this step. They are not mine and I did not touch them.

**Exact entries added**

| Ledger entry | Artifact | Version | Scope | Rationale (in the ledger comment) |
|---|---|---|---|---|
| `Versions.awsSdk` | (all `software.amazon.awssdk`) | `2.57.11` | n/a | Published on Maven Central 2026-11-06, which is more than two weeks before pinning. It resolves both s3vectors and neptunedata. |
| `Dependencies.awsS3` | software.amazon.awssdk:s3 | Versions.awsSdk | Compile | ObjectStore adapter |
| `Dependencies.awsDynamoDb` | software.amazon.awssdk:dynamodb | Versions.awsSdk | Compile | KeyValueTables adapter |
| `Dependencies.awsNeptuneData` | software.amazon.awssdk:neptunedata | Versions.awsSdk | Compile | Graph loader and reader adapter |
| `Dependencies.awsS3Vectors` | software.amazon.awssdk:s3vectors | Versions.awsSdk | Compile | VectorIndex adapter |
| `Dependencies.awsUrlConnectionClient` | software.amazon.awssdk:url-connection-client | Versions.awsSdk | Compile | The only HTTP client, built explicitly by the adapters |
| `Dependencies.awsSts` | software.amazon.awssdk:sts | Versions.awsSdk | Runtime | The default credential chain loads STS reflectively (web identity, assume role) |
| `Dependencies.awsSdkStorage` | the six above | | | Aggregate, wired as `storage / libraryDependencies ++=` |

- **Exclusions:** `Dependencies.awsSdkHttpClientExclusions` = `software.amazon.awssdk:netty-nio-client` and `software.amazon.awssdk:apache-client`.
  - Every SDK ModuleID carries them as a per-dependency `.excludeAll(...)`, so they travel to rag and services through `dependsOn`.
  - They are also set as `storage / excludeDependencies`.
- **Overrides:** `Dependencies.runtimeOverrides` = `org.slf4j:slf4j-api:2.0.17` (Versions.slf4j, with no scope) plus 26 SDK core artifacts pinned to Versions.awsSdk:
  - annotations, arns, auth, aws-core, aws-json-protocol, aws-query-protocol, aws-xml-protocol
  - checksums, checksums-spi, endpoints-spi
  - http-auth, http-auth-aws, http-auth-aws-eventstream, http-auth-spi, http-client-spi
  - identity-spi, json-utils, metrics-spi, profiles, protocol-core, regions
  - retries, retries-spi, sdk-core, third-party-jackson-core, utils
- The overrides are applied as `dependencyOverrides ++=` on storage, rag and services.
- Not added: bedrockruntime, any Parquet library, any Test dependency.

4. **COMMANDS RUN:** Before each sbt command I ran `tasklist | grep -i -E "java|sbt"`. It printed nothing each time, so no java or sbt process was running.
- `curl -s https://repo1.maven.org/maven2/software/amazon/awssdk/{s3vectors,neptunedata,bom}/maven-metadata.xml`: exit 0
- `curl -s https://repo1.maven.org/maven2/software/amazon/awssdk/s3vectors/` (directory listing with publish dates): exit 0
- `sbt -batch -no-colors scalafmtSbt "storage/update" "storage/evicted" "rag/evicted" "services/evicted" "export storage/Runtime/dependencyClasspath" "export rag/Runtime/dependencyClasspath" "export services/Runtime/dependencyClasspath"`: exit 0
- grep and inspection of the coursier-cached POMs (`services-2.57.11.pom`, `s3-2.57.11.pom`): exit 0
- `sbt -batch -no-colors quick`: exit 0
- `git status --short; git diff --stat; git diff build.sbt`: exit 0
- `sbt check`: NOT run, per the human's instruction for this phase.

**How the version was verified (output I actually saw)**
- s3vectors maven-metadata: `<latest>2.59.7</latest>`, `<release>2.59.7</release>`, 330 versions, the first being `2.32.0`.
- neptunedata maven-metadata: `<release>2.59.7</release>`, 781 versions, the first being `2.20.138`.
- s3vectors directory listing: `href="2.57.11/" 2026-11-06`, `href="2.57.12/" 2026-11-09`, `href="2.58.0/" 2026-11-11`. I chose the newest release from before 2026-11-08 (two weeks before today, 2026-11-22).
- Resolution proof from the exported storage Runtime classpath, all resolved by coursier into the local cache:
  - `...\software\amazon\awssdk\s3vectors\2.57.11\s3vectors-2.57.11.jar`
  - `...\neptunedata\2.57.11\neptunedata-2.57.11.jar`
  - `...\s3\2.57.11\s3-2.57.11.jar`
  - `...\dynamodb\2.57.11\dynamodb-2.57.11.jar`
  - `...\url-connection-client\2.57.11\...`
  - `...\sts\2.57.11\sts-2.57.11.jar`

**Evicted and conflict evidence**
- `storage/evicted`, `rag/evicted` and `services/evicted` each reported only one conflict: `org.scala-lang:scala3-library_3:3.3.9 is selected over {3.3.1, 3.3.7}`, coming from upickle and geny. This was already the case before this step.
- No SDK version conflict and no slf4j eviction was reported.
- Every `software.amazon.awssdk` jar on all three Runtime classpaths is `-2.57.11` (51, 52 and 55 entries). There are no mixed SDK versions.
- slf4j: only `slf4j-api-2.0.17.jar` is present on storage, rag and services. services also has `logback-classic-1.5.38` and `logback-core-1.5.38`, which matches.
- Jackson: only the shaded `third-party-jackson-core-2.57.11.jar`. No `com.fasterxml.jackson` jar.
- Netty: no netty jar on any of the three classpaths, so the exclusion works.
- `apache-client`: absent. In `s3-2.57.11.pom` it is declared only with `<scope>test</scope>`.
- **Still present:** `apache5-client-2.57.11.jar`, `httpclient5-5.6.4.jar`, `httpcore5-5.4.3.jar` and `httpcore5-h2-5.4.3.jar`, on the Runtime classpath of storage, rag and services.
  - Source: the parent `services-2.57.11.pom` declares `<artifactId>apache5-client</artifactId> ... <scope>runtime</scope>` next to `netty-nio-client` (runtime).
  - `apache5-client` is a different artifact from the approved `apache-client` exclusion, so I did not exclude it (see section 9).
- Also present: `crt-core-2.57.11.jar` (small SDK SPI jar, not the native CRT), `reactive-streams-1.0.4.jar`, and `eventstream` and `utils-lite` at 2.57.11.
- Scala 3: all of these are plain Java artifacts with no `_2.13` or `_3` suffix, so there is no cross-version issue. The only Scala 2.13 jar is `scala-library-2.13.18`, which is the normal Scala 3 runtime dependency.

5. **TESTS:** `sbt quick` (= `Test/compile; testQuick`) passed. Result lines:
- `[success] Total time: 8 s, completed Nov 22, 2026, 3:05:04 AM` (Test/compile)
- `[info] Passed: Total 0, Failed 0, Errors 0, Passed 0`, printed nine times
- `[success] Total time: 2 s, completed Nov 22, 2026, 3:05:07 AM`

testQuick ran 0 tests: no tests had failed before and none of their inputs changed, so nothing was selected. This shows that every module and its tests compile with the new classpath. It does not show that the suites pass. `sbt check` was NOT RUN, per the human.

6. **PROVENANCE:**
- Inputs: `docs/agent-runs/phase-07/step2-storage-engineer-dependency-note.md` and `docs/agent-runs/phase-07/decisions-2026-11-22.md` (decision 2, "Approve, no Bedrock").
- Version evidence: Maven Central metadata and listings fetched 2026-11-22, and the coursier cache at `C:\Users\kalvi\AppData\Local\Coursier\Cache\v1\https\repo1.maven.org\maven2\software\amazon\awssdk\`.
- Environment: sbt 1.13.1, Microsoft Java 17.0.21.1, Scala 3.3.9.
- Raw logs: `C:\Users\kalvi\AppData\Local\Temp\claude\34076d5e59219357\148064fc-3f11-4488-844d-028e8c55d5b2\scratchpad\deps.log` and `C:\Users\kalvi\AppData\Local\Temp\claude\34076d5e59219357\148064fc-3f11-4488-844d-028e8c55d5b2\scratchpad\quick.log`.
- No AWS service was called.

7. **ROUTED OUT:**
- The PostToolUse format hook could not format either file because the scalafmt CLI is not on PATH. I formatted them with `sbt scalafmtSbt` instead, which formats only `build.sbt` and `project/*.scala`. The tooling gap belongs to factory-engineer / the human.
- From now on, `Versions.awsSdk` value bumps belong to dependency-updater.

8. **BLOCKED-ON:** sbt check marker (owner: human; replaced by sbt quick for this phase). The human refreshes the marker with `bash .claude/hooks/verify-tests-ran.sh run`, as recorded in decision 1.

9. **RISKS AND FOLLOW-UPS:**
- **Human decision: `apache5-client`.** SDK 2.57.11 declares `apache5-client` (Apache HttpClient 5) at runtime in its services parent POM. The approved exclusion list names only `apache-client` and `netty-nio-client`, so `apache5-client` and three httpcomponents 5 jars are still on the Runtime classpath of storage, rag and services. Adapters that build `UrlConnectionHttpClient` explicitly behave the same either way. Two harms:
  - The extra jars end up in the services image.
  - SPI discovery could pick Apache5 if an adapter ever forgets to set the client.
  - Fix, if approved: one more `ExclusionRule("software.amazon.awssdk", "apache5-client")` in the ledger.
- `sbt check` has not run after this change, so formatting check, the contract tests and the full test run are unconfirmed. testQuick ran 0 tests.
- `runtimeOverrides` pins 26 named SDK core artifacts. Overrides for artifacts that are not on the classpath do nothing. If a future SDK adds new core modules, they are not pinned by name, but they still come in at the single `Versions.awsSdk` through the service artifacts.
- `crt-core` is on the classpath as a small SPI jar. No native CRT is pulled in.
- When `tests` later depends on storage together with hadoop test->test, check the slf4j and httpclient classpath there.
