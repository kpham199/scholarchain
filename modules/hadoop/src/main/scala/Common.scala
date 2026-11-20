package scholarchain.hadoop

import java.nio.charset.StandardCharsets.UTF_8
import org.apache.hadoop.conf.Configuration
import org.apache.hadoop.io.Text
import org.apache.hadoop.mapreduce.Partitioner
import scholarchain.core.*
import scholarchain.core.Validation.*
import upickle.default.*

/** Names of the Hadoop counters. Group `scholarchain` holds totals, `scholarchain.gauge` holds
  * per-task maxima named `<gauge>.p<partition>` (the driver takes the maximum over partitions),
  * `dataset.<id>` holds per-dataset input, accepted and rejected.
  */
object Counters:
  val Group                            = "scholarchain"
  val GaugeGroup                       = "scholarchain.gauge"
  def datasetGroup(id: String): String = s"dataset.$id"

  val Input            = "input"
  val Accepted         = "accepted"
  val Rejected         = "rejected"
  val Duplicate        = "duplicate"
  val Conflict         = "conflict"
  val OversizeBlock    = "oversize_block"
  val OversizeTeam     = "oversize_team"
  val OversizeGroup    = "oversize_group"
  val EmittedPair      = "emitted_pair"
  val MissingKey       = "missing_key"
  val SchemaFailure    = "schema_failure"
  val EditorIgnored    = "editor_ignored"
  val NonWorkRecord    = "non_work_record"
  val NoAuthorWork     = "no_author_work"
  val SelfPairSkipped  = "self_pair_skipped"
  val OrphanMention    = "orphan_mention"
  val OrcidInvalid     = "orcid_invalid"
  val KeysTruncated    = "block_keys_truncated"
  val SameWorkPair     = "same_work_pair_skipped"
  val EmittedCandidate = "emitted_candidate"
  val MergedCandidate  = "merged_candidate"
  val MaxTeamSize      = "max_team_size"
  val MaxPairExpansion = "max_pair_expansion"
  val MaxBlockSize     = "max_block_size"

/** Job settings that every task needs, carried in the Hadoop Configuration. Only values; no
  * secrets. All numeric limits come from core's [[HadoopSettings]] (config loader).
  */
final case class RunParams(
    settings: HadoopSettings,
    codeVersion: String,
    snapshotSlug: String,
    logicalRoot: String,
    datasetVersions: Map[String, String]
)

object RunParams:
  private val P = "scholarchain."

  def write(conf: Configuration, p: RunParams): Unit =
    conf.setInt(P + "blockMaxSize", p.settings.blockMaxSize)
    conf.setInt(P + "blockMaxKeys", p.settings.blockMaxKeysPerMention)
    conf.setInt(P + "teamMaxSize", p.settings.teamMaxSize)
    conf.setInt(P + "maxRecordBytes", p.settings.maxRecordBytes)
    conf.setInt(P + "excerptChars", p.settings.rejectMaxExcerptChars)
    conf.setInt(P + "partitions", p.settings.partitions)
    conf.set(P + "policyVersion", p.settings.policyVersion)
    conf.set(P + "codeVersion", p.codeVersion)
    conf.set(P + "snapshotSlug", p.snapshotSlug)
    conf.set(P + "logicalRoot", p.logicalRoot)
    p.datasetVersions.foreach((id, v) => conf.set(P + "version." + id, v))

  def read(conf: Configuration): RunParams =
    def i(k: String) = conf.getInt(P + k, -1)
    val versions     = List("dblp", "openalex", "crossref", "orcid").flatMap { id =>
      Option(conf.get(P + "version." + id)).map(id -> _)
    }.toMap
    RunParams(
      HadoopSettings(
        i("blockMaxSize"),
        i("blockMaxKeys"),
        i("teamMaxSize"),
        i("maxRecordBytes"),
        i("excerptChars"),
        i("partitions"),
        conf.get(P + "policyVersion")
      ),
      conf.get(P + "codeVersion"),
      conf.get(P + "snapshotSlug"),
      conf.get(P + "logicalRoot"),
      versions
    )

/** Path-safe snapshot label: lower-case, non-alphanumerics to `-`, at most 40 characters, plus the
  * first 8 hex characters of the SHA-256 of the full version string.
  */
object Slug:
  def of(version: String): String =
    val base = version.toLowerCase(java.util.Locale.ROOT).replaceAll("[^a-z0-9]+", "-")
    val b    = base.stripPrefix("-").take(40).stripSuffix("-")
    s"${if b.isEmpty then "snapshot" else b}-${Hashing.sha256Hex(version).take(8)}"

/** Provenance helpers. Record provenance never contains the run ID or nonce, so repeated runs on
  * the same input give identical records.
  */
object Prov:
  def forRecord(
      p: RunParams,
      datasetId: String,
      jobName: String,
      kind: String,
      extra: Map[String, String] = Map.empty
  ): Provenance =
    Provenance(
      datasetId,
      p.datasetVersions.getOrElse(datasetId, "UNKNOWN"),
      p.codeVersion,
      Map("job" -> jobName) ++ extra,
      s"${p.logicalRoot}/$kind"
    )

  /** Derive provenance for a record produced from an input record that has `base`. */
  def derive(
      base: Provenance,
      p: RunParams,
      jobName: String,
      kind: String,
      extra: Map[String, String] = Map.empty
  ): Provenance =
    Provenance(
      base.datasetId,
      base.datasetVersion,
      p.codeVersion,
      base.parameters.values ++ Map("job" -> jobName) ++ extra,
      s"${p.logicalRoot}/$kind"
    )

/** Encoded form of "this input split could not be turned into a normal record", carried in the Text
  * value from a record reader to its mapper.
  */
object Sentinel:
  private val Mark = '\u0000'
  private val Sep  = '\u0001'

  final case class Bad(kind: String, detail: String, size: Long, sha: String, excerpt: String)

  def encode(b: Bad): String =
    s"$Mark${b.kind}$Sep${b.detail}$Sep${b.size}$Sep${b.sha}$Sep${b.excerpt}"

  def decode(s: String): Option[Bad] =
    if s.nonEmpty && s.charAt(0) == Mark then
      val a = s.substring(1).split(Sep.toString, 5)
      if a.length == 5 then Some(Bad(a(0), a(1), a(2).toLongOption.getOrElse(0L), a(3), a(4)))
      else Some(Bad("malformed", "bad sentinel", 0L, Hashing.sha256Hex(s), ""))
    else None

  /** A normal record together with the SHA-256 of its ORIGINAL raw bytes (a reject must hash the
    * file bytes, which are not recoverable from the decoded text for non-UTF-8 files).
    */
  def rec(text: String, sha: String, size: Long): String = encode(Bad("rec", "", size, sha, text))

/** The documented partitioner. Partition = [[Hashing.partition]] of the partition key, so every
  * record about one work lands on the same partition in every job and the same function is
  * available to Spark and loaders.
  *
  * Key shapes (all jobs): `[tag TAB] primary [SEP rest]`. The partition key is `primary`; when
  * `primary` is a mention ref (`mref:<workId>#<n>`) it is reduced to its work ID.
  */
object PartitionKeys:
  def of(key: String): String =
    val t       = key.indexOf('\t')
    val rest    = if t >= 0 then key.substring(t + 1) else key
    val primary = rest.takeWhile(_ != '\u0001')
    if primary.startsWith("mref:") && primary.contains('#') then
      primary.substring(5, primary.lastIndexOf('#'))
    else primary

class StableIdPartitioner extends Partitioner[Text, Text]:
  override def getPartition(key: Text, value: Text, numPartitions: Int): Int =
    Hashing.partition(PartitionKeys.of(key.toString), numPartitions)

/** JSON helpers. */
object Js:
  def sha(s: String): String = Hashing.sha256Hex(s.getBytes(UTF_8))

  /** Sort and distinct by the core identifier order. */
  def sortedDistinct(xs: Iterable[String]): Vector[String] =
    xs.toVector.distinct.sorted(using IdOrder)

  /** Prefix of at most `n` chars that does not end inside a surrogate pair. */
  def excerpt(s: String, n: Int): String =
    if s.length <= n then s
    else if n > 0 && Character.isHighSurrogate(s.charAt(n - 1)) then s.substring(0, n - 1)
    else s.substring(0, n)

/** Builds validated, serialized records and reject records. */
object Make:
  def emit[A: Validator: Writer](a: A): Either[List[ValidationError], String] =
    a.validated.map(v => Wire.write(v))

  def reject(
      p: RunParams,
      prov: Provenance,
      jobName: String,
      reason: RejectReason,
      detail: String,
      locator: String,
      rawExcerpt: String,
      rawSha: String
  ): RejectRecord =
    RejectRecord(
      RejectRecord.SchemaVersion,
      jobName,
      reason,
      Js.excerpt(if detail.isBlank then "unspecified" else detail, 1000),
      locator,
      Js.excerpt(rawExcerpt, p.settings.rejectMaxExcerptChars),
      rawSha,
      prov
    )

object SlugDatasets:
  /** Snapshot label of a run over several datasets: the sorted dataset IDs plus the first 8 hex
    * characters of the SHA-256 of all versions (so any version change gives a new label). One
    * dataset gives [[Slug.of]] of its version, which is more readable.
    */
  def of(versions: Map[String, String]): String =
    if versions.size == 1 then Slug.of(versions.values.head)
    else
      val all = versions.toList.sortBy(_._1).map((k, v) => s"$k=$v").mkString("; ")
      versions.keys.toList.sorted.mkString("-") + "-" + Hashing.sha256Hex(all).take(8)

object DatasetOf:
  private val Re = """"provenance":\{[^}]*?"datasetId":"([A-Za-z0-9_+.-]+)"""".r

  /** Dataset ID found in the provenance of a (possibly invalid) record line, else "unknown". Used
    * so that a reject made in a later job names the dataset the bad record came from.
    */
  def of(line: String): String =
    Re.findFirstMatchIn(line).map(_.group(1)).getOrElse("unknown")
