/*
 * EUC SoH Kotlin - State of Health analysis for Electric Unicycles
 * Copyright (C) 2026  Gauthier LE BARTZ LYAN
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as
 * published by the Free Software Foundation, either version 3 of the
 * License, or (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Affero General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package io.github.eucsoh.contract

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Known-answer tests for the SHA-256 seam.
 *
 * The vectors are the published FIPS 180-4 ones plus a 200 KB blob whose digest was
 * computed with CPython `hashlib` and cross-checked with OpenSSL. They are here because
 * the implementation behind [ContentDigest] is a third-party library: if it ever changes
 * — or a target stops resolving it — the digests stored in existing archives must still
 * come out identical.
 */
class ContentDigestTest {

    @Test
    fun `sha256 of empty input`() {
        assertEquals(SHA_256_OF_EMPTY, sha256Hex(ByteArray(0)))
    }

    @Test
    fun `sha256 of abc`() {
        assertEquals(SHA_256_OF_ABC, sha256Hex("abc".encodeToByteArray()))
    }

    @Test
    fun `streaming in chunks equals one shot`() {
        val blob = blob()
        val oneShot = sha256Hex(blob)

        val streamed = newContentDigest()
        var offset = 0
        while (offset < blob.size) {
            val length = minOf(8192, blob.size - offset)
            streamed.update(blob, offset, length)
            offset += length
        }
        assertEquals(oneShot, streamed.hexDigest())
    }

    @Test
    fun `offset and length are honoured`() {
        val blob = blob()
        val padded = ByteArray(100) { 0xFF.toByte() } + blob + ByteArray(37) { 0x00 }
        val partial = newContentDigest()
        partial.update(padded, 100, blob.size)
        assertEquals(SHA_256_OF_BLOB, partial.hexDigest())
    }

    @Test
    fun `digest of the 200 kb corpus sample`() {
        assertEquals(SHA_256_OF_BLOB, sha256Hex(blob()))
    }

    @Test
    fun `hex output is lowercase and 64 characters`() {
        val hex = sha256Hex("x".encodeToByteArray())
        assertEquals(64, hex.length)
        assertEquals(hex.lowercase(), hex)
    }

    private fun blob(): ByteArray {
        val out = ByteArray(256 * 800)
        for (i in out.indices) out[i] = (i % 256).toByte()
        return out
    }

    companion object {
        private const val SHA_256_OF_EMPTY = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"
        private const val SHA_256_OF_ABC = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
        private const val SHA_256_OF_BLOB = "8c6627e25bfbdef2bba5abc03123ea8e9b60d892f7f180a8b9b5079fb3233c54"
    }
}
