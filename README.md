# jp-bots-v2.11-agentic

Multi-venue scalping terminal for Android: 16 specialised scalper bots, 8 structure/regime/risk agents, 28 strategy modules, across **Bybit**, **Bitget** and **MT5**. Built with Jetpack Compose, backed by **Cloud Firestore**, **Firebase Cloud Functions** and a **Cloudflare Worker** market-data edge.

## What is in here

```
app/                      Android app (Kotlin, Jetpack Compose)
  src/main/java/com/scalper/bot/
    engine/               16 bots, 8 agents, 28 strategy modules (pure Kotlin, unit tested)
    exchange/             Real venue clients: Bybit v5, Bitget v2, MT5 bridge
    data/                 Firestore repository, models, EncryptedSharedPreferences vault
    net/                  Cloudflare Worker client
    service/              Foreground market-data service
    push/                 Firebase Cloud Messaging handler
    ui/screens/           Home, Market, Trade, Assets
  src/test/java/          30 JVM unit tests for the engines
cloudflare/               Cloudflare Worker: cached ticker fan-out + alert webhook
firebase/                 Firestore rules, indexes, Cloud Functions, firebase.json
mt5-bridge/               Flask bridge beside a MetaTrader 5 terminal
hosting/                  Firebase Hosting landing page
.github/workflows/        CI: tests, APK build, lint, syntax checks
```

## Engines

**Bots (first squad):** Nyx (order-book imbalance), Vega (liquidity sweeps), Cipher (SMC/FVG), Razor (execution cost guard), Pulse (momentum bursts), Wraith (exhaustion), Vector (breakouts), Shade (VWAP/BB mean reversion).

**Bots (second squad):** Atlas, Lyra, Kestrel, Morpheus, Oracle, Titan, Solstice, Meridian are modelled as the eight structure, regime and risk agents in `AlphaAgentEngine`.

**Risk guards that gate every trade:**
- Per-trade risk cap (`maxRiskPerTradePct`, default 1%)
- Max concurrent positions (default 3)
- Daily realised loss circuit-breaker (default -2%)
- Economic-event blackout window (Oracle)
- Execution cost filter: spread ceiling plus positive net edge after fees and slippage
- Weekend block for autonomous execution
- $1.00 minimum capital floor

## Firebase setup

`app/google-services.json` is committed for project `com-scalper-bot` (number 758979864077) and package `com.scalper.bot`. The Google services Gradle plugin is declared in `build.gradle.kts` with `apply false` and applied in `app/build.gradle.kts`.

Firebase BOM 35.2.0 manages every SDK version:

| Product | Use |
|---|---|
| `firebase-firestore-ktx` | Positions, orders, trade log, watchlist, settings |
| `firebase-auth-ktx` | Per-user scoping of every document |
| `firebase-messaging-ktx` | Push alerts on position open/close and risk halts |
| `firebase-functions-ktx` | Callable backend jobs |
| `firebase-analytics-ktx` | Usage telemetry |

Deploy the backend:

```bash
cd firebase
firebase deploy --only firestore:rules,firestore:indexes,functions,hosting
```

Add `firebase-crashlytics` if you want crash reporting: add the plugin id back to both build files and the SDK line to `app/build.gradle.kts`.

## Firestore data model

```
users/{uid}/positions/{positionId}          OPEN / CLOSED positions
users/{uid}/orders/{orderId}                venue order acknowledgements
users/{uid}/tradeLog/{logId}                realised PnL history
users/{uid}/watchlist/{symbol}              favourite pairs
users/{uid}/settings/bot                    bot + risk configuration
users/{uid}/exchangeCredentials/{venueId}   write-only, secrets never stored here
```

`firestore.rules` is strict: every read and write requires `request.auth.uid == uid`, and `exchangeCredentials` denies all reads. API secrets live only in Android `EncryptedSharedPreferences` (AES256-GCM, key in the Android Keystore).

## Cloudflare Worker

```bash
cd cloudflare
npx wrangler deploy
npx wrangler secret put ALERT_TOKEN
```

Routes:

- `GET /health`
- `GET /v1/tickers?symbols=BTCUSDT,ETHUSDT` - cached 5s at the edge, fans out to Bybit + Bitget
- `GET /v1/candles?symbol=BTCUSDT&interval=1m&limit=200` - oldest-first OHLCV
- `POST /v1/alert` - token-authenticated webhook for Cloud Function alerts

The app reads the Worker base URL from `BuildConfig.CLOUDFLARE_BASE_URL`, set in `gradle.properties` as `scalper.cloudflareBaseUrl` and overridable with `-Pscalper.cloudflareBaseUrl=...`.

## Exchange integration

| Venue | Auth | Notes |
|---|---|---|
| Bybit v5 | HMAC-SHA256 over `timestamp + apiKey + recvWindow + query/body` | Linear perps, testnet toggle |
| Bitget v2 | Base64(HMAC-SHA256) + passphrase header | USDT-M futures |
| MT5 | Bearer token to the local bridge | MT5 has no public REST API; the bridge runs beside the terminal |

**MT5 requires the bridge.** MetaTrader 5 exposes no HTTP API. `mt5-bridge/bridge.py` uses the official MQL5 Python package on the machine hosting the terminal:

```bash
cd mt5-bridge
pip install -r requirements.txt
set BRIDGE_TOKEN=your-shared-secret
python bridge.py
```

## Build

Requirements: JDK 17, Android SDK 35.

```bash
./gradlew :app:testDebugUnitTest    # 30 engine tests
./gradlew :app:assembleDebug        # debug APK
./gradlew :app:assembleRelease      # R8 minified release
```

CI runs all three on every push to `main` via `.github/workflows/android-ci.yml`.

## Safety

Trading leveraged instruments carries substantial risk of loss. Nothing in this repository is financial advice. Validate every strategy on a demo or testnet account before committing capital, and keep the API keys you issue scoped to trade-only with withdrawals disabled.
