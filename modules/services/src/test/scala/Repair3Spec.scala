package scholarchain.services

import java.io.ByteArrayOutputStream
import java.net.{InetSocketAddress, Socket, SocketTimeoutException}
import java.nio.charset.StandardCharsets.ISO_8859_1
import org.scalatest.funsuite.AnyFunSuite
import scholarchain.rag.AnswerStatus
import scholarchain.storage.Clock

/** Feature tests of the Phase 10 repair 3 (code-reviewer round 3, human decision "abort only large
  * bodies"). FAKES only; loopback sockets only.
  */
class Repair3Spec extends AnyFunSuite:
  import Harness.*

  private def answered(id: String) = Answers.make(AnswerStatus.Answered, queryId = id)
  private def eng                  = StubEngine((_, id) => answered(id))

  /** Bytes read until EOF (closed = true) or `readMs` of silence (closed = false). */
  private final case class RawOut(text: String, closed: Boolean):
    def statuses: List[Int] =
      "HTTP/1\\.1 (\\d{3}) ".r.findAllMatchIn(text).map(_.group(1).toInt).toList

  private def raw(port: Int, bytes: Array[Byte], readMs: Int = 4000): RawOut =
    val s = new Socket()
    try
      s.connect(new InetSocketAddress("127.0.0.1", port), 2000)
      s.setSoTimeout(readMs)
      val os = s.getOutputStream
      try
        os.write(bytes)
        os.flush()
      catch case _: java.io.IOException => ()
      val in     = s.getInputStream
      val out    = ByteArrayOutputStream()
      val buf    = new Array[Byte](8192)
      var closed = false
      try
        var n = in.read(buf)
        while n >= 0 do
          out.write(buf, 0, n)
          n = in.read(buf)
        closed = true
      catch
        case _: SocketTimeoutException => ()
        case _: java.io.IOException    => closed = true
      RawOut(new String(out.toByteArray, ISO_8859_1), closed)
    finally s.close()

  private def post(extra: String, body: Array[Byte], contentLength: Long): Array[Byte] =
    (s"POST /v1/query HTTP/1.1\r\nHost: x\r\n$extra" +
      s"Content-Type: application/json\r\nContent-Length: $contentLength\r\n\r\n")
      .getBytes(ISO_8859_1) ++ body

  private val AuthLine = s"Authorization: Bearer $Token\r\n"

  // ------------------------------------------------------------------ MAJOR-R3-1
  test(
    "R3-1: 401 and 413 for bodies just under the drain limit are received reliably (50 rounds)"
  ) {
    withApp(eng) { h =>
      val limit = h.app.settings.drainLimitBytes
      val body  = ("{\"question\":\"" + "a" * (limit - 200) + "\"}").getBytes(ISO_8859_1)
      assert(body.length < limit && body.length > h.app.settings.maxBodyBytes)
      for i <- 1 to 50 do
        val unauth = raw(h.app.port, post("", body, body.length.toLong))
        assert(unauth.statuses == List(401), s"round $i, unauthenticated: ${unauth.text.take(200)}")
        assert(unauth.text.contains("\"code\":\"unauthorized\""), s"round $i")
        assert(unauth.closed)
        val big = raw(h.app.port, post(AuthLine, body, body.length.toLong))
        assert(big.statuses == List(413), s"round $i, over maxBodyBytes: ${big.text.take(200)}")
        assert(big.text.contains("\"code\":\"payload_too_large\""), s"round $i")
      assert(h.app.metrics.counter("scholarchain_http_drained_unread_body_total") == 100)
      assert(h.app.metrics.counter("scholarchain_http_aborted_unread_body_total") == 0)
    }
  }

  test("R3-1: a chunked body over the limit is drained when small, so the 413 arrives") {
    withApp(eng) { h =>
      val payload = "{\"question\":\"" + "a" * 3000 + "\"}"
      val chunk   = f"${payload.length}%x\r\n$payload\r\n0\r\n\r\n"
      val req     = (s"POST /v1/query HTTP/1.1\r\nHost: x\r\n$AuthLine" +
        "Content-Type: application/json\r\nTransfer-Encoding: chunked\r\n\r\n" + chunk)
        .getBytes(ISO_8859_1)
      for i <- 1 to 20 do
        val r = raw(h.app.port, req)
        assert(r.statuses == List(413), s"round $i: ${r.text.take(200)}")
    }
  }

  test("R3-1: a declared body over the drain limit is still aborted at once") {
    withApp(eng) { h =>
      val t0 = System.currentTimeMillis()
      val r  = raw(h.app.port, post(AuthLine, "{\"q".getBytes(ISO_8859_1), 10L * 1024 * 1024))
      assert(r.statuses == List(413), r.text)
      assert(r.closed)
      assert(System.currentTimeMillis() - t0 < 2000)
      assert(h.app.metrics.counter("scholarchain_http_aborted_unread_body_total") == 1)
    }
  }

  test("R3-1: a stalled small body is aborted after the drain deadline; /healthz stays up") {
    val s = Harness.settings.copy(requestThreads = 4, probeReserveThreads = 1, maxSyncWaits = 3)
    withApp(eng, settings = s) { h =>
      // unauthenticated: never admitted, so only the drain deadline can free the worker
      val stalled = post("", "{\"questio".getBytes(ISO_8859_1), 100)
      val t0      = System.currentTimeMillis()
      val one     = raw(h.app.port, stalled, 3000)
      val took    = System.currentTimeMillis() - t0
      assert(one.statuses == List(401), one.text)
      assert(one.closed, "the stalled connection was held open")
      assert(took >= s.drainTimeoutMs - 50 && took < 2000, s"took $took ms")
      // many stalled uploads at once cannot take the server down
      val socks = (1 to s.requestThreads + 2).toList.map { _ =>
        val k = new Socket()
        k.connect(new InetSocketAddress("127.0.0.1", h.app.port), 2000)
        k.getOutputStream.write(stalled)
        k.getOutputStream.flush()
        k
      }
      try
        val hz = raw(
          h.app.port,
          "GET /healthz HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n".getBytes(ISO_8859_1),
          3000
        )
        assert(hz.statuses == List(200), hz.text)
      finally socks.foreach(k => scala.util.Try(k.close()))
    }
  }

  test("R3-1 keep-alive: a fully read POST then a GET on the same connection give two responses") {
    withApp(eng) { h =>
      val body = s"""{"question": "${Fx.Breadth}"}""".getBytes(ISO_8859_1)
      val req  = post(AuthLine, body, body.length.toLong) ++
        "GET /healthz HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n".getBytes(ISO_8859_1)
      val r = raw(h.app.port, req)
      assert(r.statuses == List(200, 200), r.text.take(400))
      assert(r.closed)
    }
  }

  test("R3-1 keep-alive: two pipelined GETs give two responses") {
    withApp(eng) { h =>
      val req = ("GET /healthz HTTP/1.1\r\nHost: x\r\n\r\n" +
        "GET /healthz HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n").getBytes(ISO_8859_1)
      val r = raw(h.app.port, req)
      assert(r.statuses == List(200, 200), r.text.take(400))
    }
  }

  // ------------------------------------------------------------------ MINOR-R3-1
  test("R3-1 minor: after an aborted request, stop with a grace period returns quickly") {
    val settings = Harness.settings
    val app      = Application(
      settings,
      eng,
      Some(GraphStore.of(Fx.graph(), Fx.neptune, Fx.runId)),
      Authenticator(settings.auth, () => Some(Token)),
      Clock.system,
      _ => (),
      () => 0.0
    )
    app.start()
    var stopped = false
    try
      val r = raw(app.port, post(AuthLine, "{\"q".getBytes(ISO_8859_1), 10L * 1024 * 1024))
      assert(r.statuses == List(413) && r.closed)
      Thread.sleep(300) // let the drain thread finish the aborted exchange
      val t0 = System.currentTimeMillis()
      app.stop(5)
      stopped = true
      val took = System.currentTimeMillis() - t0
      assert(took < 3000, s"stop(5) took $took ms: an aborted exchange is still counted in flight")
    finally if !stopped then app.stop(0)
  }
