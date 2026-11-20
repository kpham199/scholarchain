package scholarchain.hadoop

import org.apache.hadoop.conf.Configuration
import org.apache.hadoop.fs.Path
import org.apache.hadoop.io.{
  LongWritable,
  NullWritable,
  Text,
  WritableComparable,
  WritableComparator
}
import org.apache.hadoop.mapreduce.{Job, Mapper, Reducer}
import org.apache.hadoop.mapreduce.lib.input.{MultipleInputs, TextInputFormat}
import org.apache.hadoop.mapreduce.lib.output.MultipleOutputs
import scala.jdk.CollectionConverters.*
import scholarchain.core.*
import scholarchain.core.Ids.*
import upickle.default.*

/** Result of expanding one work. `pairs` is empty for an oversize team. */
final case class TeamResult(
    team: Option[PublicationTeam],
    authorPapers: List[AuthorPaperRecord],
    pairs: List[CoauthorPairRecord],
    contexts: List[MentionContext],
    size: Int,
    oversize: Boolean,
    duplicateIds: Int,
    selfPairs: Int
)

/** Team and pair expansion of one work.
  *
  * Pairs are CANDIDATES before consolidation: they are produced per pair of author POSITIONS whose
  * provisional researcher IDs differ. When one researcher is listed twice on a paper (same
  * provisional ID at positions 0 and 1) and a third author sits at position 2, the unordered
  * researcher pair appears twice, at positions (0,2) and (1,2). The positions are kept on purpose
  * as evidence. A consumer that wants one edge per researcher pair and work (the Spark
  * consolidation) must de-duplicate by (a, b, workId). Self pairs are never emitted.
  */
object TeamBuilder:
  val Job   = "teams-and-pairs"
  val Scope = Map("idScope" -> "provisional-source-identity")

  /** Provisional researcher ID of a mention (before entity resolution). */
  def provisionalId(m: AuthorMention): ResearcherId =
    ResearcherId.resolve(m.sourceOrcid, m.source, Names.normalize(m.rawName), m.rawName)

  /** Unordered pairs of the positions `0 until ids.size` with distinct researcher IDs, canonical
    * order from [[Ids.canonicalPair]]. Returns the pairs as (a, b, positionOfA, positionOfB) and
    * the number of skipped self pairs.
    */
  def pairs(
      ids: IndexedSeq[ResearcherId],
      positions: IndexedSeq[Int]
  ): (List[(ResearcherId, ResearcherId, Int, Int)], Int) =
    val out  = List.newBuilder[(ResearcherId, ResearcherId, Int, Int)]
    var self = 0
    var i    = 0
    while i < ids.size do
      var j = i + 1
      while j < ids.size do
        Ids.canonicalPair(ids(i), ids(j)) match
          case Left(_)       => self += 1
          case Right((a, b)) =>
            if a.value == ids(i).value then out += ((a, b, positions(i), positions(j)))
            else out += ((a, b, positions(j), positions(i)))
        j += 1
      i += 1
    (out.result(), self)

  def build(work: WorkRecord, ms: List[AuthorMention], p: RunParams): TeamResult =
    val sorted             = ms.sortBy(_.position)
    val ids                = sorted.map(provisionalId).toVector
    val pos                = sorted.map(_.position).toVector
    val oversize           = sorted.size > p.settings.teamMaxSize
    def prov(kind: String) = Prov.derive(work.provenance, p, Job, kind, Scope)
    val distinctIds        = ids.distinct.sorted(using summon[Ordering[ResearcherId]])
    val team               =
      if distinctIds.isEmpty then None
      else
        Some(
          PublicationTeam(
            PublicationTeam.SchemaVersion,
            work.workId,
            work.year,
            distinctIds.toList,
            prov("team")
          )
        )
    val refs      = sorted.map(m => MentionRef.of(work.workId, m.position).toOption.get)
    val surnames  = sorted.map(m => NameKeys.parse(m.rawName)._1)
    val titleToks = NameKeys.tokens(work.title)
    val per       = sorted.zipWithIndex.map { (m, i) =>
      // an oversize team carries no coauthor surnames (they would be quadratic in its size)
      val co =
        if oversize then Nil
        else
          surnames.zipWithIndex.collect { case (s, j) if j != i && s.nonEmpty => s }.distinct.sorted
      mentionRecords(work, m, p, titleToks, co)
    }
    val aps        = per.map(_._1)
    val ctxs       = per.map(_._2)
    val (ps, self) =
      if oversize || sorted.size < 2 then (Nil, 0) else pairs(ids, pos)
    val pairRecs = ps.map { (a, b, pa, pb) =>
      CoauthorPairRecord(
        CoauthorPairRecord.SchemaVersion,
        a,
        b,
        work.workId,
        work.year,
        pa,
        pb,
        MentionRef.of(work.workId, pa).toOption.get,
        MentionRef.of(work.workId, pb).toOption.get,
        prov("pair")
      )
    }
    TeamResult(team, aps, pairRecs, ctxs, sorted.size, oversize, ids.size - ids.distinct.size, self)

  /** The author-paper record and the blocking context of one mention (used for every team size). */
  def mentionRecords(
      work: WorkRecord,
      m: AuthorMention,
      p: RunParams,
      titleToks: List[String],
      coauthorSurnames: List[String]
  ): (AuthorPaperRecord, MentionContext, ResearcherId) =
    val ref            = MentionRef.of(work.workId, m.position).toOption.get
    val rid            = provisionalId(m)
    val (sur, givenNm) = NameKeys.parse(m.rawName)
    (
      AuthorPaperRecord(
        AuthorPaperRecord.SchemaVersion,
        ref,
        work.workId,
        m.position,
        rid,
        work.year,
        m.source,
        Prov.derive(work.provenance, p, Job, "authorPaper", Scope)
      ),
      MentionContext(
        ref.value,
        work.workId.value,
        m.position,
        m.source.wire,
        m.rawName,
        m.sourceOrcid,
        sur,
        givenNm,
        coauthorSurnames,
        titleToks,
        work.year,
        work.venueId,
        m.affiliationRaw.map(NameKeys.tokens(_)).getOrElse(Nil),
        work.provenance,
        Nil
      ),
      rid
    )

/** Streaming accumulator for a team over `hadoop.team.maxSize`: it emits the author-paper record
  * and context of each mention as it arrives and keeps only the provisional researcher IDs (needed
  * for the one team record, which is as large as its team) and counters. No mention list, no pair
  * and no per-mention vector is held.
  */
final class OversizeTeam(work: WorkRecord, p: RunParams):
  private val titleToks = NameKeys.tokens(work.title)
  private val ids       = scala.collection.mutable.HashSet.empty[ResearcherId]
  var size              = 0

  def add(m: AuthorMention): (AuthorPaperRecord, MentionContext) =
    val (ap, ctx, rid) = TeamBuilder.mentionRecords(work, m, p, titleToks, Nil)
    size += 1
    ids += rid
    (ap, ctx)

  def duplicateIds: Int = size - ids.size

  def team: PublicationTeam =
    PublicationTeam(
      PublicationTeam.SchemaVersion,
      work.workId,
      work.year,
      ids.toList.sorted(using summon[Ordering[ResearcherId]]),
      Prov.derive(work.provenance, p, TeamBuilder.Job, "team", TeamBuilder.Scope)
    )

/** Job 3, `teams-and-pairs`. Inputs: the `work` and `mention` outputs of job 1 (gzip NDJSON).
  *   - map key (secondary sort): `workId SEP A sha(json)` for the work, `workId SEP B pos10
  *     sha(json)` for a mention (`pos10` = the position zero-padded to 10 digits), so within one
  *     work the work record comes first and mentions follow in position order; a bad input line
  *     goes to key `!sha(line)` and is written as a reject. Partitioning and grouping use only the
  *     part before SEP (the work ID, see [[WorkGroupingComparator]]).
  *   - map value: `W TAB json` or `M TAB json`, or `X TAB reason SEP line` for a bad line
  *   - reduce: one work at a time, STREAMING. Mentions are buffered only up to
  *     `hadoop.team.maxSize` (+1). Past that the team is oversize: the buffered mentions are
  *     flushed and every further mention is written as it arrives (author-paper record, context
  *     without coauthor surnames) while only the provisional researcher IDs are kept for the single
  *     team record. No pairs are built for an oversize team. Scale limit: that team record (and the
  *     ID set) is as large as the team. Output kinds: `team`, `authorPaper`, `pair`,
  *     `mentionContext` (hadoop-internal intermediate), `reports` (oversize teams), `rejects`.
  */
abstract class TeamMapperBase(tag: String) extends Mapper[LongWritable, Text, Text, Text]:
  type Ctx = Mapper[LongWritable, Text, Text, Text]#Context
  protected def keyOf(json: String): Either[String, String]
  override def map(k: LongWritable, v: Text, c: Ctx): Unit =
    val line = v.toString
    Jobs.bump(c, Counters.Input)
    keyOf(line) match
      case Right(key) => c.write(new Text(key), new Text(tag + "\t" + line))
      case Left(e)    =>
        // counted once here (input line, schema failure, rejected); the reducer only writes it
        Jobs.bump(c, Counters.SchemaFailure)
        Jobs.bump(c, Counters.Rejected)
        c.write(new Text("!" + Js.sha(line)), new Text("X\t" + e + "\u0001" + line))

object TeamKeys:
  private val Sep           = "\u0001"
  def pad(pos: Int): String =
    val s = pos.toString
    "0" * (10 - s.length) + s
  def workKey(w: WorkRecord, json: String): String       = w.workId.value + Sep + "A" + Js.sha(json)
  def mentionKey(m: AuthorMention, json: String): String =
    m.workId.value + Sep + "B" + pad(m.position) + Js.sha(json)

final class TeamWorkMapper extends TeamMapperBase("W"):
  protected def keyOf(json: String): Either[String, String] =
    Wire.read[WorkRecord](json).left.map(_.head.message).map(TeamKeys.workKey(_, json))
final class TeamMentionMapper extends TeamMapperBase("M"):
  protected def keyOf(json: String): Either[String, String] =
    Wire.read[AuthorMention](json).left.map(_.head.message).map(TeamKeys.mentionKey(_, json))

/** Groups the secondary-sort keys of job 3 by work ID (the part before the separator). */
final class WorkGroupingComparator extends WritableComparator(classOf[Text], true):
  private def work(s: String): String = s.takeWhile(_ != '\u0001')
  override def compare(a: WritableComparable[?], b: WritableComparable[?]): Int =
    IdOrder.compare(work(a.toString), work(b.toString))

final class TeamReducer extends Reducer[Text, Text, NullWritable, Text]:
  type Ctx = Reducer[Text, Text, NullWritable, Text]#Context
  private var mos: MultipleOutputs[NullWritable, Text] = scala.compiletime.uninitialized
  private var p: RunParams                             = scala.compiletime.uninitialized
  private var part                                     = 0
  private var maxTeam                                  = 0L
  private var maxPairs                                 = 0L

  override def setup(c: Ctx): Unit =
    mos = new MultipleOutputs[NullWritable, Text](c)
    p = RunParams.read(c.getConfiguration)
    part = c.getTaskAttemptID.getTaskID.getId

  override def cleanup(c: Ctx): Unit =
    Jobs.gauge(c, Counters.MaxTeamSize, part, maxTeam)
    Jobs.gauge(c, Counters.MaxPairExpansion, part, maxPairs)
    mos.close()

  /** Writes a reject; `count` is false for rejects the mapper already counted. */
  private def reject(
      c: Ctx,
      base: Provenance,
      reason: RejectReason,
      detail: String,
      locator: String,
      raw: String,
      count: Boolean = true
  ): Unit =
    if count then Jobs.bump(c, Counters.Rejected)
    val r = Make.reject(
      p,
      Prov.derive(base, p, TeamBuilder.Job, "rejects"),
      TeamBuilder.Job,
      reason,
      detail,
      locator,
      raw,
      Js.sha(raw)
    )
    Jobs.write(mos, "reject", Wire.write(r))

  override def reduce(key: Text, values: java.lang.Iterable[Text], c: Ctx): Unit =
    val it = values.iterator()
    if key.toString.startsWith("!") then
      // a bad input line, seen once per identical copy: written once, the rest are duplicates
      var first = true
      while it.hasNext do
        val v = it.next().toString
        if first then
          first = false
          val body = v.substring(2)
          val i    = body.indexOf('\u0001')
          val raw  = body.substring(i + 1)
          // the dataset is read from the record's own provenance when it has one
          val base = Prov.forRecord(p, DatasetOf.of(raw), TeamBuilder.Job, "rejects")
          reject(
            c,
            base,
            RejectReason.SchemaFailure,
            body.substring(0, i),
            "teams-and-pairs:input",
            raw,
            count = false
          )
        else Jobs.bump(c, Counters.Duplicate)
    else
      var work: Option[WorkRecord] = None
      var workJson                 = ""
      val buf                      = scala.collection.mutable.ArrayBuffer.empty[AuthorMention]
      var over: OversizeTeam       = null
      var lastPos                  = -1
      var lastJson                 = ""
      var orphans                  = 0L
      val limit                    = p.settings.teamMaxSize

      def emitOver(m: AuthorMention): Unit =
        val (ap, ctx) = over.add(m)
        Jobs.write(mos, "authorPaper", Wire.write(ap))
        Jobs.write(mos, "mentionContext", write(ctx))

      while it.hasNext do
        val v    = it.next().toString
        val body = v.substring(2)
        if v.charAt(0) == 'W' then
          if work.isEmpty then
            Wire.read[WorkRecord](body).foreach { w =>
              work = Some(w)
              workJson = body
            }
          else if body == workJson then Jobs.bump(c, Counters.Duplicate)
          else Jobs.bump(c, Counters.Conflict)
        else
          Wire.read[AuthorMention](body).foreach { m =>
            if m.position == lastPos then
              Jobs.bump(c, if body == lastJson then Counters.Duplicate else Counters.Conflict)
            else
              lastPos = m.position
              lastJson = body
              work match
                case None =>
                  orphans += 1
                  reject(
                    c,
                    m.provenance,
                    RejectReason.MissingRequiredField,
                    s"mention has no work ${m.workId.value}",
                    key.toString.takeWhile(_ != '\u0001'),
                    body
                  )
                case Some(w) =>
                  if over != null then emitOver(m)
                  else
                    buf += m
                    if buf.size > limit then
                      over = new OversizeTeam(w, p)
                      buf.foreach(emitOver)
                      buf.clear()
          }
      Jobs.bump(c, Counters.OrphanMention, orphans)
      work.foreach { w =>
        if over != null then
          Jobs.write(mos, "team", Wire.write(over.team))
          Jobs.bump(c, Counters.Duplicate, over.duplicateIds.toLong)
          Jobs.bump(c, Counters.OversizeTeam)
          maxTeam = math.max(maxTeam, over.size.toLong)
          Jobs.write(
            mos,
            "reports",
            ujson.write(
              ujson.Obj(
                "report"          -> ujson.Str("oversize_team"),
                "workId"          -> ujson.Str(w.workId.value),
                "teamSize"        -> ujson.Num(over.size.toDouble),
                "limit"           -> ujson.Num(limit.toDouble),
                "pairsNotEmitted" -> ujson.Num((over.size.toLong * (over.size - 1) / 2).toDouble)
              )
            )
          )
        else if buf.isEmpty then Jobs.bump(c, Counters.NoAuthorWork)
        else
          val r = TeamBuilder.build(w, buf.toList, p)
          r.team.foreach(t => Jobs.write(mos, "team", Wire.write(t)))
          r.authorPapers.foreach(a => Jobs.write(mos, "authorPaper", Wire.write(a)))
          r.pairs.foreach(a => Jobs.write(mos, "pair", Wire.write(a)))
          r.contexts.foreach(x => Jobs.write(mos, "mentionContext", write(x)))
          Jobs.bump(c, Counters.EmittedPair, r.pairs.size.toLong)
          Jobs.bump(c, Counters.Duplicate, r.duplicateIds.toLong)
          Jobs.bump(c, Counters.SelfPairSkipped, r.selfPairs.toLong)
          maxTeam = math.max(maxTeam, r.size.toLong)
          maxPairs = math.max(maxPairs, r.pairs.size.toLong)
      }

object TeamsJob:
  def build(conf: Configuration, p: RunParams, workDir: Path, mentionDir: Path, out: Path): Job =
    val job = Jobs.newJob(conf, TeamBuilder.Job, p, out)
    job.setJarByClass(classOf[TeamReducer])
    job.setReducerClass(classOf[TeamReducer])
    job.setGroupingComparatorClass(classOf[WorkGroupingComparator])
    MultipleInputs.addInputPath(job, workDir, classOf[TextInputFormat], classOf[TeamWorkMapper])
    MultipleInputs.addInputPath(
      job,
      mentionDir,
      classOf[TextInputFormat],
      classOf[TeamMentionMapper]
    )
    job
