# Crypto Assistant — MA Scalper

Android/Kotlin, v0.1.0. Virtual simulation only; no private exchange endpoints or real orders.

- BTCUSDT USD-M: REST warmup of closed M1/M5 candles, separate current Binance public bookTicker and market kline WebSockets.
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
Foreground activity only. In-memory session (no persistence yet), one symbol/one position, fixed settings, no depth fills, extra slippage, funding or liquidation model. Reconnect gaps can miss price excursions; a simulated stop does not guarantee its threshold. Device/runtime market connectivity and strategy performance require separate testing.

Next: persistent ledger and position recovery, foreground service, configurable assets and settings, charts and statistics, replay and integration tests.
