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
import androidx.documentfile.provider.DocumentFile
import io.github.eucsoh.android.R
import io.github.eucsoh.contract.ArchiveEntryNames
import io.github.eucsoh.contract.ArchiveManifest
import io.github.eucsoh.contract.ArchiveManifestCodec
import io.github.eucsoh.contract.ContentDigest
import io.github.eucsoh.contract.FileSetVerifier
import io.github.eucsoh.contract.IntegrityResult
import io.github.eucsoh.contract.ManifestParseResult
import io.github.eucsoh.contract.UndeclaredEntryPolicy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.util.zip.ZipInputStream

/** Outcome of an import, in the coarse codes the import dialog already speaks. */
sealed class ImportResult {
    data class Success(val wheelMac: String) : ImportResult()
    data class Error(val reason: String) : ImportResult()
}

/**
 * Reads an archive back: verifies it end to end, then writes it into a folder the user
 * picked.
 *
 * The Android half of the contract. What the archive *means* — the manifest, its
 * signature, the digests, which names are acceptable — is decided by
 * `io.github.eucsoh.contract`; what stays here is ZIP and SAF plumbing.
 *
 * Three passes over the ZIP, each streaming:
 * 1. read `manifest.json` and check its signature,
 * 2. hash every declared entry,
 * 3. only once the archive is known good, write it out.
 *
 * Pass 2 does not write, so a tampered or truncated archive never leaves half an import
 * in the user's folder — the property the buffered implementation had for free. In
 * exchange it decompresses the data twice; both are linear, and this trades memory
 * (the old code held the whole archive in RAM) rather than adding a round trip.
 */
class ArchiveImportService(private val context: Context) {

    companion object {
        private const val TAG = "ArchiveImportService"
        private const val COPY_BUFFER_SIZE = 8 * 1024

        /** Used when the failure is on our side of the fence, not in the archive. */
        private const val REASON_FILE_CORRUPTED = "file_corrupted"
    }

    suspend fun import(
        zipUri: Uri,
        destUri: Uri,
        onProgress: (Float) -> Unit = {}
    ): ImportResult = withContext(Dispatchers.IO) {
        // Pass 1 — the manifest, and whether it is the one that was signed.
        val parsed = readManifestDocument(zipUri)
            ?: return@withContext ImportResult.Error(IntegrityResult.ManifestMissing.reasonCode)

        val signature = ArchiveManifestCodec.verify(parsed, ArchiveHmacKey.SECRET)
        if (!signature.isValid) {
            Log.w(TAG, "Signature rejected: ${signature.detail}")
            return@withContext ImportResult.Error(signature.reasonCode)
        }
        val manifest = parsed.manifest

        // Pass 2 — every declared entry, hashed but not written.
        val contents = verifyContents(zipUri, manifest, onProgress)
        if (!contents.isValid) {
            Log.w(TAG, "Content check failed: ${contents.detail}")
            return@withContext ImportResult.Error(contents.reasonCode)
        }

        // Pass 3 — the archive is good; write it out.
        val destDoc = DocumentFile.fromTreeUri(context, destUri)
            ?: return@withContext ImportResult.Error(REASON_FILE_CORRUPTED)

        var written = 0
        val total = manifest.files.size.coerceAtLeast(1)
        val extracted = forEachEntry(zipUri) { name, input ->
            if (name == ArchiveEntryNames.MANIFEST) return@forEachEntry true
            val ok = runCatching { writeFileToDocumentTree(destDoc, name, input) }
                .onFailure { Log.e(TAG, "Cannot write $name: ${it.message}") }
                .isSuccess
            written++
            onProgress(0.5f + 0.5f * written / total)
            ok
        }
        if (!extracted) return@withContext ImportResult.Error(REASON_FILE_CORRUPTED)

        Log.d(TAG, "Import successful: wheelMac=${manifest.wheelMac}")
        ImportResult.Success(manifest.wheelMac ?: context.getString(R.string.unknown_wheel))
    }

    /**
     * Reads the manifest without extracting anything, so the confirm dialog can show
     * what is about to be imported.
     */
    suspend fun readManifest(zipUri: Uri): ArchiveManifest? = withContext(Dispatchers.IO) {
        readManifestDocument(zipUri)?.manifest
    }

    private fun readManifestDocument(zipUri: Uri): ManifestParseResult.Parsed? {
        var parsed: ManifestParseResult.Parsed? = null
        forEachEntry(zipUri) { name, input ->
            if (name == ArchiveEntryNames.MANIFEST) {
                parsed = when (val result = ArchiveManifestCodec.parse(input.readBytes().decodeToString())) {
                    is ManifestParseResult.Parsed -> result
                    is ManifestParseResult.Malformed -> {
                        Log.e(TAG, "Manifest unreadable: ${result.cause}")
                        null
                    }
                }
                false
            } else {
                true
            }
        }
        return parsed
    }

    /**
     * Hashes every entry and hands the digests to core. Progress runs to 50%; the
     * remaining half belongs to extraction.
     */
    private fun verifyContents(
        zipUri: Uri,
        manifest: ArchiveManifest,
        onProgress: (Float) -> Unit
    ): IntegrityResult {
        val verifier = FileSetVerifier(manifest, UndeclaredEntryPolicy.Warn)
        var failure: IntegrityResult? = null
        var done = 0
        val total = manifest.files.size.coerceAtLeast(1)

        forEachEntry(zipUri) { name, input ->
            val digest = verifier.digestFor(name)
            copy(input, digest)
            failure = verifier.complete(name, digest)
            done++
            onProgress(0.5f * done / total)
            failure == null
        }

        val result = failure ?: verifier.finish()
        verifier.unexpectedEntries.forEach {
            Log.w(TAG, "Imported an entry the manifest does not declare: $it")
        }
        return result
    }

    /**
     * Walks the ZIP, handing each entry's stream to [body]. Returns true only if the
     * walk ran to completion — false means the archive could not be opened, or [body]
     * stopped it.
     */
    private fun forEachEntry(zipUri: Uri, body: (name: String, input: InputStream) -> Boolean): Boolean {
        val stream = try {
            context.contentResolver.openInputStream(zipUri) ?: return false
        } catch (e: Exception) {
            Log.e(TAG, "Cannot open the archive: ${e.message}")
            return false
        }
        stream.use {
            ZipInputStream(it).use { zis ->
                var entry = zis.nextEntry
                while (entry != null) {
                    if (!entry.isDirectory && !body(entry.name, zis)) return false
                    zis.closeEntry()
                    entry = zis.nextEntry
                }
            }
        }
        return true
    }

    private fun copy(input: InputStream, digest: ContentDigest) {
        val buffer = ByteArray(COPY_BUFFER_SIZE)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            digest.update(buffer, 0, read)
        }
    }

    /** Writes one entry under [root], creating folders along the way. */
    private fun writeFileToDocumentTree(root: DocumentFile, relativePath: String, input: InputStream) {
        val segments = relativePath.split("/")
        var current = root
        for (dirName in segments.dropLast(1)) {
            current = current.findFile(dirName)
                ?: current.createDirectory(dirName)
                ?: throw IllegalStateException("Cannot create directory: $dirName")
        }

        val fileName = segments.last()
        val mimeType = when {
            fileName.endsWith(".pdf") -> "application/pdf"
            fileName.endsWith(".csv") -> "text/csv"
            else -> "application/octet-stream"
        }

        current.findFile(fileName)?.delete()
        val target = current.createFile(mimeType, fileName)
            ?: throw IllegalStateException("Cannot create file: $fileName")

        context.contentResolver.openOutputStream(target.uri)?.use { output ->
            input.copyTo(output, COPY_BUFFER_SIZE)
        } ?: throw IllegalStateException("Cannot open ${target.uri} for writing")
    }
}
