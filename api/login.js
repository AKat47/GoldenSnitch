// api/login.js — Admin login against MongoDB
//
// POST { username, password }
// → { ok: true, token, username, role, exp }   on success
// → { ok: false, error }                        on failure
//
// Env vars (Vercel → Settings → Environment Variables):
//   MONGODB_URI  — e.g. mongodb+srv://user:pass@cluster.mongodb.net
//   MONGODB_DB   — optional, defaults to "goldensnitch"
//   AUTH_SECRET  — random string used to sign session tokens
//
// User documents (collection: users) are created with scripts/insert-admin.js:
//   { username, passwordHash, salt, iterations, role }
//   passwordHash = PBKDF2-SHA256(password, salt, iterations, 32 bytes) hex

const crypto = require('crypto');
const { MongoClient } = require('mongodb');

// ── Cached connection (reused across warm invocations) ────
let _client = null;

async function getDb() {
  const uri = process.env.MONGODB_URI;
  if (!uri) throw new Error('MONGODB_URI env var not set');
  if (!_client) {
    _client = new MongoClient(uri, { maxPoolSize: 3 });
    await _client.connect();
  }
  return _client.db(process.env.MONGODB_DB || 'goldensnitch');
}

// ── Password verify (PBKDF2-SHA256) ───────────────────────
function verifyPassword(password, user) {
  const iterations = user.iterations || 100000;
  const hash = crypto.pbkdf2Sync(password, user.salt, iterations, 32, 'sha256').toString('hex');
  const a = Buffer.from(hash, 'hex');
  const b = Buffer.from(user.passwordHash, 'hex');
  return a.length === b.length && crypto.timingSafeEqual(a, b);
}

// ── Session token (HMAC-SHA256 signed, 12h expiry) ────────
function signToken(payload, secret) {
  const body = Buffer.from(JSON.stringify(payload)).toString('base64url');
  const sig  = crypto.createHmac('sha256', secret).update(body).digest('base64url');
  return `${body}.${sig}`;
}

module.exports = async (req, res) => {
  if (req.method === 'OPTIONS') return res.status(200).end();
  if (req.method !== 'POST')    return res.status(405).json({ ok: false, error: 'POST only' });

  const secret = process.env.AUTH_SECRET;
  if (!secret) return res.status(200).json({ ok: false, error: 'AUTH_SECRET env var not set on server' });

  let body;
  try { body = typeof req.body === 'string' ? JSON.parse(req.body) : (req.body || {}); }
  catch { return res.status(400).json({ ok: false, error: 'Invalid JSON body' }); }
  // Strings only — an object here (e.g. { "$ne": "" }) must never reach the Mongo query
  const username = typeof body.username === 'string' ? body.username.trim().toLowerCase() : '';
  const password = typeof body.password === 'string' ? body.password : '';
  if (!username || !password)
    return res.status(200).json({ ok: false, error: 'Username and password required' });

  try {
    const db   = await getDb();
    const user = await db.collection('users').findOne({ username });

    // Same error for unknown user / wrong password — no user enumeration
    if (!user || !verifyPassword(password, user))
      return res.status(200).json({ ok: false, error: 'Invalid username or password' });

    const exp   = Date.now() + 12 * 60 * 60 * 1000; // 12 hours
    const token = signToken({ u: user.username, r: user.role || 'admin', exp }, secret);

    await db.collection('users').updateOne(
      { _id: user._id },
      { $set: { lastLoginAt: new Date() } }
    );

    return res.status(200).json({ ok: true, token, username: user.username, role: user.role || 'admin', exp });
  } catch (e) {
    // Keep driver / connection details out of the response (this endpoint is public)
    console.error('login failed:', e);
    return res.status(200).json({ ok: false, error: 'Login failed — please try again later' });
  }
};

// Exposed for unit tests
Object.assign(module.exports, { verifyPassword, signToken });
