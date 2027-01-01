// Golden-cross scanner, TP/SL backtest (backtest3) and parameter sweep (optimize)
const test = require('node:test');
const assert = require('node:assert/strict');
const { mockHttps, mockRes, freshRequire, yahooChart, goldenCrossCloses, authed } = require('./helpers');

const DAY = 86400;
const T0 = Date.UTC(2022, 0, 3) / 1000;

// Closes up to and including the golden cross, followed by a custom path
function crossThen(path) {
  const { findLastGoldenCross } = freshRequire('api/backtest3.js');
  const base = goldenCrossCloses();
  const idx = findLastGoldenCross(base);
  return { closes: [...base.slice(0, idx + 1), ...path], crossIdx: idx, entry: base[idx] };
}

function toRows(closes, spread = 1, volume = 1000) {
  return closes.map((c, i) => ({ ts: T0 + i * DAY, close: c, high: c + spread, low: c - spread, volume, date: new Date((T0 + i * DAY) * 1000).toISOString().slice(0, 10) }));
}

test('findLastGoldenCross: -1 for short or never-crossing series, index otherwise', () => {
  for (const mod of ['api/backtest3.js', 'api/optimize.js']) {
    const { findLastGoldenCross } = freshRequire(mod);
    assert.equal(findLastGoldenCross(Array(200).fill(100)), -1);
    assert.equal(findLastGoldenCross(Array.from({ length: 300 }, (_, i) => 500 - i)), -1);
    const closes = goldenCrossCloses();
    const idx = findLastGoldenCross(closes);
    assert.ok(idx > 220 && idx < closes.length);
  }
});

test('scan.analyseSymbol reports golden status, last cross and spread', t => {
  t.mock.timers.enable({ apis: ['Date'], now: Date.UTC(2023, 0, 1) });
  const { analyseSymbol, sma } = freshRequire('api/scan.js');
  assert.deepEqual(sma([2, 4, 6], 2), [null, 3, 5]);
  assert.equal(analyseSymbol(Array(200).fill(1), []), null);

  const closes = goldenCrossCloses();
  const dates = closes.map((_, i) => new Date((T0 + i * DAY) * 1000).toISOString().slice(0, 10));
  const r = analyseSymbol(closes, dates);
  assert.equal(r.isGolden, true);
  assert.equal(r.lastCross.type, 'golden');
  assert.equal(r.lastCross.date, dates[r.lastCross.i]);
  assert.equal(r.ltp, 400);
  assert.ok(r.cur50 > r.cur200);
  assert.equal(r.spread, +(((r.cur50 - r.cur200) / r.cur200) * 100).toFixed(2));
  assert.equal(r.pctSince, +((400 - r.lastCross.price) / r.lastCross.price * 100).toFixed(2));
});

test('scan.analyseSymbol detects a death cross', () => {
  const { analyseSymbol } = freshRequire('api/scan.js');
  const up = goldenCrossCloses();
  const closes = [...up, ...Array.from({ length: 150 }, (_, i) => 400 - i * 2.5)];
  const dates = closes.map((_, i) => `d${i}`);
  const r = analyseSymbol(closes, dates);
  assert.equal(r.isGolden, false);
  assert.equal(r.lastCross.type, 'death');
});

test('optimize.runCombos resolves TP, SL and open outcomes per combo', () => {
  const { runCombos } = freshRequire('api/optimize.js');
  const rows = [100, 103, 96, 112, 108].map((c, i) => ({ close: c, high: c + 1, low: c - 1 }));
  const out = runCombos(rows, 0, [5, 50], [3]);
  // tp5: day1 high 104 < 105; low 102 > 97. day2 low 95 <= 97 → SL
  assert.deepEqual(out.tp5_sl3, { exitType: 'sl', daysToExit: 2, pnlPct: -3 });
  assert.deepEqual(out.tp50_sl3, { exitType: 'sl', daysToExit: 2, pnlPct: -3 });
  const out2 = runCombos(rows, 0, [3, 50], [10, 20]);
  assert.deepEqual(out2.tp3_sl10, { exitType: 'tp', daysToExit: 1, pnlPct: 3 });
  assert.deepEqual(out2.tp50_sl20, { exitType: 'open', daysToExit: null, pnlPct: 8 }); // last close 108
});

test('optimize.mergeInto + finalise aggregate win rate, avg return and days', () => {
  const { mergeInto, finalise } = freshRequire('api/optimize.js');
  const totals = {};
  mergeInto(totals, { tp10_sl5: { exitType: 'tp', daysToExit: 10, pnlPct: 10 } }, [10], [5]);
  mergeInto(totals, { tp10_sl5: { exitType: 'sl', daysToExit: 4, pnlPct: -5 } }, [10], [5]);
  mergeInto(totals, { tp10_sl5: { exitType: 'open', daysToExit: null, pnlPct: 1.5 } }, [10], [5]);
  assert.deepEqual(finalise(totals), { tp10_sl5: {
    tp: 10, sl: 5, trades: 3, hits: 1, misses: 1, open: 1,
    winRate: 50, avgReturn: 2.17, avgDays: 7,
  } });
  assert.deepEqual(finalise({ k: { tp: 1, sl: 1, trades: 0, hits: 0, misses: 0, open: 0, totalPnl: 0, totalDays: 0, closedCount: 0 } }).k,
    { tp: 1, sl: 1, trades: 0, hits: 0, misses: 0, open: 0, winRate: 0, avgReturn: 0, avgDays: null });
});

test('backtest3.backtestSymbol: take-profit hit after the golden cross', async t => {
  const { entry } = crossThen([]);
  const path = Array.from({ length: 30 }, (_, i) => entry * (1 + 0.01 * (i + 1))); // +1%/day
  const { closes: series } = crossThen(path);
  const rows = toRows(series, 0.01);
  mockHttps(t, url => url.includes('query1.finance.yahoo.com') && { body: yahooChart(rows, { longName: 'Test Co' }) });
  const { backtestSymbol } = freshRequire('api/backtest3.js');
  const r = await backtestSymbol('TEST', 10, 5, {}, null);
  assert.equal(r.symbol, 'TEST');
  assert.equal(r.name, 'Test Co');
  assert.equal(r.exitType, 'tp');
  assert.equal(r.pnlPct, 10);
  assert.equal(r.daysToExit, 10);
  assert.equal(r.entryPrice, +entry.toFixed(2));
  assert.equal(r.exitPrice, +(entry * 1.1).toFixed(2));
  assert.equal(r.currentPrice, null);
});

test('backtest3.backtestSymbol: stop-loss hit, open trade, and entry-rule filters', async t => {
  const { entry } = crossThen([]);
  const { backtestSymbol } = freshRequire('api/backtest3.js');
  let rows;
  mockHttps(t, url => url.includes('query1.finance.yahoo.com') && { body: yahooChart(rows) });

  rows = toRows(crossThen(Array.from({ length: 10 }, (_, i) => entry * (1 - 0.01 * (i + 1)))).closes, 0.01);
  const sl = await backtestSymbol('S', 10, 5, {}, null);
  assert.equal(sl.exitType, 'sl');
  assert.equal(sl.pnlPct, -5);
  assert.equal(sl.daysToExit, 5);

  rows = toRows(crossThen([entry * 1.02, entry * 1.03]).closes, 0.01);
  const open = await backtestSymbol('O', 10, 5, {}, null);
  assert.equal(open.exitType, 'open');
  assert.equal(open.pnlPct, 3);
  assert.equal(open.currentPrice, +(entry * 1.03).toFixed(2));

  // Penny filter: entry ≈ 254 < minClose 1000 → rejected
  assert.equal(await backtestSymbol('O', 10, 5, { skipPenny: true, minClose: 1000 }, null), null);
  // Traded-value filter: 254 * 1000 shares ≪ 10 Cr
  assert.equal(await backtestSymbol('O', 10, 5, { requireTV: true, tvMinCr: 10 }, null), null);
  // Volume filter: flat volume never exceeds 1.5× average
  assert.equal(await backtestSymbol('O', 10, 5, { requireVolume: true, volumeMult: 1.5 }, null), null);
  // ADX filter: impossible threshold
  assert.equal(await backtestSymbol('O', 10, 5, { requireADX: true, adxMin: 101 }, null), null);
});

test('backtest3 handler: summary over symbols, failures skipped', async t => {
  const { entry } = crossThen([]);
  const hitRows = toRows(crossThen(Array.from({ length: 15 }, (_, i) => entry * (1 + 0.01 * (i + 1)))).closes, 0.01);
  const slRows  = toRows(crossThen(Array.from({ length: 15 }, (_, i) => entry * (1 - 0.01 * (i + 1)))).closes, 0.01);
  mockHttps(t, url => {
    if (url.includes('HIT.NS')) return { body: yahooChart(hitRows) };
    if (url.includes('MISS.NS')) return { body: yahooChart(slRows) };
    if (url.includes('BAD.NS')) return { body: 'not json' };
  });
  const handler = freshRequire('api/backtest3.js');
  const res = mockRes();
  await handler(authed({ method: 'POST', body: JSON.stringify({ symbols: ['HIT', 'MISS', 'BAD'], tp: 10, sl: 5 }) }), res);
  assert.equal(res.statusCode, 200);
  assert.equal(res.body.ok, true);
  assert.deepEqual(res.body.summary, { total: 2, hits: 1, misses: 1, open: 0, hitRate: 50, avgDays: 7.5, avgPnlPct: 2.5 });
});

test('backtest3 handler clamps tp/sl and answers preflight without wildcard CORS', async () => {
  const handler = freshRequire('api/backtest3.js');
  const pre = mockRes();
  await handler({ method: 'OPTIONS' }, pre);
  assert.equal(pre.statusCode, 200);
  assert.equal(pre.headers['access-control-allow-origin'], undefined);
  const res = mockRes();
  await handler(authed({ method: 'POST', body: { symbols: [], tp: 999, sl: 0.1 } }), res);
  assert.equal(res.body.tp, 200);
  assert.equal(res.body.sl, 1);
  assert.equal(res.body.summary.total, 0);
});

test('optimize handler sweeps combos across symbols', async t => {
  const { entry } = crossThen([]);
  const rows = toRows(crossThen(Array.from({ length: 15 }, (_, i) => entry * (1 + 0.01 * (i + 1)))).closes, 0.01);
  mockHttps(t, url => url.includes('.NS') && { body: yahooChart(rows) });
  const handler = freshRequire('api/optimize.js');
  const res = mockRes();
  await handler(authed({ method: 'POST', body: { symbols: ['A', 'B'], tpValues: [5, 50, -1], slValues: [3] } }), res);
  assert.equal(res.body.ok, true);
  assert.equal(res.body.processed, 2);
  assert.deepEqual(res.body.tpValues, [5, 50]);
  assert.equal(res.body.combos.tp5_sl3.hits, 2);
  assert.equal(res.body.combos.tp5_sl3.winRate, 100);
  assert.equal(res.body.combos.tp50_sl3.open, 2);
});

test('scan handler analyses each symbol via Yahoo and skips short histories', async t => {
  const closes = goldenCrossCloses();
  mockHttps(t, url => {
    if (url.includes('GOOD.NS')) return { body: yahooChart(toRows(closes), { shortName: 'Good Ltd' }) };
    if (url.includes('SHORT.NS')) return { body: yahooChart(toRows(closes.slice(0, 100))) };
  });
  const handler = freshRequire('api/scan.js');
  const res = mockRes();
  await handler(authed({ method: 'POST', body: { symbols: ['GOOD', 'SHORT'] } }), res);
  assert.equal(res.body.ok, true);
  assert.deepEqual(Object.keys(res.body.results), ['GOOD']);
  assert.equal(res.body.results.GOOD.name, 'Good Ltd');
  assert.equal(res.body.results.GOOD.isGolden, true);
});
