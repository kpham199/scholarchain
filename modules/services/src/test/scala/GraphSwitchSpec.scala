package scholarchain.services

import java.net.URLEncoder
import java.nio.charset.StandardCharsets.UTF_8
import org.scalatest.funsuite.AnyFunSuite
import scholarchain.rag.AnswerStatus

/** Phase 13b: the `/v1/graph` switch. OFF by default; while off, every graph path is exactly an
  * unknown path, in every spelling the router decodes. The graph is a FAKE ([[FakeGraph]]).
  */
class GraphSwitchSpec extends AnyFunSuite:
  import Harness.*

  private val eng = StubEngine((_, id) => Answers.make(AnswerStatus.Answered, queryId = id))
  private val a   = URLEncoder.encode(Fx.alice, UTF_8)
  private val off = Harness.settings.copy(graphApiEnabled = false)

  private val graphPaths = List(
    "/v1/graph",
    "/v1/graph/nodes",
    s"/v1/graph/nodes/$a",
    s"/v1/graph/nodes/$a/neighbors",
    s"/v1/graph/nodes/$a/neighbors?depth=2",
    s"/v1/gr%61ph/nodes/$a",
    s"/v1/%67%72%61%70%68/nodes/$a/neighbors",
    s"/%76%31/graph/nodes/$a",
    s"/v1/graph/n%6fdes/$a"
  )

  /** Status and error code/message of a response (request and trace IDs differ per request). */
  private def shape(r: (Int, String)): (Int, String, String) =
    val e = ujson.read(r._2)("error")
    (r._1, e("code").str, e("message").str)

  test("the graph API is OFF by default") {
    assert(!ServiceSettings().graphApiEnabled)
    assert(ServiceSettings.fromEnv(_ => None).map(_.graphApiEnabled) == Right(false))
    val on = ServiceSettings.fromEnv(Map("SCHOLARCHAIN_SERVICES_GRAPH_API_ENABLED" -> "true").get)
    assert(on.map(_.graphApiEnabled) == Right(true))
    assert(
      ServiceSettings.fromEnv(Map("SCHOLARCHAIN_SERVICES_GRAPH_API_ENABLED" -> "yes").get).isLeft
    )
  }

  test("the graph run setting accepts only a run ID, in either form") {
    val k = "SCHOLARCHAIN_SERVICES_GRAPH_RUN_ID"
    assert(ServiceSettings.fromEnv(Map(k -> "not-a-run").get).isLeft)
    assert(
      ServiceSettings.fromEnv(Map(k -> Fx.runId.value).get).map(_.graphRun) == Right(Some(Fx.runId))
    )
    val seg = "run-" + Fx.runId.value.drop(4)
    assert(ServiceSettings.fromEnv(Map(k -> seg).get).map(_.graphRun) == Right(Some(Fx.runId)))
    // absent: unset (no graph run, not ready)
    assert(ServiceSettings.fromEnv(_ => None).map(_.graphRun) == Right(None))
    // the default settings round-trip through the environment without the variable
    assert(!ServiceSettings.toEnv(ServiceSettings()).contains(k))
    assert(ServiceSettings.fromEnv(ServiceSettings.toEnv(ServiceSettings()).get).isRight)
  }

  test("Phase 11 contract: both new variables SET blank or whitespace are refused, unechoed") {
    for
      k <- List("SCHOLARCHAIN_SERVICES_GRAPH_RUN_ID", "SCHOLARCHAIN_SERVICES_GRAPH_API_ENABLED")
      v <- List("", " ", "\t ")
    do
      val r = ServiceSettings.fromEnv(Map(k -> v).get)
      assert(r.isLeft, s"$k='$v' was accepted")
      r.left.foreach(es => assert(es.exists(_.contains(k)), es))
    // a misplaced secret in either variable is refused and never echoed
    val marker = "Leak-Marker-p13b"
    for k <- List("SCHOLARCHAIN_SERVICES_GRAPH_RUN_ID", "SCHOLARCHAIN_SERVICES_GRAPH_API_ENABLED")
    do
      val r = ServiceSettings.fromEnv(Map(k -> marker).get)
      assert(r.isLeft && !r.left.toOption.get.mkString.contains("Leak-Marker"), r)
  }

  test("OFF: every /v1/graph path, in any encoding, is the same 404 as an unknown path") {
    val g = Fx.graph()
    withApp(eng, graph = Some(g), settings = off) { h =>
      val unknown = shape(P13b.rawGet(h.app.port, "/v1/no-such-thing", Auth))
      assert(unknown == (404, "not_found", "no such resource"))
      graphPaths.foreach { p =>
        assert(shape(P13b.rawGet(h.app.port, p, Auth)) == unknown, p)
      }
      // the other methods too: no 405 or Allow header that would reveal the route
      val post = h.post(s"/v1/graph/nodes/$a", "{}", Auth, Json)
      assert(post.status == 404 && post.errorCode == "not_found" && post.header("Allow").isEmpty)
      // without credentials: the same 401 as an unknown path
      val unauth = shape(P13b.rawGet(h.app.port, "/v1/no-such-thing"))
      assert(unauth._1 == 401)
      graphPaths.foreach(p => assert(shape(P13b.rawGet(h.app.port, p)) == unauth, p))
      assert(g.calls.get() == 0) // nothing reached GraphService or the store
      // the rest of the API is unaffected
      assert(h.get("/healthz").status == 200)
    }
  }

  test("ON: the decoded canonical path is served; dot segments and empty segments never are") {
    val g = Fx.graph()
    withApp(eng, graph = Some(g), settings = off.copy(graphApiEnabled = true)) { h =>
      assert(P13b.rawGet(h.app.port, s"/v1/graph/nodes/$a", Auth)._1 == 200)
      // percent-encoding of the literal segment is decoded BEFORE matching (by design): every
      // encoded spelling reaches the SAME canonical route, with the same answer
      val canonical = P13b.rawGet(h.app.port, s"/v1/graph/nodes/$a", Auth)
      val node      = ujson.read(canonical._2)
      for p <- List(
          s"/v1/gr%61ph/nodes/$a",
          s"/%76%31/%67%72%61%70%68/nodes/$a",
          s"/v1/graph/n%6Fdes/$a"
        )
      do
        val r = P13b.rawGet(h.app.port, p, Auth)
        assert(r._1 == 200, p)
        assert(ujson.read(r._2) == node, p)
      val routes = h.app.router.routes.filter(r => Api.isGraphPattern(r.pattern)).map(_.pattern)
      assert(routes.toSet == Set("/v1/graph/nodes/{nodeId}", "/v1/graph/nodes/{nodeId}/neighbors"))
      val nonCanonical = List(
        s"/v1/./graph/nodes/$a",
        s"/v1/%2e/graph/nodes/$a",
        s"/v1/x/../graph/nodes/$a",
        s"/v1/x/%2E%2E/graph/nodes/$a",
        s"/v1//graph/nodes/$a",
        s"/v1/graph/nodes/$a/",
        s"/v1/GRAPH/nodes/$a",
        s"/v1/Graph/nodes/$a"
      )
      val before = g.calls.get()
      nonCanonical.foreach { p =>
        assert(shape(P13b.rawGet(h.app.port, p, Auth)) == (404, "not_found", "no such resource"), p)
      }
      assert(g.calls.get() == before)
    }
  }

  test("dot segments are never resolved: in a parameter position they are refused as IDs") {
    val g = Fx.graph()
    withApp(eng, graph = Some(g), settings = off.copy(graphApiEnabled = true)) { h =>
      assert(shape(P13b.rawGet(h.app.port, "/v1/graph/nodes/%2e%2e", Auth))._2 == "invalid_id")
      assert(shape(P13b.rawGet(h.app.port, "/v1/graph/nodes/.", Auth))._2 == "invalid_id")
      assert(g.calls.get() == 0)
    }
    withApp(eng, graph = Some(g), settings = off) { h =>
      assert(shape(P13b.rawGet(h.app.port, "/v1/graph/nodes/%2e%2e", Auth))._2 == "not_found")
    }
  }

  test("route table: no /v1/graph route is registered while the switch is off") {
    assert(Api.isGraphPattern("/v1/graph") && Api.isGraphPattern("/v1/graph/nodes/{nodeId}"))
    assert(!Api.isGraphPattern("/v1/graphs") && !Api.isGraphPattern("/v1/query"))
    withApp(eng, settings = off) { h =>
      assert(!h.app.router.routes.exists(r => Api.isGraphPattern(r.pattern)))
    }
    withApp(eng) { h =>
      assert(h.app.router.routes.count(r => Api.isGraphPattern(r.pattern)) == 2)
    }
  }
