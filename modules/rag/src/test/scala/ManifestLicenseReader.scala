package scholarchain.rag

import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, Path, Paths}
import scala.jdk.CollectionConverters.*

/** Test-only reader of the `license_*` fields of `datasets/dataset-manifest.yaml`. It is a line
  * reader for the manifest's fixed layout (sources at `  - id: <id>`, license fields at four
  * spaces), not a YAML parser; production code receives the fields from its caller.
  */
object ManifestLicenseReader:
  val RelativePath = "datasets/dataset-manifest.yaml"

  private val SourceLine = "^  - id: (\\S+)\\s*$".r
  private val FieldLine  = "^    (license_[a-z_]+): (.*)$".r
  private val DateLine   = "^manifest_date: (\\S+)\\s*$".r

  /** Walks up from the working directory (forked test JVMs start in the module directory). */
  def locate(): Path =
    Iterator
      .iterate(Paths.get("").toAbsolutePath)(_.getParent)
      .takeWhile(_ != null)
      .map(_.resolve(RelativePath))
      .find(Files.isRegularFile(_))
      .getOrElse(sys.error(s"$RelativePath not found above ${Paths.get("").toAbsolutePath}"))

  private def unquote(v: String): String =
    val t = v.trim
    if t.length >= 2 && t.startsWith("\"") && t.endsWith("\"") then
      t.substring(1, t.length - 1).replace("\\\"", "\"").replace("\\\\", "\\")
    else t

  def load(): LicenseManifest =
    val lines   = Files.readAllLines(locate(), UTF_8).asScala.toList
    val date    = lines.collectFirst { case DateLine(d) => d }.getOrElse(sys.error("no date"))
    var current = Option.empty[String]
    val fields  = scala.collection.mutable.LinkedHashMap.empty[String, Map[String, String]]
    lines.foreach {
      case SourceLine(id) =>
        current = Some(id)
        fields(id) = Map.empty
      case FieldLine(k, v) if current.nonEmpty =>
        val id = current.get
        fields(id) = fields(id) + (k -> unquote(v))
      case l if !l.startsWith("    ") && !l.startsWith("  - ") && l.nonEmpty => current = None
      case _                                                                 => ()
    }
    LicenseManifest(
      RelativePath,
      date,
      fields.toList.map((id, fs) =>
        ManifestLicense(id, fs.filter((k, _) => TextPolicy.LicenseFields.contains(k)))
      )
    )
