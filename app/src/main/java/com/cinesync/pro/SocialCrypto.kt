package com.cinesync.pro

import android.util.Base64
import java.nio.charset.StandardCharsets
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Pure Android JCA End-to-End Encryption (ECDH secp256r1 + AES-256-GCM).
 * Private keys stay strictly inside app-private storage; the broker only sees authenticated ciphertext.
 */
object SocialCrypto {
    private val rng = SecureRandom()

    fun generateKeyPair(): Pair<String, String> {
        val kpg = KeyPairGenerator.getInstance("EC")
        kpg.initialize(ECGenParameterSpec("secp256r1"), rng)
        val kp = kpg.generateKeyPair()
        val pubB64 = Base64.encodeToString(kp.public.encoded, Base64.NO_WRAP)
        val privB64 = Base64.encodeToString(kp.private.encoded, Base64.NO_WRAP)
        return pubB64 to privB64
    }

    fun sha256Hex(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(input.toByteArray(StandardCharsets.UTF_8))
        val sb = StringBuilder(digest.size * 2)
        for (b in digest) sb.append(String.format("%02x", b))
        return sb.toString()
    }

    fun idHash(friendId: String): String = sha256Hex("uid:${friendId.uppercase()}").take(28)

    fun pairTopicHash(idA: String, idB: String): String {
        val a = idA.uppercase()
        val b = idB.uppercase()
        val (lo, hi) = if (a <= b) a to b else b to a
        return sha256Hex("pair:$lo:$hi").take(32)
    }

    fun derivePairKey(myPrivB64: String, peerPubB64: String, idA: String, idB: String): ByteArray? {
        return try {
            val kf = KeyFactory.getInstance("EC")
            val priv = kf.generatePrivate(PKCS8EncodedKeySpec(Base64.decode(myPrivB64, Base64.NO_WRAP)))
            val pub = kf.generatePublic(X509EncodedKeySpec(Base64.decode(peerPubB64, Base64.NO_WRAP)))
            val ka = KeyAgreement.getInstance("ECDH")
            ka.init(priv)
            ka.doPhase(pub, true)
            val rawSecret = ka.generateSecret()

            val a = idA.uppercase()
            val b = idB.uppercase()
            val (lo, hi) = if (a <= b) a to b else b to a
            val md = MessageDigest.getInstance("SHA-256")
            md.update(rawSecret)
            md.update("cinesync-social-e2ee-v1:$lo:$hi".toByteArray(StandardCharsets.UTF_8))
            md.digest()
        } catch (_: Exception) {
            null
        }
    }

    fun safetyFingerprint(key32: ByteArray?): String {
        if (key32 == null) return "UNVERIFIED"
        val hex = sha256Hex(Base64.encodeToString(key32, Base64.NO_WRAP)).uppercase().take(16)
        return "${hex.substring(0, 4)} •${hex.substring(4, 8)} • ${hex.substring(8, 12)} •${hex.substring(12, 16)}"
    }

    fun encrypt(key32: ByteArray, plaintext: String): String {
        val iv = ByteArray(12).also { rng.nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key32, "AES"), GCMParameterSpec(128, iv))
        val ct = cipher.doFinal(plaintext.toByteArray(StandardCharsets.UTF_8))
        val combined = ByteArray(iv.size + ct.size)
        System.arraycopy(iv, 0, combined, 0, iv.size)
        System.arraycopy(ct, 0, combined, iv.size, ct.size)
        return Base64.encodeToString(combined, Base64.NO_WRAP)
    }

    fun decrypt(key32: ByteArray, payloadB64: String): String? {
        return try {
            val combined = Base64.decode(payloadB64, Base64.NO_WRAP)
            if (combined.size < 29) return null
            val iv = combined.copyOfRange(0, 12)
            val ct = combined.copyOfRange(12, combined.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key32, "AES"), GCMParameterSpec(128, iv))
            String(cipher.doFinal(ct), StandardCharsets.UTF_8)
        } catch (_: Exception) {
            null
        }
    }
}
