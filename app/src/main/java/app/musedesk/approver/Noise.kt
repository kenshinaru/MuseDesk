package app.musedesk.approver

import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/*
 * Noise_XX_25519_AESGCM_SHA256 sisi klien, porting dari ninetysix-approver work/noise.cjs.
 * Attestation VM di pesan 2 tidak diverifikasi (sama seperti aslinya); keaslian server
 * bertumpu pada TLS ke gateway.
 */

internal class CipherState(private val key: ByteArray) {
    private var counter = 0L

    private fun run(mode: Int, ad: ByteArray, data: ByteArray): ByteArray {
        // Nonce Noise untuk AES-GCM: 4 byte nol lalu penghitung 64-bit big-endian.
        val nonce = ByteArray(12)
        for (i in 0..7) nonce[4 + i] = (counter ushr (56 - 8 * i)).toByte()
        counter++
        return Cipher.getInstance("AES/GCM/NoPadding").run {
            init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
            updateAAD(ad)
            doFinal(data)
        }
    }

    fun encrypt(plain: ByteArray, ad: ByteArray = EMPTY) = run(Cipher.ENCRYPT_MODE, ad, plain)
    fun decrypt(sealed: ByteArray, ad: ByteArray = EMPTY) = run(Cipher.DECRYPT_MODE, ad, sealed)
}

internal val EMPTY = ByteArray(0)

private fun hmac(key: ByteArray, data: ByteArray): ByteArray =
    Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(key, "HmacSHA256")); doFinal(data) }

/** HKDF dua keluaran menurut spesifikasi Noise. */
private fun hkdf2(chainingKey: ByteArray, input: ByteArray): Pair<ByteArray, ByteArray> {
    val temp = hmac(chainingKey, input)
    val first = hmac(temp, byteArrayOf(1))
    return first to hmac(temp, first + 2)
}

internal class SymmetricState {
    private var chainingKey = NAME.toByteArray().copyOf(32)
    private var hash = chainingKey.copyOf()
    private var cipher: CipherState? = null

    init { mixHash(EMPTY) }

    fun mixHash(data: ByteArray) {
        hash = MessageDigest.getInstance("SHA-256").run { update(hash); digest(data) }
    }

    fun mixKey(input: ByteArray) {
        val (next, key) = hkdf2(chainingKey, input)
        chainingKey = next
        cipher = CipherState(key)
    }

    fun encryptAndHash(plain: ByteArray): ByteArray =
        (cipher?.encrypt(plain, hash) ?: plain).also(::mixHash)

    fun decryptAndHash(sealed: ByteArray): ByteArray =
        (cipher?.decrypt(sealed, hash) ?: sealed).also { mixHash(sealed) }

    /** Pasangan cipher (inisiator → server, server → inisiator). */
    fun split(): Pair<CipherState, CipherState> =
        hkdf2(chainingKey, EMPTY).let { CipherState(it.first) to CipherState(it.second) }

    private companion object { const val NAME = "Noise_XX_25519_AESGCM_SHA256" }
}

internal class NoiseInitiator(
    private val ephemeral: X25519.KeyPair = X25519.generate(),
    private val static: X25519.KeyPair = X25519.generate()
) {
    private val state = SymmetricState()
    private lateinit var remoteEphemeral: ByteArray

    fun message1(payload: ByteArray): ByteArray {
        state.mixHash(ephemeral.public)
        return ephemeral.public + state.encryptAndHash(payload)
    }

    fun readMessage2(message: ByteArray) {
        if (message.size < 96) throw ProtocolException("pesan handshake terlalu pendek")
        remoteEphemeral = message.copyOfRange(0, 32)
        state.mixHash(remoteEphemeral)
        state.mixKey(X25519.agree(ephemeral.private, remoteEphemeral))
        val remoteStatic = state.decryptAndHash(message.copyOfRange(32, 80))
        state.mixKey(X25519.agree(ephemeral.private, remoteStatic))
        state.decryptAndHash(message.copyOfRange(80, message.size))
    }

    fun message3(): ByteArray {
        val sealedStatic = state.encryptAndHash(static.public)
        state.mixKey(X25519.agree(static.private, remoteEphemeral))
        return sealedStatic + state.encryptAndHash(EMPTY)
    }

    fun split() = state.split()
}
