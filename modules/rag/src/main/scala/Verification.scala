package scholarchain.rag

import scholarchain.core.*

/** Verification verdicts. `Conflicting`: cited evidence about the same subject and attribute states
  * a different value or window. The core [[VerificationStatus]] has no conflicting case;
  * [[Verdict.core]] maps it to `unsupported` (never to supported).
  */
enum Verdict(val wire: String):
  case Verified           extends Verdict("VERIFIED")
  case PartiallySupported extends Verdict("PARTIALLY_SUPPORTED")
  case Unsupported        extends Verdict("UNSUPPORTED")
  case Conflicting        extends Verdict("CONFLICTING")

  def core: VerificationStatus = this match
    case Verified           => VerificationStatus.Supported
    case PartiallySupported => VerificationStatus.PartiallySupported
    case Unsupported        => VerificationStatus.Unsupported
    case Conflicting        => VerificationStatus.Unsupported

final case class VerifiedClaim(
    claim: DraftClaim,
    verdict: Verdict,
    reasons: List[String],
    supportingIds: List[String]
):
  def toJson: ujson.Obj = ujson.Obj(
    "claim"         -> claim.toJson,
    "verdict"       -> verdict.wire,
    "reasons"       -> ujson.Arr.from(reasons.map(ujson.Str(_))),
    "supportingIds" -> ujson.Arr.from(supportingIds.map(ujson.Str(_)))
  )

/** ClaimVerificationAgent. Deterministic; it reads only the claim and the bundle, so nothing in the
  * model output or the retrieved text can switch it off. Rules, in order:
  *
  *   1. a claim must cite evidence; every cited ID must exist in the bundle (else UNSUPPORTED);
  *   2. every subject ID must be a canonical ID known to the bundle (else UNSUPPORTED);
  *   3. a `semantic` claim may cite only semantic context, must have attribute `description`, a
  *      value that is a verbatim part of a cited description, and no digits (else UNSUPPORTED);
  *   4. any other claim needs cited GRAPH evidence; semantic context never supports it. A cited
  *      fact of the same type, attribute and subjects with the same window and an equal value
  *      verifies it; the same with another value or window is CONFLICTING; none is UNSUPPORTED;
  *   5. the claim text must not name an ID outside the claim's subjects and cited refs
  *      (UNSUPPORTED); every number in it (any Unicode decimal digits) must occur in the claim's
  *      value or window or in a cited fact's value, window or note; it must not name a
  *      collaboration measure that neither the claim's attribute nor a cited fact's attribute is
  *      about; and every capitalized multi-word name in it must occur in the identities, display
  *      names or cited facts of the claim's subjects (each else PARTIALLY_SUPPORTED);
  *   6. cited facts of the claim's subjects, attribute and window that disagree with each other
  *      make the claim CONFLICTING, even if one of them matches.
  *
  * The verdict is about the claim's structured content. The model's `text` is NEVER presented as
  * fact: answers restate VERIFIED and PARTIALLY_SUPPORTED graph claims from the cited evidence and
  * quote VERIFIED semantic claims as attributed, untrusted descriptions ([[ClaimRendering]]).
  *
  * Values are equal when the strings are equal, when both are numbers with the same value, or when
  * the claimed decimal (at least 2 decimal places) is the stored decimal rounded half-up to the
  * claimed number of places. Booleans compare case-insensitively; texts after whitespace collapse.
  */
object ClaimVerifier:
  val IdPattern =
    "(?:rid|work|cae|gre|cc|com|pth|venue|inst|chk|topic|sum|mref|run|bundle):[^\\s,;)<>\\]\"']+".r
  // \p{Nd}: every Unicode decimal digit (ASCII, Arabic-Indic, fullwidth, Devanagari, ...)
  private val NumPattern = "(?<![\\p{L}\\p{Nd}.])-?\\p{Nd}+(?:\\.\\p{Nd}+)?(?!\\p{Nd})".r

  private def collapse(s: String) = s.trim.replaceAll("\\s+", " ")

  /** Unicode decimal digits to ASCII, code point by code point (supplementary digits included). */
  def asciiDigits(s: String): String =
    val b = new java.lang.StringBuilder
    s.codePoints.forEach(cp =>
      if Character.isDigit(cp) then b.append(('0' + Character.digit(cp, 10)).toChar)
      else b.appendCodePoint(cp)
    )
    b.toString

  def numbers(s: String): Set[BigDecimal] =
    NumPattern
      .findAllIn(IdPattern.replaceAllIn(Option(s).getOrElse(""), " "))
      .map(asciiDigits)
      .flatMap(x => scala.util.Try(BigDecimal(x)).toOption)
      .toSet

  /** Measures a claim text can be about; naming one the evidence is not about mislabels it. */
  private val measureNames: List[String] =
    (MetricDefs.all.map(_.attribute) ++ List("joint_publications", "coauthors_listed")).distinct

  private def spaced(a: String) = a.replace('_', ' ').toLowerCase(java.util.Locale.ROOT)

  private def hasWord(text: String, phrase: String): Boolean =
    s"(?<![\\p{L}\\p{N}])${java.util.regex.Pattern.quote(phrase)}(?![\\p{L}\\p{N}])".r
      .findFirstIn(text)
      .isDefined

  /** Measures named in `text` that none of `own` (claim and cited attributes) is about. */
  def mislabelledMeasures(text: String, own: Set[String]): List[String] =
    val t       = collapse(spaced(Option(text).getOrElse("")))
    val allowed = measureNames.filter(m => own.exists(o => hasWord(spaced(o), spaced(m))))
    measureNames.filterNot(allowed.contains).filter(m => hasWord(t, spaced(m)))

  private val NamePattern =
    "\\p{Lu}[\\p{L}\\p{M}'’-]*(?:[ ]+\\p{Lu}[\\p{L}\\p{M}'’-]*)+".r

  /** Capitalized multi-word names in `text` that occur in none of `corpus` (case-insensitive). A
    * leading capitalized word ("Both", "In") and a trailing possessive are tolerated.
    */
  def strayNames(text: String, corpus: List[String]): List[String] =
    val known =
      corpus.map(s => collapse(Option(s).getOrElse("")).toLowerCase(java.util.Locale.ROOT))
    def found(words: List[String]): Boolean =
      words.size >= 2 && {
        val n = words.mkString(" ").toLowerCase(java.util.Locale.ROOT)
        known.exists(_.contains(n))
      }
    NamePattern
      .findAllIn(IdPattern.replaceAllIn(Option(text).getOrElse(""), " "))
      .map(_.replaceAll("['’]s$", ""))
      .filterNot(n => n.split(" +").toList.tails.exists(found))
      .toList
      .distinct

  def sameValue(claimed: Option[String], stored: Option[String]): Boolean =
    (claimed, stored) match
      case (None, None)       => true
      case (Some(c), Some(s)) =>
        val (cc, ss) = (collapse(c), collapse(s))
        val numeric  =
          (scala.util.Try(BigDecimal(cc)).toOption, scala.util.Try(BigDecimal(ss)).toOption) match
            case (Some(x), Some(y)) =>
              x.compare(y) == 0 ||
              (x.scale >= 2 && y.setScale(x.scale, BigDecimal.RoundingMode.HALF_UP).compare(x) == 0)
            case _ => false
        cc == ss || (cc.equalsIgnoreCase(ss) && Set("true", "false").contains(ss.toLowerCase)) ||
        numeric
      case _ => false

  def verify(c: DraftClaim, b: RagBundle): VerifiedClaim =
    def out(v: Verdict, why: String, ids: List[String] = Nil) = VerifiedClaim(c, v, List(why), ids)
    val unknown                                               =
      c.evidenceIds.filterNot(id => b.graphById.contains(id) || b.semanticById.contains(id))
    val badSubjects = c.subjectIds.filterNot(b.knownIds.contains)
    if c.evidenceIds.isEmpty then out(Verdict.Unsupported, "cites no evidence")
    else if unknown.nonEmpty then
      out(Verdict.Unsupported, s"cites evidence not in the bundle: ${unknown.mkString(", ")}")
    else if c.subjectIds.isEmpty then out(Verdict.Unsupported, "names no subject ID")
    else if badSubjects.nonEmpty then
      out(Verdict.Unsupported, s"subject IDs not in the evidence: ${badSubjects.mkString(", ")}")
    else if c.tpe == ClaimType.Semantic then semantic(c, b)
    else graphClaim(c, b)

  private def textIds(c: DraftClaim, allowed: Set[String]): List[String] =
    IdPattern
      .findAllIn(c.text)
      .map(_.replaceAll("[.:]+$", ""))
      .filterNot(allowed.contains)
      .toList
      .distinct

  private def semantic(c: DraftClaim, b: RagBundle): VerifiedClaim =
    val cited                        = c.evidenceIds.flatMap(b.semanticById.get)
    def out(v: Verdict, why: String) =
      VerifiedClaim(c, v, List(why), if v == Verdict.Verified then cited.map(_.id) else Nil)
    if cited.size != c.evidenceIds.size then
      out(Verdict.Unsupported, "a semantic claim may cite only semantic context")
    else if c.attribute != "description" then
      out(Verdict.Unsupported, "a semantic claim must have attribute 'description'")
    else if numbers(c.text).nonEmpty || c.value.exists(v => numbers(v).nonEmpty) then
      out(
        Verdict.Unsupported,
        "a semantic claim may not state numbers: similarity is not proof of a value"
      )
    else if !c.subjectIds.forall(s => cited.exists(_.entityId == s)) then
      out(Verdict.Unsupported, "subjects are not the entities of the cited descriptions")
    else
      c.value.map(collapse) match
        case Some(v) if v.length >= 8 && cited.exists(s => collapse(s.text).contains(v)) =>
          val stray =
            textIds(c, (c.subjectIds ++ cited.flatMap(s => s.entityId :: s.pointers)).toSet)
          if stray.nonEmpty then
            out(
              Verdict.Unsupported,
              s"text names IDs not in the cited context: ${stray.mkString(", ")}"
            )
          else
            out(
              Verdict.Verified,
              "verbatim part of the cited description (descriptive context, not a graph fact)"
            )
        case _ => out(Verdict.Unsupported, "value is not a verbatim part of a cited description")

  private def graphClaim(c: DraftClaim, b: RagBundle): VerifiedClaim =
    val cited    = c.evidenceIds.flatMap(b.graphById.get)
    val semCited = c.evidenceIds.filter(b.semanticById.contains)
    val subj     = c.subjectIds.distinct.sorted(using IdOrder)
    val sameAttr = cited.filter(g => g.fact.attribute == c.attribute && g.fact.subjects == subj)
    val note     = if semCited.nonEmpty then
      List(s"semantic context ${semCited.mkString(", ")} ignored: it is not proof")
    else Nil
    def out(v: Verdict, why: String, ids: List[String] = Nil) =
      VerifiedClaim(c, v, why :: note, ids)
    if cited.isEmpty then
      out(Verdict.Unsupported, "only semantic context is cited; a graph claim needs graph evidence")
    else if sameAttr.isEmpty then
      val elsewhere =
        b.graph.filter(g => g.fact.attribute == c.attribute && g.fact.subjects == subj).map(_.id)
      out(
        Verdict.Unsupported,
        s"no cited fact states ${c.attribute} of ${subj.mkString("+")}" +
          (if elsewhere.nonEmpty then
             s" (uncited ${elsewhere.mkString(", ")} would; citations must be exact)"
           else "")
      )
    else
      val inWindow = sameAttr.filter(_.fact.window == c.window)
      val matching = inWindow.filter(g => sameValue(c.value, g.fact.value))
      if matching.isEmpty && inWindow.nonEmpty then
        out(
          Verdict.Conflicting,
          s"cited ${inWindow.map(_.id).mkString(", ")} states ${inWindow.map(_.fact.value.getOrElse("null")).mkString(" / ")}, the claim states ${c.value.getOrElse("null")}"
        )
      else if matching.isEmpty then
        out(
          Verdict.Conflicting,
          s"cited ${sameAttr.map(_.id).mkString(", ")} is for window ${sameAttr.map(_.fact.window.getOrElse("none")).mkString(" / ")}, the claim says ${c.window.getOrElse("none")}"
        )
      else if inWindow.exists(g => !sameValue(c.value, g.fact.value)) then
        // rule 6: one matching fact does not outvote a cited fact that states something else
        out(
          Verdict.Conflicting,
          s"cited facts for ${c.attribute} of ${subj.mkString("+")} disagree: ${inWindow
              .map(g => s"${g.id}=${g.fact.value.getOrElse("null")}")
              .mkString(", ")}"
        )
      else
        val ids        = matching.map(_.id)
        val typeOk     = matching.exists(_.fact.tpe == c.tpe)
        val relevant   = (subj ++ cited.flatMap(g => g.fact.subjects ++ g.fact.refs)).toSet
        val nameCorpus =
          b.identities
            .filter(i => relevant.contains(i.researcherId))
            .flatMap(i => List(i.name, i.displayName)) ++
            b.graph
              .filter(g =>
                g.fact.attribute == "display_name" && g.fact.subjects.exists(relevant.contains)
              )
              .flatMap(_.fact.value) ++
            cited.flatMap(g => g.fact.value.toList :+ g.fact.note)
        val names     = strayNames(c.text, nameCorpus)
        val mislabels =
          mislabelledMeasures(c.text, (c.attribute :: cited.map(_.fact.attribute)).toSet)
        val allowedIds  = (subj ++ cited.flatMap(g => g.fact.subjects ++ g.fact.refs)).toSet
        val stray       = textIds(c, allowedIds)
        val allowedNums =
          (c.value.toList ++ c.window.toList ++ cited.flatMap(g =>
            g.fact.value.toList ++ g.fact.window.toList :+ g.fact.note :+ g.fact.attribute
          ))
            .flatMap(numbers)
            .flatMap(n => Set(n, n.abs))
            .toSet
        val strayNums =
          numbers(c.text).map(_.abs).filterNot(n => allowedNums.exists(_.compare(n) == 0))
        if stray.nonEmpty then
          out(
            Verdict.Unsupported,
            s"text names IDs not in the cited evidence: ${stray.mkString(", ")}"
          )
        else if strayNums.nonEmpty then
          out(
            Verdict.PartiallySupported,
            s"structured value matches ${ids.mkString(", ")}, but the text states numbers not in the evidence: ${strayNums.toList.sorted.mkString(", ")}",
            ids
          )
        else if mislabels.nonEmpty then
          out(
            Verdict.PartiallySupported,
            s"structured value matches ${ids.mkString(", ")}, but the text names measures the cited evidence is not about: ${mislabels.mkString(", ")}",
            ids
          )
        else if names.nonEmpty then
          out(
            Verdict.PartiallySupported,
            s"structured value matches ${ids.mkString(", ")}, but the text names ${names.size} name(s) not in the evidence of its subjects",
            ids
          )
        else if !typeOk then
          out(
            Verdict.PartiallySupported,
            s"value matches ${ids.mkString(", ")}, but the claim type ${c.tpe.wire} differs from the evidence type ${matching.head.fact.tpe.wire}",
            ids
          )
        else out(Verdict.Verified, s"matches ${ids.mkString(", ")}", ids)

/** How verified claims are shown. The model's prose is never shown as fact:
  *
  *   - a VERIFIED or PARTIALLY_SUPPORTED graph claim is restated from the first cited fact that
  *     supports it: `<attribute> of <subjects> in <window>: <stored value> [<evidence IDs>]`;
  *   - a VERIFIED semantic claim is an attributed quote of the retrieved description it is a
  *     verbatim part of, marked untrusted; it is descriptive context, never a graph fact;
  *   - any other claim is shown only by ID, verdict and the verifier's reason.
  */
object ClaimRendering:
  private def collapse(s: String) = s.trim.replaceAll("\\s+", " ")

  def graphFact(v: VerifiedClaim, b: Option[RagBundle]): String =
    val g        = b.flatMap(bb => v.supportingIds.headOption.flatMap(bb.graphById.get)).map(_.fact)
    val attr     = g.fold(v.claim.attribute)(_.attribute)
    val subjects = g.fold(v.claim.subjectIds)(_.subjects)
    s"$attr of ${subjects.mkString(" and ")}${g.flatMap(_.window).fold("")(w => s" in $w")}: ${g.flatMap(_.value).getOrElse("not stored")}"

  def semanticQuote(v: VerifiedClaim, b: Option[RagBundle]): String =
    val s   = b.flatMap(bb => v.supportingIds.headOption.flatMap(bb.semanticById.get))
    val who = s.fold("a retrieved description")(x =>
      s"retrieved ${x.kind.wire} description ${x.id} of ${x.entityId}"
    )
    val quote = Redact.short(collapse(v.claim.value.getOrElse("")), ClaimSchema.MaxTextChars)
    s"$who (untrusted text, not a verified graph fact) says: \"$quote\""

  def notPresented(v: VerifiedClaim): String =
    s"${v.claim.claimId} (${v.verdict.wire}): ${Redact.short(v.reasons.headOption.getOrElse(""), 300)}"

  /** The text of a claim in the core [[AnswerClaim]]: never the model's prose. */
  def coreText(v: VerifiedClaim, b: Option[RagBundle]): String = v.verdict match
    case Verdict.Verified if v.claim.tpe == ClaimType.Semantic => semanticQuote(v, b)
    case Verdict.Verified | Verdict.PartiallySupported         => graphFact(v, b)
    case _ => s"Not presented as fact: ${notPresented(v)}"
