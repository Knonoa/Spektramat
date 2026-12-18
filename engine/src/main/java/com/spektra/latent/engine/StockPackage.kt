package com.spektra.latent.engine

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.security.DigestInputStream
import java.security.DigestOutputStream
import java.security.MessageDigest

/** Single-stock transport. Fixed framing (no archive paths or decompression), bounded
 * UTF-8 metadata, optional original cube bytes, SHA-256 over the entire envelope. */
object StockPackage {
    private val magic = "SPEKFILM\u0001".toByteArray()
    internal const val MAX_METADATA = 32768
    internal const val MAX_CUBE = 16L * 1024 * 1024

    fun write(output: OutputStream, metadata: String, size: Long, payload: InputStream?) {
        val bytes = metadata.toByteArray()
        require(bytes.size in 1..MAX_METADATA && size in 0..MAX_CUBE && (size == 0L) == (payload == null))
        val digest = MessageDigest.getInstance("SHA-256")
        val data = DataOutputStream(DigestOutputStream(output, digest))
        data.write(magic); data.writeInt(bytes.size); data.writeInt(size.toInt()); data.write(bytes)
        if (payload != null) {
            copyExactly(payload, data, size.toInt())
            require(payload.read() == -1)
        }
        output.write(digest.digest())
    }

    fun read(input: InputStream, payload: OutputStream): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val data = DataInputStream(DigestInputStream(input, digest))
        require(ByteArray(magic.size).also(data::readFully).contentEquals(magic))
        val length = data.readInt()
        val size = data.readInt()
        require(length in 1..MAX_METADATA && size.toLong() in 0..MAX_CUBE)
        val json = ByteArray(length).also(data::readFully)
        copyExactly(data, payload, size)
        val hash = digest.digest()
        val trailer = ByteArray(32).also { DataInputStream(input).readFully(it) }
        require(MessageDigest.isEqual(hash, trailer) && input.read() == -1)
        return json.decodeToString(throwOnInvalidSequence = true)
    }

    private fun copyExactly(input: InputStream, output: OutputStream, size: Int) {
        val buf = ByteArray(65536)
        var remaining = size
        while (remaining > 0) {
            val n = input.read(buf, 0, minOf(remaining, buf.size))
            require(n > 0)
            output.write(buf, 0, n)
            remaining -= n
        }
    }
}
