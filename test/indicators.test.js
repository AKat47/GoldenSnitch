const test = require('node:test');
const assert = require('node:assert/strict');
const { sma, adx, avgVolume, fetchNiftyMap, niftyPriceAt, threeMonthReturn } = require('../api/_indicators');

test('sma returns null until the window fills, then the rolling mean', () => {
  assert.deepEqual(sma([1, 2, 3, 4, 5], 3), [null, null, 2, 3, 4]);
  assert.deepEqual(sma([10], 1), [10]);
});

test('avgVolume is a 20-period SMA by default', () => {
  const vols = Array.from({ length: 25 }, (_, i) => i + 1);
  const out = avgVolume(vols);
  assert.equal(out[18], null);
  assert.equal(out[19], 10.5); // mean of 1..20
  assert.equal(out[24], 15.5); // mean of 6..25
});

test('adx is high for a steady one-way trend and bounded 0..100', () => {
  const n = 60;
  const closes = Array.from({ length: n }, (_, i) => 100 + i);
  const highs = closes.map(c => c + 1);
  const lows = closes.map(c => c - 1);
  const out = adx(highs, lows, closes, 14);
  assert.equal(out.length, n);
  assert.equal(out[0], null);
  const last = out[n - 1];
  assert.ok(last > 90 && last <= 100, `expected strong trend ADX, got ${last}`);
  for (const v of out) if (v != null) assert.ok(v >= 0 && v <= 100);
});

test('adx is low for a choppy, directionless series', () => {
  const n = 80;
  const closes = Array.from({ length: n }, (_, i) => 100 + (i % 2 ? 1 : -1));
  const highs = closes.map(c => c + 1.5);
  const lows = closes.map(c => c - 1.5);
  const last = adx(highs, lows, closes, 14)[n - 1];
  assert.ok(last < 25, `expected weak trend ADX, got ${last}`);
});

test('threeMonthReturn compares against the close 63 bars earlier', () => {
  const closes = Array.from({ length: 70 }, (_, i) => 100 + i);
  assert.equal(threeMonthReturn(closes, 62), null);
  assert.equal(threeMonthReturn(closes, 63), 63); // (163-100)/100*100
  assert.equal(threeMonthReturn([50, 100], 1, 1), 100);
});

test('niftyPriceAt returns exact match or walks back up to 5 days', () => {
  const map = { '2024-03-08': 22000, '2024-03-01': 21000 };
  assert.equal(niftyPriceAt(map, '2024-03-08'), 22000);
  assert.equal(niftyPriceAt(map, '2024-03-10'), 22000); // Sunday → Friday
  assert.equal(niftyPriceAt(map, '2024-03-06'), 21000); // 5 days back
  assert.equal(niftyPriceAt(map, '2024-03-07'), null);  // 6 days back → give up
  assert.equal(niftyPriceAt(null, '2024-03-08'), null);
});

test('fetchNiftyMap builds a date → close map and skips null closes', async () => {
  let requested;
  const httpsGet = async url => {
    requested = url;
    return { chart: { result: [{
      timestamp: [1709856000, 1709942400, 1710115200], // 2024-03-08, 03-09, 03-11 (UTC)
      indicators: { quote: [{ close: [22000, null, 22100] }] },
    }] } };
  };
  const map = await fetchNiftyMap(httpsGet);
  assert.match(requested, /%5ENSEI/);
  assert.deepEqual(map, { '2024-03-08': 22000, '2024-03-11': 22100 });
});

test('fetchNiftyMap returns null on missing data or fetch failure', async () => {
  assert.equal(await fetchNiftyMap(async () => ({ chart: { result: [] } })), null);
  assert.equal(await fetchNiftyMap(async () => { throw new Error('boom'); }), null);
});
