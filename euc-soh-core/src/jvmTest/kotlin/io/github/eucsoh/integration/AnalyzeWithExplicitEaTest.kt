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

import io.github.eucsoh.Constants.HIGHER_IS_BAD
import io.github.eucsoh.Constants.Metrics.REQ_MEDIAN
import io.github.eucsoh.Constants.Metrics.R_BATT_MEDIAN
import io.github.eucsoh.Constants.Metrics.SAG_95P
import io.github.eucsoh.Constants.Metrics.TEMP_BOARD_MAX
import io.github.eucsoh.Constants.MetaColumns.FILE
import io.github.eucsoh.SohAnalyzer
import io.github.eucsoh.model.MOSFETParams
import io.github.eucsoh.model.ThresholdInfo
import io.github.eucsoh.synthetic.SyntheticDataGenerator
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.test.*

/**
 * Regression tests for the explicit-Ea path of [SohAnalyzer.analyzeFolderForReq].
 *
 * The two Ea paths are not equivalent: pass 1 (Ea calibration) runs only when the
 * caller leaves `eaJPerMol` null, and it pre-filters the logs that carry no usable
 * load sample.  When an Ea is supplied, pass 1 is skipped and every file reaches
 * pass 2 raw — including a log that parses but yields no sample, which comes back
 * as a FileStats with a null reqMedian and a null nPoints.
 *
 * A background worker always supplies an Ea (it must never auto-calibrate), so one
 * unreadable log must be dropped, not abort the whole folder.
 */
class AnalyzeWithExplicitEaTest {

    private val mosfets = MOSFETParams(
        rDsOn25cTotal = 0.052,
        tempCoeffRel = 0.05,
        rWiring = 0.01
    )

    private val thresholds = mapOf(
        REQ_MEDIAN.csv_code to ThresholdInfo(
            mean = 0.050,
            std = 0.002,
            limit = 0.054,
            direction = HIGHER_IS_BAD
        ),
        R_BATT_MEDIAN.csv_code to ThresholdInfo(
            mean = 0.045,
            std = 0.002,
            limit = 0.049,
            direction = HIGHER_IS_BAD
        ),
        SAG_95P.csv_code to ThresholdInfo(
            mean = 3.5,
            std = 0.5,
            limit = 4.5,
            direction = HIGHER_IS_BAD
        ),
        TEMP_BOARD_MAX.csv_code to ThresholdInfo(
            mean = 40.0,
            std = 5.0,
            limit = 50.0,
            direction = HIGHER_IS_BAD
        )
    )

    private val config = SyntheticDataGenerator.SyntheticConfig(
        years = 5,
        kmPerWeek = 150.0,
        kneeFrac = 0.70,
        mode = SyntheticDataGenerator.DegradationMode.BATT_ONLY,
        finalOffsetSigma = 10.0,
        wheelName = "test_explicit_ea",
        vIdle = 84.0  // 20S pack
    )

    private val tempDir = File.createTempFile("euc_soh_explicit_ea", "").apply {
        delete()
        mkdirs()
    }

    @AfterTest
    fun cleanup() {
        tempDir.deleteRecursively()
    }

    @Test
    fun `explicit Ea drops an unreadable log instead of aborting the folder`() = runBlocking {
        val syntheticDir = newSyntheticFolder("explicit_ea_one_junk")
        val goodPaths = csvPathsOf(syntheticDir)
        val junkPath = writeUnreadableLog(syntheticDir, "junk_parked_log.csv")

        val analyzer = SohAnalyzer(mosfetParams = mosfets)
        val result = analyzer.analyzeFolderForReq(
            csvPaths = goodPaths + junkPath,
            eaJPerMol = 20000.0,
        )

        assertNotNull(result.stats, "Should produce statistics")
        assertEquals(
            goodPaths.size,
            result.stats.rowsCount(),
            "Every good log should still be analysed, and the junk one dropped " +
                    "rather than counted"
        )
        assertFalse(
            fileNamesOf(result).contains(File(junkPath).name),
            "The log without usable samples should not appear in the stats"
        )
        println("✓ Explicit Ea: ${result.stats.rowsCount()}/${goodPaths.size + 1} logs analysed, junk dropped")
    }

    @Test
    fun `explicit Ea still fails when no log has usable samples`() = runBlocking {
        val allJunkDir = File(tempDir, "all_junk").apply { mkdirs() }
        val junkPaths = listOf(
            writeUnreadableLog(allJunkDir, "junk_parked_log_1.csv"),
            writeUnreadableLog(allJunkDir, "junk_parked_log_2.csv")
        )

        val analyzer = SohAnalyzer(mosfetParams = mosfets)
        val failure = assertFailsWith<RuntimeException> {
            analyzer.analyzeFolderForReq(
                csvPaths = junkPaths,
                eaJPerMol = 20000.0,
            )
        }

        assertTrue(
            failure.message?.contains("No valid logs") == true,
            "An all-junk folder must still raise the no-valid-logs failure, got: $failure"
        )
        println("✓ Explicit Ea: folder without any usable log still fails: ${failure.message}")
    }

    @Test
    fun `auto calibrated analysis is unchanged by an unreadable log`() = runBlocking {
        val syntheticDir = newSyntheticFolder("auto_calibrate_one_junk")
        val goodPaths = csvPathsOf(syntheticDir)
        val junkPath = writeUnreadableLog(syntheticDir, "junk_parked_log.csv")

        val analyzer = SohAnalyzer(mosfetParams = mosfets)
        val withoutJunk = analyzer.analyzeFolderForReq(csvPaths = goodPaths)
        val withJunk = analyzer.analyzeFolderForReq(csvPaths = goodPaths + junkPath)

        assertEquals(
            withoutJunk.stats.rowsCount(),
            withJunk.stats.rowsCount(),
            "Pass 1 already rejected the junk log, so the auto-calibrated result must not move"
        )
        assertEquals(
            withoutJunk.eaJPerMol,
            withJunk.eaJPerMol,
            0.0,
            "The calibrated Ea must not move when an unreadable log is present"
        )
        assertFalse(
            fileNamesOf(withJunk).contains(File(junkPath).name),
            "The log without usable samples should not appear in the stats"
        )
        println("✓ Auto-calibrate unchanged: ${withJunk.stats.rowsCount()} logs, Ea=${withJunk.eaJPerMol}")
    }

    /**
     * Builds a folder of good synthetic logs (WheelLog schema) and returns it.
     */
    private fun newSyntheticFolder(name: String): File {
        val syntheticDir = File(tempDir, name)
        SyntheticDataGenerator.generateSyntheticFolder(
            outputDir = syntheticDir,
            thresholds = thresholds,
            config = config
        )
        assertTrue(
            syntheticDir.listFiles()!!.size > 50,
            "Should generate multiple CSV files"
        )
        return syntheticDir
    }

    /**
     * The generated logs, excluding the summary CSV the generator writes next to them.
     */
    private fun csvPathsOf(dir: File): List<String> =
        dir.listFiles()!!
            .filter { it.extension == "csv" && !it.name.contains("summary") }
            .map { it.absolutePath }
            .sorted()

    private fun fileNamesOf(result: SohAnalyzer.AnalysisResult): List<String> =
        result.stats[FILE.csv_code].filterIsInstance<String>()

    /**
     * Writes a log that parses cleanly but carries no usable load sample, and returns
     * its path.
     *
     * The header is the WheelLog schema [SyntheticDataGenerator] itself writes, so the
     * file passes [io.github.eucsoh.frame.LogFrame.readCsv] and the required
     * voltage / current / speed columns are all present — it neither fails the read nor
     * fails the missing-columns check.  Every row has speed 0, so no row clears the
     * `speed > speedThr` condition of the load-sample filter, not even after the current
     * window is widened: `filteredIndices` comes back empty and
     * `computeReqStatsForFile` returns `FileStats(file = …, nPoints = 0)` with a null
     * reqMedian — the "no usable samples" path, not an exception.
     */
    private fun writeUnreadableLog(dir: File, name: String): String {
        val file = File(dir, name)
        file.bufferedWriter().use { writer ->
            writer.write(
                "date,time,totaldistance,voltage,current,phase_current," +
                        "speed,system_temp,temp_motor, battery_level\n"
            )
            for (i in 0 until 600) {
                writer.write(
                    "2026-01-01,00:0${i / 60}:${(i % 60).toString().padStart(2, '0')}," +
                            "1000,84.00,0.50,10.00,0.00,30.00,35.00,90.0\n"
                )
            }
        }
        return file.absolutePath
    }
}

