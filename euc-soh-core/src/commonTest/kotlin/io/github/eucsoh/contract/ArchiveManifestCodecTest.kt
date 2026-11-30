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
import kotlin.test.assertTrue

/** Reading and writing the manifest document. */
class ArchiveManifestCodecTest {

    private val manifest = ArchiveManifest(
        app = ArchiveManifest.APP_EUC_SOH,
        appVersionCode = 108,
        wheelMac = "AA:BB:CC:DD:EE:FF",
        files = listOf(ArchiveFileEntry("soh-Foot.pdf", sha256Hex("pdf".encodeToByteArray())))
    )

    @Test
    fun `a written document states its own app and version`() {
        val json = ArchiveManifestCodec.toJson(ArchiveManifestCodec.sign(manifest, "s"))
        // The previous writer left both out because they equalled their default, which
        // left a document that could not say which schema it followed.
        assertTrue(json.contains("\"version\":1"))
        assertTrue(json.contains("\"app\":\"euc_soh\""))
    }

    @Test
    fun `parse round trips every field`() {
        val signed = ArchiveManifestCodec.sign(manifest, "s")
        val parsed = ArchiveManifestCodec.parse(ArchiveManifestCodec.toJson(signed))
        assertTrue(parsed is ManifestParseResult.Parsed)
        assertEquals(signed, parsed.manifest)
        assertEquals(emptyList(), parsed.unknownFields)
    }

    @Test
    fun `unknown fields are tolerated and reported`() {
        val signed = ArchiveManifestCodec.sign(manifest, "s")
        val withExtra = ArchiveManifestCodec.toJson(signed).replaceFirst("{", "{\"future\":\"x\",")
        val parsed = ArchiveManifestCodec.parse(withExtra)
        assertTrue(parsed is ManifestParseResult.Parsed)
        assertEquals(listOf("future"), parsed.unknownFields)
        assertEquals(manifest.copy(hmac = signed.hmac), parsed.manifest)
    }

    @Test
    fun `a document that is not json is unparsable`() {
        assertTrue(ArchiveManifestCodec.parse("not json") is ManifestParseResult.Malformed)
        assertTrue(ArchiveManifestCodec.parse("[]") is ManifestParseResult.Malformed)
    }

    @Test
    fun `a document missing a required field is unparsable`() {
        val noAppVersion = """{"files":[],"hmac":""}"""
        assertTrue(ArchiveManifestCodec.parse(noAppVersion) is ManifestParseResult.Malformed)
    }

    @Test
    fun `a newer schema version is refused before the signature is even checked`() {
        val future = ArchiveManifestCodec.toJson(manifest.copy(version = 2))
        assertEquals(
            IntegrityResult.UnsupportedVersion(2),
            ArchiveManifestCodec.verify(future, "s")
        )
    }

    @Test
    fun `an empty manifest is a valid manifest`() {
        val empty = manifest.copy(files = emptyList())
        val signed = ArchiveManifestCodec.sign(empty, "s")
        assertEquals(IntegrityResult.Valid, ArchiveManifestCodec.verify(ArchiveManifestCodec.toJson(signed), "s"))
        assertTrue(ArchiveManifestCodec.canonicalPayload(empty).contains("\"files\":[]"))
    }

    @Test
    fun `manifest declares its entries by name`() {
        assertTrue(manifest.declares("soh-Foot.pdf"))
        assertTrue(!manifest.declares(ArchiveManifest.MANIFEST_ENTRY_NAME))
    }
}
