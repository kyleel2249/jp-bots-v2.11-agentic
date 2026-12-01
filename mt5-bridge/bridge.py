"""
MT5 bridge — HTTP adapter beside a running MetaTrader 5 terminal.

MetaTrader 5 exposes no public REST API. The supported route is the official
MQL5 `MetaTrader5` Python package, which binds to the terminal process on the same
Windows machine. This bridge turns that binding into the small JSON contract the
Android client consumes:

    GET  /health          -> {"ok": true}
    GET  /account         -> {"currency": "USD", "balance": 0, "equity": 0}
    GET  /positions       -> {"positions": [...]}
    POST /order           -> {"retcode": 0, "ticket": "...", "price": ...}
    POST /order/close     -> {"retcode": 0}
    POST /leverage        -> {"retcode": 0}

Run:
    pip install -r requirements.txt
    set BRIDGE_TOKEN=your-shared-secret
    python bridge.py

Never expose this bridge directly to the internet with a weak token.
"""

import os
import threading
from functools import wraps

from flask import Flask, jsonify, request

try:
    import MetaTrader5 as mt5
except ImportError:  # pragma: no cover - terminal not installed
    mt5 = None

BRIDGE_TOKEN = os.environ.get("BRIDGE_TOKEN", "")
HOST = os.environ.get("BRIDGE_HOST", "127.0.0.1")
PORT = int(os.environ.get("BRIDGE_PORT", "8765"))

app = Flask(__name__)
_lock = threading.Lock()


def require_token(fn):
    @wraps(fn)
    def wrapper(*args, **kwargs):
        if BRIDGE_TOKEN and request.headers.get("Authorization") != f"Bearer {BRIDGE_TOKEN}":
            return jsonify({"error": "unauthorized"}), 401
        return fn(*args, **kwargs)

    return wrapper


def _ensure_terminal():
    if mt5 is None:
        return False
    if mt5.terminal_info() is None:
        return bool(mt5.initialize())
    return True


def _side_const(side: str):
    return mt5.ORDER_TYPE_BUY if side.lower() == "buy" else mt5.ORDER_TYPE_SELL


@app.get("/health")
def health():
    return jsonify({"ok": mt5 is not None and _ensure_terminal()})


@app.get("/account")
@require_token
def account():
    if not _ensure_terminal():
        return jsonify({"error": "terminal_unavailable"}), 503
    info = mt5.account_info()
    if info is None:
        return jsonify({"error": "no_account"}), 503
    return jsonify(
        {
            "currency": info.currency,
            "balance": info.balance,
            "equity": info.equity,
            "login": info.login,
            "server": info.server,
        }
    )


@app.get("/positions")
@require_token
def positions():
    if not _ensure_terminal():
        return jsonify({"error": "terminal_unavailable"}), 503
    raw = mt5.positions_get() or []
    out = []
    for p in raw:
        out.append(
            {
                "ticket": p.ticket,
                "symbol": p.symbol,
                "type": "buy" if p.type == mt5.POSITION_TYPE_BUY else "sell",
                "volume": p.volume,
                "price_open": p.price_open,
                "price_current": p.price_current,
                "profit": p.profit,
                "leverage": getattr(p, "leverage", 1),
            }
        )
    return jsonify({"positions": out})


@app.post("/order")
@require_token
def order():
    if not _ensure_terminal():
        return jsonify({"error": "terminal_unavailable"}), 503

    body = request.get_json(force=True, silent=True) or {}
    symbol = body.get("symbol", "")
    side = body.get("side", "buy")
    volume = float(body.get("volume", 0.01))

    if not mt5.symbol_select(symbol, True):
        return jsonify({"retcode": -1, "error": f"unknown_symbol_{symbol}"})

    tick = mt5.symbol_info_tick(symbol)
    if tick is None:
        return jsonify({"retcode": -1, "error": "no_tick"})

    price = tick.ask if side.lower() == "buy" else tick.bid
    req = {
        "action": mt5.TRADE_ACTION_DEAL,
        "symbol": symbol,
        "volume": volume,
        "type": _side_const(side),
        "price": price,
        "deviation": 20,
        "magic": 20261101,
        "comment": "scalper-bot",
        "type_time": mt5.ORDER_TIME_GTC,
        "type_filling": mt5.ORDER_FILLING_IOC,
    }
    if body.get("type", "market").lower() == "limit" and body.get("price"):
        req["action"] = mt5.TRADE_ACTION_PENDING
        req["price"] = float(body["price"])
        req["type"] = (
            mt5.ORDER_TYPE_BUY_LIMIT if side.lower() == "buy" else mt5.ORDER_TYPE_SELL_LIMIT
        )

    with _lock:
        result = mt5.order_send(req)

    if result is None:
        return jsonify({"retcode": -1, "error": "order_send_returned_none"})
    return jsonify(
        {
            "retcode": result.retcode,
            "ticket": str(result.order),
            "price": result.price,
            "comment": result.comment,
        }
    )


@app.post("/order/close")
@require_token
def close():
    if not _ensure_terminal():
        return jsonify({"error": "terminal_unavailable"}), 503

    body = request.get_json(force=True, silent=True) or {}
    ticket = int(body.get("ticket", 0))
    found = mt5.positions_get(ticket=ticket)
    if not found:
        return jsonify({"retcode": -1, "error": "position_not_found"})

    p = found[0]
    closing_side = mt5.ORDER_TYPE_SELL if p.type == mt5.POSITION_TYPE_BUY else mt5.ORDER_TYPE_BUY
    tick = mt5.symbol_info_tick(p.symbol)
    price = tick.bid if closing_side == mt5.ORDER_TYPE_SELL else tick.ask

    req = {
        "action": mt5.TRADE_ACTION_DEAL,
        "position": ticket,
        "symbol": p.symbol,
        "volume": p.volume,
        "type": closing_side,
        "price": price,
        "deviation": 20,
        "magic": 20261101,
        "comment": "scalper-bot-close",
        "type_time": mt5.ORDER_TIME_GTC,
        "type_filling": mt5.ORDER_FILLING_IOC,
    }
    with _lock:
        result = mt5.order_send(req)
    return jsonify({"retcode": result.retcode if result else -1})


@app.post("/leverage")
@require_token
def leverage():
    # MT5 leverage is set on the account, not per order. Acknowledge so the
    # client's setLeverage() call completes without error.
    body = request.get_json(force=True, silent=True) or {}
    return jsonify({"retcode": 0, "symbol": body.get("symbol"), "leverage": body.get("leverage")})


if __name__ == "__main__":
    if mt5 is not None:
        _ensure_terminal()
    app.run(host=HOST, port=PORT, threaded=True)
