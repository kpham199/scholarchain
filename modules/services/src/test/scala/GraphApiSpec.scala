package scholarchain.services

import java.net.URLEncoder
import java.nio.charset.StandardCharsets.UTF_8
import org.scalatest.funsuite.AnyFunSuite
import scala.collection.mutable
import scholarchain.rag.AnswerStatus
import scholarchain.storage.StoreFailure

/** Graph exploration API over a FAKE graph reader ([[FakeGraph]], not Neptune). */
class GraphApiSpec extends AnyFunSuite:
  import Harness.*

  private val eng = StubEngine((_, id) => Answers.make(AnswerStatus.Answered, queryId = id))
  private def enc(s: String)                   = URLEncoder.encode(s, UTF_8)
  private def node(id: String)                 = s"/v1/graph/nodes/${enc(id)}"
  private def nbrs(id: String, q: String = "") =
    s"/v1/graph/nodes/${enc(id)}/neighbors${if q.isEmpty then "" else "?" + q}"

  test("a node is returned with its properties; unknown is 404, malformed is 400") {
    withApp(eng) { h =>
      val r = h.get(node(Fx.alice), Auth)
      assert(r.status == 200, r.body)
      assert(r.json("nodeId").str == Fx.alice)
      assert(r.json("label").str == "Researcher")
      assert(r.json("properties")("displayName").str == "Alice Archer")
      val w = h.get(node(Fx.work1), Auth)
      assert(w.status == 200 && w.json("label").str == "Work")
      assert(h.get(node(Fx.work2), Auth).errorCode == "node_not_found")
      assert(h.get(node("inst:ror:01north000"), Auth).errorCode == "invalid_id")
      assert(h.get(node("rid:orcid:0000-0000-0000-0000"), Auth).errorCode == "invalid_id")
    }
  }

  test("neighbours at depth 1 follow the requested edge types") {
    withApp(eng) { h =>
      val all   = h.get(nbrs(Fx.alice), Auth).json
      val types = all("items").arr.map(_("edgeType").str).toSet
      assert(types == Set("COAUTHORED_WITH", "AUTHORED"))
      assert(all("items").arr.forall(_("depth").num == 1))
      val co = h.get(nbrs(Fx.alice, "edgeTypes=COAUTHORED_WITH"), Auth).json
      assert(co("items").arr.map(_("target").str).toSet == Set(Fx.bruno, Fx.chen))
      assert(co("count").num == 2 && co("nextCursor").isNull)
      val inWin = h.get(nbrs(Fx.alice, "edgeTypes=COAUTHORED_WITH&window=2018-2019"), Auth).json
      assert(inWin("items").arr.isEmpty)
    }
  }

  test("depth is bounded: depth 2 adds second-hop edges only up to maxGraphDepth") {
    withApp(eng) { h =>
      val d2 = h.get(nbrs(Fx.alice, "edgeTypes=COAUTHORED_WITH&depth=2"), Auth).json
      // depth 2 from Bruno and Chen reaches nobody new (they only know Alice and each other)
      assert(d2("items").arr.forall(_("depth").num == 1))
      val tooDeep = h.get(nbrs(Fx.alice, "depth=3"), Auth)
      assert(tooDeep.status == 400 && tooDeep.json("error")("details")("field").str == "depth")
      assert(h.get(nbrs(Fx.alice, "depth=0"), Auth).status == 400)
    }
  }

  test("the node-expansion bound marks the result truncated") {
    val s = Harness.settings.copy(maxNodeExpansions = 1)
    withApp(eng, settings = s) { h =>
      val r = h.get(nbrs(Fx.alice, "edgeTypes=COAUTHORED_WITH&depth=2"), Auth).json
      assert(r("truncated").bool)
    }
  }

  test("pagination: limit and cursor walk the neighbourhood; a foreign cursor is refused") {
    withApp(eng) { h =>
      val p1 = h.get(nbrs(Fx.alice, "limit=1"), Auth).json
      assert(p1("count").num == 1)
      val c1 = p1("nextCursor").str
      val p2 = h.get(nbrs(Fx.alice, s"limit=1&cursor=$c1"), Auth).json
      val c2 = p2("nextCursor").str
      val p3 = h.get(nbrs(Fx.alice, s"limit=1&cursor=$c2"), Auth).json
      assert(p3("nextCursor").isNull)
      val ids = List(p1, p2, p3).flatMap(_("items").arr.map(_("edgeId").str))
      assert(ids.distinct.size == 3)
      val foreign = h.get(nbrs(Fx.alice, s"limit=1&edgeTypes=AUTHORED&cursor=$c1"), Auth)
      assert(foreign.status == 400 && foreign.errorCode == "invalid_cursor")
      assert(h.get(nbrs(Fx.alice, "cursor=garbage!!"), Auth).errorCode == "invalid_cursor")
      assert(h.get(nbrs(Fx.alice, "limit=101"), Auth).status == 400)
      assert(h.get(nbrs(Fx.alice, "limit=1&limit=2"), Auth).status == 400)
    }
  }

  test("unsupported edge types and parameters are refused") {
    withApp(eng) { h =>
      val r = h.get(nbrs(Fx.alice, "edgeTypes=CITES"), Auth)
      assert(r.status == 422 && r.errorCode == "unsupported_edge_type")
      val w = h.get(nbrs(Fx.work1, "edgeTypes=COAUTHORED_WITH"), Auth)
      assert(w.status == 422)
      assert(h.get(nbrs(Fx.alice, "sort=desc"), Auth).errorCode == "invalid_parameter")
      assert(h.get(nbrs(Fx.alice, "window=2020"), Auth).errorCode == "invalid_parameter")
    }
  }

  test("a slow graph store is cut by the timeout with 504") {
    val slow = FakeGraph(researchers = Map(Fx.alice -> Fx.aliceProps), delayMs = 1500)
    withApp(eng, graph = Some(slow)) { h =>
      val r = h.get(nbrs(Fx.alice, "timeoutMs=100"), Auth)
      assert(r.status == 504 && r.errorCode == "upstream_timeout")
      assert(h.get(nbrs(Fx.alice, "timeoutMs=999999"), Auth).status == 400)
    }
  }

  test("retryable store failures are retried within the bound; exhausted retries are 503") {
    val q = mutable.Queue[StoreFailure](StoreFailure.Retryable("FAKE throttle"))
    val g = FakeGraph(researchers = Map(Fx.alice -> Fx.aliceProps), failures = q)
    withApp(eng, graph = Some(g)) { h =>
      assert(h.get(node(Fx.alice), Auth).status == 200)
      assert(g.calls.get == 2) // one failure, one retry
      q ++= List.fill(3)(StoreFailure.Retryable("FAKE throttle"))
      val r = h.get(node(Fx.alice), Auth)
      assert(r.status == 503 && r.errorCode == "downstream_unavailable")
      assert(g.calls.get == 5) // maxAttempts = 3
    }
  }

  test("a fatal store failure is 502 and is not retried; repeated failures open the breaker") {
    val q = mutable.Queue[StoreFailure]()
    val g = FakeGraph(researchers = Map(Fx.alice -> Fx.aliceProps), failures = q)
    withApp(eng, graph = Some(g)) { h =>
      q ++= List.fill(3)(StoreFailure.Fatal("FAKE internal host db-7.internal refused"))
      (1 to 3).foreach { _ =>
        val r = h.get(node(Fx.alice), Auth)
        assert(r.status == 502 && r.errorCode == "downstream_failure")
        assert(!r.body.contains("db-7"))
      }
      assert(g.calls.get == 3)
      val open = h.get(node(Fx.alice), Auth)
      assert(open.status == 503 && open.errorCode == "circuit_open")
      assert(g.calls.get == 3)
    }
  }
