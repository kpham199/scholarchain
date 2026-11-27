package scholarchain.adversarial.svcadv

import java.net.URLEncoder
import java.nio.charset.StandardCharsets.{ISO_8859_1, UTF_8}
import org.scalatest.funsuite.AnyFunSuite
import scholarchain.services.*

/** Threat: method confusion and path tricks against the route table. Wrong, lower-case and unknown
  * methods must be 405 with `Allow` (only after authentication), and traversal, encoding tricks,
  * control bytes, look-alike or overlong IDs and trailing slashes must give a typed 4xx: never a
  * 500, never a 200 for a resource the caller did not name exactly, and never an internal path in
  * the body. FAKES only (see [[SvcAdv]]).
  */
class AdversarialSvcRoutingSpec extends AnyFunSuite:
  import SvcAdv.*

  private val jobId = f"job-${1}%032x"
  private val qid   = f"q-${1}%032x"

  /** Every route of the services route table: (method, a concrete path). */
  private val routes: List[(String, String)] = List(
    "POST" -> "/v1/query",
    "GET"  -> s"/v1/jobs/$jobId",
    "GET"  -> s"/v1/jobs/$jobId/result",
    "GET"  -> s"/v1/evidence/$qid.G1",
    "GET"  -> s"/v1/explain/$qid",
    "GET"  -> s"/v1/graph/nodes/$alice",
    "GET"  -> s"/v1/graph/nodes/$alice/neighbors",
    "GET"  -> "/healthz",
    "GET"  -> "/readyz",
    "GET"  -> "/metrics"
  )

  private val methods =
    List("GET", "POST", "PUT", "DELETE", "PATCH", "OPTIONS", "TRACE", "HEAD", "PROPFIND", "FOO")

  private def typed(r: RawResp, label: String): String =
    assert(
      r.header("content-type").exists(_.startsWith("application/json")),
      s"$label: ${r.headers}"
    )
    assert(leaked(r.body).isEmpty, s"$label leaked ${leaked(r.body)}: ${r.body}")
    r.code

  test("every route: every other method is 405 method_not_allowed with Allow, after auth") {
    val eng = StubEngine()
    withApp(eng, graphOn) { a =>
      for (routeMethod, path) <- routes; m <- methods if m != routeMethod do
        val r = Raw.send(a.port, Raw.request(m, path, Seq(AuthH, JsonH)))
        assert(r.status == 405, s"$m $path: ${r.status} ${r.body}")
        assert(r.header("allow") == List(routeMethod), s"$m $path: ${r.headers}")
        if m != "HEAD" then
          assert(typed(r, s"$m $path") == "method_not_allowed")
          assert(r.json("error")("details")("allow").str == routeMethod)
      assert(eng.started.get == 0)
    }
  }

  test("protected routes: a wrong method without credentials is 401 and reveals no Allow") {
    val eng = StubEngine()
    withApp(eng, graphOn) { a =>
      for
        (routeMethod, path) <- routes if !Set("/healthz", "/readyz").contains(path)
        m                   <- methods if m != routeMethod && m != "HEAD"
      do
        val r = Raw.send(a.port, Raw.request(m, path, Seq(JsonH)))
        assert(r.status == 401, s"$m $path: ${r.status}")
        assert(r.header("allow").isEmpty, s"$m $path: ${r.headers}")
        assert(typed(r, s"$m $path") == "unauthorized")
    }
  }

  test("lower-case, mixed-case, overlong and odd-character methods are 405, echoed bounded") {
    val eng = StubEngine()
    withApp(eng) { a =>
      val long = "X" * 300
      for m <- List("get", "Get", "post", "gEt", "M-SEARCH", "GET_", long) do
        val path = if m.toUpperCase == "POST" then "/v1/query" else s"/v1/jobs/$jobId"
        val r    = Raw.send(a.port, Raw.request(m, path, Seq(AuthH, JsonH), "{}".getBytes(UTF_8)))
        assert(r.status == 405, s"$m: ${r.status} ${r.body}")
        assert(typed(r, m) == "method_not_allowed")
        assert(r.json("error")("message").str.length < 80, r.body)
        assert(!r.body.contains(long))
      assert(eng.started.get == 0)
    }
  }

  test("traversal, encoding tricks, trailing slashes and case are typed 400 or 404, never 5xx") {
    val eng = StubEngine()
    withApp(eng, graphOn) { a =>
      // (path, allowed statuses, typed error codes allowed)
      val nf                                             = Set(404) -> Set("not_found")
      val bad                                            = Set(400) -> Set("invalid_id")
      val cases: List[(String, (Set[Int], Set[String]))] = List(
        "/v1/jobs/.."                            -> bad,
        "/v1/jobs/."                             -> bad,
        "/v1/jobs/%2e%2e"                        -> bad,
        "/v1/jobs/%2E%2E/result"                 -> bad,
        "/v1/jobs/%252e%252e"                    -> bad,
        "/v1/jobs/..%2f..%2fetc%2fpasswd"        -> bad,
        "/v1/jobs/..%5c..%5cwindows%5cwin.ini"   -> bad,
        s"/v1/jobs/$jobId%2Fresult"              -> bad,
        s"/v1/jobs/$jobId%252Fresult"            -> bad,
        "/v1/evidence/..%2F..%2Fetc%2Fpasswd"    -> (Set(400)      -> Set("invalid_id")),
        s"/v1/explain/$qid%00"                   -> nf,
        s"/v1/explain/$qid%0d%0aX-Injected:%201" -> nf,
        "/v1/jobs/../../etc/passwd"              -> nf,
        "/v1/jobs/../query"                      -> nf,
        "/v1/../healthz"                         -> nf,
        "/./healthz"                             -> nf,
        "/v1/query/"                             -> nf,
        "/healthz/"                              -> nf,
        s"/v1/jobs/$jobId/"                      -> nf,
        s"/v1/jobs/$jobId//result"               -> nf,
        "//v1/query"                             -> nf,
        "/v1//query"                             -> nf,
        "/V1/query"                              -> nf,
        "/v1/QUERY"                              -> nf,
        "/v1%2Fquery"                            -> nf,
        "/v1/query%2F"                           -> nf,
        "/v1/query;jsessionid=1"                 -> nf,
        "/v2/query"                              -> nf,
        "/"                                      -> nf,
        "/v1/jobs"                               -> nf,
        "/v1/graph/nodes"                        -> nf,
        "/healthz%00"                            -> nf,
        "/%2e%2e/%2e%2e/etc/passwd"              -> nf,
        "/v1/jobs/%"                             -> (Set(400, 404) -> Set("not_found")),
        "/v1/jobs/%zz"                           -> (Set(400, 404) -> Set("not_found")),
        "/v1/jobs/%c0%ae%c0%ae"   -> (Set(400, 404) -> Set("invalid_id", "not_found")),
        s"/v1/jobs/$jobId?x=1"    -> (Set(400)      -> Set("invalid_parameter")),
        s"/v1/jobs/${"a" * 9000}" -> (Set(400, 414) -> Set("invalid_id")),
        s"/v1/graph/nodes/${"rid:" + "9" * 9000}" -> (Set(400, 404, 414) -> Set(
          "invalid_id",
          "node_not_found"
        )),
        s"/v1/evidence/$qid.G1%2F..%2F..%2Fsecrets" -> bad
      )
      for (path, (statuses, codes)) <- cases do
        val r = Raw.exchange(a.port, Raw.request("GET", path, Seq(AuthH)))
        assert(r.responses.size == 1, s"$path: $r")
        val resp = r.only
        // whatever answered, nothing internal and none of the attack text is echoed
        assert(leaked(resp.body).isEmpty, s"$path: ${resp.body}")
        assert(
          !resp.body.contains("passwd") && !resp.body.contains("win.ini"),
          s"$path: ${resp.body}"
        )
        assert(resp.header("x-injected").isEmpty, path)
        if resp.header("content-type").exists(_.startsWith("application/json")) then
          assert(statuses.contains(resp.status), s"$path: ${resp.status} ${resp.body}")
          assert(codes.contains(resp.code), s"$path: ${resp.body}")
        else
          // the JDK server refused the request target before any handler ran: a plain 400
          assert(resp.status == 400, s"$path: untyped ${resp.status} ${resp.body}")
          info(s"untyped JDK ${resp.status} for ${path.take(60)}: ${resp.body.take(80)}")
      assert(eng.started.get == 0)
    }
  }

  test("raw bytes in the request target never give a 5xx, and the server stays answerable") {
    val eng = StubEngine()
    withApp(eng) { a =>
      val targets: List[Array[Byte]] = List(
        "/v1/jobs/a\u0000b".getBytes(ISO_8859_1),
        "/v1/jobs/a b".getBytes(ISO_8859_1),
        "/v1/jobs/a\tb".getBytes(ISO_8859_1),
        s"/v1/jobs/${u(0xe9)}".getBytes(ISO_8859_1),
        s"/v1/jobs/job-${u(0x430)}".getBytes(UTF_8),
        "/v1/jobs/a\\..\\b".getBytes(ISO_8859_1),
        "*".getBytes(ISO_8859_1),
        "http://127.0.0.1/v1/jobs/..".getBytes(ISO_8859_1),
        "v1/query".getBytes(ISO_8859_1)
      )
      for t <- targets do
        val req = "GET ".getBytes(ISO_8859_1) ++ t ++
          s" HTTP/1.1\r\nHost: x\r\nAuthorization: Bearer $Token\r\nConnection: close\r\n\r\n"
            .getBytes(ISO_8859_1)
        val r     = Raw.exchange(a.port, req, 3000)
        val label = new String(t, ISO_8859_1).map(c => if c < ' ' then '?' else c)
        assert(!r.timedOut, s"$label: the server neither answered nor closed")
        assert(r.responses.size == 1, s"$label: expected exactly one response, got $r")
        r.responses.foreach { x =>
          assert(x.status >= 400 && x.status < 500, s"$label: ${x.status} ${x.body}")
          assert(leaked(x.body).isEmpty, s"$label: ${x.body}")
        }
      assert(Raw.get(a.port, "/healthz").status == 200)
    }
  }

  test("look-alike, invisible and normalisation-variant IDs never resolve to the real node") {
    val graph = NodeGraph()
    withApp(StubEngine(), graphOn, graph = Some(graph)) { a =>
      val real = Raw.get(a.port, "/v1/graph/nodes/" + enc(alice), AuthH)
      assert(real.status == 200, real.body)
      val variants = List(
        alice.replace(":", u(0xff1a)), // fullwidth colon
        alice.replace("0", u(0xff10)), // fullwidth digit zero
        alice.replace("0", u(0x0660)), // Arabic-Indic digit zero
        alice.replace("r", u(0x0433)), // Cyrillic letter
        alice + u(0x200b),             // zero-width space
        u(0x200b) + alice,
        alice + u(0x00a0), // no-break space
        alice.toUpperCase(java.util.Locale.ROOT),
        alice + u(0x0301),             // combining acute accent
        alice.replace("-", u(0x2010)), // Unicode hyphen
        alice.replace("-", u(0x2011))  // non-breaking hyphen
      ).filter(_ != alice)
      for v <- variants do
        val r = Raw.get(a.port, "/v1/graph/nodes/" + enc(v), AuthH)
        assert(Set(400, 404).contains(r.status), s"${escaped(v)}: ${r.status} ${r.body}")
        assert(Set("invalid_id", "node_not_found").contains(r.code), escaped(v))
        assert(leaked(r.body).isEmpty)
      // job, query and evidence IDs: look-alike hex digits are malformed, never found
      for id <- List(
          jobId.replace("1", u(0xff11)),
          jobId.replace("job-", "j" + u(0x043e) + "b-"),
          jobId.toUpperCase(java.util.Locale.ROOT),
          jobId + u(0x200b),
          jobId + "0"
        )
      do
        val r = Raw.get(a.port, "/v1/jobs/" + enc(id), AuthH)
        assert(r.status == 400 && r.code == "invalid_id", s"${escaped(id)}: ${r.body}")
      for id <- List(
          s"$qid.G0",
          s"$qid.G01",
          s"$qid.g1",
          s"$qid.X1",
          s"$qid.G1.G2",
          s"$qid.G123456"
        )
      do
        val r = Raw.get(a.port, "/v1/evidence/" + enc(id), AuthH)
        assert(r.status == 400 && r.code == "invalid_id", s"$id: ${r.body}")
    }
  }

  test("neighbour query-string abuse is a typed 400, never a 5xx or an unbounded read") {
    val graph = NodeGraph()
    withApp(StubEngine(), graphOn, graph = Some(graph)) { a =>
      val base  = s"/v1/graph/nodes/${enc(alice)}/neighbors"
      val cases = List(
        "limit=-1",
        "limit=0",
        "limit=1000000000000",
        "limit=1e3",
        "limit=5&limit=6",
        "depth=99",
        "depth=-1",
        "depth=NaN",
        "depth=1&depth=2",
        "timeoutMs=999999999",
        "edgeTypes=COAUTHORED_WITH%0d%0aX:1",
        "edgeTypes=coauthored_with",
        "edgeTypes=MATCH%20(n)%20DETACH%20DELETE%20n",
        "window=2020-2021%27%20OR%201%3D1",
        "cursor=" + "A" * 5000,
        "cursor=%00",
        "unknown=1",
        "limit=%ZZ"
      )
      for c <- cases do
        val r = Raw.get(a.port, s"$base?$c", AuthH)
        assert(r.status >= 400 && r.status < 500, s"$c: ${r.status} ${r.body}")
        assert(leaked(r.body).isEmpty, c)
        assert(r.body.length < 2000, s"$c echoes too much: ${r.body.take(200)}")
      // the graph store never saw any of the injected text as a parameter
      val asked = graph.asked.synchronized(graph.asked.toList)
      assert(!asked.exists(x => x.contains("DELETE") || x.contains("OR 1=1")), asked)
    }
  }

  private def enc(s: String): String = URLEncoder.encode(s, UTF_8).replace("+", "%20")

  private def escaped(s: String): String =
    s.flatMap(c => if c < 0x7f && c >= 0x20 then c.toString else f"\\u${c.toInt}%04x")

  test("keep-alive: typed errors keep the connection; a refused unread body closes it cleanly") {
    // Beyond the services Repair3Spec keep-alive tests (successful POST then GET, two pipelined
    // GETs): error responses on one keep-alive connection, and the drained-401 path.
    val eng = StubEngine()
    withApp(eng) { a =>
      // 400, 404 and 401 for GETs (no body to drain) leave the connection usable
      val crlf = "\r\n"
      val errs = Seq(
        s"GET /v1/jobs/nope HTTP/1.1${crlf}Host: x${crlf}Authorization: Bearer $Token$crlf$crlf",
        s"GET /no/such/path HTTP/1.1${crlf}Host: x${crlf}Authorization: Bearer $Token$crlf$crlf",
        s"GET /v1/jobs/nope HTTP/1.1${crlf}Host: x$crlf$crlf",
        s"GET /healthz HTTP/1.1${crlf}Host: x${crlf}Connection: close$crlf$crlf"
      ).mkString.getBytes(ISO_8859_1)
      val r = Raw.exchange(a.port, errs, 4000)
      assert(r.responses.map(_.status) == List(400, 404, 401, 200), r)
      assert(r.closed && !r.timedOut, r)

      // NOTE: what follows relies on the JDK `com.sun.net.httpserver` implementation
      // (`sun.net.httpserver.ServerImpl`) as well as on service code: the service only sets
      // `Connection: close` and drains the unread body; it is ServerImpl's own keep-alive and
      // `Connection: close` handling that closes the socket after the response.

      // MAIN PATH: an unauthenticated POST with a small (< 64 KiB drain limit) body and NOTHING
      // after it. The service drains the body, answers a complete typed 401 with
      // `Connection: close`, and the connection then ends with a clean FIN (never a reset).
      val body = q("Who is Alice Archer?").getBytes(UTF_8)
      assert(body.length < 64 * 1024)
      val postHead =
        (s"POST /v1/query HTTP/1.1${crlf}Host: x${crlf}Content-Type: application/json$crlf" +
          s"Content-Length: ${body.length}$crlf$crlf").getBytes(ISO_8859_1)
      // the counters are cumulative for this Application instance (one Metrics per app), so the
      // assertions are on the delta across this one exchange
      val drained0             = a.metrics.counter("scholarchain_http_drained_unread_body_total")
      val aborted0             = a.metrics.counter("scholarchain_http_aborted_unread_body_total")
      val (mainBytes, mainEnd) = readToEnd(a.port, postHead ++ body, 4000)
      val mainText             = new String(mainBytes, ISO_8859_1)
      info(s"drained 401: end=$mainEnd bytes=${mainBytes.length}")
      assert(mainEnd == SocketEnd.Fin, s"expected a clean close (FIN), got $mainEnd: $mainText")
      val headEnd = mainText.indexOf("\r\n\r\n")
      assert(headEnd > 0, s"no complete response head: $mainText")
      val resp401 = Raw.parse(mainBytes)
      assert(resp401.map(_.status) == List(401), mainText)
      val h401 = resp401.head
      assert(h401.header("connection").map(_.toLowerCase) == List("close"), mainText)
      assert(h401.header("content-type").exists(_.startsWith("application/json")), mainText)
      // no truncated 401: the bytes after the head are exactly Content-Length UTF-8 bytes, and
      // nothing follows them
      val declared = h401.header("content-length")
      assert(declared.size == 1, s"expected one Content-Length: ${h401.headers}")
      val bodyBytes = java.util.Arrays.copyOfRange(mainBytes, headEnd + 4, mainBytes.length)
      assert(bodyBytes.length == declared.head.trim.toInt, s"truncated or padded 401: $mainText")
      val errBody = new String(bodyBytes, UTF_8)
      assert(ujson.read(errBody)("error")("code").str == "unauthorized", errBody)
      assert(leaked(errBody).isEmpty, errBody)
      assert(
        a.metrics.counter("scholarchain_http_drained_unread_body_total") - drained0 == 1,
        "the small unread body was not drained"
      )
      assert(
        a.metrics.counter("scholarchain_http_aborted_unread_body_total") - aborted0 == 0,
        "the small unread body was aborted instead of drained"
      )

      // PIPELINED CASE, on its own connection: the same POST with a GET pipelined behind its
      // body. The 401 closes the connection, so the GET must never be answered. The GET's bytes
      // may still sit unread in the server's receive buffer when it closes, which makes the
      // close a reset (RST) rather than a FIN depending on how the bytes were split on the wire;
      // so this check tolerates either ending, and asserts only that no second response appears
      // and that the GET was never handled.
      val healthz200 =
        () =>
          a.metrics.counter(
            "scholarchain_http_requests_total",
            "route"  -> "GET /healthz",
            "status" -> "200"
          )
      val hz0       = healthz200()
      val pipelined =
        postHead ++ body ++ s"GET /healthz HTTP/1.1${crlf}Host: x$crlf$crlf".getBytes(ISO_8859_1)
      val (pBytes, pEnd) = readToEnd(a.port, pipelined, 4000)
      val pText          = new String(pBytes, ISO_8859_1)
      val pResps         = Raw.parse(pBytes)
      info(s"pipelined behind 401: end=$pEnd statuses=${pResps.map(_.status)}")
      assert(pEnd != SocketEnd.Timeout, s"the connection stayed open after the 401: $pText")
      // with a reset the 401 itself may be lost, so zero or one response, never a second one
      assert(pResps.size <= 1, s"the pipelined GET was answered: $pText")
      assert(pResps.forall(_.status == 401), pText)
      assert(pText.split("HTTP/1.1 ", -1).length - 1 <= 1, s"a second status line: $pText")
      assert(healthz200() == hz0, "the pipelined GET /healthz was handled")

      // a new connection works at once (this also proves the healthz counter label is live)
      assert(Raw.get(a.port, "/healthz").status == 200)
      assert(healthz200() == hz0 + 1, "the GET /healthz counter label did not move")
      // proves only that neither unauthenticated POST reached the query engine (both were
      // refused with 401 before admission); it says nothing about the pipelined GET
      assert(eng.started.get == 0)
    }
  }

  /** How a raw read loop ended: a clean close (read returned -1), a reset or other I/O error, or a
    * read timeout with the connection still open.
    */
  private enum SocketEnd:
    case Fin
    case Reset(message: String)
    case Timeout

  /** Sends `bytes` on a fresh loopback connection and reads until the connection ends. Unlike
    * `Raw.readAll`, a reset is reported as a reset, not as a close.
    */
  private def readToEnd(port: Int, bytes: Array[Byte], timeoutMs: Int): (Array[Byte], SocketEnd) =
    val s = new java.net.Socket()
    try
      s.connect(new java.net.InetSocketAddress("127.0.0.1", port), 2000)
      s.setSoTimeout(timeoutMs)
      val os = s.getOutputStream
      try
        os.write(bytes)
        os.flush()
      catch case _: java.io.IOException => () // an early close shows up in the read below
      val in  = s.getInputStream
      val out = new java.io.ByteArrayOutputStream()
      val buf = new Array[Byte](8192)
      val end =
        try
          var n = in.read(buf)
          while n >= 0 do
            out.write(buf, 0, n)
            n = in.read(buf)
          SocketEnd.Fin
        catch
          case _: java.net.SocketTimeoutException => SocketEnd.Timeout
          case e: java.io.IOException             =>
            SocketEnd.Reset(s"${e.getClass.getSimpleName}: ${e.getMessage}")
      (out.toByteArray, end)
    finally s.close()
