package scholarchain.hadoop

import org.scalatest.funsuite.AnyFunSuite
import scholarchain.core.*

/** End-to-end local MapReduce runs (LocalJobRunner) on the committed samples. */
class PipelineIntegrationSpec extends AnyFunSuite:
  import TestEnv.*

  private lazy val first = runPipeline("full")

  private def res = first._1

  test("five real MapReduce jobs ran in order and wrote _RUN.json and _SUCCESS") {
    assert(res.runs.map(_.jobName) == Pipeline.Jobs5)
    res.runs.foreach { r =>
      val d = kindDir(r, "x").getParentFile
      assert(new java.io.File(d, "_SUCCESS").exists(), r.jobName)
      assert(new java.io.File(d, "_RUN.json").exists(), r.jobName)
      assert(d.toURI.toString.contains(r.runId.pathSegment), r.jobName)
      val rr = Wire.read[RunReport](
        scala.io.Source.fromFile(new java.io.File(d, "_RUN.json"), "UTF-8").mkString
      )
      assert(
        rr.isRight && rr.toOption.get.manifest.runId == r.runId && rr.toOption.get.counters == r.counters,
        r.jobName
      )
    }
  }

  test("ingest: counters and outputs for the samples") {
    val j = res.run("ingest-normalize")
    info(j.counters.map(c => s"${c.group}/${c.name}=${c.value}").mkString(", "))
    assert(res.total("ingest-normalize", Counters.Input) == 152 + 152 + 152 + 25)
    assert(res.total("ingest-normalize", Counters.Rejected) == 0)
    assert(lines(j, "rejects").isEmpty && res.total("ingest-normalize", Counters.Conflict) == 0)
    val works = read[WorkRecord](lines(j, "work"))
    assert(works.size == 152 * 3)
    assert(
      works.groupBy(_.source).view.mapValues(_.size).toMap == Map(
        SourceType.Dblp     -> 152,
        SourceType.OpenAlex -> 152,
        SourceType.Crossref -> 152
      )
    )
    assert(lines(j, "researcher").size == 25)
    // provenance: dataset id and version from the manifest, the code version, a logical location without run id
    works.foreach { w =>
      assert(w.provenance.datasetId == w.source.wire)
      assert(w.provenance.parameters.values("inputFile") != "unknown")
      assert(w.provenance.datasetVersion == versions(w.source.wire))
      assert(
        w.provenance.codeVersion == CodeVersion && !w.provenance.outputLocation.contains("run-")
      )
    }
    assert(read[AuthorMention](lines(j, "mention")).forall(_.provenance.codeVersion == CodeVersion))
  }

  test("exact identifiers link the same DOI across sources") {
    val g    = read[ExactIdGroup](lines(res.run("exact-identifiers"), "exactIdGroup"))
    val dois = g.filter(_.scheme == IdScheme.Doi)
    assert(dois.size == 152)
    assert(dois.forall(_.members.size == 3))
    assert(
      dois.forall(
        _.memberSources == List(SourceType.Crossref, SourceType.Dblp, SourceType.OpenAlex).sortBy(
          _.wire
        )
      )
    )
    assert(dois.forall(!_.conflict))
  }

  test("teams: one team per work with authors, pairs n*(n-1)/2 on distinct provisional ids") {
    val j     = res.run("teams-and-pairs")
    val teams = read[PublicationTeam](lines(j, "team"))
    val aps   = read[AuthorPaperRecord](lines(j, "authorPaper"))
    val pairs = read[CoauthorPairRecord](lines(j, "pair"))
    assert(teams.size == 456)
    assert(aps.groupBy(_.workId).size == teams.size)
    assert(pairs.size.toLong == res.total("teams-and-pairs", Counters.EmittedPair))
    val byWork = pairs.groupBy(_.workId)
    teams.foreach { t =>
      val n = t.researcherIds.size
      assert(byWork.get(t.workId).map(_.size).getOrElse(0) <= n * (n - 1) / 2)
    }
    assert(
      pairs.forall(p => p.provenance.parameters.values("idScope") == "provisional-source-identity")
    )
    assert(res.gaugeMax("teams-and-pairs", Counters.MaxTeamSize) >= 2)
  }

  test("blocking and consolidation: canonical, unique candidates") {
    val c = read[MatchCandidate](lines(res.run("candidate-consolidation"), "matchCandidate"))
    assert(c.nonEmpty)
    assert(c.map(x => (x.mentionA.value, x.mentionB.value)).distinct.size == c.size)
    assert(c.forall(_.blockKeys.nonEmpty))
    val raw = read[MatchCandidate](lines(res.run("blocking-candidates"), "candidate"))
    assert(raw.size >= c.size)
    assert(res.total("candidate-consolidation", Counters.MergedCandidate) == raw.size - c.size)
  }

  test("repeat run gives equivalent sorted logical output") {
    val (res2, _)               = runPipeline("full2", rootDir = Some(first._2))
    def snap(r: PipelineResult) =
      r.runs.map { j =>
        j.jobName -> j.kinds.map { k =>
          val ls = lines(j, k)
          k -> ((ls.size, Js.sha(ls.sorted.mkString(System.lineSeparator()))))
        }.toMap
      }
    assert(snap(res) == snap(res2))
    assert(res.runs.map(_.runId) != res2.runs.map(_.runId))
  }
