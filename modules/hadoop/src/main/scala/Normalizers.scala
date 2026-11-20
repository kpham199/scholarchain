package scholarchain.hadoop

import java.io.StringReader
import javax.xml.stream.{XMLInputFactory, XMLStreamConstants as X}
import scholarchain.core.*
import scholarchain.core.Ids.*
import scholarchain.core.Validation.*
import upickle.default.*

/** One serialized output record of a normalizer: output kind, record id (the first `\u0001` segment
  * is the partition key), and the JSON line.
  */
final case class Emit(kind: String, id: String, json: String)

/** A normalizer rejected its input record. */
final case class Rej(reason: RejectReason, detail: String)

/** Result of normalizing one input record. `notes` are counter names to increment (for example
  * `editor_ignored`). `nonWork` marks records that are valid but not works (dblp `www`).
  */
final case class Normalized(emits: List[Emit], notes: List[String] = Nil, nonWork: Boolean = false)

/** Per-record context. `inputFile` is the base name of the input file. */
final case class NormCtx(p: RunParams, datasetId: String, inputFile: String):
  val job                                                                    = "ingest-normalize"
  def prov(kind: String, extra: Map[String, String] = Map.empty): Provenance =
    Prov.forRecord(p, datasetId, job, kind, Map("inputFile" -> inputFile) ++ extra)

trait Normalizer:
  def datasetId: String
  def normalize(raw: String, ctx: NormCtx): Either[Rej, Normalized]

object Normalizer:
  private[hadoop] def fail[A](r: RejectReason, d: String): Either[Rej, A] = Left(Rej(r, d))

  /** Validate and serialize; a contract failure is a `schema_failure` reject. */
  def rec[A: Validator: Writer](kind: String, id: String, a: A): Either[Rej, Emit] =
    Make.emit(a) match
      case Right(j) => Right(Emit(kind, id, j))
      case Left(es) =>
        Left(
          Rej(
            RejectReason.SchemaFailure,
            es.take(3).map(e => s"${e.path}: ${e.message}").mkString("; ")
          )
        )

  def collect[A](xs: List[Either[Rej, A]]): Either[Rej, List[A]] =
    xs.foldRight[Either[Rej, List[A]]](Right(Nil))((x, acc) => for a <- x; r <- acc yield a :: r)

  def nonBlank(s: Option[String]): Option[String] = s.map(_.trim).filter(_.nonEmpty)

  def idKey(
      scheme: IdScheme,
      value: String,
      kind: EntityKind,
      ref: String,
      src: SourceType,
      prov: Provenance
  ): Either[Rej, Emit] =
    rec(
      "exactIdKey",
      s"$ref\u0001${scheme.wire}\u0001$value",
      ExactIdKey(ExactIdKey.SchemaVersion, scheme, value, kind, ref, src, prov)
    )

  def mentionRef(w: WorkId, pos: Int): Either[Rej, MentionRef] =
    MentionRef.of(w, pos).left.map(es => Rej(RejectReason.InvalidValue, es.head.message))

/** DBLP. All record types of the DTD are recognised; `www` is a person record and is counted, not
  * emitted. Editors are counted and ignored (no role on [[AuthorMention]]).
  */
object DblpNormalizer extends Normalizer:
  import Normalizer.*
  val datasetId = "dblp"

  def normalize(raw: String, ctx: NormCtx): Either[Rej, Normalized] =
    DblpParser.parse(raw) match
      case Left(msg) => fail(RejectReason.MalformedInput, msg)
      case Right(r)  => fromRecord(r, ctx)

  def fromRecord(r: DblpRecord, ctx: NormCtx): Either[Rej, Normalized] =
    if !DblpParser.RecordTypes.contains(r.recordType) then
      fail(RejectReason.UnsupportedRecordType, s"element ${r.recordType}")
    else if r.recordType == "www" then Right(Normalized(Nil, nonWork = true))
    else
      val prov = (k: String) => ctx.prov(k, Map("recordType" -> r.recordType))
      for
        key <- r.key
          .map(_.trim)
          .filter(_.nonEmpty)
          .toRight(Rej(RejectReason.MissingKey, "record has no key attribute"))
        workId <- WorkId
          .fromDblpKey(key)
          .left
          .map(es => Rej(RejectReason.InvalidValue, s"key: ${es.head.message}"))
        title <- r
          .first("title")
          .toRight(Rej(RejectReason.MissingRequiredField, "title"))
        yearText <- r.first("year").toRight(Rej(RejectReason.MissingRequiredField, "year"))
        year     <- yearText.toIntOption
          .filter(y => y >= 1000 && y <= 9999)
          .toRight(Rej(RejectReason.InvalidValue, s"year: $yearText"))
        authors = r.all("author")
        names <- collect(authors.map { a =>
          val n = a.text.trim.replaceAll("\\s+", " ")
          if n.isEmpty then fail[String](RejectReason.InvalidValue, "blank author name")
          else Right(n)
        })
        ees     = r.all("ee").map(_.text.trim).filter(_.nonEmpty)
        doi     = ees.view.flatMap(Ids.normalizeDoi).headOption
        venueId = VenueIds.fromDblpKey(key).toOption
        venueNm = r.first("journal").orElse(r.first("booktitle"))
        work <- rec(
          "work",
          workId.value,
          WorkRecord(
            WorkRecord.SchemaVersion,
            workId,
            SourceType.Dblp,
            key,
            title,
            year,
            doi,
            venueId,
            prov("work")
          )
        )
        detail <- rec(
          "workDetail",
          workId.value,
          WorkDetail(
            WorkDetail.SchemaVersion,
            workId,
            r.recordType,
            ees,
            r.all("url").map(_.text.trim).filter(_.nonEmpty),
            r.first("pages"),
            venueNm,
            r.first("volume"),
            r.first("number"),
            r.first("crossref"),
            None,
            None,
            r.mdate.map(_.trim).filter(_.nonEmpty),
            prov("workDetail")
          )
        )
        venue <- (venueId, venueNm) match
          case (Some(v), Some(n)) =>
            rec("venue", v, Venue(Venue.SchemaVersion, v, n, Nil, prov("venue"))).map(List(_))
          case _ => Right(Nil)
        mentions <- collect(authors.zip(names).zipWithIndex.map { case ((a, n), pos) =>
          val orcidOk = a.orcid.flatMap(ExternalIds.normalize(IdScheme.Orcid, _))
          for
            ref <- mentionRef(workId, pos)
            m   <- rec(
              "mention",
              ref.value,
              AuthorMention(
                AuthorMention.SchemaVersion,
                workId,
                pos,
                SourceType.Dblp,
                n,
                orcidOk,
                None,
                prov("mention")
              )
            )
            o <- orcidOk match
              case Some(o) =>
                idKey(
                  IdScheme.Orcid,
                  o,
                  EntityKind.Mention,
                  ref.value,
                  SourceType.Dblp,
                  prov("exactIdKey")
                ).map(List(_))
              case None => Right(Nil)
          yield m :: o
        })
        keys <- collect(
          (List((IdScheme.DblpKey, key)) ++ doi.map(IdScheme.Doi -> _).toList ++
            ees.flatMap(e =>
              ExternalIds
                .normalize(IdScheme.Arxiv, e)
                .filter(_ => e.contains("arxiv.org"))
                .map(IdScheme.Arxiv -> _)
            ) ++
            ees.flatMap(e =>
              ExternalIds
                .normalize(IdScheme.SemanticScholar, e)
                .filter(_ => e.contains("semanticscholar.org"))
                .map(IdScheme.SemanticScholar -> _)
            )).distinct
            .map((s, v) =>
              idKey(s, v, EntityKind.Work, workId.value, SourceType.Dblp, prov("exactIdKey"))
            )
        )
      yield
        val badOrcids =
          authors.count(a =>
            a.orcid.isDefined && ExternalIds.normalize(IdScheme.Orcid, a.orcid.get).isEmpty
          )
        val notes = List.fill(r.all("editor").size)(Counters.EditorIgnored) ++
          List.fill(badOrcids)(Counters.OrcidInvalid)
        Normalized(List(work, detail) ++ venue ++ mentions.flatten ++ keys, notes)

/** JSON helpers over ujson. */
private[hadoop] object J:
  def str(v: ujson.Value, k: String): Option[String] = v match
    case o: ujson.Obj =>
      o.value.get(k) match
        case Some(ujson.Str(s)) if s.trim.nonEmpty => Some(s.trim)
        case _                                     => None
    case _ => None
  def obj(v: ujson.Value, k: String): Option[ujson.Obj] = v match
    case o: ujson.Obj =>
      o.value.get(k) match
        case Some(x: ujson.Obj) => Some(x)
        case _                  => None
    case _ => None
  def arr(v: ujson.Value, k: String): List[ujson.Value] = v match
    case o: ujson.Obj =>
      o.value.get(k) match
        case Some(a: ujson.Arr) => a.value.toList
        case _                  => Nil
    case _ => Nil
  def int(v: ujson.Value, k: String): Option[Int] = v match
    case o: ujson.Obj =>
      o.value.get(k) match
        case Some(ujson.Num(d)) if d == d.toInt.toDouble => Some(d.toInt)
        case _                                           => None
    case _ => None
  def dbl(v: ujson.Value, k: String): Option[Double] = v match
    case o: ujson.Obj =>
      o.value.get(k) match
        case Some(ujson.Num(d)) => Some(d)
        case _                  => None
    case _ => None
  def strs(v: ujson.Value, k: String): List[String] =
    arr(v, k).collect { case ujson.Str(s) if s.trim.nonEmpty => s.trim }

  def parse(raw: String): Either[Rej, ujson.Obj] =
    try
      ujson.read(raw) match
        case o: ujson.Obj => Right(o)
        case _            => Left(Rej(RejectReason.MalformedInput, "json value is not an object"))
    catch
      case scala.util.control.NonFatal(e) =>
        Left(Rej(RejectReason.MalformedInput, s"json: ${e.getMessage.takeWhile(_ != '\n')}"))

/** OpenAlex works (API envelope element or snapshot line). Topics are read from a `topics` array
  * when present (the committed samples carry none).
  */
object OpenAlexNormalizer extends Normalizer:
  import Normalizer.*
  val datasetId = "openalex"

  private def instId(i: ujson.Value): Option[String] =
    J.str(i, "ror")
      .flatMap(ExternalIds.normalize(IdScheme.Ror, _))
      .map("inst:ror:" + _)
      .orElse(
        J.str(i, "id")
          .flatMap(ExternalIds.normalize(IdScheme.OpenAlexInstitution, _))
          .map("inst:openalex:" + _)
      )

  def normalize(raw: String, ctx: NormCtx): Either[Rej, Normalized] =
    for
      w      <- J.parse(raw)
      idRaw  <- J.str(w, "id").toRight(Rej(RejectReason.MissingKey, "id"))
      workId <- WorkId
        .fromOpenAlex(idRaw)
        .left
        .map(es => Rej(RejectReason.InvalidValue, s"id: ${es.head.message}"))
      title <- J.str(w, "title").toRight(Rej(RejectReason.MissingRequiredField, "title"))
      year  <- J
        .int(w, "publication_year")
        .toRight(Rej(RejectReason.MissingRequiredField, "publication_year"))
        .filterOrElse(
          y => y >= 1000 && y <= 9999,
          Rej(RejectReason.InvalidValue, "publication_year")
        )
      doi     = J.str(w, "doi").flatMap(Ids.normalizeDoi)
      srcObj  = J.obj(w, "primary_location").flatMap(J.obj(_, "source"))
      srcId   = srcObj.flatMap(J.str(_, "id")).flatMap(VenueIds.fromOpenAlexSource(_).toOption)
      venueNm = srcObj.flatMap(J.str(_, "display_name"))
      issns   = srcObj.toList
        .flatMap(s => J.strs(s, "issn") ++ J.str(s, "issn_l").toList)
        .flatMap(ExternalIds.normalize(IdScheme.Issn, _))
        .distinct
        .sorted
      prov = (k: String) => ctx.prov(k)
      work <- rec(
        "work",
        workId.value,
        WorkRecord(
          1,
          workId,
          SourceType.OpenAlex,
          workId.value.stripPrefix("work:openalex:"),
          title,
          year,
          doi,
          srcId,
          prov("work")
        )
      )
      detail <- rec(
        "workDetail",
        workId.value,
        WorkDetail(
          1,
          workId,
          J.str(w, "type").getOrElse("unknown"),
          Nil,
          doi.map("https://doi.org/" + _).toList,
          None,
          venueNm,
          None,
          None,
          None,
          J.str(w, "language"),
          J.str(w, "publication_date"),
          None,
          prov("workDetail")
        )
      )
      venue <- (srcId, venueNm) match
        case (Some(v), Some(n)) =>
          rec("venue", v, Venue(Venue.SchemaVersion, v, n, issns, prov("venue"))).map(List(_))
        case _ => Right(Nil)
      venueKeys <- collect(
        srcId.toList.flatMap(v =>
          issns.map(i =>
            idKey(IdScheme.Issn, i, EntityKind.Venue, v, SourceType.OpenAlex, prov("exactIdKey"))
          )
        )
      )
      authorships = J.arr(w, "authorships")
      parts <- collect(authorships.zipWithIndex.map { (a, pos) =>
        val au    = J.obj(a, "author")
        val name  = J.str(a, "raw_author_name").orElse(au.flatMap(J.str(_, "display_name")))
        val orcid = au
          .flatMap(J.str(_, "orcid"))
          .orElse(J.str(a, "raw_orcid"))
          .flatMap(ExternalIds.normalize(IdScheme.Orcid, _))
        val affil = nonBlank(Some(J.strs(a, "raw_affiliation_strings").mkString("; ")))
        val insts = J.arr(a, "institutions")
        for
          n   <- name.toRight(Rej(RejectReason.InvalidValue, s"authorship $pos has no name"))
          ref <- mentionRef(workId, pos)
          m   <- rec(
            "mention",
            ref.value,
            AuthorMention(
              AuthorMention.SchemaVersion,
              workId,
              pos,
              SourceType.OpenAlex,
              n,
              orcid,
              affil,
              prov("mention")
            )
          )
          ak <- collect(
            au.flatMap(J.str(_, "id"))
              .flatMap(ExternalIds.normalize(IdScheme.OpenAlexAuthor, _))
              .toList
              .map(v =>
                idKey(
                  IdScheme.OpenAlexAuthor,
                  v,
                  EntityKind.Mention,
                  ref.value,
                  SourceType.OpenAlex,
                  prov("exactIdKey")
                )
              )
          )
          ok <- collect(
            orcid.toList.map(v =>
              idKey(
                IdScheme.Orcid,
                v,
                EntityKind.Mention,
                ref.value,
                SourceType.OpenAlex,
                prov("exactIdKey")
              )
            )
          )
          ins <- collect(insts.flatMap { i =>
            for
              id   <- instId(i)
              name <- J.str(i, "display_name")
            yield
              for
                inst <- rec(
                  "institution",
                  id,
                  Institution(
                    1,
                    id,
                    name,
                    J.str(i, "ror").flatMap(ExternalIds.normalize(IdScheme.Ror, _)).map("ror:" + _),
                    prov("institution")
                  )
                )
                link <- rec(
                  "link",
                  s"${ref.value}\u0001${LinkType.MentionInstitution.wire}\u0001$id",
                  EnrichmentLink(
                    1,
                    LinkType.MentionInstitution,
                    ref.value,
                    id,
                    None,
                    SourceType.OpenAlex,
                    prov("link")
                  )
                )
                oi <- collect(
                  J.str(i, "id")
                    .flatMap(ExternalIds.normalize(IdScheme.OpenAlexInstitution, _))
                    .toList
                    .map(v =>
                      idKey(
                        IdScheme.OpenAlexInstitution,
                        v,
                        EntityKind.Institution,
                        id,
                        SourceType.OpenAlex,
                        prov("exactIdKey")
                      )
                    )
                )
                ri <- collect(
                  J.str(i, "ror")
                    .flatMap(ExternalIds.normalize(IdScheme.Ror, _))
                    .toList
                    .map(v =>
                      idKey(
                        IdScheme.Ror,
                        v,
                        EntityKind.Institution,
                        id,
                        SourceType.OpenAlex,
                        prov("exactIdKey")
                      )
                    )
                )
              yield List(inst, link) ++ oi ++ ri
          })
        yield List(m) ++ ak ++ ok ++ ins.flatten
      })
      topics <- collect(J.arr(w, "topics").flatMap { t =>
        for
          tid <- J.str(t, "id").map(_.stripPrefix("https://openalex.org/"))
          lab <- J.str(t, "display_name")
        yield
          val id = "topic:openalex:" + tid
          for
            tp <- rec("topic", id, Topic(Topic.SchemaVersion, id, lab, prov("topic")))
            lk <- rec(
              "link",
              s"${workId.value}\u0001${LinkType.WorkTopic.wire}\u0001$id",
              EnrichmentLink(
                1,
                LinkType.WorkTopic,
                workId.value,
                id,
                J.dbl(t, "score").filter(s => s >= 0 && s <= 1),
                SourceType.OpenAlex,
                prov("link")
              )
            )
          yield List(tp, lk)
      })
      keys <- collect(
        (List(IdScheme.OpenAlexWork -> workId.value.stripPrefix("work:openalex:")) ++
          doi.map(IdScheme.Doi -> _).toList ++
          J.obj(w, "ids")
            .flatMap(J.str(_, "mag"))
            .flatMap(ExternalIds.normalize(IdScheme.Mag, _))
            .map(IdScheme.Mag -> _)
            .toList).distinct
          .map((s, v) =>
            idKey(s, v, EntityKind.Work, workId.value, SourceType.OpenAlex, prov("exactIdKey"))
          )
      )
    yield Normalized(
      List(work, detail) ++ venue ++ venueKeys ++ parts.flatten ++ topics.flatten ++ keys
    )

/** Crossref works (API envelope element). `subject` becomes topics when present. */
object CrossrefNormalizer extends Normalizer:
  import Normalizer.*
  val datasetId = "crossref"

  def normalize(raw: String, ctx: NormCtx): Either[Rej, Normalized] =
    for
      w      <- J.parse(raw)
      doiRaw <- J.str(w, "DOI").toRight(Rej(RejectReason.MissingKey, "DOI"))
      doi    <- Ids.normalizeDoi(doiRaw).toRight(Rej(RejectReason.InvalidValue, s"DOI: $doiRaw"))
      workId <- WorkId.fromDoi(doi).left.map(es => Rej(RejectReason.InvalidValue, es.head.message))
      title  <- J
        .strs(w, "title")
        .headOption
        .toRight(Rej(RejectReason.MissingRequiredField, "title"))
      dp = J
        .obj(w, "issued")
        .map(i => J.arr(i, "date-parts"))
        .getOrElse(Nil)
        .headOption
        .collect { case a: ujson.Arr => a.value.toList }
        .getOrElse(Nil)
      year <- dp.headOption
        .collect { case ujson.Num(d) if d == d.toInt.toDouble => d.toInt }
        .toRight(Rej(RejectReason.MissingRequiredField, "issued.date-parts year"))
        .filterOrElse(y => y >= 1000 && y <= 9999, Rej(RejectReason.InvalidValue, "issued year"))
      date = dp
        .collect { case ujson.Num(d) => d.toInt }
        .zipWithIndex
        .map { (v, i) =>
          String.format(java.util.Locale.ROOT, if i == 0 then "%04d" else "%02d", Int.box(v))
        }
        .mkString("-")
      container = J.strs(w, "container-title").headOption
      issns     = J.strs(w, "ISSN").flatMap(ExternalIds.normalize(IdScheme.Issn, _)).distinct.sorted
      venueId   = issns.headOption
        .flatMap(i => VenueIds.fromIssn(i).toOption)
        .orElse(container.flatMap(VenueIds.fromContainerTitle(_).toOption))
      prov = (k: String) => ctx.prov(k)
      work <- rec(
        "work",
        workId.value,
        WorkRecord(
          1,
          workId,
          SourceType.Crossref,
          doi,
          title,
          year,
          Some(doi),
          venueId,
          prov("work")
        )
      )
      detail <- rec(
        "workDetail",
        workId.value,
        WorkDetail(
          1,
          workId,
          J.str(w, "type").getOrElse("unknown"),
          Nil,
          J.str(w, "URL").toList,
          None,
          container,
          None,
          None,
          None,
          None,
          Some(date).filter(_.nonEmpty),
          None,
          prov("workDetail")
        )
      )
      venue <- (venueId, container) match
        case (Some(v), Some(n)) =>
          rec("venue", v, Venue(Venue.SchemaVersion, v, n, issns, prov("venue"))).map(List(_))
        case _ => Right(Nil)
      venueKeys <- collect(
        venueId.toList.flatMap(v =>
          issns.map(i =>
            idKey(IdScheme.Issn, i, EntityKind.Venue, v, SourceType.Crossref, prov("exactIdKey"))
          )
        )
      )
      parts <- collect(J.arr(w, "author").zipWithIndex.map { (a, pos) =>
        val givenName = J.str(a, "given")
        val family    = J.str(a, "family")
        val name      = (givenName.toList ++ family.toList).mkString(" ").trim match
          case "" => J.str(a, "name").getOrElse("")
          case s  => s
        val orcid = J.str(a, "ORCID").flatMap(ExternalIds.normalize(IdScheme.Orcid, _))
        val affil = nonBlank(Some(J.arr(a, "affiliation").flatMap(J.str(_, "name")).mkString("; ")))
        for
          n <- Option(name)
            .filter(_.nonEmpty)
            .toRight(Rej(RejectReason.InvalidValue, s"author $pos has no name"))
          ref <- mentionRef(workId, pos)
          m   <- rec(
            "mention",
            ref.value,
            AuthorMention(
              AuthorMention.SchemaVersion,
              workId,
              pos,
              SourceType.Crossref,
              n,
              orcid,
              affil,
              prov("mention")
            )
          )
          ok <- collect(
            orcid.toList.map(v =>
              idKey(
                IdScheme.Orcid,
                v,
                EntityKind.Mention,
                ref.value,
                SourceType.Crossref,
                prov("exactIdKey")
              )
            )
          )
        yield m :: ok
      })
      topics <- collect(J.strs(w, "subject").distinct.map { s =>
        val id = "topic:sc:" + Hashing.sha256Hex(Names.normalize(s))
        for
          tp <- rec("topic", id, Topic(Topic.SchemaVersion, id, s, prov("topic")))
          lk <- rec(
            "link",
            s"${workId.value}\u0001${LinkType.WorkTopic.wire}\u0001$id",
            EnrichmentLink(
              1,
              LinkType.WorkTopic,
              workId.value,
              id,
              None,
              SourceType.Crossref,
              prov("link")
            )
          )
        yield List(tp, lk)
      })
      key <- idKey(
        IdScheme.Doi,
        doi,
        EntityKind.Work,
        workId.value,
        SourceType.Crossref,
        prov("exactIdKey")
      )
    yield Normalized(
      List(work, detail) ++ venue ++ venueKeys ++ parts.flatten ++ topics.flatten ++ List(key)
    )

/** ORCID record XML (record-3.0 shape; the committed sample is SYNTHETIC and the layout of the real
  * public data file is UNVERIFIED). Names are matched by local name, without namespaces. Emits a
  * [[CanonicalResearcher]] keyed by ORCID iD and DOI keys for works found in external IDs.
  */
object OrcidNormalizer extends Normalizer:
  import Normalizer.*
  val datasetId = "orcid"

  // one factory per thread (factories are not guaranteed thread-safe); no state shared across tasks
  private val factoryTL: ThreadLocal[XMLInputFactory] = ThreadLocal.withInitial(() => newFactory)
  private def factory: XMLInputFactory                = factoryTL.get

  private def newFactory: XMLInputFactory =
    val f = XMLInputFactory.newInstance()
    f.setProperty(XMLInputFactory.SUPPORT_DTD, false)
    f.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false)
    f.setProperty(XMLInputFactory.IS_NAMESPACE_AWARE, false)
    f.setProperty(XMLInputFactory.IS_COALESCING, true)
    f

  /** Text of every element by local name (document order); good enough for flat identity fields. */
  private[hadoop] def texts(raw: String): Either[Rej, List[(String, String)]] =
    try
      val r   = factory.createXMLStreamReader(new StringReader(raw))
      val out = scala.collection.mutable.ListBuffer.empty[(String, String)]
      val sb  = new StringBuilder
      var cur = ""
      try
        while r.hasNext do
          r.next() match
            case X.START_ELEMENT =>
              cur = r.getLocalName.substring(r.getLocalName.lastIndexOf(':') + 1)
              sb.clear()
            case X.CHARACTERS | X.CDATA => sb.append(r.getText)
            case X.END_ELEMENT          =>
              val t = sb.toString.trim
              if t.nonEmpty then out += (cur -> t)
              sb.clear()
              cur = ""
            case _ => ()
      finally r.close()
      Right(out.toList)
    catch
      case scala.util.control.NonFatal(e) =>
        Left(
          Rej(
            RejectReason.MalformedInput,
            s"xml: ${String.valueOf(e.getMessage).takeWhile(_ != '\n')}"
          )
        )

  def normalize(raw: String, ctx: NormCtx): Either[Rej, Normalized] =
    for
      ts      <- texts(raw)
      pathRaw <- ts
        .collectFirst { case ("path", v) => v }
        .toRight(Rej(RejectReason.MissingKey, "orcid-identifier path"))
      orcid <- ExternalIds
        .normalize(IdScheme.Orcid, pathRaw)
        .toRight(Rej(RejectReason.InvalidValue, s"ORCID iD: $pathRaw"))
      rid <- ResearcherId
        .fromOrcid(orcid)
        .left
        .map(es => Rej(RejectReason.InvalidValue, es.head.message))
      givenNm = ts.collectFirst { case ("given-names", v) => v }
      family  = ts.collectFirst { case ("family-name", v) => v }
      credit  = ts.collectFirst { case ("credit-name", v) => v }
      name <- credit
        .orElse(Option((givenNm.toList ++ family.toList).mkString(" ")).filter(_.nonEmpty))
        .toRight(Rej(RejectReason.MissingRequiredField, "name"))
      prov = (k: String) => ctx.prov(k)
      r <- rec(
        "researcher",
        rid.value,
        CanonicalResearcher(
          CanonicalResearcher.SchemaVersion,
          rid,
          name,
          Some(orcid),
          Nil,
          prov("researcher")
        )
      )
      dois = ts.collect { case ("external-id-value", v) => v }.flatMap(Ids.normalizeDoi).distinct
      keys <- collect(dois.flatMap { d =>
        WorkId
          .fromDoi(d)
          .toOption
          .map(w =>
            idKey(IdScheme.Doi, d, EntityKind.Work, w.value, SourceType.Orcid, prov("exactIdKey"))
          )
      })
    yield Normalized(r :: keys)
