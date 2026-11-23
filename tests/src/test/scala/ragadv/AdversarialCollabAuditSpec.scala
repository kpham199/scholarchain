package scholarchain.adversarial.ragadv

import org.scalatest.funsuite.AnyFunSuite
import scholarchain.rag.*
import scholarchain.storage.{ReadOnlyGraphReader, Retry, StoreFailure}
import scholarchain.adversarial.ragadv.CollabAdv.*

// Threat (unaudited release): the audit store fails while an answer is being finished: it returns
// a fatal or retryable failure, throws, or breaks its port contract by returning null. Contract
// (rag CollaborationRuntime.finish, RagAnswer.toCore): no unaudited answer is released. The answer
// is REFUSED with audit_failed, carries no claims and no bundle, shows no finding, and its core
// form (toCore) carries no claims either, whether the unaudited answer would have been answered
// with verified claims or abstained with refused claims.
//
// Every dependency is a CollabAdv FAKE (FAKE Neptune behind the real ReadOnlyGraphReader, FAKE
// directory, FAKE semantic store, ScriptedLlm) plus the FAKE audit sinks below. No AWS and no model
// is called.
class AdversarialCollabAuditSpec extends AnyFunSuite:

  /** FAKE audit sink that never stores anything; `mode` picks how it fails. */
  private final class BrokenAudit(mode: String) extends AuditSink:
    var attempts                                                 = 0
    def persist(record: AuditRecord): Either[StoreFailure, Unit] =
      attempts += 1
      mode match
        case "fatal"     => Left(StoreFailure.Fatal("FAKE audit store unavailable"))
        case "retryable" => Left(StoreFailure.Retryable("FAKE audit store throttled"))
        case "throws"    => throw new IllegalStateException("FAKE audit store threw")
        case "null"      => null
        case "left-null" => Left(null)
        case other       => sys.error(s"unknown mode $other")

  private val modes = List("fatal", "retryable", "throws", "null", "left-null")

  private def runtime(llm: ScriptedLlm, audit: AuditSink): CollaborationRuntime =
    val s = settings(50)
    CollaborationRuntime(
      RuntimeDeps(
        llm,
        ReadOnlyGraphReader(AdvNeptune(), s.neptune, Retry(s.retry, _ => (), () => 0.0)),
        AdvDirectory(),
        AdvSemantic(),
        audit,
        FakeClock()
      ),
      RuntimeConfig.fromSettings(models, RagLimits.default, graphRun, s.neptune, codeVersion)
    )

  private def assertRefused(a: RagAnswer, label: String): Unit =
    assert(a.status == AnswerStatus.Refused, label)
    assert(a.abstentions.map(_.code).lastOption.contains(AbstainCodes.AuditFailed), label)
    assert(a.claims.isEmpty && a.verified.isEmpty && a.bundle.isEmpty, label)
    assert(!a.text.contains("Verified findings") && !a.text.contains("Partially supported"), label)
    assert(a.text.contains("no unaudited answer is released"), label)
    assert(a.audit.status == AnswerStatus.Refused, label)
    val core = a.toCore(codeVersion, RagAdv.inputProvenance).fold(es => fail(es.toString), identity)
    assert(core.claims.isEmpty, label)
    assert(!core.answerText.contains("Verified findings"), label)

  private val bogus: ujson.Value => List[ujson.Obj] = _ =>
    List(
      claimObj(
        "bogus",
        "metric",
        "Alice Archer has 12 coauthors.",
        List(alice.rid),
        "distinct_coauthors",
        Some("12"),
        Some(W),
        List("G999")
      )
    )

  test("FAKES ONLY: baseline: with a working audit store the same questions carry claims") {
    val ok = runtime(ScriptedLlm(fixed(breadthPlan)), MemoryAudit()).answer(QBreadth, "req-a0")
    assert(ok.status == AnswerStatus.Answered && ok.verified.nonEmpty)
    assert(ok.toCore(codeVersion, RagAdv.inputProvenance).toOption.exists(_.claims.nonEmpty))
    val ab = runtime(
      ScriptedLlm(
        fixed(breadthPlan),
        r => Right(claimsJson(bogus(bundleOf(r))))
      ),
      MemoryAudit()
    ).answer(QBreadth, "req-a0b")
    assert(ab.status == AnswerStatus.Abstained && ab.claims.nonEmpty)
    assert(ab.toCore(codeVersion, RagAdv.inputProvenance).toOption.exists(_.claims.nonEmpty))
  }

  test(
    "FAKES ONLY: an answer with verified claims whose audit write fails is refused, with no claims in it or in toCore"
  ) {
    for m <- modes do
      val audit = BrokenAudit(m)
      val a     = runtime(ScriptedLlm(fixed(breadthPlan)), audit).answer(QBreadth, s"req-a-$m")
      assert(audit.attempts >= 1, m)
      assertRefused(a, m)
  }

  test(
    "FAKES ONLY: an abstention carrying refused claims whose audit write fails is refused, with no claims in toCore"
  ) {
    for m <- modes do
      val llm = ScriptedLlm(fixed(breadthPlan), r => Right(claimsJson(bogus(bundleOf(r)))))
      val a   = runtime(llm, BrokenAudit(m)).answer(QBreadth, s"req-b-$m")
      assertRefused(a, m)
      assert(!a.text.contains("12 coauthors"), m)
  }
