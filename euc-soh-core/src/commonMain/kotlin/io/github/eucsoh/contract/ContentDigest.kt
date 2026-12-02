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

import org.kotlincrypto.hash.sha2.SHA256

/**
 * Incremental SHA-256 over one file's **content**.
 *
 * This is the seam that keeps the archive container out of the contract: the caller
 * owns the stream (a ZIP entry, a folder walk, a network body) and pushes bytes in as
 * it reads them, so nothing ever has to hold a whole file in memory. The signature
 * covers file *contents*, never the container wrapping them, so re-packing an
 * extracted folder with any tool reproduces the same digests.
 *
 * Instances are single-use and stateful: [update] as many times as needed, then call
 * [hexDigest] exactly once. Do not reuse an instance for a second file.
 */
interface ContentDigest {
    /** Feed [length] bytes starting at [offset]. */
    fun update(input: ByteArray, offset: Int = 0, length: Int = input.size - offset)

    /** Lowercase hex SHA-256 of everything fed so far. */
    fun hexDigest(): String
}

/** A new streaming SHA-256. */
fun newContentDigest(): ContentDigest = KotlinCryptoContentDigest()

/** One-shot SHA-256 of [bytes], lowercase hex. */
fun sha256Hex(bytes: ByteArray): String = newContentDigest().apply { update(bytes) }.hexDigest()

private class KotlinCryptoContentDigest : ContentDigest {
    private val digest = SHA256()

    override fun update(input: ByteArray, offset: Int, length: Int) {
        digest.update(input, offset, length)
    }

    override fun hexDigest(): String = digest.digest().toHexLowercase()
}

internal fun ByteArray.toHexLowercase(): String {
    val out = StringBuilder(size * 2)
    for (b in this) {
        val v = b.toInt() and 0xFF
        out.append(HEX_DIGITS[v ushr 4]).append(HEX_DIGITS[v and 0x0F])
    }
    return out.toString()
}

private const val HEX_DIGITS = "0123456789abcdef"
