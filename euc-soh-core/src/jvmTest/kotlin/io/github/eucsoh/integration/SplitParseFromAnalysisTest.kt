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

package io.github.eucsoh.integration

import io.github.eucsoh.Constants
import io.github.eucsoh.Constants.HIGHER_IS_BAD
import io.github.eucsoh.CsvSource
import io.github.eucsoh.SohAnalyzer
import io.github.eucsoh.analysis.ReqStatsComputer
import io.github.eucsoh.frame.LogFrame
import io.github.eucsoh.model.MOSFETParams
import io.github.eucsoh.model.ThresholdInfo
import io.github.eucsoh.synthetic.SyntheticDataGenerator
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.test.Test
import kotlin.test.AfterTest
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * B3 — the parse / scoring split of [SohAnalyzer].
 *
 * A background worker may only ever parse the log it has not seen yet, then re-score it
 * against the scalars it already cached. That requires the two halves of
 * `analyzeFolderForReq` pass 2 to be callable apart:
 *
 *  - [SohAnalyzer.computeFileStats] reads files and returns [ReqStatsComputer.FileStats];
 *  - [SohAnalyzer.analyzeStats] turns those stats into a [SohAnalyzer.AnalysisResult]
 *    and must never touch the disk again.
 *
 * Fixtures come from [SyntheticDataGenerator] rather than `SAMPLES/` or the paper corpus,
 * which are `-Dsoh.samples.dir`-driven and absent in CI.
 */
class SplitParseFromAnalysisTest {

    private val mosfets = MOSFETParams(
        rDsOn25cTotal = 0.052,
        tempCoeffRel = 0.05,
        rWiring = 0.01
    )

    /**
     * Explicit Ea: a background worker must never auto-calibrate (plan §5, item 8), so
     * this is the only shape the incremental path is allowed to take.
     */
    private val eaJPerMol = 20000.0

    /** Rows already cached when the new ride arrives — the "200 cached rows" of the story. */
    private val cachedRows = 200

    private val thresholds = mapOf(
        Constants.Metrics.REQ_MEDIAN.csv_code to ThresholdInfo(
            mean = 0.050,
            std = 0.002,
            limit = 0.054,
            direction = HIGHER_IS_BAD
        ),
        Constants.Metrics.R_BATT_MEDIAN.csv_code to ThresholdInfo(
            mean = 0.045,
            std = 0.002,
            limit = 0.049,
            direction = HIGHER_IS_BAD
        ),
        Constants.Metrics.SAG_95P.csv_code to ThresholdInfo(
            mean = 3.5,
            std = 0.5,
            limit = 4.5,
            direction = HIGHER_IS_BAD
        ),
        Constants.Metrics.TEMP_BOARD_MAX.csv_code to ThresholdInfo(
            mean = 40.0,
            std = 5.0,
            limit = 50.0,
            direction = HIGHER_IS_BAD
        )
    )

    /** 4 years × 52 weeks = 208 logs, enough to cache 200 and still have a new one. */
    private val config = SyntheticDataGenerator.SyntheticConfig(
        years = 4,
        kmPerWeek = 150.0,
        kneeFrac = 0.70,
        mode = SyntheticDataGenerator.DegradationMode.BATT_ONLY,
        finalOffsetSigma = 10.0,
        wheelName = "test_split_parse",
        vIdle = 84.0  // 20S pack
    )

    private val tempDir = File.createTempFile("euc_soh_split_parse", "").apply {
        delete()
        mkdirs()
    }

    @AfterTest
    fun cleanup() {
        tempDir.deleteRecursively()
    }

    /**
     * Scoring a new ride against a cached corpus must cost zero file reads, and must be
     * reproducible: same rows in, same result out.
     */
    @Test
    fun `analyzeStats reads no file and is deterministic`() = runBlocking {
        val paths = csvPathsOf(newSyntheticFolder("split_io_free"))
        assertTrue(
            paths.size > cachedRows,
            "Fixture must hold more than $cachedRows logs, got ${paths.size}"
        )

        val source = CountingCsvSource()
        val analyzer = SohAnalyzer(csvSource = source, mosfetParams = mosfets)

        // Parse the cached corpus once — this is the only expensive pass.
        val cached = analyzer.computeFileStats(paths.take(cachedRows), eaJPerMol)
        assertEquals(cachedRows, cached.size, "Every cached log should parse")
        assertEquals(cachedRows, source.reads, "Parsing should read exactly one file per path")

        // Parse the one new ride.
        val newRide = analyzer.computeFileStats(listOf(paths[cachedRows]), eaJPerMol).single()
        assertEquals(cachedRows + 1, source.reads, "New ride should cost exactly one file read")

        val readsBefore = source.reads
        val listingsBefore = source.listings

        val first = analyzer.analyzeStats(cached + newRide, eaJPerMol)
        val second = analyzer.analyzeStats(cached + newRide, eaJPerMol)

        assertEquals(
            readsBefore,
            source.reads,
            "analyzeStats scored ${cached.size + 1} rows while opening ${source.reads - readsBefore} " +
                    "files — it must open none"
        )
        assertEquals(
            listingsBefore,
            source.listings,
            "analyzeStats must not list a folder either"
        )
        assertEquals(
            cachedRows + 1,
            first.stats.rowsCount(),
            "The cached rows and the new ride should all be scored"
        )

        // Determinism: LogFrame has no equals, so compare the rendered frame cell by cell.
        assertEquals(render(first.stats), render(second.stats), "Stats frame must be reproducible")
        assertEquals(first.alarms, second.alarms, "Alarms must be reproducible")
        assertEquals(first.thresholds, second.thresholds, "Thresholds must be reproducible")
        assertEquals(first.plotData, second.plotData, "Plot data must be reproducible")
        assertEquals(first.eaJPerMol, second.eaJPerMol)
        assertEquals(first.nsGlobal, second.nsGlobal)
        assertEquals(first.vNominal, second.vNominal)
        assertEquals(first.rPackNominal, second.rPackNominal)
        assertEquals(first.fileReports, second.fileReports)

        println(
            "✓ analyzeStats: ${first.stats.rowsCount()} rows scored, " +
                    "${source.reads - readsBefore} file reads, ${first.alarms.size} alarms"
        )
    }

    /**
     * Parsing only the newest log must give the same numbers the full-corpus analysis
     * produces for it — that is what lets a worker cache scalars instead of re-parsing.
     */
    @Test
    fun `computeFileStats on the newest log reproduces the last row of the full analysis`() =
        runBlocking {
            val paths = csvPathsOf(newSyntheticFolder("split_equivalence"))
            val newest = paths.last()

            val analyzer = SohAnalyzer(mosfetParams = mosfets)
            val full = analyzer.analyzeFolderForReq(csvPaths = paths, eaJPerMol = eaJPerMol)
            val one = analyzer.computeFileStats(listOf(newest), eaJPerMol).single()

            assertEquals(File(newest).name, one.file, "computeFileStats should return the log asked for")

            val stats = full.stats
            val lastRow = stats.rowsCount() - 1
            assertEquals(
                File(newest).name,
                stats[Constants.MetaColumns.FILE.csv_code][lastRow],
                "The newest log should be the last row of the datetime-sorted stats"
            )
            assertFileStatsMatchesRow(one, stats, lastRow)

            println(
                "✓ computeFileStats(newOnly) matches row $lastRow of " +
                        "analyzeFolderForReq(${paths.size} logs)"
            )
        }

    /**
     * A [CsvSource] that counts every access, so "no file I/O" is an assertion instead of
     * a claim. Built the way TuxWheelLogsParsingTest:51 builds its source.
     */
    private class CountingCsvSource : CsvSource {
        var reads = 0
            private set
        var listings = 0
            private set

        override fun readCsv(path: String): String {
            reads++
            return File(path).readText(Charsets.UTF_8)
        }

        override fun listCsvFiles(folderPath: String): List<String> {
            listings++
            return File(folderPath).listFiles()
                ?.filter { it.extension == "csv" }
                ?.map { it.absolutePath }
                ?: emptyList()
        }
    }

    /**
     * Every column [SohAnalyzer] builds its stats frame from, paired with the value the
     * [ReqStatsComputer.FileStats] row carries. `readError`, `tooBig` and
     * `fallbackDtUsed` are parse diagnostics and never reach the frame.
     */
    private fun frameColumnsOf(stats: ReqStatsComputer.FileStats): List<Pair<String, Any?>> =
        listOf(
            Constants.MetaColumns.FILE.csv_code to stats.file,
            Constants.MetaColumns.SOURCE.csv_code to stats.source,
            Constants.MetaColumns.DATETIME_FIRST.csv_code to stats.datetimeFirst,
            Constants.MetaColumns.WHEEL_KM.csv_code to stats.wheelKm,
            Constants.MetaColumns.WHEEL_KM_SOURCE.csv_code to stats.wheelKmSource,
            Constants.MetaColumns.V_IDLE.csv_code to stats.vIdle,
            Constants.MetaColumns.NS.csv_code to stats.ns,
            Constants.MetaColumns.SOC_REF_OK.csv_code to stats.socRefOk,
            Constants.MetaColumns.SOC_REF_V_FULL.csv_code to stats.socRefVFull,
            Constants.MetaColumns.N_POINTS.csv_code to stats.nPoints,
            Constants.Metrics.REQ_MEAN.csv_code to stats.reqMean,
            Constants.Metrics.REQ_MEDIAN.csv_code to stats.reqMedian,
            Constants.Metrics.REQ_MEDIAN_25C.csv_code to stats.reqMedian25C,
            Constants.Metrics.REQ_95P.csv_code to stats.req95p,
            Constants.Metrics.SAG_95P.csv_code to stats.sag95p,
            Constants.Metrics.SAG_MAX.csv_code to stats.sagMax,
            Constants.Metrics.V_MIN_STRONG.csv_code to stats.vMinStrong,
            Constants.Metrics.I_MAX.csv_code to stats.iMax,
            Constants.Metrics.I_95P.csv_code to stats.i95p,
            Constants.Metrics.TEMP_BOARD_MAX.csv_code to stats.tempBoardMax,
            Constants.Metrics.TEMP_MOTOR_MAX.csv_code to stats.tempMotorMax,
            Constants.Metrics.I_PHASE2_INT.csv_code to stats.iPhase2Int,
            Constants.Metrics.I_PHASE_MAX.csv_code to stats.iPhaseMax,
            Constants.Metrics.I_PHASE_95P.csv_code to stats.iPhase95p,
            Constants.Metrics.R_MOSFET_HOT.csv_code to stats.rMosfetHot,
            Constants.Metrics.R_BATT_MEDIAN.csv_code to stats.rBattMedian,
            Constants.Metrics.R_BATT_MEDIAN_25C.csv_code to stats.rBattMedian25C,
            Constants.Metrics.PWM_95P.csv_code to stats.pwm95p,
            Constants.Metrics.PWM_MAX.csv_code to stats.pwmMax,
            Constants.Metrics.PWM_MEDIAN.csv_code to stats.pwmMedian
        )

    /**
     * Asserts every metric of [stats] against the frame [row], column by column, so a
     * mismatch names the column that moved.
     */
    private fun assertFileStatsMatchesRow(
        stats: ReqStatsComputer.FileStats,
        frame: LogFrame,
        row: Int
    ) {
        for ((column, expected) in frameColumnsOf(stats)) {
            assertTrue(frame.has(column), "Stats frame has no column '$column'")
            val actual = frame[column][row]
            val same = when {
                expected is Number && actual is Number -> expected.toDouble() == actual.toDouble()
                else -> expected == actual
            }
            assertTrue(same, "Column '$column' differs: FileStats=$expected stats row=$actual")
        }
    }

    /** Renders a whole frame so two runs can be compared without LogFrame.equals(). */
    private fun render(frame: LogFrame): String =
        frame.columnNames().sorted().joinToString("\n") { column ->
            "$column=" + frame[column].joinToString("|") { it?.toString() ?: "null" }
        }

    /** Builds a folder of good synthetic WheelLog logs and returns it. */
    private fun newSyntheticFolder(name: String): File {
        val syntheticDir = File(tempDir, name)
        SyntheticDataGenerator.generateSyntheticFolder(
            outputDir = syntheticDir,
            thresholds = thresholds,
            config = config
        )
        assertTrue(
            syntheticDir.listFiles()!!.size > cachedRows,
            "Should generate more than $cachedRows CSV files"
        )
        return syntheticDir
    }

    /**
     * The generated logs, excluding the summary CSV the generator writes next to them.
     * Names are zero-padded indices, so this order is also the chronological order.
     */
    private fun csvPathsOf(dir: File): List<String> =
        dir.listFiles()!!
            .filter { it.extension == "csv" && !it.name.contains("summary") }
            .map { it.absolutePath }
            .sorted()
}


