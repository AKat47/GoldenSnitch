// test/helpers.js — shared fakes for unit tests. No real network or DB access.
const https = require('https');
const { EventEmitter } = require('events');
const Module = require('module');
const path = require('path');
const crypto = require('crypto');

// API functions verify the /api/login session token (api/_auth.js).
// Tests sign their own tokens with this secret unless a test overrides it.
process.env.AUTH_SECRET = process.env.AUTH_SECRET || 'test-auth-secret';

// A token in the same format /api/login issues (body.sig, HMAC-SHA256)
function signTestToken(payload = {}, secret = process.env.AUTH_SECRET) {
  const full = { u: 'admin', r: 'admin', exp: Date.now() + 3600e3, ...payload };
  const body = Buffer.from(JSON.stringify(full)).toString('base64url');
  const sig  = crypto.createHmac('sha256', secret).update(body).digest('base64url');
  return `${body}.${sig}`;
}

// Add a valid `Authorization: Bearer` header to a fake request
function authed(req, token = signTestToken()) {
  return { ...req, headers: { ...(req.headers || {}), authorization: `Bearer ${token}` } };
}

// Safety net: any real outbound HTTPS request from code under test fails.
// mockHttps() swaps this out per test and restores it afterwards.
https.request = (opts) => {
  throw new Error(`Real network access blocked in tests: ${opts && opts.hostname}`);
};

// Minimal Vercel-style response object
function mockRes() {
  const res = {
    statusCode: null, body: undefined, headers: {}, ended: false,
    setHeader(k, v) { this.headers[k.toLowerCase()] = v; },
    status(code) { this.statusCode = code; return this; },
    json(obj) { this.body = obj; this.ended = true; return this; },
    end() { this.ended = true; return this; },
  };
  return res;
}

// Replace https.request with a fake. `router(url, opts, payload)` returns
// { status, body } (body: object → JSON-encoded, string → raw) or throws.
// Any request the router does not handle fails loudly.
function mockHttps(t, router) {
  const calls = [];
  t.mock.method(https, 'request', (opts, cb) => {
    const req = new EventEmitter();
    let payload = '';
    req.write = chunk => { payload += chunk; };
    req.end = () => {
      const url = `https://${opts.hostname}${opts.path}`;
      calls.push({ url, opts, payload });
      setImmediate(() => {
        let out;
        try { out = router(url, opts, payload); }
        catch (e) { req.emit('error', e); return; }
        if (!out) { req.emit('error', new Error(`Unmocked request: ${url}`)); return; }
        const resp = new EventEmitter();
        resp.statusCode = out.status ?? 200;
        cb(resp);
        const body = typeof out.body === 'string' ? out.body : JSON.stringify(out.body);
        resp.emit('data', body);
        resp.emit('end');
      });
    };
    return req;
  });
  return calls;
}

// Install a fake `mongodb` module so api/login.js and api/cache.js never
// open a real connection. Returns a state object whose `collections` map
// (name → fake collection) tests can populate.
function installFakeMongo() {
  const state = { collections: {}, connects: 0, dbNames: [] };
  class MongoClient {
    constructor(uri) { this.uri = uri; }
    async connect() { state.connects++; }
    db(name) {
      state.dbNames.push(name);
      return { collection: n => {
        if (!state.collections[n]) throw new Error(`No fake collection ${n}`);
        return state.collections[n];
      } };
    }
  }
  const resolved = require.resolve('mongodb');
  const m = new Module(resolved);
  m.filename = resolved; m.loaded = true;
  m.exports = { MongoClient };
  require.cache[resolved] = m;
  return state;
}

// Fresh require of an api module (clears module-level caches between tests)
function freshRequire(rel) {
  const p = path.join(__dirname, '..', rel);
  delete require.cache[require.resolve(p)];
  return require(p);
}

// Yahoo chart API JSON for daily rows [{ts, open, high, low, close, volume}]
function yahooChart(rows, meta = {}) {
  return { chart: { result: [{
    meta,
    timestamp: rows.map(r => r.ts),
    indicators: { quote: [{
      open:   rows.map(r => r.open ?? r.close),
      high:   rows.map(r => r.high),
      low:    rows.map(r => r.low),
      close:  rows.map(r => r.close),
      volume: rows.map(r => r.volume ?? 1000),
    }] },
  }] } };
}

// Closes that fall for `down` days then rise for `up` days → produces
// exactly one golden cross (SMA50 crossing above SMA200) during the rise.
function goldenCrossCloses(down = 220, up = 120, start = 300, low = 150, high = 400) {
  const out = [];
  for (let i = 0; i < down; i++) out.push(start - (start - low) * i / (down - 1));
  for (let i = 1; i <= up; i++) out.push(low + (high - low) * i / up);
  return out;
}

module.exports = { signTestToken, authed, mockRes, mockHttps, installFakeMongo, freshRequire, yahooChart, goldenCrossCloses };
