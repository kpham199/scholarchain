package scholarchain.er.eval

import java.nio.charset.StandardCharsets.{ISO_8859_1, UTF_8}
import java.nio.file.{Files, Path, Paths}
import org.scalatest.funsuite.AnyFunSuite
import scala.jdk.CollectionConverters.*
import scholarchain.er.policy.ErData

/** Option B enforcement: the separation of matcher code and gold/eval code is test-enforced only
  * (one sbt project). These tests scan the sources and the compiled classes.
  */
class LeakageSpec extends AnyFunSuite:
  private val srcDir = Paths.get("src/main/scala")

  private def sources: List[(String, String)] =
    val stream = Files.walk(srcDir) // recursive: a file in a sub-directory is scanned too
    try
      stream
        .iterator()
        .asScala
        .filter(_.getFileName.toString.endsWith(".scala"))
        .toList
        .sortBy(_.toString)
        .map(p => p.getFileName.toString -> new String(Files.readAllBytes(p), UTF_8))
    finally stream.close()

  /** The gold/eval files, fixed by NAME. A matcher file cannot opt out by what it declares. */
  private val EvalFiles =
    Set("Gold.scala", "Suggestion.scala", "Queue.scala", "Evaluation.scala", "Runners.scala")

  private def matcher = sources.filterNot((n, _) => EvalFiles(n))
  private def eval    = sources.filter((n, _) => EvalFiles(n))

  test("eval files declare the eval package; no other file declares or mentions it") {
    for (n, t) <- eval do
      assert(t.linesIterator.exists(_.startsWith("package scholarchain.er.eval")), n)
    for (n, t) <- matcher do
      assert(!t.contains("package scholarchain.er.eval"), s"$n declares the eval package")
  }

  test("the sources are found and split into matcher and eval files") {
    assert(
      matcher.map(_._1).contains("Policy.scala") && matcher.map(_._1).contains("Adjudication.scala")
    )
    assert(eval.map(_._1).contains("Gold.scala") && eval.map(_._1).contains("Suggestion.scala"))
  }

  test("no matcher source references the eval package, gold rows, gold files or label columns") {
    val banned = List(
      "scholarchain.er.eval",
      "GoldRow",
      "GoldFile",
      "GoldVerification",
      "human_label",
      "human_reviewer",
      "reviewed_on",
      "gold"
    )
    for (name, text) <- matcher; b <- banned do
      assert(!text.toLowerCase.contains(b.toLowerCase), s"$name mentions '$b'")
  }

  test("no matcher code reads a path under gold/ or a CSV") {
    for (name, text) <- matcher do
      assert(
        !text.contains("gold/") && !text.contains(".csv") && !text.contains("review-queue"),
        name
      )
  }

  test("compiled matcher classes do not reference the eval package") {
    val loc  = classOf[ErData].getProtectionDomain.getCodeSource.getLocation.toURI
    val root = Paths.get(loc)
    assert(Files.isDirectory(root), s"expected a class directory, got $root")
    val walk    = Files.walk(root)
    val classes =
      try walk.iterator().asScala.filter(_.toString.endsWith(".class")).toList
      finally walk.close()
    val matcherClasses =
      classes.filterNot(p => p.toString.replace('\\', '/').contains("/scholarchain/er/eval/"))
    assert(matcherClasses.nonEmpty)
    for p <- matcherClasses do
      val s = new String(Files.readAllBytes(p), ISO_8859_1)
      assert(!s.contains("scholarchain/er/eval") && !s.contains("scholarchain.er.eval"), p.toString)
  }

  test("the evidence-only Suggestion code does not import or reference the matcher (source scan)") {
    val text  = eval.find(_._1 == "Suggestion.scala").get._2
    val lines = text.linesIterator.filterNot(_.trim.startsWith("//")).toList
    assert(!lines.exists(l => l.trim.startsWith("import scholarchain")))
    val refs = lines.filter(_.contains("scholarchain."))
    assert(refs.forall(_.startsWith("package scholarchain.er.eval")), refs.toString)
    for m <- List(
        "Norm",
        "Features",
        "Scorer",
        "Resolver",
        "ResearcherPolicy",
        "WorkPolicy",
        "ErData",
        "Draft",
        "Decisions"
      )
    do assert(!text.matches("(?s).*\\b" + m + "\\b.*"), m)
  }

  test("the evidence-only Suggestion code does not reference the matcher (compiled classes)") {
    val loc  = classOf[ErData].getProtectionDomain.getCodeSource.getLocation.toURI
    val root = Paths.get(loc)
    val sug  = Files
      .walk(root)
      .iterator()
      .asScala
      .filter(p => p.getFileName.toString.startsWith("Suggestion") && p.toString.endsWith(".class"))
      .toList
    assert(sug.nonEmpty)
    for p <- sug do
      val s = new String(Files.readAllBytes(p), ISO_8859_1)
      for pkg <- List("norm", "features", "policy", "cluster", "adjudication", "ids", "io", "run")
      do assert(!s.contains(s"scholarchain/er/$pkg"), s"${p.getFileName} references $pkg")
  }

  test("the module depends on core only and has no network, Hadoop, Spark or AWS client code") {
    val banned = List(
      "java.net",
      "HttpClient",
      "HttpURLConnection",
      "software.amazon",
      "com.amazonaws",
      "org.apache.hadoop",
      "scholarchain.hadoop",
      "scholarchain.spark",
      "scholarchain.storage",
      "scholarchain.rag",
      "scholarchain.services"
    )
    for (name, text) <- sources; b <- banned do assert(!text.contains(b), s"$name mentions $b")
  }
