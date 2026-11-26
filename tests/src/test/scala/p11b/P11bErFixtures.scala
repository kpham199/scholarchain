package scholarchain.adversarial.p11b

import java.io.File
import java.nio.file.Path
import scholarchain.core.*
import scholarchain.core.Ids.*
import scholarchain.er.cluster.*
import scholarchain.er.features.*
import scholarchain.er.norm.Norm
import scholarchain.er.policy.*
import scholarchain.er.run.LocalEr

/** Phase 11b cross-module fixtures (test-engineer) for adversarial categories 6 and 9: what the
  * REAL entity-resolution pipeline (`Resolver.run`, the same entry point LocalEr and EvalRunner
  * use) hands to Spark as researcher clusters and pair decisions.
  *
  * Only APIs that already existed at baseline 959f7d6 are used here (core records, `ErData.build`,
  * `Resolver.run`, `ErOutput`, `ClusterOut`, `Draft`, `Norm`, `LocalEr.loadSettings`), so these
  * specs compile unchanged against the baseline and can show fail-before.
  *
  * All records are made up. Candidate pairs play the role of the Hadoop Phase 4 candidates; a
  * fixture that leaves a pair out models the reviewer's "oversize common-name block skipped" case
  * (BlockingJobs drops blocks above the size limit). No network, no AWS, no model, no clock.
  */
object P11bEr:
  val prov: Provenance =
    Provenance("p11b-fixture", "v0", "abc1234", Map("fixture" -> "p11b"), "test://p11b")

  /** The repository root (the directory with build.sbt), whatever the forked test JVM's cwd is. */
  lazy val repoRoot: File =
    Iterator
      .iterate(new File(".").getAbsoluteFile)(_.getParentFile)
      .takeWhile(_ != null)
      .find(d => new File(d, "build.sbt").isFile)
      .getOrElse(sys.error("p11b: repository root (build.sbt) not found"))

  /** The checked-in PROVISIONAL ER values (thresholds 0.85 accept, 0.55 review). */
  lazy val valuesFile: Path =
    repoRoot.toPath.resolve("modules/entity-resolution/config/er-values.PROVISIONAL.json")

  lazy val settings: ErSettings = LocalEr.loadSettings(valuesFile)

  def wid(s: String): WorkId =
    WorkId.parse(s).fold(es => throw new IllegalArgumentException(es.toString), identity)

  def ref(w: String, p: Int): String = s"mref:$w#$p"

  val Venue = "venue:dblp:conf/p11b"
  val Aff   = "University of Northwind"

  def work(
      id: String,
      title: String,
      year: Int,
      doi: Option[String],
      src: SourceType = SourceType.Dblp
  ): WorkRecord = WorkRecord(1, wid(id), src, id, title, year, doi, Some(Venue), prov)

  def mention(
      w: String,
      pos: Int,
      name: String,
      orcid: Option[String] = None,
      src: SourceType = SourceType.Dblp
  ): AuthorMention = AuthorMention(1, wid(w), pos, src, name, orcid, Some(Aff), prov)

  def group(scheme: IdScheme, value: String, members: List[String]): ExactIdGroup =
    ExactIdGroup(
      1,
      scheme,
      value,
      members.sorted(using IdOrder),
      List(SourceType.Dblp),
      false,
      prov
    )

  def canon(a: String, b: String): (String, String) =
    if IdOrder.compare(a, b) <= 0 then (a, b) else (b, a)

  /** The same three coauthors on every fixture paper, so name-identical mentions on different
    * papers score at or above the accept threshold (shared coauthors 3, Jaccard 1, same venue, year
    * and affiliation).
    */
  val Coauthors: List[String] = List("Ann Lee", "Bo Chen", "Cy Dunn")

  /** Title suffixes: overlapping titles, pairwise different token sets. */
  val Suffix: List[String] = List("", "Revisited", "Extended", "Again", "Reloaded")

  /** One fixture: records plus the candidate pairs Hadoop would have emitted. */
  final case class Fx(
      works: List[WorkRecord],
      mentions: List[AuthorMention],
      groups: List[ExactIdGroup],
      candidates: List[(String, String)]
  ):
    def ++(o: Fx): Fx =
      Fx(works ++ o.works, mentions ++ o.mentions, groups ++ o.groups, candidates ++ o.candidates)
    def data: ErData    = ErData.build(works, mentions, groups)
    def run(): ErOutput = Resolver.run(data, candidates, settings, None)

  /** A paper with `first` at position 0 and the fixture coauthors after it. */
  private def paper(
      id: String,
      title: String,
      first: String,
      doi: Option[String],
      src: SourceType,
      orcid: Option[String] = None,
      year: Int = 2019
  ): (WorkRecord, List[AuthorMention]) =
    (
      work(id, title, year, doi, src),
      mention(id, 0, first, orcid, src) :: Coauthors.zipWithIndex.map((n, i) =>
        mention(id, i + 1, n, None, src)
      )
    )

  // ------------------------------------------------------------------ ER-1 (category 9)
  /** One DOI group per given name: a dblp record with the initial-only `initialName` aligned with a
    * crossref record that spells the given name out. The dblp initial-only mentions of consecutive
    * groups are Phase 4 candidates; the full names are never paired with each other.
    *
    * `chain("a", "J. Smith", List("John Smith", "Jane Smith"))` is the reviewer's ER-1 input.
    */
  final case class Chain(fx: Fx, initials: List[String], full: List[String])

  def chain(tag: String, initialName: String, fullNames: List[String]): Chain =
    val parts = fullNames.zipWithIndex.map { (full, i) =>
      val d     = s"10.77/$tag${i}p"
      val dblpW = s"work:dblp:conf/p11b/$tag${i}P"
      val crW   = s"work:doi:$d"
      // overlapping titles whose token sets are never equal (no accidental work merge)
      val title    = s"Graph Kernels ${Suffix(i)}".trim
      val (w1, m1) = paper(dblpW, title, initialName, Some(d), SourceType.Dblp)
      val (w2, m2) = paper(crW, title, full, Some(d), SourceType.Crossref)
      (List(w1, w2), m1 ++ m2, group(IdScheme.Doi, d, List(dblpW, crW)), ref(dblpW, 0), ref(crW, 0))
    }
    val initials = parts.map(_._4)
    val cands    = initials.zip(initials.drop(1)).map((a, b) => canon(a, b))
    Chain(
      Fx(parts.flatMap(_._1), parts.flatMap(_._2), parts.map(_._3), cands),
      initials,
      parts.map(_._5)
    )

  // ------------------------------------------------------------------ ER-1, same work (cat. 6, 9)
  /** Two different people with one common name on one paper (positions 0 and 1 of X), and a second
    * paper Y by one "Wei Zhang". Both X mentions are Phase 4 candidates of Y's; the two X mentions
    * are not paired with each other (the oversize-block case).
    */
  final case class Twins(fx: Fx, x0: String, x1: String, y0: String)

  def twins(tag: String): Twins =
    val x  = s"work:dblp:conf/p11b/${tag}X"
    val y  = s"work:dblp:conf/p11b/${tag}Y"
    val wx = work(x, "Graph Sketching At Scale", 2020, None)
    val wy = work(y, "Graph Sketching", 2020, None)
    val mx = List("Wei Zhang", "Wei Zhang", "Ann Lee", "Bo Chen", "Cy Dunn").zipWithIndex.map(
      (n, i) => mention(x, i, n)
    )
    val my           = ("Wei Zhang" :: Coauthors).zipWithIndex.map((n, i) => mention(y, i, n))
    val (x0, x1, y0) = (ref(x, 0), ref(x, 1), ref(y, 0))
    Twins(Fx(List(wx, wy), mx ++ my, Nil, List(canon(x0, y0), canon(x1, y0))), x0, x1, y0)

  // ------------------------------------------------------------------ ER-2 (category 6, 9)
  val OrcidX = "0000-0002-1825-0097" // valid checksums (core verifies them)
  val OrcidY = "0000-0001-5109-3700"

  /** Four "Jane Smith" mentions on four papers: m1 and m2 carry ORCID X (one Hadoop ORCID group),
    * m3 has no ORCID, m4 carries ORCID Y. Phase 4 candidates are m2-m3 and m3-m4 only, so the
    * accepted chain m1=m2-m3-m4 joins two ORCID iDs.
    */
  final case class OrcidChain(fx: Fx, m1: String, m2: String, m3: String, m4: String)

  def orcidChain(tag: String): OrcidChain =
    val specs = List(Some(OrcidX), Some(OrcidX), None, Some(OrcidY)).zipWithIndex.map { (o, i) =>
      val id = s"work:dblp:conf/p11b/${tag}O$i"
      paper(id, s"Sparse Graph Study ${Suffix(i)}".trim, "Jane Smith", None, SourceType.Dblp, o)
    }
    val refs             = specs.map(s => ref(s._1.workId.value, 0))
    val (m1, m2, m3, m4) = (refs(0), refs(1), refs(2), refs(3))
    OrcidChain(
      Fx(
        specs.map(_._1),
        specs.flatMap(_._2),
        List(group(IdScheme.Orcid, OrcidX, List(m1, m2))),
        List(canon(m2, m3), canon(m3, m4))
      ),
      m1,
      m2,
      m3,
      m4
    )

  // ------------------------------------------------------------------ SP-1 input (category 6)
  /** The reviewer's SP-1 work: dblp "Hans Müller", crossref "Hans Mueller", same DOI group. */
  final case class UmlautSlot(fx: Fx, dblp0: String, cr0: String, dblpW: String, crW: String)

  def umlautSlot(tag: String): UmlautSlot =
    val d                                             = s"10.77/${tag}mu"
    val dw                                            = s"work:dblp:conf/p11b/${tag}MU"
    val cw                                            = s"work:doi:$d"
    def ms(w: String, first: String, src: SourceType) =
      List(first, "Ann Lee", "Bo Chen").zipWithIndex.map((n, i) => mention(w, i, n, None, src))
    UmlautSlot(
      Fx(
        List(
          work(dw, "Robust Joins", 2020, Some(d)),
          work(cw, "Robust Joins", 2020, Some(d), SourceType.Crossref)
        ),
        ms(dw, "Hans Müller", SourceType.Dblp) ++ ms(cw, "Hans Mueller", SourceType.Crossref),
        List(group(IdScheme.Doi, d, List(dw, cw))),
        Nil
      ),
      ref(dw, 0),
      ref(cw, 0),
      dw,
      cw
    )

  // ------------------------------------------------------------------ large team (category 9)
  /** One paper of `n` authors in two sources (dblp and crossref, one DOI group). Positions `dupA`
    * and `dupB` both carry the common name "Wei Zhang" in both sources, and Hadoop emitted the
    * cross-position candidates between them.
    */
  final case class BigTeam(fx: Fx, dblpW: String, crW: String, n: Int)

  def bigTeam(tag: String, n: Int, dupA: Int, dupB: Int): BigTeam =
    val d            = s"10.77/${tag}big"
    val dw           = s"work:dblp:conf/p11b/${tag}BIG"
    val cw           = s"work:doi:$d"
    def name(i: Int) = if i == dupA || i == dupB then "Wei Zhang" else f"Gn$i%03d Sn$i%03d"
    def ms(w: String, src: SourceType) =
      (0 until n).toList.map(i => mention(w, i, name(i), None, src))
    BigTeam(
      Fx(
        List(
          work(dw, "A Very Large Collaboration", 2021, Some(d)),
          work(cw, "A Very Large Collaboration", 2021, Some(d), SourceType.Crossref)
        ),
        ms(dw, SourceType.Dblp) ++ ms(cw, SourceType.Crossref),
        List(group(IdScheme.Doi, d, List(dw, cw))),
        List(canon(ref(dw, dupA), ref(cw, dupB)), canon(ref(dw, dupB), ref(cw, dupA)))
      ),
      dw,
      cw,
      n
    )

  // ------------------------------------------------------------------ the Spark-facing contract
  def clusterOf(out: ErOutput, m: String): ClusterOut =
    out.mentionClusters
      .find(_.members.contains(m))
      .getOrElse(throw new NoSuchElementException(s"no cluster for $m"))

  def sameCluster(out: ErOutput, a: String, b: String): Boolean =
    clusterOf(out, a).resolvedId == clusterOf(out, b).resolvedId &&
      clusterOf(out, a).members.contains(b)

  /** What Spark (Canonical.scala) relies on when it turns ER output into researcher nodes, teams
    * and coauthor edges. Each entry is a violation text; empty means the contract holds.
    *   1. every mention is in exactly one cluster, and cluster IDs are unique;
    *   2. an ACCEPTED decision joins two mentions of ONE cluster (Spark reads only unresolved and
    *      conflict decisions as open, so an accepted-but-split pair is invisible to it);
    *   3. no cluster holds two mentions of one work (Spark would drop the self pair and count one
    *      team member for two author slots);
    *   4. every two members of a cluster have compatible names (Norm.nameCompatible);
    *   5. no rejected or conflict decision lies inside one cluster.
    */
  def contractViolations(fx: Fx, out: ErOutput): List[String] =
    val views    = fx.data.views
    val memberOf = out.mentionClusters.flatMap(c => c.members.map(_ -> c)).groupMap(_._1)(_._2)
    val one      = views.keys.toList.sorted(using IdOrder).flatMap { m =>
      memberOf.getOrElse(m, Nil).size match
        case 1 => Nil
        case k => List(s"1: $m is in $k clusters")
    }
    val ids = out.mentionClusters
      .groupBy(_.resolvedId)
      .collect { case (id, cs) if cs.size > 1 => s"1: cluster id $id used ${cs.size} times" }
      .toList
    def in1(a: String, b: String) =
      memberOf.get(a).exists(ca => memberOf.get(b).exists(cb => ca == cb && ca.size == 1))
    val split = out.mention.collect {
      case d if d.outcome == ResolutionOutcome.Accepted && !in1(d.left, d.right) =>
        s"2: accepted ${d.left} ~ ${d.right} (${d.reasons.mkString(",")}) is not inside one cluster"
    }
    val inside = out.mention.collect {
      case d
          if (d.outcome == ResolutionOutcome.Rejected || d.outcome == ResolutionOutcome.Conflict) &&
            in1(d.left, d.right) =>
        s"5: ${d.outcome.wire} ${d.left} ~ ${d.right} lies inside one cluster"
    }
    val perCluster = out.mentionClusters.flatMap { c =>
      val ms       = c.members.flatMap(views.get)
      val sameWork = ms
        .groupBy(_.workId)
        .collect {
          case (w, xs) if xs.size > 1 =>
            s"3: cluster ${c.resolvedId} holds ${xs.size} slots of $w: ${xs.map(_.ref).mkString(",")}"
        }
        .toList
      val names = for
        (a, i) <- ms.zipWithIndex
        b      <- ms.drop(i + 1)
        if !Norm.nameCompatible(a.name, b.name)
      yield s"4: cluster ${c.resolvedId} joins '${a.name.raw}' and '${b.name.raw}'"
      sameWork ++ names
    }
    one ++ ids ++ split ++ inside ++ perCluster

  def pretty(out: ErOutput): String =
    out.mentionClusters
      .filter(_.members.size > 1)
      .map(c => s"${c.resolvedId}: ${c.members.mkString(", ")}")
      .mkString("\n")
