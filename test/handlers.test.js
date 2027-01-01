// HTTP handlers: login, cache, notify, stocks, data. Mongo, Twilio, NSE,
// Yahoo and Angel One are all faked — nothing leaves the process.
const test = require('node:test');
const assert = require('node:assert/strict');
const crypto = require('crypto');
const { mockHttps, mockRes, installFakeMongo, freshRequire, yahooChart, authed } = require('./helpers');

const mongo = installFakeMongo();

function withEnv(t, vars) {
  const saved = { ...process.env };
  t.after(() => { process.env = saved; });
  for (const [k, v] of Object.entries(vars)) {
    if (v === undefined) delete process.env[k]; else process.env[k] = v;
  }
}

function makeUser(username, password, extra = {}) {
  const salt = 'test-salt';
  const iterations = 1000;
  const passwordHash = crypto.pbkdf2Sync(password, salt, iterations, 32, 'sha256').toString('hex');
  return { _id: 'u1', username, salt, iterations, passwordHash, ...extra };
}

function fakeUsers(users) {
  const updates = [];
  mongo.collections.users = {
    findOne: async q => users.find(u => u.username === q.username) || null,
    updateOne: async (filter, update) => { updates.push({ filter, update }); },
  };
  return updates;
}

// ── login ─────────────────────────────────────────────────
test('login.verifyPassword checks PBKDF2-SHA256 hashes', () => {
  const { verifyPassword } = freshRequire('api/login.js');
  const user = makeUser('admin', 'pw-123');
  assert.equal(verifyPassword('pw-123', user), true);
  assert.equal(verifyPassword('wrong', user), false);
  assert.equal(verifyPassword('pw-123', { ...user, passwordHash: 'abcd' }), false); // length mismatch
});

test('login.signToken produces body.signature verifiable with the secret', () => {
  const { signToken } = freshRequire('api/login.js');
  const token = signToken({ u: 'admin', exp: 1 }, 'secret-x');
  const [body, sig] = token.split('.');
  assert.deepEqual(JSON.parse(Buffer.from(body, 'base64url').toString()), { u: 'admin', exp: 1 });
  assert.equal(sig, crypto.createHmac('sha256', 'secret-x').update(body).digest('base64url'));
});

test('login handler: method and config guards', async t => {
  withEnv(t, { AUTH_SECRET: undefined, MONGODB_URI: 'mongodb://fake' });
  const handler = freshRequire('api/login.js');
  let res = mockRes(); await handler({ method: 'OPTIONS' }, res);
  assert.equal(res.statusCode, 200);
  res = mockRes(); await handler({ method: 'GET' }, res);
  assert.equal(res.statusCode, 405);
  res = mockRes(); await handler({ method: 'POST', body: {} }, res);
  assert.match(res.body.error, /AUTH_SECRET/);
  process.env.AUTH_SECRET = 'test-secret';
  res = mockRes(); await handler({ method: 'POST', body: { username: 'admin' } }, res);
  assert.deepEqual(res.body, { ok: false, error: 'Username and password required' });
});

test('login handler: success issues a 12h token and records last login', async t => {
  withEnv(t, { AUTH_SECRET: 'test-secret', MONGODB_URI: 'mongodb://fake', MONGODB_DB: undefined });
  t.mock.timers.enable({ apis: ['Date'], now: 1_700_000_000_000 });
  const updates = fakeUsers([makeUser('admin', 'pw-123', { role: 'owner' })]);
  const handler = freshRequire('api/login.js');
  const res = mockRes();
  await handler({ method: 'POST', body: JSON.stringify({ username: '  ADMIN ', password: 'pw-123' }) }, res);
  assert.equal(res.body.ok, true);
  assert.equal(res.body.username, 'admin');
  assert.equal(res.body.role, 'owner');
  assert.equal(res.body.exp, 1_700_000_000_000 + 12 * 3600 * 1000);
  const payload = JSON.parse(Buffer.from(res.body.token.split('.')[0], 'base64url').toString());
  assert.deepEqual(payload, { u: 'admin', r: 'owner', exp: res.body.exp });
  assert.equal(updates.length, 1);
  assert.ok(updates[0].update.$set.lastLoginAt instanceof Date);
  assert.equal(mongo.dbNames.at(-1), 'goldensnitch');
});

test('login handler: unknown user and wrong password give the same error', async t => {
  withEnv(t, { AUTH_SECRET: 'test-secret', MONGODB_URI: 'mongodb://fake' });
  fakeUsers([makeUser('admin', 'pw-123')]);
  const handler = freshRequire('api/login.js');
  const a = mockRes(); await handler({ method: 'POST', body: { username: 'nobody', password: 'x' } }, a);
  const b = mockRes(); await handler({ method: 'POST', body: { username: 'admin', password: 'x' } }, b);
  assert.deepEqual(a.body, { ok: false, error: 'Invalid username or password' });
  assert.deepEqual(b.body, a.body);
});

test('login handler: database errors are reported generically, not thrown', async t => {
  t.mock.method(console, 'error', () => {});
  withEnv(t, { AUTH_SECRET: 'test-secret', MONGODB_URI: 'mongodb://fake' });
  mongo.collections.users = { findOne: async () => { throw new Error('db down'); } };
  const handler = freshRequire('api/login.js');
  const res = mockRes();
  await handler({ method: 'POST', body: { username: 'a', password: 'b' } }, res);
  assert.deepEqual(res.body, { ok: false, error: 'Login failed — please try again later' });
  assert.ok(!JSON.stringify(res.body).includes('db down'), 'driver error details are not leaked');
});

// ── cache ─────────────────────────────────────────────────
function fakeCacheCol(name) {
  const docs = {};
  const col = {
    docs,
    findOne: async q => docs[q._id] || null,
    updateOne: async (f, u) => { docs[f._id] = { ...u.$set }; },
    createIndex: async () => {},
  };
  mongo.collections[name] = col;
  return col;
}

test('cache handler: guards for env, type and method', async t => {
  withEnv(t, { MONGODB_URI: undefined });
  let handler = freshRequire('api/cache.js');
  let res = mockRes(); await handler(authed({ method: 'GET', query: {} }), res);
  assert.deepEqual(res.body, { ok: false, error: 'MONGODB_URI not set' });

  process.env.MONGODB_URI = 'mongodb://fake';
  handler = freshRequire('api/cache.js');
  res = mockRes(); await handler(authed({ method: 'GET', query: { type: 'bogus' } }), res);
  assert.equal(res.statusCode, 400);
  fakeCacheCol('scan_cache');
  res = mockRes(); await handler(authed({ method: 'DELETE', query: {} }), res);
  assert.equal(res.statusCode, 405);
  res = mockRes(); await handler(authed({ method: 'POST', query: {}, body: {} }), res);
  assert.equal(res.statusCode, 400);
});

test('cache handler: POST saves under the IST date, GET returns it', async t => {
  withEnv(t, { MONGODB_URI: 'mongodb://fake' });
  t.mock.timers.enable({ apis: ['Date'], now: Date.UTC(2026, 5, 12, 20, 0) }); // 01:30 IST on the 13th
  const col = fakeCacheCol('backtest_cache');
  const handler = freshRequire('api/cache.js');

  let res = mockRes();
  await handler(authed({ method: 'GET', query: { type: 'BackTest' } }), res);
  assert.deepEqual(res.body, { ok: true, cached: false });

  res = mockRes();
  await handler(authed({ method: 'POST', query: { type: 'backtest' }, body: JSON.stringify({ results: { A: 1, B: 2 } }) }), res);
  assert.deepEqual(res.body, { ok: true, saved: true, date: '2026-06-13', count: 2 });
  assert.ok(col.docs['2026-06-13']);

  res = mockRes();
  await handler(authed({ method: 'GET', query: { type: 'backtest' } }), res);
  assert.equal(res.body.cached, true);
  assert.deepEqual(res.body.results, { A: 1, B: 2 });
  assert.equal(res.body.count, 2);
});

// ── notify ────────────────────────────────────────────────
const TWILIO_ENV = { TWILIO_ACCOUNT_SID: 'ACtest', TWILIO_AUTH_TOKEN: 'test-token', TWILIO_FROM: 'whatsapp:+10000000000', TWILIO_TO: 'whatsapp:+10000000001' };

test('notify handler: guards', async t => {
  withEnv(t, { TWILIO_ACCOUNT_SID: undefined });
  const handler = freshRequire('api/notify.js');
  let res = mockRes(); await handler(authed({ method: 'GET' }), res);
  assert.equal(res.statusCode, 405);
  res = mockRes(); await handler(authed({ method: 'POST', body: { message: 'hi' } }), res);
  assert.deepEqual(res.body, { ok: false, error: 'Twilio env vars not set' });
  Object.assign(process.env, TWILIO_ENV);
  res = mockRes(); await handler(authed({ method: 'POST', body: {} }), res);
  assert.equal(res.statusCode, 400);
});

test('notify handler: posts a form-encoded message to Twilio (mocked)', async t => {
  withEnv(t, TWILIO_ENV);
  const calls = mockHttps(t, url => url.startsWith('https://api.twilio.com/') && { status: 201, body: { sid: 'SM123' } });
  const handler = freshRequire('api/notify.js');
  const res = mockRes();
  await handler(authed({ method: 'POST', body: JSON.stringify({ message: 'Golden cross: INFY' }) }), res);
  assert.deepEqual(res.body, { ok: true, sid: 'SM123' });
  assert.equal(calls[0].url, 'https://api.twilio.com/2010-04-01/Accounts/ACtest/Messages.json');
  assert.equal(calls[0].opts.headers.Authorization, 'Basic ' + Buffer.from('ACtest:test-token').toString('base64'));
  const form = new URLSearchParams(calls[0].payload);
  assert.equal(form.get('Body'), 'Golden cross: INFY');
  assert.equal(form.get('To'), TWILIO_ENV.TWILIO_TO);
});

test('notify handler: surfaces Twilio errors', async t => {
  withEnv(t, TWILIO_ENV);
  mockHttps(t, () => ({ status: 400, body: { message: 'bad number' } }));
  const handler = freshRequire('api/notify.js');
  const res = mockRes();
  await handler(authed({ method: 'POST', body: { message: 'x' } }), res);
  assert.deepEqual(res.body, { ok: false, error: 'bad number' });
});

// ── stocks ────────────────────────────────────────────────
test('stocks.parseCsv keeps EQ-series rows only', () => {
  const { parseCsv } = freshRequire('api/stocks.js');
  const csv = 'SYMBOL,NAME OF COMPANY, SERIES,DATE\n"RELIANCE","Reliance Industries",EQ,x\nFOO,Foo Warrants,BE,x\n\nTCS,Tata Consultancy, EQ ,x\n,NoTicker,EQ,x\n';
  assert.deepEqual(parseCsv(csv), [
    { ticker: 'RELIANCE', name: 'Reliance Industries' },
    { ticker: 'TCS', name: 'Tata Consultancy' },
  ]);
});

test('stocks handler: fetches NSE list, caches it, rejects short lists', async t => {
  const rows = Array.from({ length: 150 }, (_, i) => `S${i},Name ${i},EQ,x`).join('\n');
  let body = 'header\n' + rows;
  const calls = mockHttps(t, url => url.includes('archives.nseindia.com') && { body });
  const handler = freshRequire('api/stocks.js');
  let res = mockRes(); await handler(authed({ method: 'GET' }), res);
  assert.equal(res.body.ok, true);
  assert.equal(res.body.stocks.length, 150);
  assert.equal(res.body.cached, false);
  res = mockRes(); await handler(authed({ method: 'GET' }), res);
  assert.equal(res.body.cached, true);
  assert.equal(calls.length, 1);

  body = 'header\nA,B,EQ';
  const fresh = freshRequire('api/stocks.js');
  res = mockRes(); await fresh(authed({ method: 'GET' }), res);
  assert.equal(res.body.ok, false);
  assert.match(res.body.error, /too short/);
});

// ── data ──────────────────────────────────────────────────
const yahooDaily = () => {
  const chart = yahooChart([
    { ts: 1709856000, open: 10, high: 12, low: 9, close: 11 },
    { ts: 1709942400, open: 10, high: 12, low: 9, close: 11 },
  ], { longName: 'Infosys' });
  chart.chart.result[0].indicators.quote[0].open[1] = null; // incomplete candle → dropped
  return chart;
};

test('data handler: requires a symbol', async () => {
  const handler = freshRequire('api/data.js');
  const res = mockRes();
  await handler(authed({ method: 'GET', query: {} }), res);
  assert.equal(res.statusCode, 400);
});

test('data handler: GET serves Yahoo candles', async t => {
  const calls = mockHttps(t, url => url.includes('INFY.NS') && { body: yahooDaily() });
  const handler = freshRequire('api/data.js');
  const res = mockRes();
  await handler(authed({ method: 'GET', query: { symbol: ' infy ' } }), res);
  assert.equal(res.body.ok, true);
  assert.equal(res.body.symbol, 'INFY');
  assert.equal(res.body.source, 'yahoo');
  assert.equal(res.body.name, 'Infosys');
  assert.deepEqual(res.body.candles, [{ date: '2024-03-08', open: 10, high: 12, low: 9, close: 11 }]);
  assert.equal(calls.length, 1);
});

test('data handler: Angel failure falls back to Yahoo and surfaces the error', async t => {
  withEnv(t, { ANGEL_PASSWORD: undefined, ANGEL_TOTP_SECRET: undefined });
  mockHttps(t, url => url.includes('query1.finance.yahoo.com') && { body: yahooDaily() });
  const handler = freshRequire('api/data.js');
  const res = mockRes();
  await handler(authed({ method: 'POST', query: {}, body: { symbol: 'INFY', angelKey: 'k', angelClient: 'c' } }), res);
  assert.equal(res.body.ok, true);
  assert.equal(res.body.source, 'yahoo');
  assert.match(res.body.angelError, /ANGEL_PASSWORD/);
});

test('data handler: reports when Yahoo has no data', async t => {
  mockHttps(t, () => ({ body: { chart: { result: null } } }));
  const handler = freshRequire('api/data.js');
  const res = mockRes();
  await handler(authed({ method: 'GET', query: { symbol: 'NOPE' } }), res);
  assert.deepEqual(res.body, { ok: false, error: 'Symbol not found on Yahoo Finance' });
});
