# Crypto Assistant — MA Scalper

Android/Kotlin, v0.12.0. Virtual simulation only; no private exchange endpoints or real orders.

- Selectable BTCUSDT, ETHUSDT, SOLUSDT, BNBUSDT and XRPUSDT USD-M: REST warmup of closed M1/M5 candles, separate current Binance public bookTicker and market kline WebSockets.
- EMA 9/21/50, direction, slope, separation, volume and spread filters. One entry per fresh closed M1 bar; M5 confirmation.
- LONG enters at ask and exits at bid; SHORT vice versa. Both entry and exit fees computed using their actual simulated fill prices.
- Initial net stop -0.25%, target +0.35%, activation +0.10%, trailing distance 0.10% of entry notional. Stop never retreats.
- Default balance 100 USDT, margin 10, 5x, assumed fee 0.05% per side. Experimental defaults, not validated profitability.
- New entries opt-in; stopping entries does not stop management while the screen remains active.
- Missing market data blocks new entries; reconnect loads history again. Positions are evaluated against fresh quotes, not fabricated stop fills.

## Build
JDK 17, Android SDK 35, Gradle 8.9. Run gradle :app:testDebugUnitTest :app:assembleDebug.
APK: app/build/outputs/apk/debug/app-debug.apk.

## Current limits
Foreground service with user-visible notification. Local SQLite account and position recovery, five simultaneous symbols, at most one position per symbol, settings and selected symbol saved locally, no depth fills, extra slippage, funding or liquidation model. Reconnect gaps can miss price excursions; a simulated stop does not guarantee its threshold. Device/runtime market connectivity and strategy performance require separate testing.

Next: foreground service, charts and statistics, replay and integration tests.

## Settings
Margin, leverage 1–20, fee assumption, target, initial loss, activation, trailing distance and max spread are editable. Existing positions keep their opening settings. Asset selection changes only the displayed chart; all markets remain active. Closed trade records include the symbol; trades and account state are stored in SQLite.

## Overview v0.3
Native Android candlestick chart of exchange OHLC, current M1 candle, EMA 9/21/50, position entry/TP/SL and current executable quote (midpoint when flat). The live candle is a display-only input; strategy still uses closed bars. Dark account, market and position cards with progress toward the net target, recent trades and session statistics. No fabricated market data. Device layout and feed operation still need runtime testing.

## Multi-market v0.4
Five independent market sessions share a single virtual account and chronological trade history. Each symbol has its own EMA series, quote, freshness checks, reconnection and trailing stop. Global toggle affects new entries only. Reserved margin is deducted from realized balance when calculating free margin; unrealized PnL, maintenance margin and liquidation are not modeled yet. At most five positions, one per symbol. Account, trades and open positions persist in SQLite; live market series remain in memory. Foreground service available.

## SQLite v0.5
The database retains realized balance, complete closed trades (including timestamps), active positions with their original settings and trailing peak/stop, and consumed entry bars. Opening and closing use transactions; trail checkpoints are committed before updating memory. Reserved margin is reconstructed from persisted positions. On restore, existing positions are managed on fresh quotes, new entries require opt-in. Storage errors disable entries and are displayed. No destructive migration, no automatic history deletion. Older v0.4 sessions were memory-only and cannot be recovered. Synchronous database writes and loading full history need device performance testing; backups and on-device SQLite integration tests remain pending.

## Foreground monitoring v0.6
A process-wide trading runtime is owned by a started Android foreground service. The activity only renders and controls the shared runtime; leaving the activity no longer closes feeds. A persistent notification includes pause-entry and stop controls. Stop is refused while positions exist (new entries pause). Explicit stop when flat persists; reopening can start monitoring again. The service uses specialUse type and a partial wake lock while active. A sticky service restart restores the SQLite ledger and starts monitoring with new entries disabled. Force-stop, OS/OEM restrictions, Doze and network gaps can interrupt monitoring. No auto-start after reboot; no claim of uninterrupted execution. Device lifecycle, battery consumption and notification permission behavior require runtime testing. Google Play special-use declaration/review would be required for distribution there.

## UI v0.7
Five fixed bottom navigation destinations: Overview, Market, Trades, History, Settings. Dark navy cards, blue navigation, green/red PnL, real candle/EMA chart and per-symbol sparklines, realized balance chart, outcome donut, per-symbol results, paged closed-trade list. Charts do not fabricate data. Realized drawdown excludes intratrade equity. History shows TP, profitable SL, exactly zero SL and other/negative outcomes. UI uses the existing foreground runtime and SQLite unchanged. The previous chat mockups are visual targets; device screenshots and pixel-level verification have not yet been performed.

## Virtual funding v0.8
Overview includes deposit and withdrawal controls. Withdrawals cannot consume reserved margin. SQLite schema 2 adds a separate cash flow journal through a non-destructive schema 1 migration. Each cash movement and balance update are one transaction. Trading PnL, fees, win rate and profit factor exclude cash movements. The plotted trading-only realized capital removes all cash flows, including from the drawdown baseline; this is not mark-to-market account equity or a cash-flow-adjusted rate of return. History shows funding totals and ten latest funding operations. No real payments or reset of history. SQLite migration and UI need on-device verification; backup/export and restore remain pending.

## Portable backup v0.9
Settings offers Android document export/import of a versioned JSON snapshot (balance, trades, funding, open positions, original settings, trailing state, entry-bar checkpoints and current strategy settings). Import validates symbols, positions and accounting balance, previews counts and requires confirmation. Local monitoring must be stopped and current positions closed. A private atomic pre-restore copy is saved and can be exported separately. Schema 3 stores strategy settings in SQLite, and import replaces records/settings in one transaction. Restored positions resume monitoring with new entries disabled. Backup files are unencrypted; file size limited to 32 MiB. Market history caches, Android permissions and device-specific preferences are not included. Export/restore database work currently runs on the main event thread; large histories need performance tests. Device SAF and migration tests remain pending.

## Trading notifications v0.10
Persistent local event center, opened from the header bell or notification tap. Entry, TP, losing/zero SL, profitable SL, breakeven, trailing and storage-error channels have separate user switches. Trailing alerts are off by default; events are produced when a protected return crosses an additional 0.05 percentage-point bucket. Event journal is recorded regardless of alert switches or Android notification permission. Notifications derive from successful trading state transitions; journal is separate from the trade ledger, not transactionally linked, so a process crash between trade commit and event insertion can miss an event. The event journal and notification preferences are not yet in portable backups. Device notification behavior remains to be verified.

## EMA-Q1 v0.11
New entries require aligned closed M1/M5 EMA 9/21/50, EMA21 slope at least 0.005% per bar on both series, volume >= previous 20 average, directional candle body >=35% of candle range and close on the trend side of EMA9, 10-bar directional efficiency >=40%, 5-bar range >= max(1.5 times assumed costs, half gross target), and distance from EMA9 within twice mean true range (clamped 0.15–0.4%). Fresh quote spread and distance from signal close are checked before opening. Position management unchanged. The current assessment and per-bar audit are shown in Market; audits count eligible evaluated bars with entries enabled and no active position, not every market candle. One row per symbol/minute/version is updated until entry or expiry; journal is local and separate from backup. Thresholds are unvalidated hypotheses, not calibrated probabilities or evidence of improved returns. Existing trades are not tagged by strategy version. Live-data forward tests, comparative backtests and tuning remain pending.

## Virtual execution v0.12
New runtime positions use a fixed adverse slippage of 0.01% per fill on top of bid/ask, configurable assumed taker fee, and estimated isolated maintenance margin of 0.5%. The public markPrice@1s stream supplies mark price, indicative funding rate and next funding time. Funding is estimated from the last fresh pre-boundary rate and first fresh post-boundary mark; missed boundaries are flagged, not backfilled. Mark-based simulated liquidation requires a fresh executable quote; modeled liquidation consumes isolated margin, with the difference from calculated fill PnL recorded separately. A gap SL without fresh mark may exceed margin. No order book depth fills, actual settlement reconciliation, exchange margin tiers or actual liquidation fee model. Funding is accrued in position PnL and realized on close. Existing positions retain legacy model. SQLite schema 4 and optional backup fields preserve old records. This remains a simulation; live-device and migration validation pending.

## Runtime optimization v0.13
Closed-candle EMA values and chart points are cached and invalidated on new candles or gaps; the live chart computes only its tail. Realized trade statistics are refreshed on account/history/funding changes; chart rendering samples at most 600 values while preserving bucket extrema, and drawdown still uses the full series. Only visible radar/trade pages update their rows. REST warmup uses at most three concurrent workers and 20-second call timeout; reconnect delays increase from 2 seconds up to 8 seconds with an open position or 60 seconds otherwise. Quote streams start before REST warmup; missing mark data and candle discontinuities trigger recovery. Notification content changes only when its displayed state changes. Settings show quote and reconnect counters (session only). All valid received executable quotes remain eligible for position management; no intentional quote sampling. Ten per-symbol sockets, synchronous SQLite writes, full in-memory trade history and the service wake lock remain. Battery/CPU savings are not measured; device profiling and long-duration verification are required.
