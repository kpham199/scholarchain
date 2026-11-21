package scholarchain.er.testkit

import java.nio.file.Paths
import scholarchain.core.*
import scholarchain.core.Ids.*
import scholarchain.er.policy.*
import scholarchain.er.run.LocalEr

/** Small hand-built records for the tests. All data here is made up. */
object TestKit:
  val prov: Provenance = Provenance("test-data", "v0", "abc1234", Map("k" -> "v"), "test://loc")

  lazy val settings: ErSettings =
    LocalEr.loadSettings(Paths.get("config/er-values.PROVISIONAL.json"))

  def wid(s: String): WorkId =
    WorkId.parse(s).fold(es => throw new IllegalArgumentException(es.toString), identity)

  def ref(w: String, p: Int): String = s"mref:$w#$p"

  def work(
      id: String,
      title: String,
      year: Int,
      doi: Option[String],
      src: SourceType = SourceType.Dblp,
      venue: Option[String] = None
  ): WorkRecord = WorkRecord(1, wid(id), src, id, title, year, doi, venue, prov)

  def mention(
      w: String,
      pos: Int,
      name: String,
      orcid: Option[String] = None,
      aff: Option[String] = None,
      src: SourceType = SourceType.Dblp
  ): AuthorMention = AuthorMention(1, wid(w), pos, src, name, orcid, aff, prov)

  def group(
      scheme: IdScheme,
      value: String,
      members: List[String],
      conflict: Boolean = false
  ): ExactIdGroup =
    ExactIdGroup(
      1,
      scheme,
      value,
      members.sorted(using IdOrder),
      List(SourceType.Dblp),
      conflict,
      prov
    )

  // valid ORCID iDs (checksum verified by core)
  val OrcidX = "0000-0002-1825-0097"
  val OrcidY = "0000-0001-5109-3700"

  val A = "work:dblp:conf/x/A20"
  val B = "work:doi:10.1/aaa"
  val C = "work:openalex:W1"
  val D = "work:dblp:conf/x/D20"
  val E = "work:dblp:conf/y/E21"

  def works: List[WorkRecord] = List(
    work(A, "Deep Graphs", 2020, Some("10.1/aaa")),
    work(B, "Deep Graphs", 2020, Some("10.1/aaa"), SourceType.Crossref),
    work(C, "Deep graphs.", 2020, Some("10.1/aaa"), SourceType.OpenAlex),
    work(D, "Other thing entirely", 2020, Some("10.1/ddd")),
    work(E, "Deep Graphs", 2020, Some("10.1/eee"))
  )

  def mentions(orcids: Map[(String, Int), String] = Map.empty): List[AuthorMention] =
    def src(w: String) =
      if w == B then SourceType.Crossref
      else if w == C then SourceType.OpenAlex
      else SourceType.Dblp
    def m(w: String, p: Int, n: String) = mention(w, p, n, orcids.get((w, p)), src = src(w))
    List(
      m(A, 0, "Jane Smith"),
      m(A, 1, "Bo Chen"),
      m(A, 2, "Li Wang"),
      m(B, 0, "Smith, Jane"),
      m(B, 1, "Chen, Bo"),
      m(B, 2, "Wang, Li"),
      m(C, 0, "J. Smith"),
      m(C, 1, "B. Chen"),
      m(C, 2, "L. Wang"),
      m(D, 0, "Jane Smith"),
      m(D, 1, "Zed Quux"),
      m(E, 0, "Jane Smith"),
      m(E, 1, "Bo Chen"),
      m(E, 2, "Li Wang")
    )

  def groups: List[ExactIdGroup] = List(group(IdScheme.Doi, "10.1/aaa", List(A, B, C)))

  def data(
      orcids: Map[(String, Int), String] = Map.empty,
      extraGroups: List[ExactIdGroup] = Nil,
      extraWorks: List[WorkRecord] = Nil,
      extraMentions: List[AuthorMention] = Nil
  ): ErData =
    ErData.build(works ++ extraWorks, mentions(orcids) ++ extraMentions, groups ++ extraGroups)

  def decide(d: ErData, a: String, b: String, s: ErSettings = settings): Draft =
    ResearcherPolicy.decide(d.views(a), d.views(b), d, s)
