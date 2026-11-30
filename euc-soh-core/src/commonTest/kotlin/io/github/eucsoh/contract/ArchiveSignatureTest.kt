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
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * Golden vectors for the archive signature.
 *
 * Every hex constant below was produced by an independent implementation — CPython
 * `hmac`/`hashlib`, cross-checked against OpenSSL — over the exact payload the Android
 * app signed with `javax.crypto` before this code existed. They are the guard rail for
 * the crypto swap: if one of these moves, archives already on a user's phone stop
 * opening, and nothing else in the build would say so.
 */
class ArchiveSignatureTest {

    @Test
    fun `canonical payload is the one the old javax crypto code signed`() {
        assertEquals(LEGACY_CANONICAL, ArchiveManifestCodec.canonicalPayload(LEGACY_MANIFEST))
    }

    @Test
    fun `hmac of the canonical payload matches the golden tag`() {
        assertEquals(LEGACY_HMAC, ArchiveSignature.sign(LEGACY_CANONICAL, APP_SECRET))
    }

    @Test
    fun `signing a manifest stamps the golden tag`() {
        assertEquals(LEGACY_HMAC, ArchiveManifestCodec.sign(LEGACY_MANIFEST, APP_SECRET).hmac)
    }

    @Test
    fun `archive written before this code existed still verifies`() {
        // Written by the old app, which left `app` and `version` out of the document
        // while still signing them. Re-importing an existing archive must keep working.
        assertEquals(IntegrityResult.Valid, ArchiveManifestCodec.verify(LEGACY_DOCUMENT, APP_SECRET))
    }

    @Test
    fun `round trip through sign and verify`() {
        val signed = ArchiveManifestCodec.sign(LEGACY_MANIFEST.withEntriesSortedByName(), APP_SECRET)
        assertEquals(
            IntegrityResult.Valid,
            ArchiveManifestCodec.verify(ArchiveManifestCodec.toJson(signed), APP_SECRET)
        )
    }

    @Test
    fun `wrong secret is a signature mismatch, not a parse failure`() {
        val doc = ArchiveManifestCodec.toJson(ArchiveManifestCodec.sign(LEGACY_MANIFEST, APP_SECRET))
        assertEquals(IntegrityResult.SignatureMismatch, ArchiveManifestCodec.verify(doc, "another-secret"))
    }

    @Test
    fun `editing a declared digest after signing breaks the signature`() {
        val tampered = LEGACY_DOCUMENT.replace(SHA_OF_EUC_WORLD_CSV, SHA_OF_PDF)
        assertNotEquals(LEGACY_DOCUMENT, tampered)
        assertEquals(IntegrityResult.SignatureMismatch, ArchiveManifestCodec.verify(tampered, APP_SECRET))
    }

    @Test
    fun `a field added after signing is covered by the signature`() {
        val smuggled = LEGACY_DOCUMENT.replace("\"hmac\":", "\"smuggled\":\"yes\",\"hmac\":")
        assertEquals(IntegrityResult.SignatureMismatch, ArchiveManifestCodec.verify(smuggled, APP_SECRET))
    }

    @Test
    fun `a field signed by a newer writer verifies here`() {
        // Forward compatibility. A future writer adds a field and signs it; because the
        // payload is the document as written, older readers still verify it. The code
        // this replaces rebuilt the payload from a fixed field list and left such a
        // field silently unsigned.
        val fromNewerWriter = LEGACY_DOCUMENT.replace(
            "\"hmac\":\"$LEGACY_HMAC\"",
            "\"extraField\":\"from-a-newer-writer\",\"hmac\":\"$EXTRA_HMAC\""
        )
        assertEquals(IntegrityResult.Valid, ArchiveManifestCodec.verify(fromNewerWriter, APP_SECRET))
    }

    @Test
    fun `entry order is part of the signature`() {
        val sorted = LEGACY_MANIFEST.withEntriesSortedByName()
        assertNotEquals(sorted.files, LEGACY_MANIFEST.files)
        assertNotEquals(
            ArchiveManifestCodec.canonicalPayload(sorted),
            ArchiveManifestCodec.canonicalPayload(LEGACY_MANIFEST)
        )
    }

    @Test
    fun `sorting entries makes two exports of the same data identical`() {
        val shuffled = LEGACY_MANIFEST.copy(files = LEGACY_MANIFEST.files.reversed())
        assertEquals(
            ArchiveManifestCodec.sign(shuffled.withEntriesSortedByName(), APP_SECRET),
            ArchiveManifestCodec.sign(LEGACY_MANIFEST.withEntriesSortedByName(), APP_SECRET)
        )
    }

    @Test
    fun `manifest without a wheel mac states so explicitly and still round trips`() {
        val noMac = LEGACY_MANIFEST.copy(wheelMac = null)
        // Written as an explicit null rather than left out, so a reader never has to
        // guess whether the field was absent or simply not applicable.
        assertTrue(ArchiveManifestCodec.canonicalPayload(noMac).contains("\"wheelMac\":null"))
        val signed = ArchiveManifestCodec.sign(noMac, APP_SECRET)
        assertEquals(
            IntegrityResult.Valid,
            ArchiveManifestCodec.verify(ArchiveManifestCodec.toJson(signed), APP_SECRET)
        )
    }

    @Test
    fun `hmac known answer rfc 4231 case 2`() {
        assertEquals(
            "5bdcc146bf60754e6a042426089575c75a003f089d2739839dec58b964ec3843",
            ArchiveSignature.sign("what do ya want for nothing?", "Jefe")
        )
    }

    @Test
    fun `secret longer than the hmac block size is reduced correctly`() {
        assertEquals(LONG_SECRET_HMAC, ArchiveSignature.sign(LEGACY_CANONICAL, LONG_SECRET))
    }

    @Test
    fun `a tag that is not lowercase hex never verifies`() {
        assertFalse(ArchiveSignature.verify(LEGACY_CANONICAL, APP_SECRET, LEGACY_HMAC.uppercase()))
        assertFalse(ArchiveSignature.verify(LEGACY_CANONICAL, APP_SECRET, ""))
        assertFalse(ArchiveSignature.verify(LEGACY_CANONICAL, APP_SECRET, "zz"))
        assertFalse(ArchiveSignature.verify(LEGACY_CANONICAL, APP_SECRET, LEGACY_HMAC.drop(1)))
    }

    @Test
    fun `verify accepts the tag it just produced`() {
        assertTrue(ArchiveSignature.verify(LEGACY_CANONICAL, APP_SECRET, LEGACY_HMAC))
    }

    companion object {
        /**
         * The app's HMAC key, deliberately duplicated here: the point is to pin the tags
         * real archives carry, and the key is already public in the repository.
         */
        private const val APP_SECRET = "a3f7c1d9e6b24801f5da9c3e7b6a1024d8f3e5a9c7b2d4f6018e3a5c7d9f1b2e"
        private const val LONG_SECRET = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"

        private const val SHA_OF_PDF = "213bea211334d2e9eb883c8f786e7298fae721099dbdd1843a6d5372da1b09ab"
        private const val SHA_OF_EUC_WORLD_CSV = "6b4772a3981fc4795d6f02cdc3ff17a37bd197d6d78618c4f2f3b9637f98215f"
        private const val SHA_OF_TUXWHEEL_CSV = "7971927058c2372f6cd8bfb945ed53ea10e6352bf5ea10c45570d4edf1b79724"
        private const val SHA_OF_DBB = "f3453cb15edb2a8cd2ab81c4ca7bf6c14a804db1b2dad6585fe736112af5dcf4"

        /** Today's insertion order — pdf, stats, then per-source folders. Not sorted by name. */
        private val LEGACY_ENTRIES = listOf(
            ArchiveFileEntry("soh-Foot-AA:BB:CC:DD:EE:FF.pdf", SHA_OF_PDF),
            ArchiveFileEntry("soh_stats-Foot-AA:BB:CC:DD:EE:FF.csv", SHA_OF_EUC_WORLD_CSV),
            ArchiveFileEntry("EUC World/2026_02_08_14_43_03.csv", SHA_OF_EUC_WORLD_CSV),
            ArchiveFileEntry("TuxWheel/AA_BB_CC_DD_EE_FF/café run.csv", SHA_OF_TUXWHEEL_CSV),
            ArchiveFileEntry("café.dbb", SHA_OF_DBB)
        )

        private val LEGACY_MANIFEST = ArchiveManifest(
            app = ArchiveManifest.APP_EUC_SOH,
            version = 1,
            appVersionCode = 108,
            wheelMac = "AA:BB:CC:DD:EE:FF",
            files = LEGACY_ENTRIES
        )

        private const val LEGACY_CANONICAL = "{\"app\":\"euc_soh\",\"appVersionCode\":108,\"files\":[{\"name\":\"soh-Foot-AA:BB:CC:DD:EE:FF.pdf\",\"sha256\":\"$SHA_OF_PDF\"},{\"name\":\"soh_stats-Foot-AA:BB:CC:DD:EE:FF.csv\",\"sha256\":\"$SHA_OF_EUC_WORLD_CSV\"},{\"name\":\"EUC World/2026_02_08_14_43_03.csv\",\"sha256\":\"$SHA_OF_EUC_WORLD_CSV\"},{\"name\":\"TuxWheel/AA_BB_CC_DD_EE_FF/café run.csv\",\"sha256\":\"$SHA_OF_TUXWHEEL_CSV\"},{\"name\":\"café.dbb\",\"sha256\":\"$SHA_OF_DBB\"}],\"version\":1,\"wheelMac\":\"AA:BB:CC:DD:EE:FF\"}"

        private const val LEGACY_HMAC = "1887f360bc82bfc604520ed28c1bbe88a57bb8d5312cf0c4026597e9ef875614"
        private const val EXTRA_HMAC = "136b6a04dcbc8cfc2d6115870096f39d1fe8d9ddbe710eb79afd4c4a4b42825f"
        private const val LONG_SECRET_HMAC = "b6393a5fe8be6063366828e43eed3d7e6471d7746c228b7d474ecf954943918e"

        /** Exactly what the previous app wrote: no `app`, no `version`, hmac last. */
        private val LEGACY_DOCUMENT = buildString {
            append("{\"appVersionCode\":108,\"wheelMac\":\"AA:BB:CC:DD:EE:FF\",\"files\":[")
            append(LEGACY_ENTRIES.joinToString(",") { "{\"name\":\"${it.name}\",\"sha256\":\"${it.sha256}\"}" })
            append("],\"hmac\":\"$LEGACY_HMAC\"}")
        }
    }
}
