// Server-side session checks (api/_auth.js) and the browser fetch wrapper
// (auth-fetch.js). Nothing here touches the network, Mongo or Twilio.
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('fs');
const path = require('path');
const vm = require('vm');
const { mockHttps, mockRes, installFakeMongo, freshRequire, signTestToken, authed } = require('./helpers');

const mongo = installFakeMongo();
const ROOT = path.join(__dirname, '..');

function withEnv(t, vars) {
  const saved = { ...process.env };
  t.after(() => { process.env = saved; });
  for (const [k, v] of Object.entries(vars)) {
    if (v === undefined) delete process.env[k]; else process.env[k] = v;
  }
}

// ── verifyToken / tokenFromRequest ────────────────────────
test('verifyToken accepts tokens issued by /api/login', () => {
  const { verifyToken } = freshRequire('api/_auth.js');
  const { signToken } = freshRequire('api/login.js');
  const exp = Date.now() + 60_000;
  const token = signToken({ u: 'admin', r: 'admin', exp }, 's3cret');
  assert.deepEqual(verifyToken(token, 's3cret'), { u: 'admin', r: 'admin', exp });
});

test('verifyToken rejects expired, tampered, foreign and malformed tokens', () => {
  const { verifyToken } = freshRequire('api/_auth.js');
  const good = signTestToken({}, 'k');
  assert.ok(verifyToken(good, 'k'));
  assert.equal(verifyToken(good, 'other-secret'), null);
  assert.equal(verifyToken(signTestToken({ exp: Date.now() - 1 }, 'k'), 'k'), null);
  assert.equal(verifyToken(signTestToken({ exp: 'never' }, 'k'), 'k'), null);
  assert.equal(verifyToken(signTestToken({ u: '' }, 'k'), 'k'), null);

  const [body, sig] = good.split('.');
  const forged = Buffer.from(JSON.stringify({ u: 'admin', exp: Date.now() + 9e9 })).toString('base64url');
  assert.equal(verifyToken(`${forged}.${sig}`, 'k'), null);
  assert.equal(verifyToken(`${body}.${sig.slice(0, -2)}`, 'k'), null);
  for (const bad of ['', 'abc', 'a.b.c', '.x', 'x.', null, undefined, 42, {}]) {
    assert.equal(verifyToken(bad, 'k'), null, String(bad));
  }
  assert.equal(verifyToken(good, ''), null);
});

test('tokenFromRequest reads a Bearer Authorization header only', () => {
  const { tokenFromRequest } = freshRequire('api/_auth.js');
  assert.equal(tokenFromRequest({ headers: { authorization: 'Bearer abc.def' } }), 'abc.def');
  assert.equal(tokenFromRequest({ headers: { authorization: 'bearer  abc.def ' } }), 'abc.def');
  assert.equal(tokenFromRequest({ headers: { authorization: 'Basic abc' } }), null);
  assert.equal(tokenFromRequest({ headers: {} }), null);
  assert.equal(tokenFromRequest({}), null);
  assert.equal(tokenFromRequest({ query: { token: 'abc.def' } }), null);
});

// ── Every API function except /api/login requires a session ─
const PROTECTED = [
  ['api/data.js',              { method: 'POST', query: {}, body: { symbol: 'INFY', angelKey: 'k', angelClient: 'c' } }],
  ['api/scan.js',              { method: 'POST', body: { symbols: ['INFY'] } }],
  ['api/notify.js',            { method: 'POST', body: { message: 'spam' } }],
  ['api/stocks.js',            { method: 'GET' }],
  ['api/cache.js',             { method: 'POST', query: {}, body: { results: { X: { name: '<img src=x onerror=alert(1)>' } } } }],
  ['api/backtest3.js',         { method: 'POST', body: { symbols: ['INFY'] } }],
  ['api/optimize.js',          { method: 'POST', body: { symbols: ['INFY'] } }],
  ['api/intraday-universe.js', { method: 'POST', body: { symbols: ['INFY'], angelKey: 'k', angelClient: 'c' } }],
  ['api/intraday-scan.js',     { method: 'POST', body: { symbols: ['INFY'], angelKey: 'k', angelClient: 'c' } }],
  ['api/intraday-backtest.js', { method: 'POST', body: { symbols: ['INFY'], angelKey: 'k', angelClient: 'c' } }],
];

for (const [file, req] of PROTECTED) {
  test(`${file}: rejects requests without a valid session before doing any work`, async t => {
    withEnv(t, {
      MONGODB_URI: 'mongodb://fake', ANGEL_PASSWORD: 'x', ANGEL_TOTP_SECRET: 'JBSWY3DPEHPK3PXP',
      TWILIO_ACCOUNT_SID: 'AC', TWILIO_AUTH_TOKEN: 't', TWILIO_FROM: 'a', TWILIO_TO: 'b',
    });
    const calls = mockHttps(t, () => ({ body: {} }));
    const writes = [];
    mongo.collections.scan_cache = { updateOne: async (...a) => { writes.push(a); }, findOne: async () => null, createIndex: async () => {} };
    const handler = freshRequire(file);

    const cases = [
      ['no header', req],
      ['wrong secret', authed(req, signTestToken({}, 'not-the-server-secret'))],
      ['expired', authed(req, signTestToken({ exp: Date.now() - 1000 }))],
      ['garbage', { ...req, headers: { authorization: 'Bearer nope' } }],
    ];
    for (const [label, r] of cases) {
      const res = mockRes();
      await handler(r, res);
      assert.equal(res.statusCode, 401, `${label}: status`);
      assert.equal(res.body.ok, false, label);
    }
    assert.equal(calls.length, 0, 'no outbound requests (Angel One, Twilio, Yahoo, NSE)');
    assert.equal(writes.length, 0, 'no cache writes');
  });
}

test('protected handlers fail closed with 503 when AUTH_SECRET is missing', async t => {
  withEnv(t, { AUTH_SECRET: undefined });
  for (const [file, req] of PROTECTED) {
    const handler = freshRequire(file);
    const res = mockRes();
    await handler(authed(req, signTestToken({}, 'anything')), res);
    assert.equal(res.statusCode, 503, file);
  }
});

test('OPTIONS preflight needs no token and sends no wildcard CORS header', async () => {
  for (const [file] of PROTECTED.filter(([f]) => !/notify|stocks/.test(f))) {
    const handler = freshRequire(file);
    const res = mockRes();
    await handler({ method: 'OPTIONS' }, res);
    assert.equal(res.statusCode, 200, file);
    assert.equal(res.headers['access-control-allow-origin'], undefined, file);
  }
});

// ── Input hardening ───────────────────────────────────────
test('login: non-string credentials never reach the Mongo query', async t => {
  withEnv(t, { AUTH_SECRET: 'test-secret', MONGODB_URI: 'mongodb://fake' });
  let queried = 0;
  mongo.collections.users = { findOne: async () => { queried++; return null; }, updateOne: async () => {} };
  const handler = freshRequire('api/login.js');
  for (const body of [
    { username: { $ne: '' }, password: 'x' },
    { username: 'admin', password: { $gt: '' } },
    { username: ['admin'], password: 'x' },
  ]) {
    const res = mockRes();
    await handler({ method: 'POST', body }, res);
    assert.deepEqual(res.body, { ok: false, error: 'Username and password required' });
  }
  const res = mockRes();
  await handler({ method: 'POST', body: '{not json' }, res);
  assert.equal(res.statusCode, 400);
  assert.equal(queried, 0);
});

test('notify: rejects non-string and oversized messages without calling Twilio', async t => {
  withEnv(t, { TWILIO_ACCOUNT_SID: 'AC', TWILIO_AUTH_TOKEN: 't', TWILIO_FROM: 'a', TWILIO_TO: 'b' });
  const calls = mockHttps(t, () => ({ status: 201, body: { sid: 'SM1' } }));
  const handler = freshRequire('api/notify.js');
  for (const message of ['x'.repeat(1601), { text: 'hi' }, ['hi']]) {
    const res = mockRes();
    await handler(authed({ method: 'POST', body: { message } }), res);
    assert.equal(res.statusCode, 400);
  }
  const ok = mockRes();
  await handler(authed({ method: 'POST', body: { message: 'x'.repeat(1600) } }), ok);
  assert.deepEqual(ok.body, { ok: true, sid: 'SM1' });
  assert.equal(calls.length, 1);
});

test('scan: Angel credentials are never put into a URL; only Yahoo is called', async t => {
  const calls = mockHttps(t, () => ({ body: { chart: { result: null } } }));
  const handler = freshRequire('api/scan.js');
  const res = mockRes();
  await handler(authed({ method: 'POST', body: { symbols: ['INFY'], angelKey: 'KEY123', angelClient: 'CLIENT9' } }), res);
  assert.equal(res.body.ok, true);
  assert.equal(calls.length, 1);
  assert.match(calls[0].url, /^https:\/\/query1\.finance\.yahoo\.com\//);
  for (const c of calls) {
    assert.ok(!c.url.includes('KEY123') && !c.url.includes('CLIENT9'), c.url);
    assert.notEqual(c.opts.hostname, 'localhost');
  }
});

test('optimize: TP/SL lists are capped and must be arrays', async () => {
  const handler = freshRequire('api/optimize.js');
  const many = Array.from({ length: 500 }, (_, i) => i + 1);
  let res = mockRes();
  await handler(authed({ method: 'POST', body: { symbols: [], tpValues: many, slValues: many } }), res);
  assert.equal(res.body.tpValues.length, 50);
  assert.equal(res.body.slValues.length, 50);
  res = mockRes();
  await handler(authed({ method: 'POST', body: { symbols: [], tpValues: '5', slValues: { a: 1 } } }), res);
  assert.deepEqual(res.body.tpValues, [5, 10, 15, 20, 25, 30]);
  assert.deepEqual(res.body.slValues, [3, 5, 7, 10, 15]);
});

// ── Browser side ──────────────────────────────────────────
function loadAuthFetch({ token = 'tok.sig', status = 200 } = {}) {
  const store = new Map(token ? [['gc_auth', token], ['gc_auth_exp', '1'], ['gc_auth_user', 'admin']] : []);
  const seen = [];
  const redirects = [];
  const window = {
    location: { origin: 'https://gs.example', replace: u => redirects.push(u) },
    fetch: async (url, opts) => { seen.push({ url, opts }); return { status }; },
  };
  const ctx = {
    window, Headers, Object, String,
    localStorage: {
      getItem: k => (store.has(k) ? store.get(k) : null),
      removeItem: k => store.delete(k),
    },
  };
  vm.runInNewContext(fs.readFileSync(path.join(ROOT, 'auth-fetch.js'), 'utf8'), ctx);
  return { window, seen, redirects, store };
}

test('auth-fetch.js adds the Bearer token to same-origin /api/ calls only', async () => {
  const { window, seen } = loadAuthFetch();
  await window.fetch('/api/scan', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: '{}' });
  await window.fetch('https://gs.example/api/cache');
  await window.fetch('https://fonts.googleapis.com/css2');
  await window.fetch('/login.html');
  assert.equal(seen[0].opts.headers.get('Authorization'), 'Bearer tok.sig');
  assert.equal(seen[0].opts.headers.get('Content-Type'), 'application/json');
  assert.equal(seen[0].opts.method, 'POST');
  assert.equal(seen[1].opts.headers.get('Authorization'), 'Bearer tok.sig');
  assert.equal(seen[2].opts, undefined);
  assert.equal(seen[3].opts, undefined);
});

test('auth-fetch.js signs out and returns to login on 401', async () => {
  const { window, redirects, store } = loadAuthFetch({ status: 401 });
  const resp = await window.fetch('/api/data', { method: 'POST' });
  assert.equal(resp.status, 401);
  assert.deepEqual(redirects, ['/login.html']);
  assert.equal(store.has('gc_auth'), false);
});

test('every signed-in page loads auth-fetch.js right after the auth guard', () => {
  const pages = fs.readdirSync(ROOT).filter(f => f.endsWith('.html') && f !== 'login.html');
  assert.ok(pages.length >= 7);
  for (const p of pages) {
    const html = fs.readFileSync(path.join(ROOT, p), 'utf8');
    assert.match(html, /\/\* auth guard \*\/[^\n]*<\/script>\n<script src="\/auth-fetch\.js"><\/script>/, p);
  }
});

test('pages escape API / cache text before inserting it as HTML', () => {
  const html = fs.readFileSync(path.join(ROOT, 'index.html'), 'utf8');
  const src = /\nfunction esc\(s\)\{[^\n]*\}\n/.exec(html)[0];
  const { esc } = vm.runInNewContext(`${src}; ({ esc })`, { String });
  assert.equal(esc('<img src=x onerror="a(\'1\')">&'), '&lt;img src=x onerror=&quot;a(&#39;1&#39;)&quot;&gt;&amp;');
  assert.equal(esc(null), '');
  // Result cards no longer concatenate raw names / symbols into markup
  assert.ok(!html.includes("+'<div class=\"result-name\">'+(d.name||sym)+'</div>'"));
  assert.ok(html.includes("+'<div class=\"result-name\">'+esc(d.name||sym)+'</div>'"));
  for (const p of ['backtest3.html', 'intraday.html', 'intraday-backtest.html']) {
    assert.match(fs.readFileSync(path.join(ROOT, p), 'utf8'), /\nfunction esc\(s\)\{/, p);
  }
});
