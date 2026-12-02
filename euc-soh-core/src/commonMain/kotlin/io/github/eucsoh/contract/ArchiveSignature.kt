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

import org.kotlincrypto.macs.hmac.sha2.HmacSHA256

/**
 * HMAC-SHA256 over an already-canonical payload, plus the comparison rules that go
 * with it.
 *
 * The secret is always a parameter. Core never stores, derives or embeds one: the key
 * belongs to the application that ships it, which is what lets a future release move
 * to per-build or per-user keys without touching this contract.
 */
object ArchiveSignature {

    /** HMAC-SHA256 of [canonicalPayload] as lowercase hex. */
    fun sign(canonicalPayload: String, secret: String): String {
        val mac = HmacSHA256(secret.encodeToByteArray())
        mac.update(canonicalPayload.encodeToByteArray())
        return mac.doFinal().toHexLowercase()
    }

    /**
     * Recomputes the tag and compares it to [expectedHex] without leaking, through
     * timing, how many leading characters matched.
     *
     * An [expectedHex] that is not well-formed lowercase hex fails, as it must: a
     * tag that cannot be parsed is not a tag.
     */
    fun verify(canonicalPayload: String, secret: String, expectedHex: String): Boolean {
        val expected = expectedHex.decodeHexOrNull() ?: return false
        val actual = sign(canonicalPayload, secret).decodeHexOrNull() ?: return false
        return constantTimeEquals(expected, actual)
    }

    private fun constantTimeEquals(a: ByteArray, b: ByteArray): Boolean {
        if (a.size != b.size) return false
        var diff = 0
        for (i in a.indices) {
            diff = diff or (a[i].toInt() xor b[i].toInt())
        }
        return diff == 0
    }

    private fun String.decodeHexOrNull(): ByteArray? {
        if (length % 2 != 0) return null
        val out = ByteArray(length / 2)
        for (i in out.indices) {
            val hi = CharacterDigit.of(this[i * 2])
            val lo = CharacterDigit.of(this[i * 2 + 1])
            if (hi < 0 || lo < 0) return null
            out[i] = ((hi shl 4) or lo).toByte()
        }
        return out
    }

    private object CharacterDigit {
        fun of(c: Char): Int = when (c) {
            in '0'..'9' -> c - '0'
            in 'a'..'f' -> c - 'a' + 10
            else -> -1
        }
    }
}
