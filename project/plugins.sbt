// Plugin versions cannot live in project/Dependencies.scala: plugins load before that file is
// compiled. They are named vals here so dependency-updater can still change plain values.
val sbtScalafmtVersion       = "2.6.2"
val sbtAssemblyVersion       = "2.5.0"
val sbtNativePackagerVersion = "1.13.0"

addSbtPlugin("org.scalameta"  % "sbt-scalafmt"        % sbtScalafmtVersion)
addSbtPlugin("com.eed3si9n"   % "sbt-assembly"        % sbtAssemblyVersion)
addSbtPlugin("com.github.sbt" % "sbt-native-packager" % sbtNativePackagerVersion)
