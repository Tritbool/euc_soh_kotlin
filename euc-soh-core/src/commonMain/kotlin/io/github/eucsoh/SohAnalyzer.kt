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

package io.github.eucsoh

import io.github.eucsoh.frame.LogFrame
import io.github.eucsoh.util.toFixed

import io.github.eucsoh.Constants.ANALYZING
import io.github.eucsoh.Constants.CALIBRATING
import io.github.eucsoh.Constants.DONE
import io.github.eucsoh.Constants.LOWER_REQ
import io.github.eucsoh.Constants.MIN_POINTS
import io.github.eucsoh.Constants.MetaColumns.DATETIME_FIRST
import io.github.eucsoh.Constants.MetaColumns.FILE
import io.github.eucsoh.Constants.MetaColumns.NS
import io.github.eucsoh.Constants.MetaColumns.N_POINTS
import io.github.eucsoh.Constants.MetaColumns.SOC_REF_OK
import io.github.eucsoh.Constants.MetaColumns.SOC_REF_V_FULL
import io.github.eucsoh.Constants.MetaColumns.SOURCE
import io.github.eucsoh.Constants.MetaColumns.V_IDLE
import io.github.eucsoh.Constants.MetaColumns.WHEEL_KM
import io.github.eucsoh.Constants.MetaColumns.WHEEL_KM_SOURCE
import io.github.eucsoh.Constants.Metrics
import io.github.eucsoh.Constants.Metrics.I_95P
import io.github.eucsoh.Constants.Metrics.I_MAX
import io.github.eucsoh.Constants.Metrics.I_PHASE2_INT
import io.github.eucsoh.Constants.Metrics.I_PHASE_95P
import io.github.eucsoh.Constants.Metrics.I_PHASE_MAX
import io.github.eucsoh.Constants.Metrics.PWM_95P
import io.github.eucsoh.Constants.Metrics.PWM_MAX
import io.github.eucsoh.Constants.Metrics.PWM_MEDIAN
import io.github.eucsoh.Constants.Metrics.REQ_95P
import io.github.eucsoh.Constants.Metrics.REQ_MEAN
import io.github.eucsoh.Constants.Metrics.REQ_MEDIAN
import io.github.eucsoh.Constants.Metrics.REQ_MEDIAN_25C
import io.github.eucsoh.Constants.Metrics.R_BATT_MEDIAN
import io.github.eucsoh.Constants.Metrics.R_BATT_MEDIAN_25C
import io.github.eucsoh.Constants.Metrics.R_MOSFET_HOT
import io.github.eucsoh.Constants.Metrics.SAG_95P
import io.github.eucsoh.Constants.Metrics.SAG_MAX
import io.github.eucsoh.Constants.Metrics.TEMP_BOARD_MAX
import io.github.eucsoh.Constants.Metrics.TEMP_MOTOR_MAX
import io.github.eucsoh.Constants.Metrics.V_MIN_STRONG
import io.github.eucsoh.analysis.ArrheniusNormalizer
import io.github.eucsoh.analysis.CUSUMDetector
import io.github.eucsoh.analysis.GaussianAlarmDetector
import io.github.eucsoh.analysis.PackInference
import io.github.eucsoh.analysis.ReqStatsComputer
import io.github.eucsoh.analysis.TrendDetector
import io.github.eucsoh.model.MOSFETParams
import io.github.eucsoh.model.PlotData
import io.github.eucsoh.model.ThresholdInfo
import kotlinx.coroutines.coroutineScope

/**
 * Main orchestrator for SoH analysis.
 */
class SohAnalyzer(
    private val csvSource: CsvSource? = null,
    private val mosfetParams: MOSFETParams? = null,
    private val logger: Logger = NoOpLogger
) {
    private val TAG: String = "SohAnalyzer"

    data class FileReport(
        val path: String,          // chemin complet original
        val fileName: String,      // basename
        val source: String?,       // "wheellog" / "tuxwheel" / "euc_world" / "darkness_bot" / null
        val accepted: Boolean,
        val rejectionReason: String? = null,  // null si accepted
        val nPoints: Int? = null,
        val reqMedian: Double? = null,
        val wheelKm: Double? = null
    )

    data class AnalysisResult(
        val stats: LogFrame,
        val alarms: List<GaussianAlarmDetector.Alarm>,
        val thresholds: Map<String, ThresholdInfo>,
        val eaJPerMol: Double,
        val nsGlobal: Int?,
        val vNominal: Double?,
        val rPackNominal: Double?,
        val plotData: PlotData,
        val fileReports: List<FileReport>,
        val macAddress: String? = null
    )

    data class SummaryData(
        val wheelName: String,
        val reqBand: ReqBand,
        val globalStats: GlobalStats,
        val pack: PackInfo,
        val socVoltageAvailable: Boolean,
        val battReqBand: ReqBand?,
        val arrhenius: ArrheniusInfo,
        val logs: List<Map<String, Any?>>
    ) {
        data class ReqBand(val low: Double, val high: Double)

        data class GlobalStats(
            val kmMin: Double,
            val kmMax: Double,
            val reqMedianMin: Double,
            val reqMedianMax: Double,
            val rBattMedianMin: Double?,
            val rBattMedianMax: Double?,
            val rMosfetHotMin: Double?,
            val rMosfetHotMax: Double?
        )

        data class PackInfo(
            val ns: Int?,
            val vNominal: Double?,
            val rPackNominal: Double?
        )

        data class ArrheniusInfo(
            val eaKjPerMol: Double,
            val autoCalibrated: Boolean
        )
    }


    /**
     * Analyzes all CSV files in a folder/list.
     * 
     * @param csvPaths List of CSV file paths
     * @param optimalFrac Fraction of best logs to use for baseline
     * @param eaJPerMol Arrhenius activation energy (null = auto-calibrate)
     */
    suspend fun analyzeFolderForReq(
        csvPaths: List<String>,
        optimalFrac: Double = 0.3,
        eaJPerMol: Double? = null,
        onProgress: ((current: Int, total: Int, phase: String) -> Unit)? = null,
        macAddress: String? = null
    ): AnalysisResult = coroutineScope {

        logger.d(TAG, "Starting analysis of ${csvPaths.size} files")
        val validCsvPath = mutableListOf<String>()
        val fileReports = mutableListOf<FileReport>()
        // Pass 1: Calibrate Ea if needed
        var ea = eaJPerMol
        if (ea == null) {
            logger.d(TAG, "Pass 1: Ea calibration")

            val tempStats =
                csvPaths.mapIndexedNotNull { idx, path ->
                    val filename = path.substringAfterLast('/')
                    logger.d(TAG, "  Processing [$idx/${csvPaths.size}] $filename")
                    onProgress?.invoke(idx, csvPaths.size, CALIBRATING)
                    try {
                        val result = ReqStatsComputer.computeReqStatsForFile(
                            csvPath = path,
                            csvSource = csvSource,
                            mosfetParams = mosfetParams,
                            eaJPerMol = null,
                            logger = logger
                        )
                        logger.d(
                            TAG,
                            "  [$idx] SUCCESS: ${result?.nPoints ?: MIN_POINTS} points, req=${result?.reqMedian ?: LOWER_REQ}"
                        )
                        if ((result?.reqMedian ?: LOWER_REQ) > LOWER_REQ &&
                            (result?.tempBoardMax) != null &&
                            (result?.nPoints ?: MIN_POINTS) >= MIN_POINTS
                        ) {
                            validCsvPath.add(path)

                            val fileName = path.substringAfterLast('/')
                            val source = result.source          // voir ci-dessous
                            fileReports.add(
                                FileReport(
                                    path, fileName, source, true,
                                    nPoints = result.nPoints,
                                    reqMedian = result.reqMedian,
                                    wheelKm = result.wheelKm
                                )
                            )
                        } else {
                            val fileName = path.substringAfterLast('/')
                            val source = result?.source       // voir ci-dessous
                            val fileReport = when {
                                (result?.readError ?: false) ->
                                    FileReport(
                                        path, fileName, source, false,
                                        rejectionReason = "File read error",
                                        nPoints = result?.nPoints ?: 0
                                    )

                                (result?.nPoints ?: MIN_POINTS) < MIN_POINTS ->
                                    FileReport(
                                        path, fileName, source, false,
                                        rejectionReason = "Too few points (${result?.nPoints!!} < 50)",
                                        nPoints = result?.nPoints ?: 0
                                    )

                                (result?.tooBig ?: false) ->
                                    FileReport(
                                        path, fileName, source, false,
                                        rejectionReason = "File too big for processing",
                                        nPoints = result?.nPoints ?: 0
                                    )

                                (result?.reqMedian ?: LOWER_REQ) <= LOWER_REQ ->
                                    FileReport(
                                        path, fileName, source, false,
                                        rejectionReason = "Req not computable (reqMedian = ${result?.reqMedian ?: LOWER_REQ})",
                                        nPoints = result?.nPoints ?: 0
                                    )

                                else ->
                                    throw Exception("Error when adding file report for file $path")
                            }
                            fileReports.add(fileReport)
                        }

                        result
                    } catch (e: Exception) {
                        logger.e(
                            TAG,
                            "  [$idx] FAILED: ${e::class.simpleName}: ${e.message}",
                            e
                        )
                        fileReports.add(
                            FileReport(
                                path, path.substringAfterLast('/'), "Unknown", false,
                                rejectionReason = "File unreadable or parse error"
                            )
                        )
                        null
                    }
                }


            logger.d(TAG, "Pass 1: ${tempStats.size}/${csvPaths.size} files exploitable")

            if (tempStats.isEmpty()) {
                throw RuntimeException("No exploitable logs for calibration (0/${csvPaths.size} files readable)")
            }

            // Filter stats with critical null values for calibration
            val validTempStats = tempStats.filter { stat ->
                (stat.reqMedian
                    ?: 0.0) > LOWER_REQ && stat.tempBoardMax != null && (stat.nPoints
                    ?: 0) >= MIN_POINTS
            }

            logger.d(
                TAG,
                "Pass 1: ${validTempStats.size}/${tempStats.size} stats valid for calibration"
            )

            if (validTempStats.isEmpty()) {
                throw RuntimeException("No valid logs for calibration: all logs missing temperature or have insufficient data points")
            }

            val dfTemp = statsToDataFrame(validTempStats)
            ea = ArrheniusNormalizer.calibrateEaFromDataFrame(
                df = dfTemp,
                metric = REQ_MEDIAN.csv_code,
                tempCol = TEMP_BOARD_MAX.csv_code
            )

            logger.d(TAG, "Calibrated Ea: ${ea / 1000.0} kJ/mol")
        }

        // Pass 2: Final analysis with calibrated Ea
        logger.d(TAG, "Pass 2: Final analysis with Ea=${ea / 1000.0} kJ/mol")
        val finalPaths = when {
            eaJPerMol == null -> validCsvPath.toList()
            else -> csvPaths
        }

        val finalStats = computeFileStats(
            paths = finalPaths,
            eaJPerMol = ea,
            onProgress = onProgress
        )

        val result = analyzeStats(
            rows = finalStats,
            eaJPerMol = ea,
            optimalFrac = optimalFrac,
            autoCalibrated = eaJPerMol == null,
            fileReports = fileReports.toList(),
            macAddress = macAddress
        )

        onProgress?.invoke(finalPaths.size, finalPaths.size, DONE)

        result
    }

    /**
     * Parses [paths] into one [ReqStatsComputer.FileStats] per readable file, with no
     * thresholds, no baseline and no alarms: the parse half of [analyzeFolderForReq]
     * pass 2, lifted unchanged.
     *
     * This is the half a background worker runs on new files only, so a ride costs the
     * CPU of its own file instead of the whole corpus. The scalars returned are pure
     * functions of the file and of [eaJPerMol], so they can be cached and re-scored any
     * number of times by [analyzeStats] without reading anything again.
     *
     * @param paths CSV file paths to parse.
     * @param eaJPerMol Arrhenius Ea used to normalise Req to 25 °C. Pass the wheel's
     *   frozen Ea; `null` leaves the values un-normalised, which is what pass 1 does
     *   while it is still looking for an Ea.
     * @param onProgress optional progress callback, reported with the ANALYZING phase.
     * @return the parsed stats, in the order of [paths]; a file that throws is skipped.
     * @throws RuntimeException if no file produced any stats.
     */
    suspend fun computeFileStats(
        paths: List<String>,
        eaJPerMol: Double? = null,
        onProgress: ((current: Int, total: Int, phase: String) -> Unit)? = null
    ): List<ReqStatsComputer.FileStats> {
        val finalStats =
            paths.mapIndexedNotNull { idx, path ->
                onProgress?.invoke(idx, paths.size, ANALYZING)
                try {
                    ReqStatsComputer.computeReqStatsForFile(
                        csvPath = path,
                        csvSource = csvSource,
                        mosfetParams = mosfetParams,
                        eaJPerMol = eaJPerMol,
                        logger = logger
                    )
                } catch (e: Exception) {
                    logger.e(TAG, "  Pass2 [$idx] FAILED: ${e.message}", e)
                    null
                }
            }

        logger.d(TAG, "Pass 2: ${finalStats.size}/${paths.size} files processed")

        if (finalStats.isEmpty()) {
            throw RuntimeException("No exploitable logs in folder (0/${paths.size} files readable)")
        }

        return finalStats
    }

    /**
     * Scores already-parsed [rows] and builds the same [AnalysisResult]
     * [analyzeFolderForReq] does: the scoring half of pass 2, lifted unchanged.
     *
     * Pure arithmetic — no file is read, nothing is suspended, and the same [rows]
     * always produce the same result. This is the half a background worker re-runs on
     * every new ride against the scalars it already has cached.
     *
     * The plan sketches this as `analyzeStats(rows, band: FrozenBand)`. `FrozenBand` is
     * story D1's type and does not exist yet; what this body actually consumes today is
     * the calibrated Ea, the baseline fraction, the auto-calibrated flag, the pass-1
     * file reports and the wheel MAC, so those are the parameters. When D1 lands, a
     * frozen band folds in alongside [rows] without disturbing them.
     *
     * @param rows parsed stats to score, in any order — they are sorted by datetime here.
     * @param eaJPerMol the Ea in force for [rows]; recorded on the result.
     * @param optimalFrac fraction of best logs defining the Req band and the Gaussian
     *   thresholds.
     * @param autoCalibrated whether [eaJPerMol] was calibrated during this analysis
     *   (true) or supplied by the caller (false — the only acceptable value on a
     *   background path). Recorded on the stats as `arrhenius_auto_calibrated`.
     * @param fileReports pass-1 accept/reject reports to carry onto the result.
     * @param macAddress wheel MAC this analysis belongs to, carried onto the result.
     * @throws RuntimeException if [rows] is empty, or nothing survives the validity filter.
     */
    fun analyzeStats(
        rows: List<ReqStatsComputer.FileStats>,
        eaJPerMol: Double,
        optimalFrac: Double = 0.3,
        autoCalibrated: Boolean = false,
        fileReports: List<FileReport> = emptyList(),
        macAddress: String? = null
    ): AnalysisResult {
        // Filter stats with minimum required data.
        // A log that parses but carries no usable load sample comes back with a null
        // reqMedian and a null nPoints. With an explicit Ea, pass 1 never ran to
        // pre-filter it, so it arrives raw here: drop it the way pass 1 drops it.
        // Asserting here lost the whole folder over one unreadable log.
        val validStats = rows.filter { stat ->
            (stat.reqMedian ?: LOWER_REQ) > LOWER_REQ && (stat.nPoints ?: 0) >= MIN_POINTS
        }

        if (validStats.size < rows.size) {
            logger.d(
                TAG,
                "Pass 2: ${rows.size - validStats.size}/${rows.size} files " +
                        "dropped (no usable load samples)"
            )
        }

        logger.d(TAG, "Final: ${validStats.size}/${rows.size} stats valid")

        if (validStats.isEmpty()) {
            throw RuntimeException("No valid logs after filtering (all logs have insufficient data points or invalid Req)")
        }

        var dfStats = statsToDataFrame(validStats)

        val cusumData = mutableMapOf<Metrics, CUSUMDetector.CUSUMResult>()
        val trendData = mutableMapOf<Metrics, TrendDetector.TrendResult>()

        // Sort by datetime
        dfStats = dfStats.sortBy(DATETIME_FIRST.csv_code)

        // Pack inference
        val (nsGlobal, vNominal) = PackInference.inferPackConfig(dfStats)
        val rPackNominal = PackInference.computePackNominalResistance(
            nsGlobal,
            vNominal,
            mosfetParams?.nParallel ?: 1
        )

        logger.d(TAG, "Pack config: Ns=$nsGlobal, Vnom=$vNominal, Rpack=$rPackNominal")

        // Compute Req band (10th-90th percentile of optimal logs)
        val dfSorted = dfStats.sortBy(REQ_MEDIAN.csv_code)
        val nOpt = maxOf(3, (dfSorted.rowsCount() * optimalFrac).toInt())
        val dfOpt = dfSorted.take(nOpt)

        val reqBandLow = quantile(
            dfOpt[REQ_MEDIAN.csv_code].filterIsInstance<Number>()
                .map { it.toDouble() },
            0.10
        )
        val reqBandHigh = quantile(
            dfOpt[REQ_MEDIAN.csv_code].filterIsInstance<Number>()
                .map { it.toDouble() },
            0.90
        )

        // Add derived columns
        dfStats = dfStats.addConstant("Req_band_low", reqBandLow)
        dfStats = dfStats.addConstant("Req_band_high", reqBandHigh)
        dfStats = dfStats.addConstant(Constants.MetaColumns.NS_GLOBAL.csv_code, nsGlobal)
        dfStats = dfStats.addConstant(Constants.MetaColumns.V_NOMINAL.csv_code, vNominal)
        dfStats = dfStats.addConstant(Constants.MetaColumns.R_PACK_NOMINAL.csv_code, rPackNominal)
        dfStats = dfStats.addConstant("arrhenius_ea_j_per_mol", eaJPerMol)
        dfStats = dfStats.addConstant("arrhenius_ea_kj_per_mol", eaJPerMol / 1000.0)
        dfStats = dfStats.addConstant("arrhenius_auto_calibrated", autoCalibrated)

        // Compute thresholds
        val thresholds = GaussianAlarmDetector.computeThresholds(
            df = dfStats,
            optimalFrac = optimalFrac,
            nSigma = 2.0,
            logger = logger
        )

        // Detect alarms
        val gaussianAlarms = GaussianAlarmDetector.detectAlarms(
            df = dfStats,
            thresholds = thresholds,
            checkAbsoluteLimit = true,
            rPackNominal = rPackNominal
        )

        // CUSUM alarms
        val cusumAlarms = mutableListOf<GaussianAlarmDetector.Alarm>()
        val kmMax = dfStats[WHEEL_KM.csv_code]
            .filterIsInstance<Number>()
            .maxOfOrNull { it.toDouble() } ?: 0.0
        val refKmMax = kmMax * 0.3
        val testKmMin = refKmMax

        for (metric in Constants.CUSUM_METRICS) {
            if (metric.csv_code !in dfStats.columnNames()) continue

            val cusumResult = CUSUMDetector.detectCUSUM(
                df = dfStats,
                metric = metric.csv_code,
                refKmMax = refKmMax,
                testKmMin = testKmMin
            )

            if (cusumResult.alarmKm.isNotEmpty()) {
                val firstAlarmKm = cusumResult.alarmKm.first()

                cusumData[metric] = cusumResult

                // Retrouver l'index de ligne dans dfStats dont wheel_km == firstAlarmKm
                val firstIdx = (0 until dfStats.rowsCount()).firstOrNull { i ->
                    (dfStats[WHEEL_KM.csv_code][i] as? Number)?.toDouble() == firstAlarmKm
                }

                if (firstIdx != null) {
                    cusumAlarms.add(
                        GaussianAlarmDetector.Alarm(
                            file = (dfStats[FILE.csv_code][firstIdx] as? String) ?: "unknown",
                            wheelKm = (dfStats[WHEEL_KM.csv_code][firstIdx] as? Number)?.toDouble(),
                            datetimeFirst = dfStats[DATETIME_FIRST.csv_code][firstIdx] as? String,
                            reasons = "Regime change detected on $metric (CUSUM): " +
                                    "µ_ref=${cusumResult.muRef?.let { (it).toFixed(4) }}, " +
                                    "σ_ref=${cusumResult.sigmaRef?.let { (it).toFixed(4) }}"
                        )
                    )
                }
            }
        }

        // Linear trend alarms
        val trendAlarms = mutableListOf<GaussianAlarmDetector.Alarm>()
        for (metric in Constants.TREND_METRICS) {
            if (metric.csv_code !in dfStats.columnNames()) continue

            val trendResult = TrendDetector.detectTrendLinear(
                df = dfStats,
                metric = metric.csv_code
            )

            if (trendResult.isSignificant && trendResult.slope != null) {

                trendData[metric] = trendResult

                val slopePer1000km = trendResult.slope * 1000.0
                trendAlarms.add(
                    GaussianAlarmDetector.Alarm(
                        file = "TREND_ANALYSIS",
                        wheelKm = kmMax,
                        datetimeFirst = dfStats[DATETIME_FIRST.csv_code][dfStats.rowsCount() - 1] as? String,
                        reasons = "Upward trend on $metric: +${(slopePer1000km).toFixed(4)}Ω/1000km " +
                                "(p=${trendResult.pValue?.let { it.toFixed(3) }})"
                    )
                )
            }
        }

        val allAlarms = gaussianAlarms + cusumAlarms + trendAlarms

        logger.d(TAG, "Analysis complete: ${allAlarms.size} alarms detected")

        val plotData = buildPlotData(dfStats, thresholds, cusumData, trendData, rPackNominal)

        return AnalysisResult(
            stats = dfStats,
            alarms = allAlarms,
            thresholds = thresholds,
            eaJPerMol = eaJPerMol,
            nsGlobal = nsGlobal,
            vNominal = vNominal,
            rPackNominal = rPackNominal,
            plotData = plotData,
            fileReports = fileReports,
            macAddress = macAddress
        )
    }

    private fun buildPlotData(
        dfStats: LogFrame,
        thresholds: Map<String, ThresholdInfo>,
        cusumData : Map<Metrics, CUSUMDetector.CUSUMResult>,
        trendData : Map<Metrics, TrendDetector.TrendResult>,
        rPackNominal: Double?
    ): PlotData {
        val series = mutableMapOf<Metrics, List<Pair<Double, Double>>>()
        val gaussianResults = mutableMapOf<Metrics, PlotData.GaussianPlotResult>()
        val cusumResults = mutableMapOf<Metrics, PlotData.CusumPlotResult>()
        val trendResults = mutableMapOf<Metrics, PlotData.TrendPlotResult>()
        val inflexionResults = mutableMapOf<Metrics, PlotData.InflexionPlotResult>()

        for (metric in Metrics.entries) {
            if (metric.csv_code !in dfStats.columnNames()) continue
            // Série brute
            val pts = (0 until dfStats.rowsCount()).mapNotNull { i ->
                val km =
                    (dfStats[WHEEL_KM.csv_code][i] as? Number)?.toDouble()
                        ?: return@mapNotNull null
                val v =
                    (dfStats[metric.csv_code][i] as? Number)?.toDouble()
                        ?: return@mapNotNull null
                km to v
            }.sortedBy { it.first }
            if (pts.size < 3) continue
            series[metric] = pts

            val t = thresholds[metric.csv_code] ?: continue
            logger.d(TAG,"buildPlotData current metric: $metric")
            gaussianResults[metric] = PlotData.GaussianPlotResult(
                mu = t.mean,
                sigma = t.std,
                higherIsBad = metric.higher_is_bad
            )

            // CUSUM (métriques concernées uniquement)
            if (metric in Constants.CUSUM_METRICS) {
                val r = cusumData[metric]?: CUSUMDetector.CUSUMResult(emptyList(),null,null)

                if (r.muRef != null && r.sigmaRef != null) {
                    cusumResults[metric] = PlotData.CusumPlotResult(
                        alarmKm = r.alarmKm.toSet(),
                        muRef = r.muRef,
                        sigmaRef = r.sigmaRef,
                        hSigma = 5.0
                    )
                }
            }

            // Trend
            if (metric in Constants.TREND_METRICS) {
                val r = trendData[metric]?: TrendDetector.TrendResult(null,null,false)
                if (r.slope != null) {
                    val xVals = pts.map { it.first }
                    val yVals = pts.map { it.second }
                    val n = xVals.size
                    val sx = xVals.sum()
                    val sy = yVals.sum()
                    val intercept = (sy - r.slope * sx) / n
                    trendResults[metric] = PlotData.TrendPlotResult(
                        slope = r.slope,
                        intercept = intercept,
                        isSignificant = r.isSignificant,
                        pValue = r.pValue
                    )
                }

                // Inflexion
                val ri = TrendDetector.detectSlopeInflexions(
                    df = dfStats,
                    metric = metric.csv_code,
                    thresholds = thresholds,       // déjà calculé plus haut
                    highIsBad = metric.higher_is_bad
                )
                val limit = thresholds[metric.csv_code]?.limit
                    ?: (pts.map { it.second }.average() + 1.25 * run {
                        val m = pts.map { it.second }.average()
                        kotlin.math.sqrt(pts.sumOf { (it.second - m) * (it.second - m) } / (pts.size - 1))
                    })
                inflexionResults[metric] = PlotData.InflexionPlotResult(
                    slowIndices = ri.slowIndices,
                    inflexionIndices = ri.inflexionIndices,
                    dangerLimit = limit
                )
            }
        }

        return PlotData(
            series,
            gaussianResults,
            cusumResults,
            trendResults,
            inflexionResults,
            mosfetParams?.rDsOn25cTotal,
            rPackNominal
        )
    }


    /**
     * Builds a platform-agnostic summary from analysis results.
     *
     * @param result Analysis results from analyzeFolderForReq()
     * @param wheelName Name/identifier of the wheel
     * @return Structured summary data ready for JSON export or UI display
     */
    fun buildSummary(
        result: AnalysisResult,
        wheelName: String
    ): SummaryData {
        val df = result.stats

        // Safe getters for LogFrame values
        fun getDoubleAt(col: String, row: Int): Double? {
            return (df[col][row] as? Number)?.toDouble()
        }

        fun getBooleanAt(col: String, row: Int): Boolean {
            return (df[col][row] as? Boolean) ?: false
        }

        return SummaryData(
            wheelName = wheelName,
            reqBand = SummaryData.ReqBand(
                low = getDoubleAt("Req_band_low", 0) ?: 0.0,
                high = getDoubleAt("Req_band_high", 0) ?: 0.0
            ),
            globalStats = SummaryData.GlobalStats(
                kmMin = df[WHEEL_KM.csv_code].filterIsInstance<Number>()
                    .minOfOrNull { it.toDouble() } ?: 0.0,
                kmMax = df[WHEEL_KM.csv_code].filterIsInstance<Number>()
                    .maxOfOrNull { it.toDouble() } ?: 0.0,
                reqMedianMin = df[REQ_MEDIAN.csv_code].filterIsInstance<Number>()
                    .minOfOrNull { it.toDouble() } ?: 0.0,
                reqMedianMax = df[REQ_MEDIAN.csv_code].filterIsInstance<Number>()
                    .maxOfOrNull { it.toDouble() } ?: 0.0,
                rBattMedianMin = if (R_BATT_MEDIAN_25C.csv_code in df.columnNames()) {
                    df[R_BATT_MEDIAN_25C.csv_code].filterIsInstance<Number>()
                        .minOfOrNull { it.toDouble() }
                } else null,
                rBattMedianMax = if (R_BATT_MEDIAN_25C.csv_code in df.columnNames()) {
                    df[R_BATT_MEDIAN_25C.csv_code].filterIsInstance<Number>()
                        .maxOfOrNull { it.toDouble() }
                } else null,
                rMosfetHotMin = if (R_MOSFET_HOT.csv_code in df.columnNames()) {
                    df[R_MOSFET_HOT.csv_code].filterIsInstance<Number>()
                        .minOfOrNull { it.toDouble() }
                } else null,
                rMosfetHotMax = if (R_MOSFET_HOT.csv_code in df.columnNames()) {
                    df[R_MOSFET_HOT.csv_code].filterIsInstance<Number>()
                        .maxOfOrNull { it.toDouble() }
                } else null
            ),
            pack = SummaryData.PackInfo(
                ns = result.nsGlobal,
                vNominal = result.vNominal,
                rPackNominal = result.rPackNominal
            ),
            socVoltageAvailable = df[SOC_REF_OK.csv_code]
                .filterIsInstance<Boolean>()
                .any { it },
            battReqBand = if ("R_batt_band_low" in df.columnNames() && "R_batt_band_high" in df.columnNames()) {
                val low = getDoubleAt("R_batt_band_low", 0)
                val high = getDoubleAt("R_batt_band_high", 0)
                if (low != null && high != null) {
                    SummaryData.ReqBand(low = low, high = high)
                } else null
            } else null,
            arrhenius = SummaryData.ArrheniusInfo(
                eaKjPerMol = result.eaJPerMol / 1000.0,
                autoCalibrated = getBooleanAt("arrhenius_auto_calibrated", 0)
            ),

            logs = (0 until df.rowsCount()).map { i ->
                df.columnNames().associateWith { col -> df[col][i] }
            }
        )
    }

    private fun statsToDataFrame(stats: List<ReqStatsComputer.FileStats>): LogFrame {
        logger.d(TAG,"rBattMedian size: ${stats.map{it.rBattMedian}.size}")
        logger.d(TAG,"rBattMedian25C size: ${stats.map{it.rBattMedian25C}.size}")
        return LogFrame.of(
            FILE.csv_code to stats.map { it.file },
            SOURCE.csv_code to stats.map { it.source },
            DATETIME_FIRST.csv_code to stats.map { it.datetimeFirst },
            WHEEL_KM.csv_code to stats.map { it.wheelKm },
            WHEEL_KM_SOURCE.csv_code to stats.map { it.wheelKmSource },
            V_IDLE.csv_code to stats.map { it.vIdle },
            NS.csv_code to stats.map { it.ns },
            SOC_REF_OK.csv_code to stats.map { it.socRefOk },
            SOC_REF_V_FULL.csv_code to stats.map { it.socRefVFull },
            N_POINTS.csv_code to stats.map { it.nPoints },
            REQ_MEAN.csv_code to stats.map { it.reqMean },
            REQ_MEDIAN.csv_code to stats.map { it.reqMedian },
            REQ_MEDIAN_25C.csv_code to stats.map { it.reqMedian25C },
            REQ_95P.csv_code to stats.map { it.req95p },
            SAG_95P.csv_code to stats.map { it.sag95p },
            SAG_MAX.csv_code to stats.map { it.sagMax },
            V_MIN_STRONG.csv_code to stats.map { it.vMinStrong },
            I_MAX.csv_code to stats.map { it.iMax },
            I_95P.csv_code to stats.map { it.i95p },
            TEMP_BOARD_MAX.csv_code to stats.map { it.tempBoardMax },
            TEMP_MOTOR_MAX.csv_code to stats.map { it.tempMotorMax },
            I_PHASE2_INT.csv_code to stats.map { it.iPhase2Int },
            I_PHASE_MAX.csv_code to stats.map { it.iPhaseMax },
            I_PHASE_95P.csv_code to stats.map { it.iPhase95p },
            R_MOSFET_HOT.csv_code to stats.map { it.rMosfetHot },
            R_BATT_MEDIAN.csv_code to stats.map { it.rBattMedian },
            R_BATT_MEDIAN_25C.csv_code to stats.map { it.rBattMedian25C },
            PWM_95P.csv_code to stats.map { it.pwm95p },
            PWM_MAX.csv_code to stats.map { it.pwmMax },
            PWM_MEDIAN.csv_code to stats.map { it.pwmMedian}

        )
    }

    private fun quantile(values: List<Double>, q: Double): Double {
        val sorted = values.sorted()
        val idx = (sorted.size - 1) * q
        val low = kotlin.math.floor(idx).toInt()
        val high = kotlin.math.ceil(idx).toInt()
        if (low == high) return sorted[low]
        val w = idx - low
        return sorted[low] * (1 - w) + sorted[high] * w
    }
}
