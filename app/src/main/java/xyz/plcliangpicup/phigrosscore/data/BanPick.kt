package xyz.plcliangpicup.phigrosscore.data

import kotlinx.serialization.Serializable
import kotlin.random.Random

internal val bpLevels = listOf("EZ", "HD", "IN", "AT")
internal const val BP_NICKNAME_LIMIT = 24

internal fun bpNicknameFits(text: String): Boolean =
    text.codePointCount(0, text.length) <= BP_NICKNAME_LIMIT && text.none(Char::isISOControl)

@Serializable
internal enum class BpStaffRole(val label: String) {
    @kotlinx.serialization.SerialName("referee") REFEREE("裁判"),
    @kotlinx.serialization.SerialName("organizer") ORGANIZER("赛事组"),
}

@Serializable
internal data class BpChart(val id: String, val name: String, val level: String, val constant: Double, val version: String? = null)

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
internal data class BpRules(
    val players: Int = 2, val bans: Int = 2, val picks: Int = 1,
    val pickFirst: Boolean = false, val confirm: Boolean = true,
    val levels: List<String> = bpLevels, val minConstant: Double = 0.0, val maxConstant: Double = 18.0,
    val minVersion: String? = null, val maxVersion: String? = null,
    val sample: Int? = null, val randomCount: Int = 0, val randomLevels: List<String> = bpLevels,
) {
    fun accepts(c: BpChart): Boolean = c.level in levels && c.constant in minConstant..maxConstant &&
        (minVersion == null || c.version != null && compareVersions(c.version, minVersion) >= 0) &&
        (maxVersion == null || c.version != null && compareVersions(c.version, maxVersion) <= 0)

    fun problem(pool: List<BpChart>): String? {
        val size = sample ?: pool.size
        val needed = players * (bans + picks) + randomCount
        return when {
            levels.isEmpty() -> "请至少选择一个难度"
            !minConstant.isFinite() || !maxConstant.isFinite() || minConstant !in 0.0..maxConstant || maxConstant > 100 -> "请检查定数上下限"
            minVersion != null && maxVersion != null && compareVersions(minVersion,maxVersion) > 0 -> "起始版本晚于结束版本"
            players !in 2..8 || bans !in 0..32 || picks !in 0..32 || bans + picks == 0 -> "请设置有效的选手人数和禁选数量"
            randomCount !in 0..32 -> "随机补曲数须为 0–32"
            size > pool.size -> "抽池数超过匹配的 ${pool.size} 张谱面"
            size < needed -> "当前配额至少需要 ${needed} 张候选谱面"
            pool.count { it.level in randomLevels } < randomCount -> "随机补曲范围内的谱面不足"
            else -> null
        }
    }

    fun start(pool: List<BpChart>, rng: Random = Random.Default): BpRoom {
        problem(pool)?.let { throw IllegalArgumentException(it) }
        val charts = if (sample == null) pool else {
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
) {
    val isHost get() = code.isNotEmpty() && seat == 0
    fun playerName(seat: Int): String = playerNames.getOrNull(seat - 1)?.takeIf(String::isNotBlank) ?: "选手 $seat"
    val quota get() = if (phase == "ban") rules.bans else rules.picks
    fun canAct(player: Int): Boolean = player in 1..members && when (phase) {
        "confirm" -> player !in confirmed
        "ban","pick" -> moves.count { it.seat == player && it.kind == phase } < quota
        else -> false
    }
    fun availableSlots(): List<Int> {
        val pool = charts.orEmpty()
        val used = moves.mapTo(hashSetOf()) { it.slot }
        val remaining = pool.indices.filterNot { it in used }
        val reserved = remaining.count { pool[it].level in rules.randomLevels } <= rules.randomCount
        return remaining.filterNot { reserved && pool[it].level in rules.randomLevels }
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
                val drawn = pool.indices.filter { it !in used && pool[it].level in rules.randomLevels }
                    .shuffled(rng).take(rules.randomCount)
                next = next + drawn.map { BpMove(0, "random", it) }
                if (rules.confirm) "confirm" else "done"
            }
        }
        return copy(moves = next, phase = after, revision = revision+1)
    }
}
