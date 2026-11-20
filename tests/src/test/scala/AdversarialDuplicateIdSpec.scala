package scholarchain.adversarial

import org.scalatest.funsuite.AnyFunSuite
import scholarchain.core.*
import scholarchain.hadoop.*

/** Threat: the same or conflicting identity arriving more than once. Identical copies must collapse
  * and be counted; conflicting copies must keep one winner (the smaller JSON) and write the loser
  * as a `duplicate_conflict` reject; identifier forms must group across sources; two works claiming
  * one DOI must be flagged and never silently merged.
  */
class AdversarialDuplicateIdSpec extends AnyFunSuite:
  import Adv.*

  private def inproc(key: String, title: String, authors: List[String]) =
    val au = authors.map(a => s"<author>$a</author>").mkString
    s"""<inproceedings key="$key" mdate="2020-01-01">$au<title>$title</title><year>2020</year></inproceedings>
       |""".stripMargin

  private val dupA  = inproc("d/DupA", "Dup", List("Carl Cc", "Dana Dd"))
  private val dupB  = inproc("d/DupB", "DupB", List("Carl Cc", "Dana Dd"))
  private val confB = inproc("d/Conf", "B-title", List("A One", "B Two"))
  private val confA = inproc("d/Conf", "A-title", List("A One", "C Three"))

  /** Emits per copy of a DBLP record, from the normalizer itself (the exact counter oracle). */
  private def emitsOf(xml: String): Int =
    DblpNormalizer
      .normalize(xml, NormCtx(params(), "dblp", "f"))
      .fold(r => throw new AssertionError(r.toString), _.emits.size)

  // z.xml is listed first but sorts after a.xml: the winner must not depend on input order.
  private lazy val ing: Ingested = ingest(
    "dups",
    Map(
      "dblp" -> List(
        In("z.xml", "<dblp>\n" + dupB + confB + "</dblp>\n"),
        In("a.xml", "<dblp>\n" + dupA + dupA + dupB + confA + "</dblp>\n")
      ),
      "openalex" -> List(
        In(
          "o.json",
          """{"results":[{"id":"https://openalex.org/W9","title":"t2","publication_year":2020},{"id":"https://openalex.org/W9","title":"t1","publication_year":2020}]}"""
        )
      ),
      "crossref" -> List(
        In(
          "c.jsonl",
          """{"DOI":"10.3000/Dup","title":["Dup"],"issued":{"date-parts":[[2019]]}}""" + "\n" +
            """{"DOI":"https://doi.org/10.3000/dup","title":["Dup"],"issued":{"date-parts":[[2019]]}}""" + "\n" +
            """{"DOI":"10.4000/x","title":["Two"],"issued":{"date-parts":[[2019]]}}""" + "\n" +
            """{"DOI":"10.4000/X","title":["One"],"issued":{"date-parts":[[2019]]}}""" + "\n"
        )
      )
    )
  )

  test("identical duplicates collapse to one record and are counted exactly") {
    val nA = emitsOf(dupA)
    val nB = emitsOf(dupB)
    assert(nA == nB && nA > 0)
    val byKey = ing.works.groupBy(_.sourceRecordId).view.mapValues(_.size).toMap
    assert(byKey("d/DupA") == 1 && byKey("d/DupB") == 1 && byKey("10.3000/dup") == 1)
    // duplicate copies: DupA second copy (nA) + DupB in a second file (nB)
    //   + Conf (detail, mention 0, dblp key: 3) + OpenAlex W9 (detail, key: 2)
    //   + Crossref 10.3000 forms (work, detail, key: 3) + Crossref 10.4000 (detail, key: 2)
    assert(ing.count("duplicate") == nA + nB + 3 + 2 + 3 + 2, ing.counters.toString)
    assert(ing.mentions.count(_.workId.value == "work:dblp:d/DupA") == 2, "mentions not doubled")
  }

  test("the same DOI in two forms inside Crossref is one work, never a conflict") {
    val ws = ing.works.filter(_.workId.value == "work:doi:10.3000/dup")
    assert(ws.size == 1 && ws.head.doi.contains("10.3000/dup"))
    assert(!ing.rejects.exists(_.rawExcerpt.contains("10.3000/dup")))
  }

  test(
    "conflicting duplicates: the smaller JSON wins whatever the input order, loser is rejected"
  ) {
    // conflicts: DBLP work and mention 1 of d/Conf, OpenAlex W9, Crossref 10.4000/x
    assert(ing.count("conflict") == 4)
    val conflicts = ing.rejects.filter(_.reason == RejectReason.DuplicateConflict)
    assert(conflicts.size == 4 && ing.rejects.size == 4)
    assert(ing.works.find(_.sourceRecordId == "d/Conf").map(_.title).contains("A-title"))
    assert(ing.works.find(_.sourceRecordId == "W9").map(_.title).contains("t1"))
    assert(ing.works.find(_.sourceRecordId == "10.4000/x").map(_.title).contains("One"))
    val losers = conflicts.map(r => r.rawExcerpt).mkString("\n")
    assert(losers.contains("\"title\":\"B-title\"") && losers.contains("\"title\":\"t2\""))
    assert(losers.contains("\"title\":\"Two\""))
    conflicts.foreach { r =>
      assert(r.jobName == "ingest-normalize" && r.sourceLocator.startsWith("reducer:"))
      assert(r.rawSha256.matches("[0-9a-f]{64}"))
      assert(r.provenance.codeVersion == CodeVersion)
    }
    // exactly one winner per id for every kind
    val refs = ing.mentions.map(m => (m.workId.value, m.position))
    assert(refs.distinct.size == refs.size)
  }

  test("identical copies from two files keep the smaller provenance (order independent)") {
    val w = ing.works.find(_.sourceRecordId == "d/DupB").get
    assert(w.provenance.parameters.values("inputFile") == "in-dblp-a.xml")
  }

  private def doiRec(title: String, authors: List[String], doi: String) =
    val au = authors.map(a => s"<author>$a</author>").mkString
    s"""<inproceedings key="d/Mix" mdate="2020-01-01">$au<title>$title</title><year>2020</year><ee>https://doi.org/$doi</ee></inproceedings>
       |""".stripMargin

  private def oaRec(title: String, topic: String) =
    s"""{"id":"https://openalex.org/W77","title":"$title","publication_year":2020,"authorships":[{"author":{"id":"https://openalex.org/A1","display_name":"Alice Aa"}}],"topics":[{"id":"https://openalex.org/$topic","display_name":"Topic $topic","score":0.5}]}"""

  test("a conflicting key survives as ONE source copy, in both input file orders") {
    val copyA = doiRec("A-title", List("A One", "C Three"), "10.5555/aaa")
    val copyB = doiRec("B-title", List("A One", "B Two"), "10.5555/bbb")
    val oaA   = oaRec("A-t", "T1")
    val oaB   = oaRec("B-t", "T2")
    List(("a", "z"), ("z", "a")).foreach { (nameOfA, nameOfB) =>
      val m = ingest(
        "mix",
        Map(
          "dblp" -> List(
            In(s"$nameOfA.xml", "<dblp>\n" + copyA + "</dblp>\n"),
            In(s"$nameOfB.xml", "<dblp>\n" + copyB + "</dblp>\n")
          ),
          "openalex" -> List(
            In(s"$nameOfA.json", s"""{"results":[$oaA]}"""),
            In(s"$nameOfB.json", s"""{"results":[$oaB]}""")
          )
        )
      )
      def file(p: Provenance) = p.parameters.values("inputFile")
      val tag                 = s"order $nameOfA/$nameOfB"
      // DBLP: copy A wins (smaller work JSON); every surviving record carries its provenance
      val dw = m.works.find(_.sourceRecordId == "d/Mix").get
      assert(dw.title == "A-title", tag)
      val dblpFile = s"in-dblp-$nameOfA.xml"
      assert(file(dw.provenance) == dblpFile, tag)
      val dm = m.mentions.filter(_.workId == dw.workId)
      assert(dm.map(_.rawName).sorted == List("A One", "C Three"), tag)
      val dd = m.recs[WorkDetail]("workDetail").filter(_.workId == dw.workId)
      val dk = m.recs[ExactIdKey]("exactIdKey").filter(_.entityRef == dw.workId.value)
      assert(dd.map(_.eeLinks) == List(List("https://doi.org/10.5555/aaa")), tag)
      assert(
        dk.map(k => (k.scheme, k.value)).toSet == Set(
          (IdScheme.DblpKey, "d/Mix"),
          (IdScheme.Doi, "10.5555/aaa")
        ),
        tag
      )
      assert(
        (dm.map(_.provenance) ++ dd.map(_.provenance) ++ dk.map(_.provenance)).forall(p =>
          file(p) == dblpFile
        ),
        tag
      )
      // OpenAlex: copy A wins; its link, mention and keys come from the same copy
      val ow = m.works.find(_.sourceRecordId == "W77").get
      assert(ow.title == "A-t", tag)
      val oaFile = s"in-openalex-$nameOfA.json"
      assert(file(ow.provenance) == oaFile, tag)
      val links = m.recs[EnrichmentLink]("link").filter(_.fromRef == ow.workId.value)
      assert(links.map(_.toRef) == List("topic:openalex:T1"), tag)
      val om = m.mentions.filter(_.workId == ow.workId)
      assert(om.map(_.rawName) == List("Alice Aa"), tag)
      val ok = m
        .recs[ExactIdKey]("exactIdKey")
        .filter(k =>
          k.entityRef == ow.workId.value || k.entityRef.startsWith(s"mref:${ow.workId.value}#")
        )
      assert(ok.map(_.scheme).toSet == Set(IdScheme.OpenAlexWork, IdScheme.OpenAlexAuthor), tag)
      assert(
        (links.map(_.provenance) ++ om.map(_.provenance) ++ ok.map(_.provenance)).forall(p =>
          file(p) == oaFile
        ),
        tag
      )
      // losers: B's differing records are duplicate_conflict rejects (excerpt holds their JSON)
      val rs = m.rejects
      assert(rs.forall(_.reason == RejectReason.DuplicateConflict), tag)
      // DBLP: work, workDetail, mention 1, doi key. OpenAlex: work, link T2.
      assert(rs.size == 6 && m.count("conflict") == 6, tag + " " + rs.map(_.detail))
      assert(
        rs.exists(_.rawExcerpt.contains("B-title")) && rs.exists(_.rawExcerpt.contains("B Two"))
      )
      assert(
        rs.exists(_.rawExcerpt.contains("10.5555/bbb")) && rs.exists(
          _.rawExcerpt.contains("topic:openalex:T2")
        )
      )
      // shared records: DBLP mention 0 and dblp key; OpenAlex detail, mention, 2 keys
      assert(m.count("duplicate") == 2 + 4, tag + " " + m.counters)
    }
  }

  // ------------------------------------------------------------------ identifier groups (corpus run)

  private def groups: List[ExactIdGroup] =
    Adv.recs[ExactIdGroup](Corpus.first.res.run("exact-identifiers"), "exactIdGroup")

  test(
    "the same DOI in URL, doi: and upper-case forms across DBLP, OpenAlex and Crossref is one group"
  ) {
    val g = groups.find(x => x.scheme == IdScheme.Doi && x.value == "10.1000/abc.def").get
    assert(
      g.members == List("work:dblp:conf/x/Forms", "work:doi:10.1000/abc.def", "work:openalex:W111")
    )
    assert(g.memberSources == List(SourceType.Crossref, SourceType.Dblp, SourceType.OpenAlex))
    assert(!g.conflict)
  }

  test(
    "a DBLP ee of every DOI URL form, including http://dx.doi.org/..., yields the DOI and its key"
  ) {
    def emits(ee: String) =
      val xml = inproc("d/Ee", "Ee", List("Ann Aa"))
        .replace("</inproceedings>", s"<ee>$ee</ee></inproceedings>")
      DblpNormalizer.normalize(xml, NormCtx(params(), "dblp", "f")).toOption.get.emits
    List(
      "https://doi.org/10.1000/X",
      "http://doi.org/10.1000/X",
      "https://dx.doi.org/10.1000/X",
      "http://dx.doi.org/10.1000/X",
      "HTTP://DX.DOI.ORG/10.1000/X",
      "doi:10.1000/X"
    ).foreach { ee =>
      val es = emits(ee)
      assert(
        es.filter(_.kind == "work").map(e => parse[WorkRecord](e.json).doi) == List(
          Some("10.1000/x")
        ),
        ee
      )
      val keys = es.filter(_.kind == "exactIdKey").map(e => parse[ExactIdKey](e.json))
      assert(
        keys.exists(k =>
          k.scheme == IdScheme.Doi && k.value == "10.1000/x" && k.entityRef == "work:dblp:d/Ee"
        ),
        ee
      )
    }
    assert(
      emits("https://example.org/10.1000/X")
        .filter(_.kind == "work")
        .map(e => parse[WorkRecord](e.json).doi) == List(None)
    )
  }

  test("two DBLP works claiming one DOI (dx.doi.org form and doi: form) are flagged, both kept") {
    val g = groups.find(x => x.scheme == IdScheme.Doi && x.value == "10.2000/claimed").get
    assert(g.members == List("work:dblp:conf/x/Claim1", "work:dblp:conf/x/Claim2"))
    assert(g.conflict)
    val works = Adv.recs[WorkRecord](Corpus.first.res.run("ingest-normalize"), "work")
    assert(works.count(w => w.doi.contains("10.2000/claimed")) == 2, "works are not merged")
  }

  test("one work claiming two arXiv ids is a conflict with a duplicate_conflict reject") {
    val run = Corpus.first.res.run("exact-identifiers")
    // two conflicts in the corpus: the DOI claim above and this arXiv case
    assert(Corpus.first.res.total("exact-identifiers", Counters.Conflict) == 2)
    val rs = Adv.recs[RejectRecord](run, "rejects")
    assert(rs.size == 1 && rs.head.reason == RejectReason.DuplicateConflict)
    assert(rs.head.detail.startsWith("work:dblp:conf/x/Arx has 2 values for arxiv: "))
    val arx = groups.filter(_.scheme == IdScheme.Arxiv).map(g => g.value -> g.members).toMap
    assert(arx("2001.00001") == List("work:dblp:conf/x/Arx"))
    assert(arx("2001.00002") == List("work:dblp:conf/x/Arx"), "the v2 suffix is stripped")
  }

  test("an author listed twice on one paper: two distinct people-ids, self pair skipped, counted") {
    val teams = Corpus.first.res.run("teams-and-pairs")
    val wid   = "work:dblp:conf/x/Twice"
    val team  = Adv.recs[PublicationTeam](teams, "team").find(_.workId.value == wid).get
    val eve   = Names4Tests.dblpRid("Eve Ee")
    val fay   = Names4Tests.dblpRid("Fay Ff")
    assert(team.researcherIds.map(_.value).toSet == Set(eve.value, fay.value))
    val aps = Adv.recs[AuthorPaperRecord](teams, "authorPaper").filter(_.workId.value == wid)
    assert(
      aps.map(a => (a.position, a.researcherId.value)).toSet == Set(
        (0, eve.value),
        (1, eve.value),
        (2, fay.value)
      )
    )
    val pairs = Adv.recs[CoauthorPairRecord](teams, "pair").filter(_.workId.value == wid)
    // observed: one pair record per position pair with distinct ids, so (Eve,Fay) appears twice
    assert(pairs.map(p => Set(p.a.value, p.b.value)).toSet == Set(Set(eve.value, fay.value)))
    assert(pairs.map(p => Set(p.positionA, p.positionB)).toSet == Set(Set(0, 2), Set(1, 2)))
    assert(pairs.forall(p => Ids.pairErrors("pair", p.a, p.b).isEmpty))
    assert(Corpus.first.res.total("teams-and-pairs", Counters.SelfPairSkipped) == 1)
  }
