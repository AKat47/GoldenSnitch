const test = require('node:test');
const assert = require('node:assert/strict');
const { freshRequire } = require('./helpers');

// Build Angel-format 5-min candle rows for an IST day starting 09:15
function angelRows(day, count, startMins = 9 * 60 + 15) {
  return Array.from({ length: count }, (_, i) => {
    const m = startMins + i * 5;
    const hh = String(Math.floor(m / 60)).padStart(2, '0');
    const mm = String(m % 60).padStart(2, '0');
    return [`${day}T${hh}:${mm}:00+05:30`, 100 + i, 101 + i, 99 + i, 100.5 + i, 1000 + i];
  });
}

function setup(t, nowUtcMs) {
  t.mock.timers.enable({ apis: ['Date'], now: nowUtcMs });
  const angel = freshRequire('api/_angel.js');
  const candles = freshRequire('api/_candles.js');
  const fetchMock = t.mock.method(angel, 'fetchCandles', async () => []);
  return { angel, candles, fetchMock, setNow: ms => t.mock.timers.setTime(ms) };
}

test('mapRow converts an Angel row to IST date / minutes and defaults volume', () => {
  const { mapRow } = freshRequire('api/_candles.js');
  const r = mapRow(['2026-06-12T09:15:00+05:30', 1, 2, 0.5, 1.5]);
  assert.deepEqual(r, {
    ts: Date.UTC(2026, 5, 12, 3, 45) / 1000, istDate: '2026-06-12', mins: 555,
    open: 1, high: 2, low: 0.5, close: 1.5, volume: 0,
  });
});

test('IST helpers handle the UTC→IST date rollover', () => {
  const { istDateStr, istMinsOf, istStampFromTs } = freshRequire('api/_candles.js');
  const d = new Date(Date.UTC(2026, 5, 12, 19, 0)); // 00:30 IST on the 13th
  assert.equal(istDateStr(d), '2026-06-13');
  assert.equal(istMinsOf(d), 30);
  assert.equal(istStampFromTs(d.getTime() / 1000), '2026-06-13 00:30');
});

test('getCandles: full fetch, then cache hit, then incremental append', async t => {
  const T0 = Date.UTC(2026, 5, 12, 4, 30); // 10:00 IST
  const { candles, fetchMock, setNow } = setup(t, T0);
  const first = angelRows('2026-06-12', 9); // 09:15 .. 09:55
  fetchMock.mock.mockImplementation(async () => first);

  const r1 = await candles.getCandles('INFY', 'jwt', 'key');
  assert.equal(r1.hitApi, true);
  assert.equal(r1.rows.length, 9);
  assert.equal(fetchMock.mock.calls[0].arguments[1], 'FIVE_MINUTE');
  assert.equal(fetchMock.mock.calls[0].arguments[2], '2026-06-08 09:15'); // 4 days back

  // 4 min after the last candle (09:55) → still forming → cache, no API call
  setNow(Date.UTC(2026, 5, 12, 4, 29));
  const r2 = await candles.getCandles('INFY', 'jwt', 'key');
  assert.equal(r2.hitApi, false);
  assert.equal(fetchMock.mock.callCount(), 1);

  // 10 min later → incremental fetch from lastTs, duplicates filtered out
  setNow(Date.UTC(2026, 5, 12, 4, 40));
  fetchMock.mock.mockImplementation(async () => [
    ...angelRows('2026-06-12', 1, 9 * 60 + 55),            // already have this one
    ...angelRows('2026-06-12', 2, 10 * 60),                 // 10:00, 10:05 new
  ]);
  const r3 = await candles.getCandles('INFY', 'jwt', 'key');
  assert.equal(r3.hitApi, true);
  assert.equal(r3.rows.length, 11);
  assert.equal(fetchMock.mock.calls[1].arguments[2], '2026-06-12 09:55');
});

test('getCandles returns null rows when the API returns nothing', async t => {
  const { candles } = setup(t, Date.UTC(2026, 5, 12, 4, 30));
  assert.deepEqual(await candles.getCandles('NONE', 'j', 'k'), { rows: null, hitApi: true });
});

test('loadBatch reports loaded vs failed symbols (needs ≥15 candles)', async t => {
  const { candles, fetchMock } = setup(t, Date.UTC(2026, 5, 12, 6, 0));
  fetchMock.mock.mockImplementation(async sym => {
    if (sym === 'GOOD') return angelRows('2026-06-12', 20);
    if (sym === 'SHORT') return angelRows('2026-06-12', 5);
    throw new Error('rate limited');
  });
  const out = await candles.loadBatch(['GOOD', 'SHORT', 'ERR'], 'j', 'k');
  assert.equal(out.loaded, 1);
  assert.equal(out.requested, 3);
  assert.deepEqual(Object.keys(out.data), ['GOOD']);
  assert.deepEqual(out.failed.sort(), ['ERR', 'SHORT']);
});
