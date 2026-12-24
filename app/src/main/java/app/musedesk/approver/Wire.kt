package app.musedesk.approver

import java.io.ByteArrayOutputStream
import java.security.SecureRandom

/* Codec protobuf minimal + pembungkus RPC gateway, porting dari work/noise.cjs. */

internal class ProtocolException(message: String) : Exception(message)

internal class ProtoWriter {
    private val out = ByteArrayOutputStream()

    private fun raw(value: Long) {
        var rest = value
        while (rest and 0x7f.inv() != 0L) {
            out.write((rest.toInt() and 0x7f) or 0x80)
            rest = rest ushr 7
        }
        out.write(rest.toInt())
    }

    fun varint(field: Int, value: Long) = apply { raw(field.toLong() shl 3); raw(value) }
    fun bytes(field: Int, value: ByteArray) = apply {
        raw((field.toLong() shl 3) or 2)
        raw(value.size.toLong())
        out.write(value)
    }
    fun text(field: Int, value: String) = bytes(field, value.toByteArray())
    fun build(): ByteArray = out.toByteArray()
}

/** Hanya menyimpan varint dan length-delimited; jenis lain dilewati. */
internal class ProtoReader(data: ByteArray) {
    private val numbers = HashMap<Int, Long>()
    private val blobs = HashMap<Int, ByteArray>()

    init {
        var at = 0
        fun varint(): Long {
            var value = 0L
            var shift = 0
            while (true) {
                if (at >= data.size || shift > 63) throw ProtocolException("varint rusak")
                val byte = data[at++].toInt()
                value = value or ((byte and 0x7f).toLong() shl shift)
                if (byte and 0x80 == 0) return value
                shift += 7
            }
        }
        while (at < data.size) {
            val key = varint()
            val field = (key ushr 3).toInt()
            val size = when ((key and 7).toInt()) {
                0 -> { numbers.putIfAbsent(field, varint()); 0L }
                1 -> 8L
                2 -> varint()
                5 -> 4L
                else -> throw ProtocolException("wire type tidak dikenal")
            }
            if (size < 0 || size > data.size - at) throw ProtocolException("panjang field rusak")
            if ((key and 7) == 2L) blobs.putIfAbsent(field, data.copyOfRange(at, at + size.toInt()))
            at += size.toInt()
        }
    }

    fun number(field: Int): Long = numbers[field] ?: 0L
    fun blob(field: Int): ByteArray? = blobs[field]
}

internal class RpcFrame(val streamId: Long, val status: Int?, val body: ByteArray, val end: Boolean, val reset: Boolean)

/** Kanal terenkripsi setelah handshake. Tiap pesan masuk wajib didekripsi berurutan. */
internal class NoiseTransport(private val send: CipherState, private val receive: CipherState) {
    private class Pending(val total: Int) { val parts = HashMap<Int, ByteArray>(); var size = 0 }

    private val random = SecureRandom()
    private val pending = HashMap<Long, Pending>()
    private var nextStream = 1L

    fun request(
        method: String, path: String, headers: List<Pair<String, String>>, body: ByteArray,
        service: Long = SENTINEL
    ): Pair<Long, List<ByteArray>> {
        val stream = nextStream++
        val request = ProtoWriter().text(1, method).text(2, path).apply {
            headers.forEach { (key, value) ->
                bytes(3, ProtoWriter().text(1, key).text(2, value).build())
            }
        }.bytes(4, body).varint(5, 1).build()
        return stream to seal(service, ProtoWriter().varint(1, stream).bytes(2, request).build())
    }

    /** Beri tahu server bahwa jawaban [stream] tidak ditunggu lagi (kode 1 = CANCELLED). */
    fun reset(stream: Long, service: Long): List<ByteArray> =
        seal(service, ProtoWriter().varint(1, stream).bytes(5, ProtoWriter().varint(1, 1).build()).build())

    private fun seal(service: Long, frame: ByteArray): List<ByteArray> {
        val payload = ProtoWriter().varint(1, service).bytes(2, frame).build()
        val chunkId = random.nextLong()
        val total = (payload.size + MAX_CHUNK - 1) / MAX_CHUNK
        return (0 until total).map { index ->
            val part = payload.copyOfRange(index * MAX_CHUNK, minOf((index + 1) * MAX_CHUNK, payload.size))
            send.encrypt(
                ProtoWriter().varint(1, chunkId).varint(2, index.toLong())
                    .varint(3, total.toLong()).bytes(4, part).build()
            )
        }
    }

    /** null bila potongan pesannya belum lengkap atau jenisnya tidak dipakai. */
    fun read(sealed: ByteArray): RpcFrame? {
        val message = assemble(ProtoReader(receive.decrypt(sealed))) ?: return null
        val frame = ProtoReader(ProtoReader(message).blob(1) ?: throw ProtocolException("respons kosong"))
        val stream = frame.number(1)
        frame.blob(3)?.let(::ProtoReader)?.let {
            return RpcFrame(stream, it.number(1).toInt(), it.blob(3) ?: EMPTY, it.number(4) == 1L, false)
        }
        frame.blob(4)?.let(::ProtoReader)?.let {
            return RpcFrame(stream, null, it.blob(1) ?: EMPTY, it.number(2) == 1L, false)
        }
        return if (frame.blob(5) != null) RpcFrame(stream, null, EMPTY, end = true, reset = true) else null
    }

    private fun assemble(chunk: ProtoReader): ByteArray? {
        val id = chunk.number(1)
        val index = chunk.number(2).toInt()
        val total = chunk.number(3).toInt().coerceAtLeast(1)
        if (total > MAX_PARTS || index !in 0 until total) throw ProtocolException("potongan pesan rusak")
        val entry = pending.getOrPut(id) { Pending(total) }
        val part = chunk.blob(4) ?: EMPTY
        if (entry.parts.put(index, part) == null) entry.size += part.size
        if (pending.size > MAX_PARTS) throw ProtocolException("terlalu banyak pesan tertunda")
        if (entry.parts.size < entry.total) return null
        pending.remove(id)
        return ByteArrayOutputStream(entry.size).apply {
            for (i in 0 until entry.total) write(entry.parts[i] ?: throw ProtocolException("potongan pesan hilang"))
        }.toByteArray()
    }

    companion object {
        private const val MAX_CHUNK = 65_489
        private const val MAX_PARTS = 64
        /** Layanan di gateway: daemon=0 (chat/sesi), sentinel=1 (approval), vault=2, authd=3. */
        const val DAEMON = 0L
        const val SENTINEL = 1L
    }
}
