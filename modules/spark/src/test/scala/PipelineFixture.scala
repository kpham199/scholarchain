package scholarchain.spark

import java.io.File
import scholarchain.core.*
import scholarchain.core.GraphIds.*
import scholarchain.core.Ids.*
import scholarchain.spark.TestKit.{writeLinesGz, writeNdjsonGz}

/** The small hand-checkable pipeline fixture. Expected values were worked out by hand (see the
  * comments on each fixture group). Inputs are written with the core record classes, so the readers
  * see the real wire format. One definition, used by [[PipelineSpec]] (flat layout) and by
  * [[FixtureWriter]] (the `--teams`/`--ingest`/`--er` layout that [[Main]] reads). No Spark session
  * is needed to write it.
  */
object PipelineFixture:

  val prov = Provenance("dblp", "v-test", "abcdef1", Map("job" -> "fixture"), "fixture")
  // the Hadoop teams-and-pairs job (authorPaper, pair) has its own code version
  val teamsProv = prov.copy(codeVersion = "1234567")

  def wid(s: String) =
    WorkId.parse(s).fold(e => throw new AssertionError(e.toString), identity)
  def mref(w: String, pos: Int) =
    MentionRef.of(wid(w), pos).fold(e => throw new AssertionError(e.toString), identity)

  // ---- fixture works
  val w1    = "work:dblp:t/w1"    // 2020: Ann, Bob, Cy
  val w1x   = "work:doi:10.1/w1x" // 2020 crossref twin of w1: Ann, Bob. Same canonical work.
  val w2    = "work:dblp:t/w2"    // 2021: Ann, Bob
  val w3    = "work:dblp:t/w3"    // 2020: Cy, Dee
  val w4    = "work:dblp:t/w4"    // 2019 (outside the window): Ann, Eve
  val w5    = "work:dblp:t/w5"    // 2020: Fay alone
  val w6    = "work:dblp:t/w6"    // 2021: Dee twice (two spellings resolved into one researcher)
  val w7    = "work:dblp:t/w7"    // 2020: Ann, Gus1
  val w8    = "work:dblp:t/w8"    // 2021: Bob, Gus2 (Gus1 and Gus2 are in conflict, unmerged)
  val ghost = "work:dblp:t/ghost" // author-paper record without a work record
  // SP-1 fixture (only with FixtureOpts.slotSplit): one work in dblp (wm) and crossref (wmx), one
  // work cluster. Slot 0 is "Hans Müller" in dblp and "Hans Mueller" in crossref; entity
  // resolution left that pair Unresolved (aligned_slot_name_mismatch), so they are two researchers.
  val wm  = "work:dblp:t/wm"
  val wmx = "work:doi:10.1/wm"

  case class M(work: String, pos: Int, name: String, who: String, source: SourceType)
  val mentions = List(
    M(w1, 0, "Ann", "Ann", SourceType.Dblp),
    M(w1, 1, "Bob", "Bob", SourceType.Dblp),
    M(w1, 2, "Cy", "Cy", SourceType.Dblp),
    M(w1x, 0, "A. Ann", "Ann", SourceType.Crossref),
    M(w1x, 1, "B. Bob", "Bob", SourceType.Crossref),
    M(w2, 0, "Ann", "Ann", SourceType.Dblp),
    M(w2, 1, "Bob", "Bob", SourceType.Dblp),
    M(w3, 0, "Cy", "Cy", SourceType.Dblp),
    M(w3, 1, "Dee", "Dee", SourceType.Dblp),
    M(w4, 0, "Ann", "Ann", SourceType.Dblp),
    M(w4, 1, "Eve", "Eve", SourceType.Dblp),
    M(w5, 0, "Fay", "Fay", SourceType.Dblp),
    M(w6, 0, "Dee", "Dee", SourceType.Dblp),
    M(w6, 1, "D. Dee", "Dee", SourceType.Dblp),
    M(w7, 0, "Ann", "Ann", SourceType.Dblp),
    M(w7, 1, "Gus", "Gus1", SourceType.Dblp),
    M(w8, 0, "Bob", "Bob", SourceType.Dblp),
    M(w8, 1, "Gus", "Gus2", SourceType.Dblp)
  )
  val slotMentions = List(
    M(wm, 0, "Hans Müller", "HansD", SourceType.Dblp),
    M(wm, 1, "Ann Lee", "AnnLee", SourceType.Dblp),
    M(wm, 2, "Bo Chen", "BoChen", SourceType.Dblp),
    M(wmx, 0, "Hans Mueller", "HansC", SourceType.Crossref),
    M(wmx, 1, "Ann Lee", "AnnLee", SourceType.Crossref),
    M(wmx, 2, "Bo Chen", "BoChen", SourceType.Crossref)
  )
  val years = Map(
    wm    -> 2020,
    wmx   -> 2020,
    w1    -> 2020,
    w1x   -> 2020,
    w2    -> 2021,
    w3    -> 2020,
    w4    -> 2019,
    w5    -> 2020,
    w6    -> 2021,
    w7    -> 2020,
    w8    -> 2021,
    ghost -> 2020
  )

  /** Canonical researcher ID per person (what the Phase 5 clusters say). */
  def canonical(who: String): String =
    ResearcherId.fromIdentity(SourceType.Dblp, who, who).value

  /** Provisional (Hadoop) ID per mention. */
  def provisional(m: M): String =
    ResearcherId.fromIdentity(m.source, s"${m.work}#${m.pos}", m.name).value

  def pairRecord(x: M, y: M): CoauthorPairRecord =
    val List(lo, hi) = List(x, y).sortBy(provisional)(using IdOrder)
    def r(s: String) =
      ResearcherId.parse(s).fold(e => throw new AssertionError(e.toString), identity)
    CoauthorPairRecord(
      1,
      r(provisional(lo)),
      r(provisional(hi)),
      wid(x.work),
      years(x.work),
      lo.pos,
      hi.pos,
      mref(lo.work, lo.pos),
      mref(hi.work, hi.pos),
      prov
    )

  /** Deliberate defects for the input checks. */
  case class FixtureOpts(
      workVersion: String = "v-test",
      dupMention: Boolean = false,
      dupWork: Boolean = false,
      badSchemaPair: Boolean = false,
      badIdPair: Boolean = false,
      teamsVersion: String = "v-test",
      unmappedPair: Boolean = false,
      slotSplit: Boolean = false
  )

  def writeFixtureTo(dirOf: String => File, opts: FixtureOpts): InputPaths =
    val workProv       = prov.copy(datasetVersion = opts.workVersion)
    val teamsP         = teamsProv.copy(datasetVersion = opts.teamsVersion)
    def d(n: String)   = dirOf(n)
    def rid(s: String) =
      ResearcherId.parse(s).fold(e => throw new AssertionError(e.toString), identity)
    val ms        = mentions ++ (if opts.slotSplit then slotMentions else Nil)
    val dblpWorks =
      List(w1, w2, w3, w4, w5, w6, w7, w8) ++ (if opts.slotSplit then List(wm) else Nil)
    val slotWorks =
      if opts.slotSplit then
        List(
          WorkRecord(
            1,
            wid(wmx),
            SourceType.Crossref,
            "10.1/wm",
            "Title of wm (crossref)",
            2020,
            Some("10.1/wm"),
            None,
            workProv
          )
        )
      else Nil
    writeNdjsonGz(
      d("work"),
      slotWorks ++ dblpWorks.map(w =>
        WorkRecord(
          1,
          wid(w),
          SourceType.Dblp,
          w.stripPrefix("work:dblp:"),
          s"Title of $w",
          years(w),
          None,
          Some(if w == w2 then "venue:issn:1111-1111" else "venue:dblp:v1"),
          workProv
        )
      ) :+ WorkRecord(
        1,
        wid(w1x),
        SourceType.Crossref,
        "10.1/w1x",
        "Title of w1 (crossref)",
        2020,
        Some("10.1/w1x"),
        None,
        workProv
      )
    )
    writeNdjsonGz(
      d("mention"),
      ms.map(m => AuthorMention(1, wid(m.work), m.pos, m.source, m.name, None, None, prov))
    )
    writeNdjsonGz(
      d("authorPaper"),
      ms.map(m =>
        AuthorPaperRecord(
          1,
          mref(m.work, m.pos),
          wid(m.work),
          m.pos,
          rid(provisional(m)),
          years(m.work),
          m.source,
          teamsP
        )
      ) :+ AuthorPaperRecord(
        1,
        mref(ghost, 0),
        wid(ghost),
        0,
        rid(ResearcherId.fromIdentity(SourceType.Dblp, "ghost", "Ghost").value),
        2020,
        SourceType.Dblp,
        teamsP
      )
    )
    def m(w: String, pos: Int) = ms.find(x => x.work == w && x.pos == pos).get
    val slotPairs              =
      if opts.slotSplit then
        for
          w      <- List(wm, wmx)
          (i, j) <- List((0, 1), (0, 2), (1, 2))
        yield pairRecord(m(w, i), m(w, j))
      else Nil
    writeNdjsonGz(
      d("pair"),
      slotPairs ++ List(
        pairRecord(m(w1, 0), m(w1, 1)),
        pairRecord(m(w1, 0), m(w1, 2)),
        pairRecord(m(w1, 1), m(w1, 2)),
        pairRecord(m(w1x, 0), m(w1x, 1)),
        pairRecord(m(w2, 0), m(w2, 1)),
        pairRecord(m(w3, 0), m(w3, 1)),
        pairRecord(m(w4, 0), m(w4, 1)),
        pairRecord(m(w6, 0), m(w6, 1)),
        pairRecord(m(w7, 0), m(w7, 1)),
        pairRecord(m(w8, 0), m(w8, 1))
      ).map(_.copy(provenance = teamsP))
    )
    // a pair whose second mention (w2 position 7) does not exist: it maps to no researcher
    if opts.unmappedPair then
      writeLinesGz(
        d("pair"),
        "part-00001.gz",
        List(
          Wire.write(
            pairRecord(m(w2, 0), m(w2, 1)).copy(mentionRefB = mref(w2, 7), provenance = teamsP)
          )
        )
      )
    // deliberate input defects (separate part file, so the valid file is untouched)
    if opts.badSchemaPair then
      writeLinesGz(
        d("pair"),
        "part-00001.gz",
        List(
          Wire
            .write(pairRecord(m(w2, 0), m(w2, 1)))
            .replaceFirst("\"schemaVersion\":1", "\"schemaVersion\":2")
        )
      )
    if opts.badIdPair then
      writeLinesGz(
        d("pair"),
        "part-00001.gz",
        List(
          Wire
            .write(pairRecord(m(w2, 0), m(w2, 1)))
            .replaceFirst("\"a\":\"[^\"]*\"", "\"a\":\"rid:sc:zz\"")
        )
      )
    writeNdjsonGz(
      d("venue"),
      List(Venue(1, "venue:issn:1111-1111", "Journal One", List("1111-1111"), prov))
    )
    writeNdjsonGz(
      d("institution"),
      List(Institution(1, "inst:ror:0aaaaaa00", "Uni A", Some("ror:0aaaaaa00"), prov))
    )
    writeNdjsonGz(
      d("link"),
      List(
        EnrichmentLink(
          1,
          LinkType.MentionInstitution,
          mref(w1, 0).value,
          "inst:ror:0aaaaaa00",
          None,
          SourceType.Dblp,
          prov
        ),
        EnrichmentLink(
          1,
          LinkType.MentionInstitution,
          mref(w1, 1).value,
          "inst:ror:9missing",
          None,
          SourceType.Dblp,
          prov
        )
      )
    )
    // Phase 5 output: researcher clusters (every mention once) and the work cluster
    val clusterRows = ms.groupBy(_.who).toList.sortBy(_._1).map { (who, ms) =>
      ResolvedCluster(
        1,
        EntityKind.Mention,
        canonical(who),
        ms.map(x => mref(x.work, x.pos).value).sorted(using IdOrder),
        "v1",
        prov
      )
    }
    val extraMentionCluster =
      if opts.dupMention then
        List(
          ResolvedCluster(
            1,
            EntityKind.Mention,
            ResearcherId.fromIdentity(SourceType.Dblp, "Fay2", "Fay2").value,
            List(mref(w5, 0).value),
            "v1",
            prov
          )
        )
      else Nil
    writeNdjsonGz(d("researcherCluster"), clusterRows ++ extraMentionCluster)
    val slotWorkCluster =
      if opts.slotSplit then
        List(
          ResolvedCluster(1, EntityKind.Work, wmx, List(wm, wmx).sorted(using IdOrder), "v1", prov)
        )
      else Nil
    val extraWorkCluster =
      if opts.dupWork then List(ResolvedCluster(1, EntityKind.Work, w1, List(w1), "v1", prov))
      else Nil
    writeNdjsonGz(
      d("workCluster"),
      List(
        ResolvedCluster(1, EntityKind.Work, w1x, List(w1, w1x).sorted(using IdOrder), "v1", prov)
      ) ++ extraWorkCluster ++ slotWorkCluster
    )
    def dec(l: String, r: String, outcome: ResolutionOutcome, reason: String = "fixture") =
      val List(lo, hi) = List(l, r).sorted(using IdOrder)
      ResolutionDecision(
        1,
        EntityKind.Mention,
        lo,
        hi,
        outcome,
        ResolutionPath.ExactId,
        None,
        "v1",
        "er-features-v1",
        Nil,
        List(reason),
        None,
        prov
      )
    writeNdjsonGz(
      d("researcherDecision"),
      List(
        dec(mref(w7, 1).value, mref(w8, 1).value, ResolutionOutcome.Conflict),
        dec(mref(w3, 1).value, mref(w6, 0).value, ResolutionOutcome.Unresolved)
      ) ++ (if opts.slotSplit then
              List(
                dec(
                  mref(wm, 0).value,
                  mref(wmx, 0).value,
                  ResolutionOutcome.Unresolved,
                  "aligned_slot_name_mismatch"
                )
              )
            else Nil)
    )
    InputPaths(
      d("authorPaper").getPath,
      d("pair").getPath,
      d("work").getPath,
      d("mention").getPath,
      d("venue").getPath,
      d("institution").getPath,
      d("link").getPath,
      d("researcherCluster").getPath,
      d("workCluster").getPath,
      d("researcherDecision").getPath
    )

  /** Flat layout (every table directly under `root`), as [[PipelineSpec]] uses it. */
  def writeFixture(root: File, opts: FixtureOpts = FixtureOpts()): InputPaths =
    writeFixtureTo(new File(root, _), opts)

  /** Table names per input group of [[Main]] (`--teams`, `--ingest`, `--er`). */
  val TeamsTables: List[String]  = List("authorPaper", "pair")
  val IngestTables: List[String] = List("work", "mention", "venue", "institution", "link")
  val ErTables: List[String]     = List("researcherCluster", "workCluster", "researcherDecision")

  /** `<root>/teams/<t>`, `<root>/ingest/<t>` or `<root>/er/<t>`, the layout [[Main]] reads. */
  def mainLayoutDir(root: File)(table: String): File =
    val group =
      if TeamsTables.contains(table) then "teams"
      else if IngestTables.contains(table) then "ingest"
      else if ErTables.contains(table) then "er"
      else throw new IllegalArgumentException(s"unknown fixture table $table")
    new File(new File(root, group), table)

  /** Label and canonical researcher ID per person of the default fixture, in fixture order (Ann,
    * Bob, Cy, Dee, Eve, Fay, Gus1, Gus2). Taken from the input definition, never from output.
    */
  def labels: List[(String, String)] =
    mentions.map(_.who).distinct.map(who => who -> canonical(who))
