package xyz.plcliangpicup.phigrosscore.ui

import org.junit.Assert.*
import org.junit.Test

class AbilityRadarScaleTest {
    @Test fun closeScoresShowTheirDirectionAgainstTheMean() {
        val scores = listOf(16.50, 16.30, 16.60, 16.10, 16.20)
        val scale = abilityTrendScale(scores)!!
        assertEquals(16.34, scale.mean, .000001)
        assertEquals(.5, scale.halfRange, .000001)
        val expected = listOf(.66f, .46f, .76f, .26f, .36f)
        scores.zip(expected).forEach { (score, radius) -> assertEquals(radius, scale.ratio(score), .00001f) }
    }
    @Test fun aTinyDifferenceDoesNotBecomeAnExtremeStrengthOrWeakness() {
        val scale = abilityTrendScale(listOf(16.5, 16.5, 16.50001))!!
        assertEquals(.5, scale.halfRange, .000001)
        assertTrue(scale.ratio(16.50001) - scale.ratio(16.5) < .0001f)
    }
    @Test fun largerDifferencesExpandTheRangeAndKeepEveryPointVisible() {
        val scores = listOf(10.0, 15.0, 18.5)
        val scale = abilityTrendScale(scores)!!
        assertTrue(scale.halfRange > .5)
        scores.forEach { assertTrue(scale.ratio(it) in .01f.. .99f) }
    }
    @Test fun missingAndInvalidValuesAreNotInferredOrIncludedInTheMean() {
        assertNull(abilityTrendScale(listOf(null, Double.NaN, Double.POSITIVE_INFINITY)))
        assertNull(abilityTrendScale(listOf(16.0, null)))
        assertEquals(16.5, abilityTrendScale(listOf(16.0, null, 17.0, Double.NaN))!!.mean, .000001)
    }
}
