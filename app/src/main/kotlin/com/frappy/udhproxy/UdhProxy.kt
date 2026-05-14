package com.frappy.udhproxy

import android.util.Log
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

object UdhProxy {

    private const val TAG = "UdhProxy"
    const val DEFAULT_PORT = 8080

    @Volatile var port: Int = DEFAULT_PORT
        private set
    val running = AtomicBoolean(false)
    val forged = AtomicInteger(0)
    val forwarded = AtomicInteger(0)
    val tunneled = AtomicInteger(0)
    val errors = AtomicInteger(0)
    @Volatile var lastEvent: String = ""
        private set

    private var serverSocket: ServerSocket? = null
    private val pool = Executors.newFixedThreadPool(8) { r ->
        Thread(r, "udh-proxy").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY
        }
    }

    @Synchronized
    fun start(p: Int = DEFAULT_PORT): Boolean {
        if (running.get()) return true
        val ss = try {
            ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress(p))
            }
        } catch (e: Exception) {
            note("bind :$p failed: ${e.message}", error = true)
            return false
        }
        serverSocket = ss
        port = p
        running.set(true)
        note("listening on :$p")
        Thread({ acceptLoop(ss) }, "udh-accept").start()
        return true
    }

    @Synchronized
    fun stop() {
        if (!running.compareAndSet(true, false)) return
        try { serverSocket?.close() } catch (_: Exception) {}
        serverSocket = null
        note("stopped")
    }

    private fun acceptLoop(ss: ServerSocket) {
        while (running.get()) {
            val client = try {
                ss.accept()
            } catch (e: Exception) {
                if (running.get()) note("accept: ${e.message}", error = true)
                break
            }
            pool.execute { handle(client) }
        }
    }

    private fun handle(client: Socket) {
        client.soTimeout = 30_000
        try {
            val cin = BufferedInputStream(client.getInputStream())
            val cout = client.getOutputStream()

            val requestLine = readLine(cin) ?: return
            val parts = requestLine.split(' ', limit = 3)
            if (parts.size < 3) return
            val method = parts[0]
            val target = parts[1]

            val headers = ArrayList<String>(16)
            while (true) {
                val line = readLine(cin) ?: return
                if (line.isEmpty()) break
                headers += line
            }

            if (method.equals("CONNECT", ignoreCase = true)) {
                tunnel(client, cin, cout, target); return
            }

            val url = try { URL(target) } catch (_: Exception) {
                badRequest(cout, "non-absolute URI"); return
            }
            val host = url.host
            val tport = if (url.port == -1) (if (url.protocol == "https") 443 else 80) else url.port
            val pathQuery = buildString {
                append(if (url.path.isNullOrEmpty()) "/" else url.path)
                if (!url.query.isNullOrEmpty()) { append('?'); append(url.query) }
            }
            val contentLength = headers
                .firstOrNull { it.startsWith("Content-Length:", ignoreCase = true) }
                ?.substringAfter(':')?.trim()?.toIntOrNull() ?: 0
            val body = if (contentLength > 0) readExact(cin, contentLength) else ByteArray(0)

            if (host == "api.sunmi.com" && url.path.contains("/manage/app/udh/")) {
                val service = url.query?.split('&')
                    ?.firstOrNull { it.startsWith("service=") }
                    ?.substringAfter('=')
                forgeUdh(cout, service)
                forged.incrementAndGet()
                note("forged $service")
                return
            }

            forward(method, host, tport, pathQuery, headers, body, cout)
        } catch (e: Exception) {
            errors.incrementAndGet()
            note("handle: ${e.message}", error = true)
        } finally {
            try { client.close() } catch (_: Exception) {}
        }
    }

    private fun tunnel(client: Socket, cin: InputStream, cout: OutputStream, hostPort: String) {
        val colon = hostPort.indexOf(':')
        val host = if (colon < 0) hostPort else hostPort.substring(0, colon)
        val tport = if (colon < 0) 443 else hostPort.substring(colon + 1).toIntOrNull() ?: 443
        val upstream = try {
            Socket().apply {
                soTimeout = 60_000
                connect(InetSocketAddress(host, tport), 10_000)
            }
        } catch (e: Exception) {
            cout.write("HTTP/1.1 502 Bad Gateway\r\nConnection: close\r\n\r\n".toByteArray())
            cout.flush()
            errors.incrementAndGet()
            note("dial $host:$tport: ${e.message}", error = true)
            return
        }
        cout.write("HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray())
        cout.flush()
        tunneled.incrementAndGet()
        note("tunnel $host:$tport")
        val up = Thread { pump(cin, upstream.getOutputStream()) }
        val down = Thread { pump(upstream.getInputStream(), cout) }
        up.start(); down.start()
        up.join(); down.join()
        try { upstream.close() } catch (_: Exception) {}
        try { client.close() } catch (_: Exception) {}
    }

    private fun forward(
        method: String,
        host: String,
        port: Int,
        pathQuery: String,
        headers: List<String>,
        body: ByteArray,
        cout: OutputStream,
    ) {
        val upstream = try {
            Socket().apply {
                soTimeout = 30_000
                connect(InetSocketAddress(host, port), 10_000)
            }
        } catch (e: Exception) {
            cout.write("HTTP/1.1 502 Bad Gateway\r\nConnection: close\r\n\r\n".toByteArray())
            cout.flush()
            errors.incrementAndGet()
            note("dial $host:$port: ${e.message}", error = true)
            return
        }
        try {
            val tout = upstream.getOutputStream()
            val sb = StringBuilder(256)
            sb.append(method).append(' ').append(pathQuery).append(" HTTP/1.1\r\n")
            var sawHost = false
            for (h in headers) {
                if (h.startsWith("Proxy-Connection", ignoreCase = true)) continue
                if (h.startsWith("Connection", ignoreCase = true)) continue
                if (h.startsWith("Host:", ignoreCase = true)) sawHost = true
                sb.append(h).append("\r\n")
            }
            if (!sawHost) sb.append("Host: ").append(host).append("\r\n")
            sb.append("Connection: close\r\n\r\n")
            tout.write(sb.toString().toByteArray())
            if (body.isNotEmpty()) tout.write(body)
            tout.flush()
            pump(upstream.getInputStream(), cout)
            forwarded.incrementAndGet()
            note("→ $host$pathQuery")
        } finally {
            try { upstream.close() } catch (_: Exception) {}
        }
    }

    private fun forgeUdh(out: OutputStream, service: String?) {
        val data = when (service) {
            "/getDebugChannelInfo" -> "{\"channel\":\"sunmi\"}"
            "/isOpenDebug" -> "{\"openDebug\":2}"
            "/loginAndUploadInfo" -> {
                val ts = System.currentTimeMillis() / 1000 + 10L * 365 * 24 * 3600
                "{\"overdue\":$ts,\"channelName\":\"sunmi\",\"debugName\":\"developer\"}"
            }
            "/uploadDeveloperInfo", "/queryVerificationCode2" -> "null"
            else -> "null"
        }
        val body = "{\"code\":1,\"data\":$data,\"msg\":\"\",\"page\":0}".toByteArray()
        val head = ("HTTP/1.1 200 OK\r\n" +
            "Content-Type: application/json; charset=utf-8\r\n" +
            "Content-Length: ${body.size}\r\n" +
            "Connection: close\r\n\r\n").toByteArray()
        out.write(head); out.write(body); out.flush()
    }

    private fun badRequest(out: OutputStream, msg: String) {
        val body = msg.toByteArray()
        out.write(("HTTP/1.1 400 Bad Request\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n").toByteArray())
        out.write(body); out.flush()
    }

    private fun pump(src: InputStream, dst: OutputStream) {
        val buf = ByteArray(8192)
        try {
            while (true) {
                val n = src.read(buf)
                if (n <= 0) break
                dst.write(buf, 0, n)
                dst.flush()
            }
        } catch (_: Exception) {}
    }

    private fun readLine(input: InputStream): String? {
        val baos = ByteArrayOutputStream(128)
        var prev = -1
        while (true) {
            val c = input.read()
            if (c == -1) return if (baos.size() == 0) null else baos.toString("ISO-8859-1")
            if (prev == '\r'.code && c == '\n'.code) {
                val arr = baos.toByteArray()
                return String(arr, 0, arr.size - 1, Charsets.ISO_8859_1)
            }
            baos.write(c)
            prev = c
        }
    }

    private fun readExact(input: InputStream, n: Int): ByteArray {
        val out = ByteArray(n)
        var read = 0
        while (read < n) {
            val r = input.read(out, read, n - read)
            if (r < 0) break
            read += r
        }
        return out
    }

    private fun note(msg: String, error: Boolean = false) {
        if (error) Log.w(TAG, msg) else Log.i(TAG, msg)
        lastEvent = msg
    }
}
