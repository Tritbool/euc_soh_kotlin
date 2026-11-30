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

import kotlinx.serialization.Serializable

/**
 * One declared file in an archive: the name it appears under inside the container, and
 * the lowercase hex SHA-256 of its **content** (decompressed — see [ContentDigest]).
 */
@Serializable
data class ArchiveFileEntry(
    val name: String,
    val sha256: String
)

/**
 * The signed manifest that describes a cross-app archive.
 *
 * This is the whole cross-app contract; the container that carries it is not part of
 * it. Nothing here touches a file, a URI or a ZIP — an application hands [bytes][ByteArray]
 * and strings to core, and keeps its own archive handling and its own key.
 *
 * **Two invariants, easy to mistake for bugs — do not "fix" them:**
 * 1. `manifest.json` is deliberately absent from [files]. A document cannot contain
 *    the hash of itself.
 * 2. Per-file digests cover *decompressed* content, so re-packing an extracted folder
 *    with any tool reproduces the same manifest.
 *
 * @param app which application wrote the archive, e.g. [APP_EUC_SOH]. Required: a
 *   second application must name itself rather than inherit a default that silently
 *   stamps it as someone else.
 * @param version manifest schema version, [VERSION] for the shape both apps ship today.
 * @param appVersionCode the writing application's own version code. Core cannot know
 *   it and never guesses.
 * @param wheelMac MAC of the wheel the data belongs to, `AA:BB:CC:DD:EE:FF`. Null when
 *   an application has no single wheel to name — it is not part of the identity of an
 *   archive from an application that aggregates several wheels.
 * @param files declared entries, in the order they were written. Order is part of the
 *   signature (see [ArchiveManifestCodec.canonicalPayload]); writers should build the
 *   list with [withEntriesSortedByName] so equal inputs always produce equal manifests.
 * @param hmac lowercase hex HMAC-SHA256 over the canonical payload, empty until signed.
 */
@Serializable
data class ArchiveManifest(
    val app: String,
    val version: Int = VERSION,
    val appVersionCode: Int,
    val wheelMac: String? = null,
    val files: List<ArchiveFileEntry>,
    val hmac: String = ""
) {
    companion object {
        /** The manifest schema version this build writes and expects. */
        const val VERSION = 1

        /** Name of the manifest entry inside a container. Never listed in [files]. */
        const val MANIFEST_ENTRY_NAME = "manifest.json"

        /** The EUC SoH application id, as it appears in archives written to date. */
        const val APP_EUC_SOH = "euc_soh"
    }

    /**
     * Returns a copy whose [files] are ordered by [ArchiveFileEntry.name].
     *
     * Signing is order-sensitive, so a writer that enumerates sources in a
     * non-deterministic order would otherwise produce a different signature — and a
     * different archive — every run. Sorting here is what makes export reproducible.
     */
    fun withEntriesSortedByName(): ArchiveManifest =
        copy(files = files.sortedBy { it.name })

    /** True when [name] is one of the declared entries. */
    fun declares(name: String): Boolean = files.any { it.name == name }
}
