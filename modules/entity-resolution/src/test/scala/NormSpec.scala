package scholarchain.er.norm

import java.util.Locale
import org.scalatest.funsuite.AnyFunSuite
import scala.util.Random
import scholarchain.er.ids.*

class NormSpec extends AnyFunSuite:

  test("fold removes diacritics, case, punctuation and extra whitespace") {
    assert(Norm.fold("  José  Álvarez-Núñez, Jr. ") == "jose alvarez nunez jr")
    assert(Norm.fold("O'Brien") == "o brien")
  }

  test("fold handles hostile Unicode: zero width, fullwidth, combining, compatibility forms") {
    assert(Norm.fold("Ra​mos") == "ramos")  // zero width space
    assert(Norm.fold("Ｄｅｅｐ") == "deep")     // fullwidth letters
    assert(Norm.fold("élève") == "eleve") // combining marks
    assert(Norm.fold("ﬁnd") == "find")      // ligature
    assert(Norm.fold("‮evil‬") == "evil")   // bidi override
    assert(Norm.fold(null) == "")
    assert(Norm.fold("\u0000\u0001") == "")
  }

  test("fold does not depend on the default locale (tr-TR)") {
    val saved = Locale.getDefault
    try
      Locale.setDefault(Locale.forLanguageTag("tr-TR"))
      assert(Norm.fold("TITLE ISTANBUL Iİ") == "title istanbul ii")
      assert(Norm.parseName("ISMAIL, ILKER").surname == "ismail")
    finally Locale.setDefault(saved)
  }

  test("parseName: Last, First and First Last agree") {
    val a = Norm.parseName("Smith, Jane")
    val b = Norm.parseName("Jane Smith")
    assert(a.surname == "smith" && a.givenNames == List("jane"))
    assert(a.surname == b.surname && a.givenNames == b.givenNames)
    assert(Norm.nameCompatible(a, b))
  }

  test("parseName: comma-less multi-part names and particles") {
    val a = Norm.parseName("Quoc Viet Hung Nguyen")
    assert(a.surname == "nguyen" && a.givenNames == List("quoc", "viet", "hung"))
    val b = Norm.parseName("van der Berg, Jan")
    assert(b.surname == "berg" && b.particles == List("van", "der") && b.givenNames == List("jan"))
    assert(Norm.parseName("").surname == "")
    assert(Norm.parseName("   ").sortedTokens.isEmpty)
  }

  test("name order variants are compatible through the token multiset") {
    val a = Norm.parseName("Quoc Viet Hung Nguyen")
    val b = Norm.parseName("Quoc Viet Nguyen Hung")
    assert(a.surname != b.surname)
    assert(Norm.nameCompatible(a, b))
    assert(Norm.nameCompatible(Norm.parseName("Wang Wei"), Norm.parseName("Wei Wang")))
  }

  test("dblp homonym suffix is parsed off and kept separately") {
    val a = Norm.parseName("Fan Zhang 0053")
    assert(a.homonym.contains("0053") && a.surname == "zhang" && a.givenNames == List("fan"))
    assert(Norm.parseName("Fan Zhang").homonym.isEmpty)
    assert(Norm.parseName("Zhang, Fan 0016").homonym.contains("0016"))
  }

  test("initials: compatible, incompatible, middle names, dots") {
    def c(x: String, y: String) = Norm.nameCompatible(Norm.parseName(x), Norm.parseName(y))
    assert(c("J. Smith", "Jane Smith"))
    assert(c("Amiya Kumar Maji", "Amiya K. Maji"))
    assert(c("Jerry Antony Ajay", "Jerry Ajay"))
    assert(c("Sanjay G. Rao", "Sanjay Rao"))
    assert(!c("Jane Smith", "John Smith"))
    assert(!c("A. Smith", "B. Smith"))
    assert(!c("Jane Smith", "Jane Smyth"))
    assert(!c("Smith", "Jane Smith")) // no given name on one side: not compatible
  }

  test("title markup is stripped") {
    assert(Norm.titleKey("The <i>Deep</i> &amp; Wide Graph") == "the deep wide graph")
    assert(Norm.titleKey("A \\textbf{Bold} {Claim}") == "a bold claim")
    assert(Norm.titleKey("Graphs$^2$: Theory.") == "graphs 2 theory")
    assert(Norm.titleTokens("The <i>Deep</i> Graph").contains("deep"))
    assert(!Norm.titleTokens("An of it").contains("of"))
  }

  test("Jaro-Winkler: range, identity, symmetry (property style, fixed seed)") {
    val rnd   = new Random(7)
    val chars = "abcdefghij klmnop"
    def rs()  = Seq.fill(rnd.nextInt(12))(chars(rnd.nextInt(chars.length))).mkString
    for _ <- 1 to 300 do
      val a = rs()
      val b = rs()
      val s = Norm.jaroWinkler(a, b)
      assert(s >= 0.0 && s <= 1.0)
      assert(math.abs(s - Norm.jaroWinkler(b, a)) < 1e-12)
      assert(Norm.jaroWinkler(a, a) == 1.0)
    assert(Norm.jaroWinkler("", "x") == 0.0)
    assert(Norm.jaroWinkler("martha", "marhta") > 0.95)
  }

  test("jaccard") {
    assert(Norm.jaccard(Set(1, 2), Set(2, 3)) == 1.0 / 3)
    assert(Norm.jaccard(Set.empty[Int], Set.empty[Int]) == 0.0)
  }

class ExactIdsSpec extends AnyFunSuite:
  test("DOI prefixes and case") {
    assert(ExactIds.doi("https://doi.org/10.1145/ABC.1") == Some("10.1145/abc.1"))
    assert(ExactIds.doi("doi:10.1/X") == Some("10.1/x"))
    assert(ExactIds.doi("http://dx.doi.org/10.1/x") == Some("10.1/x"))
    assert(ExactIds.doi("not a doi") == None)
    assert(ExactIds.doi(null) == None)
  }

  test("arXiv drops the version and accepts prefixes") {
    assert(ExactIds.arxiv("arXiv:2101.00001v3") == Some("2101.00001"))
    assert(ExactIds.arxiv("https://arxiv.org/abs/2101.00001") == Some("2101.00001"))
    assert(ExactIds.arxiv("2113.00001") == None)
  }

  test("ORCID checksum is verified") {
    assert(ExactIds.orcid("https://orcid.org/0000-0002-1825-0097") == Some("0000-0002-1825-0097"))
    assert(ExactIds.orcid("0000-0002-1825-0098") == None)
  }

  test("OpenAlex and Semantic Scholar") {
    assert(ExactIds.openAlexWork("https://openalex.org/w123") == Some("W123"))
    assert(ExactIds.openAlexAuthor("A5001") == Some("A5001"))
    assert(ExactIds.openAlexAuthor("W5001") == None)
    assert(ExactIds.semanticScholar("CorpusId:12345") == Some("12345"))
    assert(ExactIds.semanticScholar("x") == None)
  }

  test("repository URL normalizer (fixtures)") {
    val want = Some("github.com/owner/repo")
    assert(ExactIds.repositoryUrl("https://github.com/Owner/Repo") == want)
    assert(ExactIds.repositoryUrl("https://www.github.com/owner/repo.git") == want)
    assert(ExactIds.repositoryUrl("git@github.com:owner/repo.git") == want)
    assert(ExactIds.repositoryUrl("http://github.com/owner/repo/tree/main/src?x=1#top") == want)
    assert(ExactIds.repositoryUrl("git://github.com/owner/repo/") == want)
    assert(ExactIds.repositoryUrl("https://gitlab.com/g/p") == Some("gitlab.com/g/p"))
    assert(ExactIds.repositoryUrl("https://example.com/owner/repo") == None)
    assert(ExactIds.repositoryUrl("https://github.com/owner") == None)
    assert(ExactIds.repositoryUrl("") == None)
    assert(ExactIds.repositoryUrl(null) == None)
  }
