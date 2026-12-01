package com.scalper.bot.net

import com.scalper.bot.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * Client for the Cloudflare Worker in /cloudflare.
 *
 * The Worker is a caching, fan-out market data proxy in front of Bybit / Bitget /
 * an MT5 bridge. It solves three problems the mobile client cannot solve alone:
 *   1. CORS-free, low-latency aggregation of venue tickers at the edge (sub-50ms from
 *      Cloudflare's nearest PoP instead of a round trip to each exchange).
 *   2. Rate-limit shielding: thousands of phones hit one cached edge key, not the venue.
 *   3. A durable, fan-out webhook target for Firebase Cloud Functions alerts.
 */
class MarketDataApi(
    private val baseUrl: String = BuildConfig.CLOUDFLARE_BASE_URL
) {
    private val http = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .build()

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    @Serializable
    data class Ticker(
        val symbol: String = "",
        val venue: String = "",
        val last: Double = 0.0,
        @SerialName("change24hPct") val change24hPct: Double = 0.0,
        @SerialName("volume24h") val volume24h: Double = 0.0,
        @SerialName("updatedAt") val updatedAt: Long = 0L
    )

    @Serializable
    data class TickerBundle(
        val tickers: List<Ticker> = emptyList(),
        @SerialName("cacheHit") val cacheHit: Boolean = false,
        @SerialName("servedAt") val servedAt: Long = 0L
    )

    @Serializable
    data class HealthPayload(val ok: Boolean = false, val region: String = "", val version: String = "")

    private suspend fun getText(path: String): String = withContext(Dispatchers.IO) {
        val req = Request.Builder().url(baseUrl.trimEnd('/') + path).get().build()
        http.newCall(req).execute().use { resp ->
            check(resp.isSuccessful) { "MarketDataApi ${resp.code} for $path" }
            resp.body?.string().orEmpty()
        }
    }

    suspend fun health(): HealthPayload = runCatching {
        json.decodeFromString<HealthPayload>(getText("/health"))
    }.getOrDefault(HealthPayload())

    suspend fun tickers(symbols: List<String>): TickerBundle = runCatching {
        val q = symbols.joinToString(",") { it.trim().uppercase() }
        json.decodeFromString<TickerBundle>(getText("/v1/tickers?symbols=$q"))
    }.getOrDefault(TickerBundle())

    suspend fun candles(symbol: String, interval: String = "1m", limit: Int = 200): String =
        runCatching { getText("/v1/candles?symbol=$symbol&interval=$interval&limit=$limit") }
            .getOrDefault("[]")
}
