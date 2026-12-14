#!/usr/bin/env node
// Generates parity fixtures for the Android unit tests by running the ORIGINAL
// web-app scanner code (api/*.js at the repo root) on synthetic candles.
// The Kotlin port must reproduce every output exactly.
//
//   node android/tools/gen-fixtures.js
//
// Writes android/app/src/test/resources/fixtures/{golden,universe,intraday}.json

const fs = require('fs');
const path = require('path');
const vm = require('vm');

const ROOT = path.resolve(__dirname, '..', '..');
const OUT = path.join(ROOT, 'android/app/src/test/resources/fixtures');
fs.mkdirSync(OUT, { recursive: true });

// Load a web-app API file into a sandbox with network modules stubbed out.
function load(file) {
  const src = fs.readFileSync(path.join(ROOT, 'api', file), 'utf8');
  const sandbox = {
    require: () => ({}),
    module: { exports: {} },
    console,
    URL,
    setTimeout,
  };
  vm.createContext(sandbox);
  vm.runInContext(src, sandbox, { filename: file });
  return sandbox;
}

// Deterministic PRNG (mulberry32) + normal draws.
let seed = 20261214;
function rand() {
  seed |= 0; seed = (seed + 0x6D2B79F5) | 0;
  let t = Math.imul(seed ^ (seed >>> 15), 1 | seed);
  t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t;
  return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
}
function gauss() {
  const u = Math.max(rand(), 1e-12), v = rand();
  return Math.sqrt(-2 * Math.log(u)) * Math.cos(2 * Math.PI * v);
}
const r2 = x => Math.round(x * 100) / 100;
const pick = arr => arr[Math.floor(rand() * arr.length)];

// ── Golden cross ───────────────────────────────────────────
function genGolden() {
  const ctx = load('scan.js');
  const cases = [];
  const nowMs = Date.now();
  for (let c = 0; c < 70; c++) {
    const len = 180 + Math.floor(rand() * 260);     // some < 201 → null
    let p = 50 + rand() * 2000;
    // piecewise drift so crosses actually happen
    const closes = [];
    let drift = (rand() - 0.5) * 0.004;
    for (let i = 0; i < len; i++) {
      if (rand() < 0.012) drift = (rand() - 0.5) * 0.006;
      p = p * (1 + drift + gauss() * 0.015);
      closes.push(r2(Math.max(p, 1)));
    }
    // consecutive weekdays ending today
    const dates = [];
    const d = new Date(Date.UTC(new Date().getUTCFullYear(), new Date().getUTCMonth(), new Date().getUTCDate()));
    while (dates.length < len) {
      const dow = d.getUTCDay();
      if (dow !== 0 && dow !== 6) dates.unshift(d.toISOString().split('T')[0]);
      d.setUTCDate(d.getUTCDate() - 1);
    }
    const out = ctx.analyseSymbol(closes, dates);
    cases.push({
      closes, dates,
      expected: out ? {
        isGolden: out.isGolden, cur50: out.cur50, cur200: out.cur200, spread: out.spread,
        lastCross: out.lastCross ? { date: out.lastCross.date, type: out.lastCross.type, price: out.lastCross.price } : null,
        daysSince: out.daysSince, pctSince: out.pctSince, ltp: out.ltp,
      } : null,
    });
  }
  return { nowMs, cases };
}

// ── Intraday universe ──────────────────────────────────────
async function genUniverse() {
  const ctx = load('intraday-universe.js');
  const cases = [];
  for (let c = 0; c < 90; c++) {
    const len = 15 + Math.floor(rand() * 50);
    let p = pick([40, 90, 120, 300, 800, 2500]) * (0.8 + rand() * 0.4);
    const vol = Math.pow(10, 4 + rand() * 3);
    const sigma = 0.005 + rand() * 0.05;
    const rows = [];
    for (let i = 0; i < len; i++) {
      const o = p;
      const cl = o * (1 + gauss() * sigma);
      const h = Math.max(o, cl) * (1 + Math.abs(gauss()) * sigma * 0.5);
      const l = Math.min(o, cl) * (1 - Math.abs(gauss()) * sigma * 0.5);
      p = cl;
      rows.push({ close: r2(cl), high: r2(h), low: r2(l), volume: Math.round(vol * (0.5 + rand())) });
    }
    ctx.fetchDailyRows = async () => ({ rows, name: 'STK' + c, source: 'yahoo' });
    const out = await ctx.filterSymbol('STK' + c, null, null);
    cases.push({ rows: rows.map(r => [r.high, r.low, r.close, r.volume]), expected: out });
  }
  return { cases };
}

// ── Intraday momentum scan ─────────────────────────────────
async function genIntraday() {
  const ctx = load('intraday-scan.js');
  const istDateStr = ctx.istDateStr;
  const now = new Date();
  const nowMs = now.getTime();
  const today = istDateStr(now);
  const [Y, M, D] = today.split('-').map(Number);
  // epoch seconds for an IST wall-clock time on a given IST date
  const istEpoch = (y, m, d, mins) => Math.floor((Date.UTC(y, m - 1, d, 0, mins) - 5.5 * 3600e3) / 1000);
  const yd = new Date(Date.UTC(Y, M - 1, D) - 86400e3);
  const [y2, m2, d2] = [yd.getUTCFullYear(), yd.getUTCMonth() + 1, yd.getUTCDate()];

  const cases = [];
  let hits = 0;
  for (let c = 0; c < 260; c++) {
    const level = pick([30, 70, 150, 400, 1200, 2800]) * (0.8 + rand() * 0.4);
    const bull = rand() < 0.5;
    const trend = (bull ? 1 : -1) * (rand() * 0.004);
    const sigma = 0.001 + rand() * 0.004;
    const base = Math.pow(10, 3 + rand() * 2);
    const rows = [];
    let p = level;
    const push = (y, m, d, mins, drift, volMul) => {
      const o = p;
      const cl = o * (1 + drift + gauss() * sigma);
      const h = Math.max(o, cl) * (1 + Math.abs(gauss()) * sigma * 0.6);
      const l = Math.min(o, cl) * (1 - Math.abs(gauss()) * sigma * 0.6);
      p = cl;
      rows.push([istEpoch(y, m, d, mins), r2(o), r2(h), r2(l), r2(cl), Math.round(base * volMul * (0.6 + rand() * 0.8))]);
    };
    for (let k = 0; k < 75; k++) push(y2, m2, d2, 555 + 5 * k, (rand() - 0.5) * 0.001, 1);
    const prevClose = rand() < 0.85 ? rows[rows.length - 1][4] : null;
    p = p * (1 + (rand() - 0.5) * 0.02);                     // overnight gap
    const nToday = 4 + Math.floor(rand() * 70);
    const spike = 1 + rand() * 5;
    for (let k = 0; k < nToday; k++) {
      const last = k === nToday - 1;
      const pullback = k === nToday - 3 && rand() < 0.5;   // dip toward EMA/VWAP
      const drift = pullback ? -trend * 3 : trend;
      push(Y, M, D, 555 + 5 * k, drift, last ? spike : (k < 3 ? 1.8 : 1));
    }
    const avgDailyVol = rand() < 0.7 ? base * 75 : null;
    const niftyChange = rand() < 0.9 ? r2((rand() - 0.5) * 3) : null;

    const preRows = rows.map(([t, o, h, l, cl, v]) => {
      const d = new Date(t * 1000);
      return { ts: t, istDate: istDateStr(d), mins: ctx.istMinsOf(d), open: o, high: h, low: l, close: cl, volume: v };
    });
    const niftyData = niftyChange == null ? null : { niftyChange };
    const out = await ctx.scanSymbol('SYM' + c, prevClose, avgDailyVol, niftyData, { minPrice: 50, minATRpct: 0.5 }, preRows);
    if (out) hits++;
    cases.push({ rows, prevClose, avgDailyVol, niftyChange, expected: out });
  }
  return { nowMs, today, hits, cases };
}

(async () => {
  const golden = genGolden();
  fs.writeFileSync(path.join(OUT, 'golden.json'), JSON.stringify(golden));
  const universe = await genUniverse();
  fs.writeFileSync(path.join(OUT, 'universe.json'), JSON.stringify(universe));
  const intraday = await genIntraday();
  fs.writeFileSync(path.join(OUT, 'intraday.json'), JSON.stringify(intraday));
  const nn = a => a.filter(c => c.expected).length;
  console.log(`golden: ${golden.cases.length} cases, ${nn(golden.cases)} analysed, ` +
              `${golden.cases.filter(c => c.expected && c.expected.lastCross).length} with a cross`);
  console.log(`universe: ${universe.cases.length} cases, ${nn(universe.cases)} qualified`);
  console.log(`intraday: ${intraday.cases.length} cases, ${intraday.hits} signals ` +
              `(${intraday.cases.filter(c => c.expected && c.expected.entryState === 'TRIGGER').length} TRIGGER, ` +
              `${intraday.cases.filter(c => c.expected && c.expected.signalType === 'STRONG').length} STRONG)`);
})();
