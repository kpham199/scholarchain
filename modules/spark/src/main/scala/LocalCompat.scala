package scholarchain.spark

import java.io.File
import org.apache.hadoop.fs.{FileStatus, LocalFileSystem, Path, RawLocalFileSystem}
import org.apache.hadoop.fs.permission.FsPermission
import org.apache.spark.sql.SparkSession

/** `RawLocalFileSystem` that needs no `winutils.exe`, no `HADOOP_HOME` and no native library
  * (Windows). OPT-IN: used only when a session is built with [[SparkSessions.local]]. Cluster runs
  * use the stock file systems and never load this class.
  */
final class PermissionFreeRawFileSystem extends RawLocalFileSystem:
  private val Fixed = new FsPermission(0x1ff.toShort) // 0777

  private def fix(s: FileStatus): FileStatus =
    new FileStatus(
      s.getLen,
      s.isDirectory,
      s.getReplication,
      s.getBlockSize,
      s.getModificationTime,
      s.getAccessTime,
      Fixed,
      "user",
      "group",
      s.getPath
    )

  override def setPermission(p: Path, perm: FsPermission): Unit     = ()
  override def setOwner(p: Path, user: String, group: String): Unit = ()

  override def getFileStatus(p: Path): FileStatus = fix(super.getFileStatus(p))

  override def listStatus(p: Path): Array[FileStatus] =
    val f = pathToFile(p)
    if !f.exists() then throw new java.io.FileNotFoundException(s"File $p does not exist")
    else if f.isFile then Array(getFileStatus(p))
    else
      val kids = Option(f.listFiles()).getOrElse(Array.empty[File]).sortBy(_.getName)
      kids.map(k => getFileStatus(new Path(p, k.getName)))

/** `LocalFileSystem` over [[PermissionFreeRawFileSystem]], without checksum files. */
final class PermissionFreeLocalFileSystem extends LocalFileSystem(new PermissionFreeRawFileSystem):
  setWriteChecksum(false)
  setVerifyChecksum(false)

/** Session factories. */
object SparkSessions:

  /** Local-mode session for tests and laptop runs. `local[2]`, small shuffle partition count, UI
    * off, local file system without native libraries. Never used on a cluster.
    */
  def local(appName: String, shufflePartitions: Int, tmpDir: File): SparkSession =
    val tmp = tmpDir.getAbsoluteFile
    tmp.mkdirs()
    SparkSession
      .builder()
      .appName(appName)
      .master("local[2]")
      .config("spark.ui.enabled", "false")
      .config("spark.sql.shuffle.partitions", shufflePartitions.toString)
      .config("spark.default.parallelism", shufflePartitions.toString)
      .config("spark.sql.adaptive.enabled", "false")
      // Local runs only: broadcast exchanges stalled for the 300 s timeout in local[2] on tiny
      // iterative plans; sort merge joins are deterministic and fast enough at this scale.
      .config("spark.sql.autoBroadcastJoinThreshold", "-1")
      // Local runs only: executor threads blocked forever in ExecutorClassLoader (RPC class
      // download triggered by Janino class lookups, seen with jstack under sbt on Windows).
      // Interpreted evaluation avoids Janino; speed is irrelevant at this scale.
      .config("spark.sql.optimizer.runtime.bloomFilter.enabled", "false")
      .config("spark.sql.optimizer.runtimeFilter.semiJoinReduction.enabled", "false")
      .config("spark.sql.codegen.wholeStage", "false")
      .config("spark.sql.codegen.factoryMode", "NO_CODEGEN")
      .config("spark.local.dir", new File(tmp, "spark-local").getAbsolutePath)
      .config("spark.sql.warehouse.dir", new File(tmp, "warehouse").toURI.toString)
      .config("spark.hadoop.fs.file.impl", classOf[PermissionFreeLocalFileSystem].getName)
      .config("spark.hadoop.fs.file.impl.disable.cache", "true")
      .config("spark.hadoop.io.native.lib.available", "false")
      .config("spark.hadoop.fs.defaultFS", "file:///")
      .config("spark.driver.bindAddress", "127.0.0.1")
      .config("spark.driver.host", "127.0.0.1")
      .getOrCreate()

  /** Session for a cluster: takes everything from the submit configuration (`spark-submit`). The
    * shuffle partition count is set only when the caller passes one; otherwise the submit
    * configuration (or Spark's default) decides.
    */
  def cluster(appName: String, shufflePartitions: Option[Int]): SparkSession =
    val b = SparkSession.builder().appName(appName)
    shufflePartitions
      .fold(b)(n => b.config("spark.sql.shuffle.partitions", n.toString))
      .getOrCreate()
