package com.cinesync.pro

import android.util.Base64
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * End-to-End AES-256-GCM encryption for CineSync Pro rooms.
 * - Key Derivation: PBKDF2WithHmacSHA256 (65,536 iterations) bound to Room Code + Room Password
 * - Packets (chat, voice notes, photos, movie links, sync, emojis): AES-256-GCM with fresh 96-bit IV + AAD
 * - Video Clips: Streaming 512 KB chunked AES-256-GCM (low RAM, authenticated per chunk)
 */
class RoomCrypto(roomCode: String, roomPassword: String) {

    private val normalizedCode = roomCode.trim().uppercase()
    private val aadBytes = "CSP:$normalizedCode".toByteArray(StandardCharsets.UTF_8)
    private val keySpec: SecretKeySpec
    private val secureRandom = SecureRandom()

    /** Pseudonymous topic hash derived from room code so raw codes aren't exposed in broker topics. */
    val topicId: String

    init {
        val md = MessageDigest.getInstance("SHA-256")
        val salt = md.digest("CineSyncPro:AES256GCM:v1:$normalizedCode".toByteArray(StandardCharsets.UTF_8))

        val topicHash = MessageDigest.getInstance("SHA-256")
            .digest("CineSyncPro:Topic:v1:$normalizedCode".toByteArray(StandardCharsets.UTF_8))
        topicId = topicHash.take(10).joinToString("") { "%02x".format(it) }

        val spec = PBEKeySpec(roomPassword.trim().toCharArray(), salt, 65_536, 256)
        val rawKey = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            .generateSecret(spec)
            .encoded
        spec.clearPassword()
        keySpec = SecretKeySpec(rawKey, "AES")
    }

    fun encryptString(plaintext: String): String {
        val iv = ByteArray(IV_LEN)
        secureRandom.nextBytes(iv)

        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, keySpec, GCMParameterSpec(GCM_TAG_BITS, iv))
        cipher.updateAAD(aadBytes)
        val cipherBytes = cipher.doFinal(plaintext.toByteArray(StandardCharsets.UTF_8))

        val combined = ByteArray(IV_LEN + cipherBytes.size)
        System.arraycopy(iv, 0, combined, 0, IV_LEN)
        System.arraycopy(cipherBytes, 0, combined, IV_LEN, cipherBytes.size)

        return PREFIX + Base64.encodeToString(combined, Base64.NO_WRAP)
    }

    /**
     * Strictly requires E2E1: prefix and valid GCM auth tag.
     * Returns null if plaintext, tampered, or decrypted with the wrong Room Password.
     */
    fun decryptString(payload: String): String? {
        if (!payload.startsWith(PREFIX)) return null
        return try {
            val combined = Base64.decode(payload.substring(PREFIX.length), Base64.DEFAULT)
            if (combined.size <= IV_LEN + 16) return null

            val iv = combined.copyOfRange(0, IV_LEN)
            val cipherBytes = combined.copyOfRange(IV_LEN, combined.size)

            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, keySpec, GCMParameterSpec(GCM_TAG_BITS, iv))
            cipher.updateAAD(aadBytes)
            val plain = cipher.doFinal(cipherBytes)
            String(plain, StandardCharsets.UTF_8)
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Encrypts a video file in 512 KB authenticated AES-256-GCM chunks so public file relays
     * only ever see random ciphertext and mobile RAM usage stays under 2 MB.
     */
    fun encryptFile(inputFile: File, outputFile: File): Boolean {
        return try {
            val baseIv = ByteArray(IV_LEN)
            secureRandom.nextBytes(baseIv)

            BufferedInputStream(FileInputStream(inputFile), 65_536).use { input ->
                DataOutputStream(BufferedOutputStream(FileOutputStream(outputFile), 65_536)).use { out ->
                    out.write(FILE_MAGIC)
                    out.write(baseIv)

                    val buffer = ByteArray(CHUNK_SIZE)
                    var chunkIndex = 0
                    while (true) {
                        val read = input.read(buffer)
                        if (read == -1) break
                        val chunkIv = deriveChunkIv(baseIv, chunkIndex)
                        val chunkAad = ByteBuffer.allocate(4).putInt(chunkIndex).array()

                        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                        cipher.init(Cipher.ENCRYPT_MODE, keySpec, GCMParameterSpec(GCM_TAG_BITS, chunkIv))
                        cipher.updateAAD(aadBytes)
                        cipher.updateAAD(chunkAad)
                        val enc = cipher.doFinal(buffer, 0, read)

                        out.writeInt(enc.size)
                        out.write(enc)
                        chunkIndex++
                    }
                    out.writeInt(0) // End-of-stream marker
                    out.flush()
                }
            }
            true
        } catch (_: Exception) {
            outputFile.delete()
            false
        }
    }

    fun decryptFile(inputFile: File, outputFile: File): Boolean {
        return try {
            DataInputStream(BufferedInputStream(FileInputStream(inputFile), 65_536)).use { input ->
                val magic = ByteArray(4)
                input.readFully(magic)
                if (!magic.contentEquals(FILE_MAGIC)) return false

                val baseIv = ByteArray(IV_LEN)
                input.readFully(baseIv)

                BufferedOutputStream(FileOutputStream(outputFile), 65_536).use { out ->
                    var chunkIndex = 0
                    while (true) {
                        val encLen = input.readInt()
                        if (encLen == 0) break
                        if (encLen < 17 || encLen > CHUNK_SIZE + 64) return false

                        val enc = ByteArray(encLen)
                        input.readFully(enc)

                        val chunkIv = deriveChunkIv(baseIv, chunkIndex)
                        val chunkAad = ByteBuffer.allocate(4).putInt(chunkIndex).array()

                        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                        cipher.init(Cipher.DECRYPT_MODE, keySpec, GCMParameterSpec(GCM_TAG_BITS, chunkIv))
                        cipher.updateAAD(aadBytes)
                        cipher.updateAAD(chunkAad)
                        val plain = cipher.doFinal(enc)
                        out.write(plain)
                        chunkIndex++
                    }
                    out.flush()
                }
            }
            true
        } catch (_: Exception) {
            outputFile.delete()
            false
        }
    }

    private fun deriveChunkIv(baseIv: ByteArray, chunkIndex: Int): ByteArray {
        val iv = baseIv.copyOf()
        iv[8] = (iv[8].toInt() xor ((chunkIndex ushr 24) and 0xFF)).toByte()
        iv[9] = (iv[9].toInt() xor ((chunkIndex ushr 16) and 0xFF)).toByte()
        iv[10] = (iv[10].toInt() xor ((chunkIndex ushr 8) and 0xFF)).toByte()
        iv[11] = (iv[11].toInt() xor (chunkIndex and 0xFF)).toByte()
        return iv
    }

    companion object {
        private const val PREFIX = "E2E1:"
        private const val IV_LEN = 12
        private const val GCM_TAG_BITS = 128
        private const val CHUNK_SIZE = 512 * 1024
        private val FILE_MAGIC = byteArrayOf('C'.code.toByte(), 'S'.code.toByte(), 'G'.code.toByte(), '1'.code.toByte())
    }
}
