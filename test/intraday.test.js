// Intraday indicators, day simulator (intraday-backtest), live scanner scoring
// (intraday-scan) and universe filter (intraday-universe)
const test = require('node:test');
const assert = require('node:assert/strict');
const { mockHttps, mockRes, freshRequire, yahooChart } = require('./helpers');

const bt = freshRequire('api/intraday-backtest.js');
const scan = freshRequire('api/intraday-scan.js');
const universe = freshRequire('api/intraday-universe.js');

const close = (a, b, eps = 1e-9) => Math.abs(a - b) < eps;

// 5-min candles from 09:15 IST. `step(i)` = close-to-close change.
// Default: noisy uptrend (+1, -0.5, …) with rising volume.
const zig = i => (i % 2 ? -0.5 : 1);
function day(n = 75, step = zig) {
  const out = []; let c = 100;
  for (let i = 0; i < n; i++) {
    const m = 555 + i * 5, o = c; c += step(i);
    out.push({
      minsIST: m, time: `${String(Math.floor(m / 60)).padStart(2, '0')}:${String(m % 60).padStart(2, '0')}`,
      open: o, high: Math.max(o, c) + 0.2, low: Math.min(o, c) - 0.2, close: c, volume: 1000 + i * 50,
    });
  }
  return out;
}

// ── Indicators ────────────────────────────────────────────
test('ema seeds with an SMA then applies 2/(n+1) smoothing', () => {
  const out = bt.ema([1, 2, 3, 4, 5], 3);
  assert.deepEqual(out.slice(0, 2), [null, null]);
  assert.equal(out[2], 2);
  assert.equal(out[3], 3);   // 4*0.5 + 2*0.5
  assert.equal(out[4], 4);
  assert.deepEqual(bt.ema([null, null, 5, 5, 5], 2).slice(2), [5, 5, 5]);
});

test('rsi: 100 for pure gains, ~0 for pure losses, 50-ish for balanced moves', () => {
  const up = Array.from({ length: 20 }, (_, i) => i);
  const down = up.map(x => -x);
  assert.equal(bt.rsi(up, 14)[13], null);
  assert.ok(bt.rsi(up, 14)[19] > 99.99);
  assert.ok(bt.rsi(down, 14)[19] < 0.01);
  const flat = Array.from({ length: 30 }, (_, i) => (i % 2 ? 1 : 0));
  assert.ok(Math.abs(bt.rsi(flat, 14)[29] - 50) < 5);
  assert.deepEqual(bt.rsi([1, 2], 14), [null, null]);
});

test('vwap is the cumulative volume-weighted typical price', () => {
  const out = bt.vwapArr([12, 22], [8, 18], [10, 20], [100, 300]);
  assert.equal(out[0], 10);
  assert.equal(out[1], (10 * 100 + 20 * 300) / 400);
  assert.deepEqual(bt.vwapArr([1], [1], [7], [0]), [7]); // zero volume → close
});

test('atr uses Wilder smoothing of true range', () => {
  const h = [11, 12, 13], l = [9, 10, 11], c = [10, 11, 12];
  assert.deepEqual(bt.atr(h, l, c, 2), [null, 2, 2]);
  const gap = bt.atr([11, 21], [9, 19], [10, 20], 2); // TR = max(2, |21-10|, |19-10|) = 11
  assert.equal(gap[1], (2 + 11) / 2);
});

test('scanner and backtest share identical EMA / RSI / VWAP / ATR maths', () => {
  const candles = day(60);
  const h = candles.map(r => r.high), l = candles.map(r => r.low);
  const c = candles.map(r => r.close), v = candles.map(r => r.volume);
  assert.deepEqual(scan.emaCalc(c, 9), bt.ema(c, 9));
  assert.deepEqual(scan.rsiCalc(c, 14), bt.rsi(c, 14));
  assert.deepEqual(scan.vwapCalc(h, l, c, v), bt.vwapArr(h, l, c, v));
  assert.deepEqual(scan.atrCalc(h, l, c, 14), bt.atr(h, l, c, 14));
});

test('daily ATR helpers agree and return null with too little data', () => {
  const rows = Array.from({ length: 20 }, (_, i) => ({ close: 100 + i, high: 103 + i, low: 98 + i }));
  const d = bt.calcDailyATR(rows, 14);
  const u = universe.calcATR(rows.map(r => r.high), rows.map(r => r.low), rows.map(r => r.close), 14);
  assert.ok(close(d, u));
  assert.equal(bt.calcDailyATR(rows.slice(0, 5), 14), null);
  assert.equal(universe.calcATR([1], [1], [1], 14), null);
});

test('adxCalc is strong for a steady trend and starts after 2×period', () => {
  const c = Array.from({ length: 60 }, (_, i) => 100 + i);
  const out = bt.adxCalc(c.map(x => x + 1), c.map(x => x - 1), c, 14);
  assert.equal(out[27], null);
  assert.ok(out[28] > 90);
  assert.ok(out[59] > 90 && out[59] <= 100);
});

test('IST timestamp helpers', () => {
  const ts = Date.UTC(2026, 5, 12, 3, 45) / 1000; // 09:15 IST
  assert.equal(bt.istMins(ts), 555);
  assert.equal(bt.istTimeStr(ts), '09:15');
  assert.equal(bt.istDateStr(Date.UTC(2026, 5, 12, 19, 0) / 1000), '2026-06-13');
});

// ── simulateDay ───────────────────────────────────────────
test('simulateDay: enters on the first qualifying candle and exits at target (2R)', () => {
  const t = bt.simulateDay(day(), null, null, {});
  assert.equal(t.entryTime, '10:20');
  assert.equal(t.exitReason, 'target');
  assert.ok(t.entryPrice > t.sl && t.target > t.entryPrice);
  assert.ok(close(t.target - t.entryPrice, 2 * (t.entryPrice - t.sl), 0.011));
  assert.equal(t.exitPrice, t.target);
  assert.equal(t.pnlPct, +((t.exitPrice - t.entryPrice) / t.entryPrice * 100).toFixed(2));
});

test('simulateDay: stop-loss and VWAP-breach exits', () => {
  const sl = bt.simulateDay(day(75, i => (i === 15 ? -5 : zig(i))), null, null, {});
  assert.equal(sl.exitReason, 'sl');
  assert.equal(sl.exitPrice, sl.sl);
  assert.ok(sl.pnlPct < 0);

  const vw = bt.simulateDay(day(75, i => (i === 14 ? -1.4 : zig(i))), null, null, {});
  assert.equal(vw.exitReason, 'vwap_breach');
  assert.ok(vw.exitPrice > vw.sl);
});

test('simulateDay: gap and opening-volume filters skip the day', () => {
  assert.deepEqual(bt.simulateDay(day(), 95, null, { requireGap: true }), { skipped: 'gap', gapPct: 5.26 });
  assert.equal(bt.simulateDay(day(), 99, null, { requireGap: true }).exitReason, 'target'); // 1% gap is fine
  assert.deepEqual(bt.simulateDay(day(), null, 75 * 1000, {}), { skipped: 'opening_vol' });
  assert.equal(bt.simulateDay([], 100, 1, {}), null);
});

test('simulateDay: strict rule set rejects a weak-volume day', () => {
  const cfg = { requireVWAP: true, requireEMA: true, requireADX: true, requireRSI: true, requireVol: true };
  assert.equal(bt.simulateDay(day(), null, null, cfg), null);
});

test('simulateDay: time window blocks entries outside it', () => {
  const late = bt.simulateDay(day(), null, null, { requireTime: true, timeStart: 11 * 60, timeEnd: 14 * 60 });
  assert.ok(late.entryTime >= '11:00');
  assert.equal(bt.simulateDay(day(), null, null, { requireTime: true, timeStart: 570, timeEnd: 600 }), null);
});

// BUG: with requireTime on, the loop `break`s at the first candle after
// timeEnd even when a trade is open, so target / stop-loss / VWAP exits stop
// being checked and the trade is force-closed at the day's last candle.
// Here price collapses after 10:50 and the trade exits at 15:25 for about −52%
// instead of being stopped out near −1.7%.
test('simulateDay: open trade keeps its stop-loss after the entry window closes', { skip: 'BUG: exits are not checked after timeEnd when requireTime is on' }, () => {
  const t = bt.simulateDay(day(75, i => (i >= 19 ? -1 : zig(i))), null, null, { requireTime: true, timeStart: 570, timeEnd: 630 });
  assert.ok(t.exitPrice >= t.sl, `exit ${t.exitPrice} fell through stop ${t.sl}`);
  assert.notEqual(t.exitTime, '15:25');
});

// ── intraday-backtest handler ─────────────────────────────
test('intraday-backtest handler: empty request returns zero stats', async () => {
  const handler = freshRequire('api/intraday-backtest.js');
  const res = mockRes();
  await handler({ method: 'POST', body: { symbols: [], gapDown: -2, gapUp: 3 } }, res);
  assert.equal(res.body.ok, true);
  assert.equal(res.body.stats.total, 0);
  assert.equal(res.body.dataSource, 'yahoo');
  assert.equal(res.body.cfg.timeStart, 570);
});

// BUG: `parseFloat(body?.gapDown) ?? -2` — parseFloat(undefined) is NaN, not
// null/undefined, so the default never applies. With gapDown/gapUp NaN every
// comparison in simulateDay's gap filter is false, so the (default-on) gap
// filter silently lets every gap through when the client omits these fields.
test('intraday-backtest handler defaults gapDown/gapUp to -2/3', { skip: 'BUG: ?? after parseFloat never falls back (NaN)' }, async () => {
  const handler = freshRequire('api/intraday-backtest.js');
  const res = mockRes();
  await handler({ method: 'POST', body: { symbols: [] } }, res);
  assert.equal(res.body.cfg.gapDown, -2);
  assert.equal(res.body.cfg.gapUp, 3);
});

// ── scanSymbol (live scanner scoring) ─────────────────────
const TODAY = () => new Date(Date.now() + 5.5 * 3600e3).toISOString().slice(0, 10);
function scanRows({ prev = 60, today = 20, dir = 1, lastVol = 5000 } = {}) {
  const out = []; let c = 100; const td = TODAY();
  for (let i = 0; i < prev + today; i++) {
    const isT = i >= prev, k = isT ? i - prev : i, o = c;
    c += dir * zig(i);
    out.push({ istDate: isT ? td : '2000-01-01', mins: 555 + k * 5, open: o,
      high: Math.max(o, c) + 0.2, low: Math.min(o, c) - 0.2, close: c,
      volume: isT && k === today - 1 ? lastVol : 1000 });
  }
  return out;
}
const CFG = { minPrice: 50, minATRpct: 0.5 };

test('scanSymbol: bullish trend with volume surge and ORB breakout scores STRONG BULL', async () => {
  const r = await scan.scanSymbol('X', 100, null, { niftyChange: 0 }, CFG, scanRows());
  assert.equal(r.direction, 'BULL');
  assert.equal(r.score, 100);
  assert.equal(r.signalType, 'STRONG');
  assert.equal(r.orbStatus, 'breakout');
  assert.equal(r.volRatio, 5);
  assert.ok(r.volExceptional);
  assert.ok(r.sl < r.entry && r.entry < r.t1 && r.t1 < r.t2);
  assert.equal(r.rr, 2);
  assert.ok(['DETECTED', 'WAITING_ENTRY', 'TRIGGER'].includes(r.entryState));
});

test('scanSymbol: mirrored downtrend scores STRONG BEAR with targets below entry', async () => {
  const r = await scan.scanSymbol('X', 300, null, { niftyChange: 0 }, CFG, scanRows({ dir: -1 }));
  assert.equal(r.direction, 'BEAR');
  assert.equal(r.orbStatus, 'breakdown');
  assert.ok(r.t2 < r.t1 && r.t1 < r.entry && r.entry < r.sl);
});

test('scanSymbol: hard gates reject weak volume, low price and thin data', async () => {
  assert.equal(await scan.scanSymbol('X', 100, null, null, CFG, scanRows({ lastVol: 1200 })), null);
  assert.equal(await scan.scanSymbol('X', 100, null, null, { minPrice: 500 }, scanRows()), null);
  assert.equal(await scan.scanSymbol('X', 100, null, null, CFG, scanRows({ today: 3 })), null);
  assert.equal(await scan.scanSymbol('X', 100, null, null, CFG, scanRows({ prev: 5, today: 5 })), null);
});

test('scanSymbol: without NIFTY data relative strength is unscored', async () => {
  const r = await scan.scanSymbol('X', 100, null, null, CFG, scanRows());
  assert.equal(r.rs, null);
  assert.equal(r.score, 80);
});

// ── intraday-universe handler ─────────────────────────────
test('intraday-universe handler applies price, turnover and ATR% filters', async t => {
  const T0 = Date.UTC(2026, 0, 1) / 1000;
  const mk = (price, range, vol) => yahooChart(Array.from({ length: 30 }, (_, i) => ({
    ts: T0 + i * 86400, close: price, high: price + range, low: price - range, volume: vol,
  })), { longName: 'Co' });
  mockHttps(t, url => {
    if (url.includes('GOOD.NS'))  return { body: mk(500, 10, 1e6) };   // ATR 4%, 50 Cr
    if (url.includes('PENNY.NS')) return { body: mk(50, 1, 1e8) };
    if (url.includes('THIN.NS'))  return { body: mk(500, 10, 1e4) };   // 0.5 Cr turnover
    if (url.includes('CALM.NS'))  return { body: mk(500, 1, 1e6) };    // ATR 0.4%
  });
  const handler = freshRequire('api/intraday-universe.js');
  const res = mockRes();
  await handler({ method: 'POST', body: { symbols: ['GOOD', 'PENNY', 'THIN', 'CALM'] } }, res);
  assert.equal(res.body.ok, true);
  assert.deepEqual(res.body.universe, [{
    ticker: 'GOOD', name: 'Co', prevClose: 500, atrPct: 4, atrAbs: 20, avgTurnoverCr: 50, avgDailyVol: 1e6,
  }]);
  assert.equal(res.body.dataSource, 'yahoo');
});
