package scholarchain.rag

import scala.collection.mutable
import org.scalatest.funsuite.AnyFunSuite
import scholarchain.core.*
import scholarchain.rag.CollabFixture.*
import scholarchain.storage.*

/** Feature tests of the production bridges [[DynamoAuditSink]] (rag AuditSink to the storage
  * `DynamoAuditStore`) and [[GraphResearcherDirectory]] (rag ResearcherDirectory to the storage
  * `ResearcherNames.lookup`). The storage adapters are REAL; only their lowest ports are FAKES:
  * [[StorageBridgesSpec.MemKv]] (an in-memory KeyValueStore evaluating `Condition.holds`, the
  * reference semantics) and [[StorageBridgesSpec.NamePort]] (a GraphQueryPort with canned rows).
  * Runtime tests also use [[FakeLlm]] and the [[CollabFixture]] graph. Nothing calls AWS or a
  * model.
  */
class StorageBridgesSpec extends AnyFunSuite:
  import StorageBridgesSpec.*

  private val Now    = 1700000000123L
  private val clock  = new Clock { def nowMillis(): Long = Now }
  private val sleeps = mutable.ListBuffer.empty[Long]
  private def retry  = Retry(RetrySettings(3, 100), ms => sleeps += ms, () => 0.0)
  private val audit  = AuditTableSettings("example-audit", 600)

  private def record(id: String, extra: (String, ujson.Value)*): AuditRecord =
    val sha = "a" * 64
    AuditRecord(
      id,
      sha,
      AnswerStatus.Answered,
      ujson.Obj.from(
        Seq[(String, ujson.Value)](
          "format"       -> "rag-audit-v1",
          "requestId"    -> id,
          "status"       -> "answered",
          "evidenceIds"  -> ujson.Arr("node:rid:x"),
          "answerSha256" -> sha
        ) ++ extra
      )
    )

  private def sink(kv: MemKv): DynamoAuditSink =
    DynamoAuditSink.fromSettings(kv, audit, retry, clock)

  // ------------------------------------------------------------------ audit sink
  test("audit: one entry in the configured table, keyed rag:<requestId>, with payload and TTL") {
    val kv  = MemKv()
    val rec = record("req-1")
    assert(sink(kv).persist(rec) == Right(()))
    val item = kv.only("example-audit")
    assert(item("auditId") == Attr.S("rag:req-1"))
    assert(item("payload") == Attr.S(rec.json))
    assert(item("payloadSha256") == Attr.S(Hashing.sha256Hex(rec.json)))
    assert(ItemReader.n(item, "createdAtMs") == Right(Now))
    assert(ItemReader.n(item, "expiresAt") == Right(Now / 1000 + 600))
    assert(DynamoSchemas.Audit.ttlAttribute.contains("expiresAt"))
    assert(kv.conditions == List("example-audit" -> Condition.NotExists("auditId")))
  }

  test("audit: fromConfig takes the table and TTL from storage.table.audit / ttl.auditSeconds") {
    val kv = MemKv()
    val s  = DynamoAuditSink
      .fromConfig(
        resolved(
          Map("storage.table.audit" -> "example-audit-log", "storage.ttl.auditSeconds" -> "120")
        ),
        kv,
        retry,
        clock
      )
      .fold(es => fail(es.toString), identity)
    assert(s.persist(record("req-2")).isRight)
    assert(ItemReader.n(kv.only("example-audit-log"), "expiresAt") == Right(Now / 1000 + 120))
    // no table configured: validation errors and no sink
    assert(
      DynamoAuditSink
        .fromConfig(resolved(Map("storage.ttl.auditSeconds" -> "120")), kv, retry, clock)
        .isLeft
    )
  }

  test("audit: re-persisting the identical record is idempotent and never overwrites") {
    val kv  = MemKv()
    val rec = record("req-3")
    assert(sink(kv).persist(rec) == Right(()))
    assert(sink(kv).persist(rec) == Right(()))
    assert(kv.puts == 2 && kv.items("example-audit").size == 1)
    assert(kv.only("example-audit")("payload") == Attr.S(rec.json))
  }

  test("audit: a conflicting re-append under the same request ID fails closed") {
    val kv     = MemKv()
    val first  = record("req-4")
    val second = record("req-4", "latencyMs" -> 99)
    assert(sink(kv).persist(first) == Right(()))
    val out = sink(kv).persist(second)
    assert(out.left.exists(_.isInstanceOf[StoreFailure.ConditionFailed]), out)
    assert(out.left.exists(_.message.contains("not overwritten")))
    assert(kv.only("example-audit")("payload") == Attr.S(first.json), "first entry kept")
  }

  test("audit: a store failure propagates (fatal at once, retryable after bounded retries)") {
    val fatal = MemKv(failWith = Some(StoreFailure.Fatal("FAKE dynamo access denied")))
    assert(
      sink(fatal).persist(record("req-5")) == Left(StoreFailure.Fatal("FAKE dynamo access denied"))
    )
    assert(fatal.puts == 1 && fatal.data.isEmpty)
    val busy = MemKv(failWith = Some(StoreFailure.Retryable("FAKE throttled")))
    sleeps.clear()
    assert(sink(busy).persist(record("req-6")) == Left(StoreFailure.Retryable("FAKE throttled")))
    assert(busy.puts == 3 && sleeps.size == 2 && busy.data.isEmpty)
  }

  test("audit: a record whose body disagrees with its own fields is refused before any write") {
    val kv  = MemKv()
    val rec = record("req-7")
    for bad <- List(
        rec.copy(requestId = "req-other"),
        rec.copy(answerSha256 = "b" * 64),
        rec.copy(status = AnswerStatus.Refused),
        rec.copy(requestId = " ")
      )
    do assert(sink(kv).persist(bad).left.exists(_.isInstanceOf[StoreFailure.Fatal]), bad)
    assert(kv.puts == 0)
  }

  // ------------------------------------------------------------------ audit sink in the runtime
  private val Breadth = "How many distinct coauthors did Alice Archer have in 2020-2021?"

  private def runtime(
      audit: AuditSink = DynamoAuditSink.fromSettings(MemKv(), this.audit, retry, clock),
      directory: Option[GraphResearcherDirectory] = None,
      port: GraphQueryPort => GraphQueryPort = identity,
      rowLimit: Int = 50,
      counts: Map[(String, String), ujson.Value] = counted(0, 0)
  ): CollaborationRuntime =
    val settings =
      RagFixtures.settingsWith(Map("storage.neptuneResultRowLimit" -> rowLimit.toString))
    val graph  = port(FixtureNeptune(propValues = counts))
    val reader =
      ReadOnlyGraphReader(graph, settings.neptune, Retry(settings.retry, _ => (), () => 0.0))
    val deps = RuntimeDeps(
      FakeLlm(),
      reader,
      directory.getOrElse(
        GraphResearcherDirectory(
          graph,
          settings.neptune,
          Retry(settings.retry, _ => (), () => 0.0),
          CollabFixture.run.runId
        )
      ),
      FixtureSemantic(),
      audit,
      FakeClock()
    )
    CollaborationRuntime(
      deps,
      RuntimeConfig.fromSettings(
        models,
        RagLimits.default,
        CollabFixture.run,
        settings.neptune,
        codeVersion
      )
    )

  test("runtime: the released answer's audit record is the stored payload") {
    val kv = MemKv()
    val a  = runtime(audit = sink(kv), port = NamePort.over(_)).answer(Breadth, "req-rt-1")
    assert(a.status == AnswerStatus.Answered, a.abstentions)
    val item = kv.only("example-audit")
    assert(item("auditId") == Attr.S("rag:req-rt-1"))
    assert(item("payload") == Attr.S(a.audit.json))
    assert(ujson.read(a.audit.json)("answerSha256").str == a.answerSha256)
  }

  test("runtime: an audit conflict or store failure refuses the answer; nothing is overwritten") {
    val kv = MemKv()
    assert(sink(kv).persist(record("req-rt-2")).isRight)
    val before = kv.only("example-audit")
    val a      = runtime(audit = sink(kv), port = NamePort.over(_)).answer(Breadth, "req-rt-2")
    assert(a.status == AnswerStatus.Refused)
    assert(a.abstentions.last.code == AbstainCodes.AuditFailed)
    assert(a.claims.isEmpty && a.bundle.isEmpty)
    assert(kv.only("example-audit") == before)
    val down = MemKv(failWith = Some(StoreFailure.Fatal("FAKE dynamo down")))
    val b    = runtime(audit = sink(down), port = NamePort.over(_)).answer(Breadth, "req-rt-3")
    assert(b.status == AnswerStatus.Refused && b.abstentions.last.code == AbstainCodes.AuditFailed)
    assert(b.claims.isEmpty)
  }

  // ------------------------------------------------------------------ researcher directory
  private def directory(port: GraphQueryPort, rowLimit: Int = 50): GraphResearcherDirectory =
    val settings =
      RagFixtures.settingsWith(Map("storage.neptuneResultRowLimit" -> rowLimit.toString))
    GraphResearcherDirectory(
      port,
      settings.neptune,
      Retry(RetrySettings(3, 100), _ => (), () => 0.0),
      CollabFixture.run.runId
    )

  test("directory: a found name maps to directory entries through the closed name template") {
    val port = NamePort(Right(ujson.Arr(NamePort.row(alice))))
    val out  = directory(port).byName("alice archer", 4)
    assert(
      out == Right(
        List(DirectoryEntry(alice.rid, alice.name, List(alice.name), Nil, None, None, None))
      )
    )
    val (q, p) = port.calls.head
    assert(q == QueryTemplate.ResearcherByNormalizedName.text)
    assert(p("normalizedName").str == "alice archer" && p("limit").num == 50)
  }

  test("directory: an unknown name is an empty list, not a failure") {
    val port = NamePort(Right(ujson.Arr()))
    assert(directory(port).byName("nobody here", 4) == Right(Nil))
    assert(port.calls.size == 1)
  }

  test("directory: a store error propagates unchanged (fatal at once, retryable after retries)") {
    val fatal = NamePort(Left(StoreFailure.Fatal("FAKE neptune unreachable")))
    assert(
      directory(fatal).byName("alice archer", 4) == Left(
        StoreFailure.Fatal("FAKE neptune unreachable")
      )
    )
    assert(fatal.calls.size == 1)
    val busy = NamePort(Left(StoreFailure.Retryable("FAKE neptune throttled")))
    assert(
      directory(busy).byName("alice archer", 4) == Left(
        StoreFailure.Retryable("FAKE neptune throttled")
      )
    )
    assert(busy.calls.size == 3)
  }

  test("directory: a stale or invalid row fails the lookup closed, never a partial list") {
    val stale = NamePort(
      Right(ujson.Arr(NamePort.row(alice), NamePort.row(alice, nameStamp = foreignRunId)))
    )
    val s = directory(stale).byName("alice archer", 4)
    assert(
      s.left.exists(f => f.isInstanceOf[StoreFailure.Fatal] && f.message.contains("1 stale")),
      s
    )
    val broken = NamePort.row(alice)
    broken("nameVariants") = "{"
    val i =
      directory(NamePort(Right(ujson.Arr(NamePort.row(alice), broken)))).byName("alice archer", 4)
    assert(i.left.exists(_.message.contains("1 invalid")), i)
  }

  test("directory: a list cut by a graph row limit below the requested bound fails closed") {
    val two = NamePort(Right(ujson.Arr(NamePort.row(weiW), NamePort.row(weiH))))
    val cut = directory(two, rowLimit = 2).byName(Names.normalize(weiW.name), 4)
    assert(cut.left.exists(_.message.contains("may be truncated")), cut)
    // the reader's limit above the bound: the list is cut to the bound, so the resolver sees it
    val many = directory(two, rowLimit = 50).byName(Names.normalize(weiW.name), 1)
    assert(many.map(_.map(_.researcherId)) == Right(List(weiW.rid)))
  }

  test(
    "directory: a key that is not a normalized name, or a bad limit, is refused without a read"
  ) {
    val port = NamePort(Right(ujson.Arr(NamePort.row(alice))))
    assert(directory(port).byName("  Alice Archer ", 4).isLeft)
    assert(directory(port).byName("alice archer", 0).isLeft)
    assert(port.calls.isEmpty)
  }

  test("runtime: names resolve through the graph directory; a directory error is NotFound") {
    val a = runtime(port = NamePort.over(_)).answer(Breadth, "req-rt-4")
    assert(a.status == AnswerStatus.Answered, a.abstentions)
    assert(a.identities.map(_.researcherId) == List(alice.rid))
    val down =
      runtime(port = p => NamePort.over(p, Left(StoreFailure.Fatal("FAKE name index down"))))
        .answer(Breadth, "req-rt-5")
    assert(down.status != AnswerStatus.Answered)
    assert(down.identities.isEmpty && down.claims.isEmpty)
  }

  test("directory: a row limit below the requested bound that was NOT reached returns the list") {
    val two = NamePort(Right(ujson.Arr(NamePort.row(weiW), NamePort.row(weiH))))
    val out = directory(two, rowLimit = 3).byName(Names.normalize(weiW.name), 4)
    assert(out.map(_.map(_.researcherId)) == Right(List(weiW.rid, weiH.rid)))
  }

  // ------------------------------------------------------------------ F1: pair counts, never 0
  private def ambiguity(a: RagAnswer): Resolution.Ambiguous =
    assert(a.status == AnswerStatus.Abstained, a.text)
    assert(a.abstentions.map(_.code) == List(AbstainCodes.IdentityAmbiguous), a.abstentions)
    assert(a.identities.isEmpty && a.claims.isEmpty)
    a.ambiguous.head

  test("resolver: a single match whose vertex records conflict pairs is Ambiguous") {
    val a   = runtime(port = NamePort.over(_), counts = counted(0, 2)).answer(Breadth, "req-f1-1")
    val amb = ambiguity(a)
    assert(
      amb.candidates.map(c => c.researcherId -> c.conflictPairCount) == List(alice.rid -> Some(2L))
    )
    assert(amb.reason.contains("2 conflicting mention pairs"), amb.reason)
  }

  test("resolver: a vertex without the conflict count is Ambiguous and never shown as 0") {
    for counts <- List(
        Map.empty[(String, String), ujson.Value],
        counted(0, 0).updated((alice.rid, "conflictPairCount"), ujson.Null),
        counted(0, 0).updated((alice.rid, "conflictPairCount"), ujson.Str("zero")),
        counted(0, 0).updated((alice.rid, "conflictPairCount"), ujson.Num(-1))
      )
    do
      val a   = runtime(port = NamePort.over(_), counts = counts).answer(Breadth, "req-f1-2")
      val amb = ambiguity(a)
      val c   = amb.candidates.head
      assert(c.researcherId == alice.rid && c.conflictPairCount.isEmpty, counts)
      assert(c.toJson("conflictPairCount") == ujson.Null)
      assert(amb.reason.contains("not recorded"), amb.reason)
  }

  test("runtime: an unknown unresolved count is 'not recorded' with an identity_uncertain gap") {
    val counts = counted(0, 0).updated((alice.rid, "unresolvedPairCount"), ujson.Null)
    val a      = runtime(port = NamePort.over(_), counts = counts).answer(Breadth, "req-f1-3")
    assert(a.status == AnswerStatus.Answered, a.abstentions)
    assert(
      a.identities.map(i => i.researcherId -> i.unresolvedPairCount) == List(alice.rid -> None)
    )
    assert(a.text.contains("unresolved mention pairs not recorded"), a.text)
    assert(!a.text.contains("unresolved mention pairs 0"), a.text)
    val gaps = a.bundle.toList.flatMap(_.gaps).filter(_.code == "identity_uncertain")
    assert(
      gaps.map(_.detail) == List(
        s"${alice.rid}: unresolved mention pairs are not recorded in entity resolution"
      )
    )
  }

  test("runtime: the vertex's recorded counts are used and rendered as measured") {
    val a = runtime(port = NamePort.over(_), counts = counted(3, 0)).answer(Breadth, "req-f1-4")
    assert(a.status == AnswerStatus.Answered, a.abstentions)
    assert(a.identities.map(_.unresolvedPairCount) == List(Some(3L)))
    assert(a.text.contains("unresolved mention pairs 3"), a.text)
    assert(
      a.bundle.toList
        .flatMap(_.gaps)
        .map(g => g.code -> g.detail)
        .contains(
          "identity_uncertain" -> s"${alice.rid}: 3 unresolved mention pairs in entity resolution"
        )
    )
    val clean = runtime(port = NamePort.over(_)).answer(Breadth, "req-f1-5")
    assert(clean.text.contains("unresolved mention pairs 0"))
    assert(!clean.bundle.toList.flatMap(_.gaps).exists(_.code == "identity_uncertain"))
  }

object StorageBridgesSpec:
  /** Vertex pair counts for every fixture person, as the Spark `nodes_researcher` export writes
    * them (loaded as Researcher vertex properties by the Neptune planner).
    */
  def counted(unresolved: Long, conflict: Long): Map[(String, String), ujson.Value] =
    people.flatMap { p =>
      List(
        (p.rid, "unresolvedPairCount") -> ujson.Num(unresolved.toDouble),
        (p.rid, "conflictPairCount")   -> ujson.Num(conflict.toDouble)
      )
    }.toMap

  private val defaults =
    """{"configVersion":1,"values":{"graph.policyVersion":"v1","match.policyVersion":"v1","bridge.policyVersion":"v1","hadoop.policyVersion":"v1"}}"""

  def resolved(extra: Map[String, String]): ResolvedConfig =
    ConfigLoader
      .resolve(defaults, None, Map.empty, RagFixtures.configValues ++ extra)
      .fold(es => sys.error(es.toString), identity)

  /** FAKE KeyValueStore keyed by `auditId`; `failWith` makes every put fail with that failure. */
  final class MemKv(failWith: Option[StoreFailure] = None) extends KeyValueStore:
    val data       = mutable.LinkedHashMap.empty[(String, Attr), Item]
    var conditions = List.empty[(String, Condition)]
    var puts       = 0

    def put(table: String, item: Item, condition: Condition): Either[StoreFailure, Unit] =
      puts += 1
      conditions :+= (table -> condition)
      failWith match
        case Some(f) => Left(f)
        case None    =>
          val k = (table, item("auditId"))
          if condition.holds(data.get(k)) then
            data(k) = item
            Right(())
          else Left(StoreFailure.ConditionFailed(s"FAKE condition failed: $condition"))

    def get(table: String, key: Item): Either[StoreFailure, Option[Item]] =
      Right(data.get((table, key("auditId"))))

    def items(table: String): List[Item] = data.collect {
      case ((t, _), i) if t == table => i
    }.toList
    def only(table: String): Item =
      val is = items(table)
      assert(is.size == 1, is)
      is.head

  /** FAKE GraphQueryPort answering the name template with `result`; records every call. */
  final class NamePort(result: Either[StoreFailure, ujson.Value]) extends GraphQueryPort:
    val calls = mutable.ListBuffer.empty[(String, ujson.Value)]
    def execute(query: String, parametersJson: String): Either[StoreFailure, ujson.Value] =
      calls += ((query, ujson.read(parametersJson)))
      if query == QueryTemplate.ResearcherByNormalizedName.text then result
      else Left(StoreFailure.Fatal("FAKE: not the name template"))

  object NamePort:
    /** A name-template row for `p`, stamped with the fixture graph run unless told otherwise. */
    def row(p: Person, nameStamp: String = graphRunId.value): ujson.Obj = ujson.Obj(
      "researcherId"            -> p.rid,
      "displayName"             -> p.name,
      "normalizedName"          -> Names.normalize(p.name),
      "nameVariants"            -> ujson.write(ujson.Arr(p.name)),
      "researcherLoadRunId"     -> graphRunId.value,
      "normalizedNameLoadRunId" -> nameStamp
    )

    /** The fixture graph, extended with the name template over the fixture people. */
    def over(
        inner: GraphQueryPort,
        failure: Either[StoreFailure, Unit] = Right(())
    ): GraphQueryPort = new GraphQueryPort:
      def execute(query: String, parametersJson: String): Either[StoreFailure, ujson.Value] =
        if query != QueryTemplate.ResearcherByNormalizedName.text then
          inner.execute(query, parametersJson)
        else
          failure.map { _ =>
            val asked = ujson.read(parametersJson)("normalizedName").str
            ujson.Arr.from(people.filter(p => Names.normalize(p.name) == asked).map(row(_)))
          }
