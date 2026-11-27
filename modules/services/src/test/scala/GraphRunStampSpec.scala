package scholarchain.services

import java.net.URLEncoder
import java.nio.charset.StandardCharsets.UTF_8
import org.scalatest.funsuite.AnyFunSuite
import scholarchain.core.SourceType
import scholarchain.core.Ids.{ResearcherId, RunId}
import scholarchain.rag.AnswerStatus
import scholarchain.storage.{GraphReader, GraphRunStamps, ParamValue, QueryTemplate, StoreFailure}

/** Phase 11b N1: the graph API never serves another graph run's rows or property values as current.
  * The graph is a FAKE ([[FakeGraph]] behind a restamping wrapper), not Neptune.
  */
class GraphRunStampSpec extends AnyFunSuite:
  import Harness.*

  private val eng   = StubEngine((_, id) => Answers.make(AnswerStatus.Answered, queryId = id))
  private val other = RunId.compute("an-earlier-run", "spark-graph", Fx.provenance).value
  private val ghost = ResearcherId.fromIdentity(SourceType.Dblp, "Gus Ghost", "Gus Ghost").value
  private def enc(s: String) = URLEncoder.encode(s, UTF_8)

  /** Rewrites rows after the fake: `f(template, params, row)`. */
  private final class Restamp(
      inner: GraphReader,
      f: (QueryTemplate, Map[String, String], ujson.Obj) => ujson.Obj
  ) extends GraphReader:
    def read(t: QueryTemplate, p: Map[String, ParamValue]): Either[StoreFailure, List[ujson.Obj]] =
      val ps = p.collect { case (k, ParamValue.Text(v)) => k -> v }
      inner.read(t, p).map(_.map(r => f(t, ps, r)))

  private def stampedOther(row: ujson.Obj, col: String): ujson.Obj =
    ujson.Obj.from(row.value.toList.filterNot(_._1 == col) :+ (col -> ujson.Str(other)))

  private val aliceProps: ujson.Obj = ujson.Obj.from(
    Fx.aliceProps.value.toList ++ List[(String, ujson.Value)](
      // an earlier run's per-window value, stamped with that run
      "c_r__w2018_2019"                               -> 9,
      GraphRunStamps.propertyStamp("c_r__w2018_2019") -> other,
      // a per-window value with no stamp at all (fails closed)
      "p_r__w2018_2019" -> 1,
      // a current stamp without a value (inconsistent)
      GraphRunStamps.propertyStamp("w_r__w2018_2019") -> Fx.runId.value
    )
  )

  private def graph(): GraphReader =
    val base = FakeGraph(
      researchers = Map(
        Fx.alice -> aliceProps,
        Fx.bruno -> Fx.vertex(Fx.bruno, "Bruno Baker"),
        Fx.chen  -> Fx.vertex(Fx.chen, "Chen Cao"),
        ghost    -> Fx.vertex(ghost, "Gus Ghost")
      ),
      coauthors = Map(
        Fx.alice -> List(
          Fx.coauthorRow(Fx.alice, Fx.bruno, List(Fx.work1)),
          // the Alice-Chen edge is an earlier run's (edge stamp)
          stampedOther(Fx.coauthorRow(Fx.alice, Fx.chen, List(Fx.work2)), "edgeLoadRunId")
        ),
        Fx.bruno -> List(
          Fx.coauthorRow(Fx.bruno, Fx.alice, List(Fx.work1)),
          // Bruno-Ghost: the edge is current, the far vertex is an earlier run's
          stampedOther(Fx.coauthorRow(Fx.bruno, ghost, List(Fx.work1)), "coauthorLoadRunId")
        ),
        Fx.chen -> List(Fx.coauthorRow(Fx.chen, ghost, List(Fx.work2)))
      )
    )
    Restamp(
      base,
      (t, p, row) =>
        if t == QueryTemplate.ResearcherById && p.get("researcherId").contains(ghost) then
          stampedOther(row, "researcherLoadRunId")
        else row
    )

  test("N1: a node that exists only in an earlier graph run is 404 on both node endpoints") {
    withApp(eng, graph = Some(graph())) { h =>
      assert(h.get(s"/v1/graph/nodes/${enc(ghost)}", Auth).errorCode == "node_not_found")
      assert(h.get(s"/v1/graph/nodes/${enc(ghost)}/neighbors", Auth).errorCode == "node_not_found")
    }
  }

  test("N1: stale per-window properties are withheld and named, current ones are served") {
    withApp(eng, graph = Some(graph())) { h =>
      val r = h.get(s"/v1/graph/nodes/${enc(Fx.alice)}", Auth)
      assert(r.status == 200, r.body)
      val props = r.json("properties").obj
      assert(props("c_r__w2020_2021").num == 3) // current, stamped with the served run
      assert(props("displayName").str == "Alice Archer")
      assert(!props.contains("c_r__w2018_2019"))
      assert(!props.contains(GraphRunStamps.propertyStamp("c_r__w2018_2019")))
      assert(!props.contains("p_r__w2018_2019"))
      assert(!props.contains(GraphRunStamps.propertyStamp("w_r__w2018_2019")))
      assert(
        r.json("staleProperties").arr.map(_.str).toList ==
          List("c_r__w2018_2019", "p_r__w2018_2019", "w_r__w2018_2019")
      )
      assert(!r.body.contains(other)) // no stale run stamp or value is echoed
    }
  }

  test("N1: stale edges are refused, counted, and never expanded") {
    withApp(eng, graph = Some(graph())) { h =>
      val d1 = h.get(s"/v1/graph/nodes/${enc(Fx.alice)}/neighbors?edgeTypes=COAUTHORED_WITH", Auth)
      assert(d1.status == 200, d1.body)
      assert(d1.json("items").arr.map(_("target").str).toList == List(Fx.bruno))
      assert(d1.json("staleRowsRefused").num == 1)
      val d2 = h
        .get(s"/v1/graph/nodes/${enc(Fx.alice)}/neighbors?edgeTypes=COAUTHORED_WITH&depth=2", Auth)
        .json
      val targets = d2("items").arr.map(_("target").str).toSet
      // Chen is reached only through the stale edge, Ghost only through stale rows
      assert(!targets.contains(Fx.chen) && !targets.contains(ghost))
      assert(d2("staleRowsRefused").num == 2)
    }
  }

  test("N1: a store that knows no graph run refuses every row") {
    val app = Application(
      Harness.settings,
      eng,
      Some(GraphStore.of(Fx.graph(), Fx.neptune): @annotation.nowarn),
      Authenticator(Harness.settings.auth, () => Some(Token)),
      scholarchain.storage.Clock.system,
      _ => (),
      () => 0.0
    )
    app.start()
    try
      val h = Harness(app)
      assert(h.get(s"/v1/graph/nodes/${enc(Fx.alice)}", Auth).errorCode == "node_not_found")
    finally app.stop(0)
  }

  test("currentProperties: the rules of GraphRunStamps per property") {
    val run           = Fx.runId.value
    val (kept, stale) = GraphService.currentProperties(
      Map(
        "name"                                        -> ujson.Str("n"), // vertex-row property
        "m__w2020_2021"                               -> ujson.Num(1),
        GraphRunStamps.propertyStamp("m__w2020_2021") -> ujson.Str(run),
        "g"                                           -> ujson.Num(2),
        GraphRunStamps.propertyStamp("g")             -> ujson.Str(other),
        "n__w2020_2021" -> ujson.Null // null and unstamped: not stored
      ),
      run
    )
    assert(
      kept.keySet == Set("name", "m__w2020_2021", GraphRunStamps.propertyStamp("m__w2020_2021"))
    )
    assert(stale == List("g"))
  }
