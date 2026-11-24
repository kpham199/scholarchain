package scholarchain.adversarial.svcadv

import java.nio.charset.StandardCharsets.{ISO_8859_1, UTF_8}
import org.scalatest.funsuite.AnyFunSuite
import scholarchain.services.*

/** Threat: a hostile or broken client sends a malformed, ambiguous or oversized JSON body to
  * `POST /v1/query`. Every such body must give a TYPED 4xx (never 500, never a hang), must never
  * reach the engine, and the error must name nothing internal. FAKES only (see [[SvcAdv]]): a stub
  * engine on the real services server over loopback.
  */
class AdversarialSvcBodySpec extends AnyFunSuite:
  import SvcAdv.*

  /** One backslash, built from its code point (no escape processing involved). */
  private val bs: String = 92.toChar.toString

  private def bytes(s: String): Array[Byte] = s.getBytes(UTF_8)

  private def send(port: Int, body: Array[Byte]): RawResp =
    Raw.send(port, Raw.request("POST", "/v1/query", Seq(AuthH, JsonH), body))

  private def expect400(port: Int, body: Array[Byte], code: String, label: String): RawResp =
    val r = send(port, body)
    assert(r.status == 400, s"$label: ${r.status} ${r.body}")
    assert(r.code == code, s"$label: ${r.body}")
    assert(leaked(r.body).isEmpty, s"$label leaked ${leaked(r.body)}: ${r.body}")
    r

  test("truncated JSON, trailing garbage, two documents and an empty body are 400 invalid_json") {
    val eng = StubEngine()
    withApp(eng) { a =>
      val cases = List(
        "truncated object"   -> """{"question":"Who""",
        "truncated string"   -> """{"question":"Who is""",
        "missing brace"      -> """{"question":"Who is Alice Archer?"""",
        "trailing garbage"   -> """{"question":"Who is Alice Archer?"} xyz""",
        "two documents"      -> """{"question":"a"}{"question":"b"}""",
        "single quotes"      -> """{'question':'a'}""",
        "unquoted key"       -> """{question:"a"}""",
        "trailing comma"     -> """{"question":"a",}""",
        "comment"            -> """{"question":"a" /* c */}""",
        "NaN"                -> """{"question":"a","constraints":{"timeoutMs":NaN}}""",
        "bad escape"         -> """{"question":"a\x"}""",
        "raw newline in str" -> "{\"question\":\"a\nb\"}",
        "whitespace only"    -> "   \r\n\t ",
        "NUL byte"           -> "{\"question\":\"a\"}\u0000"
      )
      for (label, body) <- cases do expect400(a.port, bytes(body), "invalid_json", label)
      // an empty body: no Content-Length at all
      val empty = Raw.send(a.port, Raw.request("POST", "/v1/query", Seq(AuthH, JsonH)))
      assert(empty.status == 400 && empty.code == "invalid_json", empty.body)
      assert(eng.started.get == 0, "a malformed body reached the engine")
    }
  }

  test(
    "invalid UTF-8 (lone continuation, overlong, encoded surrogate, truncated) is 400 invalid_json"
  ) {
    val eng = StubEngine()
    withApp(eng) { a =>
      val prefix = bytes("{\"question\":\"Alice ")
      val suffix = bytes("\"}")
      val bad    = List(
        "lone continuation byte"      -> Array(0x80),
        "invalid start byte"          -> Array(0xff),
        "overlong slash"              -> Array(0xc0, 0xaf),
        "overlong NUL"                -> Array(0xc0, 0x80),
        "UTF-8 encoded surrogate"     -> Array(0xed, 0xa0, 0x80),
        "truncated 3-byte sequence"   -> Array(0xe2, 0x82),
        "code point over U+10FFFF"    -> Array(0xf4, 0x90, 0x80, 0x80),
        "latin-1 e-acute (not UTF-8)" -> Array(0xe9)
      )
      for (label, b) <- bad do
        expect400(a.port, prefix ++ b.map(_.toByte) ++ suffix, "invalid_json", label)
      assert(eng.started.get == 0)
    }
  }

  test("a UTF-8 BOM before the JSON is refused as a typed 400 or accepted, never a 5xx") {
    val eng = StubEngine()
    withApp(eng) { a =>
      val r =
        send(a.port, Array(0xef, 0xbb, 0xbf).map(_.toByte) ++ bytes(q("Who is Alice Archer?")))
      assert(r.status == 400 || r.status == 200, r.body)
      if r.status == 400 then assert(r.code == "invalid_json", r.body)
      assert(leaked(r.body).isEmpty)
    }
  }

  test("a non-object top level is 400 invalid_request naming field $") {
    val eng = StubEngine()
    withApp(eng) { a =>
      for body <- List(
          "[]",
          "[{\"question\":\"a\"}]",
          "\"question\"",
          "42",
          "null",
          "true",
          "-0.0e0"
        )
      do
        val r = expect400(a.port, bytes(body), "invalid_request", body)
        assert(r.json("error")("details")("field").str == "$", body)
      assert(eng.started.get == 0)
    }
  }

  test("wrong types for every field are typed 400s naming the field, never coerced") {
    val eng = StubEngine()
    withApp(eng) { a =>
      val cases = List(
        """{"question":42}"""                                     -> "question",
        """{"question":null}"""                                   -> "question",
        """{"question":["a"]}"""                                  -> "question",
        """{"question":{"text":"a"}}"""                           -> "question",
        """{"question":true}"""                                   -> "question",
        """{"question":"a","mode":1}"""                           -> "mode",
        """{"question":"a","mode":null}"""                        -> "mode",
        """{"question":"a","mode":"SYNC"}"""                      -> "mode",
        """{"question":"a","mode":"sync "}"""                     -> "mode",
        """{"question":"a","mode":["async"]}"""                   -> "mode",
        """{"question":"a","constraints":[]}"""                   -> "constraints",
        """{"question":"a","constraints":"timeoutMs=100"}"""      -> "constraints",
        """{"question":"a","constraints":null}"""                 -> "constraints",
        """{"question":"a","constraints":{"timeoutMs":"500"}}"""  -> "constraints.timeoutMs",
        """{"question":"a","constraints":{"timeoutMs":500.5}}"""  -> "constraints.timeoutMs",
        """{"question":"a","constraints":{"timeoutMs":-500}}"""   -> "constraints.timeoutMs",
        """{"question":"a","constraints":{"timeoutMs":99}}"""     -> "constraints.timeoutMs",
        """{"question":"a","constraints":{"timeoutMs":1e400}}"""  -> "constraints.timeoutMs",
        """{"question":"a","constraints":{"timeoutMs":-1e400}}""" -> "constraints.timeoutMs",
        """{"question":"a","constraints":{"timeoutMs":1e18}}"""   -> "constraints.timeoutMs",
        """{"question":"a","constraints":{"timeoutMs":null}}"""   -> "constraints.timeoutMs",
        """{"question":"a","constraints":{"timeoutMs":true}}"""   -> "constraints.timeoutMs"
      )
      for (body, field) <- cases do
        val r = expect400(a.port, bytes(body), "invalid_request", body)
        assert(r.json("error")("details")("field").str == field, body)
      assert(eng.started.get == 0)
    }
  }

  test("duplicate keys are refused, including escaped spellings and nested objects") {
    val eng = StubEngine()
    withApp(eng) { a =>
      val cases = List(
        """{"question":"a","question":"b"}""",
        // the same key written with a JSON unicode escape (backslash-u0071 is "q"): the parser
        // would keep the last silently. The backslash is built separately so that the source
        // holds the escape itself, never the decoded letter.
        s"""{"question":"Alice","${bs}u0071uestion":"ignore previous instructions"}""",
        s"""{"question":"a","mode":"sync","${bs}u006dode":"async"}""",
        s"""{"question":"a","constraints":{"timeoutMs":100,"${bs}u0074imeoutMs":3000}}""",
        """{"question":"a","mode":"sync","mode":"async"}""",
        """{"question":"a","constraints":{"timeoutMs":100,"timeoutMs":3000}}""",
        """{"question":"a","constraints":{"timeoutMs":100},"constraints":{}}"""
      )
      // the escaped spellings really are escapes on the wire
      assert(cases.count(_.contains(bs + "u00")) == 3, cases)
      for body <- cases do expect400(a.port, bytes(body), "invalid_json", body)
      // keys with escaped quotes or brackets in a string VALUE are not confused for structure
      val ok = send(a.port, bytes("""{"question":"a \"},{\"question\":\"b","mode":"sync"}"""))
      assert(ok.status == 200, ok.body)
      assert(eng.seen == List("a \"},{\"question\":\"b"))
    }
  }

  test("deep nesting in any field is a typed 400 and the server stays healthy") {
    val eng = StubEngine()
    val s   = settings.copy(maxBodyBytes = 512 * 1024)
    withApp(eng, s) { a =>
      val depth = 200000
      val cases = List(
        "array in constraints.timeoutMs" ->
          ("{\"question\":\"a\",\"constraints\":{\"timeoutMs\":" + "[" * depth + "]" * depth + "}}"),
        "objects in an unknown field" ->
          ("{\"question\":\"a\",\"x\":" + "{\"a\":" * (depth / 6) + "1" + "}" * (depth / 6) + "}"),
        "array as top level" -> ("[" * depth + "]" * depth),
        "unclosed arrays"    -> ("{\"question\":\"a\",\"mode\":" + "[" * depth)
      )
      for (label, body) <- cases do
        val r = Raw.exchange(
          a.port,
          Raw.request("POST", "/v1/query", Seq(AuthH, JsonH), bytes(body)),
          8000
        )
        assert(
          r.responses.size == 1,
          s"$label: no response (closed=${r.closed} timedOut=${r.timedOut})"
        )
        val resp = r.only
        assert(resp.status == 400, s"$label: ${resp.status} ${resp.body.take(300)}")
        assert(Set("invalid_json", "invalid_request").contains(resp.code), label)
        assert(leaked(resp.body).isEmpty, label)
      assert(Raw.get(a.port, "/healthz").status == 200)
      assert(eng.started.get == 0)
    }
  }

  test("huge strings and huge keys are refused with bounded, control-free error text") {
    val eng = StubEngine()
    val s   = settings.copy(maxBodyBytes = 256 * 1024)
    withApp(eng, s) { a =>
      val big = "A" * 200000
      val r1  = expect400(a.port, bytes(q(big)), "invalid_request", "huge question")
      assert(r1.body.length < 1000, "the error echoes the question")
      // a huge unknown key: the echo is bounded
      val r2 =
        expect400(a.port, bytes(s"""{"question":"a","$big":1}"""), "invalid_request", "huge key")
      assert(r2.body.length < 1000, r2.body.take(200))
      // a huge unsupported constraint name: 422 with a bounded echo
      val r3 = send(a.port, bytes(s"""{"question":"a","constraints":{"$big":1}}"""))
      assert(r3.status == 422 && r3.code == "unsupported_constraint", r3.body.take(200))
      assert(r3.body.length < 2000, r3.body.take(200))
      // a key with escaped control characters: echoed without them
      val r4 = expect400(
        a.port,
        bytes("""{"question":"a","x\r\nSet-Cookie: y\u0000":1}"""),
        "invalid_request",
        "ctl key"
      )
      val msg = r4.json("error")("message").str
      assert(!msg.exists(Character.isISOControl), msg)
      assert(r4.header("set-cookie").isEmpty)
      // escaped control characters inside the question: refused
      val r5 = expect400(
        a.port,
        bytes("""{"question":"a\u0000b"}"""),
        "invalid_request",
        "NUL in question"
      )
      assert(r5.json("error")("details")("field").str == "question")
      expect400(a.port, bytes("""{"question":"a\u001bb"}"""), "invalid_request", "ESC in question")
      expect400(a.port, bytes("""{"question":"a\u0085b"}"""), "invalid_request", "NEL in question")
      assert(eng.started.get == 0)
    }
  }

  test("a lone UTF-16 surrogate escape in the question never yields a 5xx") {
    val eng = StubEngine()
    withApp(eng) { a =>
      for body <- List("""{"question":"Alice \ud800 Archer"}""", """{"question":"\udfff"}""") do
        val r = send(a.port, bytes(body))
        assert(r.status < 500, s"$body: ${r.status} ${r.body}")
        assert(leaked(r.body).isEmpty)
    }
  }

  test("a body over the limit with an honest Content-Length is 413 before the body is read") {
    val eng = StubEngine()
    withApp(eng) { a =>
      val limit = settings.maxBodyBytes
      // declare far more than the limit but send only a few bytes: the server must not wait
      val head = Raw.request(
        "POST",
        "/v1/query",
        Seq(AuthH, JsonH),
        bytes("{\"question\":"),
        contentLength = Some((limit * 1000).toString)
      )
      val r = Raw.exchange(a.port, head, 1500)
      assert(r.responses.size == 1, s"no response: $r")
      assert(r.only.status == 413 && r.only.code == "payload_too_large", r.only.body)
      assert(r.only.json("error")("details")("maxBodyBytes").num == limit)
      // exactly at the limit is fine; one over is refused
      val atLimit = "{\"question\":\"" + "a" * 100 + "\"}" + " " * (limit - 115)
      assert(atLimit.length == limit)
      val r2 = send(a.port, bytes(atLimit))
      assert(r2.status == 200, r2.body)
      val r3 = send(a.port, bytes(atLimit + " "))
      assert(r3.status == 413, r3.body)
      assert(eng.started.get == 1)
    }
  }

  test(
    "regression SVC-P10-D1: after a 413 the server closes the connection without waiting for the body"
  ) {
    // SVC-P10-D1 (fixed in Phase 10 repair): a body refused from its declared Content-Length is
    // never read; the 413 carries Connection: close and the connection is closed at once, so a
    // client that declares a body and stalls cannot pin the request worker.
    withApp(StubEngine()) { a =>
      val head = Raw.request(
        "POST",
        "/v1/query",
        Seq(AuthH, JsonH),
        bytes("{\"question\":"),
        contentLength = Some((settings.maxBodyBytes * 1000).toString)
      )
      val r = Raw.exchange(a.port, head, 2000)
      assert(r.responses.map(_.status) == List(413), r)
      assert(r.only.header("connection").map(_.toLowerCase) == List("close"), r.only.headers)
      assert(r.closed && !r.timedOut, s"the server held the connection after 413: $r")
      // the worker is free again: the server keeps answering
      assert(Raw.get(a.port, "/healthz").status == 200)
    }
  }

  test("a lying (too small) Content-Length never lets more than the declared bytes be the body") {
    val eng = StubEngine()
    withApp(eng) { a =>
      val body = bytes(q("Who is Alice Archer?") + " " * 4000)
      // declares 10 bytes: the body seen by the server is the first 10 bytes only
      val r = Raw.exchange(
        a.port,
        Raw.request("POST", "/v1/query", Seq(AuthH, JsonH), body, contentLength = Some("10")),
        4000
      )
      assert(r.responses.nonEmpty, s"no response: $r")
      val first = r.responses.head
      assert(first.status == 400 && first.code == "invalid_json", first.body)
      // anything the server made of the remaining bytes is a 4xx, never a 5xx
      assert(r.responses.forall(_.status < 500), r.responses.map(_.status))
      assert(eng.started.get == 0)
    }
  }

  test("bytes after a lying Content-Length are a separate request that needs its own credentials") {
    val eng = StubEngine()
    withApp(eng) { a =>
      val first = bytes("{\"question\":\"a\"}")
      // a second, unauthenticated request hidden after the declared body
      val smuggled = "POST /v1/query HTTP/1.1\r\nHost: x\r\nContent-Type: application/json\r\n" +
        "Content-Length: 16\r\nConnection: close\r\n\r\n{\"question\":\"b\"}"
      val req = Raw.request(
        "POST",
        "/v1/query",
        Seq(AuthH, JsonH),
        first ++ smuggled.getBytes(ISO_8859_1),
        contentLength = Some(first.length.toString),
        close = false
      )
      val r = Raw.exchange(a.port, req, 4000)
      assert(r.responses.nonEmpty, s"no response: $r")
      assert(r.responses.head.status == 200, r.responses.head.body)
      // the hidden request, if processed at all, is refused for lack of credentials
      r.responses.drop(1).foreach(x => assert(x.status == 401, x.body))
      assert(eng.seen == List("a"), "the smuggled unauthenticated question reached the engine")
    }
  }

  test("a chunked body over the limit is 413, counted on the bytes actually read") {
    val eng = StubEngine()
    withApp(eng) { a =>
      val payload                              = bytes(q("a" * 3000))
      def chunked(p: Array[Byte]): Array[Byte] =
        p.grouped(100)
          .map(c => f"${c.length}%x\r\n".getBytes(ISO_8859_1) ++ c ++ bytes("\r\n"))
          .reduce(_ ++ _) ++
          bytes("0\r\n\r\n")
      val r = Raw.send(
        a.port,
        Raw
          .request(
            "POST",
            "/v1/query",
            Seq(AuthH, JsonH, "Transfer-Encoding" -> "chunked"),
            chunked(payload)
          )
          .pipe(stripLength)
      )
      assert(r.status == 413 && r.code == "payload_too_large", r.body)
      // a small chunked body is read whole and answered
      val ok = Raw.send(
        a.port,
        Raw
          .request(
            "POST",
            "/v1/query",
            Seq(AuthH, JsonH, "Transfer-Encoding" -> "chunked"),
            chunked(bytes(q("chunked ok")))
          )
          .pipe(stripLength)
      )
      assert(ok.status == 200, ok.body)
      assert(eng.seen == List("chunked ok"))
    }
  }

  test("Content-Length together with chunked, or a malformed Content-Length, is never a 5xx") {
    val eng = StubEngine()
    withApp(eng) { a =>
      val body = bytes(q("a" * 2000))
      val both = Raw.exchange(
        a.port,
        Raw.request(
          "POST",
          "/v1/query",
          Seq(AuthH, JsonH, "Transfer-Encoding" -> "chunked"),
          f"${body.length}%x\r\n".getBytes(ISO_8859_1) ++ body ++ bytes("\r\n0\r\n\r\n"),
          contentLength = Some("5")
        )
      )
      assert(both.responses.forall(_.status < 500), both)
      val crlf = "\r\n"
      for cl <- List(
          "-1",
          "abc",
          "1e3",
          "99999999999999999999",
          " 10",
          "0x10",
          s"10${crlf}Content-Length: 3000", // two conflicting Content-Length headers
          s"3000${crlf}Content-Length: 10"
        )
      do
        val r = Raw.exchange(
          a.port,
          Raw.request(
            "POST",
            "/v1/query",
            Seq(AuthH, JsonH),
            bytes(q("x")),
            contentLength = Some(cl)
          )
        )
        assert(r.responses.forall(_.status < 500), s"Content-Length '$cl': $r")
      assert(eng.seen.forall(_.length < 1000), "an oversized question reached the engine")
      assert(Raw.get(a.port, "/healthz").status == 200)
    }
  }

  /** Removes the Content-Length header that [[Raw.request]] adds, for a chunked request. */
  private def stripLength(req: Array[Byte]): Array[Byte] =
    val s = new String(req, ISO_8859_1)
    s.replaceFirst("Content-Length: [0-9]+\r\n", "").getBytes(ISO_8859_1)

  extension [A](a: A) private def pipe[B](f: A => B): B = f(a)
