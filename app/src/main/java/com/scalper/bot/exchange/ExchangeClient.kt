package com.scalper.bot.exchange

import java.math.BigDecimal
import java.security.MessageDigest

/** A market/limit order request, venue-agnostic. */
data class OrderRequest(
    val symbol: String,
    val side: Side,
    val type: OrderType,
    val qty: Double,
    val price: Double? = null,
    val reduceOnly: Boolean = false,
    val clientOrderId: String? = null
)

enum class Side { BUY, SELL;
    val isLong: Boolean get() = this == BUY
}

enum class OrderType { MARKET, LIMIT }

/** Normalised order acknowledgement returned by every venue adapter. */
data class OrderAck(
    val venueOrderId: String,
    val symbol: String,
    val side: Side,
    val state: String,
    val avgPrice: Double?,
    val rawPayload: String
)

data class VenueBalance(
    val venue: String,
    val currency: String,
    val available: Double,
    val total: Double
)

data class VenuePosition(
    val venue: String,
    val symbol: String,
    val side: String,
    val size: Double,
    val entryPrice: Double,
    val unrealisedPnl: Double,
    val leverage: Double
)

/** Every venue adapter must implement this contract. */
interface ExchangeClient {
    val venueId: String
    suspend fun ping(): Boolean
    suspend fun fetchBalances(): List<VenueBalance>
    suspend fun fetchPositions(): List<VenuePosition>
    suspend fun placeOrder(request: OrderRequest): OrderAck
    suspend fun cancelOrder(symbol: String, venueOrderId: String): Boolean
    suspend fun setLeverage(symbol: String, leverage: Int): Boolean
}

/** Shared crypto helpers for signing. */
object Signing {

    fun hmacSha256Hex(secret: String, payload: String): String {
        val mac = javax.crypto.Mac.getInstance("HmacSHA256")
        mac.init(javax.crypto.spec.SecretKeySpec(secret.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        return mac.doFinal(payload.toByteArray(Charsets.UTF_8)).toHex()
    }

    fun md5Hex(input: String): String {
        val md = MessageDigest.getInstance("MD5")
        return md.digest(input.toByteArray(Charsets.UTF_8)).toHex()
    }

    fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

    /** Trims scientific notation and trailing zeros so venues accept the number string. */
    fun num(value: Double): String =
        BigDecimal.valueOf(value).stripTrailingZeros().toPlainString()
}
