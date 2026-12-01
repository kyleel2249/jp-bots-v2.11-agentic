package com.scalper.bot.exchange

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

/**
 * Bybit v5 unified trading API adapter.
 *
 * Signing (v5): sign = hex( HMAC_SHA256( secret, timestamp + apiKey + recvWindow + rawQueryOrBody ) )
 * Headers  : X-BAPI-API-KEY, X-BAPI-TIMESTAMP, X-BAPI-RECV-WINDOW, X-BAPI-SIGN
 *
 * Docs: https://bybit-exchange.github.io/docs/v5/intro
 */
class BybitClient(
    private val apiKey: String,
    private val apiSecret: String,
    private val testnet: Boolean = false
) : ExchangeClient {

    override val venueId: String = "bybit"

    private val baseUrl: String =
        if (testnet) "https://api-testnet.bybit.com" else "https://api.bybit.com"

    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private fun signHeaders(query: String, body: String): Map<String, String> {
        val ts = System.currentTimeMillis().toString()
        val recv = "5000"
        val payload = ts + apiKey + recv + query + body
        return mapOf(
            "X-BAPI-API-KEY" to apiKey,
            "X-BAPI-TIMESTAMP" to ts,
            "X-BAPI-RECV-WINDOW" to recv,
            "X-BAPI-SIGN" to Signing.hmacSha256Hex(apiSecret, payload)
        )
    }

    private suspend fun get(path: String, query: String = ""): JsonObject = withContext(Dispatchers.IO) {
        val url = baseUrl + path + if (query.isEmpty()) "" else "?$query"
        val builder = Request.Builder().url(url).get()
        signHeaders(query, "").forEach { (k, v) -> builder.addHeader(k, v) }
        client.newCall(builder.build()).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            json.parseToJsonElement(text).jsonObject
        }
    }

    private suspend fun post(path: String, body: String): JsonObject = withContext(Dispatchers.IO) {
        val builder = Request.Builder()
            .url(baseUrl + path)
            .post(body.toRequestBody("application/json".toMediaType()))
        signHeaders("", body).forEach { (k, v) -> builder.addHeader(k, v) }
        client.newCall(builder.build()).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            json.parseToJsonElement(text).jsonObject
        }
    }

    private fun JsonObject.retCode(): Int =
        this["retCode"]?.jsonPrimitive?.content?.toIntOrNull() ?: -1

    private fun JsonObject.result(): JsonObject? =
        this["result"]?.jsonObject

    override suspend fun ping(): Boolean = runCatching {
        get("/v5/market/time").retCode() == 0
    }.getOrDefault(false)

    override suspend fun fetchBalances(): List<VenueBalance> = runCatching {
        val root = get("/v5/account/wallet-balance", "accountType=UNIFIED")
        if (root.retCode() != 0) return emptyList()
        val accounts = root.result()?.get("list")?.jsonArray ?: return emptyList()
        val coins = accounts.firstOrNull()?.jsonObject?.get("coin")?.jsonArray ?: return emptyList()
        coins.mapNotNull { el ->
            val c = el.jsonObject
            val currency = c["coin"]?.jsonPrimitive?.content ?: return@mapNotNull null
            VenueBalance(
                venue = venueId,
                currency = currency,
                available = c["availableToWithdraw"]?.jsonPrimitive?.content?.toDoubleOrNull()
                    ?: c["walletBalance"]?.jsonPrimitive?.content?.toDoubleOrNull() ?: 0.0,
                total = c["walletBalance"]?.jsonPrimitive?.content?.toDoubleOrNull() ?: 0.0
            )
        }
    }.getOrDefault(emptyList())

    override suspend fun fetchPositions(): List<VenuePosition> = runCatching {
        val root = get("/v5/position/list", "category=linear&settleCoin=USDT")
        if (root.retCode() != 0) return emptyList()
        val list = root.result()?.get("list")?.jsonArray ?: return emptyList()
        list.mapNotNull { el ->
            val p = el.jsonObject
            val size = p["size"]?.jsonPrimitive?.content?.toDoubleOrNull() ?: 0.0
            if (size == 0.0) return@mapNotNull null
            VenuePosition(
                venue = venueId,
                symbol = p["symbol"]?.jsonPrimitive?.content.orEmpty(),
                side = p["side"]?.jsonPrimitive?.content.orEmpty(),
                size = size,
                entryPrice = p["avgPrice"]?.jsonPrimitive?.content?.toDoubleOrNull() ?: 0.0,
                unrealisedPnl = p["unrealisedPnl"]?.jsonPrimitive?.content?.toDoubleOrNull() ?: 0.0,
                leverage = p["leverage"]?.jsonPrimitive?.content?.toDoubleOrNull() ?: 1.0
            )
        }
    }.getOrDefault(emptyList())

    override suspend fun placeOrder(request: OrderRequest): OrderAck = withContext(Dispatchers.IO) {
        val body = buildString {
            append("{\"category\":\"linear\",")
            append("\"symbol\":\"").append(request.symbol).append("\",")
            append("\"side\":\"").append(if (request.side.isLong) "Buy" else "Sell").append("\",")
            append("\"orderType\":\"").append(if (request.type == OrderType.MARKET) "Market" else "Limit").append("\",")
            append("\"qty\":\"").append(Signing.num(request.qty)).append("\"")
            request.price?.let { append(",\"price\":\"").append(Signing.num(it)).append("\"") }
            if (request.reduceOnly) append(",\"reduceOnly\":true")
            request.clientOrderId?.let { append(",\"orderLinkId\":\"").append(it).append("\"") }
            append("}")
        }
        val root = post("/v5/order/create", body)
        val orderId = root.result()?.get("orderId")?.jsonPrimitive?.content.orEmpty()
        OrderAck(
            venueOrderId = orderId,
            symbol = request.symbol,
            side = request.side,
            state = if (root.retCode() == 0) "NEW" else "REJECTED",
            avgPrice = request.price,
            rawPayload = root.toString()
        )
    }

    override suspend fun cancelOrder(symbol: String, venueOrderId: String): Boolean = runCatching {
        val body = "{\"category\":\"linear\",\"symbol\":\"$symbol\",\"orderId\":\"$venueOrderId\"}"
        post("/v5/order/cancel", body).retCode() == 0
    }.getOrDefault(false)

    override suspend fun setLeverage(symbol: String, leverage: Int): Boolean = runCatching {
        val body = "{\"category\":\"linear\",\"symbol\":\"$symbol\",\"buyLeverage\":\"$leverage\",\"sellLeverage\":\"$leverage\"}"
        post("/v5/position/set-leverage", body).retCode() == 0
    }.getOrDefault(false)
}
