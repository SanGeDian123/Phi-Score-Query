package xyz.plcliangpicup.phigrosscore.data

import kotlinx.serialization.Serializable
import kotlin.random.Random

private val bpWatchPattern = Regex("""【PSQ·BP观战】房间号 ([0-9]{6})""")

internal fun bpWatchPhrase(code: String) = "【PSQ·BP观战】房间号 $code"
internal fun bpWatchCode(text: String) = bpWatchPattern.matchEntire(text.trim())?.groupValues?.get(1)

internal val bpLevels = listOf("EZ", "HD", "IN", "AT")
internal const val BP_NICKNAME_LIMIT = 24

internal fun bpNicknameFits(text: String): Boolean =
    text.codePointCount(0, text.length) <= BP_NICKNAME_LIMIT && text.none(Char::isISOControl)

@Serializable
internal enum class BpStaffRole(val label: String) {
    @kotlinx.serialization.SerialName("player") PLAYER("参赛房主"),
    @kotlinx.serialization.SerialName("referee") REFEREE("裁判"),
    @kotlinx.serialization.SerialName("organizer") ORGANIZER("赛事组"),
}

@Serializable
internal data class BpChart(val id: String, val name: String, val level: String, val constant: Double, val version: String? = null, val drawOnly: Boolean = false)

internal fun ConstantTableEntry.bpChart(): BpChart? {
    val level = chart.difficulty
    val constant = chart.chartConstant ?: return null
    if (level !in bpLevels || constant <= 0 || !constant.isFinite()) return null
    val release = song.release
    return BpChart(song.id, song.name, level, constant, release?.addedCharts?.get(level) ?: release?.version)
}

private fun versionParts(value: String): List<Int> = value.split('.').map { it.toInt() }
private fun compareVersions(a: String, b: String): Int {
    val left = versionParts(a)
    val right = versionParts(b)
    return (0 until maxOf(left.size, right.size)).firstNotNullOfOrNull {
        (left.getOrElse(it) { 0 } - right.getOrElse(it) { 0 }).takeIf { n -> n != 0 }
    } ?: 0
}

@Serializable
internal data class DrawScope(
    val levels: List<String>, val minConstant: Double, val maxConstant: Double,
    val minVersion: String? = null, val maxVersion: String? = null,
    val songIds: Set<String>? = null,
) {
    fun accepts(c: BpChart): Boolean = (songIds == null || c.id in songIds) && c.level in levels && c.constant in minConstant..maxConstant &&
        (minVersion == null || c.version != null && compareVersions(c.version, minVersion) >= 0) &&
        (maxVersion == null || c.version != null && compareVersions(c.version, maxVersion) <= 0)
}

@Serializable
internal data class BpRules(
    val players: Int = 2, val bans: Int = 2, val picks: Int = 1,
    val pickFirst: Boolean = false, val confirm: Boolean = true,
    val levels: List<String> = bpLevels, val minConstant: Double = 0.0, val maxConstant: Double = 18.0,
    val minVersion: String? = null, val maxVersion: String? = null,
    val sample: Int? = null, val randomCount: Int = 0, val randomLevels: List<String> = bpLevels,
    val randomScope: DrawScope? = null,
    val songIds: Set<String>? = null,
) {
    fun accepts(c: BpChart): Boolean = (songIds == null || c.id in songIds) && c.level in levels && c.constant in minConstant..maxConstant &&
        (minVersion == null || c.version != null && compareVersions(c.version, minVersion) >= 0) &&
        (maxVersion == null || c.version != null && compareVersions(c.version, maxVersion) <= 0)

    fun canDraw(c: BpChart) = randomScope?.accepts(c) ?: (c.level in randomLevels)

    fun candidates(catalog: List<BpChart>) = catalog.mapNotNull { chart ->
        when {
            accepts(chart) -> chart
            randomScope?.accepts(chart) == true -> chart.copy(drawOnly = true)
            else -> null
        }
    }

    fun problem(pool: List<BpChart>): String? {
        val bpSize = pool.count { !it.drawOnly }
        val size = sample ?: bpSize
        val range = randomScope
        val needed = players * (bans + picks) + randomCount
        return when {
            songIds?.isEmpty() == true -> "请选择 BP 曲目"
            range?.songIds?.isEmpty() == true -> "请选择随机抽曲曲目"
            levels.isEmpty() -> "请至少选择一个难度"
            !minConstant.isFinite() || !maxConstant.isFinite() || minConstant !in 0.0..maxConstant || maxConstant > 100 -> "请检查定数上下限"
            minVersion != null && maxVersion != null && compareVersions(minVersion,maxVersion) > 0 -> "起始版本晚于结束版本"
            players !in 2..8 || bans !in 0..32 || picks !in 0..32 || bans + picks == 0 -> "请设置有效的选手人数和禁选数量"
            randomCount !in 0..32 -> "随机抽曲数须为 0–32"
            range != null && range.levels.isEmpty() -> "请至少选择一个抽曲难度"
            range != null && (!range.minConstant.isFinite() || !range.maxConstant.isFinite() ||
                range.minConstant !in 0.0..range.maxConstant || range.maxConstant > 100) -> "请检查抽曲定数上下限"
            range?.minVersion != null && range.maxVersion != null &&
                compareVersions(range.minVersion, range.maxVersion) > 0 -> "抽曲起始版本晚于结束版本"
            size > bpSize -> "抽池数超过匹配的 ${bpSize} 张谱面"
            size < players * (bans + picks) -> "BP 候选池至少需要 ${players * (bans + picks)} 张谱面"
            range != null && pool.size < needed -> "两组范围重叠，至少需要 $needed 张不同谱面"
            range == null && size < needed -> "当前配额至少需要 ${needed} 张候选谱面"
            pool.count(::canDraw) < randomCount -> "随机抽曲范围内的谱面不足"
            else -> null
        }
    }

    fun start(pool: List<BpChart>, rng: Random = Random.Default): BpRoom {
        problem(pool)?.let { throw IllegalArgumentException(it) }
        val charts = if (sample == null) pool else if (randomScope != null) {
            val bp = pool.filterNot { it.drawOnly }.shuffled(rng)
            val required = (players * (bans + picks) + randomCount - pool.count(::canDraw)).coerceAtLeast(0)
            val reserved = bp.filterNot(::canDraw).take(required).toSet()
            val selected = reserved + bp.filterNot { it in reserved }.take(sample - required)
            selected.toList() + pool.filter { it !in selected && canDraw(it) }.map { it.copy(drawOnly = true) }
        } else {
            val reserved = pool.filter { it.level in randomLevels }.shuffled(rng).take(randomCount).toSet()
            (reserved + pool.filterNot { it in reserved }.shuffled(rng).take(sample - reserved.size)).toList()
        }
        return BpRoom(rules = this, members = players, charts = charts.sortedWith(compareBy({ it.name }, { it.id }, { it.constant })),
            phase = if (pickFirst && picks > 0 || bans == 0) "pick" else "ban")
    }
}

@Serializable
internal data class BpMove(val seat: Int, val kind: String, val slot: Int)

@Serializable
internal data class BpRoom(
    val code: String = "", val rules: BpRules, val members: Int, val charts: List<BpChart>? = null,
    val starts: Long = 0, val ends: Long = 0, val seat: Int = 1, val phase: String,
    val revision: Long = 0, val moves: List<BpMove> = emptyList(), val confirmed: List<Int> = emptyList(),
    val playerNames: List<String> = emptyList(), val hostRole: BpStaffRole? = null,
    val allowSpectators: Boolean = false, val spectator: Boolean = false,
) {
    val readOnly get() = spectator || isReferee
    val isReferee get() = !spectator && code.isNotEmpty() && seat == 0
    val isHost get() = isReferee || (!spectator && code.isNotEmpty() && hostRole == BpStaffRole.PLAYER && seat == 1)
    fun playerName(seat: Int): String = playerNames.getOrNull(seat - 1)?.takeIf(String::isNotBlank) ?: "选手 $seat"
    val quota get() = if (phase == "ban") rules.bans else rules.picks
    fun canAct(player: Int): Boolean = !spectator && player in 1..members && when (phase) {
        "confirm" -> player !in confirmed
        "ban","pick" -> moves.count { it.seat == player && it.kind == phase } < quota
        else -> false
    }
    fun availableSlots(): List<Int> {
        val pool = charts.orEmpty()
        val used = moves.mapTo(hashSetOf()) { it.slot }
        val remaining = pool.indices.filterNot { it in used }
        val reserved = remaining.count { rules.canDraw(pool[it]) } <= rules.randomCount
        return remaining.filterNot { pool[it].drawOnly || reserved && rules.canDraw(pool[it]) }
    }
    fun localMove(player: Int, slot: Int?, rng: Random = Random.Default): BpRoom {
        require(code.isEmpty() && canAct(player)) { "当前选手无法提交" }
        if (phase == "confirm") {
            val ready = confirmed + player
            return copy(confirmed = ready, phase = if (ready.size == members) "done" else phase, revision = revision+1)
        }
        require(slot != null && slot in availableSlots()) { "谱面不可用" }
        var next = moves + BpMove(player, phase, slot)
        val after = when {
            next.count { it.kind == phase } < members * quota -> phase
            next.size < members * (rules.bans + rules.picks) -> if (phase == "ban") "pick" else "ban"
            else -> {
                val pool = charts.orEmpty()
                val used = next.mapTo(hashSetOf()) { it.slot }
                val drawn = pool.indices.filter { it !in used && rules.canDraw(pool[it]) }
                    .shuffled(rng).take(rules.randomCount)
                next = next + drawn.map { BpMove(0, "random", it) }
                if (rules.confirm) "confirm" else "done"
            }
        }
        return copy(moves = next, phase = after, revision = revision+1)
    }
}
