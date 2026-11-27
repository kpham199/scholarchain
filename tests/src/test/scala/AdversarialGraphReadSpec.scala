package scholarchain.adversarial

import org.scalatest.funsuite.AnyFunSuite
import scholarchain.storage.*
import scholarchain.storage.StorageFixtures.*
import scholarchain.adversarial.StorageAdv.*

// Threat: the runtime graph reader (used by rag on behalf of user questions) writes to Neptune,
// interpolates a user value into openCypher, or returns more rows than configured. Contract
// (storage GraphRead): a closed set of templates, a lexical write-clause guard checked at
// initialization and before every call, values passed only as JSON parameters, `$limit` taken
// only from storage.neptuneResultRowLimit (3 in the fixture), and results truncated to it.
// All values are synthetic; the query port is an in-memory fake.
class AdversarialGraphReadSpec extends AnyFunSuite:

  // Attack: write clauses hidden by case, comments, whitespace variants and adjacency tricks.
  test("write-clause guard: case, comment and whitespace tricks are still detected") {
    val hidden = List(
      "MATCH (n) cReAtE (m)",
      "MATCH (n) /* read only */ DETACH DELETE n",
      "MATCH (n) // comment\nSET n.x = 1",
      "MATCH (n)/**/SET n.x = 1",
      "MATCH (n)\tMERGE (m)",
      "MATCH (n)\r\nREMOVE n.x",
      "MATCH (n)\u000bDELETE n",
      "MATCH (n)\u00a0SET n.x = 1",
      "MATCH (n)\u2028CREATE (m)",
      "MATCH (n) WITH n CALL{ WITH n DELETE n }",
      "MATCH (n) WITH n CALL db.labels() YIELD label RETURN label",
      "UNWIND [1] AS x CREATE (:X)",
      "MATCH (n) FOREACH(x IN [1] | SET n.y = x)",
      "LOAD CSV FROM 'https://example.invalid/x' AS r RETURN r",
      "MATCH (n) RETURN n;CREATE (m)",
      "MATCH (n) RETURN n UNION MATCH (m) DETACH DELETE m",
      "DROP INDEX x",
      "match (n) set n:Label"
    )
    val missed = hidden.filter(q => WriteClauseGuard.check(q).isRight)
    assert(missed.isEmpty, s"write clauses not detected: $missed")
  }

  // Attack: every closed template must stay read-only and parameterized: no template text may
  // contain a quote or a string-building operator through which a value could be spliced.
  test("every closed template is read-only and contains no literal into which a value could fall") {
    QueryTemplate.values.foreach { t =>
      assert(WriteClauseGuard.check(t.text).isRight, t)
      assert(!t.text.contains("'") && !t.text.contains("\""), s"$t has a string literal")
      assert(t.text.contains("LIMIT $limit"), s"$t lacks the configured row limit")
    }
  }

  // Attack: a parameter value containing openCypher (an injection payload). It must travel only
  // as a JSON parameter; the query text sent to the port must be the template, byte for byte.
  test("a parameter value containing Cypher stays a parameter and never enters the query") {
    val payloads = List(
      "x' }) DETACH DELETE (n) //",
      "rid:sc:00\") MATCH (m) DETACH DELETE m RETURN 1 //",
      "$limit",
      "\"},\"limit\":100000,\"x\":{\"",
      "\u0000CREATE (n)",
      "x\nCREATE (n)"
    )
    payloads.foreach { p =>
      val port   = FakeGraphQueryPort(ujson.Arr())
      val reader = ReadOnlyGraphReader(port, settings.neptune, retry)
      assert(
        reader.read(QueryTemplate.ResearcherById, Map("researcherId" -> ParamValue.Text(p))).isRight
      )
      val (q, json) = port.calls.head
      assert(q == QueryTemplate.ResearcherById.text, s"query text changed for payload [$p]")
      val parsed = ujson.read(json).obj
      assert(parsed.keySet == Set("researcherId", "limit"), s"[$p] added parameters: $json")
      assert(parsed("researcherId").str == p, s"[$p] was altered: $json")
      assert(parsed("limit").num == settings.neptune.resultRowLimit.toDouble, s"[$p]: $json")
    }
  }

  // Attack: the caller tries to raise the row limit under another spelling or type.
  test("the caller cannot set or override the row limit under any key spelling") {
    val port   = FakeGraphQueryPort(ujson.Arr())
    val reader = ReadOnlyGraphReader(port, settings.neptune, retry)
    val id     = "researcherId" -> ParamValue.Text(r1.value)
    List(
      Map(id, "limit"     -> ParamValue.Integer(1_000_000)),
      Map(id, "limit"     -> ParamValue.Text("1000000")),
      Map(id, "LIMIT"     -> ParamValue.Integer(1_000_000)),
      Map(id, "Limit"     -> ParamValue.Integer(1_000_000)),
      Map(id, "limit "    -> ParamValue.Integer(1_000_000)),
      Map("researcherId " -> ParamValue.Text(r1.value)),
      Map("researcherid"  -> ParamValue.Text(r1.value))
    ).foreach(ps => assert(reader.read(QueryTemplate.ResearcherById, ps).isLeft, ps.toString))
    assert(port.calls.isEmpty, "a refused call must never reach the port")
  }

  // Attack: a port (or a compromised endpoint) that ignores LIMIT and returns many rows, or
  // returns non-object rows to pad the result.
  test("the row limit is enforced on the result even when the port ignores LIMIT") {
    val limit = settings.neptune.resultRowLimit
    val many  = ujson.Arr.from((1 to 1000).map(i => ujson.Obj("i" -> i)))
    val r1rd  = ReadOnlyGraphReader(FakeGraphQueryPort(many), settings.neptune, retry)
    val got = r1rd.read(QueryTemplate.CoauthorsOf, Map("researcherId" -> ParamValue.Text(r1.value)))
    assert(got.map(_.size) == Right(limit))
    assert(
      got.map(_.map(_("i").num.toInt)) == Right((1 to limit).toList),
      "the first rows, in order"
    )

    val padded = ujson.Arr(ujson.Num(1), ujson.Str("x"), ujson.Null, ujson.Obj("i" -> 1))
    val r2rd   = ReadOnlyGraphReader(FakeGraphQueryPort(padded), settings.neptune, retry)
    assert(
      r2rd
        .read(QueryTemplate.WorkById, Map("workId" -> ParamValue.Text(w1.value)))
        .map(_.size) == Right(1)
    )

    val notArray =
      ReadOnlyGraphReader(FakeGraphQueryPort(ujson.Obj("results" -> many)), settings.neptune, retry)
    assert(notArray.read(QueryTemplate.WorkById, Map("workId" -> ParamValue.Text(w1.value))).isLeft)

    val one = settings.neptune.copy(resultRowLimit = 1)
    val r3  = ReadOnlyGraphReader(FakeGraphQueryPort(many), one, retry)
    assert(
      r3.read(QueryTemplate.WorkById, Map("workId" -> ParamValue.Text(w1.value)))
        .map(_.size) == Right(1)
    )
  }

  // Attack: reads aimed at the writer instance by a reader endpoint that differs only in case or
  // is blank.
  test("the reader endpoint can never be the writer endpoint") {
    val n = settings.neptune
    List(n.writerEndpoint, n.writerEndpoint.toUpperCase, "", "  ").foreach { e =>
      assert(NeptuneEndpoints.reader(n.copy(readerEndpoint = e)).isLeft, s"[$e]")
    }
  }

  // Threat (Phase 13b, found by test-engineer): a port that ignores LIMIT and pads its result with
  // non-object rows. rag (BoundedGraph) flags a read as possibly truncated only when it returns
  // exactly `resultRowLimit` rows. If junk rows consume the limit before the objects are kept, a
  // CUT result comes back shorter than the limit and looks complete. Contract: a read whose rows
  // were cut either returns `resultRowLimit` object rows (so the cut is visible) or is refused.
  test("Phase 13b: non-object rows never hide a truncated result from read() callers") {
    val limit = settings.neptune.resultRowLimit
    val objs  = (1 to limit + 2).map(i => ujson.Obj("i" -> i))
    val res   = ujson.Arr.from(ujson.Str("junk") +: objs)
    val rd    = ReadOnlyGraphReader(FakeGraphQueryPort(res), settings.neptune, retry)
    val got   = rd.read(QueryTemplate.CoauthorsOf, Map("researcherId" -> ParamValue.Text(r1.value)))
    assert(
      got.isLeft || got.exists(_.size == limit),
      s"${limit + 2} object rows were returned by the port, the reader kept ${got.map(_.size)} " +
        s"(< limit $limit), so the caller cannot tell the result was cut"
    )
  }
