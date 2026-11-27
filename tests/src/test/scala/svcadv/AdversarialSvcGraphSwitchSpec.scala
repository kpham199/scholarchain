package scholarchain.adversarial.svcadv

import java.net.URLEncoder
import java.nio.charset.StandardCharsets.UTF_8
import scala.annotation.nowarn
import org.scalatest.funsuite.AnyFunSuite
import scholarchain.services.*

/** Phase 13b step 5 (service-engineer), adversarial (test-engineer). FAKES only (see [[SvcAdv]]).
  *
  * Threat 1: the graph exploration API is OFF by default (`ServiceSettings.graphApiEnabled`). An
  * attacker probes it with encoded, doubled, dotted or re-cased spellings of `/v1/graph`. Contract:
  * while OFF, no spelling reaches a graph handler or the graph store, and every one gets exactly
  * the response of an unknown path (401 without credentials, 404 `not_found` with them; never 405,
  * never a graph error code), for every method.
  *
  * Threat 2 (Phase 11b N1): an upsert-only loader leaves the elements and property values of an
  * earlier graph run in Neptune. Contract: a row of another run, a node that exists only in another
  * run, and a stale (or unstamped per-window) property value are never served over HTTP.
  */
class AdversarialSvcGraphSwitchSpec extends AnyFunSuite:
  import SvcAdv.*

  private def enc(s: String): String = URLEncoder.encode(s, UTF_8).replace("+", "%20")

  /** A response with its per-request identifiers removed, for an exact comparison. */
  private def shape(r: RawResp): (Int, Option[ujson.Value], List[(String, String)]) =
    def strip(v: ujson.Value): ujson.Value = v match
      case o: ujson.Obj =>
        ujson.Obj.from(
          o.value.toList
            .filterNot((k, _) => Set("requestId", "traceId").contains(k))
            .map((k, x) => k -> strip(x))
        )
      case a: ujson.Arr => ujson.Arr.from(a.value.map(strip))
      case x            => x
    val json =
      if r.header("content-type").exists(_.startsWith("application/json")) then Some(strip(r.json))
      else None
    val hs = r.headers
      .filterNot((k, _) => Set("date", "x-request-id", "traceparent", "x-trace-id").contains(k))
      .sorted
    (r.status, json, hs)

  /** (a spelling of a /v1/graph path, an UNKNOWN path of exactly the same shape). A path with an
    * empty segment is refused before authentication for every path, so each spelling is compared
    * with an unknown path of the same shape as well as with the canonical unknown path.
    */
  private val graphSpellings: List[(String, String)] = List(
    s"/v1/graph/nodes/$alice"                   -> s"/v1/nosuchapi/nodes/$alice",
    s"/v1/graph/nodes/${enc(alice)}"            -> s"/v1/nosuchapi/nodes/${enc(alice)}",
    s"/v1/graph/nodes/$alice/neighbors"         -> s"/v1/nosuchapi/nodes/$alice/neighbors",
    s"/v1/graph/nodes/$alice/neighbors?depth=1" -> s"/v1/nosuchapi/nodes/$alice/neighbors?depth=1",
    s"/v1/gr%61ph/nodes/$alice"                 -> s"/v1/nosuchapi/nodes/$alice",
    s"/v1/%67raph/nodes/$alice"                 -> s"/v1/nosuchapi/nodes/$alice",
    s"/v1/%67%72%61%70%68/nodes/$alice/neighbors" -> s"/v1/nosuchapi/nodes/$alice/neighbors",
    s"/v1//graph/nodes/$alice"                    -> s"/v1//nosuchapi/nodes/$alice",
    s"/v1/./graph/nodes/$alice"                   -> s"/v1/./nosuchapi/nodes/$alice",
    s"/v1/GRAPH/nodes/$alice"                     -> s"/v1/NOSUCHAPI/nodes/$alice",
    s"/v1/Graph/nodes/$alice"                     -> s"/v1/Nosuchapi/nodes/$alice",
    "/v1/graph"                                   -> "/v1/nosuchapi",
    "/v1/graph/"                                  -> "/v1/nosuchapi/",
    "/v1/graph/nodes"                             -> "/v1/nosuchapi/nodes"
  )

  test("graph API OFF (default): every spelling of /v1/graph gets the unknown-path response") {
    assert(!settings.graphApiEnabled, "the shared default settings must keep the API off")
    val graph = NodeGraph()
    val eng   = StubEngine()
    withApp(eng, graph = Some(graph)) { a =>
      for
        m               <- List("GET", "POST", "DELETE", "OPTIONS")
        auth            <- List(true, false)
        (path, unknown) <- graphSpellings
      do
        val hs    = if auth then Seq(AuthH, JsonH) else Seq(JsonH)
        val body  = if m == "POST" then "{}".getBytes(UTF_8) else Array.emptyByteArray
        val got   = Raw.send(a.port, Raw.request(m, path, hs, body))
        val want  = Raw.send(a.port, Raw.request(m, unknown, hs, body))
        val label = s"$m $path auth=$auth"
        assert(shape(got) == shape(want), s"$label: ${got.status} ${got.body} vs ${want.body}")
        if auth then assert(got.status == 404 && got.code == "not_found", s"$label: ${got.body}")
        else if !path.takeWhile(_ != '?').drop(1).split("/", -1).exists(_.isEmpty) then
          assert(got.status == 401 && got.code == "unauthorized", s"$label: ${got.body}")
        else assert(got.status == 404 && got.code == "not_found", s"$label: ${got.body}")
        assert(got.header("allow").isEmpty, label)
        assert(leaked(got.body).isEmpty, label)
        assert(!got.body.contains(alice) && !got.body.contains("Alice Archer"), label)
      // no graph handler ran: the graph store was never asked anything, and no query started
      assert(graph.asked.synchronized(graph.asked.isEmpty), graph.asked)
      assert(eng.started.get == 0)
    }
    // contrast: the same node is served once the switch is ON, so the 404s above are the switch
    withApp(StubEngine(), graphOn, graph = Some(NodeGraph())) { a =>
      val r = Raw.get(a.port, s"/v1/graph/nodes/${enc(alice)}", AuthH)
      assert(r.status == 200 && r.json("nodeId").str == alice, r.body)
    }
  }

  test(
    "graph run: stale and unstamped per-window property values are withheld; only names listed"
  ) {
    val g = TwoRunGraph()
    withApp(StubEngine(), graphOn, graph = Some(g)) { a =>
      val r = Raw.get(a.port, s"/v1/graph/nodes/${enc(alice)}", AuthH)
      assert(r.status == 200, r.body)
      val props = r.json("properties").obj
      assert(props.get("p_r__w2020_2021").contains(ujson.Num(3)), r.body)
      assert(props.get("displayName").contains(ujson.Str("Alice Archer")))
      assert(!props.contains("c_r__w2020_2021") && !props.contains("componentId__w2020_2021"))
      assert(
        r.json("staleProperties").arr.map(_.str).toList ==
          List("c_r__w2020_2021", "componentId__w2020_2021"),
        r.body
      )
      for marker <- List("424242", "STALE-COMPONENT-MARKER", foreignRun) do
        assert(!r.body.contains(marker), s"stale value $marker served: ${r.body}")
    }
  }

  test("graph run: a node that exists only in another run is 404 on both node endpoints") {
    val g = TwoRunGraph()
    withApp(StubEngine(), graphOn, graph = Some(g)) { a =>
      for id <- List(g.bob, g.dave); p <- List("", "/neighbors") do
        val r = Raw.get(a.port, s"/v1/graph/nodes/${enc(id)}$p", AuthH)
        assert(r.status == 404 && r.code == "node_not_found", s"$id$p: ${r.status} ${r.body}")
        assert(!r.body.contains("Stale-Run") && !r.body.contains("Half-Stale"), r.body)
        assert(!r.body.contains(foreignRun), r.body)
    }
    // the served node itself stamped with the earlier run: refused the same way
    val old = TwoRunGraph(aliceStamp = foreignRun)
    withApp(StubEngine(), graphOn, graph = Some(old)) { a =>
      for p <- List("", "/neighbors", "/neighbors?depth=2") do
        val r = Raw.get(a.port, s"/v1/graph/nodes/${enc(alice)}$p", AuthH)
        assert(r.status == 404 && r.code == "node_not_found", s"$p: ${r.status} ${r.body}")
        assert(!r.body.contains("Alice Archer") && !r.body.contains("424242"), r.body)
    }
  }

  test("graph run: neighbour rows of another run (edge or endpoint) are refused and counted") {
    val g = TwoRunGraph()
    withApp(StubEngine(), graphOn, graph = Some(g)) { a =>
      for q <- List("", "?depth=2", "?window=2020-2021", "?edgeTypes=COAUTHORED_WITH&limit=50") do
        val r = Raw.get(a.port, s"/v1/graph/nodes/${enc(alice)}/neighbors$q", AuthH)
        assert(r.status == 200, s"$q: ${r.body}")
        val targets = r.json("items").arr.map(_("target").str).toList
        assert(targets == List(g.carol), s"$q: ${r.body}")
        // bob's row (edge and coauthor of R1) and dave's row (coauthor of R1) are refused
        assert(r.json("staleRowsRefused").num.toInt == 2, s"$q: ${r.body}")
        for x <- List(g.bob, g.dave, g.edgeId(g.bob), g.edgeId(g.dave), foreignRun) do
          assert(!r.body.contains(x), s"$q: stale $x served: ${r.body}")
      // a refused row is never expanded: bob and dave were never read as a frontier
      val expanded = g.asked.synchronized(g.asked.toList).flatMap(_._2.get("researcherId"))
      assert(!expanded.contains(g.bob) && !expanded.contains(g.dave), expanded)
    }
  }

  test("graph run: the deprecated run-less GraphStore.of fails closed and serves nothing") {
    @nowarn("cat=deprecation")
    val runLess = (r: scholarchain.storage.GraphReader) => GraphStore.of(r, neptune)
    withApp(StubEngine(), graphOn, graph = Some(NodeGraph()), storeOf = runLess) { a =>
      for p <- List("", "/neighbors") do
        val r = Raw.get(a.port, s"/v1/graph/nodes/${enc(alice)}$p", AuthH)
        assert(r.status == 404 && r.code == "node_not_found", s"$p: ${r.status} ${r.body}")
        assert(!r.body.contains("Alice Archer"), r.body)
    }
  }
