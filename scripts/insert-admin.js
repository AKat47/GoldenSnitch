// scripts/insert-admin.js — Create / update an admin user for GoldenSnitch
//
// Run with mongosh (NOT the legacy mongo shell):
//
//   mongosh "mongodb+srv://USER:PASS@cluster.mongodb.net" \
//     --eval 'const USERNAME="admin", PASSWORD="YourStrongPassword@123"' \
//     scripts/insert-admin.js
//
// Or set the credentials below and just run:
//
//   mongosh "<MONGODB_URI>" scripts/insert-admin.js
//
// Password is stored as PBKDF2-SHA256 (100k iterations, random salt) —
// the exact format api/login.js verifies. Never stored in plain text.
// Re-running with the same username UPDATES the password (upsert).

const crypto = require('crypto');

// ── Credentials (override via --eval, or edit here) ───────
const username = (typeof USERNAME !== 'undefined' ? USERNAME : 'admin').trim().toLowerCase();
const password =  typeof PASSWORD !== 'undefined' ? PASSWORD : 'ChangeMe@123';

if (password === 'ChangeMe@123') {
  print('⚠️  WARNING: using the default password. Pass your own via:');
  print('   --eval \'const USERNAME="admin", PASSWORD="YourStrongPassword"\'');
}

// ── Hash ──────────────────────────────────────────────────
const iterations = 100000;
const salt = crypto.randomBytes(16).toString('hex');
const passwordHash = crypto.pbkdf2Sync(password, salt, iterations, 32, 'sha256').toString('hex');

// ── Upsert into goldensnitch.users ────────────────────────
const dbx = db.getSiblingDB('goldensnitch');
dbx.users.createIndex({ username: 1 }, { unique: true });

const result = dbx.users.updateOne(
  { username },
  {
    $set: {
      username,
      passwordHash,
      salt,
      iterations,
      role: 'admin',
      updatedAt: new Date(),
    },
    $setOnInsert: { createdAt: new Date() },
  },
  { upsert: true }
);

if (result.upsertedCount) print(`✅ Admin user CREATED: ${username}`);
else if (result.modifiedCount) print(`✅ Admin user UPDATED (password reset): ${username}`);
else print(`ℹ️  No change for: ${username}`);

print(`   db: goldensnitch · collection: users · role: admin · PBKDF2-SHA256 × ${iterations}`);
