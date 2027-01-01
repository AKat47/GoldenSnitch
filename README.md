# GoldenSnitch

GoldenSnitch is a personal stock scanner and backtester for NSE (India) equities. It runs on
Vercel: static HTML pages plus a set of Node.js serverless functions under `api/`.

It does two things:

- **Golden cross (swing).** Scan NSE stocks for 50-day / 200-day SMA golden and death crosses,
  chart a single stock, backtest golden-cross entries with take-profit and stop-loss exits, and
  sweep TP/SL combinations in an optimizer.
- **Intraday momentum.** Each morning, build a universe of liquid, volatile stocks. During
  market hours, score 5-minute candles on volume, VWAP, relative strength against NIFTY,
  opening-range breakout and EMA trend. It raises browser and WhatsApp alerts for strong
  signals, and can backtest the same rules over the last ~60 days.

Market data comes from **Yahoo Finance** (delayed about 15 minutes). When Angel One
credentials are configured, it comes from the **Angel One SmartAPI** instead. The app only
*reads* market data. It never places orders.

---

## Features

| Page | What it does |
| --- | --- |
| `login.html` | Sign-in form. Calls `/api/login` and stores the signed session token in `localStorage`. |
| `index.html` (Scanner) | Golden/death cross scan over the NSE equity list, single-stock analysis with SMA50/200 chart, Angel One data-source settings, WhatsApp alert settings, daily result cache (localStorage + MongoDB). |
| `rules.html` (Rules) | Toggle golden-cross entry filters (ADX, volume, turnover, penny-stock, relative strength vs NIFTY). Saved in `localStorage` (`gc_rules`). |
| `backtest3.html` (Backtest) | Golden-cross backtest with configurable take-profit / stop-loss exits. |
| `optimize.html` (Optimizer) | Runs many TP/SL combinations in one pass per symbol and ranks them. |
| `intraday.html` (Intraday) | Pre-market universe build, live momentum scan (STRONG / WATCH signals), entry-state tracking, browser notifications and WhatsApp alerts (one per symbol per day). |
| `intraday-rules.html` (Intraday Rules) | Toggle and tune the intraday conditions (VWAP, EMA, ADX, RSI band, volume multiple, time window, gap filter). Saved in `localStorage` (`gc_intraday_rules`). |
| `intraday-backtest.html` (Intraday BT) | Replays the intraday rules over ~60 days of 5-minute candles. |

Every page except `login.html` has an inline auth guard that sends you to the login page when
there is no unexpired token. `auth-fetch.js` attaches the token to every `/api/` call, and the
API functions verify it on the server.

---

## Architecture

```mermaid
flowchart LR
  subgraph Browser["Browser (static pages on Vercel)"]
    L[login.html]
    S["index.html<br/>Golden cross scanner"]
    BT["backtest3.html / optimize.html<br/>rules.html"]
    I["intraday.html<br/>intraday-rules.html<br/>intraday-backtest.html"]
    AF["auth-fetch.js<br/>adds Authorization: Bearer"]
    LS[("localStorage<br/>session token, rules,<br/>cached results, settings")]
  end

  subgraph Vercel["Vercel serverless functions (api/, Node.js, CommonJS)"]
    LOGIN["/api/login"]
    AUTH{{"_auth.js<br/>verify HMAC token"}}
    DATA["/api/data"]
    SCAN["/api/scan"]
    STOCKS["/api/stocks"]
    CACHE["/api/cache"]
    NOTIFY["/api/notify"]
    B3["/api/backtest3<br/>/api/optimize"]
    IU["/api/intraday-universe"]
    IS["/api/intraday-scan"]
    IB["/api/intraday-backtest"]
    ANGEL["_angel.js / _candles.js<br/>TOTP login, JWT cache,<br/>throttled 5-min candles"]
    IND["_indicators.js<br/>SMA, ADX, NIFTY helpers"]
  end

  MDB[("MongoDB<br/>users, scan_cache,<br/>backtest_cache")]
  YF["Yahoo Finance<br/>chart API"]
  NSE["NSE archives<br/>EQUITY_L.csv"]
  AO["Angel One SmartAPI<br/>login + historical candles"]
  TW["Twilio<br/>WhatsApp API"]

  L -->|username + password| LOGIN
  LOGIN --> MDB
  S & BT & I --> AF
  AF --> AUTH
  AUTH --> DATA & SCAN & STOCKS & CACHE & NOTIFY & B3 & IU & IS & IB
  S & BT & I <--> LS

  DATA --> YF
  DATA --> AO
  SCAN --> YF
  STOCKS --> NSE
  CACHE --> MDB
  NOTIFY --> TW
  B3 --> IND --> YF
  IU & IS & IB --> ANGEL --> AO
  IU & IS & IB --> YF
```

### Intraday scan flow

```mermaid
sequenceDiagram
  autonumber
  participant U as intraday.html
  participant API as Vercel functions
  participant AO as Angel One
  participant YF as Yahoo Finance
  participant TW as Twilio

  U->>API: GET /api/stocks (Bearer token)
  API-->>U: NSE EQ list (cached 6h per instance)
  U->>API: POST /api/intraday-universe {symbols, angelKey?, angelClient?}
  opt Angel One configured
    API->>AO: loginByPassword (client code + ANGEL_PASSWORD + TOTP)
    AO-->>API: JWT (cached ~55 min)
  end
  API->>AO: daily candles (or Yahoo fallback)
  API->>YF: daily candles (fallback)
  API-->>U: universe (close > ₹100, 20d turnover > ₹20 Cr, ATR% 1.5-8)
  loop every scan during market hours
    U->>API: POST /api/intraday-scan {symbols, prevCloses, avgDailyVols}
    API->>AO: 5-min candles, 3 req/s, incremental
    API->>YF: 5-min candles (fallback) + NIFTY
    API-->>U: signals (STRONG / WATCH), entry state, targets
    opt new STRONG signal and WhatsApp alerts on
      U->>API: POST /api/notify {message}
      API->>TW: send WhatsApp message to TWILIO_TO
    end
  end
```

The golden cross scan is simpler. `index.html` sends symbols to `/api/scan` in batches.
`/api/scan` fetches about 420 days of Yahoo daily closes per symbol and returns the SMA50/200
state and the last crossover. The page caches the results in `localStorage` and in MongoDB
(`/api/cache`) for the rest of the IST day.

### Authentication

1. `/api/login` checks the username and password against the `users` collection
   (PBKDF2-SHA256, 100k iterations by default). It then returns `body.signature`: an
   HMAC-SHA256 token signed with `AUTH_SECRET` that holds `{ u, r, exp }` and lasts 12 hours.
2. The pages store the token in `localStorage` as `gc_auth`. `auth-fetch.js` sends it as
   `Authorization: Bearer <token>`.
3. Every other function calls `requireAuth()` from `api/_auth.js`. A missing, forged or
   expired token gets `401`, and the page sends you back to the login page. If `AUTH_SECRET`
   is not set, the functions fail closed with `503`.

Admin users are created with `scripts/insert-admin.js` (see below).

---

## Tech stack

- **Runtime:** Node.js serverless functions on Vercel (CommonJS, no framework, no build step).
  They use the built-in `https` and `crypto` modules for every outbound call, including TOTP
  generation.
- **Database:** MongoDB through the official `mongodb` driver (v7). Used for users and the
  daily result caches.
- **Frontend:** plain HTML, CSS and vanilla JavaScript. The single-stock chart is drawn on `<canvas>`.
  Google Fonts is the only external asset.
- **Data providers:** Yahoo Finance chart API, NSE archives (equity list), Angel One SmartAPI
  (optional).
- **Notifications:** Twilio WhatsApp API and the browser Notification API.
- **Tests:** the built-in `node:test` runner. All network and database access is faked.
- **CI:** GitHub Actions on Node 20, 22 and 24.

---

## Repository layout

```
api/
  _angel.js              Angel One helpers: TOTP, login (JWT cached per instance), token map, candle fetch
  _auth.js               Verifies the session token on every protected function
  _candles.js            Throttled (3 req/s), incremental 5-minute candle store for the live scanner
  _indicators.js         SMA, ADX, average volume, NIFTY 3-month return helpers
  login.js               POST: username/password → signed session token
  data.js                GET/POST: ~400 days of daily OHLC for one symbol (Angel One → Yahoo)
  scan.js                POST: golden cross status for up to 100 symbols (Yahoo)
  stocks.js              GET: NSE equity list (EQ series) from NSE archives, cached 6h
  cache.js               GET/POST: today's cached results in MongoDB (3-day TTL)
  notify.js              POST: WhatsApp message via Twilio to TWILIO_TO
  backtest3.js           POST: golden-cross backtest with TP/SL exits
  optimize.js            POST: TP/SL grid sweep (up to 50 × 50 values)
  intraday-universe.js   POST: pre-market liquidity / volatility filter
  intraday-scan.js       POST: live intraday momentum scan
  intraday-backtest.js   POST: intraday strategy backtest
auth-fetch.js            Browser: adds the Bearer token to /api/ calls, handles 401
*.html                   Pages (see Features)
scripts/insert-admin.js  mongosh script to create or update an admin user
test/                    node:test suite (no real network, DB, brokers or Twilio)
vercel.json              Rewrites for /api/*, 60s function timeout, security headers
```

Files in `api/` whose names start with `_` are shared modules. Vercel does not expose them as
endpoints.

---

## Setup and local development

Prerequisites: Node.js 20.19 or later (22 or 24 recommended), npm, and a MongoDB database
(MongoDB Atlas works).

```bash
git clone https://github.com/AKat47/GoldenSnitch.git
cd GoldenSnitch
npm ci
npm test
```

To run the whole app locally, use the Vercel CLI. It serves the static pages and the
functions together:

```bash
npm i -g vercel
vercel link              # once, to link to your Vercel project
vercel env pull .env     # or create .env by hand, see the table below (never commit it)
vercel dev               # http://localhost:3000
```

Create an admin user, with mongosh installed:

```bash
mongosh "$MONGODB_URI" \
  --eval 'const USERNAME="admin", PASSWORD="<a strong password>"' \
  scripts/insert-admin.js
```

The script stores a PBKDF2-SHA256 hash with a random salt. Running it again with the same
username resets that user's password. Don't run it without `--eval`: it would fall back to a
default placeholder password.

### Angel One (optional)

In the Scanner or Intraday page settings, enter your SmartAPI **API key** and **client code**.
They are stored in the browser's `localStorage` and sent in the POST body, never in a URL.
`ANGEL_PASSWORD` and `ANGEL_TOTP_SECRET` stay on the server as environment variables. If the
Angel One login or a fetch fails, the functions fall back to Yahoo Finance and report
`angelError`.

### WhatsApp alerts (optional)

Set the four `TWILIO_*` variables. `/api/notify` always sends to the single `TWILIO_TO` number.
The Twilio fields in the Scanner settings only switch alerts on in the browser; the server
uses the environment variables.

---

## Environment variables

Set these in Vercel → Project → Settings → Environment Variables. **Never commit values.**

| Name | Required | Purpose | Used in |
| --- | --- | --- | --- |
| `AUTH_SECRET` | **Yes** | HMAC key that signs and verifies session tokens. Use a long random string (for example `openssl rand -hex 32`). If it is missing, login fails and every other API returns 503. Changing it signs everyone out. | `api/login.js`, `api/_auth.js` |
| `MONGODB_URI` | **Yes** | MongoDB connection string. | `api/login.js`, `api/cache.js` |
| `MONGODB_DB` | No | Database name for users (default `goldensnitch`). `cache.js` always uses `goldensnitch`. | `api/login.js` |
| `ANGEL_PASSWORD` | For Angel One | Angel One login PIN/password. | `api/data.js`, `api/_angel.js` |
| `ANGEL_TOTP_SECRET` | For Angel One | Base32 TOTP secret for the Angel One account. | `api/data.js`, `api/_angel.js` |
| `TWILIO_ACCOUNT_SID` | For alerts | Twilio account SID. | `api/notify.js` |
| `TWILIO_AUTH_TOKEN` | For alerts | Twilio auth token. | `api/notify.js` |
| `TWILIO_FROM` | For alerts | Sender, for example `whatsapp:+<twilio number>`. | `api/notify.js` |
| `TWILIO_TO` | For alerts | Recipient, for example `whatsapp:+<your number>`. | `api/notify.js` |

---

## Running tests

```bash
npm test          # node --test test/*.test.js
```

The suite uses `node:test` and fakes everything external. `test/helpers.js` blocks real
`https.request` calls, installs a fake `mongodb` module and signs test session tokens. No test
contacts Yahoo, NSE, Angel One, Twilio or a real database, and no test places orders.
`test/auth.test.js` checks that every protected function rejects unauthenticated requests
before it makes any outbound call or database write.

## CI

`.github/workflows/ci.yml` runs `npm ci` and `npm test` on every push and pull request, on
Node 20, 22 and 24.

## Deployment

The app deploys to Vercel from GitHub with no build step. `vercel.json`:

- rewrites `/api/<name>` to `api/<name>.js`
- gives every function a 60-second `maxDuration`
- adds `X-Content-Type-Options`, `X-Frame-Options`, `Referrer-Policy` and
  `Permissions-Policy` headers to every response

The functions run on the Node.js version set in the Vercel project settings. It must be 20.19
or later for the `mongodb` v7 driver; 22.x or 24.x is recommended.

---

## Known limitations

- **Personal, single-tenant app.** Every signed-in user shares the same Angel One account
  (server-side password and TOTP), Twilio sender and recipient, and result caches. Logout only
  clears the browser token; a token stays valid until it expires (12h) or `AUTH_SECRET`
  changes.
- **Yahoo data is delayed** (about 15 minutes) and unofficial, so it can change or be
  rate-limited without notice. NSE archive downloads are sometimes blocked.
- **The golden cross scan (`/api/scan`) is Yahoo-only.** `/api/data` (single-stock view) and
  the intraday functions can use Angel One.
- **In-memory caches are per warm serverless instance.** This covers the NSE list, the Angel
  One JWT, the instrument token map, 5-minute candles and NIFTY. They disappear on cold starts,
  and parallel instances don't share them.
- **The Custom Exit Backtest's MongoDB cache is never written.** `backtest3.html` requests
  cache type `backtest3_<tp>_<sl>`, which `/api/cache` doesn't accept (it allows `''`,
  `backtest` and `backtest2`), so only the `localStorage` copy works.
- **Turnover thresholds differ between the live and backtest paths.** The intraday universe
  filter (`/api/intraday-universe`) requires 20-day average turnover above ₹20 crore. The
  intraday backtest compares against `20e6` (₹2 crore), although its comment says 20 crore, so
  the backtest admits less liquid stocks than the live scanner. This is left unchanged on
  purpose, because changing it changes backtest results.
- **Login has no rate limiting in code.** Add a Vercel Firewall rate-limit rule for
  `/api/login` if the URL is public.
- This is not investment advice, and the app places no orders.
