package scholarchain.storage

import org.scalatest.funsuite.AnyFunSuite
import scholarchain.core.*
import scholarchain.core.Ids.*
import scholarchain.storage.StorageFixtures.*

/** Researcher lookup by normalized name: the planner writes `normalizedName` (+ its run stamp) on
  * Researcher vertices, and the closed template reads it with parameters only and a LIMIT.
  */
class ResearcherNameSpec extends AnyFunSuite:
  private val retry = Retry(settings.retry, RecordingSleeper(), () => 0.0)
  private val t     = QueryTemplate.ResearcherByNormalizedName

  private def plan(run: RunId, rows: Map[String, Seq[Row]]): NeptunePlan =
    NeptunePlanner
      .plan(manifest(LoadTarget.Neptune, run, neptuneTables(rows)), rows)
      .fold(r => fail(r.toString), identity)

  test(
    "planner: Researcher vertices carry normalizedName = Names.normalize(displayName) and a stamp"
  ) {
    val run  = runId("names-1")
    val base = neptuneRows()
    val rows = base.updated(
      "nodes_researcher",
      base("nodes_researcher").zipWithIndex.map { (r, i) =>
        if i == 0 then Row(r.cells.updated("displayName", Cell.Str("  ÁLICE \t  Example ")))
        else if i == 1 then Row(r.cells.updated("displayName", Cell.Null))
        else r
      }
    )
    val f = plan(run, rows).nodeFiles.find(_.table == "nodes_researcher").get
    assert(f.header.contains("normalizedName:String"))
    assert(f.header.contains("normalizedName__loadRunId:String"))
    assert(f.header.last == "loadRunId:String")
    val byId = f
      .column(":ID")
      .zip(f.column("normalizedName:String").zip(f.column("normalizedName__loadRunId:String")))
      .toMap
    val source = rows("nodes_researcher").map(r => r.str("researcherId").get -> r).toMap
    byId.foreach { case (id, (nn, stamp)) =>
      val expected = source(id).str("displayName").map(Names.normalize).getOrElse("")
      assert(nn == expected, id)
      assert(stamp == (if nn.isEmpty then "" else run.value), id)
    }
    assert(byId.values.exists(_._1 == "álice example"))
    assert(byId.values.exists(_ == ("", "")), "a null displayName gets no name and no stamp")
    // other vertex labels are unchanged
    assert(
      !plan(run, rows).nodeFiles
        .filter(_.table == "nodes_work")
        .exists(_.header.exists(_.startsWith("normalizedName")))
    )
  }

  test("planner: a Researcher table with a normalizedName column is refused") {
    val rows = neptuneRows()
    val m    = manifest(LoadTarget.Neptune, runId("names-2"), neptuneTables(rows))
    val bad  = m.copy(tables = m.tables.map { lt =>
      if lt.table == "nodes_researcher" then
        lt.copy(columns = lt.columns :+ ColumnSpec("normalizedName", ColumnType.StringType, true))
      else lt
    })
    assert(NeptunePlanner.plan(bad, rows).left.exists {
      case LoadRefusal.TableInvalid("nodes_researcher", _) => true
      case _                                               => false
    })
  }

  test("template: parameters only, the configured LIMIT, read-only, both stamps") {
    assert(t.params == Set("normalizedName"))
    assert(t.text.contains("r.normalizedName = $normalizedName"))
    assert(t.text.endsWith("LIMIT $limit"))
    assert(!t.text.contains("'") && !t.text.contains("\""))
    assert(WriteClauseGuard.check(t.text).isRight)
    assert(t.runStamps == List("researcherLoadRunId", "normalizedNameLoadRunId"))
  }

  test("lookup normalizes the name, sends it only as a parameter, and drops stale rows") {
    val run                                = runId("names-3").value
    val other                              = runId("names-old").value
    def row(id: String, nameStamp: String) = ujson.Obj(
      "researcherId"            -> id,
      "displayName"             -> "Alice Example",
      "normalizedName"          -> "alice example",
      "nameVariants"            -> """["Alice Example","A. Example"]""",
      "researcherLoadRunId"     -> run,
      "normalizedNameLoadRunId" -> nameStamp
    )
    val port = FakeGraphQueryPort(
      ujson.Arr(
        row(r1.value, run),
        row(r2.value, other),
        row(r3.value, run).tap(_("nameVariants") = "{")
      )
    )
    val reader = ReadOnlyGraphReader(port, settings.neptune, retry)
    val asked  = "  ALICE   Example' }) DETACH DELETE (n) //"
    val out    = ResearcherNames
      .lookup(reader, "  ALICE   Example ", run)
      .fold(f => fail(f.toString), identity)
    assert(
      out.rows == List(
        ResearcherNameRow(
          r1.value,
          Some("Alice Example"),
          "alice example",
          List("Alice Example", "A. Example")
        )
      )
    )
    assert(out.stale == 1 && out.invalid == 1)
    val (q, json) = port.calls.head
    assert(q == t.text)
    assert(ujson.read(json)("normalizedName").str == "alice example")
    assert(ujson.read(json)("limit").num == settings.neptune.resultRowLimit)
    // an injection payload stays a parameter value
    ResearcherNames.lookup(reader, asked, run)
    assert(port.calls.last._1 == t.text)
    assert(ujson.read(port.calls.last._2)("normalizedName").str == Names.normalize(asked))
    assert(ResearcherNames.lookup(reader, "   ", run).isLeft)
    assert(port.calls.size == 2)
  }

  extension (o: ujson.Obj) private def tap(f: ujson.Obj => Unit): ujson.Obj = { f(o); o }

  test("lookup: result rows that are not JSON objects are counted as invalid, not dropped") {
    val run = runId("names-4").value
    val ok  = ujson.Obj(
      "researcherId"            -> r1.value,
      "displayName"             -> "Alice Example",
      "normalizedName"          -> "alice example",
      "researcherLoadRunId"     -> run,
      "normalizedNameLoadRunId" -> run
    )
    val port   = FakeGraphQueryPort(ujson.Arr(ok, ujson.Num(1), ujson.Str("row")))
    val reader = ReadOnlyGraphReader(port, settings.neptune, retry)
    val got    = reader.readCounted(t, Map("normalizedName" -> ParamValue.Text("alice example")))
    assert(got.map(_.nonObject) == Right(2))
    assert(reader.read(t, Map("normalizedName" -> ParamValue.Text("x"))).map(_.size) == Right(1))
    val out =
      ResearcherNames.lookup(reader, "Alice Example", run).fold(f => fail(f.toString), identity)
    assert(out.rows.map(_.researcherId) == List(r1.value))
    assert(out.stale == 0 && out.invalid == 2)
  }

  test("readCounted: junk rows never take a limit slot and are all counted over the full result") {
    val limit       = settings.neptune.resultRowLimit
    def obj(i: Int) = ujson.Obj("researcherId" -> s"r$i")
    val junk        = List.fill(limit)(ujson.Num(0))
    val params      = Map("normalizedName" -> ParamValue.Text("x"))
    // junk first, then one object: the object is kept
    val r1 = ReadOnlyGraphReader(
      FakeGraphQueryPort(ujson.Arr.from(junk :+ obj(1))),
      settings.neptune,
      retry
    )
    assert(r1.readCounted(t, params) == Right(GraphRows(List(obj(1)), limit)))
    // more objects than the limit, mixed with junk: exactly `limit` objects (the truncation signal)
    // and every junk row counted, including those after the cut
    val mixed = (0 until limit + 2).toList.flatMap(i => List(ujson.Str("j"), obj(i)))
    val r2 = ReadOnlyGraphReader(FakeGraphQueryPort(ujson.Arr.from(mixed)), settings.neptune, retry)
    assert(r2.read(t, params).map(_.size) == Right(limit))
    assert(r2.readCounted(t, params).map(_.nonObject) == Right(limit + 2))
  }
