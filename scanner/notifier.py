"""4-channel Mizan alert dispatcher: Telegram, ntfy.sh, Gmail SMTP, optional WhatsApp."""

from __future__ import annotations

import html
import smtplib
import urllib.parse
from email.message import EmailMessage
from typing import Any

import requests

from scanner.config import Settings


def _fmt(val: Any) -> str:
    if val is None:
        return "—"
    v = float(val)
    return f"{v:,.2f}" if abs(v) >= 10 else f"{v:.4f}"


def format_plain_message(signal: dict[str, Any], is_test: bool = False) -> str:
    tier = int(signal["tier"])
    prefix = "[TEST] " if is_test else ""
    headline = (
        f"{prefix}⚡ MIZAN TIER 2 CONFIRMED: {signal['symbol']}"
        if tier == 2
        else f"{prefix}👀 MIZAN TIER 1 FORMING: {signal['symbol']}"
    )
    lines = [
        headline,
        f"Halal Gate: PASS ({signal['shariah_status']})",
        f"Why: {signal['reason_summary']}",
        f"Entry: ${_fmt(signal['entry_price'])} | SL: ${_fmt(signal.get('stop_loss'))} | 2R TP: ${_fmt(signal.get('tp_2r'))}",
        f"Size (1% risk): qty {_fmt(signal.get('position_qty'))} (risk ${_fmt(signal.get('risk_usd'))})",
        f"Stats: RSI {signal['rsi14']} | ATR {_fmt(signal['atr14'])} | Vol {signal['volume_ratio']}x | Data: {signal['provider_used']}",
    ]
    return "\n".join(lines)


def send_telegram(settings: Settings, signal: dict[str, Any], is_test: bool = False) -> str:
    if not settings.telegram_bot_token or not settings.telegram_chat_id:
        return "skipped (not configured)"
    tier = int(signal["tier"])
    prefix = "<b>[TEST]</b> " if is_test else ""
    title = (
        f"{prefix}⚡ <b>MIZAN TIER 2 CONFIRMED — {html.escape(signal['symbol'])}</b>"
        if tier == 2
        else f"{prefix}👀 <b>MIZAN TIER 1 FORMING — {html.escape(signal['symbol'])}</b>"
    )
    body = "\n".join(
        [
            title,
            f"🕌 <b>Halal:</b> PASS (<code>{html.escape(str(signal['shariah_status']))}</code>)",
            f"📋 <b>Why:</b> {html.escape(str(signal['reason_summary']))}",
            f"🎯 <b>Entry:</b> ${_fmt(signal['entry_price'])} | <b>SL:</b> ${_fmt(signal.get('stop_loss'))} | <b>2R TP:</b> ${_fmt(signal.get('tp_2r'))}",
            f"⚖️ <b>1% Risk Size:</b> qty <code>{_fmt(signal.get('position_qty'))}</code> (${_fmt(signal.get('risk_usd'))})",
            f"📊 <b>RSI:</b> {signal['rsi14']} | <b>ATR:</b> {_fmt(signal['atr14'])} | <b>Vol:</b> {signal['volume_ratio']}x | <b>Feed:</b> {html.escape(str(signal['provider_used']))}",
        ]
    )
    try:
        resp = requests.post(
            f"https://api.telegram.org/bot{settings.telegram_bot_token}/sendMessage",
            json={"chat_id": settings.telegram_chat_id, "text": body, "parse_mode": "HTML"},
            timeout=15,
        )
    except requests.RequestException as exc:
        raise RuntimeError(f"Telegram request failed ({type(exc).__name__})") from None
    if not resp.ok:
        try:
            desc = resp.json().get("description", "bad request")
        except Exception:
            desc = f"HTTP {resp.status_code}"
        raise RuntimeError(f"Telegram HTTP {resp.status_code}: {desc}")
    return "sent"


def send_ntfy(settings: Settings, signal: dict[str, Any], is_test: bool = False) -> str:
    if not settings.ntfy_topic:
        return "skipped (not configured)"
    tier = int(signal["tier"])
    prefix = "[TEST] " if is_test else ""
    title = (
        f"{prefix}MIZAN BUY SIGNAL: {signal['symbol']}"
        if tier == 2
        else f"{prefix}MIZAN BREAKOUT: {signal['symbol']}"
    )
    try:
        resp = requests.post(
            f"https://ntfy.sh/{urllib.parse.quote(settings.ntfy_topic, safe='')}",
            data=format_plain_message(signal, is_test=is_test).encode("utf-8"),
            headers={
                "Title": title,
                "Priority": "urgent" if tier == 2 else "default",
                "Tags": "zap,chart_with_upwards_trend" if tier == 2 else "eyes,chart_with_upwards_trend",
            },
            timeout=15,
        )
    except requests.RequestException as exc:
        raise RuntimeError(f"ntfy request failed ({type(exc).__name__})") from None
    if not resp.ok:
        raise RuntimeError(f"ntfy HTTP {resp.status_code}")
    return "sent"


def send_email(settings: Settings, signal: dict[str, Any], is_test: bool = False) -> str:
    if not (settings.email_from and settings.email_to and settings.gmail_app_password):
        return "skipped (not configured)"
    tier = int(signal["tier"])
    prefix = "[TEST] " if is_test else ""
    msg = EmailMessage()
    msg["From"] = settings.email_from
    msg["To"] = settings.email_to
    msg["Subject"] = (
        f"{prefix}Mizan Tier {tier} Signal: {signal['symbol']} (${_fmt(signal['entry_price'])})"
    )
    msg.set_content(format_plain_message(signal, is_test=is_test))
    with smtplib.SMTP("smtp.gmail.com", 587, timeout=20) as smtp:
        smtp.ehlo()
        smtp.starttls()
        smtp.login(settings.email_from, settings.gmail_app_password)
        smtp.send_message(msg)
    return "sent"


def send_whatsapp(settings: Settings, signal: dict[str, Any], is_test: bool = False) -> str:
    if int(signal["tier"]) != 2:
        return "skipped (tier 1)"
    if not (settings.whatsapp_phone and settings.whatsapp_api_key):
        return "skipped (not configured)"
    try:
        resp = requests.get(
            "https://api.callmebot.com/whatsapp.php",
            params={
                "phone": settings.whatsapp_phone,
                "text": format_plain_message(signal, is_test=is_test),
                "apikey": settings.whatsapp_api_key,
            },
            timeout=15,
        )
    except requests.RequestException as exc:
        raise RuntimeError(f"WhatsApp request failed ({type(exc).__name__})") from None
    if not resp.ok:
        raise RuntimeError(f"WhatsApp HTTP {resp.status_code}")
    return "sent"


def dispatch_alerts(settings: Settings, signal: dict[str, Any], is_test: bool = False) -> dict[str, str]:
    results: dict[str, str] = {}
    channels = [
        ("telegram", send_telegram),
        ("ntfy", send_ntfy),
        ("email", send_email),
        ("whatsapp", send_whatsapp),
    ]
    for name, fn in channels:
        try:
            results[name] = fn(settings, signal, is_test=is_test)
        except Exception as exc:
            results[name] = f"error: {exc}"
    return results


def _format_price_trigger_plain(trigger: dict[str, Any], current_price: float) -> str:
    direction = str(trigger.get("direction", "TOUCH")).upper()
    verb = {"UP": "rose to/above", "DOWN": "dropped to/below", "TOUCH": "touched"}.get(direction, "reached")
    label = trigger.get("label") or trigger.get("symbol")
    note = str(trigger.get("note") or "").strip()
    lines = [
        f"🔔 MIZAN PRICE ALERT: {label} ({trigger['symbol']})",
        f"Condition: {direction} — price {verb} ${_fmt(trigger['target_price'])}",
        f"Live Price: ${_fmt(current_price)} | Type: {trigger.get('asset_type', 'stock').upper()}",
    ]
    if note:
        lines.append(f"Note: {note}")
    return "\n".join(lines)


def dispatch_price_trigger_alerts(
    settings: Settings,
    trigger: dict[str, Any],
    current_price: float,
    skip_channels: set[str] | None = None,
) -> dict[str, str]:
    """Dispatches a crossed user price trigger to configured Telegram, ntfy, and Gmail channels."""
    results: dict[str, str] = {}
    already_sent = skip_channels or set()
    plain = _format_price_trigger_plain(trigger, current_price)
    label = str(trigger.get("label") or trigger["symbol"])
    direction = str(trigger.get("direction", "TOUCH")).upper()
    target_str = _fmt(trigger["target_price"])
    current_str = _fmt(current_price)

    if "telegram" in already_sent:
        results["telegram"] = "already_sent"
    elif settings.telegram_bot_token and settings.telegram_chat_id:
        try:
            note = str(trigger.get("note") or "").strip()
            lines = [
                f"🔔 <b>MIZAN PRICE ALERT — {html.escape(label)}</b> (<code>{html.escape(str(trigger['symbol']))}</code>)",
                f"🎯 <b>Trigger:</b> {html.escape(direction)} <code>${target_str}</code>",
                f"💵 <b>Live Price:</b> <code>${current_str}</code>",
            ]
            if note:
                lines.append(f"📝 <b>Note:</b> {html.escape(note)}")
            resp = requests.post(
                f"https://api.telegram.org/bot{settings.telegram_bot_token}/sendMessage",
                json={"chat_id": settings.telegram_chat_id, "text": "\n".join(lines), "parse_mode": "HTML"},
                timeout=15,
            )
            results["telegram"] = "sent" if resp.ok else f"error: HTTP {resp.status_code}"
        except Exception as exc:
            results["telegram"] = f"error: {type(exc).__name__}"
    else:
        results["telegram"] = "skipped (not configured)"

    if "ntfy" in already_sent:
        results["ntfy"] = "already_sent"
    elif settings.ntfy_topic:
        try:
            resp = requests.post(
                f"https://ntfy.sh/{urllib.parse.quote(settings.ntfy_topic, safe='')}",
                data=plain.encode("utf-8"),
                headers={
                    "Title": f"MIZAN ALERT: {label} {direction} ${target_str}",
                    "Priority": "high",
                    "Tags": "bell,chart_with_upwards_trend",
                },
                timeout=15,
            )
            results["ntfy"] = "sent" if resp.ok else f"error: HTTP {resp.status_code}"
        except Exception as exc:
            results["ntfy"] = f"error: {type(exc).__name__}"
    else:
        results["ntfy"] = "skipped (not configured)"

    if "email" in already_sent:
        results["email"] = "already_sent"
    elif settings.email_from and settings.email_to and settings.gmail_app_password:
        try:
            msg = EmailMessage()
            msg["From"] = settings.email_from
            msg["To"] = settings.email_to
            msg["Subject"] = f"Mizan Price Alert: {label} {direction} ${target_str} (now ${current_str})"
            msg.set_content(plain)
            with smtplib.SMTP("smtp.gmail.com", 587, timeout=20) as smtp:
                smtp.ehlo()
                smtp.starttls()
                smtp.login(settings.email_from, settings.gmail_app_password)
                smtp.send_message(msg)
            results["email"] = "sent"
        except Exception as exc:
            results["email"] = f"error: {type(exc).__name__}"
    else:
        results["email"] = "skipped (not configured)"

    return results
