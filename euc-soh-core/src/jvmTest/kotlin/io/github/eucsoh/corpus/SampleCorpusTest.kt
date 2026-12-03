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
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * A1 — put the real corpus under the real pipeline.
 *
 * **What this test is trying to prove.** Every constant Epic A is about to pick
 * (alarm band, CUSUM h, minimum ride size) is a claim about the distribution of
 * `Req` across real rides. Until now that distribution was only known from a
 * Python proxy that never touched this codebase. This test is the point where the
 * plan stops resting on a proxy: it runs the corpus through the actual
 * [io.github.eucsoh.SohAnalyzer] and fails if the real pipeline cannot produce a
 * usable, internally consistent `Req` distribution from real logs.
 *
 * **The four claims, and what breaks if each one fails:**
 * 1. *Every wheel yields rides.* Fails if a folder layout or CSV dialect changed —
 *    the corpus silently stops being evidence.
 * 2. *Enough rides per wheel to say anything statistically.* Below ~8 a CV or a
 *    percentile is noise, so a failure here means the wheel cannot calibrate
 *    anything and must be excluded from A2 rather than averaged in.
 * 3. *No row reaches the stats table with a null `Req_median`.* A null here means a
 *    ride was dropped somewhere upstream; a dropped ride is invisible in the
 *    summary numbers, so the distribution would be biased without looking biased.
 * 4. *The pass fits a CI budget.* If it does not, it gets excluded from the gate
 *    and stops protecting anything.
 *
 * **What this test deliberately does NOT claim.** It asserts nothing about whether
 * the `Req` values are *correct* — only that they exist and are internally
 * consistent. Correctness against the paper is [PaperCorpusCrossValidationTest]'s
 * job, and it currently reports a large gap. A green run here is not evidence the
 * numbers are right.
 *
 * Skips loudly when the corpus is not on the machine, following the
 * `RealLogsIntegrationTest` convention of returning rather than failing — a
 * missing 200 MB corpus is an environment fact, not a regression. The skip is
 * printed loudly on purpose: a silent skip here would let a threshold change
 * through with no evidence behind it.
 */
class SampleCorpusTest {

    private val report = File(CorpusLocator.reportDir(), "soh-corpus.csv")

    /** Wall-clock budget for the whole corpus pass, `-Dsoh.corpus.budget.s`. */
    private val budgetS: Long =
        (System.getProperty("soh.corpus.budget.s") ?: "120").trim().toLongOrNull() ?: 120L

    @Test
    fun `SAMPLES corpus runs through the real pipeline`() {
        val wheels = CorpusLocator.samplesWheels()
        if (wheels.isEmpty()) {
            println(CorpusLocator.describeSkip("SAMPLES corpus"))
            return
        }

        println("=== SAMPLES corpus: ${wheels.size} groups, " +
            "${wheels.sumOf { it.fileCount }} ride files ===")
        CorpusLocator.rideLimit().takeIf { it > 0 }
            ?.let { println("  ⚠ ride cap active (-Dsoh.corpus.limit=$it): partial evidence") }

        val outcomes = wheels.map { w ->
            val o = CorpusAnalysis.analyze(w)
            println("  ✓ ${o.summary()}")
            o
        }
        val totalMs = outcomes.sumOf { it.elapsedMs }
        println("  total analysis: ${totalMs} ms (budget ${budgetS * 1000} ms)")

        outcomes.forEach { o ->
            val name = o.wheel.name
            assertTrue(o.wheel.fileCount > 0, "$name: folder has no ride CSVs")
            assertTrue(
                o.rides.isNotEmpty(),
                "$name: analyzer produced zero rows from ${o.wheel.fileCount} files"
            )

            val floor = minOf(8, o.wheel.fileCount)
            assertTrue(
                o.valid.size >= floor,
                "$name: only ${o.valid.size} rides produced a Req_median, need >= $floor. " +
                    "Rejections: ${o.rejected.groupingBy { it.rejectionReason }.eachCount()}"
            )

            val missing = o.rides.filter { it.reqMedian == null }
            assertTrue(
                missing.isEmpty(),
                "$name: ${missing.size} rows reached the stats table without a Req_median: " +
                    missing.take(5).map { it.file }
            )

            reportOdometer(o)
            reportReqSpread(o)
        }

        writeCorpusCsv(report, outcomes) { CorpusLocator.referenceStats(it) }
        assertTrue(report.isFile && report.length() > 0, "corpus CSV was not written")

        assertTrue(
            totalMs <= budgetS * 1000,
            "corpus pass took ${totalMs} ms, over the ${budgetS * 1000} ms budget — raise " +
                "-Dsoh.corpus.budget.s or cap rides with -Dsoh.corpus.limit"
        )
        println("✓ SAMPLES corpus: ${outcomes.sumOf { it.rides.size }} rides analysed, " +
            "${outcomes.sumOf { it.rejected.size }} rejected, ${totalMs} ms")
    }

    /**
     * Question: can `wheel_km` be trusted as a ride index?
     *
     * Epic C wants to key a baseline to an odometer reading. This measures what the
     * field actually does across the corpus — range, non-positive values, backwards
     * steps, and whether one value is frozen across every ride (which would mean it
     * is a synthetic ramp, not a measured distance).
     *
     * Reported, not asserted: a bad odometer is a finding to design around, not a
     * regression. An earlier version of this test asserted negative values and a
     * value frozen at 797970.0; neither reproduces on the current corpus, so the
     * assertion is gone and the measurement stays.
     */
    private fun reportOdometer(o: WheelOutcome) {
        val kms = o.rides.mapNotNull { it.wheelKm }
        if (kms.isEmpty()) {
            println("    ${o.wheel.name}: ⚠ no wheel_km at all on ${o.rides.size} rides")
            return
        }
        val nonPositive = kms.count { it <= 0.0 }
        val ordered = o.rides.sortedBy { it.datetimeFirst ?: "" }.mapNotNull { it.wheelKm }
        val backwards = ordered.zipWithNext().count { (a, b) -> b < a }
        val frozen = kms.distinct().size == 1
        println(
            "    ${o.wheel.name}: km ${kms.min()}–${kms.max()}, $nonPositive non-positive, " +
                "$backwards backwards steps" +
                if (frozen) ", FROZEN (one value across every ride)" else ""
        )
    }

    /**
     * Question: how much does Req move between two rides of the same wheel that
     * differ only in weather, traffic and riding style?
     *
     * That spread is the noise floor. An alarm band narrower than it fires on
     * ordinary variation; a band wide enough to ignore it may never fire at all.
     * This is the number A2's sweep is trying to beat, so it is measured here
     * rather than assumed — the proxy table implied single-digit CV, the real
     * pipeline is producing double-digit CV on every wheel.
     *
     * Reported, not asserted: a high CV is a finding about the metric, not a broken
     * build. Asserting on it here would make the test red for the wrong reason.
     */
    private fun reportReqSpread(o: WheelOutcome) {
        val reqs = o.valid.mapNotNull { it.reqMedian }.filter { it > 0.0 }
        if (reqs.size < 3) return
        val mean = reqs.average()
        val sd = Math.sqrt(reqs.sumOf { (it - mean) * (it - mean) } / (reqs.size - 1))
        val cv = if (mean > 0) sd / mean * 100.0 else Double.NaN
        println(
            "    ${o.wheel.name}: Req n=${reqs.size} min=${reqs.min().sci()} " +
                "med=${median(reqs).sci()} max=${reqs.max().sci()} " +
                "mean=${mean.sci()} CV=${String.format("%.1f", cv)}%"
        )
    }

    private fun median(values: List<Double>): Double {
        val s = values.sorted()
        val i = s.size / 2
        return if (s.size % 2 == 1) s[i] else (s[i - 1] + s[i]) / 2.0
    }

    private fun Double.sci(): String = String.format("%.5g", this)

    /**
     * Tripwire for whoever writes A2.
     *
     * A false-alarm rate is only meaningful if it is measured on a wheel that is
     * actually healthy. `AA_BB_CC_DD_EE_FF` looks like the cleanest series in
     * `SAMPLES/` — 260 files, tidy MAC folder name — and is in fact the paper's
     * degraded simulation (see [CorpusProvenanceTest]). This test does not re-prove
     * that; it makes the classification impossible to overlook, so a sweep cannot
     * quietly calibrate against a wheel that is supposed to be failing.
     */
    @Test
    fun `degraded corpus is not counted as healthy evidence`() {
        val wheels = CorpusLocator.samplesWheels()
        if (wheels.isEmpty()) {
            println(CorpusLocator.describeSkip("degraded-corpus guard"))
            return
        }
        val degraded = wheels.filter { it.kind == Kind.SYNTHETIC_DEGRADED }
        assertTrue(
            degraded.isNotEmpty(),
            "the synthetic degraded set is expected under SAMPLES; if it moved, update the locator"
        )
        degraded.forEach {
            println("  ${it.name} is ${it.kind} — A2 must not use it as a known-good floor")
        }
    }
}
