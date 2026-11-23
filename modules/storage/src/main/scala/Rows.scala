package scholarchain.storage

import scholarchain.core.*

/** One typed cell of an exported table row. The cases mirror the closed core [[ColumnType]] set,
  * plus [[Cell.Null]] for nullable columns. Array elements are never null (core rule).
  */
enum Cell:
  case Str(v: String)
  case LongV(v: Long)
  case IntV(v: Int)
  case Dbl(v: Double)
  case Bool(v: Boolean)
  case StrArr(v: List[String])
  case LongArr(v: List[Long])
  case IntArr(v: List[Int])
  case DblArr(v: List[Double])
  case Null

object Cell:
  /** True when `c` is a legal value for a column of type `t` (null handled separately). */
  def conforms(t: ColumnType, c: Cell): Boolean = (t, c) match
    case (ColumnType.StringType, _: Str)     => true
    case (ColumnType.LongType, _: LongV)     => true
    case (ColumnType.IntType, _: IntV)       => true
    case (ColumnType.DoubleType, _: Dbl)     => true
    case (ColumnType.BooleanType, _: Bool)   => true
    case (ColumnType.StringArray, a: StrArr) => a.v.forall(_ != null)
    case (ColumnType.LongArray, _: LongArr)  => true
    case (ColumnType.IntArray, _: IntArr)    => true
    case (ColumnType.DoubleArray, _: DblArr) => true
    case _                                   => false

/** One exported row: column name to cell. Every declared column must be present. */
final case class Row(cells: Map[String, Cell]):
  def apply(column: String): Cell = cells.getOrElse(column, Cell.Null)

  def str(column: String): Option[String] = apply(column) match
    case Cell.Str(v) if v != null => Some(v)
    case _                        => None

  def long(column: String): Option[Long] = apply(column) match
    case Cell.LongV(v) => Some(v)
    case Cell.IntV(v)  => Some(v.toLong)
    case _             => None

  def strList(column: String): Option[List[String]] = apply(column) match
    case Cell.StrArr(v) => Some(v)
    case _              => None

/** Port: reads the rows of one exported table of a load manifest. The Parquet-backed adapter is a
  * recorded known gap (decision 3, Phase 7): only in-memory sources exist so far. A source returns
  * every row of the table; the loaders check the count against [[LoadTable.rows]].
  */
trait TableRowSource:
  def rows(manifest: LoadManifest, table: LoadTable): Either[String, Seq[Row]]

/** Row checks against the column contract of a [[LoadTable]]. */
object RowChecks:
  /** Errors for one row: missing or undeclared column, null in a non-nullable column, wrong type.
    */
  def errors(table: LoadTable, row: Row): List[String] =
    val declared   = table.columns.map(_.name).toSet
    val undeclared =
      row.cells.keySet.diff(declared).toList.sorted.map(c => s"undeclared column $c")
    val perColumn = table.columns.flatMap { spec =>
      row.cells.get(spec.name) match
        case None                             => List(s"missing column ${spec.name}")
        case Some(Cell.Null) if spec.nullable => Nil
        case Some(Cell.Null)                  => List(s"null in non-nullable column ${spec.name}")
        case Some(Cell.Str(null))             => List(s"null string in column ${spec.name}")
        case Some(c) if Cell.conforms(spec.`type`, c) => Nil
        case Some(c) => List(s"column ${spec.name} has type ${spec.`type`.wire}, got $c")
    }
    undeclared ++ perColumn

  /** All rows of a table, checked: the count must equal the manifest row count, and every row must
    * conform. Returns the first errors (bounded) on failure.
    */
  def checkTable(table: LoadTable, rows: Seq[Row]): Either[List[String], Seq[Row]] =
    val countErr =
      if rows.size.toLong != table.rows then
        List(s"table ${table.table}: manifest rows=${table.rows}, source rows=${rows.size}")
      else Nil
    val rowErrs = rows.iterator.zipWithIndex
      .flatMap((r, i) => errors(table, r).map(e => s"table ${table.table} row $i: $e"))
      .take(RowChecks.MaxReportedErrors)
      .toList
    if countErr.isEmpty && rowErrs.isEmpty then Right(rows) else Left(countErr ++ rowErrs)

  /** Bound on row errors reported for one table (report size only, not a data threshold). */
  val MaxReportedErrors: Int = 50
