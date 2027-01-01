// api/_auth.js — Server-side check of the session token issued by /api/login
//
// /api/login signs { u, r, exp } with HMAC-SHA256 using AUTH_SECRET and the
// browser keeps it in localStorage ('gc_auth'). Every other API function calls
// requireAuth() so the endpoints (Angel One logins, Twilio messages, Mongo
// cache writes, heavy scans) can only be used by a signed-in user, not by
// anyone who finds the URL. The pages send the token as
// `Authorization: Bearer <token>` (see /auth-fetch.js).
//
// Env var: AUTH_SECRET (the same one /api/login already needs).

const crypto = require('crypto');

// Returns the decoded payload for a valid, unexpired token, else null.
function verifyToken(token, secret, now = Date.now()) {
  if (typeof token !== 'string' || !secret) return null;
  const parts = token.split('.');
  if (parts.length !== 2 || !parts[0] || !parts[1]) return null;
  const [body, sig] = parts;

  const expected = crypto.createHmac('sha256', secret).update(body).digest();
  let given;
  try { given = Buffer.from(sig, 'base64url'); } catch { return null; }
  if (given.length !== expected.length || !crypto.timingSafeEqual(given, expected)) return null;

  let payload;
  try { payload = JSON.parse(Buffer.from(body, 'base64url').toString('utf8')); } catch { return null; }
  if (!payload || typeof payload !== 'object') return null;
  if (typeof payload.exp !== 'number' || !(now < payload.exp)) return null;
  if (typeof payload.u !== 'string' || !payload.u) return null;
  return payload;
}

function tokenFromRequest(req) {
  const h = req && req.headers ? (req.headers.authorization || req.headers.Authorization) : '';
  if (typeof h !== 'string') return null;
  const m = /^Bearer\s+(\S+)\s*$/i.exec(h);
  return m ? m[1] : null;
}

// Sends a 401/503 and returns null when the request is not authenticated;
// otherwise returns the token payload. Usage:
//   if (!requireAuth(req, res)) return;
function requireAuth(req, res) {
  const secret = process.env.AUTH_SECRET;
  if (!secret) {
    res.status(503).json({ ok: false, error: 'AUTH_SECRET env var not set on server' });
    return null;
  }
  const payload = verifyToken(tokenFromRequest(req), secret);
  if (!payload) {
    res.status(401).json({ ok: false, error: 'Not signed in or session expired — please log in again' });
    return null;
  }
  return payload;
}

module.exports = { verifyToken, tokenFromRequest, requireAuth };
