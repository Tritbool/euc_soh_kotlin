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

package io.github.eucsoh.corpus

import java.io.File

/**
 * Locates the on-disk calibration corpora and exposes them as per-wheel groups.
 *
 * Nothing here is committed into the repository: both corpora live *next to* the
 * Gradle tree and are resolved by walking up from the module directory, so a
 * checkout without the data simply finds nothing and the tests skip.
 *
 * Two corpora, two jobs:
 *
 *  - [samplesRoot] — `euc_soh_kotlin/SAMPLES/`, the folder the app actually
 *    ingests. Mixed sources, one synthetic set, no reference output.
 *  - [paperRealRoot] — `euc_soh/data/real/`, the paper's own 8 real wheels,
 *    shipped with `results/real/Wheel_X_stats.csv`: the Python reference numbers.
 *    That is what makes a Kotlin-vs-Python cross-check possible instead of a
 *    self-report.
 *
 * Override either location with `-Dsoh.samples.dir=` / `-Dsoh.paper.dir=` (or the
 * `SOH_SAMPLES_DIR` / `SOH_PAPER_DIR` environment variables). Cap the rides per
 * wheel with `-Dsoh.corpus.limit=N` (`0` = everything, the default).
 */
object CorpusLocator {

    /** How much trust to put in a corpus when used as a "known good" baseline. */
    enum class Kind {
        /** A real wheel, no injected degradation. Safe as a false-alarm baseline. */
        REAL_WHEEL,

        /** Degradation was injected on purpose. Alarms here may be true positives. */
        SYNTHETIC_DEGRADED,

        /** A flat folder of exports that may span several wheels and sources. */
        MIXED_SOURCES
    }

    data class WheelCorpus(
        val name: String,
        val dir: File,
        val csvPaths: List<String>,
        val kind: Kind,
        val origin: String
    ) {
        val fileCount: Int get() = csvPaths.size
        override fun toString(): String = "$name ($fileCount csv, $kind, $origin)"
    }

    /** A ride row from the paper's own `*_stats.csv`, keyed by column name. */
    typealias ReferenceRow = Map<String, String>

    // ---------------------------------------------------------------- locating

    private fun prop(name: String, env: String): File? {
        val raw = System.getProperty(name) ?: System.getenv(env) ?: return null
        val f = File(raw)
        return if (f.isDirectory) f else null
    }

    /**
     * Walks up from the working directory (the Gradle module dir during `jvmTest`)
     * looking for [marker] as a child. Catches both
     * `…/Workspace/euc_soh_kotlin/euc-soh-core` and `…/euc_soh_kotlin`.
     */
    private fun findUpwards(marker: String): File? {
        var dir: File? = File(".").absoluteFile.canonicalFile
        while (dir != null) {
            val candidate = File(dir, marker)
            if (candidate.isDirectory) return candidate
            dir = dir.parentFile
        }
        return null
    }

    fun samplesRoot(): File? = prop("soh.samples.dir", "SOH_SAMPLES_DIR") ?: findUpwards("SAMPLES")

    fun paperRoot(): File? = prop("soh.paper.dir", "SOH_PAPER_DIR") ?: findUpwards("euc_soh")

    private fun File.orNull(): File? = if (isDirectory) this else null

    /** `euc_soh/data/real`, or null when the paper repository is not present. */
    fun paperRealRoot(): File? = paperRoot()?.let { File(it, "data/real") }?.orNull()

    /** `euc_soh/results/real`, holding the Python reference `*_stats.csv`. */
    fun paperResultsRoot(): File? = paperRoot()?.let { File(it, "results/real") }?.orNull()

    /** `euc_soh/data/simulated`, the paper's degradation sets (used by A2). */
    fun paperSimulatedRoot(): File? = paperRoot()?.let { File(it, "data/simulated") }?.orNull()

    // ---------------------------------------------------------------- corpora

    /**
     * The four groups under `SAMPLES/`. `WheelLog/<mac>` is one wheel per folder;
     * `EUC World` is a flat app export that is *not* guaranteed to be one wheel,
     * so it is tagged [Kind.MIXED_SOURCES] and must not be read as a single trend.
     */
    fun samplesWheels(): List<WheelCorpus> {
        val root = samplesRoot() ?: return emptyList()
        val out = mutableListOf<WheelCorpus>()

        val eucWorld = File(root, "EUC World")
        if (eucWorld.isDirectory) {
            out += WheelCorpus(
                name = "EUC World",
                dir = eucWorld,
                csvPaths = rides(eucWorld),
                kind = Kind.MIXED_SOURCES,
                origin = "SAMPLES"
            )
        }

        val wheelLog = File(root, "WheelLog")
        if (wheelLog.isDirectory) {
            wheelLog.listFiles { f: File -> f.isDirectory }
                ?.sortedBy { it.name }
                ?.forEach { mac ->
                    out += WheelCorpus(
                        name = mac.name,
                        dir = mac,
                        csvPaths = rides(mac),
                        // AA_BB_CC_DD_EE_FF is the paper's Wheel_V_bad_global set
                        // byte for byte (see CorpusProvenanceTest): it is degraded,
                        // not healthy, and must never be a false-alarm floor.
                        kind = if (mac.name == "AA_BB_CC_DD_EE_FF")
                            Kind.SYNTHETIC_DEGRADED else Kind.REAL_WHEEL,
                        origin = "SAMPLES"
                    )
                }
        }
        return out.filter { it.fileCount > 0 }
    }

    /** The paper's real wheels under `euc_soh/data/real`, one folder per wheel. */
    fun paperWheels(): List<WheelCorpus> {
        val root = paperRealRoot() ?: return emptyList()
        return root.listFiles { f: File -> f.isDirectory }
            ?.sortedBy { it.name }
            ?.map { wheel ->
                WheelCorpus(
                    name = wheel.name,
                    dir = wheel,
                    csvPaths = rides(wheel),
                    kind = Kind.REAL_WHEEL,
                    origin = "euc_soh"
                )
            }
            ?.filter { it.fileCount > 0 }
            ?: emptyList()
    }

    /**
     * The paper's Python stats for [wheel], keyed by the CSV basename in the
     * `file` column. Null when the reference file is absent.
     */
    fun referenceStats(wheel: String): Map<String, ReferenceRow>? {
        val results = paperResultsRoot() ?: return null
        val csv = File(results, "${wheel}_stats.csv")
        if (!csv.isFile) return null
        return readReferenceCsv(csv)
    }

    // ---------------------------------------------------------------- helpers

    /**
     * Ride CSVs of a folder: `.csv` only, and `*_summary.csv` excluded — the
     * synthetic folders carry a `Wheel_V_summary.csv` report next to the rides,
     * and feeding it to the analyzer would count a report as a ride.
     */
    private fun rides(dir: File): List<String> {
        val all = dir.listFiles { f: File -> f.isFile && f.extension.equals("csv", true) }
            ?.map { it.absolutePath }
            ?.filterNot { it.substringAfterLast('/').endsWith("_summary.csv") }
            ?.sorted()
            ?: emptyList()
        val limit = rideLimit()
        return if (limit in 1 until all.size) all.take(limit) else all
    }

    /** `-Dsoh.corpus.limit`, `0` meaning "no cap". */
    fun rideLimit(): Int =
        (System.getProperty("soh.corpus.limit") ?: System.getenv("SOH_CORPUS_LIMIT"))
            ?.trim()?.toIntOrNull() ?: 0

    /** Where the per-ride dump lands; created on demand. */
    fun reportDir(): File = File("build/reports").apply { mkdirs() }

    private fun readReferenceCsv(csv: File): Map<String, ReferenceRow> {
        val lines = csv.readLines().filter { it.isNotBlank() }
        if (lines.size < 2) return emptyMap()
        val header = splitCsv(lines.first()).map { it.trim() }
        val fileIdx = header.indexOf("file")
        if (fileIdx < 0) return emptyMap()
        return lines.drop(1).mapNotNull { line ->
            val cells = splitCsv(line)
            if (cells.size <= fileIdx) return@mapNotNull null
            cells[fileIdx] to header.mapIndexed { i, key -> key to cells.getOrElse(i) { "" } }
                .toMap()
        }.toMap()
    }

    /** Minimal CSV split: enough here, which quotes only free-text columns. */
    private fun splitCsv(line: String): List<String> {
        val out = mutableListOf<String>()
        val sb = StringBuilder()
        var quoted = false
        for (c in line) {
            when {
                c == '"' -> quoted = !quoted
                c == ',' && !quoted -> { out += sb.toString(); sb.setLength(0) }
                else -> sb.append(c)
            }
        }
        out += sb.toString()
        return out
    }

    /** Banner shared by every corpus test so a skip is impossible to miss. */
    fun describeSkip(what: String): String = buildString {
        appendLine("⊘ SKIPPING $what — corpus not found on this machine.")
        appendLine("  Looked for SAMPLES/ and euc_soh/ by walking up from ${File(".").absoluteFile}")
        appendLine("  Override with -Dsoh.samples.dir=… / -Dsoh.paper.dir=…")
        appendLine("  This is a SKIP, not a pass: no calibration evidence was produced.")
    }
}
