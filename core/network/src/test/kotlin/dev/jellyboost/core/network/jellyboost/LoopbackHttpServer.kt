package dev.jellyboost.core.network.jellyboost

import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/**
 * A plain HTTP/1.1 server on the loopback interface, one request per connection. Exists so the production
 * client — its OkHttp dispatcher, its network interceptor, real redirect hops — runs end to end in a JVM test.
 */
internal class LoopbackHttpServer : AutoCloseable {
    class Seen(
        val path: String,
        val headers: Map<String, String>,
    )

    class Answer(
        val code: Int,
        val body: String = "",
        val headers: Map<String, String> = emptyMap(),
    )

    private val socket = ServerSocket(0, BACKLOG, InetAddress.getLoopbackAddress())

    val origin: String = "http://127.0.0.1:${socket.localPort}"

    val seen: MutableList<Seen> = CopyOnWriteArrayList()

    /** Called on the server's thread; may block to hold a response back. */
    @Volatile
    var handler: (Seen) -> Answer = { Answer(404) }

    private val acceptor =
        thread(isDaemon = true, name = "loopback-http") {
            while (!socket.isClosed) {
                val connection = runCatching { socket.accept() }.getOrNull() ?: break
                thread(isDaemon = true) { serve(connection) }
            }
        }

    private fun serve(connection: Socket) {
        connection.use {
            val reader = BufferedReader(InputStreamReader(it.getInputStream(), Charsets.ISO_8859_1))
            val requestLine = reader.readLine() ?: return
            val headers =
                generateSequence { reader.readLine()?.takeIf(String::isNotEmpty) }
                    .associate { line -> line.substringBefore(':').lowercase() to line.substringAfter(':').trim() }
            val request = Seen(path = requestLine.split(' ')[1], headers = headers)
            seen += request
            val answer = runCatching { handler(request) }.getOrElse { Answer(500) }
            val body = answer.body.toByteArray()
            val head =
                buildString {
                    append("HTTP/1.1 ${answer.code} X\r\n")
                    answer.headers.forEach { (name, value) -> append("$name: $value\r\n") }
                    append("Content-Type: application/json\r\n")
                    append("Content-Length: ${body.size}\r\n")
                    append("Connection: close\r\n\r\n")
                }
            runCatching {
                it.getOutputStream().apply {
                    write(head.toByteArray(Charsets.ISO_8859_1))
                    write(body)
                    flush()
                }
            }
        }
    }

    override fun close() {
        socket.close()
        acceptor.join(JOIN_TIMEOUT_MS)
    }

    private companion object {
        const val BACKLOG = 16
        const val JOIN_TIMEOUT_MS = 2_000L
    }
}
