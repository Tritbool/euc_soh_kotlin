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

import io.github.eucsoh.corpus.CorpusLocator.Kind
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * **What this test is trying to prove.** That each corpus folder is what its name
 * says it is, before any threshold is derived from it.
 *
 * Calibration is only as good as the ground truth behind it: pick a false-alarm
 * threshold on a wheel that is secretly degrading and you ship a detector tuned to
 * fire on health. Folder names carry no such guarantee, so this test checks the
 * ground truth directly — by byte-comparing our folders against the paper's, which
 * is the one source that states which wheels are healthy and which were broken on
 * purpose.
 *
 * It is a test rather than a paragraph in the README because it is a *tripwire*: if
 * someone re-copies, renames or refreshes a corpus folder, the classification
 * breaks loudly instead of quietly invalidating every constant built on it.
 *
 * Headline finding, and it changes how §3.7.2 must be read:
 *
 * `SAMPLES/WheelLog/AA_BB_CC_DD_EE_FF/` — the 260-file set the §3.7.2 proxy table
 * calls "AABB" and treats as one of the known-good series — is byte-for-byte the
 * paper's **`data/simulated/Wheel_V_bad_global`** set: a wheel with a *global
 * degradation injected on purpose*. The paper's own run of it
 * (`results/sim/Wheel_V_bad_global_alarms.csv`) raises 157 alarms.
 *
 * So the "60% above band, 9 streaks" measured on AABB is not a demonstrated
 * false-alarm rate: a large part of it is correct detection of a wheel that really
 * is degrading. Any false-alarm floor has to come from a corpus that is known good
 * — which is what `euc_soh/data/real/` (8 real wheels, no injection) provides.
 *
 * Cheap: touches the filesystem only, never runs the analyzer.
 */
class CorpusProvenanceTest {

    @Test
    fun `AABB folder is the paper's Wheel_V_bad_global degradation set`() {
        val samples = CorpusLocator.samplesRoot()
            ?: return println(CorpusLocator.describeSkip("corpus provenance"))
        val paperSim = CorpusLocator.paperSimulatedRoot()
            ?: return println(CorpusLocator.describeSkip("corpus provenance"))

        val ours = rideFiles(File(File(samples, "WheelLog"), "AA_BB_CC_DD_EE_FF"))
        val theirs = rideFiles(File(paperSim, "Wheel_V_bad_global"))

        println("AABB ride files: ${ours.size} | Wheel_V_bad_global ride files: ${theirs.size}")
        assertEquals(ours.size, theirs.size, "ride-file count differs between the two folders")
        assertTrue(ours.size > 200, "expected the full synthetic set, got ${ours.size}")

        val shared = ours.keys.intersect(theirs.keys)
        assertEquals(ours.size, shared.size, "file names differ: ${(ours.keys - theirs.keys).take(5)}")

        val differing = shared.filter { name ->
            val a = ours.getValue(name)
            val b = theirs.getValue(name)
            a.length() != b.length() || !a.readBytes().contentEquals(b.readBytes())
        }
        differing.forEach { println("  differs: $it") }
        assertTrue(
            differing.isEmpty(),
            "AABB should be a verbatim copy of the paper's degraded set; " +
                "${differing.size} files differ: ${differing.take(5)}"
        )
        println("✓ CONFIRMED: SAMPLES/WheelLog/AA_BB_CC_DD_EE_FF == data/simulated/Wheel_V_bad_global")
        println("  → it is a DEGRADED corpus. Do not use it as a known-good false-alarm floor.")
    }

    private fun rideFiles(dir: File): Map<String, File> =
        dir.listFiles { f: File -> f.isFile && f.extension == "csv" }
            ?.filterNot { it.name.endsWith("_summary.csv") }
            ?.associateBy { it.name }
            ?: emptyMap()

    @Test
    fun `corpus folders are classified by how much trust they deserve`() {
        val wheels = CorpusLocator.samplesWheels()
        if (wheels.isEmpty()) {
            println(CorpusLocator.describeSkip("SAMPLES classification"))
            return
        }
        assertTrue(wheels.isNotEmpty(), "SAMPLES exists but produced no wheels")
        wheels.forEach { println("  ${it.name} → ${it.kind} [${it.fileCount} rides]") }

        assertEquals(
            Kind.SYNTHETIC_DEGRADED,
            wheels.first { it.name == "AA_BB_CC_DD_EE_FF" }.kind,
            "AABB must be flagged degraded, not healthy"
        )
        assertEquals(
            Kind.MIXED_SOURCES,
            wheels.first { it.name == "EUC World" }.kind,
            "'EUC World' is a flat export folder, not a verified single wheel"
        )
        assertEquals(Kind.REAL_WHEEL, wheels.first { it.name == "18_7A_3E_9C_74_01" }.kind)
    }

    @Test
    fun `no ride list ever contains a summary report`() {
        val all = CorpusLocator.samplesWheels() + CorpusLocator.paperWheels()
        if (all.isEmpty()) {
            println(CorpusLocator.describeSkip("summary-file exclusion check"))
            return
        }
        val leaks = all.flatMap { it.csvPaths }
            .filter { it.substringAfterLast('/').endsWith("_summary.csv") }
        assertTrue(leaks.isEmpty(), "summary reports leaked into the ride lists: $leaks")
        println("✓ No *_summary.csv counted as a ride across ${all.sumOf { it.fileCount }} files")
    }

    @Test
    fun `paper reference stats exist for every paper wheel`() {
        val wheels = CorpusLocator.paperWheels()
        if (wheels.isEmpty()) {
            println(CorpusLocator.describeSkip("paper reference stats"))
            return
        }
        var total = 0
        wheels.forEach { w ->
            val ref = assertNotNull(
                CorpusLocator.referenceStats(w.name),
                "no reference stats for ${w.name}"
            )
            total += ref.size
            val missing = w.csvPaths.map { it.substringAfterLast('/') }.filterNot { ref.containsKey(it) }
            println(
                "  ${w.name}: ${w.fileCount} rides, ${ref.size} reference rows" +
                    if (missing.isEmpty()) "" else ", unmatched: ${missing.take(3)}"
            )
            assertTrue(ref.isNotEmpty(), "${w.name} has an empty reference file")
        }
        println("✓ $total Python reference rows available for cross-validation")
    }
}

