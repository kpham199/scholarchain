package scholarchain.spark

import org.apache.spark.sql.{DataFrame, SparkSession}
import org.apache.spark.sql.types.*

/** Locations of the Phase 4 (Hadoop) and Phase 5 (entity resolution) outputs a run reads. Each path
  * is a directory of gzip NDJSON parts (`part-*.gz`), core schemaVersion 1.
  *
  * Hadoop (`modules/hadoop`): `authorPaper` and `pair` (job teams-and-pairs), `work`, `mention`,
  * `venue`, `institution`, `link` (job ingest-normalize). Entity resolution
  * (`modules/entity-resolution`): `researcherCluster`, `workCluster`, `researcherDecision`.
  */
final case class InputPaths(
    authorPaper: String,
    pair: String,
    work: String,
    mention: String,
    venue: String,
    institution: String,
    link: String,
    researcherCluster: String,
    workCluster: String,
    researcherDecision: String
):
  def all: List[(String, String)] = List(
    "authorPaper"        -> authorPaper,
    "pair"               -> pair,
    "work"               -> work,
    "mention"            -> mention,
    "venue"              -> venue,
    "institution"        -> institution,
    "link"               -> link,
    "researcherCluster"  -> researcherCluster,
    "workCluster"        -> workCluster,
    "researcherDecision" -> researcherDecision
  )

/** Only the fields the jobs use are read; everything else in a record is ignored. Missing fields
  * read as null and are then caught by the integrity checks, never silently defaulted.
  */
object Schemas:
  private def s(n: String) = StructField(n, StringType)
  private def i(n: String) = StructField(n, IntegerType)
  private val provenance   = StructField(
    "provenance",
    StructType(Seq(s("datasetId"), s("datasetVersion"), s("codeVersion")))
  )
  private val strings = ArrayType(StringType)

  val authorPaper = StructType(
    Seq(
      i("schemaVersion"),
      s("mentionRef"),
      s("workId"),
      i("position"),
      s("researcherId"),
      i("year"),
      provenance
    )
  )
  val pair = StructType(
    Seq(
      i("schemaVersion"),
      s("a"),
      s("b"),
      s("workId"),
      i("year"),
      s("mentionRefA"),
      s("mentionRefB"),
      provenance
    )
  )
  val work = StructType(
    Seq(
      i("schemaVersion"),
      s("workId"),
      s("source"),
      s("title"),
      i("year"),
      s("doi"),
      s("venueId"),
      provenance
    )
  )
  val mention = StructType(
    Seq(i("schemaVersion"), s("workId"), i("position"), s("source"), s("rawName"), s("sourceOrcid"))
  )
  val venue = StructType(
    Seq(i("schemaVersion"), s("venueId"), s("name"), StructField("issns", strings))
  )
  val institution = StructType(Seq(i("schemaVersion"), s("institutionId"), s("name"), s("rorId")))
  val link        = StructType(Seq(i("schemaVersion"), s("linkType"), s("fromRef"), s("toRef")))
  val cluster     = StructType(
    Seq(
      i("schemaVersion"),
      s("entityKind"),
      s("resolvedId"),
      StructField("members", strings),
      s("policyVersion"),
      provenance
    )
  )
  val decision = StructType(
    Seq(
      i("schemaVersion"),
      s("entityKind"),
      s("left"),
      s("right"),
      s("outcome"),
      s("path"),
      StructField("reasonCodes", strings)
    )
  )

object Inputs:
  private def read(spark: SparkSession, path: String, schema: StructType): DataFrame =
    spark.read.schema(schema).json(path)

  final case class Frames(
      authorPaper: DataFrame,
      pair: DataFrame,
      work: DataFrame,
      mention: DataFrame,
      venue: DataFrame,
      institution: DataFrame,
      link: DataFrame,
      researcherCluster: DataFrame,
      workCluster: DataFrame,
      researcherDecision: DataFrame
  ):
    def all: List[(String, DataFrame)] = List(
      "authorPaper"        -> authorPaper,
      "pair"               -> pair,
      "work"               -> work,
      "mention"            -> mention,
      "venue"              -> venue,
      "institution"        -> institution,
      "link"               -> link,
      "researcherCluster"  -> researcherCluster,
      "workCluster"        -> workCluster,
      "researcherDecision" -> researcherDecision
    )

  def load(spark: SparkSession, p: InputPaths): Frames =
    Frames(
      read(spark, p.authorPaper, Schemas.authorPaper),
      read(spark, p.pair, Schemas.pair),
      read(spark, p.work, Schemas.work),
      read(spark, p.mention, Schemas.mention),
      read(spark, p.venue, Schemas.venue),
      read(spark, p.institution, Schemas.institution),
      read(spark, p.link, Schemas.link),
      read(spark, p.researcherCluster, Schemas.cluster),
      read(spark, p.workCluster, Schemas.cluster),
      read(spark, p.researcherDecision, Schemas.decision)
    )
