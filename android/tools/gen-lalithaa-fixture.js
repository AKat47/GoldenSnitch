#!/usr/bin/env node
// Builds a LALITHAA-like case (15 Dec 2026): the feed's first 5-minute candle
// misses the 297.70 opening auction print, price sits below VWAP all day and
// spikes above it in the last two candles. Runs the ORIGINAL web-app engine on
// it; the Kotlin tests then check the new official-open and VWAP-persistence
// rules against that baseline.
const fs = require('fs');
const path = require('path');
const vm = require('vm');

const ROOT = path.resolve(__dirname, '..', '..');
const src = fs.readFileSync(path.join(ROOT, 'api', 'intraday-scan.js'), 'utf8');
const ctx = { require: () => ({}), module: { exports: {} }, console, URL, setTimeout };
vm.createContext(ctx);
vm.runInContext(src, ctx);

// A fixed trading day: Tue 2026-12-15, previous session Mon 2026-12-14.
const istEpoch = (y, m, d, mins) => Math.floor((Date.UTC(y, m - 1, d, 0, mins) - 5.5 * 3600e3) / 1000);
const nowMs = istEpoch(2026, 12, 15, 15 * 60 + 30) * 1000;   // scored at the close
const r2 = x => Math.round(x * 100) / 100;

const rows = [];
// Yesterday: drifts from 288 to 290.65
for (let k = 0; k < 75; k++) {
  const c = 288 + (2.65 * k) / 74 + Math.sin(k / 3) * 0.4;
  rows.push([istEpoch(2026, 12, 14, 555 + 5 * k), r2(c - 0.1), r2(c + 0.5), r2(c - 0.6), r2(c), 9000]);
}
// Today: the feed's first candle opens at 296.20 (the real open print was 297.70)
const today = [];
const path_ = [];
for (let k = 0; k < 75; k++) {
  let c;
  if (k < 6) c = 296.2 - k * 1.2;                                          // early sell-off to ~290
  else if (k < 62) c = 290 - (k - 6) * 0.08 + Math.sin(k * 1.3) * 1.1;     // choppy bleed to ~285.5
  else if (k < 73) c = 285.6 + (k - 62) * 0.3 + Math.sin(k * 1.7) * 0.9;   // base, starting to lift
  else c = k === 73 ? 292.4 : 296.5;                                       // last two candles spike
  path_.push(c);
}
for (let k = 0; k < 75; k++) {
  const c = path_[k];
  const o = k === 0 ? 296.2 : path_[k - 1];
  const vol = k < 3 ? 60000 : k >= 73 ? 46000 : 9000 + (k % 5) * 800;
  const wick = k >= 73 ? 0.6 : k < 3 ? 0.2 : 0.9;   // feed’s opening candles top out below 296.5
  today.push([istEpoch(2026, 12, 15, 555 + 5 * k), r2(o), r2(Math.max(o, c) + wick), r2(Math.min(o, c) - wick), r2(c), vol]);
}
rows.push(...today);

const prevClose = 290.65;
const niftyChange = -0.45;
const istDateStr = ctx.istDateStr;
// Freeze "now" for the web code, which reads new Date() for today's date.
const RealDate = Date;
ctx.Date = class extends RealDate { constructor(...a) { if (a.length) super(...a); else super(nowMs); } static now() { return nowMs; } };
vm.runInContext('Date = this.Date', ctx);
const preRows = rows.map(([t, o, h, l, c, v]) => {
  const d = new RealDate(t * 1000);
  return { ts: t, istDate: istDateStr(d), mins: ctx.istMinsOf(d), open: o, high: h, low: l, close: c, volume: v };
});

(async () => {
  const out = await ctx.scanSymbol('LALITHAA', prevClose, 9000 * 75, { niftyChange }, { minPrice: 50, minATRpct: 0.5 }, preRows);
  const OUT = path.join(ROOT, 'android/app/src/test/resources/fixtures/lalithaa_like.json');
  fs.writeFileSync(OUT, JSON.stringify({ nowMs, prevClose, niftyChange, officialOpen: 297.7, rows, expected: out }));
  console.log(out ? `score ${out.score} ${out.signalType} ${out.direction} orb=${out.orbStatus} orbHigh=${out.orbHigh} ` +
    `vwap=${out.vwap} rsi=${out.rsi} vol=${out.volRatio} rs=${out.rs} state=${out.entryState} ltp=${out.ltp}` : 'NO SIGNAL');
})();
