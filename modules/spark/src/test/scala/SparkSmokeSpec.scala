package scholarchain.spark

import java.io.File
import org.scalatest.funsuite.AnyFunSuite
import org.apache.spark.sql.functions.*

class SparkSmokeSpec extends AnyFunSuite:
  // The shared test session is used and never stopped: stopping it would break every other suite
  // of this JVM.
  test("local session writes and reads partitioned Parquet without native Hadoop libraries") {
    val s   = TestKit.spark
    val dir = TestKit.tempDir("sc-spark-smoke")
    val df  = s.range(10).withColumn("p", col("id") % 2)
    val out = new File(dir, "out").toURI.toString
    df.write.partitionBy("p").parquet(out)
    assert(s.read.parquet(out).count() == 10L)
  }
