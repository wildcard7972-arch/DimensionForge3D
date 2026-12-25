package com.adityakokare.dimensionforge.core

import java.io.*
import java.net.*
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.*

/** Loopback-only HTTP + WebSocket bridge. Every command needs the token. */
class BridgeServer(private val session: Session, private val token: String, private val port: Int = 8765) : Closeable {
    private var server: ServerSocket? = null
    private val pool = ThreadPoolExecutor(0, 8, 30, TimeUnit.SECONDS, SynchronousQueue())
    private val open = ConcurrentHashMap.newKeySet<Socket>()

    val localPort get() = server?.localPort ?: -1

    fun start() {
        val s = ServerSocket()
        s.reuseAddress = true
        s.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), port))
        server = s
        Thread({
            while (!s.isClosed) {
                val c = try { s.accept() } catch (e: IOException) { break }
                open += c
                try { pool.execute { serve(c) } } catch (e: RejectedExecutionException) { drop(c) }
            }
        }, "df-bridge").start()
    }

    override fun close() {
        server?.close()
        open.toList().forEach(::drop)
        pool.shutdownNow()
    }

    private fun drop(c: Socket) { open -= c; try { c.close() } catch (_: IOException) {} }

    private fun serve(c: Socket) {
        try {
            c.soTimeout = 15_000
            val input = BufferedInputStream(c.getInputStream())
            val out = BufferedOutputStream(c.getOutputStream())
            val request = readLine(input)?.split(' ') ?: return
            if (request.size < 2) return
            val headers = HashMap<String, String>()
            while (true) {
                val line = readLine(input) ?: return
                if (line.isEmpty()) break
                require(headers.size < 64) { "Too many headers" }
                headers[line.substringBefore(':').trim().lowercase()] = line.substringAfter(':', "").trim()
            }
            handle(c, request[0], request[1], headers, input, out)
        } catch (_: Exception) {
            // Malformed or dropped connection: just close it.
        } finally {
            drop(c)
        }
    }

    private fun handle(c: Socket, method: String, target: String, h: Map<String, String>, input: InputStream, out: OutputStream) {
        val path = target.substringBefore('?')
        // Browsers always send Origin on cross-site requests; refusing it (and foreign Host
        // names) stops web pages and DNS rebinding from reaching the bridge.
        val host = h["host"]?.substringBefore(':')
        if (h["origin"] != null || (host != null && host != "127.0.0.1" && host != "localhost"))
            return respond(out, 403, node("ok" to false, "error" to "Forbidden origin"))
        if (method == "GET" && path == "/health") return respond(out, 200, node("ok" to true, "app" to "DimensionForge"))

        var given = h["x-df-token"] ?: h["authorization"]?.removePrefix("Bearer ")
        if (given == null && path == "/ws") given = Regex("[?&]token=([A-Za-z0-9_-]+)").find(target)?.groupValues?.get(1)
        if (given == null || !MessageDigest.isEqual(given.toByteArray(), token.toByteArray()))
            return respond(out, 401, node("ok" to false, "error" to "Missing or wrong token"))

        when {
            method == "GET" && path == "/state" -> respond(out, 200, session.execute("get_scene_state"))
            method == "GET" && path == "/ws" -> websocket(c, h, input, out)
            method == "POST" && path == "/command" -> {
                val length = h["content-length"]?.toIntOrNull() ?: return respond(out, 411, node("ok" to false, "error" to "Content-Length required"))
                if (length !in 0..MAX) return respond(out, 413, node("ok" to false, "error" to "Body too large"))
                val body = input.readNBytesCompat(length)
                respond(out, 200, dispatch(String(body, Charsets.UTF_8)))
            }
            else -> respond(out, 404, node("ok" to false, "error" to "Not found"))
        }
    }

    private fun dispatch(text: String): Map<String, Any?> = try {
        val m = Json.obj(text)
        @Suppress("UNCHECKED_CAST")
        val params = m["params"] as? Map<String, Any?> ?: emptyMap()
        val reply = LinkedHashMap(session.execute(m.str("command"), params))
        if (m["id"] != null) reply["id"] = m["id"]
        reply
    } catch (e: Exception) {
        node("ok" to false, "error" to "Bad request: ${e.message}")
    }

    private fun respond(out: OutputStream, code: Int, body: Map<String, Any?>) {
        val bytes = Json.write(body).toByteArray()
        out.write("HTTP/1.1 $code ${if (code == 200) "OK" else "Error"}\r\nContent-Type: application/json\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray())
        out.write(bytes)
        out.flush()
    }

    private fun websocket(c: Socket, h: Map<String, String>, input: InputStream, out: OutputStream) {
        val key = h["sec-websocket-key"] ?: return respond(out, 400, node("ok" to false, "error" to "Not a WebSocket request"))
        val accept = Base64.getEncoder().encodeToString(
            MessageDigest.getInstance("SHA-1").digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").toByteArray()))
        out.write("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: $accept\r\n\r\n".toByteArray())
        out.flush()
        c.soTimeout = 10 * 60_000
        val d = DataInputStream(input)
        while (true) {
            val b0 = d.readUnsignedByte(); val b1 = d.readUnsignedByte()
            if (b0 and 0x80 == 0 || b1 and 0x80 == 0) return // fragmented or unmasked: not supported
            var len = (b1 and 0x7f).toLong()
            if (len == 126L) len = d.readUnsignedShort().toLong() else if (len == 127L) len = d.readLong()
            if (len !in 0..MAX.toLong()) return
            val mask = ByteArray(4).also { d.readFully(it) }
            val data = ByteArray(len.toInt()).also { d.readFully(it) }
            for (i in data.indices) data[i] = (data[i].toInt() xor mask[i % 4].toInt()).toByte()
            when (b0 and 0x0f) {
                1 -> frame(out, 1, Json.write(dispatch(String(data, Charsets.UTF_8))).toByteArray())
                8 -> { frame(out, 8, ByteArray(0)); return }
                9 -> frame(out, 10, data)
                10 -> {}
                else -> return
            }
        }
    }

    private fun frame(out: OutputStream, opcode: Int, data: ByteArray) {
        val d = DataOutputStream(out)
        d.writeByte(0x80 or opcode)
        when {
            data.size < 126 -> d.writeByte(data.size)
            data.size < 65536 -> { d.writeByte(126); d.writeShort(data.size) }
            else -> { d.writeByte(127); d.writeLong(data.size.toLong()) }
        }
        d.write(data)
        d.flush()
    }

    private fun readLine(input: InputStream): String? {
        val sb = StringBuilder()
        while (true) {
            val b = input.read()
            if (b < 0) return null
            if (b == '\n'.code) return sb.toString().trimEnd('\r')
            require(sb.length < 8192) { "Header too long" }
            sb.append(b.toChar())
        }
    }

    private fun InputStream.readNBytesCompat(n: Int): ByteArray {
        val a = ByteArray(n); var at = 0
        while (at < n) { val r = read(a, at, n - at); if (r < 0) throw EOFException(); at += r }
        return a
    }

    private companion object { const val MAX = 1 shl 20 }
}
