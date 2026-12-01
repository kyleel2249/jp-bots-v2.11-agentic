package com.scalper.bot.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentsAndBotsTest {

    private val intel = LiquidityIntelSnapshot(
        orderBookImbalancePct = 25f,
        fundingRatePct = 0.011f,
        crossExchangeDelta = "Bybit +64%",
        smtDivergenceStatus = "Bullish SMT",
        mtfAlignment = "1m↑ 5m↑ 15m↑ (92%)",
        sessionBandForecast = "LDN",
        correlationScore = 0.88f
    )

    private fun candle(
        open: Float, high: Float, low: Float, close: Float,
        ema20: Float = close, ema50: Float = close * 0.999f, vwap: Float = close * 0.999f,
        rsi: Float = 50f, stochRsiK: Float = 50f, macdHist: Float = 0.5f,
        atr: Float = 2f, rvol: Float = 1.6f
    ) = CandleAnalysis(
        time = "t", open = open, high = high, low = low, close = close, volume = 400f,
        ema20 = ema20, ema50 = ema50, vwap = vwap,
        bbUpper = close * 1.01f, bbLower = close * 0.99f,
        rsi = rsi, stochRsiK = stochRsiK, macdHist = macdHist,
        obv = 1000f, atr = atr, rvol = rvol
    )

    private val bullishSeries = listOf(
        candle(100f, 101f, 99f, 100f),
        candle(100f, 102f, 99.5f, 101.5f),
        candle(101.5f, 104f, 101f, 103.5f),
        candle(103.5f, 106f, 103f, 105.5f)
    )

    // ---------- Execution cost filter ----------

    @Test
    fun `cost profile approves when spread is tight and edge positive`() {
        val p = ExecutionCostProfile(
            currentSpreadPipsOrPct = 0.01f, maxAllowedSpread = 0.05f,
            estimatedFeePct = 0.04f, estimatedSlippagePct = 0.01f, expectedGrossMovePct = 0.5f
        )
        assertEquals(0.05f, p.totalCostPct, 0.0001f)
        assertEquals(0.45f, p.netEdgePct, 0.0001f)
        assertTrue(p.isExecutionFavorable)
    }

    @Test
    fun `cost profile blocks when spread exceeds maximum`() {
        val p = ExecutionCostProfile(
            currentSpreadPipsOrPct = 0.20f, maxAllowedSpread = 0.05f,
            estimatedFeePct = 0.04f, estimatedSlippagePct = 0.01f, expectedGrossMovePct = 0.5f
        )
        assertFalse(p.isExecutionFavorable)
    }

    @Test
    fun `cost profile blocks when fees eat the expected move`() {
        val p = ExecutionCostProfile(
            currentSpreadPipsOrPct = 0.01f, maxAllowedSpread = 0.05f,
            estimatedFeePct = 0.30f, estimatedSlippagePct = 0.10f, expectedGrossMovePct = 0.35f
        )
        assertTrue(p.netEdgePct < 0.05f)
        assertFalse(p.isExecutionFavorable)
    }

    // ---------- Risk and event context ----------

    @Test
    fun `risk context rejects when daily loss cap is breached`() {
        val ctx = PositionRiskContext(
            currentOpenPositions = 1, dailyRealizedPnlPct = -3.0f, maxDailyLossLimitPct = -2.0f
        )
        assertFalse(ctx.isWithinRiskLimits)
    }

    @Test
    fun `risk context rejects when position slots are full`() {
        val ctx = PositionRiskContext(
            currentOpenPositions = 3, maxOpenPositions = 3, dailyRealizedPnlPct = 0.5f
        )
        assertFalse(ctx.isWithinRiskLimits)
    }

    @Test
    fun `risk context rejects oversized per-trade risk`() {
        val ctx = PositionRiskContext(
            currentOpenPositions = 0, dailyRealizedPnlPct = 0f,
            proposedRiskPerTradePct = 2.0f, maxRiskPerTradePct = 1.0f
        )
        assertFalse(ctx.isWithinRiskLimits)
    }

    @Test
    fun `risk context passes inside every limit`() {
        val ctx = PositionRiskContext(
            currentOpenPositions = 1, maxOpenPositions = 3, dailyRealizedPnlPct = 0.4f,
            proposedRiskPerTradePct = 0.5f, maxRiskPerTradePct = 1.0f
        )
        assertTrue(ctx.isWithinRiskLimits)
    }

    @Test
    fun `oracle blocks inside the economic blackout window`() {
        val ctx = EconomicEventContext(minutesToNextHighImpactEvent = 5, eventTitle = "NFP", blackoutWindowMinutes = 15)
        assertTrue(ctx.isHighRiskWindow)
        val decision = AlphaAgentEngine.evaluate(
            AlphaAgentPersona.ORACLE, bullishSeries, intel,
            SessionOpeningRange("London", 106f, 99f, false),
            ctx,
            PositionRiskContext(currentOpenPositions = 0, dailyRealizedPnlPct = 0f)
        )
        assertFalse(decision.executionApproved)
        assertTrue(decision.reason.contains("Event Lock"))
    }

    @Test
    fun `titan halts when daily drawdown is breached`() {
        val decision = AlphaAgentEngine.evaluate(
            AlphaAgentPersona.TITAN, bullishSeries, intel,
            SessionOpeningRange("London", 106f, 99f, false),
            EconomicEventContext(minutesToNextHighImpactEvent = 240, eventTitle = "CPI"),
            PositionRiskContext(currentOpenPositions = 0, dailyRealizedPnlPct = -5.0f, maxDailyLossLimitPct = -2.0f)
        )
        assertFalse(decision.executionApproved)
        assertTrue(decision.reason.contains("Risk Halted"))
    }

    // ---------- Regime detection ----------

    @Test
    fun `high atr relative to average is classified as high volatility`() {
        val series = listOf(
            candle(100f, 101f, 99f, 100f, atr = 1f),
            candle(100f, 101f, 99f, 100f, atr = 1f),
            candle(100f, 101f, 99f, 100f, atr = 1f),
            candle(100f, 104f, 96f, 100f, atr = 9f)
        )
        assertEquals(MarketRegime.HIGH_VOLATILITY_CHOP, AlphaAgentEngine.detectRegime(series))
    }

    @Test
    fun `quiet volume is classified as low liquidity`() {
        val series = listOf(
            candle(100f, 101f, 99f, 100f, rvol = 0.5f),
            candle(100f, 101f, 99f, 100f, rvol = 0.5f),
            candle(100f, 101f, 99f, 100f, rvol = 0.5f),
            candle(100f, 101f, 99f, 100f, rvol = 0.4f)
        )
        assertEquals(MarketRegime.LOW_LIQUIDITY_QUIET, AlphaAgentEngine.detectRegime(series))
    }

    // ---------- Bot behaviour ----------

    @Test
    fun `razor blocks when the cost profile is unfavourable`() {
        val expensive = ExecutionCostProfile(
            currentSpreadPipsOrPct = 0.30f, maxAllowedSpread = 0.05f,
            estimatedFeePct = 0.10f, estimatedSlippagePct = 0.05f, expectedGrossMovePct = 0.10f
        )
        val d = SpecializedBotEngine.evaluate(ScalperBotPersona.RAZOR, bullishSeries, intel, expensive)
        assertFalse(d.executionApproved)
        assertTrue(d.reason.contains("Blocked"))
    }

    @Test
    fun `nyx buys on strong positive book imbalance`() {
        val cheap = ExecutionCostProfile(0.01f, 0.05f, 0.02f, 0.01f, 0.6f)
        val d = SpecializedBotEngine.evaluate(ScalperBotPersona.NYX, bullishSeries, intel, cheap)
        assertEquals(TradeSignalType.BUY, d.signal)
        assertTrue(d.executionApproved)
    }

    @Test
    fun `every bot returns a decision without throwing`() {
        val cheap = ExecutionCostProfile(0.01f, 0.05f, 0.02f, 0.01f, 0.6f)
        ScalperBotPersona.entries.forEach { bot ->
            val d = SpecializedBotEngine.evaluate(bot, bullishSeries, intel, cheap)
            assertEquals(bot, d.bot)
            assertTrue("confidence in range for ${bot.botName}", d.confidence in 0..100)
        }
    }

    @Test
    fun `every alpha agent returns a decision without throwing`() {
        AlphaAgentPersona.entries.forEach { agent ->
            val d = AlphaAgentEngine.evaluate(
                agent, bullishSeries, intel,
                SessionOpeningRange("New York", 106.5f, 103.4f, true),
                EconomicEventContext(minutesToNextHighImpactEvent = 300, eventTitle = "FOMC"),
                PositionRiskContext(currentOpenPositions = 0, dailyRealizedPnlPct = 0.2f)
            )
            assertEquals(agent, d.agent)
            assertTrue("confidence in range for ${agent.agentName}", d.confidence in 0..100)
        }
    }

    @Test
    fun `insufficient history yields no signal`() {
        val cheap = ExecutionCostProfile(0.01f, 0.05f, 0.02f, 0.01f, 0.6f)
        val d = SpecializedBotEngine.evaluate(ScalperBotPersona.CIPHER, bullishSeries.take(2), intel, cheap)
        assertEquals(TradeSignalType.NONE, d.signal)
        assertFalse(d.executionApproved)
    }
}
