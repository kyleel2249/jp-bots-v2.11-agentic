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
 * Bitget v2 API adapter (USDT-M futures).
 *
 * Signing: sign = base64( HMAC_SHA256( secret, timestamp + method.upper() + requestPath + body ) )
 * Headers : ACCESS-KEY, ACCESS-SIGN, ACCESS-TIMESTAMP, ACCESS-PASSPHRASE, locale, Content-Type
 *
 * Docs: https://www.bitget.com/api-doc/common/intro
 */
class BitgetClient(
    private val apiKey: String,
    private val apiSecret: String,
    private val passphrase: String,
    private val demo: Boolean = false
) : ExchangeClient {

    override val venueId: String = "bitget"

    private val baseUrl: String =
        if (demo) "https://api.bitget.com/api/v2" else "https://api.bitget.com/api/v2"

    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private fun sign(timestamp: String, method: String, path: String, body: String): String {
        val payload = timestamp + method.uppercase() + path + body
        val mac = javax.crypto.Mac.getInstance("HmacSHA256")
        mac.init(javax.crypto.spec.SecretKeySpec(apiSecret.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        val raw = mac.doFinal(payload.toByteArray(Charsets.UTF_8))
        return android.util.Base64.encodeToString(raw, android.util.Base64.NO_WRAP)
    }

    private fun authHeaders(method: String, path: String, body: String): Map<String, String> {
        val ts = System.currentTimeMillis().toString()
        return mapOf(
            "ACCESS-KEY" to apiKey,
            "ACCESS-SIGN" to sign(ts, method, path, body),
            "ACCESS-TIMESTAMP" to ts,
            "ACCESS-PASSPHRASE" to passphrase,
            "locale" to "en-US",
            "Content-Type" to "application/json"
        )
    }

    private suspend fun request(method: String, path: String, query: String = "", body: String = ""): JsonObject =
        withContext(Dispatchers.IO) {
            val fullPath = path + if (query.isEmpty()) "" else "?$query"
            val rb = Request.Builder().url(baseUrl + fullPath)
            authHeaders(method, fullPath, body).forEach { (k, v) -> rb.addHeader(k, v) }
            if (method.equals("GET", true)) rb.get()
            else rb.post(body.toRequestBody("application/json".toMediaType()))
            client.newCall(rb.build()).execute().use { resp ->
                val text = resp.body?.string().orEmpty()
                json.parseToJsonElement(text).jsonObject
            }
        }

    private fun JsonObject.isOk(): Boolean =
        this["code"]?.jsonPrimitive?.content == "00000"

    private fun JsonObject.dataArray() = this["data"]?.jsonArray

    override suspend fun ping(): Boolean = runCatching {
        request("GET", "/market/time").isOk()
    }.getOrDefault(false)

    override suspend fun fetchBalances(): List<VenueBalance> = runCatching {
        val root = request("GET", "/account/balances", "productType=USDT-FUTURES")
        if (!root.isOk()) return emptyList()
        val list = root.dataArray() ?: return emptyList()
        list.mapNotNull { el ->
            val c = el.jsonObject
            val currency = c["marginCoin"]?.jsonPrimitive?.content ?: "USDT"
            VenueBalance(
                venue = venueId,
                currency = currency,
                available = c["available"]?.jsonPrimitive?.content?.toDoubleOrNull() ?: 0.0,
                total = c["accountEquity"]?.jsonPrimitive?.content?.toDoubleOrNull() ?: 0.0
            )
        }
    }.getOrDefault(emptyList())

    override suspend fun fetchPositions(): List<VenuePosition> = runCatching {
        val root = request("GET", "/position/current", "productType=USDT-FUTURES")
        if (!root.isOk()) return emptyList()
        (root.dataArray() ?: return emptyList()).mapNotNull { el ->
            val p = el.jsonObject
            val size = p["total"]?.jsonPrimitive?.content?.toDoubleOrNull() ?: 0.0
            if (size == 0.0) return@mapNotNull null
            VenuePosition(
                venue = venueId,
                symbol = p["symbol"]?.jsonPrimitive?.content.orEmpty(),
                side = p["holdSide"]?.jsonPrimitive?.content.orEmpty(),
                size = size,
                entryPrice = p["openPriceAvg"]?.jsonPrimitive?.content?.toDoubleOrNull() ?: 0.0,
                unrealisedPnl = p["unrealizedPL"]?.jsonPrimitive?.content?.toDoubleOrNull() ?: 0.0,
                leverage = p["leverage"]?.jsonPrimitive?.content?.toDoubleOrNull() ?: 1.0
            )
        }
    }.getOrDefault(emptyList())

    override suspend fun placeOrder(request: OrderRequest): OrderAck = withContext(Dispatchers.IO) {
        val body = buildString {
            append("{\"symbol\":\"").append(request.symbol).append("\",")
            append("\"productType\":\"USDT-FUTURES\",")
            append("\"marginMode\":\"crossed\",")
            append("\"marginCoin\":\"USDT\",")
            append("\"side\":\"").append(if (request.side.isLong) "buy" else "sell").append("\",")
            append("\"orderType\":\"").append(if (request.type == OrderType.MARKET) "market" else "limit").append("\",")
            append("\"size\":\"").append(Signing.num(request.qty)).append("\"")
            request.price?.let { append(",\"price\":\"").append(Signing.num(it)).append("\"") }
            append("}")
        }
        val root = request("POST", "/trade/place-order", body = body)
        val data = root["data"]?.jsonObject
        OrderAck(
            venueOrderId = data?.get("orderId")?.jsonPrimitive?.content.orEmpty(),
            symbol = request.symbol,
            side = request.side,
            state = if (root.isOk()) "NEW" else "REJECTED",
            avgPrice = request.price,
            rawPayload = root.toString()
        )
    }

    override suspend fun cancelOrder(symbol: String, venueOrderId: String): Boolean = runCatching {
        val body = "{\"symbol\":\"$symbol\",\"productType\":\"USDT-FUTURES\",\"orderId\":\"$venueOrderId\"}"
        request("POST", "/trade/cancel-order", body = body).isOk()
    }.getOrDefault(false)

    override suspend fun setLeverage(symbol: String, leverage: Int): Boolean = runCatching {
        val body = "{\"symbol\":\"$symbol\",\"productType\":\"USDT-FUTURES\",\"marginCoin\":\"USDT\",\"leverage\":\"$leverage\"}"
        request("POST", "/account/set-leverage", body = body).isOk()
    }.getOrDefault(false)
}
