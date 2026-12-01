package com.scalper.bot.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests for the pure trading engines. These run on the JVM with no Android
 * dependencies, so `./gradlew :app:testDebugUnitTest` executes them directly.
 */
class AutonomousTradeEngineTest {

    private fun candle(
        open: Float, high: Float, low: Float, close: Float,
        ema20: Float = close, ema50: Float = close, vwap: Float = close,
        rsi: Float = 50f, atr: Float = 2f, rvol: Float = 1.2f, macdHist: Float = 0.2f
    ) = CandleAnalysis(
        time = "01:00", open = open, high = high, low = low, close = close, volume = 500f,
        ema20 = ema20, ema50 = ema50, vwap = vwap,
        bbUpper = close * 1.01f, bbLower = close * 0.99f,
        rsi = rsi, stochRsiK = 50f, macdHist = macdHist, obv = 1000f, atr = atr, rvol = rvol
    )

    private fun candidate(symbol: String, ok: Boolean = true, signal: TradeSignalType = TradeSignalType.BUY) =
        TradableCandidate(
            symbol = symbol, broker = "Bybit", marketType = "Perp", price = 100.0,
            spreadScoreOk = ok, regimeFavorable = ok, signal = signal,
            confidence = 85, fundingOrSwapInfo = "0.01%"
        )

    @Test
    fun `weekend detection blocks saturday and sunday`() {
        assertTrue(AutonomousTradeEngine.isWeekend(java.time.LocalDate.of(2026, 11, 28))) // Saturday
        assertTrue(AutonomousTradeEngine.isWeekend(java.time.LocalDate.of(2026, 11, 29))) // Sunday
        assertFalse(AutonomousTradeEngine.isWeekend(java.time.LocalDate.of(2026, 11, 30))) // Monday
        assertFalse(AutonomousTradeEngine.isWeekend(java.time.LocalDate.of(2026, 12, 1))) // Tuesday
    }

    @Test
    fun `scan picks only favorable candidates`() {
        val list = listOf(candidate("BTCUSDT", ok = true), candidate("ETHUSDT", ok = false))
        repeat(20) {
            val picked = AutonomousTradeEngine.scanAndPickRandomPair(list)
            assertEquals("BTCUSDT", picked?.symbol)
        }
    }

    @Test
    fun `scan returns null when nothing is favorable`() {
        val list = listOf(candidate("BTCUSDT", ok = false), candidate("ETHUSDT", ok = false))
        assertNull(AutonomousTradeEngine.scanAndPickRandomPair(list))
    }

    @Test
    fun `scan ignores candidates with no signal`() {
        val list = listOf(candidate("BTCUSDT", ok = true, signal = TradeSignalType.NONE))
        assertNull(AutonomousTradeEngine.scanAndPickRandomPair(list))
    }

    @Test
    fun `capital floor is enforced at one dollar`() {
        val state = AutonomousTradeState(selectedCapitalUsd = 0.01)
        val position = AutonomousTradeEngine.openScalpPosition(state, candidate("BTCUSDT"), "LONG")
        assertEquals(1.0, position.allocatedCapitalUsd, 0.0001)
        assertTrue(position.capitalProtected)
    }

    @Test
    fun `long position places stop below and target above entry`() {
        val state = AutonomousTradeState(selectedCapitalUsd = 50.0, tpPercent = 0.45, slPercent = 0.20)
        val pos = AutonomousTradeEngine.openScalpPosition(state, candidate("BTCUSDT"), "LONG")
        assertEquals(100.0, pos.entryPrice, 0.0001)
        assertTrue("stop must sit below entry", pos.stopLossPrice < pos.entryPrice)
        assertTrue("target must sit above entry", pos.takeProfitPrice > pos.entryPrice)
        assertEquals(99.8, pos.stopLossPrice, 0.0001)
        assertEquals(100.45, pos.takeProfitPrice, 0.0001)
    }

    @Test
    fun `short position places stop above and target below entry`() {
        val state = AutonomousTradeState(selectedCapitalUsd = 50.0, tpPercent = 0.45, slPercent = 0.20)
        val pos = AutonomousTradeEngine.openScalpPosition(state, candidate("BTCUSDT"), "SHORT")
        assertTrue("stop must sit above entry", pos.stopLossPrice > pos.entryPrice)
        assertTrue("target must sit below entry", pos.takeProfitPrice < pos.entryPrice)
    }

    @Test
    fun `position id and bot name are stamped`() {
        val state = AutonomousTradeState(activeBot = ScalperBotPersona.VEGA)
        val pos = AutonomousTradeEngine.openScalpPosition(state, candidate("ETHUSDT"), "LONG")
        assertTrue(pos.id.startsWith("SCALP-"))
        assertEquals("Vega", pos.botName)
        assertNotNull(pos.symbol)
    }
}
