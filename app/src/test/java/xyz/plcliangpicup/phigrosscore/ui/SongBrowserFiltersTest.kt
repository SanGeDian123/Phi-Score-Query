package xyz.plcliangpicup.phigrosscore.ui

import org.junit.Assert.assertEquals
import org.junit.Test
import xyz.plcliangpicup.phigrosscore.data.ChartTagSummary
import xyz.plcliangpicup.phigrosscore.data.ChartTagTally
import xyz.plcliangpicup.phigrosscore.data.ConstantTableEntry
import xyz.plcliangpicup.phigrosscore.data.SongChartInfo
import xyz.plcliangpicup.phigrosscore.data.SongInfo
import xyz.plcliangpicup.phigrosscore.data.SongReleaseInfo

class SongBrowserFiltersTest {
    @Test fun numericVersionSortKeepsUnknownLastInBothDirections() {
        val source = listOf(
            chart("newer", "3.10.0.1"),
            chart("unknown", null),
            chart("older", "3.9.0"),
            chart("new", "3.10.0"),
        )
        fun order(order: SongBrowserOrder) =
            browseSongCharts(source, "", emptySet(), SongBrowserFilters(order = order), null).map { it.song.id }

        assertEquals(listOf("older", "new", "newer", "unknown"), order(SongBrowserOrder.VERSION_ASCENDING))
        assertEquals(listOf("newer", "new", "older", "unknown"), order(SongBrowserOrder.VERSION_DESCENDING))
    }

    @Test fun aMatchingAliasStillRequiresTheSameChartToPassAllFilters() {
        val match = chart("match", "3.3.0", "AT", 16.5, added = true)
        val firstRelease = chart("firstReleaseAT", "3.3.0", "AT", 16.5)
        val source = listOf(
            match,
            match.copy(chart = SongChartInfo("IN", 16.2)),
            chart("wrongChapter", "3.3.0", "AT", 16.5, added = true, chapter = "Single"),
            chart("wrongVersion", "3.10.0", "AT", 16.5, added = true),
            chart("wrongLevel", "3.3.0", "AT", 17.1, added = true),
            chart("wrongConstant", "3.3.0", "AT", 16.4, added = true),
            firstRelease,
            chart("missingTag", "3.3.0", "AT", 16.5, added = true),
            chart("unmatched", "3.3.0", "AT", 16.5, added = true),
        )
        val remoteIds = source.map { it.song.id }.toSet() - "unmatched"
        val summary = ChartTagSummary(items = source.filter { it.song.id != "missingTag" }.map {
            ChartTagTally(it.song.id, it.chart.difficulty, "reading", 2, 0)
        })
        val filters = SongBrowserFilters(
            chapter = "Rotaeno",
            version = "3.3.0",
            constant = 16.5,
            difficulties = listOf("AT"),
            tags = listOf("reading"),
        )
        assertEquals(listOf(firstRelease, match), browseSongCharts(source, "alias", remoteIds, filters, summary))
    }

    private fun chart(
        id: String,
        version: String?,
        difficulty: String = "IN",
        constant: Double = 15.0,
        added: Boolean = false,
        chapter: String = "Rotaeno",
    ): ConstantTableEntry {
        val release = version?.let {
            SongReleaseInfo(it, if (added) mapOf("AT" to "4.1.0") else emptyMap())
        }
        return ConstantTableEntry(
            SongInfo(id, id, "Artist", "", chapter = chapter, release = release),
            SongChartInfo(difficulty, constant),
        )
    }
}
