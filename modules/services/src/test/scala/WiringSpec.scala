package scholarchain.services

import java.nio.charset.StandardCharsets.UTF_8
import org.scalatest.funsuite.AnyFunSuite
import scholarchain.core.*
import scholarchain.core.Ids.RunId
import scholarchain.rag.*
import scholarchain.storage.*

/** Phase 13b: production wiring of `query-api` ([[ServiceWiring]], [[ServiceMain.application]])
  * with every external port replaced by a FAKE: [[FakeProvider]] on 127.0.0.1 for the model
  * providers, [[MemKv]] / [[MemObjects]] / [[NoVectors]] for DynamoDB, S3 and S3 Vectors, and
  * [[FakeGraph]] (plus a name-lookup row) for Neptune. No AWS, no real provider, no real key.
  */
class WiringSpec extends AnyFunSuite:
  import Harness.{Auth, Token}

  private val runSetting = Fx.runId.value

  /** FakeGraph plus the Neptune name template for Alice, stamped with the fixture run. */
  private final class NamedGraph(inner: GraphReader) extends GraphReader:
    def read(t: QueryTemplate, p: Map[String, ParamValue]): Either[StoreFailure, List[ujson.Obj]] =
      if t == QueryTemplate.ResearcherByNormalizedName then
        val n = p.collect { case (_, ParamValue.Text(v)) => v }.headOption.getOrElse("")
        Right(
          if n != Names.normalize("Alice Archer") then Nil
          else
            List(
              ujson.Obj(
                "researcherId"            -> Fx.alice,
                "displayName"             -> "Alice Archer",
                "normalizedName"          -> n,
                "nameVariants"            -> "[]",
                "researcherLoadRunId"     -> Fx.runId.value,
                "normalizedNameLoadRunId" -> Fx.runId.value
              )
            )
        )
      else
        // entity-resolution pair counts on the vertex (0: no conflicting mention pairs)
        // (copied, never mutated: the fixture objects are shared)
        inner
          .read(t, p)
          .map(_.map { row =>
            row.value.get("researcher") match
              case Some(v: ujson.Obj) =>
                val props = v.value.get("~properties") match
                  case Some(o: ujson.Obj) => o.value.toList
                  case _                  => Nil
                val pairs = List[(String, ujson.Value)](
                  "conflictPairCount"   -> 0,
                  "unresolvedPairCount" -> 0
                )
                val vertex = ujson.Obj.from(
                  v.value.toList.filterNot(_._1 == "~properties") :+
                    ("~properties" -> ujson.Obj.from(props ++ pairs))
                )
                ujson.Obj.from(
                  row.value.toList.filterNot(_._1 == "researcher") :+ ("researcher" -> vertex)
                )
              case _ => row
          })

  private final class World(
      p: FakeProvider,
      cfgExtra: Map[String, String] = Map.empty,
      env: Map[String, String] = Map(
        "EXAMPLE_GEN_KEY"           -> P13b.DummyGenKey,
        "EXAMPLE_EMBED_KEY"         -> P13b.DummyEmbedKey,
        "SCHOLARCHAIN_CODE_VERSION" -> "0123abc4567def"
      ),
      run: Option[String] = Some(runSetting),
      manifest: Option[LoadManifest] = Some(P13b.manifest()),
      kv: MemKv = MemKv.of()
  ):
    val objects = MemObjects()
    manifest.foreach { m =>
      objects.objects(
        (
          "example-data-bucket",
          S3Keys(
            ConfigLoader
              .storage(P13b.config(p.endpoint).toOption.get)
              .toOption
              .get
              .s3
          ).graphLoadManifest(m.runId, LoadTarget.Neptune)
        )
      ) = LoadManifest.write(m).getBytes(UTF_8)
    }
    val graph    = Fx.graph()
    val settings = Harness.settings.copy(graphRunId = run)
    val kvStore  = kv
    val ports: StorageSettings => Either[String, ServicePorts] = _ =>
      Right(ServicePorts(objects, kvStore, NoVectors, _ => Right(NamedGraph(graph))))

    def app(): (Application, Wired) =
      ServiceMain.application(
        settings,
        P13b.config(p.endpoint, cfgExtra),
        env.get,
        ports,
        Authenticator(settings.auth, () => Some(Token)),
        sleeper = _ => (),
        jitter = () => 0.0
      )

    def run[A](f: (Harness, Wired) => A): A =
      val (a, w) = app()
      a.start()
      try f(Harness(a), w)
      finally a.stop(0)

  test("fully configured: real runtime, /readyz ready, no problems") {
    FakeProvider.using { p =>
      World(p).run { (h, w) =>
        assert(w.problems.isEmpty, w.problems)
        assert(w.engine.isInstanceOf[RuntimeEngine])
        assert(w.graph.exists(_.runId == Fx.runId.value))
        val r = h.get("/readyz")
        assert(r.status == 200, r.body)
        assert(p.seen.isEmpty) // readiness never calls a provider
      }
    }
  }

  test("an answer runs end to end over the loopback provider and its bundle is persisted") {
    val fallback = FakeProvider.scripted(FakeModel())
    val p        = FakeProvider(fallback)
    try
      val world = World(p)
      world.run { (h, _) =>
        val r = h.ask(Fx.Breadth)
        assert(r.status == 200, r.body)
        assert(p.messages.nonEmpty)
        assert(p.messages.forall(_.headers("x-api-key") == List(P13b.DummyGenKey)))
        val audits = world.kvStore.items("example-audit")
        assert(audits.size == 1)
        val bundles = world.kvStore.items("example-evidence-bundle")
        val audit   = ujson.read(audits.head("payload") match
          case Attr.S(s) => s
          case other     => fail(s"payload $other"))
        val bundleId = audit.obj.get("bundleId").collect { case ujson.Str(s) => s }
        assert(r.json("status").str == "answered", r.body)
        assert(audit("status").str == "answered")
        assert(bundleId.nonEmpty, audit)
        assert(bundles.size == 1)
        val stored = EvidenceBundles(
          world.kvStore,
          "example-evidence-bundle",
          Retry(RetrySettings(1, 1), _ => (), () => 0.0),
          Clock.system
        ).get(bundleId.get)
        val (b, _) = stored.toOption.flatten.getOrElse(fail("bundle not readable"))
        // the audit entry's bundle ID resolves to the stored bundle, whose items name graph IDs
        assert(b.bundleId == bundleId.get)
        assert(b.items.nonEmpty && b.items.forall(i => i.refId.nonEmpty))
        assert(b.items.exists(_.refId == Fx.alice), b)
        assert(b.provenance.outputLocation == s"audit:${audit("requestId").str}")
      }
    finally p.stop()
  }

  test("answered result whose bundle cannot be stored is withheld (502), never released") {
    val fallback = FakeProvider.scripted(FakeModel())
    val p        = FakeProvider(fallback)
    try
      World(p, kv = MemKv.of(failPuts = Set("example-evidence-bundle"))).run { (h, _) =>
        val r = h.ask(Fx.Breadth)
        assert(r.status == 502 && r.errorCode == "downstream_failure", r.body)
        assert(!r.body.contains("zebrawording") && !r.body.contains("bundle"))
      }
    finally p.stop()
  }

  test("F3: an answered result with NO evidence bundle is withheld (502), never released") {
    val kv    = MemKv.of()
    val store = EvidenceBundles(
      kv,
      "example-evidence-bundle",
      Retry(RetrySettings(1, 1), _ => (), () => 0.0),
      Clock.system
    )
    val logs = scala.collection.mutable.ListBuffer.empty[String]
    def engine(a: String => RagAnswer, bundles: Option[EvidenceBundles] = Some(store)) =
      RuntimeEngine(
        (_: String, q: String) => a(q),
        Nil,
        bundles,
        Fx.provenance,
        "0123abc4567def",
        logs += _
      )
    val answeredNoBundle = engine(q => Answers.make(AnswerStatus.Answered, queryId = q))
    Harness.withApp(answeredNoBundle) { h =>
      val r = h.ask(Fx.Breadth)
      assert(r.status == 502 && r.errorCode == "downstream_failure", r.body)
      assert(!r.body.contains(Answers.RuntimeTextMarker) && !r.body.contains("bundle"))
    }
    assert(logs.exists(_.contains("no persistable evidence bundle")))
    assert(kv.items("example-evidence-bundle").isEmpty)
    // no bundle store at all: an answered result is withheld too
    Harness.withApp(engine(q => Answers.make(AnswerStatus.Answered, queryId = q), None)) { h =>
      assert(h.ask(Fx.Breadth).status == 502)
    }
    // an abstained result with no bundle presents nothing as fact and is still returned
    Harness.withApp(engine(_ => Answers.abstained("no_evidence"))) { h =>
      val r = h.ask(Fx.Breadth)
      assert(r.status == 200 && r.json("status").str == "abstained", r.body)
    }
  }

  test("missing pieces leave the engine unconfigured and /readyz 503") {
    FakeProvider.using { p =>
      def problems(w: World): List[String] =
        val (a, wired) = w.app()
        try
          assert(wired.engine.readiness.isLeft)
          wired.problems
        finally a.stop(0)
      assert(problems(World(p, run = None)).exists(_.contains("graph run not configured")))
      assert(problems(World(p, manifest = None)).exists(_.contains("not found")))
      val otherRun = RunId.compute("x", "y", Fx.provenance)
      assert(
        problems(World(p, manifest = Some(P13b.manifest(otherRun)))).exists(_.contains("not found"))
      )
      assert(
        problems(World(p, env = Map("EXAMPLE_GEN_KEY" -> P13b.DummyGenKey)))
          .exists(_.contains("SCHOLARCHAIN_CODE_VERSION"))
      )
      assert(
        problems(World(p, cfgExtra = Map("models.generationModelId" -> "example-large-model")))
          .exists(_.contains("Haiku"))
      )
      assert(
        problems(World(p, cfgExtra = Map("storage.table.audit" -> "")))
          .exists(_.contains("storage.table.audit"))
      )
    }
  }

  test("a missing key or Bedrock keeps /readyz 503 with no provider call") {
    FakeProvider.using { p =>
      World(p, env = Map("SCHOLARCHAIN_CODE_VERSION" -> "0123abc4567def")).run { (h, w) =>
        assert(w.problems.isEmpty) // configured, but not usable
        assert(h.get("/readyz").status == 503)
        assert(h.ask(Fx.Breadth).status == 503)
      }
      World(p, cfgExtra = Map("models.generationProvider" -> "bedrock")).run { (h, _) =>
        val r = h.get("/readyz")
        assert(r.status == 503 && r.json("checks")("queryEngine").str == "failing")
      }
      assert(p.seen.isEmpty)
    }
  }

  test("readiness and problems name no secret value") {
    FakeProvider.using { p =>
      World(p, cfgExtra = Map("models.generationModelId" -> "example-large-model")).run { (h, w) =>
        val all = w.problems.mkString + h.get("/readyz").body + w.engine.readiness.toString
        assert(!all.contains(P13b.DummyGenKey) && !all.contains(P13b.DummyEmbedKey))
      }
    }
  }

  test("ReaderQueryPort accepts only closed templates and passes the inner reader's rows") {
    val port = ReaderQueryPort(Fx.graph())
    assert(port.execute("MATCH (n) RETURN n", "{}").isLeft)
    val t = QueryTemplate.ResearcherById
    val r = port.execute(t.text, ujson.write(ujson.Obj("researcherId" -> Fx.alice, "limit" -> 5)))
    assert(r.toOption.exists(_.arr.size == 1))
    assert(port.execute(t.text, """{"researcherId":[1]}""").isLeft)
  }
