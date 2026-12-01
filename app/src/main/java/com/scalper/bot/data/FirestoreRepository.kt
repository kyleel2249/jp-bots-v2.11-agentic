package com.scalper.bot.data

import android.util.Log
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Query
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.tasks.await

/**
 * Firestore access for every user-scoped collection in the bot.
 *
 * Layout (enforced by firestore.rules):
 *   users/{uid}/positions/{positionId}
 *   users/{uid}/orders/{orderId}
 *   users/{uid}/tradeLog/{logId}
 *   users/{uid}/watchlist/{symbol}
 *   users/{uid}/exchangeCredentials/{venueId}
 *   users/{uid}/settings/bot
 */
class FirestoreRepository(
    private val firestore: FirebaseFirestore = FirebaseFirestore.getInstance(),
    private val auth: FirebaseAuth = FirebaseAuth.getInstance()
) {
    private val uid: String?
        get() = auth.currentUser?.uid

    private fun userDoc() = firestore.collection("users").document(requireUid())

    private fun requireUid(): String {
        val id = uid ?: throw IllegalStateException("Firestore write attempted before sign-in")
        return id
    }

    private fun col(name: String) = userDoc().collection(name)

    // ---------- Positions ----------

    fun observeOpenPositions(): Flow<List<PositionDoc>> = callbackFlow {
        val id = uid
        if (id == null) { trySend(emptyList()); close(); return@callbackFlow }
        val reg = firestore.collection("users").document(id).collection("positions")
            .whereEqualTo("status", "OPEN")
            .orderBy("openedAt", Query.Direction.DESCENDING)
            .addSnapshotListener { snap, err ->
                if (err != null) { Log.w(TAG, "positions listener", err); return@addSnapshotListener }
                trySend(snap?.toObjects(PositionDoc::class.java).orEmpty())
            }
        awaitClose { reg.remove() }
    }

    fun observeTradeLog(limit: Long = 100): Flow<List<TradeLogDoc>> = callbackFlow {
        val id = uid
        if (id == null) { trySend(emptyList()); close(); return@callbackFlow }
        val reg = firestore.collection("users").document(id).collection("tradeLog")
            .orderBy("closedAt", Query.Direction.DESCENDING)
            .limit(limit)
            .addSnapshotListener { snap, err ->
                if (err != null) { Log.w(TAG, "tradeLog listener", err); return@addSnapshotListener }
                trySend(snap?.toObjects(TradeLogDoc::class.java).orEmpty())
            }
        awaitClose { reg.remove() }
    }

    suspend fun upsertPosition(position: PositionDoc): String {
        val ref = if (position.id.isBlank()) col("positions").document()
        else col("positions").document(position.id)
        ref.set(position.copy(id = ref.id)).await()
        return ref.id
    }

    suspend fun closePosition(positionId: String, pnlUsd: Double, pnlPct: Double) {
        col("positions").document(positionId)
            .update(
                mapOf(
                    "status" to "CLOSED",
                    "closedAt" to com.google.firebase.firestore.FieldValue.serverTimestamp()
                )
            ).await()
        logTrade(
            TradeLogDoc(
                symbol = "",
                pnlUsd = pnlUsd,
                pnlPct = pnlPct,
                reason = "Position closed by user"
            )
        )
    }

    suspend fun logTrade(entry: TradeLogDoc) {
        col("tradeLog").add(entry).await()
    }

    suspend fun recordOrder(order: OrderDoc): String {
        val ref = if (order.id.isBlank()) col("orders").document() else col("orders").document(order.id)
        ref.set(order.copy(id = ref.id)).await()
        return ref.id
    }

    // ---------- Watchlist ----------

    fun observeWatchlist(): Flow<List<WatchlistEntry>> = callbackFlow {
        val id = uid
        if (id == null) { trySend(emptyList()); close(); return@callbackFlow }
        val reg = firestore.collection("users").document(id).collection("watchlist")
            .addSnapshotListener { snap, err ->
                if (err != null) { Log.w(TAG, "watchlist listener", err); return@addSnapshotListener }
                trySend(snap?.toObjects(WatchlistEntry::class.java).orEmpty())
            }
        awaitClose { reg.remove() }
    }

    suspend fun addToWatchlist(entry: WatchlistEntry) {
        col("watchlist").document(entry.symbol).set(entry).await()
    }

    suspend fun removeFromWatchlist(symbol: String) {
        col("watchlist").document(symbol).delete().await()
    }

    // ---------- Settings ----------

    suspend fun saveBotSettings(settings: BotSettingsDoc) {
        userDoc().collection("settings").document("bot")
            .set(settings.copy(uid = requireUid())).await()
    }

    suspend fun loadBotSettings(): BotSettingsDoc? =
        userDoc().collection("settings").document("bot")
            .get().await().toObject(BotSettingsDoc::class.java)

    // ---------- Credentials (secret never returned) ----------

    suspend fun registerCredential(credential: ExchangeCredential) {
        col("exchangeCredentials").document(credential.venueId)
            .set(credential).await()
    }

    suspend fun removeCredential(venueId: String) {
        col("exchangeCredentials").document(venueId).delete().await()
    }

    companion object {
        private const val TAG = "FirestoreRepository"
    }
}
