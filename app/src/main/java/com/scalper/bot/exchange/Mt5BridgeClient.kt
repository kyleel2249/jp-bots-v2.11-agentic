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
 * MT5 bridge adapter.
 *
 * MetaTrader 5 has no public REST API. MT5 brokers expose the terminal through the
 * MQL5 MetaTrader Python/C++ library which runs on the machine hosting the terminal.
 * The supported, reliable pattern is a thin HTTP bridge running next to the terminal
 * (the official MQL5 Python package exposing `mt5.order_send`, `mt5.positions_get`
 * and `mt5.account_info`). This client targets that bridge, whose contract is
 * documented in `/mt5-bridge/README.md` in this repository.
 *
 * Endpoints consumed:
 *   GET  /health
 *   GET  /account
 *   GET  /positions
 *   POST /order
 *   POST /order/close
 *   POST /leverage
 */
class Mt5BridgeClient(
    private val bridgeBaseUrl: String,
    private val bridgeToken: String
) : ExchangeClient {

    override val venueId: String = "mt5"

    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private fun req(httpMethod: String, path: String, body: String? = null): JsonObject =
        Request.Builder()
            .url(bridgeBaseUrl.trimEnd('/') + path)
            .addHeader("Authorization", "Bearer $bridgeToken")
            .method(
                httpMethod,
                if (body != null) body.toRequestBody(JSON_MEDIA) else null
            )
            .build()
            .let { rb ->
                runCatching {
                    client.newCall(rb).execute().use { resp ->
                        val text = resp.body?.string().orEmpty()
                        json.parseToJsonElement(if (text.isBlank()) "{}" else text).jsonObject
                    }
                }.getOrDefault(JsonObject(emptyMap()))
            }

    private fun get(path: String): JsonObject = req("GET", path)
    private fun post(path: String, body: String): JsonObject = req("POST", path, body)

    private companion object {
        val JSON_MEDIA = "application/json".toMediaType()
    }

    override suspend fun ping(): Boolean = withContext(Dispatchers.IO) {
        get("/health")["ok"]?.jsonPrimitive?.content?.toBoolean() ?: false
    }

    override suspend fun fetchBalances(): List<VenueBalance> = withContext(Dispatchers.IO) {
        val acc = get("/account")
        val currency = acc["currency"]?.jsonPrimitive?.content ?: "USD"
        val bal = acc["balance"]?.jsonPrimitive?.content?.toDoubleOrNull() ?: 0.0
        val equity = acc["equity"]?.jsonPrimitive?.content?.toDoubleOrNull() ?: bal
        listOf(VenueBalance(venue = venueId, currency = currency, available = bal, total = equity))
    }

    override suspend fun fetchPositions(): List<VenuePosition> = withContext(Dispatchers.IO) {
        val arr = get("/positions")["positions"]?.jsonArray ?: return@withContext emptyList()
        arr.mapNotNull { el ->
            val p = el.jsonObject
            VenuePosition(
                venue = venueId,
                symbol = p["symbol"]?.jsonPrimitive?.content.orEmpty(),
                side = p["type"]?.jsonPrimitive?.content.orEmpty(),
                size = p["volume"]?.jsonPrimitive?.content?.toDoubleOrNull() ?: 0.0,
                entryPrice = p["price_open"]?.jsonPrimitive?.content?.toDoubleOrNull() ?: 0.0,
                unrealisedPnl = p["profit"]?.jsonPrimitive?.content?.toDoubleOrNull() ?: 0.0,
                leverage = p["leverage"]?.jsonPrimitive?.content?.toDoubleOrNull() ?: 1.0
            )
        }
    }

    override suspend fun placeOrder(request: OrderRequest): OrderAck = withContext(Dispatchers.IO) {
        val body = buildString {
            append("{\"symbol\":\"").append(request.symbol).append("\",")
            append("\"side\":\"").append(if (request.side.isLong) "buy" else "sell").append("\",")
            append("\"type\":\"").append(if (request.type == OrderType.MARKET) "market" else "limit").append("\",")
            append("\"volume\":").append(Signing.num(request.qty))
            request.price?.let { append(",\"price\":").append(Signing.num(it)) }
            append("}")
        }
        val root = post("/order", body)
        OrderAck(
            venueOrderId = root["ticket"]?.jsonPrimitive?.content.orEmpty(),
            symbol = request.symbol,
            side = request.side,
            state = if (root["retcode"]?.jsonPrimitive?.content == "0") "FILLED" else "REJECTED",
            avgPrice = root["price"]?.jsonPrimitive?.content?.toDoubleOrNull(),
            rawPayload = root.toString()
        )
    }

    override suspend fun cancelOrder(symbol: String, venueOrderId: String): Boolean =
        withContext(Dispatchers.IO) {
            post("/order/close", "{\"ticket\":\"$venueOrderId\"}")["retcode"]?.jsonPrimitive?.content == "0"
        }

    override suspend fun setLeverage(symbol: String, leverage: Int): Boolean =
        withContext(Dispatchers.IO) {
            post("/leverage", "{\"symbol\":\"$symbol\",\"leverage\":$leverage}")
                ["retcode"]?.jsonPrimitive?.content == "0"
        }
}
