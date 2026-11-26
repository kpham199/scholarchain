package scholarchain.storage

import org.scalatest.funsuite.AnyFunSuite
import scholarchain.core.*
import scholarchain.core.GraphIds.*
import scholarchain.core.Ids.*
import scholarchain.storage.StorageFixtures.*

/** Phase 11b C-F2 (storage part): a vertex-property value that is null or missing in run R2 must
  * never be readable as current under R2's stamp while R1's value survives the upsert.
  *
  * The bulk loader's handling of an empty CSV field on an existing property is UNVERIFIED (the AWS
  * openCypher load-format page only says a typed column may hold an empty value). The fake graph
  * below therefore applies the planner's CSVs under BOTH readings: an empty field leaves the stored
  * value in place (worst case), or an empty field clears it. No delete and no endpoint.
  */
class NeptuneRunStampSpec extends AnyFunSuite:
  import Cell.*

  private enum EmptyField:
    case KeepsOld, Clears

  /** Upsert-only property store, keyed by vertex ID: property -> (value, run that wrote it). */
  private final class UpsertGraph(mode: EmptyField):
    var props                                   = Map.empty[String, Map[String, (String, String)]]
    def apply(f: CsvFile, writer: String): Unit =
      val names = f.header.map(_.takeWhile(_ != ':'))
      f.lines.foreach { line =>
        val id  = line(names.indexOf(""))
        val cur = props.getOrElse(id, Map.empty)
        val upd = names.zip(line).filterNot((n, _) => n.isEmpty).foldLeft(cur) {
          case (m, (n, v)) if v.nonEmpty                => m.updated(n, (v, writer))
          case (m, (n, _)) if mode == EmptyField.Clears => m.removed(n)
          case (m, _)                                   => m
        }
        props = props.updated(id, upd)
      }
    def value(id: String, p: String): Option[String]  = props.get(id).flatMap(_.get(p)).map(_._1)
    def writer(id: String, p: String): Option[String] = props.get(id).flatMap(_.get(p)).map(_._2)

  private val w1819 = TimeWindow(2018, 2019)

  private def comp(r: String, size: Cell, w: TimeWindow = window): Row =
    Row(
      componentRow(r).cells ++ Map(
        "componentSize" -> size,
        "window"        -> Str(WindowLabel.of(w)),
        "windowStart"   -> IntV(w.startYear),
        "windowEnd"     -> IntV(w.endYear)
      )
    )

  private def planFor(run: RunId, components: Seq[Row]): NeptunePlan =
    val rows = neptuneRows().updated("components", components)
    NeptunePlanner
      .plan(manifest(LoadTarget.Neptune, run, neptuneTables(rows)), rows)
      .fold(r => fail(r.toString), identity)

  private val R1 = runId("stamp-R1")
  private val R2 = runId("stamp-R2")

  // R1: r1 and r2 in 2020-2021, r1 also in 2018-2019.
  private val p1 = planFor(
    R1,
    Seq(comp(r1.value, LongV(3)), comp(r2.value, LongV(3)), comp(r1.value, LongV(7), w1819))
  )
  // R2: r1 2020-2021 has a NULL componentSize; r2 has no 2020-2021 row; no 2018-2019 rows at all.
  private val p2 = planFor(R2, Seq(comp(r1.value, Null)))

  private val size2021 = "componentSize__w2020_2021"
  private val size1819 = "componentSize__w2018_2019"
  private val id2021   = "componentId__w2020_2021"

  /** The read rule promised to rag: a property is current for run X only when its own stamp
    * property `<property>__loadRunId` equals X. The vertex `loadRunId` alone says nothing about it.
    */
  private def currentFor(g: UpsertGraph, id: String, p: String, run: RunId): Option[String] =
    if g.value(id, p + "__loadRunId").contains(run.value) then g.value(id, p) else None

  private def loadBoth(mode: EmptyField): UpsertGraph =
    val g = UpsertGraph(mode)
    List(p1 -> R1, p2 -> R2).foreach((p, run) => p.nodeFiles.foreach(g.apply(_, run.value)))
    g

  test("C-F2: every vertex-property value column has its own run stamp column in the same row") {
    val c = p2.files.find(_.table == "components").get
    List(size2021, id2021).foreach { p =>
      assert(c.header.contains(s"$p:${if p == size2021 then "Long" else "String"}"))
      assert(c.header.contains(s"${p}__loadRunId:String"), c.header)
    }
    val i = c.column(":ID").indexOf(r1.value)
    // the null value is written empty AND its stamp is written empty; the non-null one is stamped
    assert(c.column(s"$size2021:Long")(i) == "")
    assert(c.column(s"${size2021}__loadRunId:String")(i) == "")
    assert(c.column(s"${id2021}__loadRunId:String")(i) == R2.value)
  }

  EmptyField.values.foreach { mode =>
    test(s"C-F2 ($mode): a null or missing per-window metric in R2 never reads as current in R2") {
      val g = loadBoth(mode)
      // premise of the finding: the vertex itself is re-stamped by R2
      assert(g.value(r1.value, "loadRunId").contains(R2.value))
      assert(g.value(r2.value, "loadRunId").contains(R2.value))

      // null in R2 (r1, 2020-2021), missing row in R2 (r2, 2020-2021), missing window (r1, 2018-2019)
      List(r1.value -> size2021, r2.value -> size2021, r1.value -> size1819).foreach { (id, p) =>
        assert(currentFor(g, id, p, R2).isEmpty, s"$id $p read as current in R2: ${g.props(id)}")
        // whatever survives is never stamped R2
        assert(!g.value(id, p + "__loadRunId").contains(R2.value), s"$id $p")
        if mode == EmptyField.KeepsOld then
          assert(g.writer(id, p).contains(R1.value), "the R1 value survives the upsert")
          assert(g.value(id, p + "__loadRunId").contains(R1.value), "...and keeps R1's stamp")
      }
      // a value R2 did write is current in R2, and every current value was written by R2
      assert(currentFor(g, r1.value, id2021, R2).isDefined)
      for
        (id, m) <- g.props
        (p, _)  <- m
        if currentFor(g, id, p, R2).isDefined
      do assert(g.writer(id, p).contains(R2.value), s"$id $p accepted but written by another run")

      // the shipped read helper agrees: stale values are Left (never the value), current is Right
      def props(id: String) = g.props(id).map((k, v) => k -> (ujson.Str(v._1): ujson.Value))
      // r2 has no 2020-2021 row in R2: R1's value and stamp survive under either reading
      val missing = GraphRunStamps.currentProperty(props(r2.value), size2021, R2.value)
      assert(missing.isLeft, missing)
      // r1 2020-2021 is null in R2: stale (kept) or not stored (cleared), never the R1 value
      val nulled = GraphRunStamps.currentProperty(props(r1.value), size2021, R2.value)
      if mode == EmptyField.KeepsOld then assert(nulled.isLeft, nulled)
      else assert(nulled == Right(None), nulled)
      assert(
        GraphRunStamps.currentProperty(props(r1.value), id2021, R2.value) ==
          Right(Some(ujson.Str(ComponentId.of(r1).value)))
      )
    }
  }

  test("C-F2: currentProperty fails closed on unstamped, foreign and value-less stamps") {
    val p = size2021
    val s = GraphRunStamps.propertyStamp(p)
    assert(s == "componentSize__w2020_2021__loadRunId")
    val v = ujson.Num(5)
    assert(
      GraphRunStamps.currentProperty(Map[String, ujson.Value](p -> v), p, R2.value).isLeft
    ) // pre-11b load
    assert(
      GraphRunStamps
        .currentProperty(Map[String, ujson.Value](p -> v, s -> ujson.Str(R1.value)), p, R2.value)
        .isLeft
    )
    assert(GraphRunStamps.currentProperty(Map(s -> ujson.Str(R2.value)), p, R2.value).isLeft)
    assert(GraphRunStamps.currentProperty(Map(p -> ujson.Null), p, R2.value) == Right(None))
    assert(
      GraphRunStamps.currentProperty(
        Map[String, ujson.Value](p -> v, s -> ujson.Str(R2.value)),
        p,
        R2.value
      ) ==
        Right(Some(v))
    )
  }

  test("C-F2: a vertex_properties column that collides with a stamp property is refused") {
    val rows  = neptuneRows()
    val m0    = manifest(LoadTarget.Neptune, R2, neptuneTables(rows))
    val clash = m0.copy(tables = m0.tables.map { t =>
      if t.table == "components" then
        t.copy(columns =
          t.columns.map(c =>
            if c.name == "componentSize" then c.copy(name = "componentSize__loadRunId") else c
          )
        )
      else t
    })
    assert(NeptunePlanner.plan(clash, rows).left.exists {
      case LoadRefusal.TableInvalid("components", _) => true
      case _                                         => false
    })
  }
