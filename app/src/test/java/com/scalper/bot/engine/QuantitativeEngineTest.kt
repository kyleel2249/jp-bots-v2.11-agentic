package com.scalper.bot.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QuantitativeEngineTest {

    private fun c(open: Float, high: Float, low: Float, close: Float, ema20: Float, ema50: Float, vwap: Float) =
        CandleAnalysis(
            time = "t", open = open, high = high, low = low, close = close, volume = 400f,
            ema20 = ema20, ema50 = ema50, vwap = vwap,
            bbUpper = close * 1.01f, bbLower = close * 0.99f,
            rsi = 55f, stochRsiK = 60f, macdHist = 0.5f, obv = 900f, atr = 3f, rvol = 1.6f
        )

    private val intel = LiquidityIntelSnapshot(
        orderBookImbalancePct = 15f,
        fundingRatePct = 0.01f,
        crossExchangeDelta = "Bybit +60%",
        smtDivergenceStatus = "Bullish SMT",
        mtfAlignment = "1m↑ 5m↑ 15m↑",
        sessionBandForecast = "LDN",
        correlationScore = 0.8f
    )

    @Test
    fun `short candle history returns empty analysis`() {
        val out = QuantitativeEngine.processMarketData(
            listOf(c(1f, 2f, 0.5f, 1.5f, 1.4f, 1.3f, 1.45f)),
            setOf(EngineSuite.GAINZ_V2),
            setOf(StrategyModule.FVG),
            intel
        )
        assertTrue(out.analyzedCandles.size == 1)
        assertTrue(out.fvgAndObZones.isEmpty())
        assertEquals(0f, out.rolling24hHigh, 0.0001f)
    }

    @Test
    fun `rolling high and low are computed from candle extremes`() {
        val candles = (0 until 10).map { i ->
            c(100f + i, 102f + i, 98f + i, 101f + i, 100f + i, 99f + i, 100f + i)
        }
        val out = QuantitativeEngine.processMarketData(
            candles,
            setOf(EngineSuite.GAINZ_V2),
            setOf(StrategyModule.ROLLING_24H_HL),
            intel
        )
        assertEquals(111f, out.rolling24hHigh, 0.0001f)
        assertEquals(98f, out.rolling24hLow, 0.0001f)
    }

    @Test
    fun `rolling 24h lines are emitted when module enabled`() {
        val candles = (0 until 8).map { i ->
            c(100f + i, 103f + i, 97f + i, 101f + i, 100f + i, 99f + i, 100f + i)
        }
        val out = QuantitativeEngine.processMarketData(
            candles,
            setOf(EngineSuite.GAINZ_V2),
            setOf(StrategyModule.ROLLING_24H_HL),
            intel
        )
        assertTrue(out.structureLines.any { it.tag == "24H HIGH" })
        assertTrue(out.structureLines.any { it.tag == "24H LOW" })
    }

    @Test
    fun `bullish fair value gap produces a zone`() {
        val candles = listOf(
            c(100f, 101f, 99f, 100.5f, 100f, 99.5f, 100f),
            c(101f, 103f, 100.5f, 102.5f, 101f, 100f, 101f),
            c(103.5f, 105f, 103.2f, 104.5f, 102f, 101f, 103f) // low 103.2 > first high 101
        )
        val out = QuantitativeEngine.processMarketData(
            candles,
            setOf(EngineSuite.LIQUIDITY_FVG),
            setOf(StrategyModule.FVG),
            intel
        )
        assertNotNull(out.fvgAndObZones)
        assertTrue("expected at least one bullish FVG", out.fvgAndObZones.any { it.isFvg && it.isBullish })
    }

    @Test
    fun `support and resistance only present when module enabled`() {
        val candles = (0 until 10).map { i ->
            c(100f + i, 104f + i, 96f + i, 101f + i, 100f + i, 99f + i, 100f + i)
        }
        val withSr = QuantitativeEngine.processMarketData(
            candles, setOf(EngineSuite.GAINZ_V2), setOf(StrategyModule.SUPPORT_RESISTANCE), intel
        )
        val withoutSr = QuantitativeEngine.processMarketData(
            candles, setOf(EngineSuite.GAINZ_V2), emptySet(), intel
        )
        assertTrue(withSr.supportLevels.isNotEmpty())
        assertTrue(withSr.resistanceLevels.isNotEmpty())
        assertTrue(withoutSr.supportLevels.isEmpty())
        assertTrue(withoutSr.resistanceLevels.isEmpty())
    }

    @Test
    fun `confidence score never exceeds 99`() {
        val candles = (0 until 12).map { i ->
            c(100f + i, 103f + i, 99f + i, 102f + i, 100f + i, 99f + i, 100f + i)
        }
        val out = QuantitativeEngine.processMarketData(
            candles, setOf(EngineSuite.GAINZ_ALPHA), StrategyModule.entries.toSet(), intel
        )
        assertTrue(out.analyzedCandles.all { it.confidenceScore in 0..99 })
    }
}
