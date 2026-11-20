package scholarchain.adversarial

import java.io.File
import java.util.Locale
import org.scalatest.funsuite.AnyFunSuite
import scholarchain.core.*
import scholarchain.hadoop.*

/** Invariants that must hold for every output of every job, whatever the input:
  *   - every emitted record parses through the core validators and carries valid provenance;
  *   - the sorted logical output does not depend on input file order, on the number of reduce
  *     partitions, on the run nonce, or on the JVM default locale (run 2 changes all four at once;
  *     if it ever differs, bisect by re-running with one change at a time);
  *   - nothing is written outside the test directory; outputs stay tiny.
  */
class CrossCuttingSpec extends AnyFunSuite:
  import Adv.*

  private val tr = Locale.forLanguageTag("tr-TR")

  private lazy val second: Corpus.Run =
    val old = Locale.getDefault
    Locale.setDefault(tr)
    try Corpus.second()
    finally Locale.setDefault(old)

  private val DatasetIds = Set("dblp", "openalex", "crossref", "orcid")

  private def provenanceOf(kind: String, line: String): Option[Provenance] = kind match
    case "work"           => Some(parse[WorkRecord](line).provenance)
    case "workDetail"     => Some(parse[WorkDetail](line).provenance)
    case "mention"        => Some(parse[AuthorMention](line).provenance)
    case "researcher"     => Some(parse[CanonicalResearcher](line).provenance)
    case "venue"          => Some(parse[Venue](line).provenance)
    case "institution"    => Some(parse[Institution](line).provenance)
    case "topic"          => Some(parse[Topic](line).provenance)
    case "link"           => Some(parse[EnrichmentLink](line).provenance)
    case "exactIdKey"     => Some(parse[ExactIdKey](line).provenance)
    case "exactIdGroup"   => Some(parse[ExactIdGroup](line).provenance)
    case "team"           => Some(parse[PublicationTeam](line).provenance)
    case "authorPaper"    => Some(parse[AuthorPaperRecord](line).provenance)
    case "pair"           => Some(parse[CoauthorPairRecord](line).provenance)
    case "matchCandidate" => Some(parse[MatchCandidate](line).provenance)
    case "candidate"      => Some(parse[MatchCandidate](line).provenance)
    case "rejects"        => Some(parse[RejectRecord](line).provenance)
    case "mentionContext" => Some(upickle.default.read[MentionContext](line).provenance)
    case "reports"        =>
      val j = ujson.read(line)
      assert(j("report").str.startsWith("oversize_"), line)
      None
    case other => fail(s"no validator registered for output kind '$other'; add one to this spec")

  private def checkAll(res: PipelineResult, expectLocationPrefix: String): Map[String, Int] =
    res.runs.flatMap { run =>
      run.kinds.map { kind =>
        val ls = Adv.lines(run, kind)
        assert(ls.nonEmpty, s"${run.jobName}/$kind is empty")
        ls.foreach { l =>
          provenanceOf(kind, l).foreach { p =>
            assert(Validation.provenance("provenance", p).isEmpty, l)
            assert(p.codeVersion == CodeVersion, l)
            assert(p.datasetVersion.nonEmpty && p.datasetVersion != "UNKNOWN", l)
            assert(p.outputLocation.startsWith(expectLocationPrefix), l)
            assert(!p.outputLocation.contains("run-"), "records must not carry run ids")
            assert(p.parameters.values.contains("job"), l)
          }
        }
        s"${run.jobName}/$kind" -> ls.size
      }
    }.toMap

  test("every record of every job validates and carries provenance (corpus run)") {
    val prefix = new File(Corpus.first.dir, "out").getPath.replace('\\', '/')
    val counts = checkAll(Corpus.first.res, prefix)
    assert(Corpus.first.res.runs.map(_.jobName) == Pipeline.Jobs5)
    // the corpus makes every important output kind non-empty, rejects included
    List(
      "ingest-normalize/work",
      "ingest-normalize/mention",
      "ingest-normalize/rejects",
      "ingest-normalize/researcher",
      "exact-identifiers/exactIdGroup",
      "exact-identifiers/rejects",
      "teams-and-pairs/team",
      "teams-and-pairs/pair",
      "teams-and-pairs/authorPaper",
      "blocking-candidates/candidate",
      "candidate-consolidation/matchCandidate"
    ).foreach(k => assert(counts.contains(k), s"$k missing from ${counts.keys.toList.sorted}"))
  }

  test("every record of the scale run (500-author paper, oversize blocks) validates too") {
    val prefix = new File(ScaleRun.run.dir, "out").getPath.replace('\\', '/')
    val counts = checkAll(ScaleRun.run.res, prefix)
    assert(counts("teams-and-pairs/reports") == 2 && counts("blocking-candidates/reports") == 2)
  }

  test("every ingest reject names a known reason, a located source and a hash of the raw record") {
    val rs = Adv.recs[RejectRecord](Corpus.first.res.run("ingest-normalize"), "rejects")
    assert(rs.map(_.reason).toSet.subsetOf(RejectReason.values.toSet))
    assert(rs.forall(r => r.sourceLocator.nonEmpty && r.rawSha256.matches("[0-9a-f]{64}")))
    assert(rs.exists(_.reason == RejectReason.MissingRequiredField))
    assert(rs.exists(_.reason == RejectReason.MissingKey))
    assert(rs.exists(_.reason == RejectReason.MalformedInput))
    assert(rs.exists(_.reason == RejectReason.InvalidValue))
    assert(rs.exists(_.reason == RejectReason.DuplicateConflict))
    assert(rs.map(_.provenance.datasetId).toSet == DatasetIds)
  }

  test(
    "same inputs, reversed file order, 1 partition instead of 4, tr-TR locale: identical sorted output"
  ) {
    val a = Corpus.first.res
    val b = second.res
    assert(a.runs.map(_.jobName) == b.runs.map(_.jobName))
    assert(a.runs.map(_.runId).toSet.intersect(b.runs.map(_.runId).toSet).isEmpty, "run ids differ")
    a.runs.zip(b.runs).foreach { (ra, rb) =>
      assert(ra.kinds == rb.kinds, s"${ra.jobName}: output kinds differ")
      val la = logical(ra)
      val lb = logical(rb)
      ra.kinds.foreach(k => assert(la(k) == lb(k), s"${ra.jobName}/$k differs"))
      assert(totals(ra) == totals(rb), s"${ra.jobName}: counters differ")
    }
    // gauges are per partition, so compare their maxima
    assert(
      a.gaugeMax("teams-and-pairs", Counters.MaxTeamSize) == b.gaugeMax(
        "teams-and-pairs",
        Counters.MaxTeamSize
      )
    )
    assert(
      a.gaugeMax("blocking-candidates", Counters.MaxBlockSize) == b.gaugeMax(
        "blocking-candidates",
        Counters.MaxBlockSize
      )
    )
  }

  test("run ids are well formed and distinct per job") {
    val a = Corpus.first.res.runs.map(_.runId.value)
    assert(a.distinct.size == a.size)
    assert(a.forall(_.matches("run:[0-9a-f]{64}")))
  }

  test(
    "all output is inside tests/target/adversarial; tracked trees are untouched; sizes are tiny"
  ) {
    val rootPath = Adv.root.getCanonicalPath
    List(Corpus.first, ScaleRun.run, second).foreach { r =>
      r.res.runs.foreach { j =>
        assert(runDir(j).getCanonicalPath.startsWith(rootPath), j.dir.toString)
      }
    }
    assert(dirBytes(Corpus.first.dir) < 4L * 1024 * 1024, dirBytes(Corpus.first.dir).toString)
    val now = snapshotTrees()
    assert(now == Adv.baseline, "a tracked tree changed during the run")
    val outFiles = Option(new File(Corpus.first.dir, "out").listFiles()).toList.flatten
    assert(outFiles.nonEmpty && outFiles.forall(_.getName.startsWith("run-")))
  }
