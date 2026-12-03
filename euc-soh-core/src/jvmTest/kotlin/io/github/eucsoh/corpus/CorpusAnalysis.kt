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

import io.github.eucsoh.Constants
import io.github.eucsoh.SohAnalyzer
import io.github.eucsoh.corpus.CorpusLocator.WheelCorpus
import kotlinx.coroutines.runBlocking
import java.io.File

/** One analysed ride, flattened out of the analyzer's LogFrame. */
data class Ride(
    val wheel: String,
    val file: String,
    val source: String?,
    val datetimeFirst: String?,
    val wheelKm: Double?,
    val nPoints: Int?,
    val reqMedian: Double?,
    val reqMedian25C: Double?,
    val rBattMedian: Double?,
    val tempBoardMax: Double?,
    val tempMotorMax: Double?
)

/** The analyzer's answer for one wheel, plus how long it took. */
class WheelOutcome(
    val wheel: WheelCorpus,
    val result: SohAnalyzer.AnalysisResult,
    val rides: List<Ride>,
    val elapsedMs: Long
) {
    /** Files the analyzer dropped, and why. */
    val rejected: List<SohAnalyzer.FileReport> get() = result.fileReports.filterNot { it.accepted }

    /** Rides that survived the analyzer's own eligibility filter. */
    val valid: List<Ride> get() = rides.filter { it.reqMedian != null }

    fun summary(): String =
        "${wheel.name}: ${rides.size}/${wheel.fileCount} rides in ${elapsedMs} ms " +
            "(Ns=${result.nsGlobal}, ${result.alarms.size} alarms, ${rejected.size} rejected)"
}

/**
 * Runs the real pipeline over a corpus folder and flattens the per-ride table.
 *
 * Deliberately calls the same entry point the desktop and Android apps use
 * ([SohAnalyzer.analyzeFolderForReq]) — the point of Epic A is that the numbers
 * come out of the shipped code path, not a re-implementation of it.
 */
object CorpusAnalysis {

    /**
     * Arrhenius Ea in J/mol. `null` (the default) lets the analyzer auto-calibrate
     * per wheel as the apps do, at the cost of a second pass over every file.
     * Set `-Dsoh.corpus.ea=50000` to pin it and halve the runtime; the paper
     * records 50 kJ/mol for every real wheel.
     */
    private val eaJPerMol: Double?
        get() = (System.getProperty("soh.corpus.ea") ?: System.getenv("SOH_CORPUS_EA"))
            ?.trim()?.toDoubleOrNull()

    fun analyze(wheel: WheelCorpus): WheelOutcome {
        val analyzer = SohAnalyzer()
        val started = System.nanoTime()
        val result = runBlocking {
            analyzer.analyzeFolderForReq(
                csvPaths = wheel.csvPaths,
                eaJPerMol = eaJPerMol
            )
        }
        val elapsedMs = (System.nanoTime() - started) / 1_000_000
        return WheelOutcome(wheel, result, flatten(wheel.name, result), elapsedMs)
    }

    private fun flatten(wheelName: String, result: SohAnalyzer.AnalysisResult): List<Ride> {
        val f = result.stats
        fun col(name: String): List<Any?> = if (f.has(name)) f[name] else emptyList()
        val file = col(Constants.MetaColumns.FILE.csv_code)
        val source = col(Constants.MetaColumns.SOURCE.csv_code)
        val first = col(Constants.MetaColumns.DATETIME_FIRST.csv_code)
        val km = col(Constants.MetaColumns.WHEEL_KM.csv_code)
        val pts = col(Constants.MetaColumns.N_POINTS.csv_code)
        val req = col(Constants.Metrics.REQ_MEDIAN.csv_code)
        val req25 = col(Constants.Metrics.REQ_MEDIAN_25C.csv_code)
        val rbatt = col(Constants.Metrics.R_BATT_MEDIAN.csv_code)
        val tBoard = col(Constants.Metrics.TEMP_BOARD_MAX.csv_code)
        val tMotor = col(Constants.Metrics.TEMP_MOTOR_MAX.csv_code)

        return (0 until f.rowsCount()).map { i ->
            Ride(
                wheel = wheelName,
                file = file.asString(i) ?: "",
                source = source.asString(i),
                datetimeFirst = first.asString(i),
                wheelKm = km.asDouble(i),
                nPoints = pts.asInt(i),
                reqMedian = req.asDouble(i),
                reqMedian25C = req25.asDouble(i),
                rBattMedian = rbatt.asDouble(i),
                tempBoardMax = tBoard.asDouble(i),
                tempMotorMax = tMotor.asDouble(i)
            )
        }
    }

    private fun List<Any?>.asString(i: Int): String? = this.getOrNull(i)?.toString()
    private fun List<Any?>.asDouble(i: Int): Double? =
        (this.getOrNull(i) as? Number)?.toDouble()?.takeIf { it.isFinite() }
    private fun List<Any?>.asInt(i: Int): Int? = (this.getOrNull(i) as? Number)?.toInt()
}

/**
 * Writes the per-ride table so the numbers survive the test run and can be
 * inspected or diffed afterwards. When the paper's reference stats are available
 * for a wheel, the Kotlin value is printed next to the Python one with the delta,
 * which is the "proxy vs real" comparison Epic A exists to produce.
 */
fun writeCorpusCsv(
    out: File,
    outcomes: List<WheelOutcome>,
    reference: (String) -> Map<String, Map<String, String>>?
) {
    val sb = StringBuilder()
    sb.appendLine(
        listOf(
            "wheel", "origin", "kind", "file", "source", "datetime_first", "wheel_km",
            "n_points", "req_median", "req_median_25c", "r_batt_median",
            "temp_board_max", "temp_motor_max",
            "ref_elp_median", "ref_n_points", "ref_wheel_km",
            "req_delta_abs", "req_delta_rel_pct"
        ).joinToString(",")
    )
    var withRef = 0
    outcomes.forEach { o ->
        val ref = reference(o.wheel.name)
        o.rides.forEach { r ->
            val refRow = ref?.get(r.file)
            val refReq = refRow?.get("ELP_median")?.toDoubleOrNull()
            val delta = if (refReq != null && r.reqMedian != null) r.reqMedian - refReq else null
            val rel = delta?.let { d -> refReq?.takeIf { it != 0.0 }?.let { d / it * 100.0 } }
            if (rel != null) withRef++
            sb.appendLine(
                listOf(
                    r.wheel, o.wheel.origin, o.wheel.kind.name, csv(r.file), csv(r.source),
                    csv(r.datetimeFirst), r.wheelKm?.asOrEmpty(), r.nPoints?.asOrEmpty(),
                    r.reqMedian?.asOrEmpty(), r.reqMedian25C?.asOrEmpty(),
                    r.rBattMedian?.asOrEmpty(), r.tempBoardMax?.asOrEmpty(),
                    r.tempMotorMax?.asOrEmpty(),
                    refReq?.asOrEmpty(),
                    refRow?.get("n_points")?.asOrEmpty(),
                    refRow?.get("wheel_km")?.asOrEmpty(),
                    delta?.asOrEmpty(), rel?.roundTo(3)?.asOrEmpty()
                ).joinToString(",")
            )
        }
    }
    out.parentFile?.mkdirs()
    out.writeText(sb.toString())
    println(
        "✓ wrote ${out.path} (${out.length()} bytes, ${outcomes.sumOf { it.rides.size }} rows, " +
            "$withRef joined to a Python reference row)"
    )
}

private fun csv(value: String?): String =
    value?.takeIf { it.isNotEmpty() }
        ?.let { v -> if (v.any { it == ',' || it == '"' }) "\"${v.replace("\"", "\"\"")}\"" else v }
        ?: ""

private fun <T : Any> T.asOrEmpty(): String = toString()

private fun Double.roundTo(places: Int): Double {
    val f = Math.pow(10.0, places.toDouble())
    return Math.round(this * f) / f
}
