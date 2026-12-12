package com.jinof.apm

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.Closeable
import java.io.DataInputStream
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

internal data class HttpRequest(val header: String, val body: String) {
    val path get() = header.split(' ', limit = 3)[1]
}

internal data class MockResponse(val status: Int, val body: String)

internal fun chatReply(content: String, finish: String = "stop", role: String? = null): String {
    val message = JSONObject().put("role", role).put("content", content)
    val choice = JSONObject().put("finish_reason", finish).put("message", message)
    return JSONObject().put("choices", JSONArray().put(choice)).toString()
}

internal fun <T> withJpeg(data: String, read: (Bitmap) -> T): T {
    val bytes = Base64.decode(data, Base64.NO_WRAP)
    val bitmap = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
    return try { read(bitmap) } finally { bitmap.recycle() }
}

/** One request per connection. Only the parallel workflows accept concurrent clients. */
internal abstract class MockApiServer<T>(
    private val waitSeconds: Long,
    private val timeout: Int = 5_000,
    private val joinMillis: Long = 3_000,
    private val concurrent: Boolean = false,
    private val allowDisconnect: Boolean = false,
    holdResponse: Boolean = true,
) : Closeable {
    private val server = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
    val endpoint = "http://127.0.0.1:${server.localPort}/v1"
    val requests = CopyOnWriteArrayList<T>()
    val release = CountDownLatch(if (holdResponse) 1 else 0)
    val responded = CountDownLatch(1)
    val running = AtomicInteger()
    val peak = AtomicInteger()
    @Volatile var status = 200
    private val failure = AtomicReference<Throwable?>()
    private val workers = mutableListOf<Thread>()
    private val acceptor = thread(name = "apm-mock-api") {
        try {
            while (!server.isClosed) {
                val client = server.accept()
                if (concurrent) workers += thread { serve(client) } else serve(client)
            }
        } catch (error: Throwable) {
            if (error !is SocketException || !server.isClosed) failure.compareAndSet(null, error)
        }
    }

    protected abstract fun parse(request: HttpRequest): T
    protected abstract fun reply(request: T, number: Int): MockResponse
    protected open fun sent(request: T) {}
    open fun cancelRelease() = release.countDown()

    private fun read(socket: Socket): HttpRequest {
        socket.soTimeout = timeout
        val input = DataInputStream(socket.getInputStream().buffered())
        val header = StringBuilder()
        while (!header.endsWith("\r\n\r\n")) {
            header.append(input.readUnsignedByte().toChar())
            check(header.length < 16_384)
        }
        val length = header.lines().firstOrNull { it.startsWith("Content-Length:", true) }
            ?.substringAfter(':')?.trim()?.toInt() ?: 0
        check(length in 0..2_097_152)
        val bytes = ByteArray(length)
        input.readFully(bytes)
        return HttpRequest(header.toString(), String(bytes, Charsets.UTF_8))
    }

    private fun serve(socket: Socket) {
        try {
            socket.use {
                val request = parse(read(socket))
                peak.accumulateAndGet(running.incrementAndGet(), ::maxOf)
                try {
                    val number = synchronized(requests) {
                        requests.add(request)
                        requests.size
                    }
                    check(release.await(waitSeconds, TimeUnit.SECONDS))
                    val (code, body) = reply(request, number)
                    val data = body.toByteArray()
                    try {
                        socket.getOutputStream().apply {
                            write("HTTP/1.1 $code Mock\r\nContent-Type: application/json\r\nContent-Length: ${data.size}\r\nConnection: close\r\n\r\n".toByteArray())
                            write(data)
                            flush()
                        }
                        sent(request)
                    } catch (error: SocketException) {
                        if (!allowDisconnect) throw error
                    } finally { responded.countDown() }
                } finally { running.decrementAndGet() }
            }
        } catch (error: Throwable) {
            // Cancelling a parallel annotation can close the connection while it is in flight.
            if (concurrent && error is IOException) return
            if (error !is SocketException || !server.isClosed) failure.compareAndSet(null, error)
        }
    }

    override fun close() {
        cancelRelease()
        server.close()
        acceptor.join(joinMillis)
        check(!acceptor.isAlive)
        for (worker in workers) {
            worker.join(joinMillis)
            check(!worker.isAlive)
        }
        failure.get()?.let { throw AssertionError("Mock API failed", it) }
    }
}
