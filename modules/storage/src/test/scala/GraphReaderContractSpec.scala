package scholarchain.storage

import org.scalatest.funsuite.AnyFunSuite
import scholarchain.storage.StorageFixtures.*

/** Runtime read path: closed templates, write-clause guard, parameters, limits, reader endpoint. */
class GraphReaderContractSpec extends AnyFunSuite:
  private val retry = Retry(settings.retry, RecordingSleeper(), () => 0.0)

  test("every named template passes the write-clause guard and uses only declared parameters") {
    assert(QueryTemplate.checked.size == QueryTemplate.values.length)
    QueryTemplate.values.foreach { t =>
      assert(WriteClauseGuard.violations(t.text).isEmpty, t)
      val used = "\\$([A-Za-z]+)".r.findAllMatchIn(t.text).map(_.group(1)).toSet
      assert(used == t.params + QueryTemplate.LimitParam, t)
    }
  }

  test("the lexical guard rejects write and procedure clauses in any case") {
    List(
      "CREATE (n)",
      "MATCH (n) SET n.x = 1",
      "match (n) detach delete n",
      "MERGE (a)-[:R]->(b)",
      "MATCH (n) REMOVE n.x",
      "CALL db.labels()",
      "LOAD CSV FROM 'x' AS r",
      "FOREACH (x IN [] | CREATE ())"
    ).foreach(q => assert(WriteClauseGuard.check(q).isLeft, q))
    assert(WriteClauseGuard.check("MATCH (n) RETURN n.loadRunId, n.offset, n.settings").isRight)
  }

  test("parameters are JSON with the row limit from config; the caller cannot set the limit") {
    val port   = FakeGraphQueryPort(ujson.Arr())
    val reader = ReadOnlyGraphReader(port, settings.neptune, retry)
    assert(
      reader
        .read(QueryTemplate.CoauthorsOf, Map("researcherId" -> ParamValue.Text(r1.value)))
        .isRight
    )
    val (q, params) = port.calls.head
    assert(q == QueryTemplate.CoauthorsOf.text)
    assert(!q.contains(r1.value), "values are never interpolated")
    assert(ujson.read(params) == ujson.Obj("limit" -> 3, "researcherId" -> r1.value))

    val withLimit =
      Map("researcherId" -> ParamValue.Text(r1.value), "limit" -> ParamValue.Integer(10_000))
    assert(reader.read(QueryTemplate.CoauthorsOf, withLimit).isLeft)
    assert(reader.read(QueryTemplate.CoauthorsOf, Map.empty).isLeft)
    val extra = Map("researcherId" -> ParamValue.Text(r1.value), "x" -> ParamValue.Text("y"))
    assert(reader.read(QueryTemplate.CoauthorsOf, extra).isLeft)
    assert(port.calls.size == 1)
  }

  test("results are truncated to the configured row limit") {
    val port   = FakeGraphQueryPort(ujson.Arr.from((1 to 10).map(i => ujson.Obj("i" -> i))))
    val reader = ReadOnlyGraphReader(port, settings.neptune, retry)
    val rows   = reader.read(QueryTemplate.WorkById, Map("workId" -> ParamValue.Text(w1.value)))
    assert(rows.map(_.size) == Right(settings.neptune.resultRowLimit))
  }

  test("Neptune endpoint validation: reads use the reader endpoint, never the writer") {
    val reader = NeptuneEndpoints.reader(settings.neptune).fold(fail(_), identity)
    assert(reader.getHost == "reader.neptune.example.invalid" && reader.getPort == 8182)
    assert(reader.getScheme == "https")
    assert(NeptuneEndpoints.writer(settings.neptune).getHost == "writer.neptune.example.invalid")
    val same = settings.neptune.copy(readerEndpoint = settings.neptune.writerEndpoint.toUpperCase)
    assert(NeptuneEndpoints.reader(same).isLeft)
    assert(NeptuneEndpoints.reader(settings.neptune.copy(readerEndpoint = " ")).isLeft)
  }
