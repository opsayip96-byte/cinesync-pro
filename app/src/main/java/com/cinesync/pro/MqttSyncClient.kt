package com.cinesync.pro

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * Pure-Kotlin MQTT 3.1.1 over TLS (port 8883) client.
 * Zero Android 12+ PendingIntent issues, zero server setup, global reach,
 * and supports retained room state so late joiners auto-sync immediately.
 */
class MqttSyncClient(
    private val roomCode: String,
    private val onConnected: () -> Unit,
    private val onDisconnected: (String) -> Unit,
    private val onStateReceived: (String) -> Unit,
    private val onChatReceived: (String) -> Unit,
    private val onReactionReceived: (String) -> Unit
) {
    private val host = "broker.emqx.io"
    private val port = 8883
    private val clientId = "csp_${UUID.randomUUID().toString().take(12)}"

    private val topicPrefix = "cinesyncpro/v1/room/${roomCode.uppercase()}"
    private val topicState = "$topicPrefix/state"
    private val topicChat = "$topicPrefix/chat"
    private val topicReact = "$topicPrefix/react"

    private val running = AtomicBoolean(false)
    private val connected = AtomicBoolean(false)

    private var socket: SSLSocket? = null
    private var outStream: DataOutputStream? = null
    private val writeLock = Any()

    private val ioExecutor = Executors.newSingleThreadExecutor()
    private val writeExecutor = Executors.newSingleThreadExecutor()
    private val pingScheduler = Executors.newSingleThreadScheduledExecutor()
    private var pingTask: ScheduledFuture<*>? = null

    fun start() {
        if (!running.compareAndSet(false, true)) return
        ioExecutor.execute { connectionLoop() }
    }

    fun stop() {
        running.set(false)
        connected.set(false)
        pingTask?.cancel(true)
        closeQuietly()
        ioExecutor.shutdownNow()
        writeExecutor.shutdownNow()
        pingScheduler.shutdownNow()
    }

    fun publishState(json: String) = publish(topicState, json, retain = true)
    fun publishChat(json: String) = publish(topicChat, json, retain = false)
    fun publishReaction(emoji: String) = publish(topicReact, emoji, retain = false)

    private fun connectionLoop() {
        var backoffMs = 1500L
        while (running.get()) {
            try {
                val factory = SSLSocketFactory.getDefault() as SSLSocketFactory
                val ssl = (factory.createSocket(host, port) as SSLSocket).apply {
                    soTimeout = 45_000
                    startHandshake()
                }
                socket = ssl
                val input = DataInputStream(ssl.inputStream)
                val output = DataOutputStream(ssl.outputStream)
                outStream = output

                sendConnect(output)
                val connAckHeader = input.readUnsignedByte()
                val remLen = readRemainingLength(input)
                val payload = ByteArray(remLen)
                readExact(input, payload)

                if ((connAckHeader and 0xF0) != 0x20 || payload.size < 2 || payload[1].toInt() != 0) {
                    throw IllegalStateException("Broker rejected connection")
                }

                sendSubscribe(output, listOf(topicState, topicChat, topicReact))
                connected.set(true)
                backoffMs = 1500L
                onConnected()

                pingTask?.cancel(true)
                pingTask = pingScheduler.scheduleAtFixedRate({
                    if (connected.get()) sendPing()
                }, 25, 25, TimeUnit.SECONDS)

                // Read loop
                while (running.get()) {
                    val header = input.readUnsignedByte()
                    val packetType = (header shr 4) and 0x0F
                    val flags = header and 0x0F
                    val length = readRemainingLength(input)
                    val body = ByteArray(length)
                    if (length > 0) readExact(input, body)

                    if (packetType == 3) { // PUBLISH
                        handlePublish(body, flags)
                    }
                }
            } catch (e: Exception) {
                connected.set(false)
                pingTask?.cancel(true)
                closeQuietly()
                if (running.get()) {
                    onDisconnected(e.message ?: "Reconnecting...")
                    try {
                        Thread.sleep(backoffMs)
                    } catch (_: InterruptedException) {
                        break
                    }
                    backoffMs = (backoffMs * 2).coerceAtMost(10_000L)
                }
            }
        }
    }

    private fun handlePublish(body: ByteArray, flags: Int) {
        if (body.size < 2) return
        val topicLen = ((body[0].toInt() and 0xFF) shl 8) or (body[1].toInt() and 0xFF)
        if (2 + topicLen > body.size) return
        val topic = String(body, 2, topicLen, StandardCharsets.UTF_8)
        var offset = 2 + topicLen
        val qos = (flags shr 1) and 0x03
        if (qos > 0) offset += 2
        if (offset > body.size) return
        val msg = String(body, offset, body.size - offset, StandardCharsets.UTF_8)

        when (topic) {
            topicState -> onStateReceived(msg)
            topicChat -> onChatReceived(msg)
            topicReact -> onReactionReceived(msg)
        }
    }

    private fun publish(topic: String, message: String, retain: Boolean) {
        if (!connected.get()) return
        writeExecutor.execute {
            try {
                val out = outStream ?: return@execute
                val baos = ByteArrayOutputStream()
                writeUtf8(baos, topic)
                baos.write(message.toByteArray(StandardCharsets.UTF_8))
                val body = baos.toByteArray()
                val headerByte = 0x30 or (if (retain) 0x01 else 0x00)
                synchronized(writeLock) {
                    out.writeByte(headerByte)
                    writeRemainingLength(out, body.size)
                    out.write(body)
                    out.flush()
                }
            } catch (_: Exception) {
                connected.set(false)
            }
        }
    }

    private fun sendConnect(out: DataOutputStream) {
        val baos = ByteArrayOutputStream()
        writeUtf8(baos, "MQTT")
        baos.write(4)    // Protocol Level 4 (MQTT 3.1.1)
        baos.write(0x02) // Clean Session
        baos.write(0)
        baos.write(40)   // Keep Alive 40s
        writeUtf8(baos, clientId)
        val body = baos.toByteArray()
        synchronized(writeLock) {
            out.writeByte(0x10)
            writeRemainingLength(out, body.size)
            out.write(body)
            out.flush()
        }
    }

    private fun sendSubscribe(out: DataOutputStream, topics: List<String>) {
        val baos = ByteArrayOutputStream()
        baos.write(0x00)
        baos.write(0x01) // Packet ID = 1
        for (t in topics) {
            writeUtf8(baos, t)
            baos.write(0x00) // QoS 0
        }
        val body = baos.toByteArray()
        synchronized(writeLock) {
            out.writeByte(0x82)
            writeRemainingLength(out, body.size)
            out.write(body)
            out.flush()
        }
    }

    private fun sendPing() {
        writeExecutor.execute {
            try {
                val out = outStream ?: return@execute
                synchronized(writeLock) {
                    out.writeByte(0xC0)
                    out.writeByte(0x00)
                    out.flush()
                }
            } catch (_: Exception) {
                connected.set(false)
            }
        }
    }

    private fun writeUtf8(out: ByteArrayOutputStream, text: String) {
        val bytes = text.toByteArray(StandardCharsets.UTF_8)
        out.write((bytes.size shr 8) and 0xFF)
        out.write(bytes.size and 0xFF)
        out.write(bytes)
    }

    private fun writeRemainingLength(out: DataOutputStream, length: Int) {
        var x = length
        do {
            var encodedByte = x % 128
            x /= 128
            if (x > 0) encodedByte = encodedByte or 0x80
            out.writeByte(encodedByte)
        } while (x > 0)
    }

    private fun readRemainingLength(input: DataInputStream): Int {
        var multiplier = 1
        var value = 0
        var digit: Int
        do {
            digit = input.readUnsignedByte()
            value += (digit and 127) * multiplier
            multiplier *= 128
            if (multiplier > 128 * 128 * 128 * 128) {
                throw IllegalStateException("Malformed Remaining Length")
            }
        } while ((digit and 128) != 0)
        return value
    }

    private fun readExact(input: DataInputStream, buffer: ByteArray) {
        var offset = 0
        while (offset < buffer.size) {
            val read = input.read(buffer, offset, buffer.size - offset)
            if (read == -1) throw EOFException("Stream closed")
            offset += read
        }
    }

    private fun closeQuietly() {
        try { socket?.close() } catch (_: Exception) {}
        socket = null
        outStream = null
    }
}
