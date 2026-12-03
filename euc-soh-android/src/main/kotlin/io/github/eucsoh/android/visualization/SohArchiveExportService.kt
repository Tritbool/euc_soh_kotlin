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

package io.github.eucsoh.android.visualization

import android.content.Context
import android.net.Uri
import android.util.Log
import io.github.eucsoh.Constants.DARKNESS_BOT
import io.github.eucsoh.SohAnalyzer
import io.github.eucsoh.android.BuildConfig
import io.github.eucsoh.contract.ArchiveEntryNames
import io.github.eucsoh.contract.ArchiveFileEntry
import io.github.eucsoh.contract.ArchiveManifest
import io.github.eucsoh.contract.ArchiveManifestCodec
import io.github.eucsoh.contract.newContentDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Writes an archive: a ZIP holding the report, the source CSVs and a signed manifest.
 *
 * This is the Android half of the archive contract. Everything about *what the archive
 * means* — entry names, digests, the manifest, its signature — is delegated to
 * `io.github.eucsoh.contract`; what stays here is the Android-only part: opening [Uri]
 * and [File] streams, choosing where the ZIP lands, and holding the key.
 *
 * Files are copied into the ZIP and hashed in the same pass, so peak memory is one
 * buffer regardless of how much data an export carries.
 */
class SohArchiveExportService(private val context: Context) {

    companion object {
        private val TAG = "SohArchiveExportService"
        private const val COPY_BUFFER_SIZE = 8 * 1024
    }

    private val repackService = DarknessBotRepackService(context)

    suspend fun exportArchive(
        wheelName: String,
        macAddress: String,
        fileReports: List<SohAnalyzer.FileReport>,
        pdfFile: File,
        csvFile: File?,
        darknessBotEnabled: Boolean = false
    ): File = withContext(Dispatchers.IO) {
        val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val outputDir = File(
            context.getExternalFilesDir(null),
            "EUC_SoH_Archives"
        ).also { it.mkdirs() }

        val zipFile = File(outputDir, "${wheelName}_SoH_${timestamp}.zip")

        val fileEntries = mutableListOf<ArchiveFileEntry>()

        ZipOutputStream(FileOutputStream(zipFile)).use { zos ->
            zos.addWithHash(pdfFile, ArchiveEntryNames.reportPdf(wheelName, macAddress))
                ?.let { fileEntries += it }

            csvFile?.let {
                zos.addWithHash(it, ArchiveEntryNames.statsCsv(wheelName, macAddress))
                    ?.let { entry -> fileEntries += entry }
            }

            fileReports
                .filter { it.accepted && it.source != DARKNESS_BOT }
                .forEach { report ->
                    val entryName = ArchiveEntryNames.sourceCsv(report.source, macAddress, report.fileName)
                    try {
                        openReportStream(report)?.use { input ->
                            fileEntries += zos.addWithHash(input, entryName)
                        } ?: Log.w(TAG, "Skipped ${report.fileName}: not readable")
                    } catch (e: Exception) {
                        Log.w(TAG, "Skipping ${report.fileName}: ${e.message}")
                    }
                }

            if (darknessBotEnabled) {
                try {
                    val dbbTempDir = File(context.cacheDir, "dbb_repack_tmp").also { it.mkdirs() }
                    val dbbFile = repackService.repack(dbbTempDir, macAddress)
                    if (dbbFile != null) {
                        zos.addWithHash(dbbFile, dbbFile.name)?.let { fileEntries += it }
                        Log.d(TAG, "Added .dbb to archive: ${dbbFile.name}")
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "DarknessBot repack failed, skipping: ${e.message}")
                }
            }

            // Entries are sorted before signing so exporting the same data twice
            // produces the same manifest; the signature covers list order.
            val manifest = ArchiveManifestCodec.sign(
                ArchiveManifest(
                    app = ArchiveManifest.APP_EUC_SOH,
                    appVersionCode = BuildConfig.VERSION_CODE,
                    wheelMac = macAddress,
                    files = fileEntries
                ).withEntriesSortedByName(),
                ArchiveHmacKey.SECRET
            )

            // Last entry, and never listed in its own file list: a document cannot
            // contain the hash of itself.
            zos.putNextEntry(ZipEntry(ArchiveEntryNames.MANIFEST))
            zos.write(ArchiveManifestCodec.toJson(manifest).encodeToByteArray())
            zos.closeEntry()
            Log.d(TAG, "Manifest written: ${manifest.files.size} entries, hmac=${manifest.hmac.take(16)}...")
        }

        zipFile
    }

    /**
     * Opens whatever the report points at: a SAF row, a `file://` URI or a plain path.
     * Returns null when the app no longer holds permission for it.
     */
    private fun openReportStream(report: SohAnalyzer.FileReport): InputStream? = when {
        report.path.startsWith("content://") -> try {
            context.contentResolver.openInputStream(Uri.parse(report.path))
        } catch (e: SecurityException) {
            Log.w(TAG, "No permission for ${report.path}: ${e.message}")
            null
        }

        report.path.startsWith("file://") -> File(Uri.parse(report.path).path!!).inputStream()
        else -> File(report.path).takeIf { it.canRead() }?.inputStream()
    }

    /** Copies [file] in as [entryName], returning its manifest entry, or null if unreadable. */
    private fun ZipOutputStream.addWithHash(file: File, entryName: String): ArchiveFileEntry? = try {
        file.inputStream().use { addWithHash(it, entryName) }
    } catch (e: Exception) {
        Log.w(TAG, "Skipping $entryName: ${e.message}")
        null
    }

    /**
     * Copies [source] into the ZIP as [entryName], hashing while it writes.
     *
     * The digest is fed from the same bytes handed to the ZIP, so what the manifest
     * records is exactly what the entry holds.
     */
    private fun ZipOutputStream.addWithHash(source: InputStream, entryName: String): ArchiveFileEntry {
        val digest = newContentDigest()
        putNextEntry(ZipEntry(entryName))
        val buffer = ByteArray(COPY_BUFFER_SIZE)
        while (true) {
            val read = source.read(buffer)
            if (read < 0) break
            write(buffer, 0, read)
            digest.update(buffer, 0, read)
        }
        closeEntry()
        return ArchiveFileEntry(name = entryName, sha256 = digest.hexDigest())
    }
}
