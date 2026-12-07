// SPDX-License-Identifier: MIT
package com.shingwong.sure.android

/**
 * Binary chunk framing shared with `bridge-js`.
 *
 * Layout: magic `SU` (2) + version (1) + type (1) + header length (2, big
 * endian) + UTF-8 JSON header + payload. The header is `{id?, port, handle,
 * seq}`. `maxFrameBytes` is the payload cap; the header is separately bounded.
 */
object BridgeFrame {
    const val MAGIC_0: Byte = 0x53
    const val MAGIC_1: Byte = 0x55
    const val VERSION: Byte = 1
    const val TYPE_CHUNK: Byte = 1
    const val PREFIX_BYTES = 6
    const val MAX_HEADER_BYTES = 4096
    const val MAX_IDENTIFIER_LENGTH = 128

    data class Chunk(
        val id: Long?,
        val port: String,
        val handle: String,
        val seq: Long,
        val payload: ByteArray,
    )

    fun encode(
        id: Long?,
        port: String,
        handle: String,
        seq: Long,
        payload: ByteArray,
    ): ByteArray {
        validateIdentifier("port", port)
        validateIdentifier("handle", handle)
        require(seq >= 0) { "seq must be non-negative" }
        require(id == null || id >= 0) { "id must be non-negative" }
        val headerMap = BridgeJson.obj(
            "port" to port,
            "handle" to handle,
            "seq" to seq,
        )
        if (id != null) headerMap["id"] = id
        val header = BridgeJson.stringify(headerMap).toByteArray(Charsets.UTF_8)
        if (header.size > MAX_HEADER_BYTES) {
            throw BridgeException(BridgeErrors.FRAME_TOO_LARGE, "binary frame header exceeds 4 KiB")
        }
        val out = ByteArray(PREFIX_BYTES + header.size + payload.size)
        out[0] = MAGIC_0
        out[1] = MAGIC_1
        out[2] = VERSION
        out[3] = TYPE_CHUNK
        out[4] = ((header.size ushr 8) and 0xff).toByte()
        out[5] = (header.size and 0xff).toByte()
        header.copyInto(out, destinationOffset = PREFIX_BYTES)
        payload.copyInto(out, destinationOffset = PREFIX_BYTES + header.size)
        return out
    }

    fun decode(bytes: ByteArray, maxPayloadBytes: Int): Chunk {
        if (bytes.size < PREFIX_BYTES) {
            throw BridgeException(BridgeErrors.BRIDGE_PROTOCOL, "binary frame is shorter than its prefix")
        }
        if (bytes[0] != MAGIC_0 || bytes[1] != MAGIC_1) {
            throw BridgeException(BridgeErrors.BRIDGE_PROTOCOL, "binary frame magic mismatch")
        }
        if (bytes[2] != VERSION) {
            throw BridgeException(BridgeErrors.BRIDGE_PROTOCOL, "unsupported binary frame version")
        }
        if (bytes[3] != TYPE_CHUNK) {
            throw BridgeException(BridgeErrors.BRIDGE_PROTOCOL, "unsupported binary frame type")
        }
        val headerLength = ((bytes[4].toInt() and 0xff) shl 8) or (bytes[5].toInt() and 0xff)
        if (headerLength <= 0 || headerLength > MAX_HEADER_BYTES) {
            throw BridgeException(BridgeErrors.BRIDGE_PROTOCOL, "invalid binary frame header length")
        }
        if (PREFIX_BYTES + headerLength > bytes.size) {
            throw BridgeException(BridgeErrors.BRIDGE_PROTOCOL, "truncated binary frame header")
        }
        val payloadLength = bytes.size - PREFIX_BYTES - headerLength
        if (payloadLength > maxPayloadBytes) {
            throw BridgeException(
                BridgeErrors.FRAME_TOO_LARGE,
                "binary frame payload $payloadLength exceeds $maxPayloadBytes",
            )
        }
        val header = try {
            BridgeJson.parse(
                String(bytes, PREFIX_BYTES, headerLength, Charsets.UTF_8),
            )
        } catch (error: IllegalArgumentException) {
            throw BridgeException(BridgeErrors.BRIDGE_PROTOCOL, "binary frame header is not valid JSON", error)
        }
        val map = BridgeJson.asObject(header)
            ?: throw BridgeException(BridgeErrors.BRIDGE_PROTOCOL, "binary frame header must be an object")
        val port = BridgeJson.string(map["port"]) ?: throw BridgeException(
            BridgeErrors.BRIDGE_PROTOCOL,
            "binary frame port is invalid",
        )
        val handle = BridgeJson.string(map["handle"]) ?: throw BridgeException(
            BridgeErrors.BRIDGE_PROTOCOL,
            "binary frame handle is invalid",
        )
        validateIdentifier("port", port)
        validateIdentifier("handle", handle)
        val seq = BridgeJson.long(map["seq"])?.takeIf { it >= 0 } ?: throw BridgeException(
            BridgeErrors.BRIDGE_PROTOCOL,
            "binary frame sequence is invalid",
        )
        val id = map["id"]?.let {
            BridgeJson.long(it)?.takeIf { value -> value >= 0 } ?: throw BridgeException(
                BridgeErrors.BRIDGE_PROTOCOL,
                "binary frame request id is invalid",
            )
        }
        val payload = bytes.copyOfRange(PREFIX_BYTES + headerLength, bytes.size)
        return Chunk(id = id, port = port, handle = handle, seq = seq, payload = payload)
    }

    private fun validateIdentifier(name: String, value: String) {
        if (value.isEmpty() || value.length > MAX_IDENTIFIER_LENGTH) {
            throw BridgeException(BridgeErrors.BRIDGE_PROTOCOL, "binary frame $name is invalid")
        }
    }
}
