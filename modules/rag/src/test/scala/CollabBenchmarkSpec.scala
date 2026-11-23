package scholarchain.rag

import org.scalatest.funsuite.AnyFunSuite
import scholarchain.core.IdOrder
import scholarchain.rag.CollabFixture.*

/** Benchmark collab-benchmark-v1 over the FIXTURE graph. FAKE-BACKED: the model is [[FakeLlm]]
  * (rule-based planner, evidence-copying synthesizer) and every store is a fake (see
  * [[CollabFixture]]). These results measure the runtime's plumbing, bounds, verification and
  * abstention on hand-checkable data; they say NOTHING about a real model or real AWS stores.
  *
  * For each question: the status must match; every expected fact must appear as a VERIFIED claim
  * (same subjects, attribute, window and value); a forbidden fact must not; an abstention must
  * carry the expected code and present no claim as fact.
  */
class CollabBenchmarkSpec extends AnyFunSuite:
  private val bench = ujson.read(
    scala.io.Source
      .fromResource("benchmark/collab-benchmark-v1.json", getClass.getClassLoader)
      .mkString
  )

  private def subject(k: String): String =
    if k.startsWith("@") then works.find(_.key == k.drop(1)).get.id else byKey(k).rid

  private def value(v: ujson.Value): Option[String] =
    if v.isNull then None
    else Some(people.foldLeft(v.str)((s, p) => s.replace(s"{${p.key}}", p.rid)))

  private def matches(e: ujson.Value, c: VerifiedClaim): Boolean =
    val subs = e("subjects").arr.map(x => subject(x.str)).toList.sorted(using IdOrder)
    c.claim.subjectIds.distinct.sorted(using IdOrder) == subs &&
    c.claim.attribute == e("attribute").str &&
    c.claim.window == (if e("window").isNull then None else Some(e("window").str)) &&
    ClaimVerifier.sameValue(c.claim.value, value(e("value"))) &&
    e.obj.get("type").forall(t => c.claim.tpe.wire == t.str)

  test("benchmark file is versioned and labelled as fixture data with fake dependencies") {
    assert(bench("benchmarkVersion").str == "collab-benchmark-v1")
    assert(bench("fixture").str.contains("FIXTURE DATA ONLY"))
    assert(bench("dependencies").str.contains("FAKE model"))
    assert(bench("questions").arr.size >= 15)
  }

  for q <- bench("questions").arr do
    val id = q("id").str
    test(s"benchmark $id ${q("category").str} [FAKE model, FAKE stores, FIXTURE data]") {
      val e   = env()
      val ans = e.runtime.answer(q("question").str, s"bench-$id")
      val exp = q.obj.get("expectFacts").toList.flatMap(_.arr)
      val hit = exp.count(x => ans.verified.exists(matches(x, _)))
      val by  = Verdict.values.map(v => v.wire -> ans.claims.count(_.verdict == v)).mkString(" ")
      println(
        s"BENCHMARK collab-benchmark-v1 [FAKE model, FAKE stores, FIXTURE data] $id ${q("category").str}: " +
          s"status=${ans.status.wire} expectedFactsVerified=$hit/${exp.size} claims{$by} " +
          s"abstain=${ans.abstentions.map(_.code).mkString(",")} graphReads=${ans.graphReads.size} " +
          s"evidence=${ans.bundle.fold(0)(_.evidenceIds.size)}"
      )
      assert(ans.status.wire == q("expectStatus").str, ans.text)
      exp.foreach(x =>
        assert(ans.verified.exists(matches(x, _)), s"expected verified fact $x\n${ans.text}")
      )
      q.obj
        .get("forbidFacts")
        .toList
        .flatMap(_.arr)
        .foreach(x => assert(!ans.claims.exists(matches(x, _)), s"forbidden fact $x"))
      q.obj.get("expectAbstain").filterNot(_.isNull).foreach { code =>
        assert(ans.abstentions.map(_.code).contains(code.str), ans.text)
        assert(ans.verified.isEmpty)
        assert(ans.text.contains("No claim is presented as fact."))
      }
      q.obj
        .get("expectCandidates")
        .foreach(n => assert(ans.ambiguous.flatMap(_.candidates).size == n.num.toInt))
      assert(e.audit.records.size == 1)
    }
