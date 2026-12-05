package xyz.plcliangpicup.phigrosscore.data

import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class ChartTagsTest {
    @Test fun filtersRequireAllTagsOnTheSameDifficulty() {
        val summary = ChartTagSummary(items = listOf(
            ChartTagTally("s", "IN", "a", 2, 0), ChartTagTally("s", "AT", "b", 1, 0), ChartTagTally("s", "IN", "b", 1, 1),
        ))
        assertTrue(matchesChartTags("s", "IN", listOf("a"), summary))
        assertFalse(matchesChartTags("s", "IN", listOf("a", "b"), summary))
        assertFalse(matchesChartTags("s", "HD", listOf("a"), summary))
        assertTrue(matchesChartTags("unplayed", "IN", emptyList(), null))
    }
    @Test fun missingAxisRemainsNullAndDynamicDimensionsArePreserved() {
        val raw = """{"algorithmVersion":"best30-tags-v1","version":1,"dataVersion":2,"sampleCount":27,"coveredCount":0,"axisMax":19,"axes":[{"id":"custom","name":"自定义能力","score":null,"sampleCount":0,"supporterCount":0,"preliminary":true}]}"""
        val result = Json.decodeFromString<ComprehensiveAnalysis>(raw)
        assertNull(result.axes.single().score)
        assertEquals("自定义能力", result.axes.single().name)
        assertTrue(result.weaknesses.isEmpty())
    }
    @Test fun allContributorsDecodeInOrderAndOlderServersKeepRepresentatives() {
        val raw = """{"id":"reading","name":"读谱","sampleCount":4,"supporterCount":3,"preliminary":false,"representatives":[{"songId":"a","songName":"A","difficulty":"IN","rks":16.5}],"contributors":[{"songId":"a","songName":"A","difficulty":"IN","rks":16.5,"weight":1.0},{"songId":"b","songName":"B","difficulty":"AT","rks":16.4,"weight":0.5},{"songId":"c","songName":"C","difficulty":"IN","rks":16.3,"weight":1.0},{"songId":"d","songName":"D","difficulty":"HD","rks":16.2,"weight":0.25}]}"""
        val axis=Json.decodeFromString<AbilityAxis>(raw)
        assertEquals(listOf("a","b","c","d"),axis.allCharts.map { it.songId })
        assertEquals(0.25,axis.contributors.last().weight,0.0)
        val legacy=axis.copy(contributors=emptyList())
        assertEquals(legacy.representatives,legacy.allCharts)
    }
    @Test fun imageRevisionChangesForSaveTagsConfigurationAndAlgorithm() {
        val data=ComprehensiveAnalysis("v2",1,2,"save1",1,1,19.0,emptyList())
        val revision=data.imageRevision()
        listOf(data.copy(version=2),data.copy(dataVersion=3),data.copy(saveUpdatedAt="save2"),data.copy(algorithmVersion="v3")).forEach { assertNotEquals(revision,it.imageRevision()) }
    }
    @Test fun detailRankingsFilterOldServerResultsAndKeepPreliminarySamples() {
        val raw="""{"algorithmVersion":"v3","version":1,"dataVersion":2,"sampleCount":24,"coveredCount":18,"axisMax":19,"axes":[],"tagStats":[{"id":"speed","name":"变速","score":16.8,"sampleCount":4,"supporterCount":5,"preliminary":false,"difficultyMatched":true,"rankingScore":0.12},{"id":"jacks","name":"纵连","score":16.1,"sampleCount":3,"supporterCount":3,"preliminary":false,"difficultyMatched":true,"rankingScore":0.09},{"id":"rare","name":"稀少标签","score":17,"sampleCount":1,"supporterCount":1,"preliminary":true}],"strongestTags":["speed","rare"],"weakestTags":["jacks"]}"""
        val result=Json.decodeFromString<ComprehensiveAnalysis>(raw)
        assertEquals(listOf("变速"),result.rankedTags(true).map{it.name})
        assertTrue(result.rankedTags(false).isEmpty())
        assertEquals(listOf("变速","纵连","稀少标签"),result.identifiedTags.map{it.name})
        assertTrue(result.strengths.isEmpty())
    }
    @Test fun statusesExplainMissingResultsAndPreserveSingleOrTiedTags() {
        val base=ComprehensiveAnalysis("v4",1,1,null,0,0,19.0,emptyList())
        assertTrue(base.tagEmptyMessage().contains("升级服务器"))
        assertEquals("相关谱面尚无标签",base.copy(tagStatus="no_tags").tagEmptyMessage())
        assertEquals("暂无可分析的成绩",base.copy(tagStatus="no_scores").tagEmptyMessage())
        val single=base.copy(tagStatus="single",tagStats=listOf(AbilityTagStat("jacks","纵连",16.0)))
        assertEquals("纵连",single.imageTags(true).single().name)
        assertEquals("样本词条",single.tagPanelTitle(true))
        assertEquals("暂无其他词条可比较",single.tagEmptyMessage())
        assertEquals("表现接近",single.copy(tagStatus="tied").tagEmptyMessage())
        assertEquals("表现接近",single.copy(tagStatus="close").tagEmptyMessage())
    }
    @Test fun rankingsRemainDisjointAndUseServerOrderRatherThanAbsoluteRks() {
        val base=ComprehensiveAnalysis("v4",1,1,null,0,0,19.0,emptyList(),tagStatus="ready",
            tagStats=listOf(
                AbilityTagStat("a","低定数技巧",15.0,preliminary=false,rankingScore=0.05,difficultyMatched=true),
                AbilityTagStat("b","高定数技巧",16.0,preliminary=false,rankingScore=-0.05,difficultyMatched=true),
            ),
            strongestTags=listOf("a","a"),weakestTags=listOf("b","a"))
        assertEquals(listOf("a"),base.rankedTags(true).map{it.id})
        assertEquals(listOf("b"),base.rankedTags(false).map{it.id})
    }
}
