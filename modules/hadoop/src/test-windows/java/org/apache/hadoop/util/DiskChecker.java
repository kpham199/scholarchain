package org.apache.hadoop.util;

import java.io.File;
import java.io.IOException;
import org.apache.hadoop.fs.LocalFileSystem;
import org.apache.hadoop.fs.Path;
import org.apache.hadoop.fs.permission.FsPermission;

/**
 * WINDOWS-ONLY TEST SHIM. Replaces Hadoop's DiskChecker on the Test classpath when the build runs
 * on Windows (see build.sbt, src/test-windows). The real class tests directories through
 * NativeIO.Windows.access, which needs hadoop.dll and fails with UnsatisfiedLinkError, and
 * LocalDirAllocator (used by LocalJobRunner) hard-codes it. This shim only creates the directory
 * when it is missing and makes no access checks. It is never packaged into the job jar.
 */
public class DiskChecker {
  public static class DiskErrorException extends IOException {
    public DiskErrorException(String msg) {
      super(msg);
    }

    public DiskErrorException(String msg, Throwable cause) {
      super(msg, cause);
    }
  }

  public static class DiskOutOfSpaceException extends IOException {
    public DiskOutOfSpaceException(String msg) {
      super(msg);
    }
  }

  public static void checkDir(File dir) throws DiskErrorException {
    if (!dir.isDirectory() && !dir.mkdirs()) {
      throw new DiskErrorException("Cannot create directory: " + dir);
    }
  }

  public static void checkDirWithDiskIo(File dir) throws DiskErrorException {
    checkDir(dir);
  }

  public static void checkDir(LocalFileSystem fs, Path dir, FsPermission expected)
      throws DiskErrorException, IOException {
    checkDir(fs.pathToFile(dir));
  }

  public static void checkDirWithDiskIo(LocalFileSystem fs, Path dir, FsPermission expected)
      throws DiskErrorException, IOException {
    checkDir(fs.pathToFile(dir));
  }
}
