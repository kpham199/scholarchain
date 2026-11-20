package scholarchain.hadoop

import org.apache.hadoop.conf.Configuration
import org.apache.hadoop.fs.Path
import org.apache.hadoop.io.{LongWritable, NullWritable, Text}
import org.apache.hadoop.mapreduce.{Job, Mapper, Reducer}
import org.apache.hadoop.mapreduce.lib.input.{FileInputFormat, TextInputFormat}
import org.apache.hadoop.mapreduce.lib.output.MultipleOutputs
import scholarchain.core.*
import upickle.default.*

/** Streaming accumulator of the keys that share one (scheme, value). Memory is bounded: at most
  * `cap` distinct (source, kind, entity) members are kept (the smallest by [[IdOrder]]); beyond
  * that the largest are dropped from the group record, counted in `evicted`, and the group is
  * marked as a conflict. Nothing is dropped without that mark, the counter `oversize_group` and a
  * line in `reports`.
  *
  * `conflict` is also set when, among works, one source claims two different works for the same
  * value (for example two dblp records with one DOI). Mention and other entity kinds never conflict
  * here: many mentions legitimately share an ORCID iD.
  */
final class GroupAcc(cap: Int):
  private val tuples  = new java.util.TreeMap[String, String](IdOrder)
  private val sources = new java.util.TreeSet[String](IdOrder)
  private val workRef = scala.collection.mutable.Map.empty[String, java.util.TreeSet[String]]
  private var first: Option[(String, ExactIdKey)] = None
  var duplicates                                  = 0L
  var evicted                                     = 0L
  var seen                                        = 0L
  private var conflictFlag                        = false

  def add(k: ExactIdKey, json: String): Unit =
    seen += 1
    val order = s"${k.source.wire}|${k.entityKind.wire}|${k.entityRef} $json"
    if first.forall((o, _) => IdOrder.compare(order, o) < 0) then first = Some((order, k))
    sources.add(k.source.wire)
    if k.entityKind == EntityKind.Work then
      val s = workRef.getOrElseUpdate(k.source.wire, new java.util.TreeSet[String](IdOrder))
      if s.size < 2 then s.add(k.entityRef)
      if s.size > 1 then conflictFlag = true
    val t = s"${k.source.wire}|${k.entityKind.wire}|${k.entityRef}"
    if tuples.containsKey(t) then duplicates += 1
    else
      tuples.put(t, k.entityRef)
      if tuples.size > cap then
        tuples.pollLastEntry()
        evicted += 1

  def conflict: Boolean = conflictFlag || evicted > 0

  def result(p: RunParams): Option[ExactIdGroup] =
    first.map { (_, k) =>
      val members = Js.sortedDistinct(tuples.values().toArray.map(_.toString).toList).toList
      val srcs    = sources.toArray.toList.map(_.toString)
      ExactIdGroup(
        ExactIdGroup.SchemaVersion,
        k.scheme,
        k.value,
        members,
        srcs.flatMap(w => SourceType.values.find(_.wire == w)),
        conflict,
        Prov.derive(k.provenance, p, ExactIdGrouping.Job, "exactIdGroup")
      )
    }

/** Group computation of job 2, pure so it can be unit tested. */
object ExactIdGrouping:
  val Job = "exact-identifiers"

  /** Schemes where one work can have only one value. */
  val SingleValuedForWork: Set[IdScheme] = Set(
    IdScheme.Doi,
    IdScheme.DblpKey,
    IdScheme.OpenAlexWork,
    IdScheme.Arxiv,
    IdScheme.SemanticScholar,
    IdScheme.Mag
  )

  final case class Group(group: ExactIdGroup, duplicates: Int, conflict: Boolean)

  /** Member bound of one group record, derived from `hadoop.input.maxRecordBytes`: a group line
    * must stay readable by the same record limit (about 128 bytes per member).
    */
  def memberCap(p: RunParams): Int = math.max(2, p.settings.maxRecordBytes / 128)

  /** All keys sharing one (scheme, value), unbounded (the reducer uses [[GroupAcc]] with a cap). */
  def group(keys: Seq[ExactIdKey], p: RunParams): Option[Group] =
    val acc = new GroupAcc(Int.MaxValue)
    keys.foreach(k => acc.add(k, Wire.write(k)))
    acc.result(p).map(g => Group(g, acc.duplicates.toInt, acc.conflict))

/** Job 2, `exact-identifiers`. Input: `exactIdKey` NDJSON of job 1.
  *   - map output (two orientations of every key): `g TAB scheme|value` to the key JSON (all
  *     entities sharing an identifier), and `e TAB entityRef SEP scheme` to the key JSON (all
  *     values of one scheme on one entity)
  *   - reduce `g`: STREAMING, one [[ExactIdGroup]] (kind `exactIdGroup`) per key with at most
  *     [[ExactIdGrouping.memberCap]] members (see [[GroupAcc]]); counters `duplicate` (the same
  *     source repeating one entity under one value), `conflict`, and `oversize_group` with a line
  *     in `reports` for a group over the bound
  *   - reduce `e`: a work with two different values of a single-valued scheme is a `conflict` and a
  *     `duplicate_conflict` reject (at most 16 values are listed)
  */
final class ExactIdMapper extends Mapper[LongWritable, Text, Text, Text]:
  type Ctx = Mapper[LongWritable, Text, Text, Text]#Context
  override def map(k: LongWritable, v: Text, c: Ctx): Unit =
    val line = v.toString
    Jobs.bump(c, Counters.Input)
    Wire.read[ExactIdKey](line) match
      case Right(key) =>
        Jobs.bump(c, Counters.Accepted)
        c.write(new Text(s"g\t${key.scheme.wire}|${key.value}"), v)
        if key.entityKind == EntityKind.Work && ExactIdGrouping.SingleValuedForWork(key.scheme) then
          c.write(new Text(s"e\t${key.entityRef}\u0001${key.scheme.wire}"), v)
      case Left(es) =>
        Jobs.bump(c, Counters.SchemaFailure)
        c.write(new Text(s"x\t${Js.sha(line)}"), new Text(es.head.message + "\u0001" + line))

final class ExactIdReducer extends Reducer[Text, Text, NullWritable, Text]:
  type Ctx = Reducer[Text, Text, NullWritable, Text]#Context
  private var mos: MultipleOutputs[NullWritable, Text] = scala.compiletime.uninitialized
  private var p: RunParams                             = scala.compiletime.uninitialized
  private val ValueCap                                 = 16

  override def setup(c: Ctx): Unit =
    mos = new MultipleOutputs[NullWritable, Text](c)
    p = RunParams.read(c.getConfiguration)
  override def cleanup(c: Ctx): Unit = mos.close()

  private def reject(
      c: Ctx,
      base: Provenance,
      reason: RejectReason,
      detail: String,
      locator: String,
      raw: String
  ): Unit =
    Jobs.bump(c, Counters.Rejected)
    val r = Make.reject(
      p,
      Prov.derive(base, p, ExactIdGrouping.Job, "rejects"),
      ExactIdGrouping.Job,
      reason,
      detail,
      locator,
      raw,
      Js.sha(raw)
    )
    Jobs.write(mos, "reject", Wire.write(r))

  override def reduce(key: Text, values: java.lang.Iterable[Text], c: Ctx): Unit =
    val ks  = key.toString
    val tag = ks.charAt(0)
    val it  = values.iterator()
    tag match
      case 'g' =>
        val acc = new GroupAcc(ExactIdGrouping.memberCap(p))
        while it.hasNext do
          val l = it.next().toString
          Wire.read[ExactIdKey](l) match
            case Right(k) => acc.add(k, l)
            case Left(_)  => Jobs.bump(c, Counters.SchemaFailure)
        acc.result(p).foreach { g =>
          Jobs.bump(c, Counters.Duplicate, acc.duplicates)
          if acc.conflict then Jobs.bump(c, Counters.Conflict)
          if acc.evicted > 0 then
            Jobs.bump(c, Counters.OversizeGroup)
            Jobs.write(
              mos,
              "reports",
              ujson.write(
                ujson.Obj(
                  "report"         -> ujson.Str("oversize_group"),
                  "scheme"         -> ujson.Str(g.scheme.wire),
                  "value"          -> ujson.Str(g.value),
                  "keysSeen"       -> ujson.Num(acc.seen.toDouble),
                  "membersKept"    -> ujson.Num(g.members.size.toDouble),
                  "membersDropped" -> ujson.Num(acc.evicted.toDouble),
                  "limit"          -> ujson.Num(ExactIdGrouping.memberCap(p).toDouble)
                )
              )
            )
          Jobs.write(mos, "exactIdGroup", Wire.write(g))
        }
      case 'e' =>
        // distinct values of one single-valued scheme on one entity (at most ValueCap listed)
        val lines = new java.util.TreeMap[String, String](IdOrder)
        var total = 0L
        while it.hasNext do
          val l = it.next().toString
          total += 1
          Wire.read[ExactIdKey](l).foreach { k =>
            if !lines.containsKey(k.value) then lines.put(k.value, l)
            if lines.size > ValueCap then lines.pollLastEntry()
          }
        if lines.size > 1 then
          Jobs.bump(c, Counters.Conflict)
          Wire.read[ExactIdKey](lines.firstEntry().getValue).foreach { k =>
            val vals = lines.keySet().toArray.map(_.toString)
            reject(
              c,
              k.provenance,
              RejectReason.DuplicateConflict,
              s"${k.entityRef} has ${vals.length} values for ${k.scheme.wire}: ${vals.mkString(",")}",
              s"exact-identifiers:${k.entityRef}",
              lines.values().toArray.map(_.toString).mkString("\n")
            )
          }
      case _ =>
        // a bad input line, once per identical copy
        var firstOne = true
        while it.hasNext do
          val l = it.next().toString
          if firstOne then
            firstOne = false
            val i    = l.indexOf('\u0001')
            val raw  = l.substring(i + 1)
            val base = Prov.forRecord(p, DatasetOf.of(raw), ExactIdGrouping.Job, "rejects")
            reject(
              c,
              base,
              RejectReason.SchemaFailure,
              l.substring(0, i),
              "exact-identifiers:input",
              raw
            )
          else Jobs.bump(c, Counters.Duplicate)

object ExactIdsJob:
  def build(conf: Configuration, p: RunParams, keysDir: Path, out: Path): Job =
    val job = Jobs.newJob(conf, ExactIdGrouping.Job, p, out)
    job.setJarByClass(classOf[ExactIdReducer])
    job.setMapperClass(classOf[ExactIdMapper])
    job.setReducerClass(classOf[ExactIdReducer])
    job.setInputFormatClass(classOf[TextInputFormat])
    FileInputFormat.addInputPath(job, keysDir)
    job
