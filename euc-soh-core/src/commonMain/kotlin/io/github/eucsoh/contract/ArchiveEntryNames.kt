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

import io.github.eucsoh.Constants

/**
 * Where each kind of file goes inside a container, and what a name is allowed to look
 * like.
 *
 * The layout is part of the contract both apps share, so it lives with the manifest
 * rather than inside one app's export service: an archive written by either app has to
 * read correctly in the other. Core still never opens a path — it only ever produces
 * and checks a relative name.
 *
 * ```
 * Archive/
 * ├── soh.pdf
 * ├── soh_stats.csv
 * ├── EUC World/<file>.csv
 * ├── TuxWheel/<mac_underscored>/<file>.csv
 * ├── WheelLog/<mac_underscored>/<file>.csv
 * ├── <repack>.dbb
 * └── manifest.json
 * ```
 */
object ArchiveEntryNames {

    /** The signed manifest. Written last, never listed in [ArchiveManifest.files]. */
    const val MANIFEST: String = ArchiveManifest.MANIFEST_ENTRY_NAME

    const val PDF_SUFFIX = ".pdf"
    const val STATS_CSV_PREFIX = "soh_stats-"
    const val PDF_PREFIX = "soh-"

    /** Folder name for a MAC, `AA:BB:CC:DD:EE:FF` → `AA_BB_CC_DD_EE_FF`. */
    fun macFolder(mac: String): String = mac.replace(':', '_')

    /** `soh-<wheel>-<mac>.pdf` */
    fun reportPdf(wheelName: String, mac: String): String = "$PDF_PREFIX$wheelName-$mac$PDF_SUFFIX"

    /** `soh_stats-<wheel>-<mac>.csv` */
    fun statsCsv(wheelName: String, mac: String): String = "$STATS_CSV_PREFIX$wheelName-$mac.csv"

    /**
     * The per-source CSV folder for [source] (one of [Constants.EUC_WORLD],
     * [Constants.TUXWHEEL], [Constants.WHEELLOG]). A null or unknown source lands in
     * `Other/` rather than being dropped, so a new source never silently vanishes from
     * an archive.
     */
    fun sourceCsv(source: String?, mac: String, fileName: String): String = when (source) {
        Constants.EUC_WORLD -> "EUC World/$fileName"
        Constants.TUXWHEEL -> "TuxWheel/${macFolder(mac)}/$fileName"
        Constants.WHEELLOG -> "WheelLog/${macFolder(mac)}/$fileName"
        else -> "Other/$fileName"
    }

    /**
     * Whether [name] can be written under a destination directory without escaping it.
     *
     * A container is untrusted input: `../../escape.txt` or `/etc/x` inside a ZIP is the
     * classic zip-slip, and the import path writes wherever the name says. Anything that
     * is not a plain relative path is refused, including absolute paths, drive letters,
     * `..` segments, backslashes and control characters.
     */
    fun isSafe(name: String): Boolean {
        if (name.isEmpty()) return false
        if (name.startsWith("/") || name.startsWith("\\")) return false
        if (name.startsWith(":")) return false
        if (name.hasDrivePrefix()) return false
        if (name.any { it.code < 0x20 || it.code == 0x7F }) return false
        return name.split('/').none { it == ".." }
    }

    private fun String.hasDrivePrefix(): Boolean =
        length >= 2 && this[1] == ':' && this[0].isLetter()
}
