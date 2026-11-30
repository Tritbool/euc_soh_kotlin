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

import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * End-to-end round trip through a real ZIP, the way the Android adapter writes one.
 *
 * The contract claims the container is irrelevant: digests cover decompressed content,
 * so an archive can be unpacked and re-packed with any tool and still verify. Nothing
 * else in the suite exercises that — the rest works on manifests and digest maps. This
 * runs on the JVM only, because it needs a ZIP implementation; core itself never
 * depends on one.
 */
class ArchiveRoundTripTest {

    private val secret = "round-trip-secret"
    private val mac = "AA:BB:CC:DD:EE:FF"

    private val contents = linkedMapOf(
        ArchiveEntryNames.reportPdf("Foot", mac) to "%PDF-1.4\n%%EOF\n".encodeToByteArray(),
        ArchiveEntryNames.statsCsv("Foot", mac) to "ts,A,V\n1,2,3\n".encodeToByteArray(),
        ArchiveEntryNames.sourceCsv("euc_world", mac, "run.csv") to "ts,A\n1,2\n".encodeToByteArray(),
        ArchiveEntryNames.sourceCsv("tuxwheel", mac, "café run.csv") to "ts,A\n3,4\n".encodeToByteArray()
    )

    @Test
    fun `an archive written the way the app writes one verifies end to end`() {
        val zip = writeArchive(contents, Deflater.DEFAULT_COMPRESSION)
        try {
            val raw = readManifestBytes(zip).decodeToString()
            assertEquals(IntegrityResult.Valid, ArchiveManifestCodec.verify(raw, secret))

            val manifest = (ArchiveManifestCodec.parse(raw) as ManifestParseResult.Parsed).manifest
            assertEquals(
                IntegrityResult.Valid,
                verifyFileSet(manifest, digestsOf(zip), UndeclaredEntryPolicy.Reject)
            )
        } finally {
            zip.delete()
        }
    }

    @Test
    fun `the manifest is never listed among its own files`() {
        val zip = writeArchive(contents, Deflater.DEFAULT_COMPRESSION)
        try {
            val manifest = (ArchiveManifestCodec.parse(readManifestBytes(zip).decodeToString())
                    as ManifestParseResult.Parsed).manifest
            assertEquals(contents.keys, manifest.files.map { it.name }.toSet())
            assertEquals(false, manifest.declares(ArchiveEntryNames.MANIFEST))
        } finally {
            zip.delete()
        }
    }

    @Test
    fun `repacking the same content with another tool still verifies`() {
        val original = writeArchive(contents, Deflater.DEFAULT_COMPRESSION)
        val work = Files.createTempDirectory("soh-unpacked").toFile()
        try {
            val raw = readManifestBytes(original).decodeToString()
            val manifest = (ArchiveManifestCodec.parse(raw) as ManifestParseResult.Parsed).manifest

            // Unpack, then re-pack: different compression level, entries in the other
            // order, so no byte of the container matches the original.
            val unpacked = extractTo(original, work)
            val repacked = writeArchive(unpacked.readRelativeContents().reversed(), Deflater.BEST_COMPRESSION)
            try {
                assertEquals(IntegrityResult.Valid, ArchiveManifestCodec.verify(raw, secret))
                assertEquals(
                    IntegrityResult.Valid,
                    verifyFileSet(manifest, digestsOf(repacked), UndeclaredEntryPolicy.Reject)
                )
            } finally {
                repacked.delete()
            }
        } finally {
            original.delete()
            work.deleteRecursively()
        }
    }

    private fun Map<String, ByteArray>.reversed(): Map<String, ByteArray> =
        toList().reversed().toMap()

    private fun File.readRelativeContents(): Map<String, ByteArray> = walk()
        .filter { it.isFile }
        .associate { it.relativeTo(this).path.replace(File.separatorChar, '/') to it.readBytes() }

    private fun writeArchive(files: Map<String, ByteArray>, level: Int): File {
        val zip = File.createTempFile("soh-archive", ".zip")
        val manifest = ArchiveManifestCodec.sign(
            ArchiveManifest(
                app = ArchiveManifest.APP_EUC_SOH,
                appVersionCode = 108,
                wheelMac = mac,
                files = files.entries.sortedBy { it.key }
                    .map { (name, bytes) -> ArchiveFileEntry(name, sha256Hex(bytes)) }
            ).withEntriesSortedByName(),
            secret
        )
        ZipOutputStream(FileOutputStream(zip)).use { zos ->
            zos.setLevel(level)
            files.forEach { (name, bytes) ->
                zos.putNextEntry(ZipEntry(name))
                zos.write(bytes)
                zos.closeEntry()
            }
            zos.putNextEntry(ZipEntry(ArchiveEntryNames.MANIFEST))
            zos.write(ArchiveManifestCodec.toJson(manifest).encodeToByteArray())
            zos.closeEntry()
        }
        return zip
    }

    private fun extractTo(zip: File, dir: File): File = ZipFile(zip).use { archive ->
        archive.entries().asSequence()
            .filter { !it.isDirectory && it.name != ArchiveEntryNames.MANIFEST }
            .forEach { entry ->
                val target = File(dir, entry.name)
                target.parentFile?.mkdirs()
                archive.getInputStream(entry).use { input -> target.outputStream().use { input.copyTo(it) } }
            }
        dir
    }

    private fun readManifestBytes(zip: File): ByteArray = ZipFile(zip).use { archive ->
        archive.getEntry(ArchiveEntryNames.MANIFEST).let { entry ->
            archive.getInputStream(entry).use { it.readBytes() }
        }
    }

    private fun digestsOf(zip: File): Map<String, String> = ZipFile(zip).use { archive ->
        archive.entries().asSequence()
            .filter { !it.isDirectory && it.name != ArchiveEntryNames.MANIFEST }
            .associate { it.name to sha256Hex(archive.getInputStream(it).readBytes()) }
    }
}
