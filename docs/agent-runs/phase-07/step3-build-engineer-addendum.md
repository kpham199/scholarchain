ADDENDUM (Phase 7 Step 3, apache5-client exclusion)

`apache5-client`, `httpclient5` and both `httpcore5` jars are now gone from the storage, rag and services Runtime classpaths. No other jar was removed and none was added. Nothing was compiled or tested: as instructed, I did not run `sbt quick` or `sbt check`.

STATUS: BLOCKED-ON (only the `sbt check` marker).

FILES CHANGED:
- `C:\Users\kalvi\scholarchain\project\Dependencies.scala`: added `ExclusionRule("software.amazon.awssdk", "apache5-client")` to `awsSdkHttpClientExclusions`, with a one-line comment. Every SDK ModuleID applies that list per dependency through `.excludeAll(...)`. `storage / excludeDependencies ++= Dependencies.awsSdkHttpClientExclusions` uses the same list, so no edit to `build.sbt` was needed.
- `build.sbt`: not changed in this addendum.

COMMANDS RUN:
- `tasklist | grep -i -E "java|sbt"`: printed nothing, so no java or sbt process was running.
- `sbt -batch -no-colors scalafmtSbt "export storage/Runtime/dependencyClasspath" "export rag/Runtime/dependencyClasspath" "export services/Runtime/dependencyClasspath"`: exit 0. Output included `[info] scalafmt: Formatting 1 Scala sources` / `Formatting 2 Scala sources` and `[success] Total time: 8 s, completed Nov 22, 2026, 3:08:14 AM`.
- I compared each new classpath against the export from the earlier run with `diff`.

OBSERVED EVIDENCE (jar file names, before vs after):

| Project | Jars before | Jars after | Removed |
|---|---|---|---|
| storage | 51 | 47 | `apache5-client-2.57.11.jar`, `httpclient5-5.6.4.jar`, `httpcore5-5.4.3.jar`, `httpcore5-h2-5.4.3.jar` |
| rag | 52 | 48 | the same 4 jars |
| services | 55 | 51 | the same 4 jars |

- `diff` shows only those four removals in each project.
- A grep for `apache|httpc|netty` on all three new classpaths found nothing.
- Everything else is unchanged. That includes `url-connection-client`, `sts`, `slf4j-api-2.0.17`, logback on services, and every SDK jar still at 2.57.11.
- Raw log: `C:\Users\kalvi\AppData\Local\Temp\claude\34076d5e59219357\148064fc-3f11-4488-844d-028e8c55d5b2\scratchpad\deps2.log`

TESTS: NOT RUN, as instructed. Step 5 will compile everything.

RISKS:
- The decisions file says "exclude netty-nio-client and apache-client". I made this change on your reading that the approval covers all "Netty and Apache HTTP clients". Please record that reading in the phase evidence so the human can confirm it.
- The scalafmt CLI is still not on PATH, so the format hook cannot run. I formatted with `sbt scalafmtSbt` instead (routed to factory-engineer / human, as before).

BLOCKED-ON: sbt check marker (owner: human; replaced by sbt quick for this phase)
