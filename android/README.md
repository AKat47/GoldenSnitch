# GoldenSnitch for Android

A standalone Android version of the GoldenSnitch scanner. It runs on the phone itself: no server and no login.

- **Intraday:** the momentum scanner v3 from the web app. It builds a universe each day (price above ₹100, 20-day turnover above ₹20 Cr, ATR between 1.5% and 8%). Stocks are scored 0–100 on volume, VWAP, relative strength vs NIFTY, ORB and EMA trend. Each signal moves through the states DETECTED → PULLBACK → TRIGGER. On top of the web app's rules, the app: uses NSE's official open for the opening range and gap (feeds often miss the opening auction print), needs 3 closes on the signal's side of VWAP, shows change vs yesterday's close, skips buys with RSI above 65 (1.9), and stops new signals and alerts at 14:45.
- **Golden cross:** checks every NSE EQ stock for a 50/200-day SMA crossover.
- **Alerts:** sends notifications for STRONG signals (80+), BUY/SELL entry triggers and fresh golden crosses.
- **Auto-scan (on by default):** from 09:00 on weekdays a foreground service builds today's universe, then scans it from Yahoo's 5-minute candles about 40 seconds after every 5-minute mark (09:35 → 14:45), with the app closed. It uses Angel One's live feed instead when live mode is on, and falls back to Yahoo if the Angel One login fails. When the app is opened it also builds the universe before the open and refreshes a golden-cross scan from an earlier session after 16:00. A WorkManager job every ~15 minutes is the backup.
- **Paper trading (1.4):** every BUY/SELL NOW alert that reaches the phone places a simulated order (no broker calls), filled at the Angel One live price or the next candle's open. STRONG alerts are a heads-up only (they placed stop orders before 1.9). At most 5 trades are open at once, holding at most ₹5 lakh of stock between them (both in Settings); an order that doesn't fit is made smaller, or skipped if less than half fits. A fill already past the stop or T2 is skipped, and a fill further from the stop than planned gets fewer shares, so the risk stays as set. Half is booked at T1 and the stop moves to the fill; the rest exits at T2, the stop, or the 15:15 square-off. Fills and exits are replayed from Yahoo's 5-minute candles (`PaperSim`), so a trade settles correctly even if the phone killed the app; P&L is shown after approximate Angel One intraday charges. Sizing: risk per trade (₹500–₹5,000) ÷ stop distance, max ₹2 lakh of stock. Paper tab shows open, waiting, finished and earlier days; pushes on fills, T1, exits and an end-of-day result.
- **Daily check-in:** one notification after the first scan of each trading day (normally 09:35), even when nothing qualifies, with how many stocks were checked and what was found. Toggle in Settings.
- **Scans survive closing the app:** scans you start run in an app-wide job under a progress notification (with Cancel), not in the screen, and every result is saved to disk. The 09:15–09:30 no-trade window no longer overwrites the last scan.

- **Live mode (Angel One):** add your Angel One client code, MPIN, SmartAPI key and TOTP secret in Settings and turn on live mode. From 09:00 on weekdays a foreground service logs in, loads about five days of 5-minute candles per universe stock from SmartAPI, then streams prices over SmartAPI WebSocket 2.0 and builds 5-minute candles on the phone. The scan runs as each candle closes (09:35 → 14:45), so alerts arrive within seconds. After a dropped connection it reloads the missed candles before scanning again. The login details are encrypted with a hardware-backed Android Keystore key, and app backup is off.

Without live mode, intraday data comes from Yahoo Finance (which can be up to 15 minutes delayed). Only finished candles are scored either way. The universe, golden cross and charts use Yahoo daily candles and NSE's `EQUITY_L.csv`; if NSE can't be reached, the app falls back to a bundled list.

Signal levels: a TRIGGER ("BUY/SELL now") starts entry, stop and targets from the current price. Other states keep the web app's stop-order entry beyond the current candle.

## Build

CI builds the app: every push to the `android` branch runs `.github/workflows/android.yml`. The workflow runs the unit tests, builds a signed release APK and force-pushes the result to the `apk-builds` branch. That branch holds `GoldenSnitch.apk`, the build log, test results and screenshots of every screen.

To build locally with Android Studio or the Android SDK installed (JDK 17, Gradle 8.11+):

```
cd android
gradle assembleRelease   # → app/build/outputs/apk/release/app-release.apk
gradle testDebugUnitTest # parity, screenshot and live-data tests
```

## Tests

- `EngineParityTest` runs the Kotlin engines against fixtures produced by the original `api/*.js` code (`node android/tools/gen-fixtures.js`). The outputs must match exactly.
- `ScreenshotTest` renders each screen to `app/build/screenshots/` using Robolectric and Roborazzi.
- `LiveFeedTest` covers the Angel One wire format, TOTP (RFC 6238 vectors), candle building from ticks (including mid-day starts and reconnect repairs) and the 09:00 scheduler.
- `LiveDataTest` runs the real NSE and Yahoo pipeline, checks Angel's scrip master and lists bundled tickers that no longer exist on NSE. It writes `live-report.txt` and `stale-bundled.txt` and never fails the build.

The APK is signed with `app/goldensnitch.keystore` (password `goldensnitch`). The key is kept in the repo so new builds install over old ones. It is fine for sideloading, but don't use it for a Play Store release.
