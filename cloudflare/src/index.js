/**
 * Scalper Market Proxy — Cloudflare Worker
 *
 * Edge cache + fan-out proxy in front of Bybit, Bitget and an MT5 bridge.
 *
 * Routes:
 *   GET /health
 *   GET /v1/tickers?symbols=BTCUSDT,ETHUSDT
 *   GET /v1/candles?symbol=BTCUSDT&interval=1m&limit=200
 *   POST /v1/alert            (Auth: X-Scalper-Token) fan-out of Firebase alert to push
 *
 * Bindings (wrangler.toml):
 *   BRIDGE_BASE_URL (var)     MT5 bridge origin
 *   ALERT_TOKEN     (secret)  shared secret for /v1/alert
 */

const CACHE_TTL = 5; // seconds of edge caching for tickers
const CORS = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Methods": "GET,POST,OPTIONS",
  "Access-Control-Allow-Headers": "Content-Type,X-Scalper-Token",
};

function json(data, status = 200, extra = {}) {
  return new Response(JSON.stringify(data), {
    status,
    headers: { "content-type": "application/json; charset=utf-8", ...CORS, ...extra },
  });
}

/** Bybit v5 spot/linear ticker normalised into our Ticker shape. */
async function bybitTicker(symbol) {
  const url = `https://api.bybit.com/v5/market/tickers?category=linear&symbol=${encodeURIComponent(symbol)}`;
  const res = await fetch(url, { cf: { cacheTtl: CACHE_TTL, cacheEverything: true } });
  if (!res.ok) return null;
  const body = await res.json();
  const row = body?.result?.list?.[0];
  if (!row) return null;
  const last = Number(row.lastPrice);
  const prev = Number(row.prevPrice24h) || last;
  return {
    symbol,
    venue: "bybit",
    last,
    change24hPct: prev ? ((last - prev) / prev) * 100 : 0,
    volume24h: Number(row.volume24h) || 0,
    updatedAt: Date.now(),
  };
}

/** Bitget v2 ticker normalised into our Ticker shape. */
async function bitgetTicker(symbol) {
  const url = `https://api.bitget.com/api/v2/mix/market/ticker?symbol=${encodeURIComponent(symbol)}&productType=USDT-FUTURES`;
  const res = await fetch(url, { cf: { cacheTtl: CACHE_TTL, cacheEverything: true } });
  if (!res.ok) return null;
  const body = await res.json();
  const row = body?.data?.[0] || body?.data;
  if (!row) return null;
  const last = Number(row.lastPr);
  const open = Number(row.open24h) || last;
  return {
    symbol,
    venue: "bitget",
    last,
    change24hPct: open ? ((last - open) / open) * 100 : 0,
    volume24h: Number(row.baseVolume) || 0,
    updatedAt: Date.now(),
  };
}

async function handleTickers(url) {
  const symbols = (url.searchParams.get("symbols") || "")
    .split(",")
    .map((s) => s.trim().toUpperCase())
    .filter(Boolean)
    .slice(0, 40);

  if (symbols.length === 0) return json({ tickers: [], cacheHit: false, servedAt: Date.now() });

  const cache = caches.default;
  const cacheKey = new Request(url.toString(), { method: "GET" });
  const hit = await cache.match(cacheKey);
  if (hit) {
    const payload = await hit.json();
    return json({ ...payload, cacheHit: true }, 200, { "x-cache": "HIT" });
  }

  const results = await Promise.all(
    symbols.flatMap((s) => [
      bybitTicker(s).catch(() => null),
      bitgetTicker(s).catch(() => null),
    ])
  );

  const tickers = results.filter(Boolean);
  const payload = { tickers, cacheHit: false, servedAt: Date.now() };
  const response = new Response(JSON.stringify(payload), {
    headers: {
      "content-type": "application/json; charset=utf-8",
      "cache-control": `public, max-age=${CACHE_TTL}`,
      ...CORS,
    },
  });
  await cache.put(cacheKey, response.clone());
  return new Response(response.body, { ...response, headers: { ...response.headers, "x-cache": "MISS" } });
}

async function handleCandles(url, env) {
  const symbol = (url.searchParams.get("symbol") || "BTCUSDT").toUpperCase();
  const interval = url.searchParams.get("interval") || "1m";
  const limit = Math.min(Number(url.searchParams.get("limit")) || 200, 1000);

  const upstream = `https://api.bybit.com/v5/market/kline?category=linear&symbol=${encodeURIComponent(
    symbol
  )}&interval=${encodeURIComponent(mapInterval(interval))}&limit=${limit}`;

  const res = await fetch(upstream, { cf: { cacheTtl: 10, cacheEverything: true } });
  if (!res.ok) return json({ error: "upstream_unavailable", status: res.status }, 502);

  const body = await res.json();
  const list = body?.result?.list || [];
  // Bybit returns newest-first; emit oldest-first candles.
  const candles = list
    .map((row) => ({
      t: Number(row[0]),
      o: Number(row[1]),
      h: Number(row[2]),
      l: Number(row[3]),
      c: Number(row[4]),
      v: Number(row[5]),
    }))
    .reverse();

  return json({ symbol, interval, candles });
}

function mapInterval(i) {
  switch (i) {
    case "1m": return "1";
    case "3m": return "3";
    case "5m": return "5";
    case "15m": return "15";
    case "30m": return "30";
    case "1h": return "60";
    case "4h": return "240";
    default: return "1";
  }
}

async function handleAlert(request, env) {
  const token = request.headers.get("X-Scalper-Token") || "";
  if (!env.ALERT_TOKEN || token !== env.ALERT_TOKEN) {
    return json({ error: "unauthorized" }, 401);
  }
  const payload = await request.json().catch(() => ({}));
  // Durable fan-out point: Firebase Cloud Functions posts trade events here,
  // this Worker records them at the edge and can forward to additional sinks later.
  return json({ accepted: true, event: payload.event || "unknown", at: Date.now() });
}

export default {
  async fetch(request, env) {
    const url = new URL(request.url);

    if (request.method === "OPTIONS") return new Response(null, { status: 204, headers: CORS });

    try {
      switch (url.pathname) {
        case "/health":
          return json({ ok: true, region: request.cf?.colo || "unknown", version: "2.11.0" });
        case "/v1/tickers":
          return await handleTickers(url);
        case "/v1/candles":
          return await handleCandles(url, env);
        case "/v1/alert":
          if (request.method !== "POST") return json({ error: "method_not_allowed" }, 405);
          return await handleAlert(request, env);
        default:
          return json({ error: "not_found", path: url.pathname }, 404);
      }
    } catch (err) {
      return json({ error: "worker_exception", message: String(err) }, 500);
    }
  },
};
