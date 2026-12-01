package com.spektra.latent.mcp

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import org.json.JSONObject
import kotlin.concurrent.thread

/**
 * A small HTTP/1.1 server on a socket of its own: enough for one endpoint
 * that answers a POST with a body. It keeps connections open, and it notices
 * when the other side goes away while an answer is being made, which is how a
 * caller cancels.
 *
 * Nothing here is for the open internet: [start] is meant to be given a
 * loopback address, and what it serves decides who may call.
 */
class HttpServer(
    private val handler: suspend (HttpRequest) -> HttpResponse,
    /** How many bytes a request body may have. */
    private val maxBody: Int = 8 * 1024 * 1024,
    /** How long a connection may wait for its next request. */
    private val idleTimeoutMs: Long = 120_000,
    private val log: (String) -> Unit = {},
) {
    private var socket: ServerSocket? = null
    private var scope: CoroutineScope? = null
    private val connections = ConcurrentHashMap.newKeySet<Socket>()

    /** The port it listens on; 0 when it is not running. */
    val port: Int get() = socket?.takeIf { !it.isClosed }?.localPort ?: 0

    val isRunning: Boolean get() = port != 0

    /** Starts listening and returns the port, which is the one asked for unless that was 0. */
    fun start(address: InetAddress, port: Int = 0): Int {
        check(socket == null) { "the server is already running" }
        val server = ServerSocket()
        server.reuseAddress = true
        server.bind(InetSocketAddress(address, port), 16)
        socket = server
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        this.scope = scope
        scope.launch {
            while (true) {
                val client = try { server.accept() } catch (_: IOException) { break }
                launch { serve(client) }
            }
        }
        return server.localPort
    }

    fun stop() {
        socket?.close()
        socket = null
        scope?.cancel()
        scope = null
        connections.forEach { runCatching { it.close() } }
    }

    private suspend fun serve(client: Socket) = coroutineScope {
        connections += client
        try {
            client.tcpNoDelay = true
            val remote = client.remoteSocketAddress as? InetSocketAddress
            val peer = remote?.address?.hostAddress
            val connection = remote?.port ?: 0
            // The reader owns the input: it hands over whole requests, and ends the channel when the other side closes.
            val requests = Channel<HttpRequest?>(4)
            val reader = thread(isDaemon = true, name = "mcp-http-read") {
                try {
                    val input = BufferedInputStream(client.getInputStream(), 16 * 1024)
                    while (true) {
                        val request = readRequest(input, peer, connection)
                        // a null before any byte is the client leaving between requests
                        if (request == null) { requests.trySend(null); return@thread }
                        kotlinx.coroutines.runBlocking { requests.send(request) }
                    }
                } catch (e: BadRequest) {
                    runCatching { write(client.getOutputStream(), e.response(keepAlive = false)) }
                    requests.trySend(null)
                } catch (e: IOException) {
                    requests.trySend(null)
                } catch (e: Exception) {
                    requests.trySend(null)
                }
            }
            val output = BufferedOutputStream(client.getOutputStream(), 16 * 1024)
            var pending: HttpRequest? = null
            while (true) {
                val request = pending ?: withTimeoutOrNull(idleTimeoutMs) { requests.receiveCatching().getOrNull() } ?: break
                pending = null
                val arrived = System.nanoTime()
                // While the answer is made, the reader keeps watch: a closed connection is a request taken back.
                val watch = launch {
                    val next = requests.receiveCatching()
                    if (next.isClosed || next.getOrNull() == null) this@coroutineScope.cancel("the caller went away")
                    else pending = next.getOrNull()
                }
                val response = try {
                    handler(request)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    log("request ${request.method} ${request.path} was taken back after ${(System.nanoTime() - arrived) / 1_000_000} ms")
                    break
                } catch (e: Exception) {
                    log("request ${request.method} ${request.path} failed: $e")
                    HttpResponse.json(500, JSONObject().put("jsonrpc", Mcp.JSONRPC).put("id", JSONObject.NULL)
                        .put("error", JSONObject().put("code", Mcp.INTERNAL_ERROR).put("message", "The server could not answer.")))
                } finally {
                    watch.cancel()
                }
                val keepAlive = request.headers["connection"] != "close" && response.headers["connection"] != "close"
                write(output, if (keepAlive) response else response.withHeader("Connection", "close"))
                if (!keepAlive) break
            }
        } catch (e: IOException) {
            // the connection ended; nothing to answer
        } finally {
            connections -= client
            runCatching { client.close() }
        }
    }

    private fun HttpResponse.withHeader(name: String, value: String) = HttpResponse(status, body, contentType, headers + (name to value))

    private fun write(output: OutputStream, response: HttpResponse) {
        val head = StringBuilder()
            .append("HTTP/1.1 ").append(response.status).append(' ').append(reason(response.status)).append("\r\n")
            .append("Content-Length: ").append(response.body.size).append("\r\n")
        response.contentType?.let { head.append("Content-Type: ").append(it).append("\r\n") }
        response.headers.forEach { (name, value) -> head.append(name).append(": ").append(value).append("\r\n") }
        head.append("\r\n")
        synchronized(output) {
            output.write(head.toString().toByteArray(Charsets.ISO_8859_1))
            output.write(response.body)
            output.flush()
        }
    }

    private fun reason(status: Int) = when (status) {
        200 -> "OK"; 202 -> "Accepted"; 204 -> "No Content"; 400 -> "Bad Request"; 401 -> "Unauthorized"; 403 -> "Forbidden"
        404 -> "Not Found"; 405 -> "Method Not Allowed"; 413 -> "Content Too Large"; 415 -> "Unsupported Media Type"
        429 -> "Too Many Requests"; 500 -> "Internal Server Error"; 503 -> "Service Unavailable"
        else -> "Status"
    }

    /** A request that cannot be read as one. */
    class BadRequest(val status: Int, message: String) : IOException(message) {
        fun response(keepAlive: Boolean): HttpResponse {
            val body = JSONObject().put("jsonrpc", Mcp.JSONRPC).put("id", JSONObject.NULL)
                .put("error", JSONObject().put("code", if (status == 413) Mcp.INVALID_PARAMS else Mcp.INVALID_REQUEST).put("message", message))
            return HttpResponse.json(status, body).let { HttpResponse(it.status, it.body, it.contentType, mapOf("Connection" to if (keepAlive) "keep-alive" else "close")) }
        }
    }

    private fun readRequest(input: InputStream, peer: String?, connection: Int): HttpRequest? {
        // tolerate the empty lines some clients send before a request
        var line = asciiLine(input) ?: return null
        while (line.isEmpty()) { line = asciiLine(input) ?: return null }
        val parts = line.split(' ')
        if (parts.size != 3 || !parts[2].startsWith("HTTP/1.")) throw BadRequest(400, "Not an HTTP/1.1 request line")
        val method = parts[0].uppercase()
        val headers = HashMap<String, String>()
        var size = 0
        while (true) {
            val header = asciiLine(input) ?: throw BadRequest(400, "The request ended in its headers")
            if (header.isEmpty()) break
            size += header.length
            if (size > 64 * 1024) throw BadRequest(400, "The headers are too long")
            val colon = header.indexOf(':')
            if (colon <= 0) continue
            val name = header.substring(0, colon).trim().lowercase()
            val value = header.substring(colon + 1).trim()
            // a list header arrives as one line with commas
            headers[name] = headers[name]?.let { "$it, $value" } ?: value
        }
        val body = when {
            headers["transfer-encoding"]?.contains("chunked", ignoreCase = true) == true -> chunked(input)
            headers.containsKey("content-length") -> {
                val length = headers["content-length"]?.toLongOrNull() ?: throw BadRequest(400, "Content-Length is not a number")
                if (length < 0) throw BadRequest(400, "Content-Length must be nonnegative")
                if (length > maxBody) throw BadRequest(413, "The request body is too large")
                ByteArray(length.toInt()).also { var read = 0; while (read < it.size) { val n = input.read(it, read, it.size - read); if (n < 0) throw BadRequest(400, "The request ended in its body"); read += n } }
            }
            else -> ByteArray(0)
        }
        return HttpRequest(method, parts[1], headers, body, peer, connection)
    }

    private fun chunked(input: InputStream): ByteArray {
        val out = ByteArrayOutputStream()
        while (true) {
            val header = asciiLine(input) ?: throw BadRequest(400, "The request ended in a chunk")
            val length = header.substringBefore(';').trim().toIntOrNull(16) ?: throw BadRequest(400, "Not a chunk size")
            if (length == 0) {
                while (!asciiLine(input).isNullOrEmpty()) { /* trailers, which are not used */ }
                break
            }
            if (length < 0) throw BadRequest(400, "A chunk size must be nonnegative")
            if (length > maxBody - out.size()) throw BadRequest(413, "The request body is too large")
            val chunk = ByteArray(length)
            var read = 0
            while (read < length) { val n = input.read(chunk, read, length - read); if (n < 0) throw BadRequest(400, "The request ended in a chunk"); read += n }
            out.write(chunk)
            if (asciiLine(input) != "") throw BadRequest(400, "A chunk must end with a line break")
        }
        return out.toByteArray()
    }

    /** One line of a request as ASCII text, without its end; null when there is nothing more to read. */
    private fun asciiLine(input: InputStream): String? {
        val out = ByteArrayOutputStream(80)
        while (true) {
            val b = input.read()
            if (b < 0) return if (out.size() == 0) null else out.toString("ISO-8859-1")
            if (b == '\n'.code) break
            if (out.size() > 32 * 1024) throw BadRequest(400, "A line of the request is too long")
            out.write(b)
        }
        var text = out.toString("ISO-8859-1")
        if (text.endsWith("\r")) text = text.dropLast(1)
        return text
    }
}
