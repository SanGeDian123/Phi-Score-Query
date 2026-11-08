package xyz.plcliangpicup.phigrosscore.data

import android.content.Context
import android.util.AtomicFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

internal data class LegacyConstantsData(val csv: String, val revision: String, val values: Map<String, Map<String, Double>>)

internal fun parseLegacyConstants(csv: String): LegacyConstantsData {
    require(csv.toByteArray(Charsets.UTF_8).size <= 2 * 1024 * 1024) { "旧定数文件过大" }
    val rows = csv.removePrefix("\uFEFF").lineSequence().filter(String::isNotBlank).toList()
    require(rows.firstOrNull()?.trim() == "id,EZ,HD,IN,AT") { "旧定数表头无效" }
    val values = linkedMapOf<String, Map<String, Double>>()
    rows.drop(1).forEach { line ->
        val cells = line.split(',')
        require(cells.size == 5 && cells[0].isNotBlank() && cells[0] !in values) { "旧定数曲目无效" }
        val constants = listOf("EZ", "HD", "IN", "AT").mapIndexedNotNull { i, difficulty ->
            cells[i + 1].trim().takeIf(String::isNotEmpty)?.let { text ->
                val value = text.toDoubleOrNull()
                require(value != null && value.isFinite() && value > 0 && value <= 20) { "旧定数数值无效" }
                difficulty to value
            }
        }.toMap()
        require(constants.isNotEmpty()) { "旧定数曲目为空" }
        values[cells[0]] = constants
    }
    require(values.isNotEmpty()) { "旧定数为空" }
    val revision = MessageDigest.getInstance("SHA-256").digest(csv.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    return LegacyConstantsData(csv, revision, values)
}

internal const val TIME_REWIND_P1_RULES = "p1-v2"

// Keep this order identical to handler/time_rewind.rs; titles and save order are not identities.
internal fun selectTimeRewindPhi(records: List<ScoreSnapshotEntry>): ScoreSnapshotEntry? = records
    .filter { it.score == 1_000_000 }
    .minWithOrNull(compareByDescending<ScoreSnapshotEntry> { it.chartConstant ?: 0.0 }
        .thenBy { it.songId }
        .thenBy { listOf("EZ", "HD", "IN", "AT").indexOf(it.difficulty.uppercase()).let { rank -> if (rank < 0) 4 else rank } })

/** An immutable, session-only overlay. Never written into the normal score/catalog cache. */
class TimeRewindConstants(context: Context) {
    private val cache = AtomicFile(File(context.filesDir, "cache/time-rewind-constants.csv"))
    @Volatile private var current: LegacyConstantsData = runCatching {
        cache.openRead().bufferedReader(Charsets.UTF_8).use { parseLegacyConstants(it.readText()) }
    }.getOrElse {
        context.assets.open("difficulty_20250214.csv").bufferedReader(Charsets.UTF_8).use { parseLegacyConstants(it.readText()) }
    }
    val values: Map<String, Map<String, Double>> get() = current.values
    val revision: String get() = current.revision

    internal suspend fun install(data: LegacyConstantsData): Boolean {
        if (data.revision == revision) return false
        require(current.values.all { (id, charts) -> data.values[id]?.keys?.containsAll(charts.keys) == true }) { "旧定数文件不完整" }
        withContext(Dispatchers.IO) {
            cache.baseFile.parentFile?.mkdirs()
            val stream = cache.startWrite()
            try { stream.write(data.csv.toByteArray(Charsets.UTF_8)); cache.finishWrite(stream) }
            catch (error: Throwable) { cache.failWrite(stream); throw error }
        }
        current = data
        return true
    }

    fun song(song: SongInfo): SongInfo {
        val constants = values[song.id].orEmpty()
        return song.copy(chartConstants = constants, charts = song.charts.mapNotNull { chart ->
            constants[chart.difficulty]?.let { chart.copy(chartConstant = it) }
        })
    }

    fun record(record: ScoreSnapshotEntry): ScoreSnapshotEntry? = record(record, values)
    private fun record(record: ScoreSnapshotEntry, constants: Map<String, Map<String, Double>>): ScoreSnapshotEntry? {
        val constant = constants[record.songId]?.get(record.difficulty) ?: return null
        return record.copy(chartConstant = constant,
            rks = calculateChartRankingScore(record.accuracy, constant), pushAcc = null, pushAccHint = null)
    }

    fun snapshot(source: B30Snapshot, song: (String) -> SongInfo?): B30Snapshot {
        val constants = values
        val records = source.scoreRecords.mapNotNull { record(it, constants) }
        val best = selectBestCharts(records, 19)
        val phi = listOfNotNull(selectTimeRewindPhi(records))
        fun item(record: ScoreSnapshotEntry, index: Int, section: String) = B30Item(
            position = index + 1, section = section, songId = record.songId, songName = record.songName,
            composer = song(record.songId)?.composer.orEmpty(), difficulty = record.difficulty,
            chartConstant = record.chartConstant, score = record.score, accuracy = record.accuracy,
            rks = record.rks, isFullCombo = record.isFullCombo,
        )
        return source.copy(totalRks = calculateTimeRewindRks(records), scoreRecords = records,
            updatedScores = source.updatedScores.mapNotNull { record(it, constants) },
            items = phi.mapIndexed { i, r -> item(r, i, "AP") } + best.mapIndexed { i, r -> item(r, i, "BEST") })
    }
}

internal fun calculateTimeRewindRks(records: List<ScoreSnapshotEntry>): Double =
    (selectBestCharts(records, 19).sumOf { it.rks } + (selectTimeRewindPhi(records)?.rks ?: 0.0)) / 20.0

internal fun calculateTimeRewindP30Rks(records: List<ScoreSnapshotEntry>): Double =
    calculateTimeRewindRks(records.filter { it.score == 1_000_000 })
