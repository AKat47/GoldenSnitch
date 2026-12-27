const test = require('node:test');
const assert = require('node:assert/strict');
const { mockHttps, freshRequire } = require('./helpers');

// RFC 6238 test secret "12345678901234567890" in base32
const RFC_SECRET_B32 = 'GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ';

test('b32decode decodes RFC 4648 base32, ignoring case, padding and junk', () => {
  const angel = freshRequire('api/_angel.js');
  assert.equal(angel.b32decode(RFC_SECRET_B32).toString(), '12345678901234567890');
  assert.equal(angel.b32decode(' mzxw6=== ').toString(), 'foo');
  assert.equal(angel.b32decode('MZXW6YTBOI======').toString(), 'foobar');
});

test('totpCode matches RFC 6238 SHA1 test vectors (6 digits)', () => {
  const angel = freshRequire('api/_angel.js');
  const key = angel.b32decode(RFC_SECRET_B32);
  assert.equal(angel.totpCode(key, Math.floor(59 / 30)), '287082');
  assert.equal(angel.totpCode(key, Math.floor(1111111109 / 30)), '081804');
  assert.equal(angel.totpCode(key, Math.floor(1234567890 / 30)), '005924');
  assert.equal(angel.totpCode(key, Math.floor(20000000000 / 30)), '353130'); // counter > 2^32/30
});

test('istStr formats a date as YYYY-MM-DD HH:mm with the given time', () => {
  const angel = freshRequire('api/_angel.js');
  assert.equal(angel.istStr(new Date(Date.UTC(2024, 0, 5, 23))), '2024-01-05 09:15');
  assert.equal(angel.istStr(new Date(Date.UTC(2024, 11, 31)), '15:30'), '2024-12-31 15:30');
});

test('istNowStr and daysAgoIST are shifted +5:30 from UTC', t => {
  t.mock.timers.enable({ apis: ['Date'], now: Date.UTC(2024, 5, 12, 20, 0) }); // 01:30 IST next day
  const angel = freshRequire('api/_angel.js');
  assert.equal(angel.istNowStr(), '2024-06-13 01:30');
  assert.equal(angel.daysAgoIST(2).toISOString(), '2024-06-11T01:30:00.000Z');
});

test('getTokenMap keeps NSE instruments keyed by bare and -EQ symbol, and caches', async t => {
  const angel = freshRequire('api/_angel.js');
  const calls = mockHttps(t, url => url.includes('OpenAPIScripMaster') && { body: [
    { exch_seg: 'NSE', symbol: 'RELIANCE-EQ', token: '2885' },
    { exch_seg: 'BSE', symbol: 'TCS-EQ', token: '999' },
    { exch_seg: 'NSE', symbol: 'nifty', token: '26000' },
    { exch_seg: 'NSE', symbol: 'NOTOKEN-EQ' },
  ] });
  const map = await angel.getTokenMap();
  assert.deepEqual(map, { RELIANCE: '2885', 'RELIANCE-EQ': '2885', NIFTY: '26000' });
  await angel.getTokenMap();
  assert.equal(calls.length, 1, 'second call should be served from cache');
});

test('fetchCandles posts the right request and drops rows with no close', async t => {
  const angel = freshRequire('api/_angel.js');
  const calls = mockHttps(t, (url) => {
    if (url.includes('OpenAPIScripMaster')) return { body: [{ exch_seg: 'NSE', symbol: 'INFY-EQ', token: '1594' }] };
    if (url.includes('getCandleData')) return { body: { data: [
      ['2024-06-12T09:15:00+05:30', 1, 2, 0.5, 1.5, 100],
      ['2024-06-12T09:20:00+05:30', 1, 2, 0.5, null, 100],
    ] } };
  });
  const rows = await angel.fetchCandles('infy', 'FIVE_MINUTE', '2024-06-12 09:15', '2024-06-12 15:30', 'jwt-x', 'key-x');
  assert.equal(rows.length, 1);
  const post = calls.find(c => c.url.includes('getCandleData'));
  assert.equal(post.opts.method, 'POST');
  assert.equal(post.opts.headers.Authorization, 'Bearer jwt-x');
  assert.equal(post.opts.headers['X-PrivateKey'], 'key-x');
  assert.deepEqual(JSON.parse(post.payload), {
    exchange: 'NSE', symboltoken: '1594', interval: 'FIVE_MINUTE',
    fromdate: '2024-06-12 09:15', todate: '2024-06-12 15:30',
  });
});

test('fetchCandles throws for an unknown symbol', async t => {
  const angel = freshRequire('api/_angel.js');
  mockHttps(t, () => ({ body: [] }));
  await assert.rejects(angel.fetchCandles('NOPE', 'ONE_DAY', 'a', 'b', 'j', 'k'), /Token not found for NOPE/);
});

test('authenticate requires env vars', async t => {
  const angel = freshRequire('api/_angel.js');
  const saved = { ...process.env };
  t.after(() => { process.env = saved; });
  delete process.env.ANGEL_PASSWORD; delete process.env.ANGEL_TOTP_SECRET;
  await assert.rejects(angel.authenticate('k', 'c'), /env vars not set/);
});

test('authenticate retries adjacent TOTP windows, then caches the JWT', async t => {
  const angel = freshRequire('api/_angel.js');
  const saved = { ...process.env };
  t.after(() => { process.env = saved; });
  process.env.ANGEL_PASSWORD = 'test-password';
  process.env.ANGEL_TOTP_SECRET = RFC_SECRET_B32;

  let attempt = 0;
  const calls = mockHttps(t, url => {
    if (!url.includes('loginByPassword')) return null;
    attempt++;
    return { body: attempt < 2 ? { status: false } : { data: { jwtToken: 'jwt-123' } } };
  });
  assert.equal(await angel.authenticate('api-key', 'CLIENT1'), 'jwt-123');
  assert.equal(calls.length, 2);
  const body = JSON.parse(calls[0].payload);
  assert.equal(body.clientcode, 'CLIENT1');
  assert.match(body.totp, /^\d{6}$/);
  assert.equal(calls[0].opts.headers['X-PrivateKey'], 'api-key');

  assert.equal(await angel.authenticate('api-key', 'CLIENT1'), 'jwt-123');
  assert.equal(calls.length, 2, 'cached JWT should be reused');
});

test('authenticate fails after all TOTP windows are rejected', async t => {
  const angel = freshRequire('api/_angel.js');
  const saved = { ...process.env };
  t.after(() => { process.env = saved; });
  process.env.ANGEL_PASSWORD = 'test-password';
  process.env.ANGEL_TOTP_SECRET = RFC_SECRET_B32;
  const calls = mockHttps(t, () => ({ body: { status: false } }));
  await assert.rejects(angel.authenticate('k', 'c'), /Angel One auth failed/);
  assert.equal(calls.length, 3);
});
