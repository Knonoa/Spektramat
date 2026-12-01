package com.spektra.latent.mcp

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URL

/** The socket under the protocol: what a client on the same machine goes through. */
class HttpServerTest {
    private fun open(port: Int, path: String = "/mcp") = URL("http://127.0.0.1:$port$path").openConnection() as HttpURLConnection

    private fun HttpURLConnection.post(body: String, chunked: Boolean = false): Pair<Int, String> {
        requestMethod = "POST"
        doOutput = true
        if (chunked) setChunkedStreamingMode(256)
        setRequestProperty("Content-Type", "application/json")
        connectTimeout = 10_000
        readTimeout = 10_000
        val out: OutputStream = outputStream
        out.write(body.toByteArray(Charsets.UTF_8))
        out.close()
        val stream = if (responseCode < 400) inputStream else errorStream
        return responseCode to stream?.bufferedReader()?.use { it.readText() }.orEmpty()
    }

    @Test fun aConnectionStaysOpenForTheNextRequest() = runBlocking {
        val connections = HashSet<Int>()
        val server = HttpServer(handler = { request ->
            connections += request.connection
            HttpResponse.json(200, JSONObject().put("path", request.path.substringBefore('?')).put("body", String(request.body, Charsets.UTF_8))
                .put("bytes", request.body.size).put("peer", request.peer))
        })
        val port = server.start(InetAddress.getLoopbackAddress(), 0)
        try {
            val first = open(port).post("{\"a\":1}")
            assertEquals(200, first.first)
            val one = JSONObject(first.second)
            assertEquals("{\"a\":1}", one.getString("body"))
            assertEquals("127.0.0.1", one.getString("peer"))
            // a second request on the same connection, as a client that keeps it open sends
            val two = JSONObject(open(port).post("{\"b\":2}").second)
            assertEquals("{\"b\":2}", two.getString("body"))
            assertEquals("both requests came in on one connection", 1, connections.size)
            // and a path with a query is still the endpoint
            assertEquals("/mcp", JSONObject(open(port, "/mcp?x=1").post("{}").second).getString("path"))
        } finally {
            server.stop()
        }
        assertEquals(0, server.port)
    }

    @Test fun aBodyThatArrivesInChunksIsReadWhole() = runBlocking {
        val server = HttpServer(handler = { request -> HttpResponse.json(200, JSONObject().put("length", request.body.size)) })
        val port = server.start(InetAddress.getLoopbackAddress(), 0)
        try {
            val (status, text) = open(port).post("x".repeat(5000), chunked = true)
            assertEquals(200, status)
            assertEquals(5000, JSONObject(text).getInt("length"))
        } finally {
            server.stop()
        }
    }

    @Test fun aCallerThatGivesUpTakesItsRequestBack() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val takenBack = CompletableDeferred<Unit>()
        val server = HttpServer(handler = {
            started.complete(Unit)
            try {
                // works until it is taken back
                CompletableDeferred<Unit>().await()
            } finally {
                takenBack.complete(Unit)
            }
            HttpResponse.json(200, "{}")
        })
        val port = server.start(InetAddress.getLoopbackAddress(), 0)
        try {
            val connection = open(port)
            connection.readTimeout = 800
            val gaveUp = runCatching { connection.post("{\"slow\":true}") }.exceptionOrNull()
            assertTrue("the client gave up: $gaveUp", gaveUp is SocketTimeoutException)
            withTimeout(10_000) { started.await() }
            // the client stopped waiting and closed; the work on its request ends
            withTimeout(10_000) { takenBack.await() }
        } finally {
            server.stop()
        }
    }

    @Test fun aBodyTooLargeAndALineThatIsNoRequestAreRefused() = runBlocking {
        val server = HttpServer(handler = { HttpResponse.json(200, "{}") }, maxBody = 1024)
        val port = server.start(InetAddress.getLoopbackAddress(), 0)
        try {
            assertEquals(413, open(port).post("y".repeat(4000)).first)
            Socket("127.0.0.1", port).use { socket ->
                socket.soTimeout = 10_000
                socket.getOutputStream().apply { write("NOT A REQUEST\r\n\r\n".toByteArray()); flush() }
                val status = socket.getInputStream().bufferedReader().readLine() ?: ""
                assertTrue(status, status.startsWith("HTTP/1.1 400"))
            }
            // and the server is still there for the next one
            assertEquals(200, open(port).post("{}").first)
            delay(50)
        } finally {
            server.stop()
        }
    }
}
