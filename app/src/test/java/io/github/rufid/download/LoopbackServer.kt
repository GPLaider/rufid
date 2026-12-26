package io.github.rufid.download

import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket

internal data class HttpReply(
    val status: Int,
    val body: ByteArray = ByteArray(0),
    val contentRange: String? = null,
)

private const val ACCEPT_TIMEOUT_MS = 10_000
private const val SOCKET_TIMEOUT_MS = 10_000
private const val JOIN_TIMEOUT_MS = 5_000L
private const val MAX_REQUEST_HEADER_BYTES = 64 * 1024

internal fun withHttpServer(reply: HttpReply, block: (String) -> Unit) {
    val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
    server.soTimeout = ACCEPT_TIMEOUT_MS
    val lock = Any()
    var activeSocket: Socket? = null
    var failure: Throwable? = null
    var responded = false
    val thread = Thread({
        try {
            server.accept().use { socket ->
                synchronized(lock) { activeSocket = socket }
                socket.soTimeout = SOCKET_TIMEOUT_MS
                readRequestHeaders(socket.getInputStream())
                val out = socket.getOutputStream()
                val reason = when (reply.status) {
                    200 -> "OK"
                    206 -> "Partial Content"
                    503 -> "Service Unavailable"
                    else -> "Status"
                }
                val headers = buildString {
                    append("HTTP/1.1 ${reply.status} $reason\r\n")
                    reply.contentRange?.let { append("Content-Range: $it\r\n") }
                    append("Content-Length: ${reply.body.size}\r\n")
                    append("Connection: close\r\n")
                    append("\r\n")
                }
                out.write(headers.toByteArray(Charsets.US_ASCII))
                out.flush()
                responded = true
                try {
                    out.write(reply.body)
                    out.flush()
                } catch (_: IOException) {
                    // The client may close early after rejecting the response or exceeding its read limit.
                }
            }
        } catch (error: Throwable) {
            failure = error
        } finally {
            synchronized(lock) { activeSocket = null }
        }
    }, "rufid-loopback-http")
    thread.isDaemon = true
    thread.start()

    var blockError: Throwable? = null
    try {
        block("http://127.0.0.1:${server.localPort}")
    } catch (error: Throwable) {
        blockError = error
    } finally {
        runCatching { server.close() }
    }

    thread.join(JOIN_TIMEOUT_MS)
    if (thread.isAlive) {
        synchronized(lock) { activeSocket }?.let { runCatching { it.close() } }
        thread.join(JOIN_TIMEOUT_MS)
    }
    if (thread.isAlive) {
        throw AssertionError("Loopback HTTP server did not finish within ${JOIN_TIMEOUT_MS}ms.")
    }
    if (blockError != null) {
        failure?.let { blockError.addSuppressed(it) }
        throw blockError
    }
    failure?.let { throw it }
    if (!responded) {
        throw AssertionError("Loopback HTTP server did not send a response.")
    }
}

private fun readRequestHeaders(input: InputStream) {
    val terminator = byteArrayOf('\r'.code.toByte(), '\n'.code.toByte(), '\r'.code.toByte(), '\n'.code.toByte())
    var matched = 0
    var bytesRead = 0
    while (matched < terminator.size) {
        val value = input.read()
        if (value < 0) throw IOException("Client closed before sending complete HTTP headers.")
        bytesRead++
        if (bytesRead > MAX_REQUEST_HEADER_BYTES) throw IOException("HTTP request headers too large.")
        val byte = value.toByte()
        matched = when {
            byte == terminator[matched] -> matched + 1
            byte == terminator[0] -> 1
            else -> 0
        }
    }
}
