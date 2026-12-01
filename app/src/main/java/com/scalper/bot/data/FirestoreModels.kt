package com.scalper.bot.data

import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.ServerTimestamp
import java.util.Date

/** Venue identifiers supported by the execution layer. */
enum class Venue(val id: String, val displayName: String, val isCrypto: Boolean) {
    BYBIT("bybit", "Bybit", true),
    BITGET("bitget", "Bitget", true),
    MT5("mt5", "MT5 CFD", false)
}

/** A stored exchange credential reference. The secret itself never round-trips from Firestore. */
data class ExchangeCredential(
    @DocumentId val venueId: String = "",
    val apiKeyRef: String = "",
    val label: String = "",
    val environment: String = "live",
    val permissions: List<String> = emptyList(),
    val connected: Boolean = false,
    @ServerTimestamp val updatedAt: Date? = null
)

data class PositionDoc(
    @DocumentId val id: String = "",
    val symbol: String = "",
    val venue: String = "",
    val side: String = "",
    val botName: String = "",
    val allocatedCapitalUsd: Double = 0.0,
    val entryPrice: Double = 0.0,
    val stopLossPrice: Double = 0.0,
    val takeProfitPrice: Double = 0.0,
    val leverage: Int = 1,
    val status: String = "OPEN",
    val capitalProtected: Boolean = true,
    @ServerTimestamp val openedAt: Date? = null,
    @ServerTimestamp val closedAt: Date? = null
)

data class OrderDoc(
    @DocumentId val id: String = "",
    val venueOrderId: String = "",
    val symbol: String = "",
    val venue: String = "",
    val side: String = "",
    val type: String = "Market",
    val qty: Double = 0.0,
    val price: Double = 0.0,
    val state: String = "NEW",
    val venueId: String = "",
    @ServerTimestamp val createdAt: Date? = null
)

data class TradeLogDoc(
    @DocumentId val id: String = "",
    val symbol: String = "",
    val venue: String = "",
    val botName: String = "",
    val pnlUsd: Double = 0.0,
    val pnlPct: Double = 0.0,
    val reason: String = "",
    @ServerTimestamp val closedAt: Date? = null
)

data class BotSettingsDoc(
    @DocumentId val uid: String = "",
    val autoExecuteEnabled: Boolean = false,
    val weekendBlockEnabled: Boolean = true,
    val minCapitalUsd: Double = 1.0,
    val maxOpenPositions: Int = 3,
    val maxDailyLossPct: Double = -2.0,
    val riskPerTradePct: Double = 0.5,
    val activeBot: String = "CIPHER",
    val activeAlphaAgent: String = "ATLAS",
    @ServerTimestamp val updatedAt: Date? = null
)

data class WatchlistEntry(
    @DocumentId val symbol: String = "",
    val venue: String = "",
    val marketType: String = "Perp",
    val favourite: Boolean = false,
    val addedAt: Long = System.currentTimeMillis()
)
