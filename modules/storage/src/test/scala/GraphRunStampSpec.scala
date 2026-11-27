package scholarchain.storage

import org.scalatest.funsuite.AnyFunSuite
import scholarchain.storage.StorageFixtures.*

/** Phase 11b C-F1 (storage part): every read template returns the `loadRunId` of every edge and
  * endpoint vertex it returns, under a fixed result column, so the runtime can refuse rows that
  * come from another graph run (the loader only upserts; edges of earlier runs stay in Neptune).
  */
class GraphRunStampSpec extends AnyFunSuite:
  private val retry = Retry(settings.retry, RecordingSleeper(), () => 0.0)

  /** The exact stable shape promised to rag: template -> (openCypher expression, result column). */
  private val expected: Map[QueryTemplate, List[(String, String)]] = Map(
    QueryTemplate.ResearcherById -> List("r.loadRunId" -> "researcherLoadRunId"),
    QueryTemplate.WorkById       -> List("w.loadRunId" -> "workLoadRunId"),
    QueryTemplate.CoauthorsOf    -> List(
      "e.loadRunId" -> "edgeLoadRunId",
      "r.loadRunId" -> "researcherLoadRunId",
      "c.loadRunId" -> "coauthorLoadRunId"
    ),
    QueryTemplate.CoauthorsInWindow -> List(
      "e.loadRunId" -> "edgeLoadRunId",
      "r.loadRunId" -> "researcherLoadRunId",
      "c.loadRunId" -> "coauthorLoadRunId"
    ),
    QueryTemplate.CoauthorEdgeById -> List(
      "e.loadRunId" -> "edgeLoadRunId",
      "a.loadRunId" -> "aLoadRunId",
      "b.loadRunId" -> "bLoadRunId"
    ),
    QueryTemplate.WorksOf -> List(
      "e.loadRunId" -> "edgeLoadRunId",
      "r.loadRunId" -> "researcherLoadRunId",
      "w.loadRunId" -> "workLoadRunId"
    ),
    QueryTemplate.AuthorsOfWork -> List(
      "e.loadRunId" -> "edgeLoadRunId",
      "r.loadRunId" -> "researcherLoadRunId",
      "w.loadRunId" -> "workLoadRunId"
    ),
    QueryTemplate.VenueOfWork -> List(
      "e.loadRunId" -> "edgeLoadRunId",
      "w.loadRunId" -> "workLoadRunId",
      "v.loadRunId" -> "venueLoadRunId"
    ),
    QueryTemplate.AffiliationsOf -> List(
      "e.loadRunId" -> "edgeLoadRunId",
      "r.loadRunId" -> "researcherLoadRunId",
      "i.loadRunId" -> "institutionLoadRunId"
    ),
    QueryTemplate.ResearcherByNormalizedName -> List(
      "r.loadRunId"                 -> "researcherLoadRunId",
      "r.normalizedName__loadRunId" -> "normalizedNameLoadRunId"
    )
  )

  test("C-F1: every template returns the loadRunId of each edge and endpoint vertex it returns") {
    assert(expected.keySet == QueryTemplate.values.toSet, "every template has a stamp contract")
    expected.foreach { (t, stamps) =>
      stamps.foreach { (expr, col) =>
        assert(t.text.contains(s"$expr AS $col"), s"$t must return $expr AS $col: ${t.text}")
      }
      // every element variable bound in MATCH is stamped (no unstamped edge or endpoint)
      val bound = "[(\\[]([a-z]):".r.findAllMatchIn(t.text).map(_.group(1)).toSet
      assert(bound == stamps.map(_._1.takeWhile(_ != '.')).toSet, s"$t binds $bound")
    }
  }

  test("C-F1: the reader passes the stamp columns through unchanged (fake port, no endpoint)") {
    val row = ujson.Obj(
      "coauthorId"          -> r2.value,
      "edgeId"              -> e12.value,
      "edgeLoadRunId"       -> runId("R1").value,
      "researcherLoadRunId" -> runId("R2").value,
      "coauthorLoadRunId"   -> runId("R1").value
    )
    val port   = FakeGraphQueryPort(ujson.Arr(row))
    val reader = ReadOnlyGraphReader(port, settings.neptune, retry)
    val rows   = reader
      .read(
        QueryTemplate.CoauthorsInWindow,
        Map("researcherId" -> ParamValue.Text(r1.value), "window" -> ParamValue.Text(windowLabel))
      )
      .fold(e => fail(e.toString), identity)
    assert(rows == List(row))
    assert(port.calls.head._1.contains("e.loadRunId AS edgeLoadRunId"))
  }

  test("C-F1: runStamps lists exactly the stamp columns; foreignStamps fails closed") {
    expected.foreach((t, stamps) => assert(t.runStamps == stamps.map(_._2), t))
    val r1v = runId("R1").value
    val r2v = runId("R2").value
    val t   = QueryTemplate.CoauthorsInWindow
    val ok  = ujson.Obj(
      "edgeLoadRunId"       -> r2v,
      "researcherLoadRunId" -> r2v,
      "coauthorLoadRunId"   -> r2v
    )
    assert(GraphRunStamps.foreignStamps(t, ok, r2v).isEmpty)
    // the stale edge of the finding: R1 edge to an R1 coauthor, asked under R2
    def withEdge(v: Option[ujson.Value], extra: (String, ujson.Value)*): ujson.Obj =
      ujson.Obj.from(
        ok.value.toSeq.filterNot(_._1 == "edgeLoadRunId") ++ v.map("edgeLoadRunId" -> _) ++ extra
      )
    val stale =
      withEdge(Some(ujson.Str(r1v)), "coauthorLoadRunId" -> ujson.Str(r1v))
    assert(
      GraphRunStamps.foreignStamps(t, stale, r2v) == List("edgeLoadRunId", "coauthorLoadRunId")
    )
    // missing, null, blank, non-string, or differently cased stamps are all foreign
    List[Option[ujson.Value]](
      None,
      Some(ujson.Null),
      Some(ujson.Str(" ")),
      Some(ujson.Num(1)),
      Some(ujson.Str(r2v.toUpperCase))
    ).foreach { v =>
      assert(GraphRunStamps.foreignStamps(t, withEdge(v), r2v) == List("edgeLoadRunId"), v)
    }
  }
