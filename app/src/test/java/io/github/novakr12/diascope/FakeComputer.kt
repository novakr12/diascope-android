package io.github.novakr12.diascope

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

class Answer(
    val body: ByteArray = ByteArray(0),
    val type: String = "application/json",
    val code: Int = 200,
    val headers: Map<String, String> = emptyMap(),
    val length: Long? = body.size.toLong(),
    val delay: Long = 0,
) {
    constructor(text: String) : this(text.toByteArray())
}

private const val TOKEN_HEADER = "X-Diascope-Token"

class Question(val path: String, val headers: Map<String, String>) {
    val token: String? get() = headers[TOKEN_HEADER.lowercase()]
}

class FakeComputer(private val answer: (Question) -> Answer, token: String = "") : Closeable {
    private val server = ServerSocket(0, 50, InetAddress.getByName("localhost"))
    val address = Address("localhost", server.localPort, token)
    val questions = CopyOnWriteArrayList<Question>()

    private val accepting = thread(isDaemon = true) {
        while (!server.isClosed) {
            val socket = try {
                server.accept()
            } catch (_: IOException) {
                break
            }
            thread(isDaemon = true) { runCatching { socket.use(::serve) } }
        }
    }

    private fun serve(socket: Socket) {
        val input = socket.getInputStream().bufferedReader()
        val path = (input.readLine() ?: return).split(' ')[1]
        val headers = generateSequence { input.readLine()?.takeIf(String::isNotEmpty) }
            .associate { it.substringBefore(':').lowercase() to it.substringAfter(':').trim() }
        val question = Question(path, headers)
        questions += question
        val answer = answer(question)
        Thread.sleep(answer.delay)
        val head = buildString {
            append("HTTP/1.1 ${answer.code} Answer\r\nConnection: close\r\nContent-Type: ${answer.type}\r\n")
            answer.length?.let { append("Content-Length: $it\r\n") }
            answer.headers.forEach { (name, value) -> append("$name: $value\r\n") }
            append("\r\n")
        }
        socket.getOutputStream().run {
            write(head.toByteArray())
            write(answer.body)
            flush()
        }
    }

    override fun close() {
        server.close()
        accepting.join()
    }
}

fun picture(width: Int, height: Int, seed: Int): Bitmap {
    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    val hue = seed * 47 % 360f
    val colors = intArrayOf(Color.HSVToColor(floatArrayOf(hue, 0.35f, 0.9f)), Color.HSVToColor(floatArrayOf(hue + 30, 0.6f, 0.35f)))
    val paint = Paint()
    paint.shader = LinearGradient(0f, 0f, 0f, height.toFloat(), colors, null, Shader.TileMode.CLAMP)
    Canvas(bitmap).drawPaint(paint)
    return bitmap
}

fun jpeg(width: Int, height: Int, seed: Int = 1): ByteArray =
    ByteArrayOutputStream().also { picture(width, height, seed).compress(Bitmap.CompressFormat.JPEG, 80, it) }.toByteArray()
