# Mizan Design System (`DESIGN.md`)

Adapted from the **Binance Dark Terminal** aesthetic (`awesome-design-md/design-md/binance/DESIGN.md`) for Mizan's native Android halal trading terminal (`com.mizan.overlay`).

## 1. Visual Philosophy
- **Deep Obsidian Trading Canvas:** Flat color-block hierarchy on `#0B0E11` with crisp 1dp `#2B3139` hairlines — zero noisy gradients, glassmorphism, or heavy drop shadows.
- **Single Brand Voltage Accent:** Mizan Gold/Yellow (`#FCD535`) carries primary CTAs, active tabs, brand mark, and key highlights with dark `#181A20` ink.
- **Semantic Market Signal Colors:** Trading Up / Rule Pass `#0ECB81` and Trading Down / Rule Fail `#F6465D` are reserved strictly for directional market movement, candlesticks, and strategy pass/fail status.
- **Tabular Financial Precision:** Every price, percentage, indicator readout (`EMA7/14/28`, `RSI14`, `ATR14`, `Vol×`), and trigger target uses monospace/tabular typography so figures align cleanly at a glance.

## 2. Color Tokens
| Token | Hex | Role |
|---|---|---|
| `canvasDark` | `#0B0E11` | Primary screen floor & chart floor |
| `surfaceCard` | `#1E2329` | Elevated cards, search input, bottom nav, chips |
| `surfaceElevated` | `#2B3139` | Nested pills, active chips, 1dp hairline borders |
| `primary` | `#FCD535` | Primary CTA background, active tab highlight, EMA 7 curve |
| `primaryActive` | `#F0B90B` | Pressed CTA, Tier 1 amber glow |
| `onPrimary` | `#181A20` | High-contrast dark ink on yellow CTAs |
| `textPrimary` | `#EAECEF` | Headings, active symbols, primary values |
| `textStrong` | `#FFFFFF` | Hero live price, high-contrast labels |
| `textMutedStrong` | `#929AA5` | Secondary labels, inactive nav items, subtitles |
| `textMuted` | `#707A8A` | Captions, axis ticks, timestamps, hints |
| `tradingUp` | `#0ECB81` | Bullish candles, +%, rule pass ✓, Tier 2 emerald |
| `tradingDown` | `#F6465D` | Bearish candles, -%, rule fail ✗, loss accent |
| `ema14` | `#2DBDB6` | EMA 14 turquoise curve & info accents |
| `ema28` | `#9B8AFB` | EMA 28 structural trend curve |
| `triggerLine` | `#FCD535` | Active price trigger horizontal markers |

## 3. Shape, Spacing & Elevation
- **Spacing Scale:** `4dp`, `8dp`, `12dp`, `16dp`, `20dp`, `24dp`
- **Corner Radius:** `6dp` (compact buttons/badges), `8dp` (search bar, inputs, small cards), `12dp` (main cards, chart container), `999dp` (status pills & watchlist chips)
- **Borders:** 1dp `#2B3139` hairlines on dark cards; accent hairline (`#0ECB81` / `#FCD535` / `#F6465D`) only for active status badges or alert cards.
- **Touch Targets:** Minimum `40dp–44dp` height for primary CTAs, bottom nav items, and list rows.

## 4. Information Architecture (5-Tab Terminal)
1. **Chart (Home):** Top universal search bar (`Materials · Stocks · Crypto`) → `✎ Wishlist` manager chip + horizontal live wishlist chips → live asset price & quick actions (`+ Price Alert`, `★ Watched`, `Head`, `↻`) → interactive Candlestick + EMA 7/14/28 + Trigger Line chart → **Strategy Match %** meter with 6 itemized Mizan rule rows & live indicators.
2. **Calc (3-Variant Trade Calculator):** Single-tab fee-aware spot calculator (default **0.1% Buy + 0.1% Sell = 0.2% round-trip**, editable with presets; shared Entry/Invested/Fees across modes) with a 3-way top switcher: **Target** (Desired Profit `$`/`%` → exact sell price + `UP ≥` alert), **Close P&L** (Close Price + 1-tap asset-locked live fill → exact net profit/loss & payout + direction-aware alert), and **Stop Loss** (`Price` close-impact default + `Max $`/`Max %` exact stop-loss price solver + 1-tap `DOWN ≤` alert).
3. **Alerts:** Multi-asset price trigger builder (`UP ≥ / DOWN ≤ / TOUCH`) + Active & Triggered lists with live distance `%`, Re-arm, and Delete.
4. **Journal:** 100-Trade Validation stats & filterable signal history (`All / Pending / Logged`).
5. **Settings:** Mizan Account Email/Password Sign-In & Cloud Backup (syncing Wishlist, Owner Token, and Finnhub key privately via Supabase Auth RLS), Wishlist Manager, Overlay/Notification permissions, Device Keys, Multi-Asset Floating Overlay toggle, and Test Tier 1/2 Glow.
