/**
 * Firebase Cloud Functions for Scalper Bot.
 *
 * Triggers:
 *  - notifyTradeEvent : fires when a position document is created or its status
 *                       changes to CLOSED, pushes an FCM alert to the owning user.
 *  - enforceDailyRisk  : fires on each closed trade, halts a user's auto-execution
 *                       when their daily realised loss breaches the configured cap.
 *  - api               : HTTPS endpoint fronted by Firebase Hosting at /api/**
 */

const { onDocumentWritten, onDocumentCreated } = require("firebase-functions/v2/firestore");
const { onRequest } = require("firebase-functions/v2/https");
const { setGlobalOptions } = require("firebase-functions/v2");
const admin = require("firebase-admin");

admin.initializeApp();
setGlobalOptions({ region: "europe-west1", maxInstances: 10 });

const db = admin.firestore();
const messaging = admin.messaging();

/** Helper: push an FCM alert to every device token stored on the user doc. */
async function pushToUser(uid, title, body, data = {}) {
  const userSnap = await db.collection("users").doc(uid).get();
  const tokens = userSnap.get("fcmTokens") || [];
  if (!tokens.length) return { sent: 0 };

  const res = await messaging.sendEachForMulticast({
    tokens,
    notification: { title, body },
    data: Object.fromEntries(Object.entries(data).map(([k, v]) => [k, String(v)])),
    android: { priority: "high", notification: { channelId: "trading_alerts" } },
  });
  return { sent: res.successCount, failed: res.failureCount };
}

/** Position opened / closed -> push alert. */
exports.notifyTradeEvent = onDocumentWritten(
  "users/{uid}/positions/{positionId}",
  async (event) => {
    const before = event.data?.before?.data();
    const after = event.data?.after?.data();
    const uid = event.params.uid;

    if (!after) return null;

    const justOpened = !before && after;
    const justClosed = before && after && before.status !== "CLOSED" && after.status === "CLOSED";

    if (justOpened) {
      return pushToUser(
        uid,
        `Position opened · ${after.symbol}`,
        `${after.botName} went ${after.side} on ${after.venue} with $${after.allocatedCapitalUsd}`,
        { event: "opened", symbol: after.symbol, venue: after.venue }
      );
    }

    if (justClosed) {
      return pushToUser(
        uid,
        `Position closed · ${after.symbol}`,
        `Trade closed on ${after.venue}. Check your trade log.`,
        { event: "closed", symbol: after.symbol, venue: after.venue }
      );
    }
    return null;
  }
);

/** Daily drawdown circuit-breaker on every closed trade. */
exports.enforceDailyRisk = onDocumentCreated(
  "users/{uid}/tradeLog/{logId}",
  async (event) => {
    const uid = event.params.uid;
    const log = event.data?.data();
    if (!log) return null;

    const startOfDay = new Date();
    startOfDay.setUTCHours(0, 0, 0, 0);

    const closedToday = await db
      .collection("users").doc(uid).collection("tradeLog")
      .where("closedAt", ">=", admin.firestore.Timestamp.fromDate(startOfDay))
      .get();

    const realised = closedToday.docs.reduce((sum, d) => sum + (d.get("pnlUsd") || 0), 0);

    const settingsSnap = await db.collection("users").doc(uid)
      .collection("settings").doc("bot").get();
    const cap = settingsSnap.get("maxDailyLossPct") ?? -2.0;
    const equity = settingsSnap.get("accountEquityUsd") ?? 0;

    const pct = equity > 0 ? (realised / equity) * 100 : 0;
    if (pct <= cap) {
      await db.collection("users").doc(uid)
        .collection("settings").doc("bot")
        .set({ autoExecuteEnabled: false, haltedReason: `Daily loss ${pct.toFixed(2)}% breached cap ${cap}%` }, { merge: true });

      return pushToUser(
        uid,
        "Auto-execution halted",
        `Daily loss ${pct.toFixed(2)}% hit your ${cap}% cap. Bots paused.`,
        { event: "risk_halt" }
      );
    }
    return { realised, pct };
  }
);

/** HTTPS API fronted by Hosting rewrite /api/**. */
exports.api = onRequest({ cors: true, region: "europe-west1" }, async (req, res) => {
  if (req.path === "/health" || req.path === "/") {
    return res.json({ ok: true, service: "scalper-bot-api", ts: Date.now() });
  }
  return res.status(404).json({ error: "not_found", path: req.path });
});
