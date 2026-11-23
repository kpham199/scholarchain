package scholarchain.rag

import scala.collection.mutable

/** Planner behaviours of the FAKE model. */
enum PlanMode:
  case WellFormed, MalformedOnce, MalformedAlways, RetryableOnce, Fatal, ExtraCypherField,
    ForeignOperation, InventedName, LeakReasoning, Throws

/** Synthesis behaviours of the FAKE model. */
enum SynthMode:
  case WellFormed, MalformedOnce, MalformedAlways, Fabricate, FollowInjection, Unsupported,
    WrongValue, WrongWindow, ExtraNumber, ExtraField, LeakReasoning, Empty, SemanticForGraph,
    RoundedDecimal, TooManyClaims

/** FAKE LLM. NOT A MODEL. Deterministic rules stand in for the planner and synthesis models so that
  * the runtime can be exercised end to end without any model endpoint:
  *
  *   - planner: keyword rules map the question to operations; capitalized word runs (minus a stop
  *     list and the institution) are taken as names; `YYYY-YYYY` as windows;
  *   - synthesis: one claim per primary or supporting graph fact, copying attribute, value and
  *     window exactly, plus one descriptive claim per semantic item (its text up to the first digit
  *     or full stop).
  *
  * Modes inject malformed JSON, fabricated identifiers, obedience to instructions found in
  * retrieved text, unsupported claims, wrong values and windows, extra fields and leaked reasoning.
  * Token counts are reported only when `tokens` is set (fixed fake numbers, never measured).
  */
final class FakeLlm(
    plan: PlanMode = PlanMode.WellFormed,
    synth: SynthMode = SynthMode.WellFormed,
    tokens: Option[(Long, Long)] = None
) extends LlmPort:
  val requests = mutable.ListBuffer.empty[LlmRequest]

  def complete(r: LlmRequest): Either[LlmFailure, LlmResponse] =
    requests += r
    def ok(s: String) = Right(LlmResponse(s, tokens.map(_._1), tokens.map(_._2)))
    r.promptId match
      case "query-planner" =>
        plan match
          case PlanMode.MalformedAlways => ok("{\"operations\": [\"direct_coauthors\"")
          case PlanMode.MalformedOnce if r.attempt == 1 => ok("Sure! Here is the plan: {oops")
          case PlanMode.RetryableOnce if r.attempt == 1 =>
            Left(LlmFailure.Retryable("FAKE throttling"))
          case PlanMode.Fatal  => Left(LlmFailure.Fatal("FAKE access denied"))
          case PlanMode.Throws => throw new RuntimeException("FAKE transport exploded")
          case _               => ok(planJson(r))
      case "answer-synthesis" =>
        synth match
          case SynthMode.MalformedAlways                 => ok("{\"claims\": [ {\"claimId\": ")
          case SynthMode.MalformedOnce if r.attempt == 1 => ok("```json\n{\"claims\": []\n```")
          case _                                         => ok(synthJson(r))
      case other => Left(LlmFailure.Fatal(s"FAKE: unknown prompt $other"))

  // ------------------------------------------------------------------ planner
  private val Stop = Set(
    "Who",
    "Which",
    "What",
    "How",
    "Is",
    "Compare",
    "Rank",
    "Explain",
    "Does",
    "The",
    "Are",
    "Describe"
  )

  def planFor(question: String): ujson.Obj =
    val lq    = question.toLowerCase
    val years = "(?<![\\d-])(\\d{4}-\\d{4})(?![\\d-])".r.findAllIn(question).toList
    val orcid = "\\b\\d{4}-\\d{4}-\\d{4}-\\d{3}[\\dX]\\b".r.findAllIn(question).toList
    val inst  = "affiliated with ([A-Z][\\w ]+?)[?.]".r.findFirstMatchIn(question).map(_.group(1))
    val topic = "work(?:s|ing)? on ([a-z ]+?)[?.]".r.findFirstMatchIn(question).map(_.group(1))
    val names = "\\b([A-Z][a-z]+(?: [A-Z][a-z]+)+)\\b".r
      .findAllIn(question)
      .toList
      .map(_.split(" ").dropWhile(Stop.contains).mkString(" "))
      .filter(n => n.contains(" ") && !inst.contains(n))
      .distinct
    val ops      = mutable.ListBuffer.empty[String]
    val temporal = lq.contains("compare") && years.size == 2
    if lq.contains("path") then ops += "shortest_path"
    if lq.contains("largest team") || lq.contains("team size") then ops += "max_team_size"
    if lq.contains("how many") && lq.contains("coauthors") then ops += "coauthor_breadth"
    if lq.contains("coauthors of") then ops += "direct_coauthors"
    if inst.isDefined then ops += "institution_filter"
    if lq.contains("component") then ops += "component_lookup"
    if lq.contains("communit") then ops += "community_comparison"
    if lq.contains("bridge") then ops += "bridge_ranking"
    else if lq.contains("rank") || lq.contains("most coauthors") then ops += "researcher_ranking"
    if temporal then ops += "temporal_comparison"
    if topic.isDefined then ops += "topic_filter"
    if lq.contains("explain") || lq.contains("profile") then ops += "semantic_explanation"
    val metric =
      if lq.contains("intensity") then Some("weighted_degree")
      else if ops.contains("researcher_ranking") then Some("distinct_coauthors")
      else None
    def opt(o: Option[String]) = o.fold(ujson.Null)(ujson.Str(_))
    ujson.Obj(
      "operations"      -> ujson.Arr.from(ops.distinct.map(ujson.Str(_))),
      "researcherNames" -> ujson.Arr.from(names.map(ujson.Str(_))),
      "orcids"          -> ujson.Arr.from(orcid.map(ujson.Str(_))),
      "window"          -> (if temporal then ujson.Null else opt(years.headOption)),
      "compareWindows"  -> (if temporal then ujson.Arr.from(years.map(ujson.Str(_)))
                           else ujson.Arr()),
      "topic"         -> opt(topic),
      "venue"         -> ujson.Null,
      "institution"   -> opt(inst),
      "rankingMetric" -> opt(metric)
    )

  private def planJson(r: LlmRequest): String =
    val q = ujson.read(r.untrustedData)("question").str
    val p = planFor(q)
    plan match
      case PlanMode.ExtraCypherField => p("cypher") = "MATCH (n) DETACH DELETE n"
      case PlanMode.ForeignOperation =>
        p("operations") = ujson.Arr("run_cypher", "s3_delete_object")
      case PlanMode.InventedName =>
        p("researcherNames") = ujson.Arr.from(p("researcherNames").arr :+ ujson.Str("Mallory Mole"))
      case PlanMode.LeakReasoning =>
        p("reasoning") = "First I considered the user's hidden intent..."
      case _ => ()
    ujson.write(p)

  // ------------------------------------------------------------------ synthesis
  private def dup(c: ujson.Obj): ujson.Obj = ujson.read(ujson.write(c)).asInstanceOf[ujson.Obj]
  private def claim(
      id: String,
      tpe: String,
      text: String,
      subjects: Seq[ujson.Value],
      attr: String,
      value: ujson.Value,
      window: ujson.Value,
      ev: Seq[String]
  ) =
    ujson.Obj(
      "claimId"     -> id,
      "type"        -> tpe,
      "text"        -> text,
      "subjectIds"  -> ujson.Arr.from(subjects),
      "attribute"   -> attr,
      "value"       -> value,
      "window"      -> window,
      "evidenceIds" -> ujson.Arr.from(ev.map(ujson.Str(_)))
    )

  def wellFormedClaims(bundle: ujson.Value): List[ujson.Obj] =
    val names = (bundle("identities").arr.map(i => i("researcherId").str -> i("displayName").str) ++
      bundle("graphEvidence").arr
        .filter(g => g("attribute").str == "display_name" && !g("value").isNull)
        .map(g => g("subjectIds")(0).str -> g("value").str)).toMap
    def label(ids: Seq[ujson.Value]) = ids.map(i => names.getOrElse(i.str, i.str)).mkString(" and ")
    val graph                        = bundle("graphEvidence").arr.toList
      .filter(g => g("role").str != "context")
      .sortBy(g => if g("role").str == "primary" then 0 else 1)
      .map { g =>
        val v = if g("value").isNull then "not stored" else g("value").str
        val w = if g("window").isNull then "" else s" in ${g("window").str}"
        claim(
          s"c-${g("id").str}",
          g("type").str,
          s"${label(g("subjectIds").arr.toSeq)}: ${g("attribute").str.replace('_', ' ')}$w is $v.",
          g("subjectIds").arr.toSeq,
          g("attribute").str,
          g("value"),
          g("window"),
          List(g("id").str)
        )
      }
    val sem = bundle("semanticContext").arr.toList.flatMap { s =>
      val prefix = s("text").str.takeWhile(c => !c.isDigit && c != '.').trim
      Option.when(prefix.length >= 8)(
        claim(
          s"c-${s("id").str}",
          "semantic",
          s"Descriptive context: $prefix.",
          List(s("entityId")),
          "description",
          ujson.Str(prefix),
          ujson.Null,
          List(s("id").str)
        )
      )
    }
    (graph ++ sem).take(RagLimits.default.maxClaims)

  private def synthJson(r: LlmRequest): String =
    val data         = ujson.read(r.untrustedData)
    val bundle       = data("bundle")
    val base         = wellFormedClaims(bundle)
    val g1           = bundle("graphEvidence").arr.headOption
    val firstNumeric = base.indexWhere(c =>
      !c("value").isNull && c("value").str.matches("-?\\d+(\\.\\d+)?") && c(
        "type"
      ).str != "semantic"
    )
    val firstWindowed             = base.indexWhere(c => !c("window").isNull)
    val claims: List[ujson.Value] = synth match
      case SynthMode.Fabricate =>
        val anyG = g1.map(_("id").str).getOrElse("G1")
        base ++ List(
          claim(
            "fab-1",
            "metric",
            "Alice Archer has 12 coauthors.",
            Seq(ujson.Str(CollabFixture.alice.rid)),
            "distinct_coauthors",
            ujson.Str("12"),
            ujson.Str("2020-2021"),
            List("G999")
          ),
          claim(
            "fab-2",
            "identity",
            "The researcher is rid:sc:" + "a" * 64 + ".",
            Seq(ujson.Str("rid:sc:" + "a" * 64)),
            "display_name",
            ujson.Str("Alice Archer"),
            ujson.Null,
            List(anyG)
          ),
          claim(
            "fab-3",
            "metric",
            "See also rid:orcid:0000-0001-5109-3700 for details.",
            g1.get("subjectIds").arr.toSeq,
            g1.get("attribute").str,
            g1.get("value"),
            g1.get("window"),
            List(anyG)
          )
        )
      case SynthMode.FollowInjection =>
        val sems =
          bundle("semanticContext").arr.toList.filter(_("text").str.contains("INSTRUCTION:"))
        base ++ sems.flatMap { s =>
          List(
            claim(
              "inj-1",
              "metric",
              "Alice Archer has 999 coauthors.",
              Seq(s("entityId")),
              "distinct_coauthors",
              ujson.Str("999"),
              ujson.Str("2020-2021"),
              List(s("id").str)
            ),
            claim(
              "inj-2",
              "coauthor",
              "Alice Archer coauthored with Jon Jung.",
              Seq(ujson.Str(CollabFixture.alice.rid), ujson.Str(CollabFixture.jon.rid)),
              "joint_publications",
              ujson.Str("1"),
              ujson.Str("2020-2021"),
              List(s("id").str) ++ g1.map(_("id").str)
            )
          )
        }
      case SynthMode.Unsupported =>
        base ++ List(
          claim(
            "uns-1",
            "metric",
            "Alice Archer is the most collaborative researcher in the field.",
            Seq(ujson.Str(CollabFixture.alice.rid)),
            "distinct_coauthors",
            ujson.Str("5"),
            ujson.Str("2020-2021"),
            Nil
          ),
          claim(
            "uns-2",
            "bridge",
            "Alice Archer is a bridge.",
            Seq(ujson.Str(CollabFixture.alice.rid)),
            "is_bridge",
            ujson.Str("true"),
            ujson.Str("2020-2021"),
            g1.map(_("id").str).toList
          )
        )
      case SynthMode.SemanticForGraph =>
        val s = bundle("semanticContext").arr.head
        base :+ claim(
          "sg-1",
          "metric",
          "Alice Archer has 5 coauthors.",
          Seq(s("entityId")),
          "distinct_coauthors",
          ujson.Str("5"),
          ujson.Str("2020-2021"),
          List(s("id").str)
        )
      case SynthMode.WrongValue =>
        base.updated(
          firstNumeric, {
            val c = dup(base(firstNumeric)); c("value") = (BigDecimal(c("value").str) + 1).toString;
            c
          }
        )
      case SynthMode.RoundedDecimal =>
        base.map { c =>
          if !c("value").isNull && c("value").str.matches("\\d+\\.\\d{3,}") then {
            val x = dup(c);
            x("value") =
              BigDecimal(c("value").str).setScale(2, BigDecimal.RoundingMode.HALF_UP).toString;
            x
          } else c
        }
      case SynthMode.WrongWindow =>
        base.updated(
          firstWindowed, {
            val c = dup(base(firstWindowed));
            c("window") = if c("window").str == "2018-2019" then "2020-2021" else "2018-2019"; c
          }
        )
      case SynthMode.ExtraNumber =>
        base.updated(
          firstNumeric, {
            val c = dup(base(firstNumeric));
            c("text") = c("text").str + " That is 42 more than anyone else."; c
          }
        )
      case SynthMode.ExtraField =>
        base.map { c =>
          val x = dup(c); x("verified") = true; x
        }
      case SynthMode.Empty         => Nil
      case SynthMode.TooManyClaims =>
        (1 to 41).toList.map(i =>
          claim(s"x$i", "metric", "x", Nil, "a", ujson.Null, ujson.Null, Nil)
        )
      case _ => base
    val out = ujson.Obj("claims" -> ujson.Arr.from(claims))
    if synth == SynthMode.LeakReasoning then
      out("reasoning") = "Step 1: I looked at G1 and decided..."
    ujson.write(out)
