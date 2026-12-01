package com.scalper.bot.exchange

import com.scalper.bot.data.Venue

/**
 * Holds a credential bundle for one venue.
 * Secrets live only in memory here; at rest they sit in Android EncryptedSharedPreferences.
 */
data class VenueCredentials(
    val venue: Venue,
    val apiKey: String,
    val apiSecret: String,
    val passphrase: String = "",
    val testnetOrDemo: Boolean = false,
    val bridgeBaseUrl: String = "",
    val bridgeToken: String = ""
)

/** Builds a concrete ExchangeClient from stored credentials. */
object ExchangeClientFactory {

    fun create(credentials: VenueCredentials): ExchangeClient = when (credentials.venue) {
        Venue.BYBIT -> BybitClient(
            apiKey = credentials.apiKey,
            apiSecret = credentials.apiSecret,
            testnet = credentials.testnetOrDemo
        )
        Venue.BITGET -> BitgetClient(
            apiKey = credentials.apiKey,
            apiSecret = credentials.apiSecret,
            passphrase = credentials.passphrase,
            demo = credentials.testnetOrDemo
        )
        Venue.MT5 -> Mt5BridgeClient(
            bridgeBaseUrl = credentials.bridgeBaseUrl.ifBlank { "http://127.0.0.1:8765" },
            bridgeToken = credentials.bridgeToken
        )
    }
}

/** Aggregates balances and positions across every connected venue. */
class MultiVenueGateway(private val clients: Map<Venue, ExchangeClient>) {

    suspend fun aggregateBalances(): List<VenueBalance> =
        clients.values.flatMap { client ->
            runCatching { client.fetchBalances() }.getOrDefault(emptyList())
        }

    suspend fun aggregatePositions(): List<VenuePosition> =
        clients.values.flatMap { client ->
            runCatching { client.fetchPositions() }.getOrDefault(emptyList())
        }

    fun clientFor(venue: Venue): ExchangeClient? = clients[venue]
}
