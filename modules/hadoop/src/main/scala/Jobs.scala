package scholarchain.hadoop

import org.apache.hadoop.conf.Configuration
import org.apache.hadoop.fs.Path
import org.apache.hadoop.io.{NullWritable, Text}
import org.apache.hadoop.io.compress.GzipCodec
import org.apache.hadoop.mapreduce.{Job, TaskInputOutputContext}
import org.apache.hadoop.mapreduce.lib.input.FileInputFormat
import org.apache.hadoop.mapreduce.lib.output.{
  FileOutputFormat,
  LazyOutputFormat,
  MultipleOutputs,
  TextOutputFormat
}

/** Shared job set-up: Text keys and values between map and reduce, gzip-compressed map output and
  * job output (pure Java gzip; no native Hadoop library is needed), the documented
  * [[StableIdPartitioner]], `hadoop.partitions` reduce tasks, and one named output `nd` that
  * reducers use (through [[MultipleOutputs]]) to write NDJSON into one directory per record kind.
  */
object Jobs:
  val NamedOutput = "nd"

  def newJob(conf: Configuration, name: String, p: RunParams, out: Path): Job =
    val c = new Configuration(conf)
    RunParams.write(c, p)
    c.setBoolean("mapreduce.map.output.compress", true)
    c.setClass(
      "mapreduce.map.output.compress.codec",
      classOf[GzipCodec],
      classOf[org.apache.hadoop.io.compress.CompressionCodec]
    )
    val job = Job.getInstance(c, name)
    job.setMapOutputKeyClass(classOf[Text])
    job.setMapOutputValueClass(classOf[Text])
    job.setOutputKeyClass(classOf[NullWritable])
    job.setOutputValueClass(classOf[Text])
    job.setPartitionerClass(classOf[StableIdPartitioner])
    job.setNumReduceTasks(p.settings.partitions)
    FileInputFormat.setInputPathFilter(job, classOf[SampleFilePathFilter])
    FileOutputFormat.setOutputPath(job, out)
    FileOutputFormat.setCompressOutput(job, true)
    FileOutputFormat.setOutputCompressorClass(job, classOf[GzipCodec])
    LazyOutputFormat.setOutputFormatClass(job, classOf[TextOutputFormat[NullWritable, Text]])
    MultipleOutputs.addNamedOutput(
      job,
      NamedOutput,
      classOf[TextOutputFormat[NullWritable, Text]],
      classOf[NullWritable],
      classOf[Text]
    )
    job

  /** Output directory of a record kind. */
  def dir(kind: String): String = if kind == "reject" then "rejects" else kind

  def write(mos: MultipleOutputs[NullWritable, Text], kind: String, json: String): Unit =
    mos.write(NamedOutput, NullWritable.get(), new Text(json), dir(kind) + "/part")

  def bump(c: TaskInputOutputContext[?, ?, ?, ?], name: String, n: Long = 1L): Unit =
    if n != 0 then c.getCounter(Counters.Group, name).increment(n)

  def bumpIn(c: TaskInputOutputContext[?, ?, ?, ?], group: String, name: String): Unit =
    c.getCounter(group, name).increment(1L)

  /** Record the per-task maximum of a gauge (the driver takes the maximum over partitions). */
  def gauge(c: TaskInputOutputContext[?, ?, ?, ?], name: String, partition: Int, v: Long): Unit =
    val ctr = c.getCounter(Counters.GaugeGroup, s"$name.p$partition")
    if v > ctr.getValue then ctr.setValue(v)
