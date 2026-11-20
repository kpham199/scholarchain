package scholarchain.hadoop

import org.apache.hadoop.conf.Configuration
import org.apache.hadoop.fs.Path
import org.apache.hadoop.io.{LongWritable, NullWritable, Text}
import org.apache.hadoop.mapreduce.{Job, Mapper, Reducer}
import org.apache.hadoop.mapreduce.lib.input.{FileInputFormat, FileSplit, MultipleInputs}
import org.apache.hadoop.mapreduce.lib.output.MultipleOutputs
import scala.jdk.CollectionConverters.*
import scholarchain.core.*
import upickle.default.*

/** Job 1, `ingest-normalize`.
  *
  * Mappers (one per dataset, each with its own input format and [[Normalizer]]):
  *   - input key: byte offset (DBLP, ORCID) or element ordinal (JSON); input value: one raw record
  *   - output key: `kind TAB id`, where `id` starts with the partition key (see [[PartitionKeys]])
  *   - output value: the NDJSON line of a core record, or of a [[RejectRecord]] (kind `reject`)
  *
  * Reducer: for one (kind, id) it collapses identical duplicates (counter `duplicate`), keeps one
  * winner when different records share the id (the smallest JSON by [[IdOrder]]) and writes the
  * losers as `duplicate_conflict` rejects (counter `conflict`). Venues, institutions and topics are
  * shared across records, so differing copies are merged to the smallest instead of counted as
  * conflicts. Output: `<kind>/part-r-NNNNN.gz` NDJSON (the reduce partition number is part of the
  * file name).
  */
abstract class IngestMapper(n: Normalizer) extends Mapper[LongWritable, Text, Text, Text]:
  type Ctx = Mapper[LongWritable, Text, Text, Text]#Context
  private var env: NormCtx = scala.compiletime.uninitialized

  override def setup(c: Ctx): Unit =
    val p    = RunParams.read(c.getConfiguration)
    val file = IngestMapper.fileName(c.getInputSplit)
    env = NormCtx(p, n.datasetId, file)

  override def map(key: LongWritable, value: Text, c: Ctx): Unit =
    val g = Counters.datasetGroup(n.datasetId)
    Jobs.bump(c, Counters.Input)
    Jobs.bumpIn(c, g, Counters.Input)
    val locator = s"${env.inputFile}@${key.get}"
    val raw0    = value.toString
    // a normal record arrives with the SHA-256 of its original raw bytes (see Sentinel.rec)
    val (raw, rawSha) = Sentinel.decode(raw0) match
      case Some(b) if b.kind == "rec" => (b.excerpt, b.sha)
      case _                          => (raw0, Js.sha(raw0))
    Sentinel.decode(raw0).filter(_.kind != "rec") match
      case Some(b) =>
        val reason =
          if b.kind == "toolarge" then RejectReason.RecordTooLarge else RejectReason.MalformedInput
        rejectOut(c, g, reason, b.detail, locator, b.excerpt, b.sha)
      case None =>
        n.normalize(raw, env) match
          case Left(r) =>
            if r.reason == RejectReason.SchemaFailure then Jobs.bump(c, Counters.SchemaFailure)
            if r.reason == RejectReason.MissingKey then Jobs.bump(c, Counters.MissingKey)
            rejectOut(c, g, r.reason, r.detail, locator, raw, rawSha)
          case Right(res) =>
            Jobs.bump(c, Counters.Accepted)
            Jobs.bumpIn(c, g, Counters.Accepted)
            if res.nonWork then Jobs.bump(c, Counters.NonWorkRecord)
            res.notes.foreach(Jobs.bump(c, _))
            val copy = rawSha
            res.emits.foreach { e =>
              WorkGroups.groupKey(e.kind, e.id) match
                case Some(w) =>
                  c.write(
                    new Text("g\t" + w),
                    new Text(WorkGroups.encode(CopyEntry(copy, e.kind, e.id, e.json)))
                  )
                case None => c.write(new Text(e.kind + "\t" + e.id), new Text(e.json))
            }

  private def rejectOut(
      c: Ctx,
      g: String,
      reason: RejectReason,
      detail: String,
      locator: String,
      raw: String,
      sha: String
  ): Unit =
    Jobs.bump(c, Counters.Rejected)
    Jobs.bumpIn(c, g, Counters.Rejected)
    val prov = env.prov("rejects")
    val r    = Make.reject(env.p, prov, env.job, reason, detail, locator, raw, sha)
    RejectRecord.errorsWith(r, env.p.settings.rejectMaxExcerptChars) match
      case Nil =>
        c.write(
          new Text(s"reject\t$sha\u0001${n.datasetId}\u0001${reason.wire}"),
          new Text(Wire.write(r))
        )
      case es =>
        // cannot happen for jobs built here; never drop silently
        Jobs.bump(c, Counters.SchemaFailure)
        throw new IllegalStateException("invalid reject record: " + es.head)

final class DblpMapper     extends IngestMapper(DblpNormalizer)
final class OpenAlexMapper extends IngestMapper(OpenAlexNormalizer)
final class CrossrefMapper extends IngestMapper(CrossrefNormalizer)
final class OrcidMapper    extends IngestMapper(OrcidNormalizer)

/** One source record of a work as seen by the ingest reducer: `copy` identifies the source record
  * (SHA-256 of its raw text) that produced it.
  */
final case class CopyEntry(copy: String, kind: String, id: String, json: String)

/** Decides which source copy of a work key survives.
  *
  * Records about one work (`work`, `workDetail`, `mention`, `link`, `exactIdKey` of the work or of
  * its mentions) are reduced together under the work ID. Per dataset, the copies (one per source
  * record) are compared by their signature: their records without provenance, work record first,
  * joined in a fixed order. The copy with the smallest signature (by [[IdOrder]]) wins and ALL its
  * records survive, so one key never ends up as a mixture of two source records. A record of
  * another copy that equals the winner's record in content is a duplicate; any other record of a
  * losing copy is a conflict (written as a `duplicate_conflict` reject). Different datasets never
  * compete: each keeps its own winner. The result does not depend on input order.
  */
object WorkGroups:
  val Kinds = Set("work", "workDetail", "mention", "link", "exactIdKey")

  /** The work ID this record belongs to, when it belongs to a work. */
  def groupKey(kind: String, id: String): Option[String] =
    if Kinds(kind) then Some(PartitionKeys.of(id)).filter(_.startsWith("work:")) else None

  def encode(e: CopyEntry): String = s"${e.copy}\u0002${e.kind}\u0002${e.id}\u0002${e.json}"
  def decode(s: String): CopyEntry =
    val a = s.split("\u0002", 4)
    CopyEntry(a(0), a(1), a(2), a(3))

  /** The record without its provenance (always the last field). */
  def content(json: String): String =
    val i = json.indexOf(",\"provenance\":")
    if i < 0 then json else json.substring(0, i)

  private def datasetOf(json: String): String =
    ujson.read(json).obj("provenance").obj("datasetId").str

  final case class Result(kept: List[CopyEntry], duplicates: Int, conflicts: List[CopyEntry])

  private def signature(es: Seq[CopyEntry]): String =
    es.map(e => (e.kind, e.id, content(e.json)))
      .distinct
      .sortBy((k, i, c) =>
        (if k == "work" then "0" else "1") + "\u0001" + k + "\u0001" + i + "\u0001" + c
      )(using IdOrder)
      .map(_._3)
      .mkString("\n")

  def resolve(entries: Seq[CopyEntry]): Result =
    val kept      = List.newBuilder[CopyEntry]
    val conflicts = List.newBuilder[CopyEntry]
    var dups      = 0
    entries.groupBy(e => datasetOf(e.json)).toList.sortBy(_._1).foreach { (_, es) =>
      val winner = es
        .groupBy(_.copy)
        .toList
        .map((copy, ces) => (signature(ces), copy, ces))
        .minBy((sig, copy, ces) =>
          sig + "\u0001" + ces.map(_.json).min(using IdOrder) + "\u0001" + copy
        )(using IdOrder)
      val wc            = winner._3.map(e => (e.kind, e.id) -> content(e.json)).toMap
      val (same, other) = es.partition(e => wc.get((e.kind, e.id)).contains(content(e.json)))
      val reps          = same.groupBy(e => (e.kind, e.id)).toList.map { (_, xs) =>
        val own = xs.filter(_.copy == winner._2)
        (if own.nonEmpty then own else xs).sortBy(_.json)(using IdOrder).head
      }
      kept ++= reps
      dups += same.size - reps.size
      conflicts ++= other.sortBy(_.json)(using IdOrder)
    }
    Result(
      kept.result().sortBy(e => e.kind + "\u0001" + e.id)(using IdOrder),
      dups,
      conflicts.result()
    )

final class IngestReducer extends Reducer[Text, Text, NullWritable, Text]:
  type Ctx = Reducer[Text, Text, NullWritable, Text]#Context
  private var mos: MultipleOutputs[NullWritable, Text] = scala.compiletime.uninitialized
  private var p: RunParams                             = scala.compiletime.uninitialized

  private val MergeKinds = Set("venue", "institution", "topic")

  override def setup(c: Ctx): Unit =
    mos = new MultipleOutputs[NullWritable, Text](c)
    p = RunParams.read(c.getConfiguration)

  override def cleanup(c: Ctx): Unit = mos.close()

  private def conflictReject(c: Ctx, kind: String, id: String, loser: String, what: String): Unit =
    val prov = ujson.read(loser).obj.get("provenance") match
      case Some(pv) => Wire.read[Provenance](ujson.write(pv)).toOption
      case None     => None
    prov.foreach { pv =>
      val r = Make.reject(
        p,
        Prov.derive(pv, p, "ingest-normalize", "rejects"),
        "ingest-normalize",
        RejectReason.DuplicateConflict,
        s"$what $kind record has id ${id.replace('\u0001', '|')}",
        s"reducer:$kind",
        loser,
        Js.sha(loser)
      )
      Jobs.write(mos, "reject", Wire.write(r))
    }

  /** Distinct variants kept per shared record (venue, institution, topic, researcher) and distinct
    * locators kept per identical reject; see the class scaladoc for what happens beyond them.
    */
  private val VariantCap = 16
  private val RejectCap  = 64

  override def reduce(key: Text, values: java.lang.Iterable[Text], c: Ctx): Unit =
    val ks   = key.toString
    val kind = ks.substring(0, ks.indexOf('\t'))
    if kind == "g" then
      // all records of one work: ONE source copy per dataset survives (see WorkGroups). This
      // buffers the records of ONE work (its copies), never more than one work at a time.
      val all = values.asScala.map(v => WorkGroups.decode(v.toString)).toVector
      val res = WorkGroups.resolve(all)
      Jobs.bump(c, Counters.Duplicate, res.duplicates.toLong)
      res.kept.foreach(e => Jobs.write(mos, e.kind, e.json))
      Jobs.bump(c, Counters.Conflict, res.conflicts.size.toLong)
      res.conflicts.foreach(e =>
        conflictReject(c, e.kind, e.id, e.json, "a different source copy of this work supplied a")
      )
    else if kind == "reject" then
      // identical rejects of one raw record (differing only in locator): keep the RejectCap
      // smallest, count the rest as duplicates
      val keep  = new java.util.TreeSet[String](IdOrder)
      var total = 0L
      val it    = values.iterator()
      while it.hasNext do
        total += 1
        keep.add(it.next().toString)
        if keep.size > RejectCap then keep.pollLast()
      Jobs.bump(c, Counters.Duplicate, total - keep.size)
      keep.forEach(Jobs.write(mos, kind, _))
    else
      // venue, institution, topic, researcher: shared records, merged to the smallest content.
      // Streaming: one entry per distinct content (the smallest JSON of that content), at most
      // VariantCap contents; a larger content beyond the cap is evicted deterministically (the
      // kept set is always the VariantCap smallest contents).
      val best    = new java.util.TreeMap[String, String](IdOrder)
      var total   = 0L
      var evicted = 0L
      val id      = ks.substring(ks.indexOf('\t') + 1)
      val shared  = MergeKinds.contains(kind)
      val it      = values.iterator()
      while it.hasNext do
        val s  = it.next().toString
        val ct = WorkGroups.content(s)
        total += 1
        val cur = best.get(ct)
        if cur == null || IdOrder.compare(s, cur) < 0 then best.put(ct, s)
        if best.size > VariantCap then
          val last = best.pollLastEntry()
          evicted += 1
          if !shared then conflictReject(c, kind, id, last.getValue, "another")
      Jobs.bump(c, Counters.Duplicate, total - best.size - evicted)
      Jobs.write(mos, kind, best.firstEntry().getValue)
      if !shared then
        Jobs.bump(c, Counters.Conflict, (best.size - 1) + evicted)
        val rest = best.tailMap(best.firstKey(), false).values().iterator()
        while rest.hasNext do conflictReject(c, kind, id, rest.next(), "another")

object IngestJob:
  /** `inputs`: dataset id to the input paths (files or directories). */
  def build(
      conf: Configuration,
      p: RunParams,
      inputs: Map[String, List[Path]],
      out: Path
  ): Job =
    val job = Jobs.newJob(conf, "ingest-normalize", p, out)
    job.setJarByClass(classOf[IngestReducer])
    job.setReducerClass(classOf[IngestReducer])
    def add(
        id: String,
        fmt: Class[? <: org.apache.hadoop.mapreduce.InputFormat[?, ?]],
        m: Class[? <: Mapper[?, ?, ?, ?]]
    ): Unit =
      inputs.getOrElse(id, Nil).foreach(path => MultipleInputs.addInputPath(job, path, fmt, m))
    add("dblp", classOf[DblpXmlInputFormat], classOf[DblpMapper])
    add("openalex", classOf[JsonRecordInputFormat], classOf[OpenAlexMapper])
    add("crossref", classOf[JsonRecordInputFormat], classOf[CrossrefMapper])
    add("orcid", classOf[OrcidXmlInputFormat], classOf[OrcidMapper])
    job

object IngestMapper:
  /** Base name of the input file of a split. With `MultipleInputs` the split is wrapped in Hadoop's
    * package-private `TaggedInputSplit`, which is unwrapped by reflection.
    */
  def fileName(split: org.apache.hadoop.mapreduce.InputSplit): String = split match
    case fs: FileSplit => fs.getPath.getName
    case other         =>
      scala.util
        .Try {
          val m = other.getClass.getDeclaredMethod("getInputSplit")
          m.setAccessible(true)
          fileName(m.invoke(other).asInstanceOf[org.apache.hadoop.mapreduce.InputSplit])
        }
        .getOrElse("unknown")
