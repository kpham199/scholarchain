package scholarchain.hadoop

import org.apache.hadoop.conf.Configuration
import org.apache.hadoop.fs.Path
import org.apache.hadoop.io.{LongWritable, NullWritable, Text}
import org.apache.hadoop.mapreduce.{Job, Mapper, Reducer}
import org.apache.hadoop.mapreduce.lib.input.{FileInputFormat, TextInputFormat}
import org.apache.hadoop.mapreduce.lib.output.MultipleOutputs
import scala.jdk.CollectionConverters.*
import scholarchain.core.*
import scholarchain.core.Ids.*
import upickle.default.*

/** Job 4, `blocking-candidates`. Input: `mentionContext` NDJSON of job 3.
  *   - map: computes the block keys of a mention ([[Blocking.keys]], at most
  *     `hadoop.blocking.maxKeysPerMention`) and writes the mention once per key. Key: block key,
  *     value: the [[MentionContext]] JSON including its full key list.
  *   - reduce: one block. At most `hadoop.blocking.maxBlockSize` mentions are buffered. A larger
  *     block is NOT expanded: it is counted (`oversize_block`), reported with its size, and the
  *     rest of its values are only counted. Otherwise every pair of mentions from different works
  *     gets a [[MatchCandidate]] with `blockKeys = [this block]`. Output kinds: `candidate`
  *     (intermediate, one per pair and block), `reports`, `rejects`.
  */
final class BlockMapper extends Mapper[LongWritable, Text, Text, Text]:
  type Ctx = Mapper[LongWritable, Text, Text, Text]#Context
  private var p: RunParams                                 = scala.compiletime.uninitialized
  override def setup(c: Ctx): Unit                         = p = RunParams.read(c.getConfiguration)
  override def map(k: LongWritable, v: Text, c: Ctx): Unit =
    Jobs.bump(c, Counters.Input)
    val line = v.toString
    scala.util.Try(read[MentionContext](line)).toOption match
      case None =>
        Jobs.bump(c, Counters.SchemaFailure)
        c.write(new Text("!" + Js.sha(line)), new Text(line))
      case Some(m) =>
        Jobs.bump(c, Counters.Accepted)
        val (ks, truncated) = Blocking.keys(m, p.settings.blockMaxKeysPerMention)
        if truncated then Jobs.bump(c, Counters.KeysTruncated)
        if ks.isEmpty then Jobs.bump(c, Counters.MissingKey)
        val withKeys = write(m.copy(keys = ks))
        ks.foreach(key => c.write(new Text(key), new Text(withKeys)))

final class BlockReducer extends Reducer[Text, Text, NullWritable, Text]:
  type Ctx = Reducer[Text, Text, NullWritable, Text]#Context
  private val Job                                      = "blocking-candidates"
  private var mos: MultipleOutputs[NullWritable, Text] = scala.compiletime.uninitialized
  private var p: RunParams                             = scala.compiletime.uninitialized
  private var part                                     = 0
  private var maxBlock                                 = 0L

  override def setup(c: Ctx): Unit =
    mos = new MultipleOutputs[NullWritable, Text](c)
    p = RunParams.read(c.getConfiguration)
    part = c.getTaskAttemptID.getTaskID.getId
  override def cleanup(c: Ctx): Unit =
    Jobs.gauge(c, Counters.MaxBlockSize, part, maxBlock)
    mos.close()

  override def reduce(key: Text, values: java.lang.Iterable[Text], c: Ctx): Unit =
    val ks = key.toString
    if ks.startsWith("!") then
      values.asScala.map(_.toString).toVector.distinct.sorted(using IdOrder).foreach { l =>
        Jobs.bump(c, Counters.Rejected)
        val base = Prov.forRecord(p, DatasetOf.of(l), Job, "rejects")
        val r    = Make.reject(
          p,
          base,
          Job,
          RejectReason.SchemaFailure,
          "not a MentionContext",
          "blocking-candidates:input",
          l,
          Js.sha(l)
        )
        Jobs.write(mos, "reject", Wire.write(r))
      }
    else
      val limit = p.settings.blockMaxSize
      val buf   = scala.collection.mutable.ArrayBuffer.empty[String]
      var count = 0L
      val it    = values.asScala.iterator
      while it.hasNext do
        val s = it.next().toString
        count += 1
        if count <= limit then buf += s
      maxBlock = math.max(maxBlock, count)
      if count > limit then
        Jobs.bump(c, Counters.OversizeBlock)
        Jobs.write(
          mos,
          "reports",
          ujson.write(
            ujson.Obj(
              "report"          -> ujson.Str("oversize_block"),
              "blockKey"        -> ujson.Str(ks),
              "blockSize"       -> ujson.Num(count.toDouble),
              "limit"           -> ujson.Num(limit.toDouble),
              "pairsNotEmitted" -> ujson.Num((count * (count - 1) / 2).toDouble)
            )
          )
        )
      else
        val ms =
          Js.sortedDistinct(buf).map(read[MentionContext](_)).sortBy(_.mentionRef)(using IdOrder)
        var i = 0
        while i < ms.size do
          var j = i + 1
          while j < ms.size do
            val a = ms(i)
            val b = ms(j)
            if a.workId == b.workId then Jobs.bump(c, Counters.SameWorkPair)
            else
              val cand = MatchCandidate(
                MatchCandidate.SchemaVersion,
                MentionRef.parse(a.mentionRef).toOption.get,
                MentionRef.parse(b.mentionRef).toOption.get,
                List(ks),
                Features.compute(a, b),
                p.settings.policyVersion,
                Prov.derive(a.provenance, p, Job, "matchCandidate")
              )
              Make.emit(cand) match
                case Right(json) =>
                  Jobs.bump(c, Counters.EmittedCandidate)
                  Jobs.write(mos, "candidate", json)
                case Left(es) =>
                  Jobs.bump(c, Counters.SchemaFailure)
                  Jobs.bump(c, Counters.Rejected)
                  val r = Make.reject(
                    p,
                    Prov.derive(a.provenance, p, Job, "rejects"),
                    Job,
                    RejectReason.SchemaFailure,
                    es.head.message,
                    s"$ks:${a.mentionRef}",
                    a.mentionRef + " " + b.mentionRef,
                    Js.sha(a.mentionRef + " " + b.mentionRef)
                  )
                  Jobs.write(mos, "reject", Wire.write(r))
            j += 1
          i += 1

/** Job 5, `candidate-consolidation`. A pair that shares several blocks was emitted once per block;
  * here the copies are merged into one [[MatchCandidate]] whose `blockKeys` are the union. Key:
  * `P TAB mentionA SEP mentionB`; value: the candidate JSON. Counter `merged_candidate` counts the
  * copies that were folded into another. Output kind: `matchCandidate`.
  */
final class ConsolidateMapper extends Mapper[LongWritable, Text, Text, Text]:
  type Ctx = Mapper[LongWritable, Text, Text, Text]#Context
  override def map(k: LongWritable, v: Text, c: Ctx): Unit =
    Jobs.bump(c, Counters.Input)
    Wire.read[MatchCandidate](v.toString) match
      case Right(m) =>
        Jobs.bump(c, Counters.Accepted)
        c.write(new Text(s"P\t${m.mentionA.value}\u0001${m.mentionB.value}"), v)
      case Left(es) =>
        Jobs.bump(c, Counters.SchemaFailure)
        c.write(new Text("!" + Js.sha(v.toString)), v)

final class ConsolidateReducer extends Reducer[Text, Text, NullWritable, Text]:
  type Ctx = Reducer[Text, Text, NullWritable, Text]#Context
  private val Job                                      = "candidate-consolidation"
  private var mos: MultipleOutputs[NullWritable, Text] = scala.compiletime.uninitialized
  private var p: RunParams                             = scala.compiletime.uninitialized
  override def setup(c: Ctx): Unit                     =
    mos = new MultipleOutputs[NullWritable, Text](c)
    p = RunParams.read(c.getConfiguration)
  override def cleanup(c: Ctx): Unit = mos.close()

  override def reduce(key: Text, values: java.lang.Iterable[Text], c: Ctx): Unit =
    val lines = Js.sortedDistinct(values.asScala.map(_.toString))
    if key.toString.startsWith("!") then
      lines.foreach { l =>
        Jobs.bump(c, Counters.Rejected)
        val base = Prov.forRecord(p, DatasetOf.of(l), Job, "rejects")
        val r    = Make.reject(
          p,
          base,
          Job,
          RejectReason.SchemaFailure,
          "not a MatchCandidate",
          "candidate-consolidation:input",
          l,
          Js.sha(l)
        )
        Jobs.write(mos, "reject", Wire.write(r))
      }
    else
      val cs = lines.flatMap(l => Wire.read[MatchCandidate](l).toOption)
      cs.headOption.foreach { first =>
        Jobs.bump(c, Counters.MergedCandidate, (cs.size - 1).toLong)
        val keys = Js.sortedDistinct(cs.flatMap(_.blockKeys)).toList
        Jobs.write(mos, "matchCandidate", Wire.write(first.copy(blockKeys = keys)))
      }

object BlockingJobs:
  def blocking(conf: Configuration, p: RunParams, contextDir: Path, out: Path): Job =
    val job = Jobs.newJob(conf, "blocking-candidates", p, out)
    job.setJarByClass(classOf[BlockReducer])
    job.setMapperClass(classOf[BlockMapper])
    job.setReducerClass(classOf[BlockReducer])
    job.setInputFormatClass(classOf[TextInputFormat])
    FileInputFormat.addInputPath(job, contextDir)
    job

  def consolidate(conf: Configuration, p: RunParams, candidateDir: Path, out: Path): Job =
    val job = Jobs.newJob(conf, "candidate-consolidation", p, out)
    job.setJarByClass(classOf[ConsolidateReducer])
    job.setMapperClass(classOf[ConsolidateMapper])
    job.setReducerClass(classOf[ConsolidateReducer])
    job.setInputFormatClass(classOf[TextInputFormat])
    FileInputFormat.addInputPath(job, candidateDir)
    job
