package xyz.plcliangpicup.phigrosscore.data

import kotlinx.serialization.Serializable

@Serializable data class AbilityDimension(val id: String, val name: String)
@Serializable data class ChartTag(val id: String, val name: String, val description: String = "", val weights: Map<String, Double>, val active: Boolean = true)
@Serializable data class ChartTagCatalog(val version: Long, val dataVersion: Long, val dimensions: List<AbilityDimension>, val tags: List<ChartTag>)
@Serializable data class ChartTagTally(val songId: String, val difficulty: String, val tagId: String, val agree: Int, val disagree: Int, val mine: Int = 0)
@Serializable data class ChartTagSummary(val version: Long = 0, val dataVersion: Long = 0, val items: List<ChartTagTally> = emptyList())
@Serializable data class ChartTagVote(val songId: String, val difficulty: String, val tagId: String, val value: Int)
@Serializable data class ChartTagProposal(val songId: String, val difficulty: String, val name: String, val dimensionId: String)
@Serializable data class AbilityRepresentative(val songId: String, val songName: String, val difficulty: String, val rks: Double)
@Serializable data class AbilityContribution(val songId: String, val songName: String, val difficulty: String, val rks: Double, val weight: Double) {
    fun asRepresentative() = AbilityRepresentative(songId, songName, difficulty, rks)
}
@Serializable data class AbilityAxis(val id: String, val name: String, val score: Double? = null, val sampleCount: Int, val supporterCount: Int, val preliminary: Boolean, val representatives: List<AbilityRepresentative> = emptyList(), val contributors: List<AbilityContribution> = emptyList()) {
    val allCharts: List<AbilityRepresentative> get() = if (contributors.isNotEmpty()) contributors.map { it.asRepresentative() } else representatives
}
@Serializable data class AbilityTagStat(val id: String, val name: String, val score: Double? = null, val sampleCount: Int = 0, val supporterCount: Int = 0, val preliminary: Boolean = true, val rankingScore: Double = 0.0, val difficultyMatched: Boolean = false, val representatives: List<AbilityRepresentative> = emptyList())
@Serializable data class ComprehensiveAnalysis(val algorithmVersion: String, val version: Long, val dataVersion: Long, val saveUpdatedAt: String? = null, val sampleCount: Int, val coveredCount: Int, val axisMax: Double, val axes: List<AbilityAxis>, val strengths: List<String> = emptyList(), val weaknesses: List<String> = emptyList(), val tagStats: List<AbilityTagStat> = emptyList(), val strongestTags: List<String> = emptyList(), val weakestTags: List<String> = emptyList(), val tagStatus: String = "unsupported", val tagSampleCount: Int = 0, val tagSuggestions: List<AbilityRepresentative> = emptyList()) {
    fun rankedTags(strong: Boolean): List<AbilityTagStat> {
        val ids = if (strong) strongestTags else weakestTags
        val tagsById = identifiedTags.associateBy { it.id }
        return ids.distinct().mapNotNull(tagsById::get).filter { tag ->
            !tag.preliminary && tag.difficultyMatched && tag.rankingScore.isFinite() &&
                (if (strong) tag.rankingScore >= 0.05 else tag.rankingScore <= -0.05)
        }.take(3)
    }
    val identifiedTags: List<AbilityTagStat> get() = tagStats.filter { it.score?.isFinite() == true }.distinctBy { it.id }
    val hasTagRankings: Boolean get() = rankedTags(true).isNotEmpty() || rankedTags(false).isNotEmpty()
    fun tagPanelTitle(strong: Boolean): String = when {
        !hasTagRankings && identifiedTags.isNotEmpty() -> if (strong) "样本词条" else "词条评估"
        strong -> "擅长词条"
        else -> "薄弱词条"
    }
    fun imageTags(strong: Boolean): List<AbilityTagStat> =
        if (hasTagRankings) rankedTags(strong) else if (strong) identifiedTags.take(3) else emptyList()
    fun tagEmptyMessage(): String = when (tagStatus) {
        "no_scores" -> "暂无可分析的成绩"
        "no_tags" -> "相关谱面尚无标签"
        "single" -> "暂无其他词条可比较"
        "tied", "close" -> "表现接近"
        "insufficient_evidence" -> "证据不足"
        "unsupported" -> "请升级服务器以使用词条分析"
        else -> if (hasTagRankings) "暂无符合条件的词条" else "暂无可比较的词条"
    }
    val imageCharts: List<AbilityRepresentative> get() = axes.flatMap { it.representatives }
}

internal fun ComprehensiveAnalysis.imageRevision(): String = listOf("local-hd-v7-tag-rankings-3600", algorithmVersion, version, dataVersion, saveUpdatedAt.orEmpty()).joinToString("|")

internal fun matchesChartTags(songId: String, difficulty: String, selected: List<String>, summary: ChartTagSummary?): Boolean =
    selected.all { id -> summary?.items?.any { it.songId == songId && it.difficulty == difficulty && it.tagId == id && it.agree > it.disagree } == true }
