package scholarchain.storage

import scholarchain.core.*
import scholarchain.core.Validation.*

/** Marker for in-memory port implementations. Production adapters never extend it. */
trait LocalFake

/** Capability that enables [[LoadMode.LocalFakeTest]]. Its constructor is private to the storage
  * package, no config key maps to it, and [[LoadGuard]] accepts it only when every port of the load
  * is a [[LocalFake]].
  */
final class LocalFakeOptIn private[storage] ()

/** How a loader treats the recorded code version. */
enum LoadMode:
  /** The only mode production code can construct: dirty code versions are refused. */
  case Production

  /** Test-only: a dirty code version is accepted, but only when every port is a [[LocalFake]]. */
  case LocalFakeTest(optIn: LocalFakeOptIn)

/** Preconditions every loader checks before any write.
  *
  *   1. The manifest passes the core load-manifest validation (`LoadManifest.validator`; not
  *      re-implemented here) and targets the loader's store.
  *   2. The recorded code version is clean: exactly 7 to 40 lower-case hex digits. A `-dirty`
  *      suffix, or any other shape (for example `unknown`, `uncommitted`), is refused.
  *
  * Exception: [[LoadMode.LocalFakeTest]] accepts a dirty version, and only when every port passed
  * is a [[LocalFake]]. So even a constructed opt-in cannot load dirty data into a real store.
  */
object LoadGuard:
  private val CleanCommit = "[0-9a-f]{7,40}"

  def isClean(codeVersion: String): Boolean =
    codeVersion != null && codeVersion.matches(CleanCommit)

  def admit(
      manifest: LoadManifest,
      expected: LoadTarget,
      mode: LoadMode,
      ports: Seq[Any]
  ): Either[LoadRefusal, LoadManifest] =
    if manifest == null then
      Left(
        LoadRefusal.ManifestInvalid(
          List(ValidationError("$", ValidationCode.MissingRequired, "manifest is null"))
        )
      )
    else
      manifest.validate match
        case errs if errs.nonEmpty            => Left(LoadRefusal.ManifestInvalid(errs))
        case _ if manifest.target != expected =>
          Left(LoadRefusal.WrongTarget(expected, manifest.target))
        case _ =>
          versionCheck(
            manifest.provenance.codeVersion,
            mode,
            ports,
            LoadRefusal.DirtyCodeVersion(_)
          )
            .map(_ => manifest)

  /** The storage loader's own code version (the git commit of the storage build, passed to the
    * loader as a constructor argument). Same clean-hex rule and the same local-fake exception as
    * the input code version. Every loader calls this right after [[admit]], before any write.
    */
  def admitLoader(
      loaderCodeVersion: String,
      mode: LoadMode,
      ports: Seq[Any]
  ): Either[LoadRefusal, String] =
    versionCheck(loaderCodeVersion, mode, ports, LoadRefusal.DirtyLoaderCodeVersion(_))

  private def versionCheck(
      cv: String,
      mode: LoadMode,
      ports: Seq[Any],
      dirty: String => LoadRefusal
  ): Either[LoadRefusal, String] =
    if isClean(cv) then Right(cv)
    else
      mode match
        case LoadMode.Production       => Left(dirty(cv))
        case LoadMode.LocalFakeTest(_) =>
          val real = ports.filterNot(_.isInstanceOf[LocalFake])
          if real.isEmpty then Right(cv)
          else
            Left(
              LoadRefusal.UnsafeTestMode(
                s"local-fake test mode with non-fake ports: ${real.map(_.getClass.getName).mkString(", ")}"
              )
            )

  /** Parse and admit a manifest from its JSON text (core reader validates). */
  def admitJson(
      json: String,
      expected: LoadTarget,
      mode: LoadMode,
      ports: Seq[Any]
  ): Either[LoadRefusal, LoadManifest] =
    LoadManifest.read(json) match
      case Left(errs) => Left(LoadRefusal.ManifestInvalid(errs))
      case Right(m)   => admit(m, expected, mode, ports)

  /** Read and check every table of an admitted manifest.
    *
    * Heap: every table's rows are held at once until the load ends, so the loader needs about the
    * sum over `manifest.tables` of `rows` times the decoded row size (JVM objects of every cell,
    * typically several times the Parquet bytes), plus the transient per-file bound of
    * [[ParquetRowSource]] (`maxObjectBytes` plus `maxUncompressedBytes`). There is deliberately no
    * limit here: size the loader task's memory from the manifests' `rows`.
    */
  def readTables(
      manifest: LoadManifest,
      source: TableRowSource
  ): Either[LoadRefusal, Map[String, Seq[Row]]] =
    manifest.tables.foldLeft[Either[LoadRefusal, Map[String, Seq[Row]]]](Right(Map.empty)) {
      (acc, t) =>
        acc.flatMap { m =>
          source.rows(manifest, t) match
            case Left(msg)   => Left(LoadRefusal.SourceFailed(t.table, msg))
            case Right(rows) =>
              RowChecks.checkTable(t, rows) match
                case Left(es) => Left(LoadRefusal.TableInvalid(t.table, es))
                case Right(r) => Right(m + (t.table -> r))
        }
    }
