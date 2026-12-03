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
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Checking a container's entries against a signed manifest. */
class FileSetVerifierTest {

    private val pdf = "%PDF-1.4 sample\n%%EOF\n".encodeToByteArray()
    private val csv = "timestamp,current,voltage\n2026-02-08T14:43:03,12.1,83.9\n".encodeToByteArray()
    private val dbb = byteArrayOf(0, 1, 2) + "dbb".encodeToByteArray() + byteArrayOf(-1)

    private val manifest = ArchiveManifest(
        app = ArchiveManifest.APP_EUC_SOH,
        appVersionCode = 108,
        wheelMac = "AA:BB:CC:DD:EE:FF",
        files = listOf(
            ArchiveFileEntry("soh-Foot.pdf", sha256Hex(pdf)),
            ArchiveFileEntry("EUC World/run.csv", sha256Hex(csv)),
            ArchiveFileEntry("café.dbb", sha256Hex(dbb))
        )
    )

    private val goodDigests = mapOf(
        "soh-Foot.pdf" to sha256Hex(pdf),
        "EUC World/run.csv" to sha256Hex(csv),
        "café.dbb" to sha256Hex(dbb)
    )

    @Test
    fun `a matching set of entries is valid`() {
        assertEquals(IntegrityResult.Valid, verifyFileSet(manifest, goodDigests, UndeclaredEntryPolicy.Reject))
    }

    @Test
    fun `streaming entry by entry agrees with the one-shot form`() {
        val verifier = FileSetVerifier(manifest, UndeclaredEntryPolicy.Reject)
        listOf("soh-Foot.pdf" to pdf, "EUC World/run.csv" to csv, "café.dbb" to dbb).forEach { (name, bytes) ->
            val digest = verifier.digestFor(name)
            var offset = 0
            while (offset < bytes.size) {
                val n = minOf(2, bytes.size - offset)
                digest.update(bytes, offset, n)
                offset += n
            }
            assertNull(verifier.complete(name, digest))
        }
        assertEquals(IntegrityResult.Valid, verifier.finish())
    }

    @Test
    fun `an entry declared but absent is reported`() {
        val withoutCsv = goodDigests - "EUC World/run.csv"
        assertEquals(
            IntegrityResult.MissingEntry("EUC World/run.csv"),
            verifyFileSet(manifest, withoutCsv, UndeclaredEntryPolicy.Reject)
        )
    }

    @Test
    fun `a tampered entry is reported with both digests`() {
        val tampered = goodDigests + ("EUC World/run.csv" to sha256Hex("tampered".encodeToByteArray()))
        val result = verifyFileSet(manifest, tampered, UndeclaredEntryPolicy.Reject)
        assertTrue(result is IntegrityResult.DigestMismatch)
        assertEquals("EUC World/run.csv", result.name)
        assertEquals(manifest.files[1].sha256, result.expected)
    }

    @Test
    fun `an undeclared entry is refused under Reject`() {
        val extra = goodDigests + ("planted.sh" to sha256Hex("rm -rf".encodeToByteArray()))
        assertEquals(
            IntegrityResult.UnexpectedEntry("planted.sh"),
            verifyFileSet(manifest, extra, UndeclaredEntryPolicy.Reject)
        )
    }

    @Test
    fun `an undeclared entry is listed under Warn without failing the archive`() {
        val verifier = FileSetVerifier(manifest, UndeclaredEntryPolicy.Warn)
        manifest.files.forEach { verifier.observe(it.name) }
        verifier.observe("planted.sh")
        assertEquals(IntegrityResult.Valid, verifier.finish())
        assertEquals(listOf("planted.sh"), verifier.unexpectedEntries)
    }

    @Test
    fun `an undeclared entry is invisible under Ignore`() {
        val verifier = FileSetVerifier(manifest, UndeclaredEntryPolicy.Ignore)
        verifier.observe("planted.sh")
        assertEquals(emptyList(), verifier.unexpectedEntries)
    }

    @Test
    fun `a name that would escape the destination is refused`() {
        val escaping = goodDigests + ("../../escape.txt" to sha256Hex(pdf))
        assertEquals(
            IntegrityResult.UnsafeEntry("../../escape.txt"),
            verifyFileSet(manifest, escaping, UndeclaredEntryPolicy.Ignore)
        )
    }

    @Test
    fun `two entries sharing a name are refused`() {
        val verifier = FileSetVerifier(manifest, UndeclaredEntryPolicy.Ignore)
        verifier.observe("soh-Foot.pdf")
        verifier.observe("soh-Foot.pdf")
        assertEquals(IntegrityResult.DuplicateEntry("soh-Foot.pdf"), verifier.finish())
    }

    @Test
    fun `the first problem wins and is kept`() {
        val verifier = FileSetVerifier(manifest, UndeclaredEntryPolicy.Reject)
        verifier.observe("planted.sh")
        assertEquals(IntegrityResult.UnexpectedEntry("planted.sh"), verifier.finish())
        assertEquals(IntegrityResult.UnexpectedEntry("planted.sh"), verifier.finish())
    }

    @Test
    fun `reason codes stay the coarse ones the UI already speaks`() {
        assertEquals("ok", IntegrityResult.Valid.reasonCode)
        assertEquals("manifest_missing", IntegrityResult.ManifestMissing.reasonCode)
        assertEquals("manifest_missing", IntegrityResult.ManifestUnparsable("x").reasonCode)
        assertEquals("hmac_invalid", IntegrityResult.SignatureMismatch.reasonCode)
        assertEquals("file_corrupted", IntegrityResult.MissingEntry("a").reasonCode)
        assertEquals("file_corrupted", IntegrityResult.DigestMismatch("a", "b", "c").reasonCode)
        assertEquals("unsupported_version", IntegrityResult.UnsupportedVersion(2).reasonCode)
        assertTrue(IntegrityResult.DigestMismatch("a", "b", "c").detail.contains("digest mismatch"))
    }
}
