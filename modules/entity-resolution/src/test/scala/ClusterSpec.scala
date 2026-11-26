package scholarchain.er.cluster

import java.nio.file.{Files, Path, Paths}
import org.scalatest.funsuite.AnyFunSuite
import scala.jdk.CollectionConverters.*
import scala.util.Random
import scholarchain.core.*
import scholarchain.core.Ids.*
import scholarchain.er.io.Ndjson
import scholarchain.er.policy.*
import scholarchain.er.run.*
import scholarchain.er.testkit.TestKit.*
import upickle.default.*

class ClusterSpec extends AnyFunSuite:
  private val s = settings

  private def pair(a: String, b: String) = if IdOrder.compare(a, b) <= 0 then (a, b) else (b, a)

  private def draft(kind: EntityKind, a: String, b: String, o: ResolutionOutcome) =
    val (l, r) = pair(a, b)
    Draft(kind, l, r, o, ResolutionPath.ExactId, None, List("test_reason"), Nil)

  test("union-find components are transitive and sorted") {
    val cs = Clusters.components(List("c", "a", "b", "d"), List(("a", "b"), ("b", "c")))
    assert(cs == List(List("a", "b", "c"), List("d")))
  }

  test("clusters come from accepted edges only; ORCID ids and fromCluster ids are core ids") {
    val d  = data(orcids = Map((A, 0) -> OrcidX))
    val o  = Resolver.run(d, List(pair(ref(A, 0), ref(E, 0))), s, None)
    val c0 = o.mentionClusters.find(_.members.contains(ref(A, 0))).get
    // A#0, B#0, C#0 (aligned) and E#0 (probabilistic accept) are one cluster
    assert(c0.members == List(ref(A, 0), ref(B, 0), ref(C, 0), ref(E, 0)).sorted(using IdOrder))
    assert(c0.resolvedId == ResearcherId.fromOrcid(OrcidX).toOption.get.value)
    val c1 = o.mentionClusters.find(_.members.contains(ref(A, 1))).get
    assert(c1.members.size == 3) // Bo Chen across A, B, C (E is not a candidate pair here)
    val anchor = MentionRef.parse(c1.members.min(using IdOrder)).toOption.get
    assert(c1.resolvedId == ResearcherId.fromCluster(anchor).value)
    // D#0 only unresolved against A#0: not merged
    val dc = o.mentionClusters.find(_.members.contains(ref(D, 0))).get
    assert(dc.members == List(ref(D, 0)))
    for c <- o.mentionClusters do
      assert(Wire.read[ResolvedCluster](write(Decisions.toCluster(c, prov, s))).isRight)
  }

  test("work clusters: DOI group gets the DOI work id, singletons keep their own id") {
    val o  = Resolver.run(data(), Nil, s, None)
    val wc = o.workClusters.find(_.members.contains(A)).get
    assert(wc.members == List(A, B, C).sorted(using IdOrder))
    assert(wc.resolvedId == WorkId.fromDoi("10.1/aaa").toOption.get.value)
    assert(o.workClusters.find(_.members == List(D)).get.resolvedId == D)
    // A and E share title, year and first author but have different DOIs: conflict, never merged
    assert(!wc.members.contains(E))
    val conflict = o.work.find(d => d.left == A && d.right == E || d.left == E && d.right == A)
    assert(conflict.exists(_.outcome == ResolutionOutcome.Conflict))
  }

  test(
    "a rejected pair inside an accepted component makes a conflicted component: no merge, conflict decision"
  ) {
    val d      = data()
    val ms     = List(ref(A, 0), ref(B, 0), ref(C, 0))
    val drafts = List(
      draft(EntityKind.Mention, ms(0), ms(1), ResolutionOutcome.Accepted),
      draft(EntityKind.Mention, ms(1), ms(2), ResolutionOutcome.Accepted),
      draft(EntityKind.Mention, ms(0), ms(2), ResolutionOutcome.Rejected)
    )
    val (cl, ds) = Clusters.mentionClusters(d, drafts)
    for m <- ms do assert(cl.find(_.members.contains(m)).get.members == List(m), m)
    val k = pair(ms(0), ms(2))
    val c = ds.find(_.key == k).get
    assert(c.outcome == ResolutionOutcome.Conflict && c.reasons.contains("transitive_cannot_link"))
    // Phase 11b ER-2: this used to expect the two accepted drafts to stay "accepted" although the
    // output split all three mentions into singletons, so the decisions contradicted the clusters.
    // An accept that the output does not merge is now a conflict that keeps its evidence: the
    // original reasons plus `accepted_not_merged_component_split` and `original_outcome_accepted`.
    assert(ds.count(_.outcome == ResolutionOutcome.Accepted) == 0)
    val cut = ds.filter(_.reasons.contains("accepted_not_merged_component_split"))
    assert(cut.map(_.key).toSet == Set(pair(ms(0), ms(1)), pair(ms(1), ms(2))))
    assert(
      cut.forall(x =>
        x.outcome == ResolutionOutcome.Conflict && x.reasons.head == "test_reason" &&
          x.reasons.contains("original_outcome_accepted")
      )
    ) // evidence kept
  }

  test("two distinct ORCID iDs in one accepted component are a conflict, never merged") {
    val d      = data(orcids = Map((A, 0) -> OrcidX, (E, 0) -> OrcidY))
    val drafts = List(
      draft(EntityKind.Mention, ref(A, 0), ref(B, 0), ResolutionOutcome.Accepted),
      draft(EntityKind.Mention, ref(B, 0), ref(E, 0), ResolutionOutcome.Accepted)
    )
    val (cl, ds) = Clusters.mentionClusters(d, drafts)
    assert(cl.find(_.members.contains(ref(A, 0))).get.members == List(ref(A, 0)))
    assert(
      ds.exists(x =>
        x.outcome == ResolutionOutcome.Conflict && x.reasons == List("transitive_orcid_conflict")
      )
    )
  }

  test("work cluster with two DOIs is a conflicted component") {
    val d      = data()
    val drafts = List(
      draft(EntityKind.Work, A, D, ResolutionOutcome.Accepted)
    )
    val (cl, ds) = Clusters.workClusters(d, drafts)
    assert(cl.find(_.members.contains(A)).get.members == List(A))
    assert(ds.exists(_.reasons.contains("transitive_doi_conflict")))
  }

  test("determinism: shuffled input order gives identical output") {
    val base = Resolver.run(
      data(orcids = Map((A, 0) -> OrcidX, (D, 0) -> OrcidX)),
      List(pair(ref(A, 0), ref(E, 0))),
      s,
      None
    )
    for seed <- 1 to 5 do
      val rnd = new Random(seed)
      val d   = ErData.build(
        rnd.shuffle(works),
        rnd.shuffle(mentions(Map((A, 0) -> OrcidX, (D, 0) -> OrcidX))),
        rnd.shuffle(groups)
      )
      val pairs = rnd.shuffle(List(pair(ref(A, 0), ref(E, 0)), pair(ref(A, 0), ref(E, 0))))
      val out   = Resolver.run(d, pairs, s, None)
      assert(out == base, s"seed $seed")
  }

  test("output decisions are canonical, unique and valid") {
    val o   = Resolver.run(data(), Nil, s, None)
    val all = o.mention ++ o.work
    assert(all.map(x => (x.kind, x.key)).distinct.size == all.size)
    all.foreach { d =>
      assert(IdOrder.compare(d.left, d.right) < 0)
      Decisions.toDecision(d, prov, s) // validates against the core contract
    }
  }

  // ---------------------------------------------------------------- LocalEr on a tiny hand-built fixture

  private def writeFixture(root: Path): LocalErParams =
    Ndjson.writeGz(root.resolve("work"), works)
    Ndjson.writeGz(root.resolve("mention"), mentions(Map((A, 0) -> OrcidX, (D, 0) -> OrcidX)))
    Ndjson.writeGz(root.resolve("exactIdGroup"), groups)
    Ndjson.writeGz(root.resolve("matchCandidate"), List.empty[MatchCandidate])
    val samples = root.resolve("samples")
    Files.createDirectories(samples)
    Files.write(samples.resolve("one.txt"), "sample".getBytes("UTF-8"))
    LocalErParams(
      root.resolve("matchCandidate"),
      root.resolve("work"),
      root.resolve("mention"),
      root.resolve("exactIdGroup"),
      None,
      Paths.get("config/er-values.PROVISIONAL.json"),
      samples,
      root.resolve("out"),
      "abc1234-dirty"
    )

  test("LocalEr on a hand-built fixture writes valid gzip NDJSON per kind and is deterministic") {
    val root     = Files.createTempDirectory("er-fixture")
    val p        = writeFixture(root)
    val rootName = root.getFileName.toString
    val (o1, sm) = LocalEr.run(p)
    val bytes1   = List("researcherDecision", "workDecision", "researcherCluster", "workCluster")
      .map(k => Files.readAllBytes(p.out.resolve(k).resolve("part-00000.gz")).toList)
    val (o2, _) = LocalEr.run(p)
    val bytes2  = List("researcherDecision", "workDecision", "researcherCluster", "workCluster")
      .map(k => Files.readAllBytes(p.out.resolve(k).resolve("part-00000.gz")).toList)
    assert(o1 == o2 && bytes1 == bytes2)
    val decisions = Ndjson.readDir[ResolutionDecision](p.out.resolve("researcherDecision"))
    assert(decisions.size == o1.mention.size && decisions.nonEmpty)
    assert(
      decisions.forall(d =>
        d.policyVersion == "v1" &&
          d.provenance.datasetId == "test-data" && d.provenance.datasetVersion == "test-data=v0" &&
          d.provenance.parameters.values.get("sampleSha256").exists(_.matches("[0-9a-f]{64}")) &&
          d.provenance.parameters.values.get("valuesFile").contains("er-values.PROVISIONAL.json") &&
          d.provenance.parameters.values.get("input.work").exists(_.endsWith(s"$rootName/work")) &&
          d.provenance.parameters.values
            .get("input.matchCandidate")
            .exists(_.endsWith("/matchCandidate"))
      )
    )
    // run-hash segment and kind are recorded in a relative form, never the absolute root
    assert(
      decisions.forall(_.provenance.parameters.values.values.forall(!_.contains(root.toString)))
    )
    assert(decisions.forall(!_.provenance.outputLocation.contains(root.toString)))
    val cl = Ndjson.readDir[ResolvedCluster](p.out.resolve("researcherCluster"))
    assert(cl.map(_.members.size).sum == d0.views.size)
    assert(sm.researcherPairs == o1.mention.size)
  }

  private def d0 = data()

  test("LocalEr refuses to run when adjudication is switched on (no adapter exists)") {
    val root = Files.createTempDirectory("er-fixture-on")
    val p    = writeFixture(root)
    val on   = Files.createTempFile("values", ".json")
    val txt  = new String(Files.readAllBytes(p.valuesFile), "UTF-8")
      .replace("\"match.adjudication.enabled\": false", "\"match.adjudication.enabled\": true")
    Files.write(on, txt.getBytes("UTF-8"))
    assertThrows[IllegalArgumentException](LocalEr.run(p.copy(valuesFile = on)))
  }

  /** The Phase 4 output of one local run, one directory per kind, found deterministically: the root
    * is `$SCHOLARCHAIN_ER_PHASE4_ROOT` or the highest-numbered `../hadoop/target/local-run*`; for
    * each kind the smallest `run-<hash>` directory that has it is used (a local run holds identical
    * duplicate runs). Returns None, with the reason, when the git-ignored output is absent.
    */
  private def phase4(kind: String, root: Path): Option[Path] =
    def kids(p: Path): List[Path] =
      val s = Files.list(p)
      try s.iterator().asScala.toList.sortBy(_.getFileName.toString)
      finally s.close()
    kids(root)
      .filter(_.getFileName.toString.startsWith("run-"))
      .flatMap(r => kids(r).filter(Files.isDirectory(_)))
      .map(_.resolve(kind))
      .find(Files.isDirectory(_))

  private def phase4Root: Option[Path] =
    sys.env.get("SCHOLARCHAIN_ER_PHASE4_ROOT").map(Paths.get(_)).orElse {
      val base = Paths.get("../hadoop/target")
      if !Files.isDirectory(base) then None
      else
        val s = Files.list(base)
        try
          s.iterator()
            .asScala
            .filter(p => p.getFileName.toString.matches("local-run[0-9]*"))
            .toList
            .sortBy(p => p.getFileName.toString.drop(9).toIntOption.getOrElse(0))
            .lastOption
        finally s.close()
    }

  test("LocalEr on the real Phase 4 sample output (guarded: hadoop/target is git-ignored)") {
    val root    = phase4Root
    val samples = Paths.get("../../datasets/samples")
    val dirs    = root.map(r =>
      List("matchCandidate", "work", "mention", "exactIdGroup").map(k => k -> phase4(k, r))
    )
    val ok = dirs.exists(_.forall(_._2.isDefined)) && Files.isDirectory(samples)
    if !ok then
      println(
        "*** SKIPPED: LocalEr real-data test. No Phase 4 local-run output found (looked in ../hadoop/target/local-run* or $SCHOLARCHAIN_ER_PHASE4_ROOT) or no datasets/samples. The real-data checks did NOT run."
      )
    assume(ok, "Phase 4 local-run output not present; real-data test skipped")
    val m       = dirs.get.map((k, v) => k -> v.get).toMap
    val out     = Files.createTempDirectory("er-real")
    val (o, sm) = LocalEr.run(
      LocalErParams(
        m("matchCandidate"),
        m("work"),
        m("mention"),
        m("exactIdGroup"),
        None,
        Paths.get("config/er-values.PROVISIONAL.json"),
        samples,
        out,
        "abc1234-dirty"
      )
    )
    assert(o.mention.size > 7000 && o.work.size >= 456)
    assert(
      o.work.count(d =>
        d.outcome == ResolutionOutcome.Accepted && d.path == ResolutionPath.ExactId
      ) == 456
    )
    // every conflict pair stays unmerged
    val conflictKeys = o.mention.filter(_.outcome == ResolutionOutcome.Conflict).map(_.key).toSet
    for c <- o.mentionClusters; (a, i) <- c.members.zipWithIndex; b <- c.members.drop(i + 1) do
      assert(!conflictKeys.contains((a, b)), s"conflict pair merged: $a $b")
    // Phase 11b ER-2: no accepted decision contradicts the clusters
    val clOf = o.mentionClusters.flatMap(c => c.members.map(_ -> c.resolvedId)).toMap
    for x <- o.mention if x.outcome == ResolutionOutcome.Accepted do
      assert(clOf.get(x.left) == clOf.get(x.right), s"accepted but not merged: ${x.key}")
    assert(sm.unresolvedRateResearcher < 0.2)
    // the original outcome of every cannot-link conflict is recorded
    assert(
      o.mention
        .filter(_.reasons.contains("transitive_cannot_link"))
        .forall(_.reasons.exists(_.startsWith("original_outcome_")))
    )
    // provenance records the input directories by relative name, with the run-hash segment
    val dec = Ndjson.readDir[ResolutionDecision](out.resolve("researcherDecision")).head
    val p   = dec.provenance.parameters.values
    assert(p("input.matchCandidate").matches("run-[0-9a-f]{64}/[^/]+/matchCandidate"))
    assert(
      dec.provenance.datasetId.contains("dblp") && dec.provenance.datasetVersion.contains("dblp=")
    )
  }
