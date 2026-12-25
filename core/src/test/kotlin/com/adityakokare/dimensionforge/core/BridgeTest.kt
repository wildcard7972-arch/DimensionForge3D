package com.adityakokare.dimensionforge.core

import org.junit.Assert.*
import org.junit.Test
import java.io.*
import java.net.Socket
import java.nio.file.Files

class BridgeTest {
    private fun withServer(block: (Int) -> Unit) {
        val server = BridgeServer(Session(Files.createTempDirectory("df").toFile(), null), "secret", 0)
        server.start()
        try { block(server.localPort) } finally { server.close() }
    }

    private fun http(port: Int, request: String): String = Socket("127.0.0.1", port).use {
        it.getOutputStream().write(request.toByteArray()); it.getInputStream().readBytes().decodeToString()
    }

    @Test fun authAndOrigin() = withServer { port ->
        assertTrue(http(port, "GET /state HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n").startsWith("HTTP/1.1 401"))
        assertTrue(http(port, "GET /state HTTP/1.1\r\nHost: 127.0.0.1\r\nOrigin: http://evil.test\r\nX-DF-Token: secret\r\n\r\n").startsWith("HTTP/1.1 403"))
        assertTrue(http(port, "GET /state HTTP/1.1\r\nHost: evil.test\r\nX-DF-Token: secret\r\n\r\n").startsWith("HTTP/1.1 403"))
        assertTrue(http(port, "GET /state HTTP/1.1\r\nHost: localhost\r\nAuthorization: Bearer secret\r\n\r\n").contains("\"ok\":true"))
    }

    @Test fun webSocketCommand() = withServer { port ->
        Socket("127.0.0.1", port).use { s ->
            s.getOutputStream().write("GET /ws?token=secret HTTP/1.1\r\nHost: 127.0.0.1\r\nSec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\n\r\n".toByteArray())
            val input = DataInputStream(s.getInputStream())
            val head = StringBuilder()
            while (!head.endsWith("\r\n\r\n")) head.append(input.readByte().toInt().toChar())
            assertTrue(head.contains("s3pPLMBiTxaQ9kYGzzhZRbK+xOo="))
            val msg = """{"id":1,"command":"spawn_asset","params":{"asset":"builtin:box"}}""".toByteArray()
            s.getOutputStream().write(byteArrayOf(0x81.toByte(), (0x80 or msg.size).toByte(), 0, 0, 0, 0) + msg)
            assertEquals(0x81, input.readUnsignedByte())
            var len = input.readUnsignedByte()
            if (len == 126) len = input.readUnsignedShort()
            val reply = ByteArray(len).also { input.readFully(it) }.decodeToString()
            assertTrue(reply, reply.contains("box_1") && reply.contains("\"id\":1"))
        }
    }
}
