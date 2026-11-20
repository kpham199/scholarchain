package scholarchain.hadoop

import java.io.File
import org.apache.hadoop.conf.Configuration
import org.apache.hadoop.fs.{FileStatus, LocalFileSystem, Path, RawLocalFileSystem}
import org.apache.hadoop.fs.permission.FsPermission
import org.apache.hadoop.metrics2.lib.DefaultMetricsSystem

/** Raw local filesystem that makes no permission or ownership calls. Hadoop's stock local
  * filesystem shells out to `winutils.exe` for these on Windows; this one reports fixed permissions
  * instead and lists directories with `java.io.File` (the stock listing calls native code on
  * Windows). OPT-IN: it is used only when a Configuration sets `fs.file.impl` to
  * [[PermissionFreeLocalFileSystem]] (see [[LocalCompat]]). Cluster runs use the stock classes.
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

/** `LocalFileSystem` (the type `LocalJobRunner` requires) over [[PermissionFreeRawFileSystem]],
  * without checksum files.
  */
final class PermissionFreeLocalFileSystem extends LocalFileSystem(new PermissionFreeRawFileSystem):
  setWriteChecksum(false)
  setVerifyChecksum(false)

/** Configuration for LocalJobRunner runs that need no native Hadoop libraries, no `winutils.exe`
  * and no HADOOP_HOME. Everything the local runner writes goes under `workDir`.
  */
object LocalCompat:
  def configure(conf: Configuration, workDir: File): Configuration =
    val c = new Configuration(conf)
    val w = workDir.getAbsoluteFile.toURI.getPath.stripSuffix("/")
    c.set("mapreduce.framework.name", "local")
    c.set("fs.defaultFS", "file:///")
    c.set("fs.file.impl", classOf[PermissionFreeLocalFileSystem].getName)
    c.setBoolean("fs.file.impl.disable.cache", false)
    c.setBoolean("io.native.lib.available", false)
    c.setInt("mapreduce.task.io.sort.mb", 16) // local runs hold one sort buffer per task
    c.set("hadoop.tmp.dir", workDir.getAbsolutePath + File.separator + "tmp")
    c.set("mapreduce.cluster.local.dir", workDir.getAbsolutePath + File.separator + "local")
    c.set(
      "mapreduce.jobtracker.staging.root.dir",
      workDir.getAbsolutePath + File.separator + "staging"
    )
    // several jobs in one JVM register the same metrics sources
    DefaultMetricsSystem.setMiniClusterMode(true)
    c
